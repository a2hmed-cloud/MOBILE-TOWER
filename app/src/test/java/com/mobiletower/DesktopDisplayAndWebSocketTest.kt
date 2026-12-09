package com.mobiletower

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

class DesktopDisplayAndWebSocketTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var alpineRoot: File
    private lateinit var ubuntuRoot: File
    private lateinit var nativeLibs: File

    @Before
    fun setup() {
        alpineRoot = tempFolder.newFolder("linux-rootfs")
        ubuntuRoot = tempFolder.newFolder("desktop-rootfs")
        nativeLibs = tempFolder.newFolder("native-libs")
        File(alpineRoot, "home/tower").mkdirs()
        File(alpineRoot, "tmp").mkdirs()
    }

    @Test
    fun `parses Canonical SHA256SUMS for latest Ubuntu 24_04 ARM64 tarball`() {
        val sample = """
            deadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeef *ubuntu-base-24.04.1-base-arm64.tar.gz
            1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef *ubuntu-base-24.04.2-base-arm64.tar.gz
            aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa *ubuntu-base-24.04.2-base-amd64.tar.gz
        """.trimIndent()

        val (filename, sha) = UbuntuDesktopInstaller.parseUbuntuSha256Sums(sample)
        assertEquals("ubuntu-base-24.04.2-base-arm64.tar.gz", filename)
        assertEquals("1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef", sha)
    }

    @Test
    fun `computes RFC 6455 Sec-WebSocket-Accept key accurately`() {
        // RFC 6455 Section 4.2.2 canonical test vector
        val accept = WebSocketVncBridge.computeAcceptKey("dGhlIHNhbXBsZSBub25jZQ==")
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", accept)
    }

    @Test
    fun `encodes server binary frame and decodes masked client frame`() {
        val out = ByteArrayOutputStream()
        val payload = byteArrayOf(1, 2, 3, 4, 5, 42)
        WebSocketVncBridge.writeServerFrame(out, 0x02, payload)
        val serverBytes = out.toByteArray()
        assertEquals(0x82.toByte(), serverBytes[0])
        assertEquals(payload.size.toByte(), serverBytes[1])
        assertArrayEquals(payload, serverBytes.copyOfRange(2, serverBytes.size))

        // Construct masked client frame (FIN=1, opcode=0x2, MASK=1, len=4)
        val mask = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val rawMsg = "PING".toByteArray()
        val masked = ByteArray(rawMsg.size) { i ->
            (rawMsg[i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        val frameBytes = byteArrayOf(0x82.toByte(), (0x80 or rawMsg.size).toByte()) + mask + masked
        val parsed = WebSocketVncBridge.readClientFrame(BufferedInputStream(ByteArrayInputStream(frameBytes)))!!
        assertTrue(parsed.fin)
        assertEquals(0x02, parsed.opcode)
        assertArrayEquals(rawMsg, parsed.payload)
    }

    @Test
    fun `verifies desktop display readiness and quotes Windows paths safely`() {
        val rt = LinuxRuntimeManager(
            rootfsDir = alpineRoot,
            nativeLibDir = nativeLibs,
            systemShellPath = "/bin/sh",
            desktopRootfsDir = ubuntuRoot
        )
        val dm = DesktopDisplayManager(rt, ubuntuRoot)

        var st = dm.statusJson()
        assertFalse(st.getBoolean("prootBundled"))
        assertFalse(st.getBoolean("ubuntuInstalled"))
        assertFalse(st.getBoolean("vncInstalled"))
        assertFalse(st.getBoolean("box64Installed"))
        assertFalse(st.getBoolean("wineInstalled"))
        assertFalse(st.getBoolean("firefoxInstalled"))

        // Populate disk markers + binaries honestly
        File(nativeLibs, "libproot.so").apply { writeText(""); setExecutable(true) }
        UbuntuDesktopInstaller.configureContainerEnvironment(ubuntuRoot)
        File(ubuntuRoot, "usr/bin").mkdirs()
        File(ubuntuRoot, "usr/bin/apt-get").writeText("")
        File(ubuntuRoot, "bin").mkdirs()
        File(ubuntuRoot, "bin/sh").writeText("")
        File(ubuntuRoot, "usr/bin/Xvnc").writeText("")
        File(ubuntuRoot, "usr/bin/startxfce4").writeText("")
        File(ubuntuRoot, "usr/local/bin").mkdirs()
        File(ubuntuRoot, "usr/local/bin/box64").writeText("")
        File(ubuntuRoot, "usr/local/bin/wine").writeText("")
        // Ubuntu's Snap wrapper script must NOT count as installed Firefox
        File(ubuntuRoot, "usr/bin/firefox").writeText("#!/bin/sh\necho 'Requires snap install firefox'\n")
        File(ubuntuRoot, ".mobile-tower-ubuntu-installed").writeText("ubuntu-base-24.04.2-base-arm64")

        st = dm.statusJson()
        assertTrue(st.getBoolean("prootBundled"))
        assertTrue(st.getBoolean("ubuntuInstalled"))
        assertTrue(st.getBoolean("vncInstalled"))
        assertTrue(st.getBoolean("box64Installed"))
        assertTrue(st.getBoolean("wineInstalled"))
        assertFalse("Ubuntu Snap dummy wrapper must not mark Firefox as installed", st.getBoolean("firefoxInstalled"))

        File(ubuntuRoot, "usr/lib/firefox").mkdirs()
        File(ubuntuRoot, "usr/lib/firefox/firefox").writeText("ELF")
        st = dm.statusJson()
        assertTrue("Mozilla ARM64 .deb binary must mark Firefox as installed", st.getBoolean("firefoxInstalled"))

        val cmd = DesktopDisplayManager.buildWindowsLaunchCommand("/home/tower/Downloads/Game Setup's/setup.exe")
        assertTrue(cmd.startsWith("wine "))
        assertTrue(cmd.contains("setup.exe"))
        val msiCmd = DesktopDisplayManager.buildWindowsLaunchCommand("/home/tower/Downloads/app.msi")
        assertTrue(msiCmd.startsWith("wine msiexec /i "))
    }

    @Test
    fun `extracts Ubuntu merged-usr symlinks cleanly through symlinked Android filesDir without embedding staging path`() {
        val realDataDir = tempFolder.newFolder("data-data-app")
        val symlinkUserZero = File(tempFolder.root, "data-user-0-app")
        Files.createSymbolicLink(symlinkUserZero.toPath(), realDataDir.toPath())

        val tarGz = tempFolder.newFile("ubuntu-sample.tar.gz")
        TarArchiveOutputStream(GZIPOutputStream(FileOutputStream(tarGz))).use { tar ->
            // 1. Merged-/usr symlink: bin -> usr/bin (before usr/bin exists!)
            tar.putArchiveEntry(TarArchiveEntry("bin", TarArchiveEntry.LF_SYMLINK).apply { linkName = "usr/bin" })
            tar.closeArchiveEntry()

            // 2. Real binaries usr/bin/apt-get, usr/bin/dash, usr/bin/mawk
            val payload = "#!/bin/sh\necho ok\n".toByteArray()
            for (path in listOf("usr/bin/apt-get", "usr/bin/dash", "usr/bin/mawk")) {
                tar.putArchiveEntry(TarArchiveEntry(path).apply { size = payload.size.toLong(); mode = 0b111101101 })
                tar.write(payload)
                tar.closeArchiveEntry()
            }

            // 3. Relative symlink usr/bin/sh -> dash
            tar.putArchiveEntry(TarArchiveEntry("usr/bin/sh", TarArchiveEntry.LF_SYMLINK).apply { linkName = "dash" })
            tar.closeArchiveEntry()

            // 4. Absolute symlink etc/alternatives/awk -> /usr/bin/mawk
            tar.putArchiveEntry(TarArchiveEntry("etc/alternatives/awk", TarArchiveEntry.LF_SYMLINK).apply { linkName = "/usr/bin/mawk" })
            tar.closeArchiveEntry()
        }

        val stagingViaSymlink = File(symlinkUserZero, "desktop-rootfs-staging")
        val finalRootViaSymlink = File(symlinkUserZero, "desktop-rootfs")

        UbuntuDesktopInstaller.extractTarGzRootfs(tarGz, stagingViaSymlink, "ubuntu-base-24.04.5-base-arm64")
        assertTrue(stagingViaSymlink.renameTo(finalRootViaSymlink))

        assertNull(UbuntuDesktopInstaller.verifyDetails(finalRootViaSymlink))
        assertTrue(UbuntuDesktopInstaller.isInstalled(finalRootViaSymlink))
        assertTrue(File(finalRootViaSymlink, "bin/sh").exists())
        assertTrue(File(finalRootViaSymlink, "usr/bin/sh").exists())

        val shTarget = Files.readSymbolicLink(File(finalRootViaSymlink, "usr/bin/sh").toPath()).toString()
        assertEquals("dash", shTarget)

        val awkTarget = Files.readSymbolicLink(File(finalRootViaSymlink, "etc/alternatives/awk").toPath()).toString()
        assertFalse("Absolute rootfs symlink must never leak staging path: $awkTarget", awkTarget.contains("staging"))
        assertTrue(File(finalRootViaSymlink, "etc/alternatives/awk").exists())
    }

    @Test
    fun `extracts Ubuntu systemd timer symlinks before lib symlink and cleans stale staging symlinks`() {
        val tarGz = tempFolder.newFile("ubuntu-systemd-order.tar.gz")
        TarArchiveOutputStream(GZIPOutputStream(FileOutputStream(tarGz))).use { tar ->
            // Exact Canonical ubuntu-base-24.04 tar order: etc/systemd/... appears BEFORE lib -> usr/lib!
            tar.putArchiveEntry(TarArchiveEntry("etc/systemd/system/timers.target.wants/dpkg-db-backup.timer", TarArchiveEntry.LF_SYMLINK).apply {
                linkName = "/lib/systemd/system/dpkg-db-backup.timer"
            })
            tar.closeArchiveEntry()

            tar.putArchiveEntry(TarArchiveEntry("lib", TarArchiveEntry.LF_SYMLINK).apply { linkName = "usr/lib" })
            tar.closeArchiveEntry()

            val payload = "#!/bin/sh\necho ok\n".toByteArray()
            for (path in listOf("usr/bin/apt-get", "usr/bin/dash", "usr/lib/systemd/system/dpkg-db-backup.timer")) {
                tar.putArchiveEntry(TarArchiveEntry(path).apply { size = payload.size.toLong(); mode = 0b111101101 })
                tar.write(payload)
                tar.closeArchiveEntry()
            }
            tar.putArchiveEntry(TarArchiveEntry("usr/bin/sh", TarArchiveEntry.LF_SYMLINK).apply { linkName = "dash" })
            tar.closeArchiveEntry()
        }

        val staging = File(tempFolder.root, "desktop-rootfs-staging")
        // Pre-seed stale staging symlink at the exact path that previously collided
        val staleTimer = File(staging, "etc/systemd/system/timers.target.wants/dpkg-db-backup.timer")
        staleTimer.parentFile!!.mkdirs()
        Files.createSymbolicLink(staleTimer.toPath(), java.nio.file.Paths.get("/nonexistent/stale"))

        UbuntuDesktopInstaller.extractTarGzRootfs(tarGz, staging, "ubuntu-base-24.04.5-base-arm64")
        val finalRoot = File(tempFolder.root, "desktop-rootfs-final")
        assertTrue(staging.renameTo(finalRoot))
        assertNull(UbuntuDesktopInstaller.verifyDetails(finalRoot))
        assertTrue(File(finalRoot, "etc/systemd/system/timers.target.wants/dpkg-db-backup.timer").exists())
    }

    @Test
    fun `prevents duplicate concurrent ubuntu-desktop-base install threads`() {
        val rt = LinuxRuntimeManager(
            rootfsDir = alpineRoot,
            nativeLibDir = nativeLibs,
            systemShellPath = "/bin/sh",
            desktopRootfsDir = ubuntuRoot
        )
        val stateFile = File(tempFolder.root, "pkg-state.json")
        var invocations = 0
        val gate = java.util.concurrent.CountDownLatch(1)
        val started = java.util.concurrent.CountDownLatch(1)

        val pm = PackageManager(
            rootfsDir = alpineRoot,
            stateFile = stateFile,
            runtimeManager = rt,
            desktopRootfsDir = ubuntuRoot,
            ubuntuInstallerAction = { progress ->
                invocations++
                started.countDown()
                progress("Downloading Ubuntu…")
                gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
        )

        val first = pm.installPackage("ubuntu-desktop-base")
        assertTrue(first.getBoolean("running"))
        assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))

        val second = pm.installPackage("ubuntu-desktop-base")
        assertTrue(second.getBoolean("running"))
        gate.countDown()
        Thread.sleep(100)

        assertEquals("Second install call must attach to active task instead of launching a racing thread", 1, invocations)
    }

    @Test
    fun `sanitizes seamless app session IDs and reports clean unstarted state`() {
        val rt = LinuxRuntimeManager(
            rootfsDir = alpineRoot,
            nativeLibDir = nativeLibs,
            systemShellPath = "/bin/sh",
            desktopRootfsDir = ubuntuRoot
        )
        val dm = DesktopDisplayManager(rt, ubuntuRoot)

        assertEquals("_home_tower_Desktop_My_Game_exe", DesktopDisplayManager.sanitizeSessionId("/home/tower/Desktop/My Game.exe"))
        assertEquals("firefox", DesktopDisplayManager.sanitizeSessionId("firefox"))
        assertNull(dm.getAppSessionPort("firefox"))

        val missing = dm.appSessionStatusJson("firefox")
        assertFalse(missing.getBoolean("found"))
        assertFalse(missing.getBoolean("running"))
        assertEquals(0, dm.listAppSessionsJson().getJSONArray("sessions").length())
        assertTrue(dm.stopAppSession("firefox").getBoolean("stopped"))
    }
}
