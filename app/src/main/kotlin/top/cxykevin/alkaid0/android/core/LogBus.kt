package top.cxykevin.alkaid0.android.core

import android.util.Log
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Fan-out of launcher and container output: a shared flow for the UI plus an
 * append-only log file for bug reports.
 */
object LogBus {
    enum class Source { LAUNCHER, CONTAINER, SYSTEM }

    data class Line(
        val timestamp: Long,
        val source: Source,
        val text: String,
    ) {
        fun formatted(): String {
            val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(timestamp))
            val tag = when (source) {
                Source.CONTAINER -> "CT"
                Source.LAUNCHER -> "AP"
                Source.SYSTEM -> "SY"
            }
            return "$time $tag $text"
        }
    }

    private const val MAX_LOG_BYTES = 4L * 1024 * 1024
    private const val TAG = "Alkaid0"

    private val _lines = MutableSharedFlow<Line>(
        replay = 400,
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val lines: SharedFlow<Line> = _lines.asSharedFlow()

    private val lock = Any()
    private var writer: BufferedWriter? = null
    private var writerFile: File? = null

    fun initialize(file: File) {
        synchronized(lock) {
            writer?.runCatching { close() }
            writer = null
            writerFile = file
            file.parentFile?.mkdirs()
            if (file.exists() && file.length() > MAX_LOG_BYTES) {
                runCatching { file.renameTo(File(file.parentFile, file.name + ".1")) }
            }
            runCatching {
                writer = BufferedWriter(FileWriter(file, true))
            }
        }
    }

    fun append(source: Source, text: String) {
        val line = Line(System.currentTimeMillis(), source, text)
        _lines.tryEmit(line)
        Log.println(if (source == Source.CONTAINER) Log.INFO else Log.DEBUG, TAG, text.take(3000))
        synchronized(lock) {
            val w = writer ?: return
            runCatching {
                w.write(line.formatted())
                w.newLine()
                w.flush()
            }
        }
    }

    fun append(source: Source, text: CharSequence) = append(source, text.toString())

    fun clear() {
        synchronized(lock) {
            runCatching { writer?.close() }
            writer = null
            writerFile?.runCatching { delete() }
            writerFile?.let { initialize(it) }
        }
    }
}
