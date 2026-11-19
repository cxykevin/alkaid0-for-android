package top.cxykevin.alkaid0.android.core

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File

/**
 * Builds the proot invocation that starts alkaid0 inside the Alpine rootfs.
 *
 * Android 10+ forbids executing files from the app's writable data directory,
 * so both `proot` and its loader are shipped as native libraries and executed
 * from `nativeLibraryDir` (which is executable and outside the app sandbox).
 */
object ProotCommand {
    data class Spec(
        val proot: File,
        val argv: List<String>,
        val env: Map<String, String>,
    )

    private const val CONTAINER_HOME = "/root"
    private const val ALKAID0_PATH = "/usr/local/bin/alkaid0"

    fun prootBinary(context: Context): File = File(context.applicationInfo.nativeLibraryDir, "libproot.so")
    fun prootLoader(context: Context): File = File(context.applicationInfo.nativeLibraryDir, "libproot-loader.so")

    fun build(
        context: Context,
        paths: AppPaths,
        prefs: Prefs,
        config: Alkaid0Config,
    ): Spec {
        val abi = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" }
            ?: error("需要 64 位设备（arm64-v8a / x86_64）")
        val proot = prootBinary(context)
        val loader = prootLoader(context)

        if (!proot.isFile || !proot.canExecute()) {
            error("缺少 proot 可执行文件: ${proot.absolutePath}。请重新安装 APK（jniLibs 未打包？）")
        }
        if (!loader.isFile) {
            error("缺少 proot loader: ${loader.absolutePath}")
        }
        // bin/sh is an absolute symlink; File.exists() would resolve it against
        // the Android host root and always fail.
        if (!RuntimeFiles.existsNoFollow(File(paths.rootfs, "bin/sh"))) {
            error("rootfs 未安装或已损坏，请先在设置中重新安装")
        }
        RuntimeFiles.write(context, paths)

        val argv = mutableListOf<String>()
        argv += "--kill-on-exit"
        argv += "--link2symlink"
        argv += "-0"
        argv += "-r"
        argv += paths.rootfs.absolutePath

        // Android runtime mounts.
        argv += listOf("-b", "/dev")
        argv += listOf("-b", "/proc")
        argv += listOf("-b", "/sys")
        argv += listOf("-b", "/dev/urandom:/dev/random")

        // Generated files: Android has no /etc/resolv.conf, and proot's rootfs
        // would otherwise inherit an empty resolver.
        argv += listOf("-b", "${paths.resolvConf.absolutePath}:/etc/resolv.conf")
        argv += listOf("-b", "${paths.hostsFile.absolutePath}:/etc/hosts")
        argv += listOf("-b", "${paths.shm.absolutePath}:/dev/shm")

        // alkaid0's system-install paths. Config (and the Python venv created
        // next to it) must stay on writable internal storage, so both the
        // config and the log directory are bind-mounted from the sandbox.
        argv += listOf("-b", "${paths.configDir.absolutePath}:/etc/alkaid0")
        argv += listOf("-b", "${paths.logDir.absolutePath}:/var/log/alkaid0")

        // The workspace is the only host directory the agent edits by default.
        argv += listOf("-b", "${paths.workspace.absolutePath}:/workspace")
        argv += listOf("-w", "/workspace")

        if (prefs.bindSharedStorage && sharedStorageUsable(context)) {
            argv += listOf("-b", "${Environment.getExternalStorageDirectory().absolutePath}:/sdcard")
        }

        // Ensure the bind-mounted dirs exist, then expose the pre-warmed venv
        // (built into the rootfs) in the new config dir: alkaid0 expects
        // <config dir>/venv, and linking keeps the first start offline.
        // A manually started `alkaid0` in this shell inherits the same paths.
        val bootstrap = buildString {
            append("mkdir -p /etc/alkaid0 /var/log/alkaid0; ")
            append("if [ ! -e /etc/alkaid0/venv ] && [ -d $CONTAINER_HOME/.config/alkaid0/venv ]; then ")
            append("ln -s $CONTAINER_HOME/.config/alkaid0/venv /etc/alkaid0/venv; fi; ")
            append("exec $ALKAID0_PATH")
        }
        argv += "/bin/sh"
        argv += "-lc"
        argv += bootstrap

        val env = System.getenv().toMutableMap()
        env["HOME"] = CONTAINER_HOME
        env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        env["TERM"] = "xterm-256color"
        env["LANG"] = "C.UTF-8"
        env["TMPDIR"] = "/tmp"
        env["TZ"] = "Asia/Shanghai"
        // System-install paths, backed by bind mounts from the app sandbox.
        env["ALKAID0_CONFIG_PATH"] = "/etc/alkaid0/config.json"
        env["ALKAID0_LOG_PATH"] = "/var/log/alkaid0/log.log"
        env["ALKAID0_LOG_LEVEL"] = "info"
        // proot already provides the isolation; landlock/mount-namespace
        // sandboxing cannot work inside a ptrace-based container.
        env["ALKAID0_DISABLE_SANDBOX"] = "true"
        env["PROOT_LOADER"] = loader.absolutePath
        env["PROOT_TMP_DIR"] = paths.prootTmp.absolutePath
        if (prefs.disableSeccomp) {
            env["PROOT_NO_SECCOMP"] = "1"
        } else {
            env.remove("PROOT_NO_SECCOMP")
        }

        // Keep Android-only variables from confusing guest binaries.
        listOf("ANDROID_ROOT", "ANDROID_DATA", "ANDROID_STORAGE", "LD_PRELOAD", "LD_LIBRARY_PATH")
            .forEach { env.remove(it) }

        // Server key/config are owned by alkaid0: it creates config.json with a
        // generated key on first start, and the app only reads the file.
        LogBus.append(
            LogBus.Source.LAUNCHER,
            "proot: ${proot.absolutePath} (abi=$abi), rootfs=${paths.rootfs.absolutePath}",
        )
        return Spec(proot, argv, env)
    }

