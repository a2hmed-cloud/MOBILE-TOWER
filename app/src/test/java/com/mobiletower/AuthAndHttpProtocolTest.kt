package com.mobiletower

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class AuthAndHttpProtocolTest {

    @Test
    fun `pairing code verification and session token lifecycle`() {
        val auth = SessionAuthManager()
        val code = auth.currentPairingCode
        assertEquals(8, code.length)

        assertFalse(auth.verifyPairingCode("WRONG123"))
        assertTrue(auth.verifyPairingCode(code.lowercase()))

        val token = auth.issueSessionToken()
        assertTrue(auth.isValidToken(token))
        assertEquals(
            token,
            auth.extractTokenFromRequest(mapOf("cookie" to "foo=bar; mt_session=$token"))
        )
        assertEquals(
            token,
            auth.extractTokenFromRequest(mapOf("authorization" to "Bearer $token"))
        )

        auth.revokeToken(token)
        assertFalse(auth.isValidToken(token))
        assertNull(auth.extractTokenFromRequest(emptyMap()))
    }

    @Test
    fun `parses HTTP request with decoded query and body`() {
        val raw = (
            "POST /api/files/write?path=%2Fhome%2Ftower%2Ftest.txt HTTP/1.1\r\n" +
                "Host: 192.168.1.10:8765\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: 17\r\n\r\n" +
                "{\"content\":\"abc\"}"
            ).toByteArray(Charsets.UTF_8)

        val req = HttpProtocol.readRequest(ByteArrayInputStream(raw))
        assertNotNull(req)
        assertEquals("POST", req!!.method)
        assertEquals("/api/files/write", req.path)
        assertEquals("/home/tower/test.txt", req.queryParams["path"])
        assertEquals("abc", req.jsonBody().getString("content"))
    }

    @Test
    fun `parses byte ranges and streams 206 Partial Content`() {
        val range = HttpProtocol.parseByteRange("bytes=2-5", 10L)
        assertEquals(2L..5L, range)

        val invalidRange = HttpProtocol.parseByteRange("bytes=50-60", 10L)
        assertEquals(-1L, invalidRange?.first)

        val tmp = java.io.File.createTempFile("mt-range", ".txt").apply {
            writeText("0123456789")
            deleteOnExit()
        }
        val baos = java.io.ByteArrayOutputStream()
        HttpProtocol.sendFileInline(baos, tmp, "text/plain", "bytes=3-6")
        val rawResp = baos.toString(Charsets.UTF_8.name())
        assertTrue(rawResp.startsWith("HTTP/1.1 206 Partial Content"))
        assertTrue(rawResp.contains("Content-Range: bytes 3-6/10"))
        assertTrue(rawResp.endsWith("\r\n\r\n3456"))
    }
}
