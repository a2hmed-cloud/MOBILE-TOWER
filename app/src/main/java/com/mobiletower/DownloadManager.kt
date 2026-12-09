package com.mobiletower

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class ManagedDownload(
    val id: String,
    val url: String,
    val filename: String,
    val destinationDir: String,
    val virtualFilePath: String,
    val expectedSha256: String?,
    @Volatile var actualSha256: String? = null,
    @Volatile var checksumVerified: Boolean? = null,
    @Volatile var status: String = "queued", // "queued" | "downloading" | "paused" | "completed" | "failed" | "cancelled"
    @Volatile var bytesDownloaded: Long = 0L,
    @Volatile var totalBytes: Long = -1L,
    @Volatile var speedBytesPerSec: Long = 0L,
    @Volatile var etaSeconds: Long = -1L,
    @Volatile var supportsRange: Boolean = false,
    @Volatile var errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    @Volatile var updatedAt: Long = System.currentTimeMillis()
) {
    val cancelRequested = AtomicBoolean(false)
    val pauseRequested = AtomicBoolean(false)

    fun toJson(): JSONObject {
        val percent = if (totalBytes > 0) ((bytesDownloaded * 100.0) / totalBytes).coerceIn(0.0, 100.0) else -1.0
        return JSONObject()
            .put("id", id)
            .put("url", url)
            .put("filename", filename)
            .put("destinationDir", destinationDir)
            .put("virtualFilePath", virtualFilePath)
            .put("expectedSha256", expectedSha256 ?: JSONObject.NULL)
            .put("actualSha256", actualSha256 ?: JSONObject.NULL)
            .put("checksumVerified", checksumVerified ?: JSONObject.NULL)
            .put("status", status)
            .put("bytesDownloaded", bytesDownloaded)
            .put("totalBytes", totalBytes)
            .put("percent", percent)
            .put("speedBytesPerSec", speedBytesPerSec)
            .put("etaSeconds", etaSeconds)
            .put("supportsRange", supportsRange)
            .put("errorMessage", errorMessage ?: JSONObject.NULL)
            .put("createdAt", createdAt)
            .put("updatedAt", updatedAt)
    }
}

