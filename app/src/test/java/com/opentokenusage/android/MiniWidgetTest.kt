package com.opentokenusage.android

import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.widget.buildMiniWidgetDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniWidgetTest {
    @Test
    fun displaysPrimaryUsagePercentAccordingToDisplayMode() {
        val snapshot = ProviderSnapshot(
            accountId = "acc1",
            providerId = "claude",
            displayName = "Claude",
            fetchedAtMs = 1_780_000_000_000L,
            lines = listOf(
                MetricLine.Progress("Weekly", 80.0, 100.0, primaryOrder = 2, period = "weekly"),
                MetricLine.Progress("Session", 28.0, 100.0, primaryOrder = 1),
                MetricLine.Progress("Detail", 95.0, 100.0, scope = "detail"),
            ),
        )

        val left = buildMiniWidgetDisplay(snapshot, boundAccountId = "acc1", displayMode = UsageDisplayMode.LEFT, needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP)
        assertEquals("claude", left.providerId)
        assertEquals("Claude", left.displayName)
        assertEquals("72%", left.valueText)
        assertEquals(0.28, left.usedFraction!!, 0.0001)
        assertFalse(left.needsConfiguration)
        assertFalse(left.hasError)

        val used = buildMiniWidgetDisplay(snapshot, boundAccountId = "acc1", displayMode = UsageDisplayMode.USED, needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP)
        assertEquals("28%", used.valueText)
        assertEquals(0.28, used.usedFraction!!, 0.0001)
    }

    @Test
    fun promptsConfigurationWhenUnboundAndShowsPlaceholderWhenSnapshotMissing() {
        val unbound = buildMiniWidgetDisplay(null, boundAccountId = null, displayMode = UsageDisplayMode.LEFT, needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP)
        assertNull(unbound.providerId)
        assertEquals("設定", unbound.valueText)
        assertTrue(unbound.needsConfiguration)
        assertFalse(unbound.hasError)

        val missing = buildMiniWidgetDisplay(null, boundAccountId = "acc1", displayMode = UsageDisplayMode.LEFT, needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP)
        assertNull(missing.providerId)
        assertEquals("--", missing.valueText)
        assertFalse(missing.needsConfiguration)
        assertFalse(missing.hasError)
    }

    @Test
    fun handlesErrorAndNoProgressSnapshots() {
        val errorSnap = ProviderSnapshot(
            accountId = "acc1",
            providerId = "codex",
            displayName = "Codex",
            fetchedAtMs = 1_780_000_000_000L,
            lines = emptyList(),
            errorMessage = "認証エラー",
        )
        val errDisplay = buildMiniWidgetDisplay(errorSnap, boundAccountId = "acc1", displayMode = UsageDisplayMode.LEFT, needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP)
        assertEquals("codex", errDisplay.providerId)
        assertEquals("!", errDisplay.valueText)
        assertNull(errDisplay.usedFraction)
        assertTrue(errDisplay.hasError)

        val pendingSnap = errorSnap.copy(errorMessage = null)
        val pendingDisplay = buildMiniWidgetDisplay(pendingSnap, boundAccountId = "acc1", displayMode = UsageDisplayMode.LEFT, needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP)
        assertEquals("--", pendingDisplay.valueText)
        assertFalse(pendingDisplay.hasError)
    }

    private fun antigravitySnapshot(includeSecondary: Boolean): ProviderSnapshot {
        val lines = buildList {
            add(MetricLine.Progress("Weekly Session", 25.0, 100.0, primaryOrder = 1))
            add(MetricLine.Progress("Weekly", 50.0, 100.0, primaryOrder = 2, period = "weekly"))
            if (includeSecondary) {
                add(MetricLine.Progress("Claude", 20.0, 100.0, scope = "detail"))
                add(MetricLine.Progress("Claude Weekly", 35.0, 100.0, period = "weekly", scope = "detail"))
            }
        }
        return ProviderSnapshot(
            accountId = "ag-mini",
            providerId = "antigravity",
            displayName = "Antigravity",
            fetchedAtMs = 1_780_000_000_000L,
            lines = lines,
        )
    }

    @Test
    fun antigravityMiniWidgetShowsSecondaryModelsWithoutLabels() {
        val snapshot = antigravitySnapshot(includeSecondary = true)

        val left = buildMiniWidgetDisplay(snapshot, boundAccountId = "ag-mini", displayMode = UsageDisplayMode.LEFT, needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP)
        assertEquals("75%", left.valueText)
        assertEquals("80% / 65%", left.secondaryText)

        val used = buildMiniWidgetDisplay(snapshot, boundAccountId = "ag-mini", displayMode = UsageDisplayMode.USED, needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP)
        assertEquals("25%", used.valueText)
        assertEquals("20% / 35%", used.secondaryText)
    }

    @Test
    fun miniWidgetSecondaryTextIsNullWhenMissingOrNonAntigravity() {
        val antigravityNoSecondary = buildMiniWidgetDisplay(
            antigravitySnapshot(includeSecondary = false),
            boundAccountId = "ag-mini",
            displayMode = UsageDisplayMode.USED,
            needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP,
        )
        assertEquals("25%", antigravityNoSecondary.valueText)
        assertNull(antigravityNoSecondary.secondaryText)

        val claude = ProviderSnapshot(
            accountId = "c1",
            providerId = "claude",
            displayName = "Claude",
            fetchedAtMs = 1_780_000_000_000L,
            lines = listOf(
                MetricLine.Progress("Session", 28.0, 100.0, primaryOrder = 1),
                MetricLine.Progress("Claude", 80.0, 100.0, scope = "detail"),
            ),
        )
        val claudeDisplay = buildMiniWidgetDisplay(claude, boundAccountId = "c1", displayMode = UsageDisplayMode.USED, needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP)
        assertEquals("28%", claudeDisplay.valueText)
        assertNull(claudeDisplay.secondaryText)
    }
}
