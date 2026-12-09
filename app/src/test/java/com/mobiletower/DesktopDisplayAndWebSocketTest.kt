package com.mobiletower

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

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
        File(ubuntuRoot, ".mobile-tower-ubuntu-installed").writeText("ubuntu-base-24.04.2-base-arm64")

        st = dm.statusJson()
        assertTrue(st.getBoolean("prootBundled"))
        assertTrue(st.getBoolean("ubuntuInstalled"))
        assertTrue(st.getBoolean("vncInstalled"))
        assertTrue(st.getBoolean("box64Installed"))
        assertTrue(st.getBoolean("wineInstalled"))

        val cmd = DesktopDisplayManager.buildWindowsLaunchCommand("/home/tower/Downloads/Game Setup's/setup.exe")
        assertTrue(cmd.startsWith("wine "))
        assertTrue(cmd.contains("setup.exe"))
        val msiCmd = DesktopDisplayManager.buildWindowsLaunchCommand("/home/tower/Downloads/app.msi")
        assertTrue(msiCmd.startsWith("wine msiexec /i "))
    }
}
