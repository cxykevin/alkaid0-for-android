package top.cxykevin.alkaid0.android.core

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.security.SecureRandom

class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("alkaid0-android", Context.MODE_PRIVATE)

    /** Random WebSocket token; mirrored into config.json so both sides always agree. */
    var serverKey: String
        get() = sp.getString(KEY_SERVER_KEY, null) ?: newKey().also { sp.edit { putString(KEY_SERVER_KEY, it) } }
        set(value) = sp.edit { putString(KEY_SERVER_KEY, value) }

    var serverPort: Int
        get() = sp.getInt(KEY_SERVER_PORT, DEFAULT_PORT)
        set(value) = sp.edit { putInt(KEY_SERVER_PORT, value) }

    var autoStartOnBoot: Boolean
        get() = sp.getBoolean(KEY_AUTO_START, false)
        set(value) = sp.edit { putBoolean(KEY_AUTO_START, value) }

    var autoRestart: Boolean
        get() = sp.getBoolean(KEY_AUTO_RESTART, true)
        set(value) = sp.edit { putBoolean(KEY_AUTO_RESTART, value) }

    var keepAwake: Boolean
        get() = sp.getBoolean(KEY_KEEP_AWAKE, true)
        set(value) = sp.edit { putBoolean(KEY_KEEP_AWAKE, value) }

    /** Adds a 1x1 transparent overlay window; requires SYSTEM_ALERT_WINDOW. */
    var overlayKeepAlive: Boolean
        get() = sp.getBoolean(KEY_OVERLAY_KEEP_ALIVE, false)
        set(value) = sp.edit { putBoolean(KEY_OVERLAY_KEEP_ALIVE, value) }

    var bindSharedStorage: Boolean
        get() = sp.getBoolean(KEY_BIND_SDCARD, false)
        set(value) = sp.edit { putBoolean(KEY_BIND_SDCARD, value) }

    val apiAllowedPackages: Set<String>
        get() = sp.getStringSet(KEY_API_ALLOWED, emptySet())?.toSet() ?: emptySet()

    val apiDeniedPackages: Set<String>
        get() = sp.getStringSet(KEY_API_DENIED, emptySet())?.toSet() ?: emptySet()

    fun setApiDecision(pkg: String, allowed: Boolean) {
        val allowedSet = apiAllowedPackages.toMutableSet()
        val deniedSet = apiDeniedPackages.toMutableSet()
        if (allowed) {
            allowedSet += pkg
            deniedSet -= pkg
        } else {
            deniedSet += pkg
            allowedSet -= pkg
        }
        sp.edit {
            putStringSet(KEY_API_ALLOWED, allowedSet)
            putStringSet(KEY_API_DENIED, deniedSet)
        }
    }

    fun revokeApiPackage(pkg: String) {
        val allowedSet = apiAllowedPackages.toMutableSet()
        val deniedSet = apiDeniedPackages.toMutableSet()
        allowedSet -= pkg
        deniedSet -= pkg
        sp.edit {
            putStringSet(KEY_API_ALLOWED, allowedSet)
            putStringSet(KEY_API_DENIED, deniedSet)
        }
    }

    var disableSeccomp: Boolean
        get() = sp.getBoolean(KEY_DISABLE_SECCOMP, false)
        set(value) = sp.edit { putBoolean(KEY_DISABLE_SECCOMP, value) }

    var installedRootfsTag: String?
        get() = sp.getString(KEY_ROOTFS_TAG, null)
        set(value) = sp.edit { putString(KEY_ROOTFS_TAG, value) }

    var lastSessionId: String?
        get() = sp.getString(KEY_LAST_SESSION, null)
        set(value) = sp.edit { putString(KEY_LAST_SESSION, value) }

    var lastSessionTitle: String
        get() = sp.getString(KEY_LAST_SESSION_TITLE, "") ?: ""
        set(value) = sp.edit { putString(KEY_LAST_SESSION_TITLE, value) }

    var onboardingDone: Boolean
        get() = sp.getBoolean(KEY_ONBOARDING, false)
        set(value) = sp.edit { putBoolean(KEY_ONBOARDING, value) }

    fun regenerateServerKey(): String = newKey().also { serverKey = it }

    companion object {
        const val DEFAULT_PORT = 7433

        private const val KEY_SERVER_KEY = "server_key"
        private const val KEY_SERVER_PORT = "server_port"
        private const val KEY_AUTO_START = "auto_start"
        private const val KEY_AUTO_RESTART = "auto_restart"
        private const val KEY_KEEP_AWAKE = "keep_awake"
        private const val KEY_OVERLAY_KEEP_ALIVE = "overlay_keep_alive"
        private const val KEY_BIND_SDCARD = "bind_sdcard"
        private const val KEY_API_ALLOWED = "api_allowed_packages"
        private const val KEY_API_DENIED = "api_denied_packages"
        private const val KEY_DISABLE_SECCOMP = "disable_seccomp"
        private const val KEY_ROOTFS_TAG = "rootfs_tag"
        private const val KEY_LAST_SESSION = "last_session"
        private const val KEY_LAST_SESSION_TITLE = "last_session_title"
        private const val KEY_ONBOARDING = "onboarding_done"

        private fun newKey(): String {
            val bytes = ByteArray(24)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
