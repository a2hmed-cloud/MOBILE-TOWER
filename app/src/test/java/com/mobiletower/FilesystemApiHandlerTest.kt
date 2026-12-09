package com.mobiletower

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FilesystemApiHandlerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var rootfs: File
    private lateinit var fs: FilesystemApiHandler

    @Before
    fun setup() {
        rootfs = tempFolder.newFolder("linux-rootfs")
        File(rootfs, "home/tower/Documents").mkdirs()
        File(rootfs, "bin").mkdirs()
        File(rootfs, "tmp").mkdirs()
        fs = FilesystemApiHandler(rootfs)
    }

    @Test
    fun `rejects path traversal and null bytes`() {
        val attacks = listOf("../../etc/passwd", "/home/../../etc/shadow", "/home/tower/bad\u0000file")
        for (attack in attacks) {
            var threw = false
            try {
                fs.resolveSafe(attack)
            } catch (_: FilesystemSecurityException) {
                threw = true
            }
            assertTrue("Expected security exception for $attack", threw)
        }
    }

    @Test
    fun `protects system directories from deletion`() {
        for (protectedPath in listOf("/", "/bin", "/home", "/home/tower")) {
            var threw = false
            try {
                fs.deleteEntry(protectedPath)
            } catch (_: FilesystemSecurityException) {
                threw = true
            }
            assertTrue("Expected protection for $protectedPath", threw)
        }
    }

    @Test
    fun `full file lifecycle inside workspace`() {
        fs.createDirectory("/home/tower/Projects")
        fs.createFile("/home/tower/Projects/hello.txt", "hello linux")
        val preview = fs.readTextPreview("/home/tower/Projects/hello.txt")
        assertEquals("hello linux", preview.getString("content"))

        fs.writeFile("/home/tower/Projects/hello.txt", "updated text")
        assertEquals("updated text", fs.readTextPreview("/home/tower/Projects/hello.txt").getString("content"))

        fs.copyEntry("/home/tower/Projects/hello.txt", "/home/tower/Documents")
        assertTrue(File(rootfs, "home/tower/Documents/hello.txt").isFile)

        fs.renameEntry("/home/tower/Documents/hello.txt", "renamed.txt")
        assertTrue(File(rootfs, "home/tower/Documents/renamed.txt").isFile)

        fs.moveEntry("/home/tower/Documents/renamed.txt", "/tmp")
        assertTrue(File(rootfs, "tmp/renamed.txt").isFile)
        assertFalse(File(rootfs, "home/tower/Documents/renamed.txt").exists())

        val searchRes = fs.search("/home/tower", "hello")
        assertEquals(1, searchRes.getJSONArray("results").length())

        fs.saveUpload("/home/tower/Documents", "upload.dat", byteArrayOf(1, 2, 3, 4))
        assertEquals(4L, File(rootfs, "home/tower/Documents/upload.dat").length())

        fs.deleteEntry("/home/tower/Projects")
        assertFalse(File(rootfs, "home/tower/Projects").exists())
    }

    @Test
    fun `inspects PE header for exe files and computes sha256`() {
        val exeFile = File(rootfs, "home/tower/Documents/sample.exe")
        // Minimal valid DOS + PE32+ x86_64 Windows GUI header
        val buf = ByteArray(256)
        buf[0] = 'M'.code.toByte()
        buf[1] = 'Z'.code.toByte()
        buf[0x3C] = 0x80.toByte() // e_lfanew = 128
        buf[128] = 'P'.code.toByte()
        buf[129] = 'E'.code.toByte()
        // Machine = 0x8664 little-endian at offset 132
        buf[132] = 0x64
        buf[133] = 0x86.toByte()
        // SizeOfOptionalHeader = 96 at offset 148
        buf[148] = 96
        // Optional header magic = 0x020B (PE32+) at offset 152
        buf[152] = 0x0B
        buf[153] = 0x02
        // Subsystem = 2 (Windows GUI) at offset 152 + 68 = 220
        buf[220] = 2
        exeFile.writeBytes(buf)

        val info = fs.fileInfo("/home/tower/Documents/sample.exe")
        assertEquals(64, info.getString("sha256").length)
        val pe = info.getJSONObject("peInfo")
        assertTrue(pe.getBoolean("validPe"))
        assertEquals("PE32+ (64-bit)", pe.getString("format"))
        assertTrue(pe.getString("architecture").contains("x86_64"))
        assertEquals("Windows GUI Application", pe.getString("subsystem"))
    }

    @Test
    fun `lists and safely extracts zip archive while rejecting ZipSlip`() {
        val goodZip = File(rootfs, "home/tower/Documents/bundle.zip")
        java.util.zip.ZipOutputStream(goodZip.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("sub/readme.txt"))
            zos.write("zip body".toByteArray())
            zos.closeEntry()
        }

        val listing = fs.listArchive("/home/tower/Documents/bundle.zip")
        assertEquals(1, listing.getInt("entryCount"))

        val extracted = fs.extractArchive("/home/tower/Documents/bundle.zip", "/home/tower/Documents/out")
        assertEquals(1, extracted.getInt("extractedEntries"))
        assertEquals("zip body", File(rootfs, "home/tower/Documents/out/sub/readme.txt").readText())

        val evilZip = File(rootfs, "home/tower/Documents/evil.zip")
        java.util.zip.ZipOutputStream(evilZip.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("../../escape.txt"))
            zos.write("bad".toByteArray())
            zos.closeEntry()
        }
        var blocked = false
        try {
            fs.extractArchive("/home/tower/Documents/evil.zip", "/home/tower/Documents/out")
        } catch (_: FilesystemSecurityException) {
            blocked = true
        }
        assertTrue("Expected ZipSlip traversal to be rejected", blocked)
    }
}
