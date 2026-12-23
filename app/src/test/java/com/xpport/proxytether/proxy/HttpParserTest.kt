package com.xpport.proxytether.proxy

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Base64

class HttpParserTest {

    @Test
    fun readRequestHeadPreservesLeftoverBytes() {
        val raw = "POST http://example.com/upload HTTP/1.1\r\nHost: example.com\r\nContent-Length: 5\r\n\r\nHELLO"
        val result = HttpParser.readRequestHead(ByteArrayInputStream(raw.toByteArray(Charsets.ISO_8859_1)))
        assertNotNull(result)
        assertEquals(
            "POST http://example.com/upload HTTP/1.1\r\nHost: example.com\r\nContent-Length: 5\r\n\r\n",
            String(result!!.headBytes, Charsets.ISO_8859_1),
        )
        assertArrayEquals("HELLO".toByteArray(Charsets.ISO_8859_1), result.leftover)
    }

    @Test
    fun readRequestHeadHandlesSplitTerminatorAcrossChunks() {
        val raw = "CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\nTLS_DATA"
            .toByteArray(Charsets.ISO_8859_1)
        // Drip 1 byte at a time so \r\n\r\n crosses read boundaries.
        val dripStream = object : InputStream() {
            private var pos = 0
            override fun read(): Int = if (pos < raw.size) raw[pos++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= raw.size) return -1
                b[off] = raw[pos++]
                return 1
            }
        }
        val result = HttpParser.readRequestHead(dripStream)
        assertNotNull(result)
        assertTrue(String(result!!.headBytes, Charsets.ISO_8859_1).endsWith("\r\n\r\n"))
        assertEquals(0, result.leftover.size) // 1-byte reads stop right at terminator
    }

    @Test(expected = HttpHeaderTooLargeException::class)
    fun readRequestHeadRejectsHeaderOver32Kb() {
        val hugeHeader = "GET http://example.com/ HTTP/1.1\r\nX-Pad: " + "a".repeat(33 * 1024) + "\r\n\r\n"
        HttpParser.readRequestHead(ByteArrayInputStream(hugeHeader.toByteArray(Charsets.ISO_8859_1)))
    }

    @Test
    fun parseConnectRequestWithIpv4AndIpv6() {
        val ipv4 = HttpParser.parseRequestHead(
            "CONNECT ifconfig.me:443 HTTP/1.1\r\nHost: ifconfig.me:443\r\n\r\n".toByteArray()
        )
        assertTrue(ipv4.isConnect)
        assertEquals("ifconfig.me", ipv4.host)
        assertEquals(443, ipv4.port)

        val ipv6 = HttpParser.parseRequestHead(
            "CONNECT [2001:db8::1]:8443 HTTP/1.1\r\nHost: [2001:db8::1]:8443\r\n\r\n".toByteArray()
        )
        assertTrue(ipv6.isConnect)
        assertEquals("2001:db8::1", ipv6.host)
        assertEquals(8443, ipv6.port)
    }

    @Test(expected = HttpParseException::class)
    fun parseConnectWithoutPortFails() {
        HttpParser.parseRequestHead("CONNECT example.com HTTP/1.1\r\n\r\n".toByteArray())
    }

    @Test
    fun parsePlainHttpFullUrlAndRewriteHeaders() {
        val raw = (
            "GET http://example.com:8080/api/v1/ip?fmt=text HTTP/1.1\r\n" +
                "Host: example.com:8080\r\n" +
                "Proxy-Authorization: Basic dXNlcjpwYXNz\r\n" +
                "Proxy-Connection: keep-alive\r\n" +
                "Connection: keep-alive\r\n" +
                "User-Agent: curl/8.0\r\n\r\n"
            ).toByteArray(Charsets.ISO_8859_1)

        val parsed = HttpParser.parseRequestHead(raw)
        assertFalse(parsed.isConnect)
        assertEquals("GET", parsed.method)
        assertEquals("example.com", parsed.host)
        assertEquals(8080, parsed.port)
        assertEquals("/api/v1/ip?fmt=text", parsed.originPath)

        val forwarded = String(HttpParser.buildForwardRequestHead(parsed), Charsets.ISO_8859_1)
        assertTrue(forwarded.startsWith("GET /api/v1/ip?fmt=text HTTP/1.1\r\n"))
        assertFalse(forwarded.contains("Proxy-Authorization", ignoreCase = true))
        assertFalse(forwarded.contains("Proxy-Connection", ignoreCase = true))
        assertFalse(forwarded.contains("keep-alive", ignoreCase = true))
        assertTrue(forwarded.contains("Connection: close\r\n"))
        assertTrue(forwarded.contains("User-Agent: curl/8.0\r\n"))
    }

    @Test
    fun buildForwardRequestHeadPreservesUpgradeHeaders() {
        val raw = (
            "GET http://example.com/ws HTTP/1.1\r\n" +
                "Host: example.com\r\n" +
                "Proxy-Connection: keep-alive\r\n" +
                "Connection: Upgrade\r\n" +
                "Upgrade: websocket\r\n\r\n"
            ).toByteArray(Charsets.ISO_8859_1)

        val parsed = HttpParser.parseRequestHead(raw)
        val forwarded = String(HttpParser.buildForwardRequestHead(parsed), Charsets.ISO_8859_1)
        assertTrue(forwarded.contains("Connection: Upgrade\r\n"))
        assertTrue(forwarded.contains("Upgrade: websocket\r\n"))
        assertFalse(forwarded.contains("Connection: close\r\n"))
        assertFalse(forwarded.contains("Proxy-Connection", ignoreCase = true))
    }

    @Test
    fun parseBasicProxyAuthHandlesColonsInPassword() {
        val token = Base64.getEncoder().encodeToString("alice:p@ss:word:123".toByteArray(Charsets.UTF_8))
        val headers = listOf(HttpHeader("Proxy-Authorization", "Basic $token"))
        val creds = HttpParser.parseBasicProxyAuthorization(headers)
        assertEquals("alice" to "p@ss:word:123", creds)

        assertNull(HttpParser.parseBasicProxyAuthorization(listOf(HttpHeader("Proxy-Authorization", "Bearer xyz"))))
    }
}
