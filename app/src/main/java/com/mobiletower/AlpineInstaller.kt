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
    private const val FALLBACK_ARCHIVE = "alpine-minirootfs-3.21.3-aarch64.tar.gz"
    private const val MAX_DOWNLOAD = 80L * 1024L * 1024L
    private const val MAX_EXTRACTED = 700L * 1024L * 1024L

    fun rootfsDir(context: Context): File = File(context.filesDir, "linux-rootfs")

    fun homeDir(context: Context): File = File(rootfsDir(context), "home/tower")

    fun ensureWorkspaceDirs(context: Context) {
        val root = rootfsDir(context)
        val dirs = listOf(
            "home/tower",
            "home/tower/Desktop",
            "home/tower/Documents",
            "home/tower/Downloads",
            "home/tower/Notes",
            "tmp"
        )
        dirs.forEach { rel ->
            val d = File(root, rel)
            if (!d.exists()) d.mkdirs()
        }
        val welcome = File(root, "home/tower/Notes/Welcome.md")
        if (!welcome.exists()) {
            welcome.writeText(
                "# MOBILE TOWER Workspace\n\n" +
                    "This directory lives inside your Android device's private Linux rootfs storage.\n" +
                    "Files created in Finder, Terminal, Notes, or downloaded in the Browser appear here.\n"
            )
        }
    }

    fun isInstalled(context: Context): Boolean {
        val root = rootfsDir(context)
        return File(root, ".mobile-tower-installed").isFile &&
            File(root, "bin/sh").exists()
    }

    fun installedVersion(context: Context): String? {
        val marker = File(rootfsDir(context), ".mobile-tower-installed")
        return if (marker.isFile) marker.readText().trim() else null
    }

    private val installLock = Any()

    fun install(context: Context, progress: (String) -> Unit) = synchronized(installLock) {
        val root = rootfsDir(context)
        if (isInstalled(context)) {
            progress("Alpine Linux ARM64 base is already installed.")
            return@synchronized
        }
        val staging = File(context.filesDir, "linux-rootfs-staging")
        val archiveName = resolveLatestMinirootfsName(progress)
        val archive = File.createTempFile("alpine-minirootfs-", ".tar.gz", context.cacheDir)

        try {
            progress("Fetching SHA-256 checksum for $archiveName…")
            val expected = fetchText(BASE + archiveName + ".sha256")
                .trim()
                .split(Regex("\\s+"))
                .first()
                .lowercase()
            require(expected.matches(Regex("[a-f0-9]{64}"))) { "Invalid checksum response" }

            progress("Downloading $archiveName…")
            val connection = (URL(BASE + archiveName).openConnection() as HttpURLConnection).apply {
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

            progress("Verifying SHA-256 integrity…")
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

            progress("Extracting Alpine ARM64 rootfs…")
            if (staging.exists() || staging.isSymbolicLink()) deleteTreeSafely(staging)
            staging.mkdirs()
            val stagingCanonical = staging.canonicalFile
            var extracted = 0L
            TarArchiveInputStream(GZIPInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    val out = safeChild(stagingCanonical, entry.name)
                    if (entry.isDirectory) {
                        if (!out.isSymbolicLink()) out.mkdirs()
                    } else if (entry.isSymbolicLink) {
                        val rawTarget = entry.linkName
                        out.parentFile?.mkdirs()
                        val parentCanonical = out.parentFile!!.canonicalFile
                        val candidateTarget = if (rawTarget.startsWith("/")) {
                            File(stagingCanonical, rawTarget.removePrefix("/"))
                        } else {
                            File(parentCanonical, rawTarget)
                        }
                        require(candidateTarget.canonicalFile.toPath().startsWith(stagingCanonical.toPath())) {
                            "Archive contains an unsafe symbolic link"
                        }
                        removeExistingPath(out)
                        val linkTarget = if (!rawTarget.startsWith("/")) {
                            java.nio.file.Paths.get(rawTarget)
                        } else {
                            val logicalAbs = File(stagingCanonical, rawTarget.removePrefix("/")).toPath().normalize()
                            parentCanonical.toPath().relativize(logicalAbs)
                        }
                        java.nio.file.Files.createSymbolicLink(out.toPath(), linkTarget)
                    } else if (entry.isFile) {
                        extracted += entry.size
                        require(extracted <= MAX_EXTRACTED) { "Linux filesystem exceeded safety limit" }
                        out.parentFile?.mkdirs()
                        removeExistingPath(out)
                        FileOutputStream(out).use { output -> tar.copyTo(output) }
                        if (entry.mode and 0b001001001 != 0) out.setExecutable(true, false)
                    }
                }
            }

            // Preserve any existing user files from /home/tower before swapping staging into rootfs
            val existingUserHome = File(root, "home/tower")
            val stagedUserHome = File(staging, "home/tower")
            if (existingUserHome.exists()) {
                stagedUserHome.mkdirs()
                existingUserHome.copyRecursively(stagedUserHome, overwrite = false)
            }

            val etcDir = File(staging, "etc")
            etcDir.mkdirs()
            val resolv = File(etcDir, "resolv.conf")
            if (!resolv.exists()) {
                resolv.writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
            }

            File(staging, ".mobile-tower-installed").writeText(archiveName.removeSuffix(".tar.gz"))
            if (root.exists() || root.isSymbolicLink()) deleteTreeSafely(root)
            check(staging.renameTo(root)) { "Could not finalize Linux filesystem" }
            ensureWorkspaceDirs(context)
            progress("Alpine Linux ARM64 base installed ($archiveName).")
        } finally {
            archive.delete()
            if (staging.exists() || staging.isSymbolicLink()) deleteTreeSafely(staging)
        }
    }

    private fun removeExistingPath(pathFile: File) {
        val p = pathFile.toPath()
        if (java.nio.file.Files.isSymbolicLink(p)) {
            java.nio.file.Files.deleteIfExists(p)
        } else if (pathFile.isDirectory) {
            deleteTreeSafely(pathFile)
        } else {
            java.nio.file.Files.deleteIfExists(p)
        }
    }

    private fun deleteTreeSafely(target: File) {
        val p = target.toPath()
        if (java.nio.file.Files.isSymbolicLink(p)) {
            java.nio.file.Files.deleteIfExists(p)
            return
        }
        if (target.isDirectory) {
            target.listFiles()?.forEach { child -> deleteTreeSafely(child) }
        }
        java.nio.file.Files.deleteIfExists(p)
    }

    private fun resolveLatestMinirootfsName(progress: (String) -> Unit): String {
        return try {
            progress("Checking latest Alpine Linux ARM64 release manifest…")
            val yaml = fetchText(BASE + "latest-releases.yaml")
            val match = Regex("""file:\s*(alpine-minirootfs-[^\s]+-aarch64\.tar\.gz)""").find(yaml)
            match?.groupValues?.getOrNull(1) ?: FALLBACK_ARCHIVE
        } catch (_: Exception) {
            FALLBACK_ARCHIVE
        }
    }

    private fun fetchText(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            instanceFollowRedirects = true
        }
        return try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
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
