package top.cxykevin.alkaid0.android.core.acp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Tiny JSON-RPC 2.0 client for alkaid0's WebSocket endpoint (`/acp?key=...`).
 *
 * The server speaks ACP v2: requests carry numeric ids, notifications have no
 * id, and `session/request_permission` arrives as a server-to-client request
 * with an id chosen by the server.
 */
class AcpClient(
    private val url: String,
    private val clientName: String,
    private val clientVersion: String,
) {
    sealed interface Event {
        data object Opened : Event
        data class Closed(val reason: String) : Event
        data class Notification(val method: String, val params: JsonObject) : Event
        data class ServerRequest(
            val id: JsonElement,
            val method: String,
            val params: JsonObject,
        ) : Event
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val channel = Channel<Event>(Channel.BUFFERED)
    val events: Flow<Event> = channel.receiveAsFlow()

    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()
    private val nextId = AtomicLong(1)

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    var isOpen: Boolean = false
        private set

    suspend fun connect() {
        withTimeout(20_000) {
            suspendCancellableCoroutine { cont ->
                val request = Request.Builder().url(url).build()
                val listener = object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        isOpen = true
                        channel.trySend(Event.Opened)
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleMessage(text)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        isOpen = false
                        val message = reason.ifBlank { "closed ($code)" }
                        failPending("连接已关闭: $message")
                        channel.trySend(Event.Closed(message))
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        isOpen = false
                        val message = t.message ?: "WebSocket 连接失败"
                        failPending(message)
                        channel.trySend(Event.Closed(message))
                        if (cont.isActive) cont.resumeWithException(IOException(message))
                    }
                }
                val ws = http.newWebSocket(request, listener)
                socket = ws
                cont.invokeOnCancellation { runCatching { ws.cancel() } }
            }
        }
    }

    suspend fun initialize(): JsonObject {
        val params = buildJsonObject {
            put("protocolVersion", 2)
            put("clientCapabilities", buildJsonObject { })
            put(
                "clientInfo",
                buildJsonObject {
                    put("name", clientName)
                    put("version", clientVersion)
                },
            )
        }
        return request("initialize", params, 30_000)
    }

    suspend fun request(
        method: String,
        params: JsonObject = JsonObject(emptyMap()),
        timeoutMs: Long = 60_000,
    ): JsonObject {
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonObject>()
        pending[id] = deferred
        try {
            val payload = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }
            send(payload)
            return withTimeout(timeoutMs) { deferred.await() }
        } finally {
            pending.remove(id)
        }
    }

    /** Responds to a server-initiated request (currently only permission prompts). */
    fun respond(id: JsonElement, result: JsonElement) {
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result)
        }
        sendOrLog(payload)
    }

    fun respondError(id: JsonElement, code: Int, message: String) {
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put(
                "error",
                buildJsonObject {
                    put("code", code)
                    put("message", message)
                },
            )
        }
        sendOrLog(payload)
    }

    fun close() {
        isOpen = false
        runCatching { socket?.close(1000, "bye") }
        runCatching { socket?.cancel() }
        socket = null
        failPending("连接已关闭")
    }

    private fun send(payload: JsonObject) {
        val ws = socket
        if (ws == null || !isOpen) throw IOException("WebSocket 尚未连接")
        if (!ws.send(payload.toString())) throw IOException("发送失败：连接已关闭")
    }

    private fun sendOrLog(payload: JsonObject) {
        runCatching { send(payload) }
    }

    private fun handleMessage(text: String) {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val idElement = obj["id"]
        val method = (obj["method"] as? JsonPrimitive)?.contentOrNull
        val params = (obj["params"] as? JsonObject) ?: JsonObject(emptyMap())

        when {
            method != null && (idElement == null || idElement is JsonNull) -> {
                channel.trySend(Event.Notification(method, params))
            }

            method != null && idElement != null -> {
                channel.trySend(Event.ServerRequest(idElement, method, params))
            }

            idElement != null -> {
                val id = (idElement as? JsonPrimitive)?.longOrNull ?: return
                val deferred = pending.remove(id) ?: return
                val error = obj["error"] as? JsonObject
                if (error != null) {
                    val code = (error["code"] as? JsonPrimitive)?.longOrNull ?: -1
                    val message = (error["message"] as? JsonPrimitive)?.contentOrNull ?: "未知错误"
                    deferred.completeExceptionally(AcpException(code.toInt(), message))
                } else {
                    deferred.complete((obj["result"] as? JsonObject) ?: JsonObject(emptyMap()))
                }
            }
        }
    }

    private fun failPending(reason: String) {
        val error = IOException(reason)
        pending.values.toList().forEach { it.completeExceptionally(error) }
        pending.clear()
    }

    class AcpException(val code: Int, message: String) : IOException(message)
}
