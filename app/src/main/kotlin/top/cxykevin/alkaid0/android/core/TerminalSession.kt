package top.cxykevin.alkaid0.android.core

import java.io.BufferedWriter
import java.io.File
import java.io.OutputStreamWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * A pipe-backed shell running inside the Alpine rootfs through proot.
 *
 * There is no PTY (Android apps cannot easily allocate one without a native
 * helper), so full-screen curses programs are not supported. Normal commands,
 * `cd`, environment state and pipes work because the shell process is kept
 * alive across submissions.
 */
class TerminalSession(
    private val spec: ProotCommand.Spec,
    private val workingDir: File,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val output = MutableSharedFlow<String>(
        replay = 64,
        extraBufferCapacity = 2048,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val running = MutableStateFlow(false)

    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var pumpJob: Job? = null

    val outputFlow: SharedFlow<String> = output.asSharedFlow()
    val runningFlow: StateFlow<Boolean> = running.asStateFlow()

    @Synchronized
    fun start() {
        if (process != null) return
        val started = runCatching {
            val builder = ProcessBuilder(listOf(spec.proot.absolutePath) + spec.argv)
                .directory(workingDir)
                .redirectErrorStream(true)
            builder.environment().clear()
            builder.environment().putAll(spec.env)
            builder.start()
        }.getOrElse {
            output.tryEmit("[无法启动终端: ${it.message}]\n")
            return
        }
        process = started
        writer = BufferedWriter(OutputStreamWriter(started.outputStream, Charsets.UTF_8))
        running.value = true
        output.tryEmit("[终端已连接: /workspace]\n")
        pumpJob?.cancel()
        pumpJob = scope.launch { pump(started) }
    }

    private suspend fun pump(started: Process) {
        runCatching {
            val buffer = CharArray(2048)
            started.inputStream.reader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    output.tryEmit(String(buffer, 0, count))
                }
            }
            val code = started.waitFor()
            if (process === started) {
                process = null
                writer = null
                running.value = false
                output.tryEmit("\n[终端已退出: $code]\n")
            }
        }.onFailure {
            if (process === started) {
                process = null
                writer = null
                running.value = false
                output.tryEmit("\n[终端读取失败: ${it.message}]\n")
            }
        }
    }

    fun send(line: String) {
        val target = writer ?: run {
            output.tryEmit("[终端未运行]\n")
            return
        }
        runCatching {
            target.write(line)
            target.write("\n")
            target.flush()
        }.onFailure {
            output.tryEmit("\n[发送失败: ${it.message}]\n")
        }
    }

    @Synchronized
    fun restart() {
        stopProcess()
        start()
    }

    @Synchronized
    fun close() {
        stopProcess()
        scope.cancel()
    }

    private fun stopProcess() {
        val runningProcess = process
        val oldWriter = writer
        process = null
        writer = null
        running.value = false
        runCatching { oldWriter?.close() }
        runCatching { runningProcess?.destroy() }
        runCatching { runningProcess?.waitFor() }
    }
}
