package com.mobiletower

import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPInputStream

class FilesystemSecurityException(message: String) : SecurityException(message)
class FileNotFoundApiException(message: String) : IllegalArgumentException(message)

class FilesystemApiHandler(private val rootfsDir: File) {

    private val rootCanonical: File = rootfsDir.canonicalFile

    private val protectedSystemPaths = setOf(
        "/", "/bin", "/etc", "/lib", "/sbin", "/usr", "/var", "/home", "/home/tower"
    )

    fun resolveSafe(virtualPath: String): File {
        if (virtualPath.contains('\u0000')) {
            throw FilesystemSecurityException("Invalid null byte in path")
        }
        val normalized = normalizeVirtualPath(virtualPath)
        val relative = normalized.removePrefix("/")
        val target = if (relative.isEmpty()) rootCanonical else File(rootCanonical, relative)

        // Walk existing parent chain to prevent symlink escape outside rootfsDir
        var probe: File? = target
        while (probe != null && !probe.exists() && !Files.isSymbolicLink(probe.toPath())) {
            probe = probe.parentFile
        }
        if (probe != null) {
            val probeCanonical = probe.canonicalFile
            if (!probeCanonical.toPath().startsWith(rootCanonical.toPath())) {
                throw FilesystemSecurityException("Access denied: path escapes Linux rootfs boundary")
            }
        }

        val canonical = target.canonicalFile
        if (!canonical.toPath().startsWith(rootCanonical.toPath())) {
            throw FilesystemSecurityException("Access denied: path traversal rejected")
        }
        return canonical
    }

