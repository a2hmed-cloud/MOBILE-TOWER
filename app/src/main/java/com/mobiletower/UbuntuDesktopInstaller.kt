package com.mobiletower

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

object UbuntuDesktopInstaller {
    private const val BASE_URL = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/"
    private const val MAX_DOWNLOAD = 180L * 1024L * 1024L
    private const val MAX_EXTRACTED = 1800L * 1024L * 1024L

    fun rootfsDir(context: Context): File = File(context.filesDir, "desktop-rootfs")

    fun verifyDetails(rootfsDir: File): String? {
        if (!File(rootfsDir, ".mobile-tower-ubuntu-installed").isFile) {
            return "Marker .mobile-tower-ubuntu-installed missing under ${rootfsDir.name}"
        }
        if (!File(rootfsDir, "usr/bin/apt-get").exists()) {
            return "usr/bin/apt-get missing inside extracted Ubuntu rootfs"
        }
        val hasShell = File(rootfsDir, "usr/bin/dash").exists() ||
            File(rootfsDir, "usr/bin/bash").exists() ||
            File(rootfsDir, "bin/sh").exists() ||
            File(rootfsDir, "usr/bin/sh").exists()
        if (!hasShell) {
            return "Shell binary (/bin/sh or /usr/bin/dash) missing inside extracted Ubuntu rootfs"
        }
        return null
    }

    fun isInstalled(rootfsDir: File): Boolean = verifyDetails(rootfsDir) == null

    fun isInstalled(context: Context): Boolean = isInstalled(rootfsDir(context))

    fun installedVersion(rootfsDir: File): String? {
        val marker = File(rootfsDir, ".mobile-tower-ubuntu-installed")
        return if (marker.isFile) marker.readText().trim() else null
    }

    /**
     * Parses Canonical's SHA256SUMS listing for the latest Ubuntu 24.04 ARM64 base archive.
     * Returns Pair(filename, sha256Hex).
     */
    fun parseUbuntuSha256Sums(sumsText: String): Pair<String, String> {
        val lineRegex = Regex("""^([a-fA-F0-9]{64})\s+\*?(ubuntu-base-24\.04(?:\.\d+)?-base-arm64\.tar\.gz)$""")
        val candidates = sumsText.lineSequence()
            .mapNotNull { line ->
                val m = lineRegex.matchEntire(line.trim()) ?: return@mapNotNull null
                m.groupValues[2] to m.groupValues[1].lowercase()
            }
            .toList()
        require(candidates.isNotEmpty()) { "Could not locate Ubuntu 24.04 ARM64 base tarball in SHA256SUMS" }
        return candidates.maxByOrNull { it.first }!!
    }

    private val installLock = Any()

    fun extractTarGzRootfs(archive: File, stagingDir: File, markerVersion: String) {
        if (stagingDir.exists() || Files.isSymbolicLink(stagingDir.toPath())) {
            deleteTreeSafely(stagingDir)
        }
        stagingDir.mkdirs()
        val stagingCanonical = stagingDir.canonicalFile

        var extractedBytes = 0L
        val deferredHardLinks = mutableListOf<Pair<File, String>>()

        TarArchiveInputStream(GZIPInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val out = safeChild(stagingCanonical, entry.name)
                when {
                    entry.isDirectory -> {
                        if (Files.isSymbolicLink(out.toPath())) {
                            // Keep merged-/usr or existing symlink directory intact
                        } else {
                            out.mkdirs()
                        }
                    }
                    entry.isSymbolicLink -> {
                        val rawTarget = entry.linkName
                        out.parentFile?.mkdirs()
                        val parentCanonical = out.parentFile!!.canonicalFile
                        val candidateTarget = if (rawTarget.startsWith("/")) {
                            File(stagingCanonical, rawTarget.removePrefix("/"))
                        } else {
                            File(parentCanonical, rawTarget)
                        }
                        require(candidateTarget.canonicalFile.toPath().startsWith(stagingCanonical.toPath())) {
                            "Archive contains an unsafe symlink: $rawTarget"
                        }
                        removeExistingPath(out)
                        val linkTarget = if (!rawTarget.startsWith("/")) {
                            java.nio.file.Paths.get(rawTarget)
                        } else {
                            val logicalAbs = File(stagingCanonical, rawTarget.removePrefix("/")).toPath().normalize()
                            parentCanonical.toPath().relativize(logicalAbs)
                        }
                        Files.createSymbolicLink(out.toPath(), linkTarget)
                    }
                    entry.isLink -> {
                        deferredHardLinks.add(out to entry.linkName)
                    }
                    entry.isFile -> {
                        extractedBytes += entry.size
                        require(extractedBytes <= MAX_EXTRACTED) { "Ubuntu rootfs exceeded extraction safety limit" }
                        out.parentFile?.mkdirs()
                        removeExistingPath(out)
                        FileOutputStream(out).use { output -> tar.copyTo(output) }
                        if (entry.mode and 0b001001001 != 0) out.setExecutable(true, false)
                    }
                }
            }
        }

