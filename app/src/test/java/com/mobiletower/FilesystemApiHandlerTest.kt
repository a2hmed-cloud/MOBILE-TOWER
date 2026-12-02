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
}
