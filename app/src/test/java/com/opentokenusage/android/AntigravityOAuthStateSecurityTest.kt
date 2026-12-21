package com.opentokenusage.android

import com.opentokenusage.android.data.auth.AntigravityOAuthCallbackServer
import com.opentokenusage.android.data.auth.isAntigravityOAuthStateOptionalMatch
import com.opentokenusage.android.data.auth.isAntigravityOAuthStateValid
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #22 OAuth `state` strictness for the loopback callback listener. */
class AntigravityOAuthStateSecurityTest {
    private val http = OkHttpClient()

    @Test
    fun stateComparisonRequiresExactNonEmptyConstantTimeMatch() {
        assertTrue(isAntigravityOAuthStateValid("st_abc", "st_abc"))
        assertFalse(isAntigravityOAuthStateValid("st_abc", null))
        assertFalse(isAntigravityOAuthStateValid("st_abc", ""))
        assertFalse(isAntigravityOAuthStateValid("st_abc", "   "))
        assertFalse(isAntigravityOAuthStateValid("st_abc", "st_abd"))
        assertFalse(isAntigravityOAuthStateValid("st_abc", "st_ab"))
        assertFalse(isAntigravityOAuthStateValid("st_abc", "st_abc "))
        assertFalse(isAntigravityOAuthStateValid("", ""))
        assertFalse(isAntigravityOAuthStateValid("", "anything"))
    }

    @Test
    fun manualPasteStateRemainsOptionalButValidatedWhenPresent() {
        assertTrue(isAntigravityOAuthStateOptionalMatch("st_abc", null))
        assertTrue(isAntigravityOAuthStateOptionalMatch("st_abc", ""))
        assertTrue(isAntigravityOAuthStateOptionalMatch("st_abc", "   "))
        assertTrue(isAntigravityOAuthStateOptionalMatch("st_abc", "st_abc"))
        assertFalse(isAntigravityOAuthStateOptionalMatch("st_abc", "wrong-state"))
    }

    @Test
    fun callbackServerRejectsMissingAndMismatchedStateThenAcceptsValidState() = runBlocking {
        val callbackServer = AntigravityOAuthCallbackServer(port = 0, expectedState = "expected-state")
        assertTrue(callbackServer.start(this))
        try {
            val port = callbackServer.boundPort

            val missingState = http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/oauth-callback?code=4%2F0InjectedCode")
                    .build(),
            ).execute()
            assertEquals(400, missingState.code)
            missingState.use { resp ->
                val html = resp.body?.string().orEmpty()
                assertTrue(html.contains("拒否"))
                assertFalse(html.contains("window.location.href"))
            }

            val emptyState = http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/oauth-callback?code=4%2F0InjectedCode&state=")
                    .build(),
            ).execute()
            assertEquals(400, emptyState.code)
            emptyState.close()

            val wrongState = http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/oauth-callback?code=4%2F0InjectedCode&state=attacker-state")
                    .build(),
            ).execute()
            assertEquals(400, wrongState.code)
            wrongState.close()

            // Rejected callbacks must not complete the wait; the listener keeps waiting.
            assertNull(callbackServer.awaitCallback(timeoutMs = 150L))

            val valid = http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/oauth-callback?code=4%2F0RealCode&state=expected-state")
                    .build(),
            ).execute()
            assertEquals(200, valid.code)
            valid.close()

            val captured = callbackServer.awaitCallback(timeoutMs = 5000L)
            assertNotNull(captured)
            assertEquals("4/0RealCode", captured!!.code)
            assertEquals("expected-state", captured.state)
        } finally {
            callbackServer.stop()
        }
    }

    @Test
    fun callbackServerFailsClosedWhenNoExpectedStateConfigured() = runBlocking {
        val callbackServer = AntigravityOAuthCallbackServer(port = 0)
        assertTrue(callbackServer.start(this))
        try {
            val port = callbackServer.boundPort
            val resp = http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/oauth-callback?code=4%2F0AnyCode&state=any-state")
                    .build(),
            ).execute()
            assertEquals(400, resp.code)
            resp.close()
            assertNull(callbackServer.awaitCallback(timeoutMs = 150L))
        } finally {
            callbackServer.stop()
        }
    }
}
