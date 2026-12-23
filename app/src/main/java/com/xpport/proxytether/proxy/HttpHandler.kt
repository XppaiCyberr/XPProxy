package com.xpport.proxytether.proxy

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.util.Base64

data class HttpHeader(
    val name: String,
    val value: String,
)

data class RawHttpHead(
    val headBytes: ByteArray,
    val leftover: ByteArray,
)

data class ParsedHttpRequest(
    val method: String,
    val rawTarget: String,
    val version: String,
    val headers: List<HttpHeader>,
    val host: String,
    val port: Int,
    val originPath: String,
    val isConnect: Boolean,
)

open class HttpParseException(message: String) : Exception(message)
class HttpHeaderTooLargeException(message: String) : HttpParseException(message)

object HttpParser {

    const val MAX_HEADER_BYTES = 32 * 1024

    fun readRequestHead(
        input: InputStream,
        maxBytes: Int = MAX_HEADER_BYTES,
    ): RawHttpHead? {
        val accumulator = ByteArrayOutputStream(1024)
        val chunk = ByteArray(4096)

        while (true) {
            val read = input.read(chunk)
            if (read == -1) {
                if (accumulator.size() == 0) return null
                throw HttpParseException("EOF before end of HTTP request headers")
            }

            val prevSize = accumulator.size()
            accumulator.write(chunk, 0, read)
            val data = accumulator.toByteArray()

            val searchStart = (prevSize - 3).coerceAtLeast(0)
            val terminatorIdx = indexOfHeaderTerminator(data, searchStart)
            if (terminatorIdx != -1) {
                val headEnd = terminatorIdx + 4
                if (headEnd > maxBytes) {
                    throw HttpHeaderTooLargeException("HTTP request head exceeds $maxBytes bytes")
                }
                val headBytes = data.copyOfRange(0, headEnd)
                val leftover = if (headEnd < data.size) {
                    data.copyOfRange(headEnd, data.size)
                } else {
                    ByteArray(0)
                }
                return RawHttpHead(headBytes, leftover)
            }

            if (data.size > maxBytes) {
                throw HttpHeaderTooLargeException("HTTP request head exceeds $maxBytes bytes")
            }
        }
    }

    private fun indexOfHeaderTerminator(data: ByteArray, startOffset: Int): Int {
        val limit = data.size - 3
        var i = startOffset
        while (i < limit) {
            if (
                data[i] == '\r'.code.toByte() &&
                data[i + 1] == '\n'.code.toByte() &&
                data[i + 2] == '\r'.code.toByte() &&
                data[i + 3] == '\n'.code.toByte()
            ) {
                return i
            }
            i++
        }
        return -1
    }

