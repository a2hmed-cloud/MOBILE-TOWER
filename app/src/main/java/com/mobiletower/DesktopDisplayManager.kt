package com.mobiletower

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class DesktopDisplayManager(
    private val runtimeManager: LinuxRuntimeManager,
    private val desktopRootfsDir: File
) {
    companion object {
        const val DEFAULT_DISPLAY = ":1"
        const val DEFAULT_VNC_PORT = 5901
        private const val MAX_LOG_LINES = 250

        fun fromContext(context: Context, runtimeManager: LinuxRuntimeManager): DesktopDisplayManager {
            return DesktopDisplayManager(
                runtimeManager = runtimeManager,
                desktopRootfsDir = UbuntuDesktopInstaller.rootfsDir(context)
            )
        }

        fun shellQuote(value: String): String =
            "'" + value.replace("'", "'\"'\"'") + "'"

        fun buildWindowsLaunchCommand(filePath: String): String {
            val lower = filePath.lowercase()
            val quoted = shellQuote(filePath)
            val wineBin = when {
                else -> "wine"
            }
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
