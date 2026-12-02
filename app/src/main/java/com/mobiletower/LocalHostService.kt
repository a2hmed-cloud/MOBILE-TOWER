package com.mobiletower

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.mutableStateOf
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.concurrent.thread

object HostState {
    val running = mutableStateOf(false)
    val address = mutableStateOf("Not running")
    val localAddress = mutableStateOf("Not running")
    val pairingCode = mutableStateOf("--------")
    val message = mutableStateOf("Host is stopped")
    val linuxInstalled = mutableStateOf(false)
    val installingLinux = mutableStateOf(false)
    val prootBundled = mutableStateOf(false)
    val runtimeModeLabel = mutableStateOf("Checking…")
    val selfTestOutput = mutableStateOf("")
    val selfTestPassed = mutableStateOf<Boolean?>(null)
}

class LocalHostService : Service() {
    private var serverSocket: ServerSocket? = null
    private var clientPool: ExecutorService? = null
    @Volatile private var serving = false
    @Volatile private var startedAt = 0L
    private val port = 8765

    private val authManager = SessionAuthManager()
    private lateinit var runtimeManager: LinuxRuntimeManager
    private lateinit var filesystemHandler: FilesystemApiHandler
    private lateinit var terminalManager: TerminalProcessManager

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Mobile Tower Host", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        AlpineInstaller.ensureWorkspaceDirs(this)
        BrowserEngineManager.init(this)
        runtimeManager = LinuxRuntimeManager.fromContext(this)
        filesystemHandler = FilesystemApiHandler(AlpineInstaller.rootfsDir(this))
        terminalManager = TerminalProcessManager(runtimeManager, AlpineInstaller.rootfsDir(this))
        refreshHostRuntimeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopHost()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else if (!serving) {
            startForeground(NOTIFICATION_ID, makeNotification("Starting Mobile Tower desktop host…"))
            val code = authManager.rotatePairingCode()
            startedAt = System.currentTimeMillis()
            HostState.pairingCode.value = code
            HostState.message.value = "Starting authenticated local desktop host"
            NotificationBus.post("Host Starting", "Local host listening on port $port")

            clientPool = Executors.newFixedThreadPool(16)
            thread(name = "mobile-tower-host") {
                try {
                    val socket = ServerSocket(port, 32, InetAddress.getByName("0.0.0.0"))
                    serverSocket = socket
                    serving = true
                    HostState.running.value = true
                    val ip = findLanAddress()
                    HostState.address.value = if (ip == null) "http://127.0.0.1:$port" else "http://$ip:$port"
                    HostState.localAddress.value = "http://127.0.0.1:$port"
                    HostState.message.value = "Host online. Connect from tablet browser with the pairing code."
                    refreshHostRuntimeState()
                    NotificationBus.post("Host Online", "Ready at ${HostState.address.value}")

                    getSystemService(NotificationManager::class.java).notify(
                        NOTIFICATION_ID, makeNotification("Active on ${HostState.address.value}")
                    )

                    while (serving) {
                        val client = try { socket.accept() } catch (_: Exception) { break }
                        clientPool?.execute { handleClient(client) }
                    }
                } catch (e: Exception) {
                    HostState.message.value = "Host failed: ${e.message ?: "port unavailable"}"
                    stopHost()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun refreshHostRuntimeState() {
        val st = runtimeManager.status()
        HostState.linuxInstalled.value = st.alpineInstalled
        HostState.prootBundled.value = st.prootBundled
        HostState.runtimeModeLabel.value = st.mode.label
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            val out = socket.getOutputStream()
            try {
                socket.soTimeout = 15_000
                val req = HttpProtocol.readRequest(socket.getInputStream()) ?: return

                // Public pairing / static login routes
                if (req.path == "/api/auth/pair" && req.method == "POST") {
                    val body = req.jsonBody()
                    val code = body.optString("code")
                    if (authManager.verifyPairingCode(code)) {
                        val token = authManager.issueSessionToken()
                        NotificationBus.post("Tablet Paired", "Authenticated desktop session opened")
                        val resp = JSONObject().put("authenticated", true).put("token", token)
                        HttpProtocol.sendJson(
                            out, "200 OK", resp,
                            mapOf("Set-Cookie" to "mt_session=$token; Path=/; HttpOnly; SameSite=Lax")
                        )
                    } else {
                        HttpProtocol.sendError(out, "401 Unauthorized", "Invalid pairing code")
                    }
                    return
                }

                if (req.path == "/api/auth/status" && req.method == "GET") {
                    val token = authManager.extractTokenFromRequest(req.headers)
                    HttpProtocol.sendJson(
                        out, "200 OK",
                        JSONObject().put("authenticated", authManager.isValidToken(token))
                    )
                    return
                }

                // Static desktop entry & assets
                if (req.path == "/" || req.path == "/index.html") {
                    val codeParam = req.queryParams["code"]
                    val cookieToken = authManager.extractTokenFromRequest(req.headers)
                    var extraHeaders = emptyMap<String, String>()
                    var authed = authManager.isValidToken(cookieToken)

                    if (!authed && authManager.verifyPairingCode(codeParam)) {
                        val newToken = authManager.issueSessionToken()
                        authed = true
                        NotificationBus.post("Session Connected", "Connected via pairing link")
                        extraHeaders = mapOf("Set-Cookie" to "mt_session=$newToken; Path=/; HttpOnly; SameSite=Lax")
                    }

                    if (authed) {
                        val html = loadAssetBytes("desktop/index.html")
                        HttpProtocol.sendBytes(out, "200 OK", "text/html; charset=utf-8", html, extraHeaders)
                    } else {
                        val pairHtml = loadAssetBytes("desktop/pair.html")
                        val status = if (!codeParam.isNullOrBlank()) "401 Unauthorized" else "200 OK"
                        HttpProtocol.sendBytes(out, status, "text/html; charset=utf-8", pairHtml)
                    }
                    return
                }

                if (req.path.startsWith("/desktop/")) {
                    val rel = req.path.removePrefix("/desktop/")
                    if (rel.contains("..") || rel.contains('\\')) {
                        HttpProtocol.sendError(out, "403 Forbidden", "Invalid asset path")
                        return
                    }
                    val bytes = try { loadAssetBytes("desktop/$rel") } catch (_: Exception) { null }
                    if (bytes == null) {
                        HttpProtocol.sendError(out, "404 Not Found", "Asset not found")
                    } else {
                        HttpProtocol.sendBytes(out, "200 OK", mimeForAsset(rel), bytes)
                    }
                    return
                }

                // Everything under /api/* requires valid authenticated session
                val token = authManager.extractTokenFromRequest(req.headers)
                if (!authManager.isValidToken(token)) {
                    HttpProtocol.sendError(out, "401 Unauthorized", "Pairing authentication required")
                    return
                }

                routeAuthenticatedApi(req, token!!, out)
            } catch (e: FilesystemSecurityException) {
                try { HttpProtocol.sendError(out, "403 Forbidden", e.message ?: "Access denied") } catch (_: Exception) {}
            } catch (e: FileNotFoundApiException) {
                try { HttpProtocol.sendError(out, "404 Not Found", e.message ?: "Not found") } catch (_: Exception) {}
            } catch (e: IllegalArgumentException) {
                try { HttpProtocol.sendError(out, "400 Bad Request", e.message ?: "Bad request") } catch (_: Exception) {}
            } catch (e: IllegalStateException) {
                try { HttpProtocol.sendError(out, "409 Conflict", e.message ?: "Conflict") } catch (_: Exception) {}
            } catch (e: Exception) {
                try { HttpProtocol.sendError(out, "500 Internal Server Error", e.message ?: "Server error") } catch (_: Exception) {}
            }
        }
    }

    private fun routeAuthenticatedApi(req: HttpRequest, token: String, out: java.io.OutputStream) {
        when {
            req.path == "/api/auth/logout" && req.method == "POST" -> {
                authManager.revokeToken(token)
                HttpProtocol.sendJson(
                    out, "200 OK", JSONObject().put("authenticated", false),
                    mapOf("Set-Cookie" to "mt_session=; Path=/; Max-Age=0; HttpOnly")
                )
            }

            req.path == "/api/system/status" && req.method == "GET" -> {
                refreshHostRuntimeState()
                val rt = runtimeManager.status()
                val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                val rootDir = AlpineInstaller.rootfsDir(this)

                val json = JSONObject()
                    .put("hostName", "${Build.MANUFACTURER} ${Build.MODEL}")
                    .put("androidVersion", "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                    .put("address", HostState.address.value)
                    .put("uptimeMs", System.currentTimeMillis() - startedAt)
                    .put("memoryTotalBytes", memInfo.totalMem)
                    .put("memoryAvailBytes", memInfo.availMem)
                    .put("storageTotalBytes", rootDir.totalSpace)
                    .put("storageFreeBytes", rootDir.usableSpace)
                    .put("installingLinux", HostState.installingLinux.value)
                    .put("installStatusMessage", HostState.message.value)
                    .put("notifications", NotificationBus.listJson())
                    .put(
                        "runtime",
                        JSONObject()
                            .put("mode", rt.mode.id)
                            .put("modeLabel", rt.mode.label)
                            .put("prootBundled", rt.prootBundled)
                            .put("prootLoaderBundled", rt.prootLoaderBundled)
                            .put("alpineInstalled", rt.alpineInstalled)
                            .put("alpineVersion", rt.alpineVersion ?: JSONObject.NULL)
                            .put("powerShellInstalled", rt.powerShellInstalled)
                            .put("shellPath", rt.shellPath)
                            .put("abis", JSONArray(rt.deviceAbis))
                            .put("details", rt.details)
                    )
                HttpProtocol.sendJson(out, "200 OK", json)
            }

            req.path == "/api/notifications/clear" && req.method == "POST" -> {
                NotificationBus.clear()
                HttpProtocol.sendJson(out, "200 OK", JSONObject().put("cleared", true))
            }

            req.path == "/api/runtime/selftest" && req.method == "POST" -> {
                val res = runtimeManager.runSelfTest()
                HostState.selfTestPassed.value = res.passed
                HostState.selfTestOutput.value = res.stdout.ifBlank { res.stderr }
                HttpProtocol.sendJson(
                    out, "200 OK",
                    JSONObject()
                        .put("command", res.command)
                        .put("passed", res.passed)
                        .put("exitCode", res.exitCode)
                        .put("stdout", res.stdout)
                        .put("stderr", res.stderr)
                        .put("durationMs", res.durationMs)
                        .put("mode", res.mode.id)
                        .put("modeLabel", res.mode.label)
                        .put("note", res.note)
                )
            }

            req.path == "/api/runtime/install-alpine" && req.method == "POST" -> {
                if (!HostState.installingLinux.value && !AlpineInstaller.isInstalled(this)) {
                    HostState.installingLinux.value = true
                    thread(name = "alpine-installer") {
                        try {
                            AlpineInstaller.install(this) { status ->
                                HostState.message.value = status
                            }
                            refreshHostRuntimeState()
                            HostState.installingLinux.value = false
                            NotificationBus.post("Alpine Installed", "Alpine ARM64 rootfs extracted and verified")
                        } catch (e: Exception) {
                            HostState.installingLinux.value = false
                            HostState.message.value = "Linux install failed: ${e.message}"
                            NotificationBus.post("Alpine Install Failed", e.message ?: "unknown error")
                        }
                    }
                }
                HttpProtocol.sendJson(
                    out, "200 OK",
                    JSONObject()
                        .put("installing", HostState.installingLinux.value)
                        .put("installed", AlpineInstaller.isInstalled(this))
                        .put("message", HostState.message.value)
                )
            }

            // Filesystem API
            req.path == "/api/files/list" && req.method == "GET" -> {
                val path = req.queryParams["path"] ?: "/home/tower"
                HttpProtocol.sendJson(out, "200 OK", filesystemHandler.listDirectory(path))
            }

            req.path == "/api/files/search" && req.method == "GET" -> {
                val path = req.queryParams["path"] ?: "/"
                val q = req.queryParams["q"] ?: ""
                HttpProtocol.sendJson(out, "200 OK", filesystemHandler.search(path, q))
            }

            req.path == "/api/files/read" && req.method == "GET" -> {
                val path = req.queryParams["path"] ?: throw IllegalArgumentException("Missing path")
                HttpProtocol.sendJson(out, "200 OK", filesystemHandler.readTextPreview(path))
            }

            req.path == "/api/files/download" && req.method == "GET" -> {
                val path = req.queryParams["path"] ?: throw IllegalArgumentException("Missing path")
                val file = filesystemHandler.resolveDownloadFile(path)
                HttpProtocol.sendFileDownload(out, file)
            }

            req.path == "/api/files/mkdir" && req.method == "POST" -> {
                val body = req.jsonBody()
                HttpProtocol.sendJson(out, "200 OK", filesystemHandler.createDirectory(body.getString("path")))
            }

            req.path == "/api/files/touch" && req.method == "POST" -> {
                val body = req.jsonBody()
                HttpProtocol.sendJson(
                    out, "200 OK",
                    filesystemHandler.createFile(body.getString("path"), body.optString("content", ""))
                )
            }

            req.path == "/api/files/write" && req.method == "POST" -> {
                val body = req.jsonBody()
                HttpProtocol.sendJson(
                    out, "200 OK",
                    filesystemHandler.writeFile(body.getString("path"), body.optString("content", ""))
                )
            }

            req.path == "/api/files/rename" && req.method == "POST" -> {
                val body = req.jsonBody()
                HttpProtocol.sendJson(
                    out, "200 OK",
                    filesystemHandler.renameEntry(body.getString("path"), body.getString("newName"))
                )
            }

            req.path == "/api/files/copy" && req.method == "POST" -> {
                val body = req.jsonBody()
                HttpProtocol.sendJson(
                    out, "200 OK",
                    filesystemHandler.copyEntry(body.getString("source"), body.getString("destination"))
                )
            }

            req.path == "/api/files/move" && req.method == "POST" -> {
                val body = req.jsonBody()
                HttpProtocol.sendJson(
                    out, "200 OK",
                    filesystemHandler.moveEntry(body.getString("source"), body.getString("destination"))
                )
            }

            req.path == "/api/files/delete" && req.method == "POST" -> {
                val body = req.jsonBody()
                HttpProtocol.sendJson(out, "200 OK", filesystemHandler.deleteEntry(body.getString("path")))
            }

            req.path == "/api/files/upload" && req.method == "POST" -> {
                val dir = req.queryParams["path"] ?: "/home/tower/Downloads"
                val filename = req.queryParams["filename"] ?: "upload.bin"
                val saved = filesystemHandler.saveUpload(dir, filename, req.body)
                NotificationBus.post("File Uploaded", "$filename saved to $dir")
                HttpProtocol.sendJson(out, "200 OK", saved)
            }

            // Terminal API
            req.path == "/api/terminal/sessions" && req.method == "GET" -> {
                val arr = JSONArray()
                terminalManager.listSessions().forEach { s ->
                    arr.put(
                        JSONObject()
                            .put("id", s.id)
                            .put("title", s.title)
                            .put("cwd", s.cwd)
                            .put("running", s.activeProcess != null)
                            .put("history", JSONArray(s.history))
                    )
                }
                HttpProtocol.sendJson(out, "200 OK", JSONObject().put("sessions", arr))
            }

            req.path == "/api/terminal/sessions" && req.method == "POST" -> {
                val body = req.jsonBody()
                val op = body.optString("action", "create")
                if (op == "close") {
                    val closed = terminalManager.closeSession(body.getString("sessionId"))
                    HttpProtocol.sendJson(out, "200 OK", JSONObject().put("closed", closed))
                } else {
                    val s = terminalManager.createSession(
                        title = body.optString("title"),
                        initialCwd = body.optString("cwd", "/home/tower")
                    )
                    HttpProtocol.sendJson(
                        out, "200 OK",
                        JSONObject().put("id", s.id).put("title", s.title).put("cwd", s.cwd)
                    )
                }
            }

            req.path == "/api/terminal/exec" && req.method == "POST" -> {
                val body = req.jsonBody()
                val sessionId = body.optString("sessionId")
                val command = body.optString("command")
                val timeoutMs = body.optLong("timeoutMs", 20_000L)
                val res = terminalManager.execute(sessionId, command, timeoutMs)
                HttpProtocol.sendJson(
                    out, "200 OK",
                    JSONObject()
                        .put("sessionId", res.sessionId)
                        .put("cwd", res.cwd)
                        .put("command", res.command)
                        .put("translatedCommand", res.translatedCommand)
                        .put("exitCode", res.exitCode)
                        .put("stdout", res.stdout)
                        .put("stderr", res.stderr)
                        .put("timedOut", res.timedOut)
                        .put("cancelled", res.cancelled)
                        .put("durationMs", res.durationMs)
                        .put("mode", res.mode.id)
                )
            }

            req.path == "/api/terminal/terminate" && req.method == "POST" -> {
                val body = req.jsonBody()
                val ok = terminalManager.terminateRunningCommand(body.getString("sessionId"))
                HttpProtocol.sendJson(out, "200 OK", JSONObject().put("terminated", ok))
            }

            req.path == "/api/terminal/complete" && req.method == "GET" -> {
                val sessionId = req.queryParams["sessionId"]
                val prefix = req.queryParams["prefix"] ?: ""
                val list = terminalManager.suggestCompletions(sessionId, prefix)
                HttpProtocol.sendJson(out, "200 OK", JSONObject().put("suggestions", JSONArray(list)))
            }

            // Browser (Android Chromium WebView) API
            req.path == "/api/browser/state" && req.method == "GET" -> {
                HttpProtocol.sendJson(out, "200 OK", BrowserEngineManager.getStateJson())
            }

            req.path == "/api/browser/frame" && req.method == "GET" -> {
                val tabId = req.queryParams["tabId"]
                val jpeg = BrowserEngineManager.captureFrameJpeg(tabId)
                if (jpeg == null) {
                    HttpProtocol.sendError(out, "503 Service Unavailable", "Browser frame unavailable")
                } else {
                    HttpProtocol.sendBytes(out, "200 OK", "image/jpeg", jpeg)
                }
            }

            req.path == "/api/browser/tab" && req.method == "POST" -> {
                val body = req.jsonBody()
                val op = body.optString("action", "create")
                val state = when (op) {
                    "create" -> BrowserEngineManager.createTab(body.optString("url").takeIf { it.isNotBlank() })
                    "select" -> BrowserEngineManager.selectTab(body.getString("tabId"))
                    "close" -> BrowserEngineManager.closeTab(body.getString("tabId"))
                    else -> throw IllegalArgumentException("Unknown tab action: $op")
                }
                HttpProtocol.sendJson(out, "200 OK", state)
            }

            req.path == "/api/browser/navigate" && req.method == "POST" -> {
                val body = req.jsonBody()
                val state = BrowserEngineManager.navigate(
                    body.optString("tabId").takeIf { it.isNotBlank() },
                    body.getString("url")
                )
                HttpProtocol.sendJson(out, "200 OK", state)
            }

            req.path == "/api/browser/action" && req.method == "POST" -> {
                val body = req.jsonBody()
                val state = BrowserEngineManager.action(
                    body.optString("tabId").takeIf { it.isNotBlank() },
                    body.getString("op")
                )
                HttpProtocol.sendJson(out, "200 OK", state)
            }

            req.path == "/api/browser/input" && req.method == "POST" -> {
                val body = req.jsonBody()
                val tabId = body.optString("tabId").takeIf { it.isNotBlank() }
                when (body.getString("type")) {
                    "click" -> BrowserEngineManager.dispatchClick(tabId, body.getDouble("x").toFloat(), body.getDouble("y").toFloat())
                    "scroll" -> BrowserEngineManager.dispatchScroll(tabId, body.optInt("dx", 0), body.optInt("dy", 0))
                    "text" -> BrowserEngineManager.dispatchTextInput(tabId, body.getString("text"), body.optBoolean("submit", false))
                    "resize" -> BrowserEngineManager.resize(body.getInt("width"), body.getInt("height"))
                    else -> throw IllegalArgumentException("Unknown input type")
                }
                HttpProtocol.sendJson(out, "200 OK", BrowserEngineManager.getStateJson())
            }

            req.path == "/api/browser/bookmark" && req.method == "POST" -> {
                val body = req.jsonBody()
                val state = if (body.optString("action") == "remove") {
                    BrowserEngineManager.removeBookmark(body.getString("id"))
                } else {
                    BrowserEngineManager.addBookmark(body.optString("title"), body.getString("url"))
                }
                HttpProtocol.sendJson(out, "200 OK", state)
            }

            else -> HttpProtocol.sendError(out, "404 Not Found", "Unknown endpoint: ${req.path}")
        }
    }

    private fun loadAssetBytes(assetPath: String): ByteArray =
        assets.open(assetPath).use { it.readBytes() }

    private fun mimeForAsset(path: String): String = when {
        path.endsWith(".html") -> "text/html; charset=utf-8"
        path.endsWith(".css") -> "text/css; charset=utf-8"
        path.endsWith(".js") -> "application/javascript; charset=utf-8"
        path.endsWith(".svg") -> "image/svg+xml"
        path.endsWith(".json") -> "application/json; charset=utf-8"
        path.endsWith(".png") -> "image/png"
        else -> "application/octet-stream"
    }

    private fun stopHost() {
        serving = false
        authManager.clearSessions()
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        try { clientPool?.shutdownNow() } catch (_: Exception) {}
        clientPool = null
        HostState.running.value = false
        HostState.address.value = "Not running"
        HostState.localAddress.value = "Not running"
        HostState.pairingCode.value = "--------"
        HostState.message.value = "Host is stopped"
    }

    override fun onDestroy() {
        stopHost()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun findLanAddress(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }?.hostAddress
    } catch (_: Exception) { null }

    private fun makeNotification(message: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Mobile Tower")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)
            .build()

    companion object {
        const val ACTION_START = "com.mobiletower.action.START"
        const val ACTION_STOP = "com.mobiletower.action.STOP"
        private const val CHANNEL_ID = "mobile_tower_host"
        private const val NOTIFICATION_ID = 8765
    }
}
