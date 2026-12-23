package com.xpport.proxytether.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class ProxyEndToEndTest {

    private fun testClientFilter(): ClientFilter = ClientFilter(
        allowLoopbackClientForTest = true,
        allowLoopbackDestinationForTest = true,
    )

    @Test
    fun httpConnectTunnelRelaysDataAndPreservesPipelinedBytes() {
        val echoServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val echoThread = thread(isDaemon = true) {
            try {
                echoServer.accept().use { s ->
                    val buf = ByteArray(1024)
                    val input = s.getInputStream()
                    val output = s.getOutputStream()
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        output.write(buf, 0, n)
                        output.flush()
                    }
                }
            } catch (_: Exception) {
            }
        }

        val server = ProxyServer(
            config = ProxyServerConfig(httpEnabled = true, httpPort = 0, socksEnabled = false),
            clientFilter = testClientFilter(),
        )
        server.start()
        try {
            val proxyPort = server.boundHttpPort!!
            Socket("127.0.0.1", proxyPort).use { client ->
                client.soTimeout = 5000
                val out = client.getOutputStream()
                val input = client.getInputStream()
                // Pipeline CONNECT head + initial tunnel payload in a single write.
                val req = "CONNECT 127.0.0.1:${echoServer.localPort} HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${echoServer.localPort}\r\n\r\nPING_PIPELINED"
                out.write(req.toByteArray(Charsets.ISO_8859_1))
                out.flush()

                val statusHead = readUntilDoubleCrlf(input)
                assertTrue(statusHead.startsWith("HTTP/1.1 200 Connection Established"))

                val echoed = readExact(input, "PING_PIPELINED".length)
                assertEquals("PING_PIPELINED", String(echoed, Charsets.ISO_8859_1))

                out.write("SECOND_MSG".toByteArray(Charsets.ISO_8859_1))
                out.flush()
                client.shutdownOutput()

                val echoed2 = readExact(input, "SECOND_MSG".length)
                assertEquals("SECOND_MSG", String(echoed2, Charsets.ISO_8859_1))
            }

            val stats = server.currentStats()
            assertTrue(stats.bytesUp >= 24L)
            assertTrue(stats.bytesDown >= 24L)
        } finally {
            server.stop()
            echoServer.close()
            echoThread.join(1000)
        }
    }

    @Test
    fun plainHttpForwardsRewrittenHeadAndBody() {
        val capturedRequest = StringBuilder()
        val upstreamServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val upstreamThread = thread(isDaemon = true) {
            try {
                upstreamServer.accept().use { s ->
                    val data = s.getInputStream().readBytes()
                    capturedRequest.append(String(data, Charsets.ISO_8859_1))
                    val resp = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK"
                    s.getOutputStream().write(resp.toByteArray(Charsets.ISO_8859_1))
                    s.getOutputStream().flush()
                }
            } catch (_: Exception) {
            }
        }

        val server = ProxyServer(
            config = ProxyServerConfig(httpEnabled = true, httpPort = 0, socksEnabled = false),
            clientFilter = testClientFilter(),
        )
        server.start()
        try {
            Socket("127.0.0.1", server.boundHttpPort!!).use { client ->
                client.soTimeout = 5000
                val req = "POST http://127.0.0.1:${upstreamServer.localPort}/submit?a=1 HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${upstreamServer.localPort}\r\n" +
                    "Proxy-Connection: keep-alive\r\n" +
                    "Content-Length: 9\r\n\r\nBODY_DATA"
                client.getOutputStream().write(req.toByteArray(Charsets.ISO_8859_1))
                client.getOutputStream().flush()
                client.shutdownOutput()

                val response = String(client.getInputStream().readBytes(), Charsets.ISO_8859_1)
                assertTrue(response.contains("200 OK"))
                assertTrue(response.endsWith("OK"))
            }

            upstreamThread.join(2000)
            val received = capturedRequest.toString()
            assertTrue(received.startsWith("POST /submit?a=1 HTTP/1.1\r\n"))
            assertFalse(received.contains("Proxy-Connection", ignoreCase = true))
            assertTrue(received.contains("Connection: close\r\n"))
            assertTrue(received.endsWith("\r\n\r\nBODY_DATA"))
        } finally {
            server.stop()
            upstreamServer.close()
        }
    }

    @Test
    fun httpAuthRejectsUnauthenticatedAndNeverLogsPassword() {
        val logs = CopyOnWriteArrayList<String>()
        val secretPassword = "VerySecretPassword987!"
        val upstreamServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val upstreamThread = thread(isDaemon = true) {
            try {
                upstreamServer.accept().use { s ->
                    val b = ByteArray(4)
                    val n = s.getInputStream().read(b)
                    if (n > 0) {
                        s.getOutputStream().write(b, 0, n)
                        s.getOutputStream().flush()
                    }
                }
            } catch (_: Exception) {
            }
        }

        val server = ProxyServer(
            config = ProxyServerConfig(
                httpEnabled = true,
                httpPort = 0,
                socksEnabled = false,
                credentials = ProxyCredentials(enabled = true, username = "alice", password = secretPassword),
            ),
            clientFilter = testClientFilter(),
            onLog = { logs.add(it) },
        )
        server.start()
        try {
            val port = server.boundHttpPort!!

            // 1. Without credentials -> 407
            Socket("127.0.0.1", port).use { client ->
                client.soTimeout = 5000
                client.getOutputStream().write(
                    "CONNECT 127.0.0.1:${upstreamServer.localPort} HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()
                )
                client.getOutputStream().flush()
                val resp = readUntilDoubleCrlf(client.getInputStream())
                assertTrue(resp.startsWith("HTTP/1.1 407"))
                assertTrue(resp.contains("Proxy-Authenticate: Basic"))
            }

            // 2. With valid credentials -> 200
            val token = Base64.getEncoder().encodeToString("alice:$secretPassword".toByteArray(Charsets.UTF_8))
            Socket("127.0.0.1", port).use { client ->
                client.soTimeout = 5000
                client.getOutputStream().write(
                    (
                        "CONNECT 127.0.0.1:${upstreamServer.localPort} HTTP/1.1\r\n" +
                            "Host: x\r\n" +
                            "Proxy-Authorization: Basic $token\r\n\r\nPING"
                        ).toByteArray()
                )
                client.getOutputStream().flush()
                val resp = readUntilDoubleCrlf(client.getInputStream())
                assertTrue(resp.startsWith("HTTP/1.1 200"))
                val echoed = String(readExact(client.getInputStream(), 4))
                assertEquals("PING", echoed)
            }

            assertTrue(logs.none { it.contains(secretPassword) })
        } finally {
            server.stop()
            upstreamServer.close()
            upstreamThread.join(1000)
        }
    }

    @Test
    fun socks5ConnectAuthAndUnsupportedCommand() {
        val logs = CopyOnWriteArrayList<String>()
        val secretPassword = "SocksSecretPassword!"
        val echoServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val echoThread = thread(isDaemon = true) {
            try {
                repeat(2) {
                    echoServer.accept().use { s ->
                        val buf = ByteArray(1024)
                        val n = s.getInputStream().read(buf)
                        if (n > 0) {
                            s.getOutputStream().write(buf, 0, n)
                            s.getOutputStream().flush()
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        val server = ProxyServer(
            config = ProxyServerConfig(
                httpEnabled = false,
                socksEnabled = true,
                socksPort = 0,
                credentials = ProxyCredentials(enabled = true, username = "bob", password = secretPassword),
            ),
            clientFilter = testClientFilter(),
            onLog = { logs.add(it) },
        )
        server.start()
        try {
            val port = server.boundSocksPort!!

            // 1. Wrong password -> auth failure (0x01, 0x01)
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 5000
                val out = s.getOutputStream()
                val inp = s.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x02))
                out.flush()
                val sel = readExact(inp, 2)
                assertEquals(0x05, sel[0].toInt() and 0xFF)
                assertEquals(0x02, sel[1].toInt() and 0xFF)

                out.write(buildUserPassAuth("bob", "wrong"))
                out.flush()
                val authResp = readExact(inp, 2)
                assertEquals(0x01, authResp[0].toInt() and 0xFF)
                assertEquals(0x01, authResp[1].toInt() and 0xFF)
            }

            // 2. Valid auth + IPv4 CONNECT
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 5000
                val out = s.getOutputStream()
                val inp = s.getInputStream()
                out.write(byteArrayOf(0x05, 0x02, 0x00, 0x02))
                out.flush()
                val sel = readExact(inp, 2)
                assertEquals(0x02, sel[1].toInt() and 0xFF)

                out.write(buildUserPassAuth("bob", secretPassword))
                out.flush()
                val authResp = readExact(inp, 2)
                assertEquals(0x00, authResp[1].toInt() and 0xFF)

                // CONNECT 127.0.0.1:echoPort
                val pHi = ((echoServer.localPort ushr 8) and 0xFF).toByte()
                val pLo = (echoServer.localPort and 0xFF).toByte()
                out.write(byteArrayOf(0x05, 0x01, 0x00, 0x01, 127, 0, 0, 1, pHi, pLo))
                out.flush()
                val rep = readSocksReply(inp)
                assertEquals(0x00, rep)

                out.write("SOCKS_OK".toByteArray())
                out.flush()
                assertEquals("SOCKS_OK", String(readExact(inp, 8)))
            }

            // 3. Valid auth + DOMAIN ("localhost") CONNECT
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 5000
                val out = s.getOutputStream()
                val inp = s.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x02))
                out.flush()
                readExact(inp, 2)
                out.write(buildUserPassAuth("bob", secretPassword))
                out.flush()
                readExact(inp, 2)

                val domain = "localhost".toByteArray(Charsets.UTF_8)
                val pHi = ((echoServer.localPort ushr 8) and 0xFF).toByte()
                val pLo = (echoServer.localPort and 0xFF).toByte()
                val req = ByteArray(4 + 1 + domain.size + 2)
                req[0] = 0x05
                req[1] = 0x01
                req[2] = 0x00
                req[3] = 0x03
                req[4] = domain.size.toByte()
                System.arraycopy(domain, 0, req, 5, domain.size)
                req[5 + domain.size] = pHi
                req[6 + domain.size] = pLo
                out.write(req)
                out.flush()
                assertEquals(0x00, readSocksReply(inp))

                out.write("DOM_OK".toByteArray())
                out.flush()
                assertEquals("DOM_OK", String(readExact(inp, 6)))
            }

            // 4. Unsupported command (UDP ASSOCIATE = 0x03) -> REP = 0x07
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 5000
                val out = s.getOutputStream()
                val inp = s.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x02))
                out.flush()
                readExact(inp, 2)
                out.write(buildUserPassAuth("bob", secretPassword))
                out.flush()
                readExact(inp, 2)

                out.write(byteArrayOf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                out.flush()
                assertEquals(0x07, readSocksReply(inp))
            }

            assertTrue(logs.none { it.contains(secretPassword) })
        } finally {
            server.stop()
            echoServer.close()
            echoThread.join(1000)
        }
    }

    @Test
    fun idleTimeoutClosesStaleRelayAndStopInterruptsBlockingSockets() {
        val holdServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val accepted = Collections.synchronizedList(mutableListOf<Socket>())
        val acceptThread = thread(isDaemon = true) {
            try {
                while (!holdServer.isClosed) {
                    accepted.add(holdServer.accept())
                }
            } catch (_: Exception) {
            }
        }

        // Test idle timeout (300ms)
        val fastIdleRelay = Relay(
            connectTimeoutMs = 2_000,
            idleTimeoutMs = 300L,
            socketPollTimeoutMs = 100,
        )
        val server = ProxyServer(
            config = ProxyServerConfig(httpEnabled = true, httpPort = 0, socksEnabled = false),
            clientFilter = testClientFilter(),
            relay = fastIdleRelay,
        )
        server.start()
        try {
            Socket("127.0.0.1", server.boundHttpPort!!).use { client ->
                client.soTimeout = 3000
                client.getOutputStream().write(
                    "CONNECT 127.0.0.1:${holdServer.localPort} HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()
                )
                client.getOutputStream().flush()
                val head = readUntilDoubleCrlf(client.getInputStream())
                assertTrue(head.startsWith("HTTP/1.1 200"))

                // Neither side sends data; proxy should close after ~300ms.
                val startMs = System.currentTimeMillis()
                val eof = client.getInputStream().read()
                val elapsed = System.currentTimeMillis() - startMs
                assertEquals(-1, eof)
                assertTrue("Expected idle close quickly, took ${elapsed}ms", elapsed < 2500L)
            }
        } finally {
            server.stop()
        }

        // Test stop() forcefully closes an active blocking connection
        val server2 = ProxyServer(
            config = ProxyServerConfig(httpEnabled = true, httpPort = 0, socksEnabled = false),
            clientFilter = testClientFilter(),
        )
        server2.start()
        try {
            Socket("127.0.0.1", server2.boundHttpPort!!).use { client ->
                client.soTimeout = 3000
                client.getOutputStream().write(
                    "CONNECT 127.0.0.1:${holdServer.localPort} HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()
                )
                client.getOutputStream().flush()
                val head = readUntilDoubleCrlf(client.getInputStream())
                assertTrue(head.startsWith("HTTP/1.1 200"))

                // Stop server while tunnel is open and idle
                server2.stop()
                val result = try {
                    client.getInputStream().read()
                } catch (_: Exception) {
                    -1
                }
                assertEquals(-1, result)
            }
        } finally {
            server2.stop()
            holdServer.close()
            accepted.forEach { SocketRegistry.safeClose(it) }
            acceptThread.join(1000)
        }
    }

    private fun buildUserPassAuth(user: String, pass: String): ByteArray {
        val u = user.toByteArray(Charsets.UTF_8)
        val p = pass.toByteArray(Charsets.UTF_8)
        val buf = ByteArray(3 + u.size + p.size)
        buf[0] = 0x01
        buf[1] = u.size.toByte()
        System.arraycopy(u, 0, buf, 2, u.size)
        buf[2 + u.size] = p.size.toByte()
        System.arraycopy(p, 0, buf, 3 + u.size, p.size)
        return buf
    }

    private fun readSocksReply(input: InputStream): Int {
        val head = readExact(input, 4)
        assertEquals(0x05, head[0].toInt() and 0xFF)
        val rep = head[1].toInt() and 0xFF
        val atyp = head[3].toInt() and 0xFF
        when (atyp) {
            0x01 -> readExact(input, 4 + 2)
            0x04 -> readExact(input, 16 + 2)
            0x03 -> {
                val len = readExact(input, 1)[0].toInt() and 0xFF
                readExact(input, len + 2)
            }
        }
        return rep
    }

    private fun readUntilDoubleCrlf(input: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) break
            sb.append(b.toChar())
            if (sb.endsWith("\r\n\r\n")) break
        }
        return sb.toString()
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var off = 0
        while (off < count) {
            val n = input.read(buf, off, count - off)
            if (n == -1) throw IllegalStateException("Unexpected EOF at $off/$count")
            off += n
        }
        return buf
    }
}
