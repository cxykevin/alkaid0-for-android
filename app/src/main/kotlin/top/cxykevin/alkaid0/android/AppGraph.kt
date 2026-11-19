package top.cxykevin.alkaid0.android

import android.content.Context
import top.cxykevin.alkaid0.android.core.Alkaid0Config
import top.cxykevin.alkaid0.android.core.AppPaths
import top.cxykevin.alkaid0.android.core.ChatController
import top.cxykevin.alkaid0.android.core.ContainerManager
import top.cxykevin.alkaid0.android.core.FtpServer
import top.cxykevin.alkaid0.android.core.LogBus
import top.cxykevin.alkaid0.android.core.Prefs
import top.cxykevin.alkaid0.android.core.RootfsManager
import top.cxykevin.alkaid0.android.core.acp.AcpRepository
import top.cxykevin.alkaid0.android.service.Notifications

/** Manual dependency graph; the app is small enough that a DI framework adds nothing. */
class AppGraph(context: Context) {
    val prefs = Prefs(context)
    val paths = AppPaths(context)
    val config = Alkaid0Config(paths)
    val rootfs = RootfsManager(context, paths, prefs)
    val container = ContainerManager(context, paths, prefs, config, rootfs)
    val repository = AcpRepository(config, prefs, BuildConfig.VERSION_NAME)
    val chat = ChatController(repository, prefs)
    val notifications = Notifications(context)
    val ftp = FtpServer(paths.workspace, { config.server().key }) { message ->
        LogBus.append(LogBus.Source.SYSTEM, message)
    }

    init {
        runCatching {
            paths.ensureBaseDirs()
            LogBus.initialize(paths.launcherLog)
            notifications.ensureChannel()
            ftp.start()
            if (rootfs.isInstalled()) {
                // config.json is created by alkaid0 itself on first start; the
                // app only reads it (API key display).
                LogBus.append(LogBus.Source.LAUNCHER, "rootfs ready: ${prefs.installedRootfsTag}")
            }
        }.onFailure {
            LogBus.append(LogBus.Source.SYSTEM, "初始化失败: ${it.message}")
        }
    }
}
