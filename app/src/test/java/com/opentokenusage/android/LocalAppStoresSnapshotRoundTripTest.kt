package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.storage.LocalAppStores
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderServiceStatus
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.ResetCreditItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Round-trip regression coverage for the v0.3.10 hotfix crash site:
 * `LocalAppStores.saveSnapshots` / `loadSnapshots` serializing `ProviderSnapshot`.
 */
class LocalAppStoresSnapshotRoundTripTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun stores(): LocalAppStores =
        LocalAppStores(tempFolder.root, ProviderHttpSupport.json)

    private fun progressTextSnapshot(accountId: String): ProviderSnapshot =
        ProviderSnapshot(
            accountId = accountId,
            providerId = "antigravity",
            displayName = "Antigravity",
            accountLabel = "Work",
            plan = "Google AI Pro",
            fetchedAtMs = 1_780_000_000_000L,
            serviceStatus = ProviderServiceStatus(
                indicator = "none",
                description = "All Systems Operational",
                checkedAtMs = 1_779_999_999_000L,
            ),
            lines = listOf(
                MetricLine.Progress(
                    label = "Session",
                    used = 42.5,
                    limit = 100.0,
                    format = MetricFormat.Percent,
                    resetsAtMs = 1_780_003_600_000L,
                    periodDurationMs = 18_000_000L,
                    colorHex = "#22C55E",
                    primaryOrder = 1,
                    period = "session",
                    scope = "overview",
                ),
                MetricLine.Progress(
                    label = "Weekly",
                    used = 12.25,
                    limit = 100.0,
                    format = MetricFormat.Percent,
                    resetsAtMs = 1_780_500_000_000L,
                    periodDurationMs = 604_800_000L,
                    primaryOrder = 2,
                    period = "weekly",
                    scope = "overview",
                ),
                MetricLine.Text(
                    label = "Plan",
                    value = "Google AI Pro",
                    colorHex = "#60A5FA",
                    subtitle = "Antigravity",
                    scope = "detail",
                ),
            ),
            errorMessage = null,
            errorIsAuth = false,
            errorStatusCode = null,
            isStale = false,
        )

    private fun badgeAndResetSnapshot(accountId: String): ProviderSnapshot =
        ProviderSnapshot(
            accountId = accountId,
            providerId = "claude",
            displayName = "Claude",
            accountLabel = "Personal",
            fetchedAtMs = 1_780_100_000_000L,
            lines = listOf(
                MetricLine.Badge(
                    label = "Status",
                    text = "OK",
                    colorHex = "#22C55E",
                    subtitle = "Operational",
                    scope = "overview",
                ),
                MetricLine.BarChart(
                    label = "Daily usage",
                    values = listOf(1.5, 2.0, 3.25),
                    scope = "detail",
                ),
                MetricLine.ResetCredit(
                    label = "Reset credits",
                    amount = 12.5,
                    currencySymbol = "$",
                    expiresAtMs = 1_781_000_000_000L,
                    availableCount = 2,
                    items = listOf(
                        ResetCreditItem(count = 1, expiresAtMs = 1_780_200_000_000L, kind = "weekly"),
                        ResetCreditItem(count = 1, expiresAtMs = null, kind = "promo"),
                    ),
                    scope = "detail",
                ),
            ),
            errorMessage = "temporary error",
            errorIsAuth = false,
            errorStatusCode = 503,
            isStale = true,
        )

    @Test
    fun saveSnapshotsThenLoadSnapshotsRoundTripsProgressAndTextLines() = runTest {
        val snapshot = progressTextSnapshot("acct-antigravity")
        val expected = mapOf("acct-antigravity" to snapshot)

        stores().saveSnapshots(expected)

        assertEquals(expected, stores().loadSnapshots())
        // A fresh store instance on the same directory proves the data was persisted to disk.
        val persisted = LocalAppStores(tempFolder.root, ProviderHttpSupport.json).loadSnapshots()
        assertEquals(expected, persisted)
        assertEquals(snapshot, persisted["acct-antigravity"])
    }

    @Test
    fun saveSnapshotsOverwritesPreviouslySavedSnapshotsOnSecondSave() = runTest {
        val firstSave = mapOf(
            "acct-antigravity" to progressTextSnapshot("acct-antigravity"),
            "acct-claude" to badgeAndResetSnapshot("acct-claude"),
        )
        stores().saveSnapshots(firstSave)
        assertEquals(firstSave, stores().loadSnapshots())

        val replacement = mapOf(
            "acct-claude" to badgeAndResetSnapshot("acct-claude").copy(
                accountLabel = "Replaced",
                fetchedAtMs = 1_780_200_000_000L,
            ),
        )
        stores().saveSnapshots(replacement)

        val loaded = stores().loadSnapshots()
        assertEquals(replacement, loaded)
        assertEquals(setOf("acct-claude"), loaded.keys)
        assertTrue(loaded.getValue("acct-claude").accountLabel == "Replaced")
        // A fresh store instance confirms the overwrite reached disk as well.
        assertEquals(replacement, LocalAppStores(tempFolder.root, ProviderHttpSupport.json).loadSnapshots())
    }
}
