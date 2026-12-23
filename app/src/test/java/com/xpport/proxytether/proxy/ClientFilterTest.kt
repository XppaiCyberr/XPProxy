package com.xpport.proxytether.proxy

import com.xpport.proxytether.net.AddressKey
import com.xpport.proxytether.net.Interfaces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class ClientFilterTest {

    @Test
    fun allowedAndRejectedInterfacePrefixes() {
        val allowed = listOf("wlan0", "wlan1", "ap0", "ap_br_wlan2", "swlan0", "rndis0", "ncm0", "usb0", "bt-pan")
        for (name in allowed) {
            assertTrue("Expected $name to be allowed", Interfaces.isAllowedClientInterface(name))
        }

        val rejected = listOf("rmnet_data0", "rmnet0", "ccmni0", "tun0", "wg0", "lo", "dummy0", "", null)
        for (name in rejected) {
            assertFalse("Expected $name to be rejected", Interfaces.isAllowedClientInterface(name))
        }
    }

    @Test
    fun destinationFilterBlocksLoopbackAndPhoneOwnAddresses() {
        val phoneLanIp = InetAddress.getByName("192.168.43.1")
        val phoneMobileIp = InetAddress.getByName("10.55.12.9")
        val deviceAddrs = setOf(
            AddressKey(phoneLanIp.address),
            AddressKey(phoneMobileIp.address),
        )

        val filter = ClientFilter(
            deviceAddressesProvider = { deviceAddrs },
            dnsResolver = { host ->
                when (host) {
                    "loopback.test" -> arrayOf(InetAddress.getByName("127.0.0.1"))
                    "loopback6.test" -> arrayOf(InetAddress.getByName("::1"))
                    "mapped-loopback.test" -> arrayOf(
                        InetAddress.getByAddress(
                            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1, 127, 0, 0, 1)
                        )
                    )
                    "self-lan.test" -> arrayOf(phoneLanIp)
                    "self-mapped.test" -> arrayOf(
                        InetAddress.getByAddress(
                            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1, 192.toByte(), 168.toByte(), 43, 1)
                        )
                    )
                    "public.test" -> arrayOf(InetAddress.getByName("93.184.216.34"))
                    else -> throw java.net.UnknownHostException(host)
                }
            },
        )

        assertTrue(filter.resolveAndValidateDestination("loopback.test", 80) is DestinationCheckResult.Blocked)
        assertTrue(filter.resolveAndValidateDestination("loopback6.test", 80) is DestinationCheckResult.Blocked)
        assertTrue(filter.resolveAndValidateDestination("mapped-loopback.test", 80) is DestinationCheckResult.Blocked)
        assertTrue(filter.resolveAndValidateDestination("self-lan.test", 8080) is DestinationCheckResult.Blocked)
        assertTrue(filter.resolveAndValidateDestination("self-mapped.test", 8080) is DestinationCheckResult.Blocked)
        assertTrue(filter.resolveAndValidateDestination("public.test", 0) is DestinationCheckResult.Blocked)
        assertTrue(filter.resolveAndValidateDestination("public.test", 70000) is DestinationCheckResult.Blocked)
        assertTrue(filter.resolveAndValidateDestination("missing.test", 80) is DestinationCheckResult.ResolutionFailed)

        val ok = filter.resolveAndValidateDestination("public.test", 443)
        assertTrue(ok is DestinationCheckResult.Allowed)
        assertEquals("93.184.216.34", (ok as DestinationCheckResult.Allowed).address.hostAddress)
    }

    @Test
    fun credentialsVerificationAndRedactedToString() {
        val creds = ProxyCredentials(enabled = true, username = "admin", password = "super-secret-password")
        assertTrue(ClientFilter.verifyCredentials(creds, "admin", "super-secret-password"))
        assertFalse(ClientFilter.verifyCredentials(creds, "admin", "wrong"))
        assertFalse(ClientFilter.verifyCredentials(creds, "other", "super-secret-password"))
        assertFalse(creds.toString().contains("super-secret-password"))
    }
}
