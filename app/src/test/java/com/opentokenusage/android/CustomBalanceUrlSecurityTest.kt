package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.CustomBalanceClient
import com.opentokenusage.android.domain.model.CustomBalancePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Issue #22 transport security rules for custom balance base URLs. */
class CustomBalanceUrlSecurityTest {
    private fun assertRejected(raw: String) {
        try {
            CustomBalanceClient.normalizeBaseUrl(raw, CustomBalancePreset.CUSTOM)
            fail("Expected ProviderProbeException for '$raw'")
        } catch (e: ProviderProbeException) {
            assertTrue("Expected an error message for '$raw'", e.message.isNotBlank())
            if (raw.trim().startsWith("http://", ignoreCase = true)) {
                assertTrue(
                    "Expected guidance to use https://, got: ${e.message}",
                    e.message.contains("https://"),
                )
            }
        }
    }

    @Test
    fun allowsHttpsForAnyHost() {
        assertEquals(
            "https://api.example.com",
            CustomBalanceClient.normalizeBaseUrl("https://api.example.com/", CustomBalancePreset.CUSTOM),
        )
        assertEquals(
            "https://192.168.1.10:8443",
            CustomBalanceClient.normalizeBaseUrl("https://192.168.1.10:8443/", CustomBalancePreset.CUSTOM),
        )
        assertEquals(
            "https://api.example.com",
            CustomBalanceClient.normalizeBaseUrl("https://api.example.com/v1/", CustomBalancePreset.NEW_API),
        )
    }

    @Test
    fun allowsCleartextOnlyForLoopbackHosts() {
        assertEquals(
            "http://localhost:51121",
            CustomBalanceClient.normalizeBaseUrl("http://localhost:51121/", CustomBalancePreset.CUSTOM),
        )
        assertEquals(
            "http://127.0.0.1:3000",
            CustomBalanceClient.normalizeBaseUrl("http://127.0.0.1:3000/", CustomBalancePreset.CUSTOM),
        )
        assertTrue(CustomBalanceClient.isLoopbackHost("localhost"))
        assertTrue(CustomBalanceClient.isLoopbackHost("LOCALHOST"))
        assertTrue(CustomBalanceClient.isLoopbackHost("127.0.0.1"))
        assertFalse(CustomBalanceClient.isLoopbackHost("127.0.0.2"))
        assertFalse(CustomBalanceClient.isLoopbackHost("127.255.255.254"))
        assertFalse(CustomBalanceClient.isLoopbackHost("::1"))
        assertFalse(CustomBalanceClient.isLoopbackHost("localhost."))
        assertFalse(CustomBalanceClient.isLoopbackHost(""))
        assertFalse(CustomBalanceClient.isLoopbackHost("127.evil.com"))
        assertFalse(CustomBalanceClient.isLoopbackHost("localhost.evil.com"))
        assertFalse(CustomBalanceClient.isLoopbackHost("127.0.0.256"))
        assertFalse(CustomBalanceClient.isLoopbackHost("128.0.0.1"))
    }

    @Test
    fun rejectsCleartextForPublicHostsAndLanHosts() {
        // Public / external hosts always require https.
        assertRejected("http://api.example.com")
        assertRejected("http://8.8.8.8")
        assertRejected("http://localhost.evil.com")
        assertRejected("http://127.evil.com")
        // Loopback aliases outside network_security_config.xml's exact domain allowlist are
        // rejected up front instead of passing validation and failing at the socket.
        assertRejected("http://127.0.0.2:3000")
        assertRejected("http://127.255.255.254:3000")
        assertRejected("http://[::1]:3000")
        assertRejected("http://localhost.:3000")
        // LAN cleartext is rejected up front: network_security_config.xml disables
        // cleartext globally except loopback, so LAN http URLs cannot work and fail fast.
        assertRejected("http://192.168.1.10:11434")
        assertRejected("http://10.0.0.5:3000")
        assertRejected("http://172.16.0.1:8080")
        assertRejected("http://172.31.255.254:8080")
        assertRejected("http://my-server.local:3000")
        assertRejected("192.168.1.10:11434")
        assertRejected("ftp://example.com")
        assertRejected("   ")
        assertRejected("")
    }
}
