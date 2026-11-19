package top.cxykevin.alkaid0.android.api

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import top.cxykevin.alkaid0.android.Alkaid0App

/**
 * Consent screen for other apps that want the local alkaid0 API/FTP credentials.
 *
 * The caller package comes from Android's calling UID/package, not from an
 * intent extra, so a different app cannot impersonate an approved package.
 * Once approved, later launches finish immediately without showing UI.
 */
class ApiAccessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val caller = callingPackage
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) launchedFromPackage else null
        if (caller.isNullOrBlank() || caller == packageName) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }

        val app = application as Alkaid0App
        val prefs = app.graph.prefs
        when {
            caller in prefs.apiAllowedPackages -> deliver(caller)
            caller in prefs.apiDeniedPackages -> {
                setResult(Activity.RESULT_CANCELED)
                finish()
            }

            else -> ask(caller)
        }
    }

    private fun ask(pkg: String) {
        val label = runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)

        AlertDialog.Builder(this)
            .setTitle("API 访问请求")
            .setMessage("$label\n$pkg\n\n请求使用本机 alkaid0 API 与 FTP 服务。\n允许后将永久放行，可在应用内“应用 API 授权”页面吊销。")
            .setCancelable(false)
            .setPositiveButton("永久允许") { _, _ ->
                (application as Alkaid0App).graph.prefs.setApiDecision(pkg, true)
                deliver(pkg)
            }
            .setNegativeButton("拒绝") { _, _ ->
                (application as Alkaid0App).graph.prefs.setApiDecision(pkg, false)
                setResult(Activity.RESULT_CANCELED)
                finish()
            }
            .show()
    }

    private fun deliver(pkg: String) {
        val data = ApiAccess.approvedBundle(this).apply {
            putString(ApiAccess.EXTRA_PACKAGE, pkg)
        }
        setResult(Activity.RESULT_OK, Intent().putExtras(data))
        finish()
    }
}
