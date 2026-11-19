package top.cxykevin.alkaid0.android.core

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Minimal local-only FTP server.
 *
 * It is intentionally bound to 127.0.0.1:7421: it exists so tools on the same
 * device (including adb-forwarded clients) can exchange files with the app
 * workspace without exposing anything to the LAN.
 */
class FtpServer(
    private val root: File,
    private val passwordProvider: () -> String,
    private val onLog: (String) -> Unit = {},
) {
    private val running = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "alkaid0-ftp").apply { isDaemon = true }
    }
    private var serverSocket: ServerSocket? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        try {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(LOOPBACK, PORT), 8)
            serverSocket = socket
            executor.execute { acceptLoop(socket) }
            onLog("FTP 服务已启动: ftp://alkaid0@127.0.0.1:$PORT (root=${root.absolutePath})")
        } catch (e: Exception) {
            running.set(false)
            onLog("FTP 启动失败: ${e.message}")
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        executor.shutdownNow()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get() && !socket.isClosed) {
            try {
                val client = socket.accept()
                if (!client.inetAddress.isLoopbackAddress) {
                    runCatching { client.close() }
                    continue
                }
                executor.execute { Session(client).run() }
            } catch (_: Exception) {
                if (running.get()) continue else break
            }
        }
    }

    private fun password(): String {
        val key = runCatching { passwordProvider() }.getOrNull()?.trim().orEmpty()
        return if (key.isNotBlank() && key != "missing") key else DEFAULT_PASSWORD
    }

    private inner class Session(private val socket: Socket) : Runnable {
        private val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
        private val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)
        private var user: String? = null
        private var authenticated = false
        private var cwd = "/"
        private var passive: ServerSocket? = null
        private var renameFrom: File? = null
        private var restOffset = 0L

        override fun run() {
            socket.soTimeout = 0
            reply("220 Alkaid0 FTP ready")
            try {
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) continue
                    val split = line.indexOf(' ')
                    val command = (if (split < 0) line else line.substring(0, split)).uppercase(Locale.US)
                    val argument = if (split < 0) "" else line.substring(split + 1)
                    if (!handle(command, argument)) break
                }
            } catch (_: Exception) {
                // Client disconnected.
            } finally {
                runCatching { passive?.close() }
                runCatching { socket.close() }
            }
        }

        private fun handle(command: String, argument: String): Boolean {
            when (command) {
                "USER" -> {
                    user = argument.trim()
                    reply("331 Password required")
                }

                "PASS" -> {
                    val ok = user == USERNAME && argument == password()
                    authenticated = ok
                    reply(if (ok) "230 Login successful" else "530 Login incorrect")
                }

                "QUIT" -> {
                    reply("221 Bye")
                    return false
                }

                "NOOP" -> reply("200 OK")
                "SYST" -> reply("215 UNIX Type: L8")
                "FEAT" -> reply(
                    "211-Features:",
                    " UTF8",
                    " EPSV",
                    " PASV",
                    " SIZE",
                    " MDTM",
                    "211 End",
                )

                "OPTS" -> reply("200 OK")
                "TYPE" -> reply("200 Type set")
                "MODE" -> reply("200 Mode set")
                "STRU" -> reply("200 Structure set")
                "ALLO" -> reply("202 No storage allocation necessary")
                "ABOR" -> reply("226 Abort successful")
                "AUTH" -> reply("502 TLS not supported")
                "PBSZ", "PROT" -> reply("200 OK")
                "PORT" -> reply("502 Active mode not supported; use PASV")
                "HELP" -> reply("214 Commands: USER PASS PWD CWD CDUP TYPE PASV EPSV LIST NLST RETR STOR SIZE MDTM DELE MKD RMD RNFR RNTO QUIT")
            }

            if (command in setOf(
                    "USER", "PASS", "NOOP", "SYST", "FEAT", "OPTS", "TYPE", "MODE", "STRU",
                    "ALLO", "ABOR", "AUTH", "PBSZ", "PROT", "PORT", "HELP",
                )
            ) {
                return true
            }

            if (!authenticated && command !in setOf("USER", "PASS", "QUIT", "NOOP", "SYST", "FEAT", "OPTS", "AUTH", "PBSZ", "PROT")) {
                reply("530 Please login with USER and PASS")
                return true
            }

            when (command) {
                "PWD", "XPWD" -> reply("257 \"$cwd\" is current directory")
                "CWD", "XCWD" -> changeDirectory(argument)
                "CDUP", "XCUP" -> changeDirectory("..")
                "PASV" -> enterPassive()
                "EPSV" -> enterExtendedPassive()
                "LIST" -> list(argument, namesOnly = false)
                "NLST" -> list(argument, namesOnly = true)
                "RETR" -> retrieve(argument)
                "STOR" -> store(argument)
                "APPE" -> store(argument, append = true)
                "SIZE" -> size(argument)
                "MDTM" -> modifiedTime(argument)
                "DELE" -> delete(argument)
                "MKD", "XMKD" -> makeDirectory(argument)
                "RMD", "XRMD" -> removeDirectory(argument)
                "RNFR" -> renameFile(argument)
                "RNTO" -> renameTo(argument)
                "REST" -> {
                    restOffset = argument.toLongOrNull()?.coerceAtLeast(0) ?: 0
                    reply("350 Restart position accepted")
                }

                "USER", "PASS", "QUIT", "NOOP", "SYST", "FEAT", "OPTS", "TYPE", "MODE", "STRU",
                "ALLO", "ABOR", "AUTH", "PBSZ", "PROT", "PORT", "HELP",
                -> Unit

                else -> reply("502 Command not implemented")
            }
            return true
        }

        private fun changeDirectory(path: String) {
            val dir = runCatching { resolve(path) }.getOrNull()
            if (dir == null || !dir.isDirectory) {
                reply("550 Directory not found")
                return
            }
            cwd = "/" + dir.relativeTo(root).path.replace(File.separatorChar, '/').trim('/')
            if (cwd.isEmpty()) cwd = "/"
            reply("250 Directory changed to $cwd")
        }

        private fun enterPassive() {
            val port = openPassive() ?: return
            reply("227 Entering Passive Mode (127,0,0,1,${port / 256},${port % 256})")
        }

        private fun enterExtendedPassive() {
            val port = openPassive() ?: return
            reply("229 Entering Extended Passive Mode (|||$port|)")
        }

        private fun openPassive(): Int? {
            closePassive()
            return runCatching {
                val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
                socket.soTimeout = DATA_TIMEOUT_MS
                passive = socket
                socket.localPort
            }.getOrElse {
                reply("425 Cannot open passive port")
                null
            }
        }

        private fun closePassive() {
            runCatching { passive?.close() }
            passive = null
        }

        private fun acceptData(): Socket? {
            val server = passive ?: run {
                reply("425 Use PASV or EPSV first")
                return null
            }
            passive = null
            return try {
                server.accept().also { it.soTimeout = DATA_TIMEOUT_MS }
            } catch (_: SocketTimeoutException) {
                reply("425 Data connection timed out")
                null
            } catch (e: Exception) {
                reply("425 ${e.message ?: "Data connection failed"}")
                null
            } finally {
                runCatching { server.close() }
            }
        }

        private fun list(argument: String, namesOnly: Boolean) {
            // Clients commonly send "LIST -la"; ignore option tokens.
            val target = argument.split(' ').filter { it.isNotBlank() && !it.startsWith("-") }.joinToString(" ").trim()
            val dir = if (target.isBlank()) runCatching { resolve(".") }.getOrNull()
            else runCatching { resolve(target) }.getOrNull()
            if (dir == null || !dir.isDirectory) {
                reply("550 Directory not found")
                return
            }
            reply("150 Opening data connection")
            val data = acceptData() ?: return
            runCatching {
                val out = PrintWriter(OutputStreamWriter(data.getOutputStream(), StandardCharsets.UTF_8), true)
                val files = dir.listFiles()?.sortedBy { it.name.lowercase(Locale.US) } ?: emptyList()
                val format = SimpleDateFormat("MMM dd HH:mm", Locale.US)
                files.forEach { file ->
                    if (namesOnly) {
                        out.print(file.name + "\r\n")
                    } else {
                        val type = if (file.isDirectory) "d" else "-"
                        val size = if (file.isDirectory) 0 else file.length()
                        out.print(
                            "$type" + "rwxr-xr-x 1 alkaid0 alkaid0 $size " +
                                "${format.format(Date(file.lastModified()))} ${file.name}" +
                                (if (file.isDirectory) "/" else "") + "\r\n",
                        )
                    }
                }
                out.flush()
                reply("226 Transfer complete")
            }.onFailure {
                reply("426 Transfer failed: ${it.message}")
            }
            runCatching { data.close() }
        }

        private fun retrieve(argument: String) {
            val file = runCatching { resolve(argument) }.getOrNull()
            if (file == null || !file.isFile) {
                reply("550 File not found")
                return
            }
            reply("150 Opening data connection")
            val data = acceptData() ?: return
            runCatching {
                java.io.RandomAccessFile(file, "r").use { raf ->
                    raf.seek(restOffset.coerceAtMost(raf.length()))
                    data.getOutputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = raf.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                        output.flush()
                    }
                }
                reply("226 Transfer complete")
            }.onFailure {
                reply("426 Transfer failed: ${it.message}")
            }
            restOffset = 0
            runCatching { data.close() }
        }

        private fun store(argument: String, append: Boolean = false) {
            val file = runCatching { resolve(argument) }.getOrNull()
            if (file == null) {
                reply("550 Invalid path")
                return
            }
            file.parentFile?.mkdirs()
            reply("150 Opening data connection")
            val data = acceptData() ?: return
            runCatching {
                data.getInputStream().use { input ->
                    java.io.FileOutputStream(file, append).use { output -> input.copyTo(output) }
                }
                reply("226 Transfer complete")
            }.onFailure {
                reply("426 Transfer failed: ${it.message}")
            }
            runCatching { data.close() }
        }

        private fun size(argument: String) {
            val file = runCatching { resolve(argument) }.getOrNull()
            if (file == null || !file.isFile) reply("550 File not found") else reply("213 ${file.length()}")
        }

        private fun modifiedTime(argument: String) {
            val file = runCatching { resolve(argument) }.getOrNull()
            if (file == null) {
                reply("550 File not found")
                return
            }
            val format = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
            reply("213 ${format.format(Date(file.lastModified()))}")
        }

        private fun delete(argument: String) {
            val file = runCatching { resolve(argument) }.getOrNull()
            if (file == null || !file.isFile || !file.delete()) reply("550 Delete failed") else reply("250 Deleted")
        }

        private fun makeDirectory(argument: String) {
            val dir = runCatching { resolve(argument) }.getOrNull()
            if (dir == null || !dir.mkdirs()) reply("550 Create directory failed") else reply("257 \"$argument\" created")
        }

        private fun removeDirectory(argument: String) {
            val dir = runCatching { resolve(argument) }.getOrNull()
            if (dir == null || !dir.isDirectory || !dir.delete()) reply("550 Remove directory failed") else reply("250 Removed")
        }

        private fun renameFile(argument: String) {
            val file = runCatching { resolve(argument) }.getOrNull()
            if (file == null || !file.exists()) {
                reply("550 File not found")
            } else {
                renameFrom = file
                reply("350 Ready for RNTO")
            }
        }

        private fun renameTo(argument: String) {
            val from = renameFrom
            val to = runCatching { resolve(argument) }.getOrNull()
            if (from == null || to == null || !from.renameTo(to)) {
                reply("550 Rename failed")
            } else {
                reply("250 Renamed")
            }
            renameFrom = null
        }

        private fun resolve(path: String): File {
            val combined = if (path.startsWith("/")) path else "$cwd/$path"
            val parts = ArrayDeque<String>()
            combined.split('/').forEach { part ->
                when (part) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeLast()
                    else -> parts.addLast(part)
                }
            }
            val file = File(root, parts.joinToString(File.separator)).canonicalFile
            val base = root.canonicalFile
            if (file != base && !file.path.startsWith(base.path + File.separator)) {
                throw IllegalArgumentException("Path escapes FTP root")
            }
            return file
        }

        private fun reply(vararg lines: String) {
            lines.forEach { writer.print("$it\r\n") }
            writer.flush()
        }
    }

    companion object {
        const val PORT = 7421
        const val USERNAME = "alkaid0"
        const val DEFAULT_PASSWORD = "alkaid0"

        private const val DATA_TIMEOUT_MS = 15_000
        private val LOOPBACK: InetAddress = InetAddress.getByName("127.0.0.1")
    }
}
