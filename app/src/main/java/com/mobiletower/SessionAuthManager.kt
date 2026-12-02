package com.mobiletower

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class HostNotification(
    val id: String,
    val title: String,
    val message: String,
    val timestamp: Long
)

object NotificationBus {
    private val items = mutableListOf<HostNotification>()

    fun post(title: String, message: String) {
        synchronized(items) {
            items.add(0, HostNotification("n-" + UUID.randomUUID().toString().take(6), title, message, System.currentTimeMillis()))
            if (items.size > 30) items.removeAt(items.lastIndex)
        }
    }

    fun listJson(): JSONArray {
        val arr = JSONArray()
        synchronized(items) {
            items.forEach {
                arr.put(
                    JSONObject()
                        .put("id", it.id)
                        .put("title", it.title)
                        .put("message", it.message)
                        .put("timestamp", it.timestamp)
                )
            }
        }
        return arr
    }

    fun clear() {
        synchronized(items) { items.clear() }
    }
}

class SessionAuthManager {
    private val random = SecureRandom()
    private val validTokens = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    var currentPairingCode: String = generatePairingCode()
        private set

    fun rotatePairingCode(): String {
        validTokens.clear()
        val code = generatePairingCode()
        currentPairingCode = code
        return code
    }

    fun clearSessions() {
        validTokens.clear()
    }

    fun verifyPairingCode(supplied: String?): Boolean {
        if (supplied.isNullOrBlank()) return false
        val expected = currentPairingCode.trim().uppercase().toByteArray(Charsets.UTF_8)
        val actual = supplied.trim().uppercase().toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(expected, actual)
    }

    fun issueSessionToken(): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        validTokens.add(token)
        return token
    }

    fun isValidToken(token: String?): Boolean {
        if (token.isNullOrBlank()) return false
        return validTokens.contains(token.trim())
    }

    fun revokeToken(token: String?) {
        if (!token.isNullOrBlank()) validTokens.remove(token.trim())
    }

    fun extractTokenFromRequest(headers: Map<String, String>): String? {
        headers["x-mt-token"]?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        val auth = headers["authorization"]
        if (auth != null && auth.startsWith("Bearer ", ignoreCase = true)) {
            return auth.substring(7).trim()
        }
        val cookieHeader = headers["cookie"] ?: return null
        for (pair in cookieHeader.split(';')) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val name = pair.substring(0, idx).trim()
                val value = pair.substring(idx + 1).trim()
                if (name == "mt_session" && value.isNotEmpty()) return value
            }
        }
        return null
    }

    private fun generatePairingCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..8).map { chars[random.nextInt(chars.length)] }.joinToString("")
    }
}
