package top.cxykevin.alkaid0.android.core

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Installs and validates the bundled Alpine root filesystem.
 *
 * The rootfs is shipped as `assets/rootfs/<abi>.rootfs` (a gzip stream); it is extracted into a
 * staging directory first, verified by its release marker, and only then moved
 * into place. A failed install therefore never destroys a working container.
 */
class RootfsManager(
    private val context: Context,
    private val paths: AppPaths,
    private val prefs: Prefs,
) {
    enum class Stage { PREPARING, EXTRACTING, CONFIGURING, DONE }

    data class Progress(
        val stage: Stage,
        val message: String,
        val entries: Int = 0,
        val bytes: Long = 0,
        val fraction: Float = 0f,
    )

    /** First supported Android ABI, or null when the device is 32-bit only. */
    fun abi(): String? = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" }

    fun abiOrThrow(): String = abi()
        ?: throw IllegalStateException(
            "当前设备没有 64 位 ABI（需要 arm64-v8a 或 x86_64）。" +
                "已检测到: ${Build.SUPPORTED_ABIS.joinToString()}",
        )

    // Deliberately not ending in ".gz": AGP's asset merge gunzips such files and
    // would ship a plain (much larger) tar that this class cannot find.
    fun assetRootfsPath(abi: String = abiOrThrow()): String = "rootfs/$abi.rootfs"

    fun hasBundledRootfs(abi: String = abiOrThrow()): Boolean = try {
        context.assets.open(assetRootfsPath(abi)).close()
        true
    } catch (_: FileNotFoundException) {
        false
    } catch (_: IOException) {
        false
    }

    fun isInstalled(): Boolean {
        if (!File(paths.rootfs, "etc/alkaid0-android-release").isFile) return false
        if (!File(paths.rootfs, "usr/local/bin/alkaid0").isFile) return false
        // bin/sh is an absolute symlink to /bin/busybox; must not be resolved
        // against the Android host root.
        if (!RuntimeFiles.existsNoFollow(File(paths.rootfs, "bin/sh"))) return false
        return true
    }

    fun installedInfo(): Map<String, String> =
        parseInfo(File(paths.rootfs, "etc/alkaid0-android-release"))

    fun assetInfo(): Map<String, String> {
        val abi = abi() ?: return emptyMap()
        return try {
            context.assets.open("rootfs/$abi.info").bufferedReader().use { reader ->
                reader.readLines().mapNotNull { line ->
                    val idx = line.indexOf('=')
                    if (idx <= 0) null else line.substring(0, idx) to line.substring(idx + 1)
                }.toMap()
            }
        } catch (_: IOException) {
            emptyMap()
        }
    }

    fun installedTag(): String? {
        if (!isInstalled()) return null
        val info = installedInfo()
        return listOfNotNull(info["alkaid0"], info["python"], info["alpine"]).joinToString("-")
    }

    fun needsUpgrade(): Boolean {
        if (!isInstalled()) return true
        val asset = assetInfo()
        val wanted = listOfNotNull(asset["alkaid0"], asset["python"], asset["alpine"]).joinToString("-")
        return wanted.isNotEmpty() && wanted != prefs.installedRootfsTag
    }

    suspend fun install(onProgress: (Progress) -> Unit): Unit = withContext(Dispatchers.IO) {
        val abi = abiOrThrow()
        if (!hasBundledRootfs(abi)) {
            throw IOException(
                "APK 中没有 $abi 的 rootfs 资源。" +
                    "请运行 ./toolchain/build-rootfs.sh $abi 重新打包。",
            )
        }

        val staging = paths.rootfsStaging
        onProgress(Progress(Stage.PREPARING, "清理旧的安装目录…"))
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw IOException("无法创建安装目录: ${staging.absolutePath}")

        onProgress(Progress(Stage.EXTRACTING, "正在解压 Alpine Linux + Python 3.14…"))
        val result = context.assets.open(assetRootfsPath(abi)).use { input ->
            TarExtractor.extract(input, staging, onProgress = { p ->
                onProgress(
                    Progress(
                        stage = Stage.EXTRACTING,
                        message = "解压中 · ${p.entries} 个文件",
                        entries = p.entries,
                        bytes = p.bytes,
                    ),
                )
            })
        }
        LogBus.append(
            LogBus.Source.SYSTEM,
            "rootfs 解压完成: ${result.entries} 项, " +
                "${result.symlinks} 个软链, ${result.hardlinks} 个硬链",
        )

        val marker = File(staging, "etc/alkaid0-android-release")
        if (!marker.isFile) {
            staging.deleteRecursively()
            throw IOException("rootfs 校验失败：缺少 /etc/alkaid0-android-release")
        }
        if (!File(staging, "usr/local/bin/alkaid0").isFile) {
            staging.deleteRecursively()
            throw IOException("rootfs 校验失败：缺少 /usr/local/bin/alkaid0")
        }

        onProgress(Progress(Stage.CONFIGURING, "写入初始配置…"))
        paths.rootfs.deleteRecursively()
        if (!staging.renameTo(paths.rootfs)) {
            // Very unlikely (same filesystem); fall back to a copy.
            staging.copyRecursively(paths.rootfs, overwrite = true)
            staging.deleteRecursively()
        }

        paths.ensureBaseDirs()
        // config.json is created by alkaid0 on first start; do not race it here.
        prefs.installedRootfsTag = installedTag()
        LogBus.append(LogBus.Source.SYSTEM, "rootfs 安装完成: ${prefs.installedRootfsTag}")
        onProgress(Progress(Stage.DONE, "安装完成"))
    }

    fun remove() {
        paths.rootfs.deleteRecursively()
        prefs.installedRootfsTag = null
    }

    /** Deletes user data (sessions DB, config, venv) but keeps the base system. */
    fun resetAlkaid0Data() {
        paths.configDir.deleteRecursively()
        paths.logDir.deleteRecursively()
        paths.legacyConfigDir.deleteRecursively()
        File(paths.rootfs, "root/.cache").deleteRecursively()
    }

    private fun parseInfo(file: File): Map<String, String> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            file.readLines().mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) null else line.substring(0, idx) to line.substring(idx + 1)
            }.toMap()
        }.getOrDefault(emptyMap())
    }
}
