package top.cxykevin.alkaid0.android.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.cxykevin.alkaid0.android.Alkaid0App
import top.cxykevin.alkaid0.android.AppGraph
import top.cxykevin.alkaid0.android.core.ContainerManager
import top.cxykevin.alkaid0.android.core.LogBus

/**
 * Keeps the proot container alive in the foreground.
 *
 * Android kills background processes; a `specialUse` foreground service plus an
 * optional partial wake lock is the only supported way to keep a long-running
 * userspace process (and its ptrace supervision) alive.
 */
class Alkaid0Service : Service() {
    private lateinit var graph: AppGraph
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var observeJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var hadRun = false
    private var userStopped = false
    private var finished = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        graph = (application as Alkaid0App).graph
        goForeground("正在准备容器…")
        acquireWakeLock()
        syncOverlayKeepAlive()
        observeJob = scope.launch { observeState() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            userStopped = true
            goForeground("正在停止容器…")
            graph.container.stop()
            return START_NOT_STICKY
        }

        if (!graph.rootfs.isInstalled()) {
            LogBus.append(LogBus.Source.SYSTEM, "服务启动失败：rootfs 未安装")
            updateNotification("未安装 Alpine rootfs")
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        goForeground("正在启动 Alpine 容器…")
        graph.container.start()
        return START_STICKY
    }

    override fun onDestroy() {
        observeJob?.cancel()
        scope.cancel()
        releaseWakeLock()
        KeepAliveOverlay.hide()
        graph.repository.disconnect()
        super.onDestroy()
    }

    private suspend fun observeState() {
        graph.container.state.collect { state ->
            when (state) {
                is ContainerManager.State.Starting -> {
                    hadRun = true
                    updateNotification(state.message)
                }

                is ContainerManager.State.Running -> {
                    hadRun = true
                    updateNotification("运行中 · 127.0.0.1:${state.port}")
                }

                is ContainerManager.State.Stopping -> updateNotification(state.message)

                is ContainerManager.State.Failed -> updateNotification("启动失败：${state.message}")

                ContainerManager.State.Stopped -> {
                    updateNotification("已停止")
                    if (hadRun || userStopped) finishService()
                }
            }
        }
    }

    private suspend fun finishService() {
        if (finished) return
        finished = true
        delay(300)
        stopForegroundCompat()
        stopSelf()
    }

    private fun goForeground(text: String) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            Notifications.NOTIFICATION_ID,
            graph.notifications.build(text),
            type,
        )
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            manager.notify(Notifications.NOTIFICATION_ID, graph.notifications.build(text))
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    private fun acquireWakeLock() {
        if (!graph.prefs.keepAwake) return
        val manager = getSystemService(PowerManager::class.java) ?: return
        wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "alkaid0:container").apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun syncOverlayKeepAlive() {
        if (!graph.prefs.overlayKeepAlive) {
            KeepAliveOverlay.hide()
            return
        }
        if (!KeepAliveOverlay.show(this)) {
            LogBus.append(
                LogBus.Source.SYSTEM,
                "1px 悬浮窗保活未启用：请在系统设置中授予悬浮窗权限",
            )
        }
    }

    companion object {
        const val ACTION_START = "top.cxykevin.alkaid0.android.action.START"
        const val ACTION_STOP = "top.cxykevin.alkaid0.android.action.STOP"

        fun start(context: Context) {
            val intent = Intent(context, Alkaid0Service::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, Alkaid0Service::class.java).setAction(ACTION_STOP)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { context.stopService(Intent(context, Alkaid0Service::class.java)) }
        }
    }
}