class DownloadManager(
    private val filesystemHandler: FilesystemApiHandler,
    private val stateFile: File,
    private val maxSizeBytes: Long = 2048L * 1024L * 1024L
) {
    companion object {
        fun fromContext(context: Context, fs: FilesystemApiHandler): DownloadManager {
            return DownloadManager(
                filesystemHandler = fs,
                stateFile = File(context.applicationContext.filesDir, "downloads-state.json")
            )
        }
    }

    private val pool = Executors.newFixedThreadPool(4)
    private val tasks = ConcurrentHashMap<String, ManagedDownload>()
    private val taskOrder = mutableListOf<String>()

    init {
        loadPersistedState()
    }

    fun listDownloads(): JSONObject {
        val arr = JSONArray()
        synchronized(taskOrder) {
            taskOrder.forEach { id ->
                tasks[id]?.let { arr.put(it.toJson()) }
            }
        }
        return JSONObject().put("downloads", arr)
    }

    fun startDownload(
        rawUrl: String,
        destinationDir: String = "/home/tower/Downloads",
        customFilename: String? = null,
        expectedSha256: String? = null,
        userAgent: String? = null
    ): ManagedDownload {
        val cleanUrl = rawUrl.trim()
        require(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) {
            "Only http:// and https:// URLs are supported"
        }

        val dirFile = filesystemHandler.resolveSafe(destinationDir)
        if (!dirFile.exists()) {
            dirFile.mkdirs()
        }
        require(dirFile.isDirectory) { "Destination is not a directory: $destinationDir" }
        val safeDirVirtual = filesystemHandler.toVirtualPath(dirFile)

        val guessed = customFilename?.takeIf { it.isNotBlank() } ?: guessFilenameFromUrl(cleanUrl)
        val safeName = sanitizeFilename(guessed)
        val targetVirtual = "${safeDirVirtual.trimEnd('/')}/$safeName"
        // Ensure target passes canonical + writable sandbox checks
        val targetFile = filesystemHandler.resolveSafe(targetVirtual)
        if (!targetFile.parentFile!!.canonicalFile.toPath().startsWith(dirFile.canonicalFile.toPath())) {
            throw FilesystemSecurityException("Invalid target path")
        }

        val cleanSha = expectedSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (cleanSha != null) {
            require(cleanSha.matches(Regex("[a-f0-9]{64}"))) {
                "Expected SHA-256 must be 64 hexadecimal characters"
            }
        }

        val task = ManagedDownload(
            id = "dl-" + UUID.randomUUID().toString().take(8),
            url = cleanUrl,
            filename = safeName,
            destinationDir = safeDirVirtual,
            virtualFilePath = targetVirtual,
            expectedSha256 = cleanSha,
            status = "queued"
        )
        tasks[task.id] = task
        synchronized(taskOrder) { taskOrder.add(0, task.id) }
        persistState()
        NotificationBus.post("Download Started", "$safeName queued to $safeDirVirtual")
        dispatchWorker(task, resume = false, userAgent = userAgent)
        return task
    }

    fun pauseDownload(id: String): ManagedDownload {
        val task = tasks[id] ?: throw FileNotFoundApiException("Download not found: $id")
        if (task.status == "downloading" || task.status == "queued") {
            task.pauseRequested.set(true)
            task.status = "paused"
            task.speedBytesPerSec = 0L
            task.etaSeconds = -1L
            task.updatedAt = System.currentTimeMillis()
            persistState()
        }
        return task
    }

    fun resumeDownload(id: String): ManagedDownload {
        val task = tasks[id] ?: throw FileNotFoundApiException("Download not found: $id")
        if (task.status == "paused" || task.status == "failed") {
            task.pauseRequested.set(false)
            task.cancelRequested.set(false)
            task.errorMessage = null
            task.status = "queued"
            task.updatedAt = System.currentTimeMillis()
            persistState()
            dispatchWorker(task, resume = true, userAgent = null)
        }
        return task
    }

    fun retryDownload(id: String): ManagedDownload {
        val task = tasks[id] ?: throw FileNotFoundApiException("Download not found: $id")
        task.pauseRequested.set(false)
        task.cancelRequested.set(false)
        task.errorMessage = null
        task.bytesDownloaded = 0L
        task.actualSha256 = null
        task.checksumVerified = null
        task.status = "queued"
        task.updatedAt = System.currentTimeMillis()
        persistState()
        dispatchWorker(task, resume = false, userAgent = null)
        return task
    }

    fun cancelDownload(id: String): ManagedDownload {
        val task = tasks[id] ?: throw FileNotFoundApiException("Download not found: $id")
        task.cancelRequested.set(true)
        task.status = "cancelled"
        task.speedBytesPerSec = 0L
        task.etaSeconds = -1L
        task.updatedAt = System.currentTimeMillis()
        val dest = runCatching { filesystemHandler.resolveSafe(task.virtualFilePath) }.getOrNull()
        dest?.let { File(it.parentFile, "${it.name}.part").delete() }
        persistState()
        return task
    }

    fun removeRecord(id: String): Boolean {
        val removed = tasks.remove(id) ?: return false
        removed.cancelRequested.set(true)
        synchronized(taskOrder) { taskOrder.remove(id) }
        persistState()
        return true
    }

    private fun dispatchWorker(task: ManagedDownload, resume: Boolean, userAgent: String?) {
        pool.execute {
            val destFile = try {
                filesystemHandler.resolveSafe(task.virtualFilePath)
            } catch (e: Exception) {
                task.status = "failed"
                task.errorMessage = e.message ?: "Invalid destination"
                persistState()
                return@execute
            }
            val partFile = File(destFile.parentFile, "${destFile.name}.part")
            if (!resume && partFile.exists()) partFile.delete()

            var existingBytes = if (resume && partFile.isFile) partFile.length() else 0L
            var conn: HttpURLConnection? = null
            try {
                task.status = "downloading"
                task.updatedAt = System.currentTimeMillis()
                conn = (URL(task.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", userAgent ?: "MobileTower-DownloadManager/1.0")
                    if (existingBytes > 0) {
                        setRequestProperty("Range", "bytes=$existingBytes-")
                    }
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("Server returned HTTP $code")
                }

                val isPartial = code == HttpURLConnection.HTTP_PARTIAL
                val contentRange = conn.getHeaderField("Content-Range")
                val acceptRanges = conn.getHeaderField("Accept-Ranges")
                task.supportsRange = isPartial || acceptRanges.equals("bytes", ignoreCase = true)

                if (!isPartial && existingBytes > 0) {
                    // Server ignored Range header; restart cleanly
                    existingBytes = 0L
                    if (partFile.exists()) partFile.delete()
                }

                val contentLen = conn.contentLengthLong
                task.totalBytes = when {
                    contentRange != null && contentRange.contains('/') ->
                        contentRange.substringAfterLast('/').toLongOrNull() ?: -1L
                    isPartial && contentLen > 0 -> existingBytes + contentLen
                    contentLen > 0 -> contentLen
                    else -> -1L
                }
                if (task.totalBytes > maxSizeBytes) {
                    throw IllegalStateException("File exceeds ${maxSizeBytes / (1024 * 1024)} MB safety limit")
                }

                partFile.parentFile?.mkdirs()
                RandomAccessFile(partFile, "rw").use { raf ->
                    if (isPartial && existingBytes > 0) raf.seek(existingBytes) else raf.setLength(0L)
                    var downloaded = existingBytes
                    var sampleStartTime = System.currentTimeMillis()
                    var sampleStartBytes = downloaded

                    conn.inputStream.use { input ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            if (task.cancelRequested.get()) {
                                task.status = "cancelled"
                                partFile.delete()
                                persistState()
                                return@execute
                            }
                            if (task.pauseRequested.get()) {
                                task.status = "paused"
                                task.bytesDownloaded = downloaded
                                task.speedBytesPerSec = 0L
                                task.etaSeconds = -1L
                                persistState()
                                return@execute
                            }
                            val read = input.read(buf)
                            if (read < 0) break
                            downloaded += read
                            if (downloaded > maxSizeBytes) {
                                throw IllegalStateException("Download exceeded safety size limit")
                            }
                            raf.write(buf, 0, read)
                            task.bytesDownloaded = downloaded
                            task.updatedAt = System.currentTimeMillis()

                            val now = System.currentTimeMillis()
                            val elapsed = now - sampleStartTime
                            if (elapsed >= 450L) {
                                val deltaBytes = downloaded - sampleStartBytes
                                val speed = (deltaBytes * 1000L) / elapsed.coerceAtLeast(1L)
                                task.speedBytesPerSec = speed
                                task.etaSeconds = if (task.totalBytes > downloaded && speed > 0) {
                                    (task.totalBytes - downloaded) / speed
                                } else -1L
                                sampleStartTime = now
                                sampleStartBytes = downloaded
                            }
                        }
                    }
                    task.bytesDownloaded = downloaded
                    if (task.totalBytes <= 0) task.totalBytes = downloaded
                }

                if (destFile.exists()) destFile.delete()
                check(partFile.renameTo(destFile)) { "Failed to finalize downloaded file" }

                val actualSha = sha256Hex(destFile)
                task.actualSha256 = actualSha
                if (task.expectedSha256 != null) {
                    val matched = actualSha.equals(task.expectedSha256, ignoreCase = true)
                    task.checksumVerified = matched
                    if (!matched) {
                        task.status = "failed"
                        task.errorMessage = "SHA-256 mismatch (expected ${task.expectedSha256.take(12)}…, got ${actualSha.take(12)}…)"
                        NotificationBus.post("Download Checksum Failed", "${task.filename}: SHA-256 verification failed")
                        persistState()
                        return@execute
                    }
                } else {
                    task.checksumVerified = null
                }

                task.speedBytesPerSec = 0L
                task.etaSeconds = 0L
                task.status = "completed"
                task.updatedAt = System.currentTimeMillis()
                persistState()
                NotificationBus.post("Download Complete", "${task.filename} saved to ${task.destinationDir}")
            } catch (e: Exception) {
                if (!task.pauseRequested.get() && !task.cancelRequested.get()) {
                    task.status = "failed"
                    task.errorMessage = e.message ?: "Download error"
                    task.speedBytesPerSec = 0L
                    task.etaSeconds = -1L
                    task.updatedAt = System.currentTimeMillis()
                    persistState()
                }
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }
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

    private fun guessFilenameFromUrl(url: String): String {
        val tail = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
        return tail.takeIf { it.isNotBlank() } ?: "download_${System.currentTimeMillis()}.bin"
    }

    private fun sanitizeFilename(raw: String): String {
        val clean = raw.trim().substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (clean.isBlank() || clean == "." || clean == "..") "download_${System.currentTimeMillis()}.bin" else clean
    }

    private fun loadPersistedState() {
        if (!stateFile.isFile) return
        try {
            val json = JSONObject(stateFile.readText())
            val arr = json.optJSONArray("downloads") ?: return
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val status = o.optString("status", "failed").let {
                    if (it == "downloading" || it == "queued") "paused" else it
                }
                val item = ManagedDownload(
                    id = o.getString("id"),
                    url = o.getString("url"),
                    filename = o.getString("filename"),
                    destinationDir = o.getString("destinationDir"),
                    virtualFilePath = o.getString("virtualFilePath"),
                    expectedSha256 = o.optString("expectedSha256").takeIf { it.isNotBlank() && it != "null" },
                    actualSha256 = o.optString("actualSha256").takeIf { it.isNotBlank() && it != "null" },
                    checksumVerified = if (o.isNull("checksumVerified")) null else o.optBoolean("checksumVerified"),
                    status = status,
                    bytesDownloaded = o.optLong("bytesDownloaded", 0L),
                    totalBytes = o.optLong("totalBytes", -1L),
                    supportsRange = o.optBoolean("supportsRange", false),
                    errorMessage = o.optString("errorMessage").takeIf { it.isNotBlank() && it != "null" },
                    createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                    updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                )
                tasks[item.id] = item
                taskOrder.add(item.id)
            }
        } catch (_: Exception) {
        }
    }

    private fun persistState() {
        try {
            stateFile.parentFile?.mkdirs()
            val arr = JSONArray()
            synchronized(taskOrder) {
                taskOrder.take(60).forEach { id -> tasks[id]?.let { arr.put(it.toJson()) } }
            }
            stateFile.writeText(JSONObject().put("downloads", arr).toString())
        } catch (_: Exception) {
        }
    }
}
