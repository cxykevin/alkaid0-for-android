package top.cxykevin.alkaid0.android.api

import android.content.Context
import android.os.Bundle
import top.cxykevin.alkaid0.android.Alkaid0App
import top.cxykevin.alkaid0.android.core.FtpServer
import top.cxykevin.alkaid0.android.core.ProotCommand

/**
 * Shared payload for the ACP WebSocket and the local FTP server.
 *
 * Other apps identify themselves through the Android calling UID/package, so
 * the approval decision can be bound to a package name rather than a spoofable
 * intent extra.
 */
object ApiAccess {
    const val ACTION_REQUEST = "top.cxykevin.alkaid0.android.action.REQUEST_API"
    const val EXTRA_PACKAGE = "package"
    const val EXTRA_STATUS = "status"
    const val EXTRA_WS_URL = "ws_url"
    const val EXTRA_API_KEY = "api_key"
    const val EXTRA_FTP_HOST = "ftp_host"
    const val EXTRA_FTP_PORT = "ftp_port"
    const val EXTRA_FTP_USER = "ftp_user"
    const val EXTRA_FTP_PASSWORD = "ftp_password"

    const val STATUS_APPROVED = "approved"
    const val STATUS_DENIED = "denied"
    const val STATUS_PENDING = "pending"
    const val STATUS_UNKNOWN = "unknown"

    const val METHOD_GET_API = "get_api"

    fun callerPackage(context: Context, uid: Int): String? {
        val manager = context.packageManager
        return manager.getPackagesForUid(uid)?.firstOrNull()
    }

    fun approvedBundle(context: Context): Bundle {
        val graph = (context.applicationContext as Alkaid0App).graph
        val server = runCatching { graph.config.server() }.getOrNull()
        val key = server?.key?.trim().orEmpty().takeUnless { it == "missing" }.orEmpty()
        return Bundle().apply {
            putString(EXTRA_STATUS, STATUS_APPROVED)
            putString(EXTRA_WS_URL, server?.let { ProotCommand.websocketUrl(it) }.orEmpty())
            putString(EXTRA_API_KEY, key)
            putString(EXTRA_FTP_HOST, "127.0.0.1")
            putInt(EXTRA_FTP_PORT, FtpServer.PORT)
            putString(EXTRA_FTP_USER, FtpServer.USERNAME)
            putString(EXTRA_FTP_PASSWORD, key.ifBlank { FtpServer.DEFAULT_PASSWORD })
        }
    }
}
