package com.mobiletower

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

object AlpineInstaller {
    private const val BASE = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/"
    private const val ARCHIVE = "alpine-minirootfs-3.24.4-aarch64.tar.gz"
    private const val MAX_DOWNLOAD = 80L * 1024L * 1024L
    private const val MAX_EXTRACTED = 700L * 1024L * 1024L

    fun isInstalled(context: Context): Boolean =
        File(context.filesDir, "linux-rootfs/.mobile-tower-installed").isFile

    fun install(context: Context, progress: (String) -> Unit) {
        val root = File(context.filesDir, "linux-rootfs")
        val archive = File(context.cacheDir, ARCHIVE)
        val staging = File(context.filesDir, "linux-rootfs-staging")
        try {
            progress("Downloading Alpine Linux ARM64 base (about 4 MB)…")
            val expected = URL(BASE + ARCHIVE + ".sha256").openStream().bufferedReader().use {
                it.readText().trim().split(Regex("\\s+")).first().lowercase()
            }
            require(expected.matches(Regex("[a-f0-9]{64}"))) { "Invalid checksum response" }

            val connection = (URL(BASE + ARCHIVE).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000
                readTimeout = 60000
                instanceFollowRedirects = true
            }
            connection.inputStream.use { input ->
                FileOutputStream(archive).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_DOWNLOAD) { "Download exceeded safety limit" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            connection.disconnect()

            progress("Verifying Alpine download…")
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(archive).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            require(actual == expected) { "Alpine checksum verification failed" }

            progress("Extracting Linux filesystem…")
            if (staging.exists()) staging.deleteRecursively()
            staging.mkdirs()
            var extracted = 0L
            TarArchiveInputStream(GZIPInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
                while (true) {
                    val entry = tar.nextTarEntry ?: break
                    val out = safeChild(staging, entry.name)
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else if (entry.isSymbolicLink) {
                        val rawTarget = entry.linkName
                        val targetFile = if (rawTarget.startsWith("/")) {
                            File(staging, rawTarget.removePrefix("/"))
                        } else {
                            File(out.parentFile, rawTarget)
                        }.canonicalFile
                        require(targetFile.toPath().startsWith(staging.canonicalFile.toPath())) {
                            "Archive contains an unsafe symbolic link"
                        }
                        out.parentFile?.mkdirs()
                        if (out.exists() || out.isSymbolicLink()) out.delete()
                        val relativeTarget = out.parentFile!!.toPath().relativize(targetFile.toPath())
                        java.nio.file.Files.createSymbolicLink(out.toPath(), relativeTarget)
                    } else if (entry.isFile) {
                        extracted += entry.size
                        require(extracted <= MAX_EXTRACTED) { "Linux filesystem exceeded safety limit" }
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { output -> tar.copyTo(output) }
                        if (entry.mode and 0b001001001 != 0) out.setExecutable(true, false)
                    }
                }
            }
            File(staging, ".mobile-tower-installed").writeText("Alpine 3.24.4 aarch64")
            if (root.exists()) root.deleteRecursively()
            check(staging.renameTo(root)) { "Could not finalize Linux filesystem" }
            progress("Alpine Linux ARM64 base installed. Runtime launcher is the next step.")
        } finally {
            archive.delete()
        }
    }

    private fun safeChild(root: File, name: String): File {
        val child = File(root, name).canonicalFile
        require(child.toPath().startsWith(root.canonicalFile.toPath())) { "Unsafe archive path" }
        return child
    }

    private fun File.isSymbolicLink(): Boolean =
        try { java.nio.file.Files.isSymbolicLink(toPath()) } catch (_: Exception) { false }
}
