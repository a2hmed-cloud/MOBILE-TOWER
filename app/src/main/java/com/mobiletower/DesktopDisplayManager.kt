package com.mobiletower

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class SeamlessAppSession(
    val sessionId: String,
    val title: String,
    val target: String,
    val displayNum: Int,
    val vncPort: Int,
    @Volatile var width: Int,
    @Volatile var height: Int,
    @Volatile var xvncProcess: Process? = null,
    @Volatile var wmProcess: Process? = null,
    @Volatile var appProcess: Process? = null,
    @Volatile var appExited: Boolean = false,
    @Volatile var appExitCode: Int? = null,
    val isWindowsBinary: Boolean = false,
    val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
) {
    val displayString: String get() = ":$displayNum"
    val isDisplayAlive: Boolean get() = xvncProcess?.isAlive == true
    val isAppAlive: Boolean get() = appProcess?.isAlive == true
}

class DesktopDisplayManager(
    private val runtimeManager: LinuxRuntimeManager,
    private val desktopRootfsDir: File
) {
    companion object {
        const val DEFAULT_DISPLAY = ":1"
        const val DEFAULT_VNC_PORT = 5901
        private const val SEAMLESS_MIN_DISPLAY = 10
        private const val SEAMLESS_MAX_DISPLAY = 29
        private const val MAX_LOG_LINES = 250

        fun fromContext(context: Context, runtimeManager: LinuxRuntimeManager): DesktopDisplayManager {
            return DesktopDisplayManager(
                runtimeManager = runtimeManager,
                desktopRootfsDir = UbuntuDesktopInstaller.rootfsDir(context)
            )
        }

        fun shellQuote(value: String): String =
            "'" + value.replace("'", "'\"'\"'") + "'"

        fun sanitizeSessionId(raw: String): String {
            val cleaned = raw.trim().replace(Regex("""[^a-zA-Z0-9_-]"""), "_")
            return cleaned.take(48).ifEmpty { "app" }
        }

        fun buildWindowsLaunchCommand(filePath: String): String {
            val lower = filePath.lowercase()
            val quoted = shellQuote(filePath)
            val wineBin = "wine"
            return if (lower.endsWith(".msi")) {
                "$wineBin msiexec /i $quoted"
            } else if (lower.endsWith(".bat") || lower.endsWith(".cmd")) {
                "$wineBin cmd /c $quoted"
            } else {
                "$wineBin $quoted"
            }
        }
    }

    private val lock = Any()
    private var xvncProcess: Process? = null
    private var desktopSessionProcess: Process? = null
    @Volatile private var currentWidth = 1280
    @Volatile private var currentHeight = 720
    @Volatile private var activeDesktopMode = "XFCE4"
    private val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val appSessions = ConcurrentHashMap<String, SeamlessAppSession>()

    fun isUbuntuInstalled(): Boolean = UbuntuDesktopInstaller.isInstalled(desktopRootfsDir)

    fun isVncServerInstalled(): Boolean = listOf(
        "usr/bin/Xvnc",
        "usr/bin/Xtigervnc",
        "usr/bin/vncserver"
    ).any { File(desktopRootfsDir, it).exists() }

    fun isDesktopSessionInstalled(): Boolean = listOf(
        "usr/bin/xfce4-session",
        "usr/bin/startxfce4",
        "usr/bin/openbox-session"
    ).any { File(desktopRootfsDir, it).exists() }

    fun isBox64Installed(): Boolean = listOf(
        "usr/local/bin/box64",
        "usr/bin/box64"
    ).any { File(desktopRootfsDir, it).exists() }

    fun isWineInstalled(): Boolean = listOf(
        "usr/local/bin/wine",
        "opt/wine-wow64/bin/wine",
        "usr/bin/wine",
        "usr/bin/wine64"
    ).any { File(desktopRootfsDir, it).exists() }

    fun isFirefoxInstalled(): Boolean {
        if (File(desktopRootfsDir, "usr/lib/firefox/firefox").exists() ||
            File(desktopRootfsDir, "usr/bin/firefox-esr").exists()
        ) return true
        val ff = File(desktopRootfsDir, "usr/bin/firefox")
        if (!ff.exists()) return false
        return try {
            if (ff.length() < 8192L) !ff.readText().contains("snap install firefox") else true
        } catch (_: Exception) {
            true
        }
    }

    fun isRunning(): Boolean = synchronized(lock) {
        xvncProcess?.isAlive == true && isTcpPortOpen(DEFAULT_VNC_PORT)
    }

    fun statusJson(): JSONObject {
        val prootReady = runtimeManager.isProotBundled()
        val ubuntuOk = isUbuntuInstalled()
        val vncOk = isVncServerInstalled()
        val xfceOk = isDesktopSessionInstalled()
        val box64Ok = isBox64Installed()
        val wineOk = isWineInstalled()
        val firefoxOk = isFirefoxInstalled()
        val running = isRunning()

        return JSONObject()
            .put("prootBundled", prootReady)
            .put("ubuntuInstalled", ubuntuOk)
            .put("ubuntuVersion", UbuntuDesktopInstaller.installedVersion(desktopRootfsDir) ?: JSONObject.NULL)
            .put("vncInstalled", vncOk)
            .put("desktopSessionInstalled", xfceOk)
            .put("box64Installed", box64Ok)
            .put("wineInstalled", wineOk)
            .put("firefoxInstalled", firefoxOk)
            .put("running", running)
            .put("display", DEFAULT_DISPLAY)
            .put("vncPort", DEFAULT_VNC_PORT)
            .put("width", currentWidth)
            .put("height", currentHeight)
            .put("sessionType", activeDesktopMode)
            .put("wsPath", "/ws/vnc")
            .put("logs", JSONArray(getLogs()))
    }

    fun getLogs(): List<String> = synchronized(logs) { logs.toList() }

    fun clearLogs() = synchronized(logs) { logs.clear() }

    private fun appendLog(line: String) {
        val trimmed = line.trimEnd()
        if (trimmed.isEmpty()) return
        synchronized(logs) {
            logs.add(trimmed)
            while (logs.size > MAX_LOG_LINES) logs.removeAt(0)
        }
    }

    @Synchronized
    fun startDisplay(width: Int = 1280, height: Int = 720): JSONObject {
        val safeW = width.coerceIn(640, 1920)
        val safeH = height.coerceIn(480, 1200)
        if (isRunning() && currentWidth == safeW && currentHeight == safeH) {
            return statusJson()
        }
        stopDisplay()

        if (!runtimeManager.isProotBundled()) {
            throw IllegalStateException("PRoot native binary (libproot.so) is required to start the X11/VNC desktop.")
        }
        if (!isUbuntuInstalled()) {
            throw IllegalStateException("Install 'Ubuntu 24.04 ARM64 Desktop Base' from Package Manager first.")
        }
        if (!isVncServerInstalled()) {
            throw IllegalStateException("Install 'X11 + TigerVNC + XFCE4 Desktop' from Package Manager first.")
        }

        currentWidth = safeW
        currentHeight = safeH
        appendLog("Starting Xvnc display $DEFAULT_DISPLAY (${safeW}x${safeH}) on 127.0.0.1:$DEFAULT_VNC_PORT…")

        // Clean stale X locks inside tmp before starting
        val tmpDir = File(desktopRootfsDir, "tmp").apply { mkdirs() }
        File(tmpDir, ".X1-lock").delete()
        File(tmpDir, ".X11-unix/X1").delete()
        File(tmpDir, ".X11-unix").mkdirs()

        val xvncBin = when {
            File(desktopRootfsDir, "usr/bin/Xvnc").exists() -> "/usr/bin/Xvnc"
            File(desktopRootfsDir, "usr/bin/Xtigervnc").exists() -> "/usr/bin/Xtigervnc"
            else -> throw IllegalStateException("Xvnc binary not found inside desktop rootfs.")
        }

        val xvncPb = runtimeManager.buildDesktopProotProcessBuilder(
            guestWorkDir = "/home/tower",
            args = listOf(
                xvncBin,
                DEFAULT_DISPLAY,
                "-geometry", "${safeW}x${safeH}",
                "-depth", "24",
                "-rfbport", DEFAULT_VNC_PORT.toString(),
                "-SecurityTypes", "None",
                "-AlwaysShared",
                "-AcceptPointerEvents",
                "-AcceptKeyEvents",
                "-localhost", "yes"
            ),
            extraEnv = mapOf("DISPLAY" to DEFAULT_DISPLAY)
        ).apply { redirectErrorStream(true) }

        val xvncProc = xvncPb.start()
        xvncProcess = xvncProc
        streamProcessLogs("Xvnc", xvncProc)

        val deadline = System.currentTimeMillis() + 8_000L
        var portUp = false
        while (System.currentTimeMillis() < deadline && xvncProc.isAlive) {
            if (isTcpPortOpen(DEFAULT_VNC_PORT)) {
                portUp = true
                break
            }
            Thread.sleep(150)
        }
        if (!portUp) {
            stopDisplay()
            throw IllegalStateException("Xvnc failed to bind port $DEFAULT_VNC_PORT. Check Display Logs for details.")
        }

        val sessionCmd = when {
            File(desktopRootfsDir, "usr/bin/startxfce4").exists() -> {
                activeDesktopMode = "XFCE4"
                "dbus-launch --exit-with-session startxfce4"
            }
            File(desktopRootfsDir, "usr/bin/openbox-session").exists() -> {
                activeDesktopMode = "Openbox"
                "dbus-launch --exit-with-session openbox-session"
            }
            else -> {
                activeDesktopMode = "X11 Basic"
                "xsetroot -solid '#1e293b' && exec sleep infinity"
            }
        }

        val sessionPb = runtimeManager.buildDesktopProotProcessBuilder(
            guestWorkDir = "/home/tower",
            args = listOf("/bin/sh", "-c", sessionCmd),
            extraEnv = mapOf(
                "DISPLAY" to DEFAULT_DISPLAY,
                "LIBGL_ALWAYS_SOFTWARE" to "1",
                "NO_AT_BRIDGE" to "1",
                "GDK_BACKEND" to "x11",
                "MOZ_DISABLE_CONTENT_SANDBOX" to "1",
                "MOZ_DISABLE_GMP_SANDBOX" to "1",
                "MOZ_DISABLE_RDD_SANDBOX" to "1",
                "MOZ_DISABLE_UTILITY_SANDBOX" to "1",
                "MOZ_DISABLE_SOCKET_PROCESS_SANDBOX" to "1",
                "MOZ_WEBRENDER" to "0"
            )
        ).apply { redirectErrorStream(true) }

        val sessProc = sessionPb.start()
        desktopSessionProcess = sessProc
        streamProcessLogs(activeDesktopMode, sessProc)
        appendLog("Desktop display active ($activeDesktopMode on $DEFAULT_DISPLAY).")
        NotificationBus.post("Desktop Display Ready", "$activeDesktopMode active at ${safeW}x${safeH}")

        return statusJson()
    }

    @Synchronized
    fun stopDisplay(): JSONObject {
        desktopSessionProcess?.let { proc ->
            try {
                proc.destroy()
                if (!proc.waitFor(800, TimeUnit.MILLISECONDS)) proc.destroyForcibly()
            } catch (_: Exception) {}
        }
        desktopSessionProcess = null

        xvncProcess?.let { proc ->
            try {
                proc.destroy()
                if (!proc.waitFor(800, TimeUnit.MILLISECONDS)) proc.destroyForcibly()
            } catch (_: Exception) {}
        }
        xvncProcess = null
        appendLog("Desktop display stopped.")
        return statusJson()
    }

    fun launchInDisplay(target: String, workingDir: String = "/home/tower"): JSONObject {
        val clean = target.trim()
        require(clean.isNotEmpty()) { "Target application or file path cannot be empty." }
        if (clean.contains('\u0000')) throw IllegalArgumentException("Invalid target path.")

        val lower = clean.lowercase()
        val isWindowsBinary = lower.endsWith(".exe") || lower.endsWith(".msi") || lower.endsWith(".bat") || lower.endsWith(".cmd")

        if (isWindowsBinary && (!isWineInstalled() || !isBox64Installed())) {
            throw IllegalStateException(
                "Windows .exe execution requires 'Ubuntu 24.04 ARM64 Desktop Base', 'X11 + XFCE4 Desktop', and 'Box64 + Wine WoW64' installed in Package Manager."
            )
        }

        if (!isRunning()) {
            startDisplay(currentWidth, currentHeight)
        }

        val resolvedWorkDir = if (isWindowsBinary && clean.startsWith("/")) {
            clean.substringBeforeLast('/', "/home/tower").ifBlank { "/home/tower" }
        } else {
            workingDir.ifBlank { "/home/tower" }
        }

        val command = if (isWindowsBinary) {
            buildWindowsLaunchCommand(clean)
        } else {
            // Allow curated desktop app aliases or direct paths without unsafe injection
            val safeCmdRegex = Regex("""^[a-zA-Z0-9_./+\- ]+$""")
            require(safeCmdRegex.matches(clean)) { "Unsupported characters in application command." }
            clean
        }

        appendLog("Launching in $DEFAULT_DISPLAY: $command")
        val pb = runtimeManager.buildDesktopProotProcessBuilder(
            guestWorkDir = resolvedWorkDir,
            args = listOf("/bin/sh", "-c", command),
            extraEnv = mapOf(
                "DISPLAY" to DEFAULT_DISPLAY,
                "LIBGL_ALWAYS_SOFTWARE" to "1",
                "MESA_GL_VERSION_OVERRIDE" to "3.3",
                "GDK_BACKEND" to "x11",
                "MOZ_DISABLE_CONTENT_SANDBOX" to "1",
                "MOZ_DISABLE_GMP_SANDBOX" to "1",
                "MOZ_DISABLE_RDD_SANDBOX" to "1",
                "MOZ_DISABLE_UTILITY_SANDBOX" to "1",
                "MOZ_DISABLE_SOCKET_PROCESS_SANDBOX" to "1",
                "MOZ_WEBRENDER" to "0",
                "WINEPREFIX" to "/home/tower/.wine",
                "WINEDEBUG" to "-all,err+module",
                "BOX64_NOBANNER" to "1"
            )
        ).apply { redirectErrorStream(true) }

        val proc = pb.start()
        val tag = if (isWindowsBinary) "Wine/Box64" else "App"
        streamProcessLogs(tag, proc)
        NotificationBus.post("Application Launched", clean.substringAfterLast('/'))

        return JSONObject()
            .put("launched", true)
            .put("command", command)
            .put("isWindowsBinary", isWindowsBinary)
            .put("displayStatus", statusJson())
    }

    fun getAppSessionPort(sessionId: String): Int? {
        val cleanId = sanitizeSessionId(sessionId)
        val session = appSessions[cleanId] ?: return null
        return if (session.isDisplayAlive && isTcpPortOpen(session.vncPort)) session.vncPort else null
    }

    fun appSessionStatusJson(sessionId: String): JSONObject {
        val cleanId = sanitizeSessionId(sessionId)
        val session = appSessions[cleanId]
            ?: return JSONObject()
                .put("sessionId", cleanId)
                .put("found", false)
                .put("running", false)
        return sessionToJson(session).put("found", true)
    }

    fun listAppSessionsJson(): JSONObject {
        val arr = JSONArray()
        appSessions.values.sortedBy { it.displayNum }.forEach { s ->
            arr.put(sessionToJson(s))
        }
        return JSONObject().put("sessions", arr)
    }

    private fun sessionToJson(s: SeamlessAppSession): JSONObject =
        JSONObject()
            .put("sessionId", s.sessionId)
            .put("title", s.title)
            .put("target", s.target)
            .put("display", s.displayString)
            .put("vncPort", s.vncPort)
            .put("width", s.width)
            .put("height", s.height)
            .put("running", s.isDisplayAlive && isTcpPortOpen(s.vncPort))
            .put("appAlive", s.isAppAlive)
            .put("appExited", s.appExited)
            .put("appExitCode", s.appExitCode ?: JSONObject.NULL)
            .put("isWindowsBinary", s.isWindowsBinary)
            .put("wsPath", "/ws/vnc?session=${s.sessionId}")
            .put("logs", JSONArray(synchronized(s.logs) { s.logs.toList() }))

    @Synchronized
    fun launchSeamlessApp(
        sessionId: String,
        target: String,
        title: String? = null,
        width: Int = 1040,
        height: Int = 660,
        workingDir: String = "/home/tower"
    ): JSONObject {
        val cleanTarget = target.trim()
        require(cleanTarget.isNotEmpty()) { "Target application or file path cannot be empty." }
        if (cleanTarget.contains('\u0000')) throw IllegalArgumentException("Invalid target path.")

        val cleanId = sanitizeSessionId(sessionId)
        val safeW = width.coerceIn(480, 1920)
        val safeH = height.coerceIn(360, 1200)

        if (!runtimeManager.isProotBundled()) {
            throw IllegalStateException("PRoot native binary (libproot.so) is required to run Linux/Windows apps.")
        }
        if (!isUbuntuInstalled()) {
            throw IllegalStateException("Install 'Ubuntu 24.04 ARM64 Desktop Base' from Package Manager first.")
        }
        if (!isVncServerInstalled()) {
            throw IllegalStateException("Install 'X11 + TigerVNC + XFCE4 Desktop' from Package Manager first.")
        }

        val lower = cleanTarget.lowercase()
        val isWindowsBinary = lower.endsWith(".exe") || lower.endsWith(".msi") || lower.endsWith(".bat") || lower.endsWith(".cmd")
        if ((isWindowsBinary || cleanTarget == "winefile") && (!isWineInstalled() || !isBox64Installed())) {
            throw IllegalStateException("Running Windows .exe apps requires 'Box64 + Wine WoW64' installed in Package Manager.")
        }
        if (cleanTarget == "firefox" && !isFirefoxInstalled()) {
            throw IllegalStateException("Install 'Firefox Desktop (X11)' from Package Manager first.")
        }

        // Reuse already running session if both Xvnc and target app are alive
        appSessions[cleanId]?.let { existing ->
            if (existing.isDisplayAlive && existing.isAppAlive && isTcpPortOpen(existing.vncPort)) {
                return sessionToJson(existing).put("reused", true)
            }
            stopAppSession(cleanId)
        }

        val usedDisplays = appSessions.values.map { it.displayNum }.toSet()
        val displayNum = (SEAMLESS_MIN_DISPLAY..SEAMLESS_MAX_DISPLAY).firstOrNull { d ->
            !usedDisplays.contains(d) && !isTcpPortOpen(5900 + d)
        } ?: throw IllegalStateException("Maximum simultaneous seamless app windows reached (20).")
        val vncPort = 5900 + displayNum

        val resolvedTitle = title?.takeIf { it.isNotBlank() } ?: cleanTarget.substringAfterLast('/')
        val resolvedWorkDir = if (isWindowsBinary && cleanTarget.startsWith("/")) {
            cleanTarget.substringBeforeLast('/', "/home/tower").ifBlank { "/home/tower" }
        } else {
            workingDir.ifBlank { "/home/tower" }
        }

        val appCommand = buildSeamlessCommand(cleanTarget, safeW, safeH, isWindowsBinary)
        val session = SeamlessAppSession(
            sessionId = cleanId,
            title = resolvedTitle,
            target = cleanTarget,
            displayNum = displayNum,
            vncPort = vncPort,
            width = safeW,
            height = safeH,
            isWindowsBinary = isWindowsBinary
        )
        appSessions[cleanId] = session

        fun logSession(msg: String) {
            val trimmed = msg.trimEnd()
            if (trimmed.isEmpty()) return
            synchronized(session.logs) {
                session.logs.add(trimmed)
                while (session.logs.size > MAX_LOG_LINES) session.logs.removeAt(0)
            }
            appendLog("[Seamless:$cleanId] $trimmed")
        }

        logSession("Starting rootless app display ${session.displayString} (${safeW}x${safeH}) for $cleanTarget…")

        val tmpDir = File(desktopRootfsDir, "tmp").apply { mkdirs() }
        File(tmpDir, ".X$displayNum-lock").delete()
        File(tmpDir, ".X11-unix/X$displayNum").delete()
        File(tmpDir, ".X11-unix").mkdirs()

        // Write isolated borderless WM config so seamless app windows have NO XFCE panel/wallpaper/double-bar
        prepareSeamlessXfwmConfig(displayNum)

        val xvncBin = when {
            File(desktopRootfsDir, "usr/bin/Xvnc").exists() -> "/usr/bin/Xvnc"
            File(desktopRootfsDir, "usr/bin/Xtigervnc").exists() -> "/usr/bin/Xtigervnc"
            else -> throw IllegalStateException("Xvnc binary not found inside desktop rootfs.")
        }

        val xvncProc = runtimeManager.buildDesktopProotProcessBuilder(
            guestWorkDir = "/home/tower",
            args = listOf(
                xvncBin,
                session.displayString,
                "-geometry", "${safeW}x${safeH}",
                "-depth", "24",
                "-rfbport", vncPort.toString(),
                "-SecurityTypes", "None",
                "-AlwaysShared",
                "-AcceptPointerEvents",
                "-AcceptKeyEvents",
                "-localhost", "yes"
            ),
            extraEnv = mapOf("DISPLAY" to session.displayString)
        ).apply { redirectErrorStream(true) }.start()
        session.xvncProcess = xvncProc

        thread(name = "seamless-xvnc-$cleanId", isDaemon = true) {
            try {
                xvncProc.inputStream.bufferedReader().use { br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        logSession("[Xvnc] $line")
                    }
                }
            } catch (_: Exception) {}
        }

        val deadline = System.currentTimeMillis() + 8_000L
        var portUp = false
        while (System.currentTimeMillis() < deadline && xvncProc.isAlive) {
            if (isTcpPortOpen(vncPort)) {
                portUp = true
                break
            }
            Thread.sleep(120)
        }
        if (!portUp) {
            stopAppSession(cleanId)
            throw IllegalStateException("Rootless X11 server failed to bind port $vncPort for $resolvedTitle.")
        }

        val wrapperScript = """
            eval ${'$'}(dbus-launch --sh-syntax 2>/dev/null) || true
            xsetroot -solid '#0f172a' 2>/dev/null || true
            WM_PID=""
            if [ -x /usr/bin/xfwm4 ]; then
              XDG_CONFIG_HOME="/tmp/mt-xdg-$displayNum" /usr/bin/xfwm4 --display=${session.displayString} >/tmp/mt-wm-$displayNum.log 2>&1 &
              WM_PID=${'$'}!
              sleep 0.35
            fi
            cleanup() {
              if [ -n "${'$'}WM_PID" ]; then kill "${'$'}WM_PID" 2>/dev/null || true; fi
            }
            trap cleanup EXIT INT TERM
            $appCommand
        """.trimIndent()

        val appProc = runtimeManager.buildDesktopProotProcessBuilder(
            guestWorkDir = resolvedWorkDir,
            args = listOf("/bin/sh", "-c", wrapperScript),
            extraEnv = mapOf(
                "DISPLAY" to session.displayString,
                "LIBGL_ALWAYS_SOFTWARE" to "1",
                "MESA_GL_VERSION_OVERRIDE" to "3.3",
                "NO_AT_BRIDGE" to "1",
                "GDK_BACKEND" to "x11",
                "MOZ_GTK_TITLEBAR_DECORATION" to "client",
                "MOZ_DISABLE_CONTENT_SANDBOX" to "1",
                "MOZ_DISABLE_GMP_SANDBOX" to "1",
                "MOZ_DISABLE_RDD_SANDBOX" to "1",
                "MOZ_DISABLE_UTILITY_SANDBOX" to "1",
                "MOZ_DISABLE_SOCKET_PROCESS_SANDBOX" to "1",
                "MOZ_WEBRENDER" to "0",
                "WINEPREFIX" to "/home/tower/.wine",
                "WINEDEBUG" to "-all,err+module",
                "BOX64_NOBANNER" to "1"
            )
        ).apply { redirectErrorStream(true) }.start()
        session.appProcess = appProc

        thread(name = "seamless-app-$cleanId", isDaemon = true) {
            try {
                appProc.inputStream.bufferedReader().use { br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        logSession(line)
                    }
                }
                val code = runCatching { appProc.waitFor() }.getOrNull()
                session.appExited = true
                session.appExitCode = code
                logSession("Process exited with code ${code ?: -1}")
            } catch (_: Exception) {
                session.appExited = true
            }
        }

        NotificationBus.post("App Window Ready", "$resolvedTitle streaming directly inside MOBILE TOWER")
        return sessionToJson(session).put("reused", false)
    }

    private fun buildSeamlessCommand(cleanTarget: String, width: Int, height: Int, isWindowsBinary: Boolean): String {
        if (isWindowsBinary) return buildWindowsLaunchCommand(cleanTarget)
        val safeCmdRegex = Regex("""^[a-zA-Z0-9_./+\- ]+$""")
        require(safeCmdRegex.matches(cleanTarget)) { "Unsupported characters in application command." }
        return when {
            cleanTarget == "firefox" -> "firefox --width $width --height $height"
            cleanTarget == "xfce4-terminal" -> "xfce4-terminal --maximize --hide-menubar --hide-borders"
            else -> cleanTarget
        }
    }

    private fun prepareSeamlessXfwmConfig(displayNum: Int) {
        val dir = File(desktopRootfsDir, "tmp/mt-xdg-$displayNum/xfce4/xfconf/xfce-perchannel-xml")
        dir.mkdirs()
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <channel name="xfwm4" version="1.0">
              <property name="general" type="empty">
                <property name="borderless_maximize" type="bool" value="true"/>
                <property name="titleless_maximize" type="bool" value="true"/>
                <property name="show_dock_shadow" type="bool" value="false"/>
                <property name="use_compositing" type="bool" value="false"/>
                <property name="placement_mode" type="string" value="center"/>
                <property name="placement_ratio" type="int" value="100"/>
                <property name="theme" type="string" value="Default"/>
              </property>
            </channel>
        """.trimIndent()
        File(dir, "xfwm4.xml").writeText(xml)
    }

    fun resizeAppSession(sessionId: String, width: Int, height: Int): JSONObject {
        val cleanId = sanitizeSessionId(sessionId)
        val session = appSessions[cleanId] ?: throw IllegalArgumentException("App session not found: $cleanId")
        val safeW = width.coerceIn(480, 1920)
        val safeH = height.coerceIn(360, 1200)
        session.width = safeW
        session.height = safeH
        return sessionToJson(session)
    }

    fun stopAppSession(sessionId: String): JSONObject {
        val cleanId = sanitizeSessionId(sessionId)
        val session = appSessions.remove(cleanId)
            ?: return JSONObject().put("sessionId", cleanId).put("stopped", true)

        listOf(session.appProcess, session.wmProcess, session.xvncProcess).forEach { proc ->
            proc?.let {
                try {
                    it.destroy()
                    if (!it.waitFor(500, TimeUnit.MILLISECONDS)) it.destroyForcibly()
                } catch (_: Exception) {}
            }
        }
        val tmpDir = File(desktopRootfsDir, "tmp")
        File(tmpDir, ".X${session.displayNum}-lock").delete()
        File(tmpDir, ".X11-unix/X${session.displayNum}").delete()
        File(tmpDir, "mt-xdg-${session.displayNum}").deleteRecursively()
        appendLog("Seamless app stopped: ${session.sessionId}")
        return JSONObject().put("sessionId", cleanId).put("stopped", true)
    }

    fun stopAllAppSessions() {
        appSessions.keys.toList().forEach { id ->
            runCatching { stopAppSession(id) }
        }
    }

    private fun streamProcessLogs(tag: String, proc: Process) {
        thread(name = "display-log-$tag", isDaemon = true) {
            try {
                proc.inputStream.bufferedReader().use { br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        appendLog("[$tag] $line")
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun isTcpPortOpen(port: Int): Boolean = try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 250)
            true
        }
    } catch (_: Exception) {
        false
    }
}
