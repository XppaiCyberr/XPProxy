package com.xpport.proxytether.proxy

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException

class SocksHandler(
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

        // 1. Greeting: VER | NMETHODS | METHODS
        val version = try {
            readUnsignedByte(input)
        } catch (_: IOException) {
            return
        }
        if (version != SOCKS_VERSION) {
            return
        }

        val nMethods = try {
            readUnsignedByte(input)
        } catch (_: IOException) {
            return
        }

        val methods = ByteArray(nMethods)
        try {
            readFully(input, methods)
        } catch (_: IOException) {
            return
        }

        // 2. Method selection
        val requiredMethod = if (credentials.enabled) METHOD_USER_PASS else METHOD_NO_AUTH
        val methodSupported = methods.any { (it.toInt() and 0xFF) == requiredMethod }
        if (!methodSupported) {
            safeWrite(output, byteArrayOf(SOCKS_VERSION.toByte(), METHOD_NO_ACCEPTABLE.toByte()))
            if (credentials.enabled) {
                onLog("SOCKS5 auth method required from $remoteIp")
            }
            return
        }

        safeWrite(output, byteArrayOf(SOCKS_VERSION.toByte(), requiredMethod.toByte()))

        // 3. RFC 1929 Username/Password subnegotiation
        if (requiredMethod == METHOD_USER_PASS) {
            if (!handleUserPassAuth(input, output, remoteIp)) {
                return
            }
        }

        // 4. Request: VER | CMD | RSV | ATYP | DST.ADDR | DST.PORT
        val header = ByteArray(4)
        try {
            readFully(input, header)
        } catch (_: IOException) {
            return
        }

        val reqVer = header[0].toInt() and 0xFF
        val cmd = header[1].toInt() and 0xFF
        val atyp = header[3].toInt() and 0xFF

        if (reqVer != SOCKS_VERSION) {
            return
        }

        var directIp: InetAddress? = null
        var domainHost: String? = null

        try {
            when (atyp) {
                ATYP_IPV4 -> {
                    val addrBytes = ByteArray(4)
                    readFully(input, addrBytes)
                    directIp = InetAddress.getByAddress(addrBytes)
                }
                ATYP_DOMAIN -> {
                    val domainLen = readUnsignedByte(input)
                    val domainBytes = ByteArray(domainLen)
                    readFully(input, domainBytes)
                    domainHost = String(domainBytes, Charsets.UTF_8)
                }
                ATYP_IPV6 -> {
                    val addrBytes = ByteArray(16)
                    readFully(input, addrBytes)
                    directIp = InetAddress.getByAddress(addrBytes)
                }
                else -> {
                    sendReply(output, REP_ADDRESS_TYPE_NOT_SUPPORTED)
                    onLog("SOCKS5 unsupported ATYP=$atyp from $remoteIp")
                    return
                }
            }
        } catch (_: IOException) {
            return
        }

        val portBytes = ByteArray(2)
        try {
            readFully(input, portBytes)
        } catch (_: IOException) {
            return
        }
        val port = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)

        if (cmd != CMD_CONNECT) {
            sendReply(output, REP_COMMAND_NOT_SUPPORTED)
            onLog("SOCKS5 unsupported CMD=0x${cmd.toString(16)} from $remoteIp")
            return
        }

        val targetLabel = domainHost ?: directIp?.hostAddress ?: "unknown"
        val destResult = if (directIp != null) {
            clientFilter.validateResolvedAddress(directIp, port)
        } else {
            clientFilter.resolveAndValidateDestination(domainHost.orEmpty(), port)
        }

        val targetAddress = when (destResult) {
            is DestinationCheckResult.Allowed -> destResult.address
            is DestinationCheckResult.Blocked -> {
                sendReply(output, REP_CONNECTION_NOT_ALLOWED)
                onLog("SOCKS5 blocked from $remoteIp -> $targetLabel:$port (${destResult.reason})")
                return
            }
            is DestinationCheckResult.ResolutionFailed -> {
                sendReply(output, REP_HOST_UNREACHABLE)
                onLog("SOCKS5 DNS failed from $remoteIp -> $targetLabel:$port")
                return
            }
        }

        val upstream = try {
            relay.connectUpstream(targetAddress, port, registry)
        } catch (e: ConnectException) {
            sendReply(output, REP_CONNECTION_REFUSED)
            onLog("SOCKS5 connect refused from $remoteIp -> $targetLabel:$port")
            return
        } catch (e: NoRouteToHostException) {
            sendReply(output, REP_NETWORK_UNREACHABLE)
            onLog("SOCKS5 no route from $remoteIp -> $targetLabel:$port")
            return
        } catch (e: SocketTimeoutException) {
            sendReply(output, REP_HOST_UNREACHABLE)
            onLog("SOCKS5 connect timeout from $remoteIp -> $targetLabel:$port")
            return
        } catch (e: IOException) {
            sendReply(output, REP_GENERAL_FAILURE)
            onLog("SOCKS5 upstream error from $remoteIp -> $targetLabel:$port (${e.message ?: "error"})")
            return
        }

        try {
            sendReply(output, REP_SUCCEEDED, upstream.localAddress, upstream.localPort)
            relay.relay(
                client = client,
                upstream = upstream,
                onBytesUp = onBytesUp,
                onBytesDown = onBytesDown,
            )
        } finally {
            registry.unregister(upstream)
            SocketRegistry.safeClose(upstream)
        }
    }

    private fun handleUserPassAuth(
        input: InputStream,
        output: OutputStream,
        remoteIp: String,
    ): Boolean {
        return try {
            val authVer = readUnsignedByte(input)
            if (authVer != AUTH_VERSION) {
                safeWrite(output, byteArrayOf(AUTH_VERSION.toByte(), AUTH_FAILURE.toByte()))
                return false
            }

            val uLen = readUnsignedByte(input)
            val uBytes = ByteArray(uLen)
            readFully(input, uBytes)

            val pLen = readUnsignedByte(input)
            val pBytes = ByteArray(pLen)
            readFully(input, pBytes)

            val username = String(uBytes, Charsets.UTF_8)
            val password = String(pBytes, Charsets.UTF_8)

            val valid = ClientFilter.verifyCredentials(credentials, username, password)
            if (valid) {
                safeWrite(output, byteArrayOf(AUTH_VERSION.toByte(), AUTH_SUCCESS.toByte()))
                true
            } else {
                safeWrite(output, byteArrayOf(AUTH_VERSION.toByte(), AUTH_FAILURE.toByte()))
                onLog("SOCKS5 auth failed from $remoteIp")
                false
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun sendReply(
        output: OutputStream,
        replyCode: Int,
        bindAddress: InetAddress? = null,
        bindPort: Int = 0,
    ) {
        val atyp: Byte
        val addrBytes: ByteArray
        when (bindAddress) {
            is Inet4Address -> {
                atyp = ATYP_IPV4.toByte()
                addrBytes = bindAddress.address
            }
            is Inet6Address -> {
                atyp = ATYP_IPV6.toByte()
                addrBytes = bindAddress.address
            }
            else -> {
                atyp = ATYP_IPV4.toByte()
                addrBytes = ByteArray(4)
            }
        }

        val packet = ByteArray(4 + addrBytes.size + 2)
        packet[0] = SOCKS_VERSION.toByte()
        packet[1] = replyCode.toByte()
        packet[2] = 0x00
        packet[3] = atyp
        System.arraycopy(addrBytes, 0, packet, 4, addrBytes.size)
        packet[4 + addrBytes.size] = ((bindPort ushr 8) and 0xFF).toByte()
        packet[5 + addrBytes.size] = (bindPort and 0xFF).toByte()
        safeWrite(output, packet)
    }

    private fun safeWrite(output: OutputStream, bytes: ByteArray) {
        try {
            output.write(bytes)
            output.flush()
        } catch (_: IOException) {
            // Client disconnected.
        }
    }

    private fun readUnsignedByte(input: InputStream): Int {
        val b = input.read()
        if (b == -1) throw EOFException("Unexpected EOF in SOCKS5 stream")
        return b and 0xFF
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read == -1) throw EOFException("Unexpected EOF in SOCKS5 stream")
            offset += read
        }
    }

    companion object {
        const val SOCKS_VERSION = 0x05
        const val METHOD_NO_AUTH = 0x00
        const val METHOD_USER_PASS = 0x02
        const val METHOD_NO_ACCEPTABLE = 0xFF

        const val AUTH_VERSION = 0x01
        const val AUTH_SUCCESS = 0x00
        const val AUTH_FAILURE = 0x01

        const val CMD_CONNECT = 0x01

        const val ATYP_IPV4 = 0x01
        const val ATYP_DOMAIN = 0x03
        const val ATYP_IPV6 = 0x04

        const val REP_SUCCEEDED = 0x00
        const val REP_GENERAL_FAILURE = 0x01
        const val REP_CONNECTION_NOT_ALLOWED = 0x02
        const val REP_NETWORK_UNREACHABLE = 0x03
        const val REP_HOST_UNREACHABLE = 0x04
        const val REP_CONNECTION_REFUSED = 0x05
        const val REP_COMMAND_NOT_SUPPORTED = 0x07
        const val REP_ADDRESS_TYPE_NOT_SUPPORTED = 0x08
    }
}
