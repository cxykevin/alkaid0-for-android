package top.cxykevin.alkaid0.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import top.cxykevin.alkaid0.android.Alkaid0App
import top.cxykevin.alkaid0.android.core.LogBus

/** Optional boot autostart; opt-in via Settings because it keeps a process alive. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val graph = (context.applicationContext as Alkaid0App).graph
        if (!graph.prefs.autoStartOnBoot) return
        if (!graph.rootfs.isInstalled()) return

        runCatching { Alkaid0Service.start(context) }
            .onFailure {
                LogBus.append(LogBus.Source.SYSTEM, "开机自启失败: ${it.message}")
            }
    }
}
