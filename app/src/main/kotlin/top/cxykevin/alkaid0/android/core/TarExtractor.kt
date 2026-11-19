package top.cxykevin.alkaid0.android.core

import android.system.ErrnoException
import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Minimal, rootfs-oriented tar.gz extractor.
 *
 * Android's Java APIs cannot create symlinks or restore POSIX modes, so the
 * extractor goes through [Os] for those. Ownership is intentionally ignored:
 * everything ends up owned by the app UID, and proot fakes uid 0 inside the
 * container.
 */
object TarExtractor {
    data class Progress(
        val entries: Int,
        val bytes: Long,
        val currentEntry: String,
    )

    data class Result(
        val entries: Int,
        val bytes: Long,
        val symlinks: Int,
        val hardlinks: Int,
    )

    private const val BUFFER_SIZE = 64 * 1024

    fun extract(
        input: InputStream,
        destination: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Progress) -> Unit = {},
    ): Result {
        if (!destination.exists() && !destination.mkdirs()) {
            throw IOException("无法创建目标目录: ${destination.absolutePath}")
        }
        val destRoot = destination.canonicalFile
        val destPrefix = destRoot.path + File.separator

        var entries = 0
        var bytes = 0L
        var symlinks = 0
        var hardlinks = 0

        val gzip = GzipCompressorInputStream(BufferedInputStream(input, BUFFER_SIZE), true)
        TarArchiveInputStream(gzip).use { tar ->
            while (true) {
                if (isCancelled()) throw IOException("安装已取消")
                val entry: TarArchiveEntry = tar.nextEntry ?: break
                entries++
                val name = entry.name
                if (name.isBlank() || name == "./") continue

                val target = resolveSafely(destRoot, destPrefix, name)
                    ?: throw IOException("rootfs 中存在非法路径: $name")

                when {
                    entry.isDirectory -> {
                        if (!target.exists() && !target.mkdirs()) {
                            throw IOException("无法创建目录: ${target.absolutePath}")
                        }
                    }

                    entry.isSymbolicLink -> {
                        target.parentFile?.mkdirs()
                        deleteExisting(target)
                        try {
                            Os.symlink(entry.linkName, target.absolutePath)
                            symlinks++
                        } catch (e: ErrnoException) {
                            // A dangling absolute link is harmless; a real failure is not.
                            LogBus.append(LogBus.Source.SYSTEM, "symlink ${target.path} -> ${entry.linkName} 失败: ${e.message}")
                        }
                    }

                    entry.isLink -> {
                        target.parentFile?.mkdirs()
                        deleteExisting(target)
                        val source = resolveSafely(destRoot, destPrefix, entry.linkName)
                        if (source == null || !source.exists()) {
                            // Some archives use hardlinks to files that were skipped; copy if possible.
                            if (source == null || !source.isFile) {
                                LogBus.append(LogBus.Source.SYSTEM, "跳过无法解析的硬链接: $name -> ${entry.linkName}")
                                continue
                            }
                        }
                        try {
                            Os.link(source.absolutePath, target.absolutePath)
                            hardlinks++
                        } catch (e: ErrnoException) {
                            source.copyTo(target, overwrite = true)
                            hardlinks++
                        }
                    }

                    entry.isFile -> {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            tar.copyTo(out, BUFFER_SIZE)
                        }
                        bytes += entry.size.coerceAtLeast(0)
                    }

                    else -> {
                        // Character/block/FIFO entries cannot be created without root and
                        // are never needed for an Alpine userland.
                        LogBus.append(LogBus.Source.SYSTEM, "跳过特殊文件: $name")
                        continue
                    }
                }

                applyMode(target, entry.mode)

                if (entries % 200 == 0 || bytes % (8L * 1024 * 1024) < BUFFER_SIZE) {
                    onProgress(Progress(entries, bytes, name))
                }
            }
        }

        onProgress(Progress(entries, bytes, ""))
        return Result(entries, bytes, symlinks, hardlinks)
    }

    private fun resolveSafely(root: File, prefix: String, name: String): File? {
        val cleaned = name.removePrefix("./").trimStart('/')
        if (cleaned.isEmpty()) return null
        if (cleaned.split('/').any { it == ".." }) return null
        val candidate = File(root, cleaned)
        val canonical = try {
            candidate.canonicalFile
        } catch (_: IOException) {
            return null
        }
        return if (canonical.path == root.path || canonical.path.startsWith(prefix)) canonical else null
    }

    private fun deleteExisting(file: File) {
        if (file.exists() && !file.delete()) {
            // File.delete() fails on directories; symlinks and files are enough here.
            file.deleteRecursively()
        }
    }

    private fun applyMode(file: File, mode: Int) {
        val perms = mode and 0xFFF
        if (perms == 0) return
        try {
            Os.chmod(file.absolutePath, perms)
        } catch (_: ErrnoException) {
            // Fall back to the Java flags for the executable bits.
            if (perms and 0x49 != 0) file.setExecutable(true, false)
            if (perms and 0x124 != 0) file.setReadable(true, false)
            if (perms and 0x92 != 0) file.setWritable(true, false)
        }
    }
}
