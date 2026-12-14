package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.storage.GateDecision
import com.opentokenusage.android.data.storage.RateLimitGateStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Auth-expiry suspension in [RateLimitGateStore]: automatic polling stops after a 401/403,
 * exactly one notification is requested, and success/clear/credential-update paths release it.
 */
class RateLimitGateAuthTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun gatesFile(): File = File(temporaryFolder.root, "gates.json")

    private fun store(file: File = gatesFile()): RateLimitGateStore =
        RateLimitGateStore(file, ProviderHttpSupport.json)

    private val now = 1_000_000L

    @Test
    fun recordAuthFailureReturnsTrueOnlyForTheFirstFailure() = runTest {
        val store = store()

        assertTrue(store.recordAuthFailure("acc-1", now))
        assertFalse(store.recordAuthFailure("acc-1", now + 1_000L))
        assertFalse(store.recordAuthFailure("acc-1", now + 60_000L))
    }

    @Test
    fun automaticCheckIsSuspendedButManualCheckStaysAllowed() = runTest {
        val store = store()
        store.recordAuthFailure("acc-1", now)

        assertEquals(GateDecision.AuthSuspended, store.checkGate("acc-1", "claude", isManual = false, nowMs = now))
        assertNotEquals(
            GateDecision.AuthSuspended,
            store.checkGate("acc-1", "claude", isManual = true, nowMs = now),
        )
        assertEquals(GateDecision.Allowed, store.checkGate("acc-1", "claude", isManual = true, nowMs = now))
    }

    @Test
    fun suspensionSurvivesStoreReload() = runTest {
        store().recordAuthFailure("acc-1", now)

        assertEquals(
            GateDecision.AuthSuspended,
            store().checkGate("acc-1", "claude", isManual = false, nowMs = now),
        )
    }

    @Test
    fun recordSuccessClearsSuspensionAndAllowsANewNotification() = runTest {
        val store = store()
        assertTrue(store.recordAuthFailure("acc-1", now))
        assertFalse(store.recordAuthFailure("acc-1", now + 1_000L))

        store.recordSuccess("acc-1", now + 2_000L)

        // "openai" has no minimum auto-polling gap, so only the auth flags decide the outcome here.
        assertEquals(GateDecision.Allowed, store.checkGate("acc-1", "openai", isManual = false, nowMs = now + 2_000L))
        assertTrue(store.recordAuthFailure("acc-1", now + 3_000L))
    }

    @Test
    fun clearReleasesSuspensionAndReArmsNotification() = runTest {
        val store = store()
        assertTrue(store.recordAuthFailure("acc-1", now))

        store.clear("acc-1")

        assertEquals(GateDecision.Allowed, store.checkGate("acc-1", "claude", isManual = false, nowMs = now))
        assertTrue(store.recordAuthFailure("acc-1", now + 1_000L))
    }

    @Test
    fun legacyGatesJsonWithoutAuthFieldsDecodesAsAllowed() = runTest {
        gatesFile().writeText(
            """{"acc-legacy":{"blockedUntilMs":0,"lastSuccessMs":10,"lastAttemptMs":0}}""",
            Charsets.UTF_8,
        )
        val store = store()

        assertEquals(GateDecision.Allowed, store.checkGate("acc-legacy", "claude", isManual = false, nowMs = now))
        assertEquals(GateDecision.Allowed, store.checkGate("acc-legacy", "claude", isManual = true, nowMs = now))
        assertTrue(store.recordAuthFailure("acc-legacy", now))
    }

    @Test
    fun rateLimitBackoffStillTakesPrecedenceForManualChecks() = runTest {
        val store = store()
        store.recordRateLimit("acc-1", retryAfterMs = 5 * 60_000L, nowMs = now)

        val manual = store.checkGate("acc-1", "openai", isManual = true, nowMs = now + 1_000L)
        assertTrue(manual is GateDecision.Blocked)
        assertTrue((manual as GateDecision.Blocked).isHardRateLimit)

        // Automatic checks hit the auth suspension first once credentials are known to be dead.
        store.recordAuthFailure("acc-1", now + 1_000L)
        assertEquals(
            GateDecision.AuthSuspended,
            store.checkGate("acc-1", "openai", isManual = false, nowMs = now + 2_000L),
        )
    }
}
