package top.cxykevin.alkaid0.android.core

import android.content.Context
import java.io.File

/**
 * Every path the container runtime touches.
 *
 * Layout (all inside the app sandbox, no shared storage required):
 *
 *   files/rootfs/                     Alpine root filesystem (extracted once)
 *   files/workspace/                  default workspace, bound to /workspace
 *   files/alkaid0/etc/                alkaid0 config + venv, bound to /etc/alkaid0
 *   files/alkaid0/log/log.log         alkaid0 log, bound to /var/log/alkaid0/log.log
 *   files/runtime/                    generated resolv.conf / hosts / tmp
 *   files/logs/                       launcher + container logs
 *   cache/container/                  proot temporary directory
 */
class AppPaths(context: Context) {
    val filesDir: File = context.filesDir
    val noBackupDir: File = context.noBackupFilesDir
    val cacheDir: File = context.cacheDir

    val rootfs: File = File(filesDir, "rootfs")
    val rootfsStaging: File = File(filesDir, "rootfs.installing")
    val workspace: File = File(filesDir, "workspace")

    val runtime: File = File(noBackupDir, "runtime")
    val prootTmp: File = File(cacheDir, "container/proot")
    val tmp: File = File(runtime, "tmp")
    val shm: File = File(runtime, "shm")
    val resolvConf: File = File(runtime, "resolv.conf")
    val hostsFile: File = File(runtime, "hosts")
    val launchScript: File = File(runtime, "launch.sh")

    val logs: File = File(noBackupDir, "logs")
    val containerLog: File = File(logs, "container.log")
    val launcherLog: File = File(logs, "launcher.log")

    /**
     * alkaid0 data lives in the app sandbox and is bind-mounted into the
     * container at the paths a system-wide Linux install uses. Keeping it
     * outside the rootfs means a rootfs upgrade never touches config/sessions,
     * and the directory is comfortably writable for the Python venv that
     * alkaid0 creates inside the config directory on first start.
     */
    val alkaid0Home: File = File(filesDir, "alkaid0")
    val configDir: File = File(alkaid0Home, "etc")
    val configFile: File = File(configDir, "config.json")
    val logDir: File = File(alkaid0Home, "log")
    val alkaid0Log: File = File(logDir, "log.log")

    /** Pre-refactor location inside the rootfs; migrated on first start. */
    val legacyConfigDir: File = File(rootfs, "root/.config/alkaid0")
    val legacyConfigFile: File = File(legacyConfigDir, "config.json")

    val containerPidFile: File = File(runtime, "container.pid")

    fun ensureBaseDirs() {
        listOf(tmp, shm, prootTmp, logs, runtime, workspace, configDir, logDir).forEach { dir ->
            if (!dir.exists() && !dir.mkdirs()) {
                throw IllegalStateException("无法创建目录: ${dir.absolutePath}")
            }
        }
    }

    fun hostPathInRootfs(vararg parts: String): File =
        parts.fold(rootfs) { acc, part -> File(acc, part) }
}