    /** Builds an interactive (pipe-backed) Alpine shell for the terminal page. */
    fun shell(context: Context, paths: AppPaths, prefs: Prefs): Spec {
        val abi = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" }
            ?: error("需要 64 位设备（arm64-v8a / x86_64）")
        val proot = prootBinary(context)
        val loader = prootLoader(context)
        if (!proot.isFile || !proot.canExecute()) {
            error("缺少 proot 可执行文件: ${proot.absolutePath}")
        }
        if (!loader.isFile) error("缺少 proot loader: ${loader.absolutePath}")
        if (!RuntimeFiles.existsNoFollow(File(paths.rootfs, "bin/sh"))) {
            error("rootfs 未安装或已损坏，请先在设置中重新安装")
        }
        RuntimeFiles.write(context, paths)

        val argv = mutableListOf<String>()
        argv += "--kill-on-exit"
        argv += "--link2symlink"
        argv += "-0"
        argv += "-r"
        argv += paths.rootfs.absolutePath
        argv += listOf("-b", "/dev")
        argv += listOf("-b", "/proc")
        argv += listOf("-b", "/sys")
        argv += listOf("-b", "/dev/urandom:/dev/random")
        argv += listOf("-b", "${paths.resolvConf.absolutePath}:/etc/resolv.conf")
        argv += listOf("-b", "${paths.hostsFile.absolutePath}:/etc/hosts")
        argv += listOf("-b", "${paths.shm.absolutePath}:/dev/shm")
        argv += listOf("-b", "${paths.configDir.absolutePath}:/etc/alkaid0")
        argv += listOf("-b", "${paths.logDir.absolutePath}:/var/log/alkaid0")
        argv += listOf("-b", "${paths.workspace.absolutePath}:/workspace")
        argv += listOf("-w", "/workspace")
        if (prefs.bindSharedStorage && sharedStorageUsable(context)) {
            argv += listOf("-b", "${Environment.getExternalStorageDirectory().absolutePath}:/sdcard")
        }
        argv += "/bin/sh"
        argv += "-i"

        val env = System.getenv().toMutableMap()
        env["HOME"] = CONTAINER_HOME
        env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        env["TERM"] = "dumb"
        env["LANG"] = "C.UTF-8"
        env["TMPDIR"] = "/tmp"
        env["PROOT_LOADER"] = loader.absolutePath
        env["PROOT_TMP_DIR"] = paths.prootTmp.absolutePath
        if (prefs.disableSeccomp) env["PROOT_NO_SECCOMP"] = "1" else env.remove("PROOT_NO_SECCOMP")
        listOf("ANDROID_ROOT", "ANDROID_DATA", "ANDROID_STORAGE", "LD_PRELOAD", "LD_LIBRARY_PATH")
            .forEach { env.remove(it) }
        LogBus.append(LogBus.Source.LAUNCHER, "terminal: ${proot.absolutePath} (abi=$abi)")
        return Spec(proot, argv, env)
    }

    fun sharedStorageUsable(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    fun websocketUrl(server: Alkaid0Config.Server): String {
        val path = if (server.path.startsWith("/")) server.path else "/${server.path}"
        return "ws://${server.host}:${server.port}$path?key=${server.key}"
    }
}
