package com.opentokenusage.android

import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderServiceStatus
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.util.MAX_USAGE_STATUS_PROVIDERS
import com.opentokenusage.android.util.formatStatusPreviewText
import com.opentokenusage.android.util.statusStripWarningMarker
import com.opentokenusage.android.util.usageStatusEntries
import com.opentokenusage.android.util.usageStatusSlots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #24: status strip widget slot states (error / stale / outage) and 4-slot expansion. */
class StatusStripWidgetStateTest {
    private fun progressSnapshot(
        accountId: String,
        providerId: String,
        displayName: String = providerId,
        used: Double = 20.0,
        errorMessage: String? = null,
        isStale: Boolean = false,
        outage: Boolean = false,
    ) = ProviderSnapshot(
        accountId = accountId,
        providerId = providerId,
        displayName = displayName,
        fetchedAtMs = 1_780_000_000_000L,
        lines = listOf(MetricLine.Progress("Session", used, 100.0, primaryOrder = 1)),
        errorMessage = errorMessage,
        isStale = isStale,
        serviceStatus = if (outage) ProviderServiceStatus("major", "Partial Outage") else null,
    )

    private fun errorOnlySnapshot(accountId: String, providerId: String, displayName: String = providerId) =
        ProviderSnapshot(
            accountId = accountId,
            providerId = providerId,
            displayName = displayName,
            fetchedAtMs = 1_780_000_000_000L,
            lines = emptyList(),
            errorMessage = "HTTP 503",
            isStale = false,
        )

    @Test
    fun slotsIncludeErrorOnlyProviderWhileNotificationEntriesStayProgressOnly() {
        val errorOnly = errorOnlySnapshot("e1", "codex", "Codex")
        val progress = progressSnapshot("p1", "claude", "Claude")

        val entries = usageStatusEntries(listOf(errorOnly, progress))
        assertEquals(listOf("claude"), entries.map { it.snapshot.providerId })

        val slots = usageStatusSlots(listOf(errorOnly, progress))
        assertEquals(listOf("codex", "claude"), slots.map { it.snapshot.providerId })
        assertTrue(slots.first().isErrorOnly)
        assertNull(slots.first().entry)
        assertFalse(slots.last().isErrorOnly)
    }

    @Test
    fun slotsKeepFourProvidersAndPreferConfiguredOrder() {
        val snapshots = listOf(
            errorOnlySnapshot("a1", "claude", "Claude"),
            progressSnapshot("a2", "codex", "Codex"),
            errorOnlySnapshot("a3", "cursor", "Cursor"),
            progressSnapshot("a4", "grok", "Grok"),
            progressSnapshot("a5", "devin", "Devin"),
        )
        val slots = usageStatusSlots(snapshots)
        assertEquals(MAX_USAGE_STATUS_PROVIDERS, slots.size)
        assertEquals(listOf("claude", "codex", "cursor", "grok"), slots.map { it.snapshot.providerId })
    }

    @Test
    fun warningMarkerDistinguishesErrorStaleOutageAndHealthy() {
        assertNull(statusStripWarningMarker(progressSnapshot("ok", "claude")))
        assertEquals("!", statusStripWarningMarker(errorOnlySnapshot("err", "claude")))
        assertEquals("!", statusStripWarningMarker(progressSnapshot("err", "claude", errorMessage = "HTTP 500")))
        assertEquals(
            "!",
            statusStripWarningMarker(
                progressSnapshot("stale", "claude", errorMessage = "timeout", isStale = true),
            ),
        )
        assertEquals("!", statusStripWarningMarker(progressSnapshot("stale", "claude", isStale = true)))
        assertEquals("⚠", statusStripWarningMarker(progressSnapshot("outage", "claude", outage = true)))
    }

    @Test
    fun statusEntryCarriesErrorStaleOutageFlags() {
        val stale = progressSnapshot("s1", "claude", errorMessage = "timeout", isStale = true, outage = true)
        val entry = usageStatusEntries(listOf(stale)).single()
        assertTrue(entry.hasError)
        assertTrue(entry.isStale)
        assertTrue(entry.isOutage)
        assertEquals(0.2, entry.primary!!.usedFraction, 0.0001)
    }

    @Test
    fun previewTextMarksErrorsAndStaleDataWithoutChangingHealthyFormat() {
        val healthy = progressSnapshot("h1", "codex", "Codex")
        val stale = progressSnapshot("s1", "claude", "Claude", errorMessage = "timeout", isStale = true)
        assertEquals(
            "Codex 80%",
            formatStatusPreviewText(
                entries = usageStatusEntries(listOf(healthy)),
                displayMode = UsageDisplayMode.LEFT,
                outageLabel = "⚠ Outage",
            ),
        )
        assertEquals(
            "Claude 80%",
            formatStatusPreviewText(
                entries = usageStatusEntries(listOf(stale)),
                displayMode = UsageDisplayMode.LEFT,
                outageLabel = "⚠ Outage",
            ),
        )
        assertEquals(
            "⚠ Stale Claude 80%",
            formatStatusPreviewText(
                entries = usageStatusEntries(listOf(stale)),
                displayMode = UsageDisplayMode.LEFT,
                outageLabel = "⚠ Outage",
                errorLabel = "⚠ Error",
                staleLabel = "⚠ Stale",
            ),
        )
        val freshError = progressSnapshot("e1", "kimi", "Kimi", errorMessage = "HTTP 500")
        assertEquals(
            "⚠ Error Kimi 80%",
            formatStatusPreviewText(
                entries = usageStatusEntries(listOf(freshError)),
                displayMode = UsageDisplayMode.LEFT,
                outageLabel = "⚠ Outage",
                errorLabel = "⚠ Error",
                staleLabel = "⚠ Stale",
            ),
        )
    }
}
