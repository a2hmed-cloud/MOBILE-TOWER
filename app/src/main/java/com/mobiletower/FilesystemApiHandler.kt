package com.mobiletower

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.Locale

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
        ext in setOf("txt", "md", "log", "json", "xml", "yaml", "yml", "sh", "kt", "js", "css", "html", "py", "conf") -> "text"
        ext in setOf("png", "jpg", "jpeg", "gif", "webp", "svg") -> "image"
        ext in setOf("mp3", "wav", "ogg", "flac", "m4a") -> "audio"
        ext in setOf("mp4", "mkv", "webm", "mov") -> "video"
        ext in setOf("zip", "tar", "gz", "xz", "7z", "apk") -> "archive"
        else -> "file"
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
