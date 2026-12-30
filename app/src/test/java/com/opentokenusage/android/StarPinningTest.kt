package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.domain.logic.SettingsBackupCodec
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.ProviderSnapshot
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StarPinningTest {
    private fun snap(id: String, provider: String = id) = ProviderSnapshot(
        accountId = id,
        providerId = provider,
        displayName = provider,
        fetchedAtMs = 1L,
    )

    @Test
    fun pinnedSnapshotsReturnsEmptyWhenNonePinned() {
        val snapshots = listOf(snap("a1"), snap("a2"))
        val settings = AppSettings(pinnedAccountIds = emptyList())
        assertTrue(settings.pinnedSnapshots(snapshots).isEmpty())
    }

    @Test
    fun pinnedSnapshotsPreservesDisplayOrderIgnoresUnknownAndCapsAtFour() {
        val snapshots = listOf(snap("a1"), snap("a2"), snap("a3"), snap("a4"), snap("a5"), snap("a6"))
        val settings = AppSettings(
            pinnedAccountIds = listOf("a5", "unknown", "a2", "a6", "a1", "a3"),
        )
        // Must preserve snapshots display order, ignore "unknown", and cap at 4.
        assertEquals(
            listOf("a1", "a2", "a3", "a5"),
            settings.pinnedSnapshots(snapshots).map { it.accountId },
        )
        assertEquals(4, AppSettings.MAX_PINNED_ACCOUNTS)
    }

    @Test
    fun appSettingsJsonDefaultsAndRoundTripsPinnedAccountIds() {
        val legacy = ProviderHttpSupport.json.decodeFromString<AppSettings>("{}")
        assertTrue(legacy.pinnedAccountIds.isEmpty())

        val original = AppSettings(pinnedAccountIds = listOf("a1", "a3"))
        val encoded = ProviderHttpSupport.json.encodeToString(original)
        val decoded = ProviderHttpSupport.json.decodeFromString<AppSettings>(encoded)
        assertEquals(listOf("a1", "a3"), decoded.pinnedAccountIds)
    }

    @Test
    fun settingsBackupCodecSanitizesPinnedAccountIds() {
        val json = """
            {
              "schemaVersion": 1,
              "settings": {
                "pinnedAccountIds": ["  a1 ", "", "a2", "a1", "a3", "a4", "a5"]
              },
              "accounts": []
            }
        """.trimIndent()
        val payload = SettingsBackupCodec.importJson(json).getOrThrow()
        assertEquals(listOf("a1", "a2", "a3", "a4"), payload.settings.pinnedAccountIds)

        val exported = SettingsBackupCodec.exportJson(
            settings = AppSettings(pinnedAccountIds = listOf("a1", " ", "a2", "a2", "a3", "a4", "a5")),
            accounts = emptyList(),
        )
        val reimported = SettingsBackupCodec.importJson(exported).getOrThrow()
        assertEquals(listOf("a1", "a2", "a3", "a4"), reimported.settings.pinnedAccountIds)
    }
}
