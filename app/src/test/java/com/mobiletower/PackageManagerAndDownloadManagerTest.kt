package com.mobiletower

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread

class PackageManagerAndDownloadManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var rootfs: File
    private lateinit var pkgState: File
    private lateinit var dlState: File
    private lateinit var runtime: LinuxRuntimeManager
    private lateinit var pkgManager: PackageManager
    private lateinit var fs: FilesystemApiHandler
    private lateinit var dlManager: DownloadManager

    @Before
    fun setup() {
        rootfs = tempFolder.newFolder("linux-rootfs")
        File(rootfs, "home/tower/Downloads").mkdirs()
        File(rootfs, "tmp").mkdirs()
        pkgState = tempFolder.newFile("package-state.json")
        dlState = tempFolder.newFile("downloads-state.json")

        runtime = LinuxRuntimeManager(
            rootfsDir = rootfs,
            nativeLibDir = null,
            systemShellPath = "/bin/sh",
            deviceAbis = listOf("arm64-v8a")
        )
        pkgManager = PackageManager(rootfs, pkgState, runtime)
        fs = FilesystemApiHandler(rootfs)
        dlManager = DownloadManager(fs, dlState)
    }

    @Test
    fun `verifies package install status honestly against disk binaries`() {
        val cat = pkgManager.getCatalogJson()
        val packages = cat.getJSONArray("packages")
        var chromiumInstalled = true
        var wineInstalled = true
        var fileManagerInstalled = false

        for (i in 0 until packages.length()) {
            val p = packages.getJSONObject(i)
            when (p.getString("id")) {
                "chromium" -> chromiumInstalled = p.getBoolean("installed")
                "wine" -> wineInstalled = p.getBoolean("installed")
                "file-manager" -> fileManagerInstalled = p.getBoolean("installed")
            }
        }
        assertFalse(chromiumInstalled)
        assertFalse(wineInstalled)
        assertTrue(fileManagerInstalled)

        // Cannot install apk package when PRoot + Alpine aren't active
        var threw = false
        try {
            pkgManager.installPackage("chromium")
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)

        // Verify disk check turns true only if binary actually exists on disk
        File(rootfs, "usr/bin").mkdirs()
        File(rootfs, "usr/bin/chromium").writeText("")
        assertTrue(pkgManager.isModuleEnabled("chromium"))

        // Module enable/disable persists cleanly
        pkgManager.removePackage("audio-player")
        assertFalse(pkgManager.isModuleEnabled("audio-player"))
        pkgManager.installPackage("audio-player")
        assertTrue(pkgManager.isModuleEnabled("audio-player"))

        // Desktop Ubuntu + Box64/Wine remain uninstalled until binaries actually exist
        assertFalse(pkgManager.isModuleEnabled("ubuntu-desktop-base"))
        assertFalse(pkgManager.isModuleEnabled("x11-xfce-desktop"))
        assertFalse(pkgManager.isModuleEnabled("box64-wine"))
    }

    @Test
    fun `downloads file from local HTTP server and verifies SHA-256`() {
        val payload = "MOBILE_TOWER_EXECUTABLE_PAYLOAD".repeat(128).toByteArray()
        val expectedSha = MessageDigest.getInstance("SHA-256")
            .digest(payload)
            .joinToString("") { "%02x".format(it) }

        val server = ServerSocket(0)
        val port = server.localPort
        thread {
            server.use { srv ->
                val sock = srv.accept()
                sock.use { client ->
                    HttpProtocol.readRequest(client.getInputStream())
                    val out = client.getOutputStream()
                    val hdr = "HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nAccept-Ranges: bytes\r\nConnection: close\r\n\r\n"
                    out.write(hdr.toByteArray())
                    out.write(payload)
                    out.flush()
                }
            }
        }

        val dl = dlManager.startDownload(
            rawUrl = "http://127.0.0.1:$port/setup.exe",
            destinationDir = "/home/tower/Downloads",
            expectedSha256 = expectedSha
        )

        val deadline = System.currentTimeMillis() + 5000L
        while (System.currentTimeMillis() < deadline && dl.status != "completed" && dl.status != "failed") {
            Thread.sleep(40)
        }
        assertEquals("completed", dl.status)
        assertEquals(true, dl.checksumVerified)
        assertEquals(payload.size.toLong(), File(rootfs, "home/tower/Downloads/setup.exe").length())
    }
}