    fun parseRequestHead(headBytes: ByteArray): ParsedHttpRequest {
        val headText = String(headBytes, Charsets.ISO_8859_1)
        val withoutTerminator = headText.removeSuffix("\r\n\r\n")
        val lines = withoutTerminator.split("\r\n")
        if (lines.isEmpty() || lines[0].isBlank()) {
            throw HttpParseException("Empty HTTP request line")
        }

        val requestLineParts = lines[0].split(' ')
        if (requestLineParts.size != 3) {
            throw HttpParseException("Malformed HTTP request line")
        }

        val method = requestLineParts[0]
        val rawTarget = requestLineParts[1]
        val version = requestLineParts[2]

        if (method.isEmpty() || rawTarget.isEmpty() || !version.startsWith("HTTP/1.")) {
            throw HttpParseException("Unsupported or malformed HTTP request line")
        }

        val headers = ArrayList<HttpHeader>(lines.size - 1)
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) continue
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) {
                throw HttpParseException("Malformed HTTP header")
            }
            val name = line.substring(0, colonIdx)
            if (name.any { it.isWhitespace() }) {
                throw HttpParseException("Invalid whitespace in HTTP header name")
            }
            val value = line.substring(colonIdx + 1).trim()
            headers.add(HttpHeader(name, value))
        }

        return if (method.equals("CONNECT", ignoreCase = true)) {
            val (host, port) = parseAuthority(rawTarget, defaultPort = null)
            ParsedHttpRequest(
                method = "CONNECT",
                rawTarget = rawTarget,
                version = version,
                headers = headers,
                host = host,
                port = port,
                originPath = rawTarget,
                isConnect = true,
            )
        } else {
            val (host, port, originPath) = parsePlainTarget(rawTarget, headers)
            ParsedHttpRequest(
                method = method,
                rawTarget = rawTarget,
                version = version,
                headers = headers,
                host = host,
                port = port,
                originPath = originPath,
                isConnect = false,
            )
        }
    }

    private fun parsePlainTarget(
        rawTarget: String,
        headers: List<HttpHeader>,
    ): Triple<String, Int, String> {
        if (rawTarget.startsWith("http://", ignoreCase = true)) {
            val afterScheme = rawTarget.substring(7)
            val pathStart = afterScheme.indexOfAny(charArrayOf('/', '?'))
            val authority = if (pathStart == -1) afterScheme else afterScheme.substring(0, pathStart)
            val originPath = when {
                pathStart == -1 -> "/"
                afterScheme[pathStart] == '?' -> "/${afterScheme.substring(pathStart)}"
                else -> afterScheme.substring(pathStart)
            }
            val (host, port) = parseAuthority(authority, defaultPort = 80)
            return Triple(host, port, originPath)
        }

        if (rawTarget.startsWith("/") || rawTarget == "*") {
            val hostHeader = headers.firstOrNull { it.name.equals("Host", ignoreCase = true) }?.value
                ?: throw HttpParseException("Missing Host header for origin-form request")
            val (host, port) = parseAuthority(hostHeader, defaultPort = 80)
            return Triple(host, port, rawTarget)
        }

        throw HttpParseException("Unsupported URI scheme in HTTP request target")
    }

    fun parseAuthority(authority: String, defaultPort: Int?): Pair<String, Int> {
        val trimmed = authority.trim()
        if (trimmed.isEmpty()) {
            throw HttpParseException("Empty authority")
        }
        // Reject userinfo in authority (e.g., user@host) for simplicity and safety.
        if (trimmed.contains('@')) {
            throw HttpParseException("Userinfo not allowed in authority")
        }

        val host: String
        val portStr: String?

        if (trimmed.startsWith("[")) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx <= 1) {
                throw HttpParseException("Malformed IPv6 authority")
            }
            host = trimmed.substring(1, closeIdx)
            val rest = trimmed.substring(closeIdx + 1)
            portStr = when {
                rest.isEmpty() -> null
                rest.startsWith(":") -> rest.substring(1)
                else -> throw HttpParseException("Unexpected characters after IPv6 host")
            }
        } else {
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx != -1) {
                if (trimmed.indexOf(':') != colonIdx) {
                    throw HttpParseException("Unbracketed IPv6 literal in authority")
                }
                host = trimmed.substring(0, colonIdx)
                portStr = trimmed.substring(colonIdx + 1)
            } else {
                host = trimmed
                portStr = null
            }
        }

        if (host.isBlank()) {
            throw HttpParseException("Blank host in authority")
        }

        val port = if (portStr != null) {
            portStr.toIntOrNull()?.takeIf { it in 1..65535 }
                ?: throw HttpParseException("Invalid port in authority: $portStr")
        } else {
            defaultPort ?: throw HttpParseException("Port is required")
        }

        return host to port
    }

    fun parseBasicProxyAuthorization(headers: List<HttpHeader>): Pair<String, String>? {
        val header = headers.firstOrNull {
            it.name.equals("Proxy-Authorization", ignoreCase = true)
        } ?: return null

        val value = header.value.trim()
        val spaceIdx = value.indexOf(' ')
        if (spaceIdx <= 0) return null
        val scheme = value.substring(0, spaceIdx)
        if (!scheme.equals("Basic", ignoreCase = true)) return null

        val encoded = value.substring(spaceIdx + 1).trim()
        if (encoded.isEmpty()) return null

        val decoded = try {
            String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            return null
        }

        val colonIdx = decoded.indexOf(':')
        if (colonIdx < 0) return null
        return decoded.substring(0, colonIdx) to decoded.substring(colonIdx + 1)
    }

    fun isUpgradeRequest(headers: List<HttpHeader>): Boolean {
        if (headers.any { it.name.equals("Upgrade", ignoreCase = true) && it.value.isNotBlank() }) {
            return true
        }
        return headers.any { header ->
            header.name.equals("Connection", ignoreCase = true) &&
                header.value.split(',').any { it.trim().equals("upgrade", ignoreCase = true) }
        }
    }

    fun buildForwardRequestHead(request: ParsedHttpRequest): ByteArray {
        val upgrade = isUpgradeRequest(request.headers)
        val sb = StringBuilder(512)
        sb.append(request.method)
            .append(' ')
            .append(request.originPath)
            .append(' ')
            .append(request.version)
            .append("\r\n")

        var hasHostHeader = false
        for (header in request.headers) {
            val lowerName = header.name.lowercase()
            if (lowerName.startsWith("proxy-")) continue
            if (!upgrade && lowerName == "connection") continue
            if (lowerName == "host") hasHostHeader = true
            sb.append(header.name).append(": ").append(header.value).append("\r\n")
        }

        if (!hasHostHeader) {
            val formattedHost = if (request.host.contains(':')) "[${request.host}]" else request.host
            val hostValue = if (request.port == 80) formattedHost else "$formattedHost:${request.port}"
            sb.append("Host: ").append(hostValue).append("\r\n")
        }

        if (!upgrade) {
            sb.append("Connection: close\r\n")
        }

        sb.append("\r\n")
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }
}

