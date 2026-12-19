package com.opentokenusage.android

import com.opentokenusage.android.data.repository.filterSupportedStoredSnapshots
import com.opentokenusage.android.data.repository.isSupportedStoredProviderId
import com.opentokenusage.android.data.repository.partitionSupportedStoredAccounts
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.ProviderSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.12 removed the Gemini API (AI Studio) provider added in v0.3.11.
 * Accounts/snapshots saved by that build must be treated as unsupported and purged at startup.
 */
class UnsupportedStoredProviderCleanupTest {
    @Test
    fun removedGeminiApiProviderIsNoLongerSupported() {
        assertNull(ProviderId.fromId("gemini-api"))
        assertNull(ProviderId.fromId("GEMINI-API"))
        assertFalse(ProviderId.entries.any { it.id == "gemini-api" })
        assertFalse(isSupportedStoredProviderId("gemini-api"))
    }

    @Test
    fun legacyDesktopAndUnknownProviderIdsAreUnsupported() {
        assertFalse(isSupportedStoredProviderId("desktop-sync"))
        assertFalse(isSupportedStoredProviderId("jetbrains-ai-assistant"))
        assertFalse(isSupportedStoredProviderId("unknown-provider"))
        assertFalse(isSupportedStoredProviderId(""))
    }

    @Test
    fun currentProviderIdsRemainSupported() {
        for (id in listOf("antigravity", "claude", "openkodo", "codex", "commandcode", "cursor", "ollama")) {
            assertTrue(id, isSupportedStoredProviderId(id))
        }
        for (provider in ProviderId.entries) {
            assertTrue(provider.id, isSupportedStoredProviderId(provider.id))
        }
    }

    @Test
    fun partitionDropsUnknownProviderAccountsAndKeepsSupportedOnes() {
        val accounts = listOf(
            ConfiguredAccount(id = "a1", providerId = "gemini-api"),
            ConfiguredAccount(id = "a2", providerId = "antigravity"),
            ConfiguredAccount(id = "a3", providerId = "desktop-sync"),
            ConfiguredAccount(id = "a4", providerId = "claude"),
            ConfiguredAccount(id = "a5", providerId = "brand-new-provider"),
        )

        val (kept, removed) = partitionSupportedStoredAccounts(accounts)

        assertEquals(listOf("a2", "a4"), kept.map { it.id })
        assertEquals(listOf("a1", "a3", "a5"), removed.map { it.id })
    }

    @Test
    fun snapshotFilterDropsUnknownProvidersAndLegacySyncEntries() {
        fun snapshot(providerId: String) = ProviderSnapshot(
            accountId = "acct",
            providerId = providerId,
            displayName = providerId,
            fetchedAtMs = 1_780_000_000_000L,
        )

        val snapshots = mapOf(
            "acct-antigravity" to snapshot("antigravity"),
            "acct-gemini" to snapshot("gemini-api"),
            "acct-claude" to snapshot("claude"),
            "sync_legacy" to snapshot("claude"),
            "acct-unknown" to snapshot("unknown-provider"),
        )

        val kept = filterSupportedStoredSnapshots(snapshots)

        assertEquals(setOf("acct-antigravity", "acct-claude"), kept.keys)
    }
}
