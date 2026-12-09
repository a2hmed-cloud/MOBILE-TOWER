package com.mobiletower

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread

/**
 * Pure-Kotlin RFC 6455 WebSocket-to-TCP proxy bridging the web desktop RFB/VNC canvas
 * to the local Xvnc server on 127.0.0.1:<vncPort>.
 */
object WebSocketVncBridge {
    private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

    fun computeAcceptKey(secWebSocketKey: String): String {
        val raw = (secWebSocketKey.trim() + WS_GUID).toByteArray(Charsets.ISO_8859_1)
        val sha1 = MessageDigest.getInstance("SHA-1").digest(raw)
        return Base64.getEncoder().encodeToString(sha1)
    }

    fun isWebSocketUpgrade(headers: Map<String, String>): Boolean {
        val upgrade = headers["upgrade"]?.lowercase() ?: ""
        val conn = headers["connection"]?.lowercase() ?: ""
        return upgrade.contains("websocket") && conn.contains("upgrade") && !headers["sec-websocket-key"].isNullOrBlank()
    }

    fun writeServerFrame(output: OutputStream, opcode: Int, payload: ByteArray, offset: Int = 0, length: Int = payload.size) {
        synchronized(output) {
            output.write(0x80 or (opcode and 0x0F)) // FIN + opcode, unmasked (server -> client)
            when {
                length <= 125 -> output.write(length)
                length <= 65535 -> {
                    output.write(126)
                    output.write((length ushr 8) and 0xFF)
                    output.write(length and 0xFF)
                }
                else -> {
                    output.write(127)
                    val lenLong = length.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        output.write(((lenLong ushr shift) and 0xFFL).toInt())
                    }
                }
            }
            if (length > 0) {
                output.write(payload, offset, length)
            }
            output.flush()
        }
    }

    data class WebSocketFrame(
        val fin: Boolean,
        val opcode: Int,
        val payload: ByteArray
    )

    fun readClientFrame(input: InputStream): WebSocketFrame? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        if (b1 < 0) throw EOFException("Unexpected EOF in WebSocket frame header")

        val fin = (b0 and 0x80) != 0
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var payloadLen = (b1 and 0x7F).toLong()

        if (payloadLen == 126L) {
            val hi = input.read()
            val lo = input.read()
            if (hi < 0 || lo < 0) throw EOFException("Truncated 16-bit frame length")
            payloadLen = ((hi shl 8) or lo).toLong()
        } else if (payloadLen == 127L) {
            var acc = 0L
            for (i in 0 until 8) {
                val b = input.read()
                if (b < 0) throw EOFException("Truncated 64-bit frame length")
                acc = (acc shl 8) or (b.toLong() and 0xFFL)
            }
            payloadLen = acc
        }

        if (payloadLen < 0L || payloadLen > 16L * 1024L * 1024L) {
            throw IOException("WebSocket frame exceeds 16 MB safety bound")
        }

        val mask = if (masked) {
            ByteArray(4).also { readFully(input, it) }
        } else null

        val payload = ByteArray(payloadLen.toInt())
        if (payload.isNotEmpty()) {
            readFully(input, payload)
            if (mask != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor (mask[i and 3].toInt() and 0xFF)).toByte()
                }
            }
        }
        return WebSocketFrame(fin, opcode, payload)
    }

    fun bridge(
        clientSocket: Socket,
        clientInput: BufferedInputStream,
        clientOutput: OutputStream,
        reqHeaders: Map<String, String>,
        vncPort: Int = DesktopDisplayManager.DEFAULT_VNC_PORT
    ) {
        val wsKey = reqHeaders["sec-websocket-key"]
            ?: throw IllegalArgumentException("Missing Sec-WebSocket-Key")

        val vncSocket = try {
            Socket().apply {
                connect(InetSocketAddress("127.0.0.1", vncPort), 3_000)
                tcpNoDelay = true
            }
        } catch (e: Exception) {
            HttpProtocol.sendError(clientOutput, "503 Service Unavailable", "VNC server is not running on port $vncPort")
            return
        }

        vncSocket.use { target ->
            val accept = computeAcceptKey(wsKey)
            val handshake = buildString {
                append("HTTP/1.1 101 Switching Protocols\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Accept: ").append(accept).append("\r\n")
                val proto = reqHeaders["sec-websocket-protocol"]
                if (!proto.isNullOrBlank()) {
                    val chosen = proto.split(',').first().trim()
                    if (chosen.isNotEmpty()) {
                        append("Sec-WebSocket-Protocol: ").append(chosen).append("\r\n")
                    }
                }
                append("\r\n")
            }
            clientOutput.write(handshake.toByteArray(Charsets.ISO_8859_1))
            clientOutput.flush()

            // Remove short HTTP timeout for long-lived interactive VNC session
            clientSocket.soTimeout = 0
            val vncIn = target.getInputStream()
            val vncOut = target.getOutputStream()

            val pumpFromVnc = thread(name = "vnc-to-ws", isDaemon = true) {
                val buf = ByteArray(32768)
                try {
                    while (true) {
                        val n = vncIn.read(buf)
                        if (n <= 0) break
                        writeServerFrame(clientOutput, 0x02, buf, 0, n)
                    }
                } catch (_: Exception) {
                } finally {
                    try { clientSocket.close() } catch (_: Exception) {}
                }
            }

            try {
                while (true) {
                    val frame = readClientFrame(clientInput) ?: break
                    when (frame.opcode) {
                        0x00, 0x01, 0x02 -> {
                            if (frame.payload.isNotEmpty()) {
                                vncOut.write(frame.payload)
                                vncOut.flush()
                            }
                        }
                        0x08 -> {
                            try { writeServerFrame(clientOutput, 0x08, ByteArray(0)) } catch (_: Exception) {}
                            break
                        }
                        0x09 -> {
                            writeServerFrame(clientOutput, 0x0A, frame.payload)
                        }
                        0x0A -> Unit // Pong ignored
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { target.close() } catch (_: Exception) {}
                pumpFromVnc.join(500)
            }
        }
    }

    private fun readFully(input: InputStream, dest: ByteArray) {
        var offset = 0
        while (offset < dest.size) {
            val n = input.read(dest, offset, dest.size - offset)
            if (n < 0) throw EOFException("Unexpected end of stream")
            offset += n
        }
    }
}
