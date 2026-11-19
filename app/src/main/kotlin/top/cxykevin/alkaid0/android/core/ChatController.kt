package top.cxykevin.alkaid0.android.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import top.cxykevin.alkaid0.android.core.acp.AcpJson
import top.cxykevin.alkaid0.android.core.acp.AcpRepository
import top.cxykevin.alkaid0.android.core.acp.AcpRepository.ModelOption
import top.cxykevin.alkaid0.android.core.acp.arr
import top.cxykevin.alkaid0.android.core.acp.obj
import top.cxykevin.alkaid0.android.core.acp.str

/**
 * Holds the chat transcript of the active session and applies ACP events.
 *
 * State is Compose snapshot state and is only mutated on the main thread; all
 * repository work happens on IO inside the repository itself.
 */
class ChatController(
    private val repository: AcpRepository,
    private val prefs: Prefs,
) {
    enum class Role { USER, ASSISTANT, THOUGHT, TOOL, ERROR, SYSTEM, PLAN }

    class Item(val id: String, val role: Role) {
        var text by mutableStateOf("")
        var streaming by mutableStateOf(false)
        var title by mutableStateOf("")
        var status by mutableStateOf("")
        var kind by mutableStateOf("")
        var args by mutableStateOf("")
        var terminalId by mutableStateOf<String?>(null)
        var expanded by mutableStateOf(false)
    }

    companion object {
        const val WORKSPACE = "/workspace"
    }

    val messages = mutableStateListOf<Item>()
    val modelOptions = mutableStateListOf<ModelOption>()

    var sessionId by mutableStateOf<String?>(null)
        private set
    var title by mutableStateOf("")
        private set
    var running by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var errorText by mutableStateOf<String?>(null)
        private set
    var stopReason by mutableStateOf<String?>(null)
        private set
    var usedTokens by mutableStateOf(0L)
        private set
    var maxTokens by mutableStateOf(0L)
        private set
    var currentModel by mutableStateOf<String?>(null)
        private set
    var connectionText by mutableStateOf("未连接")
        private set
    var permission by mutableStateOf<AcpRepository.PermissionPrompt?>(null)
        private set

    private val itemsById = LinkedHashMap<String, Item>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collector: Job? = null

    init {
        collector = scope.launch {
            repository.events.collect { event -> handleEvent(event) }
        }
        scope.launch {
            repository.connection.collect { connection ->
                connectionText = when (connection) {
                    AcpRepository.Connection.Disconnected -> "未连接"
                    AcpRepository.Connection.Connecting -> "连接中…"
                    AcpRepository.Connection.Connected -> "已连接"
                    is AcpRepository.Connection.Error -> "连接失败"
                }
            }
        }
    }

    /** Clears the active session so the chat screen can start a fresh one. */
    fun prepareNew() {
        sessionId = null
        clearTranscript()
    }

    fun clearError() {
        errorText = null
    }

    fun clearTranscript() {
        messages.clear()
        itemsById.clear()
        running = false
        errorText = null
        stopReason = null
        usedTokens = 0
        maxTokens = 0
        permission = null
    }

    suspend fun createNewSession(): Boolean {
        loading = true
        errorText = null
        try {
            val handle = repository.newSession(WORKSPACE)
            clearTranscript()
            sessionId = handle.id
            title = "新会话"
            applyHandle(handle)
            prefs.lastSessionId = handle.id
            prefs.lastSessionTitle = title
            return true
        } catch (e: Exception) {
            errorText = "创建会话失败: ${e.message}"
            return false
        } finally {
            loading = false
        }
    }

    suspend fun openSession(summary: AcpRepository.SessionSummary): Boolean {
        loading = true
        errorText = null
        val previous = sessionId
        try {
            clearTranscript()
            sessionId = summary.id
            title = summary.title.ifBlank { "会话" }
            val handle = repository.resumeSession(summary.id, summary.cwd.ifBlank { WORKSPACE })
            applyHandle(handle)
            prefs.lastSessionId = summary.id
            prefs.lastSessionTitle = title
            return true
        } catch (e: Exception) {
            sessionId = previous
            errorText = "打开会话失败: ${e.message}"
            return false
        } finally {
            loading = false
        }
    }

    suspend fun listSessions(): List<AcpRepository.SessionSummary> =
        runCatching { repository.listSessions(WORKSPACE) }
            .getOrElse {
                errorText = "获取会话列表失败: ${it.message}"
                emptyList()
            }

    suspend fun deleteSession(id: String): Boolean =
        runCatching { repository.deleteSession(id) }
            .onFailure { errorText = "删除会话失败: ${it.message}" }
            .isSuccess

    fun send(text: String) {
        val id = sessionId ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty() || running) return
        errorText = null
        scope.launch {
            try {
                repository.prompt(id, trimmed)
            } catch (e: Exception) {
                running = false
                addError("发送失败: ${e.message}")
            }
        }
    }

    fun cancelTurn() {
        val id = sessionId ?: return
        scope.launch { repository.cancel(id) }
    }

    fun selectModel(value: String) {
        val id = sessionId ?: return
        scope.launch {
            runCatching { repository.setModel(id, value) }
                .onSuccess { currentModel = value }
                .onFailure { addError("切换模型失败: ${it.message}") }
        }
    }

    fun decidePermission(allow: Boolean) {
        val prompt = permission ?: return
        permission = null
        repository.respondPermission(prompt, allow)
    }

    fun dismissPermission() {
        val prompt = permission ?: return
        permission = null
        repository.respondPermission(prompt, allow = false)
    }

    fun refreshConnection() {
        val conn = repository.connection.value
        connectionText = when (conn) {
            AcpRepository.Connection.Disconnected -> "未连接"
            AcpRepository.Connection.Connecting -> "连接中…"
            AcpRepository.Connection.Connected -> "已连接"
            is AcpRepository.Connection.Error -> "连接失败"
        }
    }

    private fun applyHandle(handle: AcpRepository.SessionHandle) {
        modelOptions.clear()
        modelOptions.addAll(handle.models)
        currentModel = handle.currentModel
    }

    private fun handleEvent(event: AcpRepository.Event) {
        when (event) {
            is AcpRepository.Event.Update -> {
                if (event.sessionId != sessionId) return
                handleUpdate(event.update)
            }

            is AcpRepository.Event.Permission -> {
                if (event.prompt.sessionId != sessionId) return
                permission = event.prompt
            }

            is AcpRepository.Event.ConnectionLost -> {
                running = false
                connectionText = "未连接"
                addError("与 alkaid0 服务的连接已断开: ${event.reason}")
            }
        }
    }

    private fun handleUpdate(update: JsonObject) {
        when (val kind = update.str("sessionUpdate")) {
            "user_message" -> upsertMessage(update, Role.USER)
            "agent_message" -> upsertMessage(update, Role.ASSISTANT)
            "agent_thought" -> upsertMessage(update, Role.THOUGHT)
            "user_message_chunk" -> appendChunk(update, Role.USER)
            "agent_message_chunk" -> appendChunk(update, Role.ASSISTANT)
            "agent_thought_chunk" -> appendChunk(update, Role.THOUGHT)
            "tool_call", "tool_call_update" -> upsertTool(update)
            "state_update" -> {
                when (update.str("state")) {
                    "running", "requires_action" -> running = true
                    "idle" -> {
                        running = false
                        stopReason = update.str("stopReason")
                    }
                }
            }

            "usage_update" -> {
                usedTokens = (update["used"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: usedTokens
                maxTokens = (update["size"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: maxTokens
            }

            "session_info_update" -> update.str("title")?.takeIf { it.isNotBlank() }?.let { title = it }

            "plan_update" -> updatePlan(update)

            "available_commands_update" -> Unit

            "alk.cxykevin.top/error_msg" -> {
                val message = update.str("alk.cxykevin.top/error_msg")
                    ?: update.str("expandErrorMsg")
                addError(message ?: "服务端返回错误")
            }

            else -> {
                if (kind != null && kind.endsWith("/error_msg")) {
                    addError(update.str(kind) ?: "服务端返回错误")
                }
            }
        }
    }

    private fun upsertMessage(update: JsonObject, role: Role) {
        val id = update.str("messageId") ?: return
        val text = AcpJson.textOf(update["content"])
        val item = itemsById[id] ?: Item(id, role).also {
            itemsById[id] = it
            messages.add(it)
        }
        item.text = text
        item.streaming = false
    }

    private fun appendChunk(update: JsonObject, role: Role) {
        val id = update.str("messageId") ?: return
        val delta = AcpJson.textOf(update["content"])
        if (delta.isEmpty()) return
        val item = itemsById[id] ?: Item(id, role).also {
            itemsById[id] = it
            messages.add(it)
        }
        item.text += delta
        item.streaming = true
    }

    private fun upsertTool(update: JsonObject) {
        val id = update.str("toolCallId") ?: return
        val item = itemsById[id] ?: Item(id, Role.TOOL).also {
            itemsById[id] = it
            messages.add(it)
        }
        update.str("title")?.let { item.title = it }
        update.str("kind")?.let { item.kind = it }
        update.str("status")?.let { item.status = it }
        update.str("alk.cxykevin.top/terminal_id")?.let { item.terminalId = it }
        val content = update["content"]
        AcpJson.callingInfoArgs(content)?.let { item.args = it }
        val output = AcpJson.toolOutputText(content)
        if (output.isNotBlank()) item.text = output
    }

    private fun updatePlan(update: JsonObject) {
        val plan = update.obj("plan") ?: return
        val entries = plan.arr("entries") ?: return
        val text = entries.joinToString("\n") { element ->
            val entry = element as? JsonObject ?: return@joinToString ""
            val content = entry.str("content") ?: entry.str("title") ?: ""
            val status = entry.str("status") ?: ""
            val mark = when (status) {
                "completed" -> "[x]"
                "in_progress" -> "[~]"
                else -> "[ ]"
            }
            "$mark $content"
        }
        if (text.isBlank()) return
        val id = "plan_" + (plan.str("planId") ?: "current")
        val item = itemsById[id] ?: Item(id, Role.PLAN).also {
            itemsById[id] = it
            messages.add(it)
        }
        item.title = "计划"
        item.text = text
    }

    private fun addError(message: String) {
        val id = "error_" + System.nanoTime()
        val item = Item(id, Role.ERROR)
        item.text = message
        itemsById[id] = item
        messages.add(item)
    }
}
