package top.cxykevin.alkaid0.android.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * The classic "1px overlay" keep-alive.
 *
 * A transparent 1x1 window is attached to the system window manager. Some OEM
 * battery managers treat a process with a visible overlay as foreground and
 * are less aggressive about killing it. The window is not focusable and not
 * touchable, so it cannot interfere with the UI.
 *
 * Must be called from the main thread.
 */
object KeepAliveOverlay {
    private var view: View? = null
    private var windowManager: WindowManager? = null

    fun show(context: Context): Boolean {
        if (view != null) return true
        if (!Settings.canDrawOverlays(context)) return false

        // The overlay can outlive the activity that enabled it; never retain an
        // Activity context in a system window.
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(WindowManager::class.java) ?: return false
        val overlay = View(appContext).apply { setBackgroundColor(Color.TRANSPARENT) }
        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }

        return runCatching {
            manager.addView(overlay, params)
            view = overlay
            windowManager = manager
            true
        }.getOrDefault(false)
    }

    fun hide() {
        val overlay = view ?: return
        runCatching { windowManager?.removeView(overlay) }
        view = null
        windowManager = null
    }

    val isShowing: Boolean
        get() = view != null
}