class HttpHandler(
    private val clientFilter: ClientFilter,
    private val relay: Relay,
    private val credentials: ProxyCredentials,
    private val onLog: (String) -> Unit,
) {

    suspend fun handle(
        client: Socket,
        registry: SocketRegistry,
        onBytesUp: (Long) -> Unit,
        onBytesDown: (Long) -> Unit,
    ) {
        val remoteIp = client.inetAddress?.hostAddress ?: "unknown"
        val input = client.getInputStream()
        val output = client.getOutputStream()

        try {
            client.soTimeout = relay.connectTimeoutMs
        } catch (_: Exception) {
            return
        }

        val rawHead = try {
            HttpParser.readRequestHead(input) ?: return
        } catch (e: HttpParseException) {
            sendError(output, 400, "Bad Request")
            onLog("HTTP 400 from $remoteIp: ${e.message}")
            return
        } catch (_: IOException) {
            return
        }

        val request = try {
            HttpParser.parseRequestHead(rawHead.headBytes)
        } catch (e: HttpParseException) {
            sendError(output, 400, "Bad Request")
            onLog("HTTP 400 from $remoteIp: ${e.message}")
            return
        }

        if (credentials.enabled) {
            val provided = HttpParser.parseBasicProxyAuthorization(request.headers)
            val authorized = provided != null &&
                ClientFilter.verifyCredentials(credentials, provided.first, provided.second)
            if (!authorized) {
                sendAuthRequired(output)
                onLog("HTTP 407 auth failed from $remoteIp")
                return
            }
        }

        val destResult = clientFilter.resolveAndValidateDestination(request.host, request.port)
        val targetAddress = when (destResult) {
            is DestinationCheckResult.Allowed -> destResult.address
            is DestinationCheckResult.Blocked -> {
                sendError(output, 403, "Forbidden")
                onLog("HTTP blocked from $remoteIp -> ${request.host}:${request.port} (${destResult.reason})")
                return
            }
            is DestinationCheckResult.ResolutionFailed -> {
                sendError(output, 502, "Bad Gateway")
                onLog("HTTP 502 from $remoteIp -> ${request.host}:${request.port} (${destResult.message})")
                return
            }
        }

        val upstream = try {
            relay.connectUpstream(targetAddress, request.port, registry)
        } catch (e: IOException) {
            sendError(output, 502, "Bad Gateway")
            onLog("HTTP 502 from $remoteIp -> ${request.host}:${request.port} (${e.message ?: "connect failed"})")
            return
        }

        try {
            if (request.isConnect) {
                val established = "HTTP/1.1 200 Connection Established\r\n\r\n"
                    .toByteArray(Charsets.ISO_8859_1)
                output.write(established)
                output.flush()
                relay.relay(
                    client = client,
                    upstream = upstream,
                    initialClientPayload = rawHead.leftover,
                    onBytesUp = onBytesUp,
                    onBytesDown = onBytesDown,
                )
            } else {
                val forwardHead = HttpParser.buildForwardRequestHead(request)
                val initialPayload = if (rawHead.leftover.isEmpty()) {
                    forwardHead
                } else {
                    ByteArray(forwardHead.size + rawHead.leftover.size).apply {
                        System.arraycopy(forwardHead, 0, this, 0, forwardHead.size)
                        System.arraycopy(rawHead.leftover, 0, this, forwardHead.size, rawHead.leftover.size)
                    }
                }
                relay.relay(
                    client = client,
                    upstream = upstream,
                    initialClientPayload = initialPayload,
                    onBytesUp = onBytesUp,
                    onBytesDown = onBytesDown,
                )
            }
        } finally {
            registry.unregister(upstream)
            SocketRegistry.safeClose(upstream)
        }
    }

    private fun sendError(output: OutputStream, statusCode: Int, reason: String) {
        try {
            val response = "HTTP/1.1 $statusCode $reason\r\n" +
                "Content-Length: 0\r\n" +
                "Connection: close\r\n\r\n"
            output.write(response.toByteArray(Charsets.ISO_8859_1))
            output.flush()
        } catch (_: IOException) {
            // Client already gone.
        }
    }

    private fun sendAuthRequired(output: OutputStream) {
        try {
            val response = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                "Proxy-Authenticate: Basic realm=\"XPProxy\"\r\n" +
                "Content-Length: 0\r\n" +
                "Connection: close\r\n\r\n"
            output.write(response.toByteArray(Charsets.ISO_8859_1))
            output.flush()
        } catch (_: IOException) {
            // Client already gone.
        }
    }
}