    fun normalizeVirtualPath(rawPath: String): String {
        val cleaned = rawPath.trim().replace('\\', '/')
        val expanded = when {
            cleaned.isEmpty() || cleaned == "~" -> "/home/tower"
            cleaned.startsWith("~/") -> "/home/tower/${cleaned.removePrefix("~/")}"
            cleaned.startsWith("/") -> cleaned
            else -> "/home/tower/$cleaned"
        }
        val stack = mutableListOf<String>()
        for (segment in expanded.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> {
                    throw FilesystemSecurityException("Path traversal '..' is prohibited")
                }
                else -> {
                    if (segment.contains('\u0000')) throw FilesystemSecurityException("Invalid path segment")
                    stack.add(segment)
                }
            }
        }
        return "/" + stack.joinToString("/")
    }

    fun toVirtualPath(file: File): String {
        val canonical = file.canonicalFile
        if (!canonical.toPath().startsWith(rootCanonical.toPath())) {
            throw FilesystemSecurityException("Path outside Linux rootfs")
        }
        val rel = rootCanonical.toPath().relativize(canonical.toPath()).toString().replace(File.separatorChar, '/')
        return if (rel.isEmpty()) "/" else "/$rel"
    }

    fun listDirectory(virtualPath: String): JSONObject {
        val dir = resolveSafe(virtualPath)
        if (!dir.exists()) throw FileNotFoundApiException("Directory does not exist: $virtualPath")
        if (!dir.isDirectory) throw IllegalArgumentException("Not a directory: $virtualPath")

        val normPath = toVirtualPath(dir)
        val entries = (dir.listFiles() ?: emptyArray())
            .filter { it.name != ".mobile-tower-installed" }
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.US) })

        val arr = JSONArray()
        for (entry in entries) {
            arr.put(fileMetadataJson(entry))
        }

        val breadcrumbs = JSONArray()
        breadcrumbs.put(JSONObject().put("name", "/").put("path", "/"))
        if (normPath != "/") {
            var acc = ""
            for (part in normPath.removePrefix("/").split('/')) {
                acc += "/$part"
                breadcrumbs.put(JSONObject().put("name", part).put("path", acc))
            }
        }

        val storage = JSONObject()
            .put("totalBytes", rootCanonical.totalSpace)
            .put("freeBytes", rootCanonical.usableSpace)
            .put("workspaceBytes", computeBoundedSize(File(rootCanonical, "home/tower")))

        return JSONObject()
            .put("path", normPath)
            .put("breadcrumbs", breadcrumbs)
            .put("entries", arr)
            .put("storage", storage)
    }

    fun search(virtualPath: String, query: String, maxResults: Int = 80): JSONObject {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return JSONObject().put("path", virtualPath).put("results", JSONArray())

        val startDir = resolveSafe(virtualPath)
        if (!startDir.exists() || !startDir.isDirectory) {
            throw FileNotFoundApiException("Search root does not exist: $virtualPath")
        }

        val results = JSONArray()
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(startDir to 0)
        var visited = 0

        while (queue.isNotEmpty() && results.length() < maxResults && visited < 4000) {
            val (current, depth) = queue.removeFirst()
            visited++
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.name == ".mobile-tower-installed") continue
                if (child.name.lowercase(Locale.US).contains(q)) {
                    results.put(fileMetadataJson(child))
                    if (results.length() >= maxResults) break
                }
                if (child.isDirectory && !Files.isSymbolicLink(child.toPath()) && depth < 7) {
                    queue.add(child to (depth + 1))
                }
            }
        }

        return JSONObject()
            .put("path", toVirtualPath(startDir))
            .put("query", query)
            .put("results", results)
    }

    fun readTextPreview(virtualPath: String, maxBytes: Int = 262_144): JSONObject {
        val file = resolveSafe(virtualPath)
        if (!file.exists() || !file.isFile) throw FileNotFoundApiException("File not found: $virtualPath")

        val length = file.length()
        val toRead = minOf(length, maxBytes.toLong()).toInt()
        val bytes = file.inputStream().use { input ->
            val buf = ByteArray(toRead)
            var offset = 0
            while (offset < toRead) {
                val r = input.read(buf, offset, toRead - offset)
                if (r < 0) break
                offset += r
            }
            if (offset == toRead) buf else buf.copyOf(offset)
        }
        val isBinary = bytes.any { it == 0.toByte() }
        return JSONObject()
            .put("path", toVirtualPath(file))
            .put("name", file.name)
            .put("size", length)
            .put("truncated", length > maxBytes)
            .put("isBinary", isBinary)
            .put("content", if (isBinary) "" else String(bytes, Charsets.UTF_8))
    }

    fun resolveDownloadFile(virtualPath: String): File {
        val file = resolveSafe(virtualPath)
        if (!file.exists() || !file.isFile) throw FileNotFoundApiException("File not found: $virtualPath")
        return file
    }

    fun fileInfo(virtualPath: String): JSONObject {
        val target = resolveSafe(virtualPath)
        if (!target.exists() && !Files.isSymbolicLink(target.toPath())) {
            throw FileNotFoundApiException("Entry not found: $virtualPath")
        }
        val meta = fileMetadataJson(target)
        val mime = if (target.isDirectory) "inode/directory" else mimeTypeForName(target.name)
        meta.put("mimeType", mime)
        if (Files.isSymbolicLink(target.toPath())) {
            meta.put("symlinkTarget", runCatching { Files.readSymbolicLink(target.toPath()).toString() }.getOrNull() ?: "")
        }
        if (target.isFile && target.length() <= 256L * 1024L * 1024L) {
            meta.put("sha256", sha256Hex(target))
        }
        val ext = target.extension.lowercase(Locale.US)
        if (target.isFile && ext in setOf("exe", "dll", "msi")) {
            meta.put("peInfo", inspectPeHeader(target))
        }
        return meta
    }

    fun mimeTypeForName(name: String): String {
        val lower = name.lowercase(Locale.US)
        val ext = lower.substringAfterLast('.', "")
        return when (ext) {
            "pdf" -> "application/pdf"
            "txt", "log", "conf", "ini", "env" -> "text/plain; charset=utf-8"
            "md", "markdown" -> "text/markdown; charset=utf-8"
            "html", "htm" -> "text/html; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "csv" -> "text/csv; charset=utf-8"
            "json" -> "application/json; charset=utf-8"
            "xml" -> "application/xml; charset=utf-8"
            "js", "mjs", "cjs" -> "text/javascript; charset=utf-8"
            "ts", "tsx", "jsx", "py", "kt", "kts", "java", "dart", "yaml", "yml", "toml", "sh", "bash", "zsh" ->
                "text/plain; charset=utf-8"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "svg" -> "image/svg+xml"
            "bmp" -> "image/bmp"
            "tif", "tiff" -> "image/tiff"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "flac" -> "audio/flac"
            "m4a" -> "audio/mp4"
            "zip" -> "application/zip"
            "tar" -> "application/x-tar"
            "gz", "tgz" -> "application/gzip"
            "7z" -> "application/x-7z-compressed"
            "exe", "msi", "dll" -> "application/vnd.microsoft.portable-executable"
            else -> "application/octet-stream"
        }
    }

    fun listArchive(virtualPath: String): JSONObject {
        val file = resolveDownloadFile(virtualPath)
        val lower = file.name.lowercase(Locale.US)
        val entries = JSONArray()
        var totalUncompressed = 0L
        val maxEntries = 1000

        when {
            lower.endsWith(".zip") -> {
                ZipFile.builder().setFile(file).get().use { zip ->
                    val en = zip.entries
                    var count = 0
                    while (en.hasMoreElements() && count < maxEntries) {
                        val e = en.nextElement()
                        entries.put(
                            JSONObject()
                                .put("name", e.name)
                                .put("size", e.size.coerceAtLeast(0L))
                                .put("isDir", e.isDirectory)
                        )
                        if (!e.isDirectory && e.size > 0) totalUncompressed += e.size
                        count++
                    }
                }
            }
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> {
                TarArchiveInputStream(GZIPInputStream(BufferedInputStream(FileInputStream(file)))).use { tar ->
                    var count = 0
                    while (count < maxEntries) {
                        val e = tar.nextEntry ?: break
                        entries.put(
                            JSONObject()
                                .put("name", e.name)
                                .put("size", e.size.coerceAtLeast(0L))
                                .put("isDir", e.isDirectory)
                        )
                        if (!e.isDirectory && e.size > 0) totalUncompressed += e.size
                        count++
                    }
                }
            }
            lower.endsWith(".tar") -> {
                TarArchiveInputStream(BufferedInputStream(FileInputStream(file))).use { tar ->
                    var count = 0
                    while (count < maxEntries) {
                        val e = tar.nextEntry ?: break
                        entries.put(
                            JSONObject()
                                .put("name", e.name)
                                .put("size", e.size.coerceAtLeast(0L))
                                .put("isDir", e.isDirectory)
                        )
                        if (!e.isDirectory && e.size > 0) totalUncompressed += e.size
                        count++
                    }
                }
            }
            lower.endsWith(".7z") -> {
                try {
                    SevenZFile.builder().setFile(file).get().use { sz ->
                        var count = 0
                        while (count < maxEntries) {
                            val e = sz.nextEntry ?: break
                            entries.put(
                                JSONObject()
                                    .put("name", e.name)
                                    .put("size", e.size.coerceAtLeast(0L))
                                    .put("isDir", e.isDirectory)
                            )
                            if (!e.isDirectory && e.size > 0) totalUncompressed += e.size
                            count++
                        }
                    }
                } catch (t: Throwable) {
                    throw IllegalArgumentException("7z inspection failed: ${t.message ?: "unsupported codec"}")
                }
            }
            else -> throw IllegalArgumentException("Unsupported archive format: ${file.name}")
        }

        return JSONObject()
            .put("path", toVirtualPath(file))
            .put("name", file.name)
            .put("entryCount", entries.length())
            .put("totalUncompressedBytes", totalUncompressed)
            .put("entries", entries)
    }

    fun extractArchive(virtualPath: String, destDirVirtualPath: String? = null): JSONObject {
        val archiveFile = resolveDownloadFile(virtualPath)
        val defaultDest = "${toVirtualPath(archiveFile.parentFile!!).trimEnd('/')}/${archiveFile.nameWithoutExtension}"
        val destDir = resolveSafe(destDirVirtualPath?.takeIf { it.isNotBlank() } ?: defaultDest)
        ensureWritableLocation(toVirtualPath(destDir))
        destDir.mkdirs()
        if (!destDir.isDirectory) throw IllegalStateException("Extraction destination is not a directory")
        val destCanonical = destDir.canonicalFile

        val lower = archiveFile.name.lowercase(Locale.US)
        val maxExtractedBytes = 512L * 1024L * 1024L
        val maxEntries = 5000
        var totalExtracted = 0L
        var extractedFiles = 0

        fun safeArchiveTarget(entryName: String): File {
            val clean = entryName.replace('\\', '/').trimStart('/')
            if (clean.isEmpty() || clean.split('/').any { it == ".." }) {
                throw FilesystemSecurityException("Archive contains unsafe path traversal entry: $entryName")
            }
            val candidate = File(destCanonical, clean).canonicalFile
            if (!candidate.toPath().startsWith(destCanonical.toPath())) {
                throw FilesystemSecurityException("Archive entry escapes target folder: $entryName")
            }
            return candidate
        }

        when {
            lower.endsWith(".zip") -> {
                ZipFile.builder().setFile(archiveFile).get().use { zip ->
                    val en = zip.entries
                    while (en.hasMoreElements()) {
                        val e = en.nextElement()
                        if (++extractedFiles > maxEntries) throw IllegalStateException("Archive exceeds entry limit")
                        val target = safeArchiveTarget(e.name)
                        if (e.isDirectory) {
                            target.mkdirs()
                        } else if (!e.isUnixSymlink) {
                            target.parentFile?.mkdirs()
                            zip.getInputStream(e).use { input ->
                                FileOutputStream(target).use { out ->
                                    val buf = ByteArray(16 * 1024)
                                    while (true) {
                                        val r = input.read(buf)
                                        if (r < 0) break
                                        totalExtracted += r
                                        if (totalExtracted > maxExtractedBytes) throw IllegalStateException("Extracted size limit exceeded")
                                        out.write(buf, 0, r)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") || lower.endsWith(".tar") -> {
                val baseStream = BufferedInputStream(FileInputStream(archiveFile))
                val tarStream = if (lower.endsWith(".tar")) TarArchiveInputStream(baseStream)
                else TarArchiveInputStream(GZIPInputStream(baseStream))
                tarStream.use { tar ->
                    while (true) {
                        val e = tar.nextEntry ?: break
                        if (++extractedFiles > maxEntries) throw IllegalStateException("Archive exceeds entry limit")
                        val target = safeArchiveTarget(e.name)
                        if (e.isDirectory) {
                            target.mkdirs()
                        } else if (e.isFile) {
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { out ->
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    val r = tar.read(buf)
                                    if (r < 0) break
                                    totalExtracted += r
                                    if (totalExtracted > maxExtractedBytes) throw IllegalStateException("Extracted size limit exceeded")
                                    out.write(buf, 0, r)
                                }
                            }
                        }
                    }
                }
            }
            lower.endsWith(".7z") -> {
                try {
                    SevenZFile.builder().setFile(archiveFile).get().use { sz ->
                        while (true) {
                            val e = sz.nextEntry ?: break
                            if (++extractedFiles > maxEntries) throw IllegalStateException("Archive exceeds entry limit")
                            val target = safeArchiveTarget(e.name)
                            if (e.isDirectory) {
                                target.mkdirs()
                            } else {
                                target.parentFile?.mkdirs()
                                FileOutputStream(target).use { out ->
                                    val buf = ByteArray(16 * 1024)
                                    while (true) {
                                        val r = sz.read(buf)
                                        if (r < 0) break
                                        totalExtracted += r
                                        if (totalExtracted > maxExtractedBytes) throw IllegalStateException("Extracted size limit exceeded")
                                        out.write(buf, 0, r)
                                    }
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    throw IllegalArgumentException("7z extraction failed: ${t.message ?: "unsupported codec"}")
                }
            }
            else -> throw IllegalArgumentException("Unsupported archive format: ${archiveFile.name}")
        }

        return JSONObject()
            .put("archive", toVirtualPath(archiveFile))
            .put("destination", toVirtualPath(destCanonical))
            .put("extractedEntries", extractedFiles)
            .put("extractedBytes", totalExtracted)
    }

    fun createDirectory(virtualPath: String): JSONObject {
        val dir = resolveSafe(virtualPath)
        ensureWritableLocation(toVirtualPath(dir))
        if (dir.exists()) throw IllegalStateException("Already exists: $virtualPath")
        if (!dir.mkdirs()) throw IllegalStateException("Could not create directory: $virtualPath")
        return fileMetadataJson(dir)
    }

    fun createFile(virtualPath: String, content: String = ""): JSONObject {
        val file = resolveSafe(virtualPath)
        ensureWritableLocation(toVirtualPath(file))
        file.parentFile?.mkdirs()
        if (file.exists()) throw IllegalStateException("File already exists: $virtualPath")
        file.writeText(content, Charsets.UTF_8)
        return fileMetadataJson(file)
    }

    fun writeFile(virtualPath: String, content: String): JSONObject {
        val file = resolveSafe(virtualPath)
        ensureWritableLocation(toVirtualPath(file))
        if (file.isDirectory) throw IllegalArgumentException("Cannot write text to a directory")
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return fileMetadataJson(file)
    }

    fun renameEntry(virtualPath: String, newName: String): JSONObject {
        val cleanName = sanitizeSingleName(newName)
        val source = resolveSafe(virtualPath)
        val norm = toVirtualPath(source)
        if (norm in protectedSystemPaths) {
            throw FilesystemSecurityException("Cannot rename protected system directory: $norm")
        }
        if (!source.exists()) throw FileNotFoundApiException("Entry not found: $virtualPath")
        val target = resolveSafe(source.parentFile?.let { "${toVirtualPath(it).trimEnd('/')}/$cleanName" } ?: "/$cleanName")
        if (target.exists()) throw IllegalStateException("Target already exists: $cleanName")
        if (!source.renameTo(target)) throw IllegalStateException("Rename failed")
        return fileMetadataJson(target)
    }

    fun copyEntry(sourceVirtualPath: String, destDirOrPath: String): JSONObject {
        val source = resolveSafe(sourceVirtualPath)
        if (!source.exists()) throw FileNotFoundApiException("Source not found: $sourceVirtualPath")
        val destCandidate = resolveSafe(destDirOrPath)
        val target = if (destCandidate.isDirectory) {
            resolveSafe("${toVirtualPath(destCandidate).trimEnd('/')}/${source.name}")
        } else {
            destCandidate
        }
        ensureWritableLocation(toVirtualPath(target))
        if (target.canonicalFile == source.canonicalFile) {
            val copyName = "${source.nameWithoutExtension}_copy${if (source.extension.isNotEmpty()) ".${source.extension}" else ""}"
            val autoTarget = resolveSafe("${toVirtualPath(source.parentFile!!).trimEnd('/')}/$copyName")
            source.copyRecursively(autoTarget, overwrite = false)
            return fileMetadataJson(autoTarget)
        }
        if (target.exists()) throw IllegalStateException("Destination already exists")
        source.copyRecursively(target, overwrite = false)
        return fileMetadataJson(target)
    }

    fun moveEntry(sourceVirtualPath: String, destDirOrPath: String): JSONObject {
        val source = resolveSafe(sourceVirtualPath)
        val sourceNorm = toVirtualPath(source)
        if (sourceNorm in protectedSystemPaths) {
            throw FilesystemSecurityException("Cannot move protected system directory: $sourceNorm")
        }
        if (!source.exists()) throw FileNotFoundApiException("Source not found: $sourceVirtualPath")
        val destCandidate = resolveSafe(destDirOrPath)
        val target = if (destCandidate.isDirectory) {
            resolveSafe("${toVirtualPath(destCandidate).trimEnd('/')}/${source.name}")
        } else {
            destCandidate
        }
        ensureWritableLocation(toVirtualPath(target))
        if (target.exists()) throw IllegalStateException("Destination already exists")
        if (!source.renameTo(target)) {
            source.copyRecursively(target, overwrite = false)
            source.deleteRecursively()
        }
        return fileMetadataJson(target)
    }

    fun deleteEntry(virtualPath: String): JSONObject {
        val target = resolveSafe(virtualPath)
        val norm = toVirtualPath(target)
        if (norm in protectedSystemPaths) {
            throw FilesystemSecurityException("Cannot delete protected system directory: $norm")
        }
        if (!target.exists() && !Files.isSymbolicLink(target.toPath())) {
            throw FileNotFoundApiException("Entry not found: $virtualPath")
        }
        val deleted = if (Files.isSymbolicLink(target.toPath())) {
            target.delete()
        } else {
            target.deleteRecursively()
        }
        if (!deleted) throw IllegalStateException("Failed to delete $norm")
        return JSONObject().put("deleted", norm)
    }

    fun saveUpload(destDirPath: String, rawFilename: String, bytes: ByteArray): JSONObject {
        val safeName = sanitizeSingleName(rawFilename)
        val dir = resolveSafe(destDirPath)
        if (!dir.exists() || !dir.isDirectory) {
            throw FileNotFoundApiException("Upload target directory does not exist: $destDirPath")
        }
        val target = resolveSafe("${toVirtualPath(dir).trimEnd('/')}/$safeName")
        ensureWritableLocation(toVirtualPath(target))
        target.writeBytes(bytes)
        return fileMetadataJson(target)
    }

    private fun ensureWritableLocation(normPath: String) {
        if (normPath == "/") {
            throw FilesystemSecurityException("Cannot overwrite root /")
        }
        // Allow writing in /home, /tmp, /root, /var, /opt, and /etc/mobiletower
        val writablePrefixes = listOf("/home/", "/tmp/", "/root/", "/var/", "/opt/")
        val isAllowed = writablePrefixes.any { normPath.startsWith(it) } ||
            normPath == "/home/tower"
        if (!isAllowed) {
            throw FilesystemSecurityException("Write operations are restricted to user directories (/home, /tmp, /root, /var, /opt)")
        }
    }

    private fun sanitizeSingleName(name: String): String {
        val clean = name.trim().substringAfterLast('/').substringAfterLast('\\')
        if (clean.isEmpty() || clean == "." || clean == ".." || clean.contains('\u0000')) {
            throw FilesystemSecurityException("Invalid filename")
        }
        return clean
    }

    private fun fileMetadataJson(file: File): JSONObject {
        val isSym = Files.isSymbolicLink(file.toPath())
        val isDir = file.isDirectory
        val ext = if (isDir) "" else file.extension.lowercase(Locale.US)
        val perms = buildString {
            append(if (isDir) 'd' else if (isSym) 'l' else '-')
            append(if (file.canRead()) 'r' else '-')
            append(if (file.canWrite()) 'w' else '-')
            append(if (file.canExecute()) 'x' else '-')
        }
        return JSONObject()
            .put("name", file.name)
            .put("path", toVirtualPath(file))
            .put("isDir", isDir)
            .put("isSymlink", isSym)
            .put("size", if (isDir) 0L else file.length())
            .put("modifiedAt", file.lastModified())
            .put("extension", ext)
            .put("category", categorize(isDir, ext))
            .put("permissions", perms)
    }

    private fun categorize(isDir: Boolean, ext: String): String = when {
        isDir -> "folder"
        ext in setOf("pdf") -> "pdf"
        ext in setOf("txt", "md", "log", "csv", "html", "htm") -> "text"
        ext in setOf("js", "ts", "tsx", "jsx", "py", "kt", "kts", "java", "dart", "css", "json", "xml", "yaml", "yml", "toml", "sh", "bash", "conf") -> "code"
        ext in setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "bmp", "tif", "tiff") -> "image"
        ext in setOf("mp3", "wav", "ogg", "flac", "m4a") -> "audio"
        ext in setOf("mp4", "mkv", "webm", "mov") -> "video"
        ext in setOf("zip", "tar", "gz", "tgz", "xz", "7z", "apk") -> "archive"
        ext in setOf("exe", "msi", "dll") -> "exe"
        else -> "file"
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun inspectPeHeader(file: File): JSONObject {
        val result = JSONObject().put("validPe", false)
        if (file.length() < 64) return result
        try {
            RandomAccessFile(file, "r").use { raf ->
                val dos = ByteArray(64)
                raf.readFully(dos)
                if (dos[0] != 'M'.code.toByte() || dos[1] != 'Z'.code.toByte()) return result
                val peOffset = ByteBuffer.wrap(dos, 0x3C, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong()
                if (peOffset < 0 || peOffset + 24 > file.length()) return result

                raf.seek(peOffset)
                val coff = ByteArray(24)
                raf.readFully(coff)
                if (coff[0] != 'P'.code.toByte() || coff[1] != 'E'.code.toByte() || coff[2] != 0.toByte() || coff[3] != 0.toByte()) {
                    return result
                }
                val machine = ByteBuffer.wrap(coff, 4, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                val optHeaderSize = ByteBuffer.wrap(coff, 20, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                val arch = when (machine) {
                    0x014C -> "x86 (32-bit Intel)"
                    0x8664 -> "x86_64 (64-bit AMD64)"
                    0xAA64 -> "ARM64 (Windows on ARM)"
                    0x01C4 -> "ARMv7 Thumb-2"
                    else -> "Unknown (0x${machine.toString(16)})"
                }

                var subsystem = "Unknown"
                var formatType = "PE"
                if (optHeaderSize >= 70 && peOffset + 24 + 70 <= file.length()) {
                    val opt = ByteArray(minOf(optHeaderSize, 96))
                    raf.readFully(opt)
                    val magic = ByteBuffer.wrap(opt, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                    formatType = when (magic) {
                        0x010B -> "PE32"
                        0x020B -> "PE32+ (64-bit)"
                        else -> "PE"
                    }
                    val sub = ByteBuffer.wrap(opt, 68, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                    subsystem = when (sub) {
                        1 -> "Native Driver"
                        2 -> "Windows GUI Application"
                        3 -> "Windows Console Application"
                        else -> "Subsystem #$sub"
                    }
                }

                result
                    .put("validPe", true)
                    .put("format", formatType)
                    .put("architecture", arch)
                    .put("subsystem", subsystem)
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun computeBoundedSize(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        var count = 0
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty() && count < 2000) {
            val f = stack.removeFirst()
            count++
            if (f.isFile) {
                total += f.length()
            } else if (f.isDirectory && !Files.isSymbolicLink(f.toPath())) {
                f.listFiles()?.forEach { stack.add(it) }
            }
        }
        return total
    }
}
