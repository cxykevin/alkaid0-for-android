package top.cxykevin.alkaid0.android.core

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Owns the proot process and its lifecycle.
 *
 * The process is a JVM child of the app, kept alive by [service.Alkaid0Service]
 * in the foreground. All state transitions go through this class so the UI and
 * the notification never disagree.
 */
class ContainerManager(
    private val context: Context,
    private val paths: AppPaths,
    private val prefs: Prefs,
    private val config: Alkaid0Config,
    private val rootfs: RootfsManager,
) {
    sealed interface State {
        data object Stopped : State
        data class Starting(val message: String) : State
        data class Running(val pid: Long, val port: Int, val since: Long) : State
        data class Stopping(val message: String) : State
        data class Failed(val message: String, val detail: String?) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _state = MutableStateFlow<State>(State.Stopped)
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stopping = false

    private var restartAttempts = 0
    private var startedAt = 0L
    private var restartJob: Job? = null

    private val diagnostics = ArrayDeque<String>(MAX_DIAGNOSTIC_LINES)
    private val diagnosticLock = Any()

    val isRunning: Boolean
        get() = process?.isAlive == true

    fun start() {
        scope.launch { startInternal() }
    }

    fun stop() {
        scope.launch { stopInternal() }
    }

    fun restart() {
        scope.launch {
            stopInternal()
            delay(500)
            startInternal()
        }
    }

    /** Stops the container and suspends until proot has exited. */
    suspend fun stopAndWait() {
        stopInternal()
    }

    fun preflight(): List<String> {
        val problems = mutableListOf<String>()
        if (!rootfs.isInstalled()) problems += "rootfs 未安装（设置 → 重新安装）"
        if (rootfs.abi() == null) problems += "设备不是 64 位 ABI"
        val proot = ProotCommand.prootBinary(context)
        val loader = ProotCommand.prootLoader(context)
        if (!proot.isFile) problems += "缺少 libproot.so"
        if (!loader.isFile) problems += "缺少 libproot-loader.so"
        if (config.configuredModels().isEmpty()) problems += "尚未配置模型（设置 → 模型）"
        return problems
    }

    fun diagnosticsTail(maxLines: Int = 80): String = synchronized(diagnosticLock) {
        diagnostics.takeLast(maxLines).joinToString("\n")
    }

    private suspend fun startInternal() {
        mutex.withLock {
            if (process?.isAlive == true) return
            restartJob?.cancel()
            restartJob = null

            val spec = try {
                RuntimeFiles.write(context, paths)
                ProotCommand.build(context, paths, prefs, config)
            } catch (e: Exception) {
                fail("无法启动容器: ${e.message}", null)
                return
            }

            val server = config.server()
            _state.value = State.Starting("正在启动 Alpine 容器…")
            stopping = false
            startedAt = SystemClock.elapsedRealtime()
            trimDiagnostics()

            val started = try {
                ProcessBuilder(listOf(spec.proot.absolutePath) + spec.argv)
                    .directory(paths.filesDir)
                    .redirectErrorStream(true)
                    .apply { environment().clear(); environment().putAll(spec.env) }
                    .start()
            } catch (e: Exception) {
                fail("proot 启动失败: ${e.message}", null)
                return
            }

            process = started
            LogBus.append(LogBus.Source.LAUNCHER, "container started (id=${System.identityHashCode(started)})")
            pumpOutput(started)
            watchExit(started)

            val deadline = SystemClock.elapsedRealtime() + START_TIMEOUT_MS
            var portOpen = false
            while (SystemClock.elapsedRealtime() < deadline) {
                if (!started.isAlive) break
                if (canConnect(server.port)) {
                    portOpen = true
                    break
                }
                delay(250)
            }

            if (portOpen) {
                restartAttempts = 0
                _state.value = State.Running(System.identityHashCode(started).toLong(), server.port, System.currentTimeMillis())
                LogBus.append(LogBus.Source.LAUNCHER, "WebSocket 服务已就绪: 127.0.0.1:${server.port}")
            } else if (started.isAlive) {
                started.destroy()
                fail(
                    "服务在 ${START_TIMEOUT_MS / 1000}s 内未监听 127.0.0.1:${server.port}",
                    diagnosticsTail(),
                )
            } else {
                // watchExit() already reported the exit; keep its detail.
                if (_state.value !is State.Failed) {
                    fail("容器进程已退出", diagnosticsTail())
                }
            }
        }
    }

    private suspend fun stopInternal() {
        mutex.withLock {
            restartJob?.cancel()
            restartJob = null
            val p = process
            if (p == null) {
                if (_state.value !is State.Stopped) _state.value = State.Stopped
                return
            }
            stopping = true
            _state.value = State.Stopping("正在停止容器…")
            p.destroy()
            val exited = runCatching { p.waitFor(6, TimeUnit.SECONDS) }.getOrDefault(false)
            if (!exited) {
                p.destroyForcibly()
                runCatching { p.waitFor(3, TimeUnit.SECONDS) }
            }
            if (process === p) process = null
            stopping = false
            _state.value = State.Stopped
            LogBus.append(LogBus.Source.LAUNCHER, "container stopped")
        }
    }

    private fun pumpOutput(p: Process) {
        scope.launch {
            try {
                p.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        LogBus.append(LogBus.Source.CONTAINER, line)
                        synchronized(diagnosticLock) {
                            if (diagnostics.size >= MAX_DIAGNOSTIC_LINES) diagnostics.removeFirst()
                            diagnostics.addLast(line)
                        }
                    }
                }
            } catch (e: IOException) {
                LogBus.append(LogBus.Source.SYSTEM, "读取容器输出失败: ${e.message}")
            }
        }
    }

    private fun watchExit(p: Process) {
        scope.launch {
            val code = runCatching { p.waitFor() }.getOrDefault(-1)
            handleExit(p, code)
        }
    }

    private suspend fun handleExit(p: Process, code: Int) {
        mutex.withLock {
            if (process !== p) return
            process = null
            val wasStopping = stopping
            stopping = false

            if (wasStopping) {
                _state.value = State.Stopped
                return
            }

            val uptime = SystemClock.elapsedRealtime() - startedAt
            if (uptime > 60_000) restartAttempts = 0

            fail("容器意外退出（exit=$code）", diagnosticsTail())
            LogBus.append(LogBus.Source.SYSTEM, "container exited unexpectedly: code=$code, uptime=${uptime}ms")

            if (prefs.autoRestart && restartAttempts < MAX_RESTART_ATTEMPTS) {
                restartAttempts++
                val backoff = minOf(30_000L, 1_500L * restartAttempts)
                LogBus.append(LogBus.Source.SYSTEM, "将在 ${backoff}ms 后重启（第 $restartAttempts 次）")
                restartJob = scope.launch {
                    delay(backoff)
                    startInternal()
                }
            }
        }
    }

    private fun fail(message: String, detail: String?) {
        _state.value = State.Failed(message, detail)
        LogBus.append(LogBus.Source.SYSTEM, message + (detail?.let { "\n$it" } ?: ""))
    }

    private fun canConnect(port: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 350)
            true
        }
    } catch (_: IOException) {
        false
    }

    private fun trimDiagnostics() = synchronized(diagnosticLock) { diagnostics.clear() }

    companion object {
        private const val START_TIMEOUT_MS = 90_000L
        private const val MAX_RESTART_ATTEMPTS = 5
        private const val MAX_DIAGNOSTIC_LINES = 120
    }
}
