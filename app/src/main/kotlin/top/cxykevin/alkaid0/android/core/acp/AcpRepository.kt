package top.cxykevin.alkaid0.android.core.acp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import top.cxykevin.alkaid0.android.core.Alkaid0Config
import top.cxykevin.alkaid0.android.core.Prefs
import top.cxykevin.alkaid0.android.core.ProotCommand
import java.io.IOException

/**
 * One ACP connection shared by the whole app, plus the typed operations the UI
 * needs. Reconnects lazily: any call while the socket is closed re-establishes
 * it and repeats `initialize`.
 */
class AcpRepository(
    private val config: Alkaid0Config,
    private val prefs: Prefs,
    private val clientVersion: String,
) {
    sealed interface Connection {
        data object Disconnected : Connection
        data object Connecting : Connection
        data object Connected : Connection
        data class Error(val message: String) : Connection
    }

    data class ModelOption(val value: String, val name: String)

    data class SessionSummary(
        val id: String,
        val cwd: String,
        val title: String,
        val updatedAt: String,
    )

    data class SessionHandle(
        val id: String,
        val models: List<ModelOption>,
        val currentModel: String?,
    )

    data class PermissionOption(val optionId: String, val name: String, val kind: String)

    data class PermissionPrompt(
        val requestId: JsonElement,
        val sessionId: String,
        val title: String,
        val toolCallId: String?,
        val toolTitle: String,
        val argsText: String,
        val options: List<PermissionOption>,
    ) {
        val allowOptionId: String?
            get() = options.firstOrNull { it.kind.startsWith("allow") }?.optionId

        val rejectOptionId: String?
            get() = options.firstOrNull { it.kind.startsWith("reject") }?.optionId
    }

    sealed interface Event {
        data class Update(val sessionId: String, val update: JsonObject) : Event
        data class Permission(val prompt: PermissionPrompt) : Event
        data class ConnectionLost(val reason: String) : Event
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()

    private val _connection = MutableStateFlow<Connection>(Connection.Disconnected)
    val connection: StateFlow<Connection> = _connection.asStateFlow()

    private val _events = MutableSharedFlow<Event>(
        extraBufferCapacity = 1024,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<Event> = _events.asSharedFlow()

    private var client: AcpClient? = null
    private var pumpJob: Job? = null

    fun isConnected(): Boolean = client?.isOpen == true

    suspend fun ensureClient(): AcpClient {
        client?.takeIf { it.isOpen }?.let { return it }
        connectMutex.withLock {
            client?.takeIf { it.isOpen }?.let { return it }
            _connection.value = Connection.Connecting
            val server = config.server()
            if (server.key.isBlank()) {
                val error = IOException("服务端 key 为空，请在设置中重新生成")
                _connection.value = Connection.Error(error.message!!)
                throw error
            }
            val created = AcpClient(
                url = ProotCommand.websocketUrl(server),
                clientName = "alkaid0-android",
                clientVersion = clientVersion,
            )
            try {
                created.connect()
                created.initialize()
            } catch (e: Exception) {
                created.close()
                _connection.value = Connection.Error(e.message ?: "WebSocket 连接失败")
                throw e
            }
            client = created
            _connection.value = Connection.Connected
            pumpJob?.cancel()
            pumpJob = scope.launch {
                created.events.collect { event -> handleClientEvent(created, event) }
            }
            return created
        }
    }

    fun disconnect() {
        pumpJob?.cancel()
        pumpJob = null
        client?.close()
        client = null
        _connection.value = Connection.Disconnected
    }

    suspend fun listSessions(cwd: String): List<SessionSummary> {
        val result = ensureClient().request(
            "session/list",
            buildJsonObject { put("cwd", cwd) },
            30_000,
        )
        return result.arr("sessions")?.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj.str("sessionId") ?: return@mapNotNull null
            SessionSummary(
                id = id,
                cwd = obj.str("cwd") ?: cwd,
                title = obj.str("title") ?: "",
                updatedAt = obj.str("updatedAt") ?: "",
            )
        } ?: emptyList()
    }

    suspend fun newSession(cwd: String): SessionHandle {
        val result = ensureClient().request(
            "session/new",
            buildJsonObject { put("cwd", cwd) },
            60_000,
        )
        val id = result.str("sessionId") ?: throw IOException("session/new 未返回 sessionId")
        return SessionHandle(id, parseModels(result), parseCurrentModel(result))
    }

    suspend fun resumeSession(sessionId: String, cwd: String): SessionHandle {
        val result = ensureClient().request(
            "session/resume",
            buildJsonObject {
                put("sessionId", sessionId)
                put("cwd", cwd)
                put("replayFrom", buildJsonObject { put("type", "start") })
            },
            120_000,
        )
        return SessionHandle(sessionId, parseModels(result), parseCurrentModel(result))
    }

    suspend fun prompt(sessionId: String, text: String) {
        ensureClient().request(
            "session/prompt",
            buildJsonObject {
                put("sessionId", sessionId)
                put(
                    "prompt",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("type", "text")
                                put("text", text)
                            },
                        )
                    },
                )
            },
            60_000,
        )
    }

    suspend fun cancel(sessionId: String) {
        runCatching {
            ensureClient().request(
                "session/cancel",
                buildJsonObject { put("sessionId", sessionId) },
                15_000,
            )
        }
    }

    suspend fun deleteSession(sessionId: String) {
        ensureClient().request(
            "session/delete",
            buildJsonObject { put("sessionId", sessionId) },
            30_000,
        )
    }

    suspend fun setModel(sessionId: String, value: String) {
        ensureClient().request(
            "session/set_config_option",
            buildJsonObject {
                put("sessionId", sessionId)
                put("configId", "model")
                put("type", "id")
                put("value", value)
            },
            30_000,
        )
    }

    /** Asks the running server to re-read config.json (models, prompts, ...). */
    suspend fun reloadConfig() {
        runCatching {
            ensureClient().request(
                "alk.cxykevin.top/config/reload",
                JsonObject(emptyMap()),
                15_000,
            )
        }
    }

    fun respondPermission(prompt: PermissionPrompt, allow: Boolean) {
        val current = client ?: return
        val optionId = if (allow) prompt.allowOptionId else prompt.rejectOptionId
        val result = if (optionId == null) {
            buildJsonObject { put("outcome", "cancelled") }
        } else {
            buildJsonObject {
                put("outcome", "selected")
                put("optionId", optionId)
            }
        }
        scope.launch { current.respond(prompt.requestId, result) }
    }

    private suspend fun handleClientEvent(source: AcpClient, event: AcpClient.Event) {
        when (event) {
            AcpClient.Event.Opened -> Unit

            is AcpClient.Event.Closed -> {
                if (client === source) client = null
                _connection.value = Connection.Disconnected
                _events.emit(Event.ConnectionLost(event.reason))
            }

            is AcpClient.Event.Notification -> {
                if (event.method == "session/update") {
                    val sessionId = event.params.str("sessionId") ?: return
                    val update = event.params.obj("update") ?: return
                    _events.emit(Event.Update(sessionId, update))
                }
            }

            is AcpClient.Event.ServerRequest -> {
                when (event.method) {
                    "session/request_permission" -> {
                        _events.emit(Event.Permission(parsePermission(event.id, event.params)))
                    }

                    else -> source.respondError(event.id, -32601, "不支持的方法: ${event.method}")
                }
            }
        }
    }

    private fun parsePermission(id: JsonElement, params: JsonObject): PermissionPrompt {
        val subject = params.obj("subject")
        val toolCall = subject?.obj("toolCall")
        val options = params.arr("options")?.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val optionId = obj.str("optionId") ?: return@mapNotNull null
            PermissionOption(
                optionId = optionId,
                name = obj.str("name") ?: optionId,
                kind = obj.str("kind") ?: "",
            )
        } ?: emptyList()
        val content = toolCall?.get("content")
        return PermissionPrompt(
            requestId = id,
            sessionId = params.str("sessionId") ?: "",
            title = params.str("title") ?: "需要确认",
            toolCallId = toolCall?.str("toolCallId"),
            toolTitle = toolCall?.str("title") ?: "",
            argsText = AcpJson.callingInfoArgs(content) ?: AcpJson.textOf(content),
            options = options,
        )
    }

    private fun parseModels(result: JsonObject): List<ModelOption> {
        val options = result.arr("configOptions") ?: return emptyList()
        val model = options.firstOrNull { (it as? JsonObject)?.str("configId") == "model" } as? JsonObject
            ?: return emptyList()
        return model.arr("options")?.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val value = obj.str("value") ?: return@mapNotNull null
            ModelOption(value, obj.str("name") ?: value)
        } ?: emptyList()
    }

    private fun parseCurrentModel(result: JsonObject): String? {
        val options = result.arr("configOptions") ?: return null
        val model = options.firstOrNull { (it as? JsonObject)?.str("configId") == "model" } as? JsonObject
            ?: return null
        return model.str("currentValue")
    }
}