        // Materialize GNU tar hardlinks safely (copying if hardlink is restricted on Android fs)
        for ((linkDest, targetName) in deferredHardLinks) {
            val linkSource = safeChild(stagingCanonical, targetName.removePrefix("./").removePrefix("/"))
            if (linkSource.exists()) {
                linkDest.parentFile?.mkdirs()
                removeExistingPath(linkDest)
                try {
                    Files.createLink(linkDest.toPath(), linkSource.toPath())
                } catch (_: Exception) {
                    linkSource.copyTo(linkDest, overwrite = true)
                    if (linkSource.canExecute()) linkDest.setExecutable(true, false)
                }
            }
        }

        configureContainerEnvironment(stagingCanonical)
        File(stagingCanonical, ".mobile-tower-ubuntu-installed").writeText(markerVersion)
    }

    fun install(context: Context, progress: (String) -> Unit) = synchronized(installLock) {
        val root = rootfsDir(context)
        if (isInstalled(root)) {
            progress("Ubuntu 24.04 ARM64 Desktop Base is already installed.")
            return@synchronized
        }
        val staging = File(context.filesDir, "desktop-rootfs-staging")

        progress("Fetching Ubuntu 24.04 ARM64 release manifest…")
        val sumsText = fetchText(BASE_URL + "SHA256SUMS")
        val (archiveName, expectedSha) = parseUbuntuSha256Sums(sumsText)
        val archive = File.createTempFile("ubuntu-base-", ".tar.gz", context.cacheDir)

        try {
            progress("Downloading $archiveName…")
            val conn = (URL(BASE_URL + archiveName).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 90_000
                instanceFollowRedirects = true
            }
            conn.inputStream.use { input ->
                FileOutputStream(archive).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_DOWNLOAD) { "Ubuntu download exceeded safety limit" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            conn.disconnect()

            progress("Verifying SHA-256 checksum for $archiveName…")
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(archive).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            require(actualSha == expectedSha) { "Ubuntu SHA-256 checksum mismatch" }

            progress("Extracting Ubuntu 24.04 ARM64 rootfs…")
            extractTarGzRootfs(archive, staging, archiveName.removeSuffix(".tar.gz"))

            if (root.exists() || Files.isSymbolicLink(root.toPath())) deleteTreeSafely(root)
            check(staging.renameTo(root)) { "Could not finalize Ubuntu Desktop rootfs" }
            val verifyErr = verifyDetails(root)
            require(verifyErr == null) { verifyErr ?: "Ubuntu verification failed" }

            AlpineInstaller.ensureWorkspaceDirs(context)
            progress("Ubuntu 24.04 ARM64 Desktop Base installed.")
        } finally {
            archive.delete()
            if (staging.exists() || Files.isSymbolicLink(staging.toPath())) deleteTreeSafely(staging)
        }
    }

    private fun removeExistingPath(pathFile: File) {
        val p = pathFile.toPath()
        if (Files.isSymbolicLink(p)) {
            Files.deleteIfExists(p)
        } else if (pathFile.isDirectory) {
            deleteTreeSafely(pathFile)
        } else {
            Files.deleteIfExists(p)
        }
    }

    private fun deleteTreeSafely(target: File) {
        val p = target.toPath()
        if (Files.isSymbolicLink(p)) {
            Files.deleteIfExists(p)
            return
        }
        if (target.isDirectory) {
            target.listFiles()?.forEach { child -> deleteTreeSafely(child) }
        }
        Files.deleteIfExists(p)
    }

    fun configureContainerEnvironment(rootfs: File) {
        val etc = File(rootfs, "etc").apply { mkdirs() }
        File(etc, "resolv.conf").writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")

        val aptConfDir = File(etc, "apt/apt.conf.d").apply { mkdirs() }
        File(aptConfDir, "99no-sandbox").writeText("APT::Sandbox::User \"root\";\n")
        File(aptConfDir, "99no-recommends").writeText("APT::Install-Recommends \"0\";\nAPT::Install-Suggests \"0\";\n")

        val usrSbin = File(rootfs, "usr/sbin").apply { mkdirs() }
        File(usrSbin, "policy-rc.d").apply {
            writeText("#!/bin/sh\nexit 101\n")
            setExecutable(true, false)
        }

        File(rootfs, "home/tower").mkdirs()
        File(rootfs, "tmp").mkdirs()
        File(rootfs, "dev/shm").mkdirs()
        File(rootfs, "opt").mkdirs()
    }

    private fun safeChild(baseDir: File, entryName: String): File {
        val clean = entryName.removePrefix("./").removePrefix("/")
        val out = File(baseDir, clean)
        val basePath = baseDir.canonicalFile.toPath()
        val outPath = out.canonicalFile.toPath()
        require(outPath.startsWith(basePath)) { "Archive entry escapes target rootfs: $entryName" }
        return out
    }

    private fun fetchText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
        }
        return conn.inputStream.bufferedReader().use { it.readText() }.also { conn.disconnect() }
    }
}
