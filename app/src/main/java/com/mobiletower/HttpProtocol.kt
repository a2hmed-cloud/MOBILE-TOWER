package com.mobiletower

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.util.Locale

data class HttpRequest(
    val method: String,
    val rawTarget: String,
    val path: String,
    val queryParams: Map<String, String>,
    val headers: Map<String, String>,
    val body: ByteArray
) {
    fun jsonBody(): JSONObject {
        if (body.isEmpty()) return JSONObject()
        return JSONObject(String(body, Charsets.UTF_8))
    }
}

object HttpProtocol {
    private const val MAX_HEADER_BYTES = 32 * 1024
    private const val MAX_BODY_BYTES = 64 * 1024 * 1024

    fun readRequest(input: InputStream): HttpRequest? =
        readRequest(input as? BufferedInputStream ?: BufferedInputStream(input, 16384))

    fun readRequest(buffered: BufferedInputStream): HttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var state = 0
        var totalHeader = 0

        while (true) {
            val b = buffered.read()
            if (b < 0) return null
            headerBytes.write(b)
            totalHeader++
            if (totalHeader > MAX_HEADER_BYTES) throw IllegalArgumentException("HTTP headers too large")

            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\n'.code && state == 2 -> 4 // tolerate LF-only
                else -> 0
            }
            if (state == 4) break
        }

        val headerText = String(headerBytes.toByteArray(), Charsets.ISO_8859_1)
        val lines = headerText.split(Regex("\r?\n")).filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null

        val requestParts = lines[0].split(' ')
        if (requestParts.size < 2) return null
        val method = requestParts[0].uppercase(Locale.US)
        val rawTarget = requestParts[1]

        val qIdx = rawTarget.indexOf('?')
        val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
        val queryString = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""
        val queryParams = parseQuery(queryString)

        val headers = mutableMapOf<String, String>()
        for (i in 1 until lines.size) {
            val colon = lines[i].indexOf(':')
            if (colon > 0) {
                val key = lines[i].substring(0, colon).trim().lowercase(Locale.US)
                val value = lines[i].substring(colon + 1).trim()
                headers[key] = value
            }
        }

        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        if (contentLength > MAX_BODY_BYTES) {
            throw IllegalArgumentException("Request body exceeds limit")
        }

        val body = if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = buffered.read(buf, offset, contentLength - offset)
                if (read < 0) break
                offset += read
            }
            if (offset == contentLength) buf else buf.copyOf(offset)
        } else {
            ByteArray(0)
        }

        return HttpRequest(
            method = method,
            rawTarget = rawTarget,
            path = path,
            queryParams = queryParams,
            headers = headers,
            body = body
        )
    }

    fun parseQuery(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()
        val map = mutableMapOf<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = decodeUrl(if (eq >= 0) pair.substring(0, eq) else pair)
            val value = decodeUrl(if (eq >= 0) pair.substring(eq + 1) else "")
            if (key.isNotEmpty()) map[key] = value
        }
        return map
    }

    private fun decodeUrl(raw: String): String = try {
        URLDecoder.decode(raw, "UTF-8")
    } catch (_: Exception) {
        raw
    }

    fun sendJson(output: OutputStream, status: String, json: JSONObject, extraHeaders: Map<String, String> = emptyMap()) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        sendBytes(output, status, "application/json; charset=utf-8", bytes, extraHeaders)
    }

    fun sendError(output: OutputStream, status: String, message: String) {
        sendJson(output, status, JSONObject().put("error", message))
    }

    fun sendBytes(
        output: OutputStream,
        status: String,
        contentType: String,
        bytes: ByteArray,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(bytes.size).append("\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in extraHeaders) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.UTF_8))
        output.write(bytes)
        output.flush()
    }

    fun sendFileDownload(output: OutputStream, file: File) {
        val size = file.length()
        val safeName = file.name.replace("\"", "_")
        val sb = StringBuilder()
        sb.append("HTTP/1.1 200 OK\r\n")
        sb.append("Content-Type: application/octet-stream\r\n")
        sb.append("Content-Disposition: attachment; filename=\"").append(safeName).append("\"\r\n")
        sb.append("Content-Length: ").append(size).append("\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.UTF_8))
        file.inputStream().use { input ->
            val buf = ByteArray(32768)
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                output.write(buf, 0, r)
            }
        }
        output.flush()
    }

    fun parseByteRange(rangeHeader: String?, fileLength: Long): LongRange? {
        if (rangeHeader.isNullOrBlank() || fileLength <= 0L) return null
        val match = Regex("""^bytes=(\d*)-(\d*)$""").find(rangeHeader.trim().lowercase(Locale.US))
            ?: return null
        val startStr = match.groupValues[1]
        val endStr = match.groupValues[2]
        if (startStr.isEmpty() && endStr.isEmpty()) return null

        return if (startStr.isNotEmpty()) {
            val start = startStr.toLongOrNull() ?: return null
            if (start >= fileLength) return -1L..-1L
            val end = if (endStr.isNotEmpty()) (endStr.toLongOrNull() ?: (fileLength - 1)).coerceAtMost(fileLength - 1) else (fileLength - 1)
            if (end < start) -1L..-1L else start..end
        } else {
            val suffix = endStr.toLongOrNull() ?: return null
            if (suffix <= 0L) return -1L..-1L
            val start = (fileLength - suffix).coerceAtLeast(0L)
            start..(fileLength - 1)
        }
    }

    fun sendFileInline(output: OutputStream, file: File, contentType: String, rangeHeader: String? = null) {
        val total = file.length()
        val parsedRange = parseByteRange(rangeHeader, total)
        if (parsedRange != null && parsedRange.first < 0L) {
            val sb = StringBuilder()
            sb.append("HTTP/1.1 416 Range Not Satisfiable\r\n")
            sb.append("Content-Range: bytes */").append(total).append("\r\n")
            sb.append("Content-Length: 0\r\n")
            sb.append("Connection: close\r\n\r\n")
            output.write(sb.toString().toByteArray(Charsets.UTF_8))
            output.flush()
            return
        }

        val start = parsedRange?.first ?: 0L
        val end = parsedRange?.last ?: (total - 1L).coerceAtLeast(0L)
        val length = if (total == 0L) 0L else (end - start + 1L)
        val status = if (parsedRange != null) "206 Partial Content" else "200 OK"
        val safeName = file.name.replace("\"", "_")

        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Disposition: inline; filename=\"").append(safeName).append("\"\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        if (parsedRange != null) {
            sb.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(total).append("\r\n")
        }
        sb.append("Content-Length: ").append(length).append("\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        if (contentType.startsWith("text/html") || contentType.startsWith("image/svg+xml")) {
            sb.append("Content-Security-Policy: sandbox\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.UTF_8))

        if (length > 0L) {
            java.io.RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                val buf = ByteArray(32768)
                var remaining = length
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val r = raf.read(buf, 0, toRead)
                    if (r < 0) break
                    output.write(buf, 0, r)
                    remaining -= r
                }
            }
        }
        output.flush()
    }
}
