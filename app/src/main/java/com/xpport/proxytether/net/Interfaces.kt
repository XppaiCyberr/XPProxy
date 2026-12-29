package com.xpport.proxytether.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.annotation.StringRes
import com.xpport.proxytether.R
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Arrays

data class AddressKey(val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AddressKey) return false
        return Arrays.equals(bytes, other.bytes)
    }

    override fun hashCode(): Int = Arrays.hashCode(bytes)
}

data class ReachableInterface(
    val interfaceName: String,
    @StringRes val labelRes: Int?,
    val ipAddress: String,
    val isIpv6: Boolean,
)

object Interfaces {

    val ALLOWED_INTERFACE_PREFIXES: List<String> = listOf(
        "wlan",
        "ap",
        "swlan",
        "rndis",
        "ncm",
        "usb",
        "bt-pan",
    )

    fun isAllowedClientInterface(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val lower = name.lowercase()
        return ALLOWED_INTERFACE_PREFIXES.any { lower.startsWith(it) }
    }

    fun normalizeAddressBytes(address: InetAddress): ByteArray {
        val raw = address.address
        // Convert IPv4-mapped IPv6 (::ffff:a.b.c.d) to its 4-byte IPv4 representation.
        if (raw.size == 16 && isIpv4MappedIpv6(raw)) {
            return raw.copyOfRange(12, 16)
        }
        return raw
    }

    fun normalizeAddress(address: InetAddress): InetAddress {
        val normalized = normalizeAddressBytes(address)
        return if (normalized.size == address.address.size) {
            address
        } else {
            InetAddress.getByAddress(normalized)
        }
    }

    private fun isIpv4MappedIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        for (i in 0 until 10) {
            if (bytes[i] != 0.toByte()) return false
        }
        return bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
    }

    fun findInterfaceNameForAddress(localAddress: InetAddress): String? {
        val targetKey = AddressKey(normalizeAddressBytes(localAddress))
        try {
            val direct = NetworkInterface.getByInetAddress(normalizeAddress(localAddress))
            if (direct != null) return direct.name
        } catch (_: Exception) {
            // Fall back to full interface enumeration below.
        }

        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (AddressKey(normalizeAddressBytes(addr)) == targetKey) {
                        return iface.name
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun getAllDeviceAddresses(): Set<AddressKey> {
        val result = HashSet<AddressKey>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    result.add(AddressKey(normalizeAddressBytes(addr)))
                }
            }
        } catch (_: Exception) {
            // Ignore transient enumeration errors.
        }
        return result
    }

    fun getReachableClientAddresses(): List<ReachableInterface> {
        val results = mutableListOf<ReachableInterface>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val name = iface.name ?: continue
                val isUp = try {
                    iface.isUp && !iface.isLoopback
                } catch (_: Exception) {
                    false
                }
                if (!isUp || !isAllowedClientInterface(name)) continue

                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) {
                        continue
                    }
                    when (addr) {
                        is Inet4Address -> {
                            val host = addr.hostAddress ?: continue
                            results.add(
                                ReachableInterface(
                                    interfaceName = name,
                                    labelRes = labelResForInterface(name),
                                    ipAddress = host,
                                    isIpv6 = false,
                                )
                            )
                        }
                        is Inet6Address -> {
                            if (addr.isLinkLocalAddress) continue
                            val rawHost = addr.hostAddress ?: continue
                            val cleanHost = rawHost.substringBefore('%')
                            results.add(
                                ReachableInterface(
                                    interfaceName = name,
                                    labelRes = labelResForInterface(name),
                                    ipAddress = cleanHost,
                                    isIpv6 = true,
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Return whatever was collected.
        }

        return results.sortedWith(
            compareBy<ReachableInterface>({ it.isIpv6 }, { it.interfaceName }, { it.ipAddress })
        )
    }

    @StringRes
    fun labelResForInterface(name: String): Int? {
        val lower = name.lowercase()
        return when {
            lower.startsWith("ap") || lower.startsWith("swlan") -> R.string.interface_hotspot
            lower.startsWith("wlan") -> R.string.interface_wifi
            lower.startsWith("rndis") || lower.startsWith("ncm") || lower.startsWith("usb") -> R.string.interface_usb_tether
            lower.startsWith("bt-pan") -> R.string.interface_bluetooth
            else -> null
        }
    }

    fun observeNetworkChanges(context: Context): Flow<Unit> = callbackFlow {
        trySend(Unit)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            close()
            return@callbackFlow
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(Unit)
            }

            override fun onLost(network: Network) {
                trySend(Unit)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                trySend(Unit)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                trySend(Unit)
            }
        }

        val registered = try {
            val request = NetworkRequest.Builder().build()
            cm.registerNetworkCallback(request, callback)
            true
        } catch (_: Exception) {
            false
        }

        awaitClose {
            if (registered) {
                try {
                    cm.unregisterNetworkCallback(callback)
                } catch (_: Exception) {
                    // Already unregistered.
                }
            }
        }
    }
}
