package com.xpport.proxytether.proxy

import com.xpport.proxytether.net.AddressKey
import com.xpport.proxytether.net.Interfaces
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.net.UnknownHostException
import java.security.MessageDigest

data class ProxyCredentials(
    val enabled: Boolean = false,
    val username: String = "",
    val password: String = "",
) {
    override fun toString(): String =
        "ProxyCredentials(enabled=$enabled, username=$username, password=***)"
}

sealed class ClientCheckResult {
    data class Allowed(val interfaceName: String) : ClientCheckResult()
    data class Rejected(val interfaceName: String, val remoteAddress: String) : ClientCheckResult()
}

sealed class DestinationCheckResult {
    data class Allowed(val address: InetAddress) : DestinationCheckResult()
    data class Blocked(val reason: String) : DestinationCheckResult()
    data class ResolutionFailed(val message: String) : DestinationCheckResult()
}

class ClientFilter(
    private val interfaceNameResolver: (InetAddress) -> String? = Interfaces::findInterfaceNameForAddress,
    private val deviceAddressesProvider: () -> Set<AddressKey> = Interfaces::getAllDeviceAddresses,
    private val dnsResolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    private val allowLoopbackClientForTest: Boolean = false,
    private val allowLoopbackDestinationForTest: Boolean = false,
) {

    fun checkClient(socket: Socket): ClientCheckResult {
        val localAddr = socket.localAddress
        val remoteHost = socket.inetAddress?.hostAddress ?: "unknown"
        if (localAddr == null) {
            return ClientCheckResult.Rejected("unknown", remoteHost)
        }

        val normalizedLocal = Interfaces.normalizeAddress(localAddr)
        if (allowLoopbackClientForTest && normalizedLocal.isLoopbackAddress) {
            return ClientCheckResult.Allowed("lo-test")
        }

        val ifaceName = interfaceNameResolver(normalizedLocal)
        return if (Interfaces.isAllowedClientInterface(ifaceName)) {
            ClientCheckResult.Allowed(ifaceName!!)
        } else {
            ClientCheckResult.Rejected(ifaceName ?: "unknown", remoteHost)
        }
    }

    fun resolveAndValidateDestination(host: String, port: Int): DestinationCheckResult {
        if (port !in 1..65535) {
            return DestinationCheckResult.Blocked("Invalid port: $port")
        }
        val trimmedHost = host.trim().removePrefix("[").removeSuffix("]")
        if (trimmedHost.isEmpty()) {
            return DestinationCheckResult.Blocked("Empty destination host")
        }

        val resolved = try {
            dnsResolver(trimmedHost)
        } catch (e: UnknownHostException) {
            return DestinationCheckResult.ResolutionFailed("DNS lookup failed for $trimmedHost")
        } catch (e: Exception) {
            return DestinationCheckResult.ResolutionFailed(
                "Host resolution error for $trimmedHost: ${e.message ?: e.javaClass.simpleName}"
            )
        }

        if (resolved.isEmpty()) {
            return DestinationCheckResult.ResolutionFailed("No addresses resolved for $trimmedHost")
        }

        return validateResolvedAddresses(trimmedHost, resolved)
    }

    fun validateResolvedAddress(address: InetAddress, port: Int): DestinationCheckResult {
        if (port !in 1..65535) {
            return DestinationCheckResult.Blocked("Invalid port: $port")
        }
        return validateResolvedAddresses(address.hostAddress ?: "ip", arrayOf(address))
    }

    private fun validateResolvedAddresses(
        hostLabel: String,
        addresses: Array<InetAddress>,
    ): DestinationCheckResult {
        val deviceAddresses = if (allowLoopbackDestinationForTest) {
            emptySet()
        } else {
            deviceAddressesProvider()
        }

        var preferred: InetAddress? = null
        for (rawAddr in addresses) {
            val addr = Interfaces.normalizeAddress(rawAddr)
            if (!allowLoopbackDestinationForTest) {
                if (isLoopbackOrUnspecified(addr)) {
                    return DestinationCheckResult.Blocked(
                        "Destination $hostLabel resolves to restricted address ${addr.hostAddress}"
                    )
                }
                val key = AddressKey(addr.address)
                if (key in deviceAddresses) {
                    return DestinationCheckResult.Blocked(
                        "Destination $hostLabel resolves to phone's own address ${addr.hostAddress}"
                    )
                }
            }
            if (preferred == null || (preferred !is Inet4Address && addr is Inet4Address)) {
                preferred = addr
            }
        }

        return DestinationCheckResult.Allowed(preferred ?: addresses.first())
    }

    private fun isLoopbackOrUnspecified(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isAnyLocalAddress) return true
        val bytes = addr.address
        if (bytes.size == 4) {
            // 127.0.0.0/8 or 0.0.0.0/8
            val first = bytes[0].toInt() and 0xFF
            if (first == 127 || first == 0) return true
        }
        return false
    }

    companion object {
        fun verifyCredentials(
            expected: ProxyCredentials,
            providedUsername: String,
            providedPassword: String,
        ): Boolean {
            if (!expected.enabled) return true
            val userMatches = MessageDigest.isEqual(
                expected.username.toByteArray(Charsets.UTF_8),
                providedUsername.toByteArray(Charsets.UTF_8),
            )
            val passMatches = MessageDigest.isEqual(
                expected.password.toByteArray(Charsets.UTF_8),
                providedPassword.toByteArray(Charsets.UTF_8),
            )
            return userMatches && passMatches
        }
    }
}
