package top.cxykevin.alkaid0.android.api

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import top.cxykevin.alkaid0.android.Alkaid0App

/**
 * Silent access for packages already approved through [ApiAccessActivity].
 *
 * Call `contentResolver.call(Uri.parse("content://<applicationId>.api"), "get_api", null, null)`.
 * The result status is `approved`, `denied` or `pending`; approved bundles also
 * contain the WebSocket URL and FTP credentials.
 */
class ApiAccessProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != ApiAccess.METHOD_GET_API) return null
        val ctx = context ?: return null
        val pkg = ApiAccess.callerPackage(ctx, Binder.getCallingUid())
        val result = Bundle()
        if (pkg == null) {
            result.putString(ApiAccess.EXTRA_STATUS, ApiAccess.STATUS_UNKNOWN)
            return result
        }
        result.putString(ApiAccess.EXTRA_PACKAGE, pkg)
        val prefs = (ctx.applicationContext as Alkaid0App).graph.prefs
        return when {
            pkg in prefs.apiAllowedPackages -> ApiAccess.approvedBundle(ctx).apply {
                putString(ApiAccess.EXTRA_PACKAGE, pkg)
            }

            pkg in prefs.apiDeniedPackages -> result.apply {
                putString(ApiAccess.EXTRA_STATUS, ApiAccess.STATUS_DENIED)
            }

            else -> result.apply {
                putString(ApiAccess.EXTRA_STATUS, ApiAccess.STATUS_PENDING)
            }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
