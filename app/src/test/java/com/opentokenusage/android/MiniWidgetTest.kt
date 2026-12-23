package com.opentokenusage.android

import com.opentokenusage.android.domain.model.MetricFormat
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
            add(MetricLine.Progress("Session", 25.0, 100.0, primaryOrder = 1))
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
    fun antigravityMiniWidgetDoesNotShowSecondaryModels() {
        val snapshot = antigravitySnapshot(includeSecondary = true)

        val left = buildMiniWidgetDisplay(snapshot, boundAccountId = "ag-mini", displayMode = UsageDisplayMode.LEFT, needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP)
        assertEquals("75%", left.valueText)
        assertNull(left.secondaryText)

        val used = buildMiniWidgetDisplay(snapshot, boundAccountId = "ag-mini", displayMode = UsageDisplayMode.USED, needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP)
        assertEquals("25%", used.valueText)
        assertNull(used.secondaryText)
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

    @Test
    fun formatsDollarProgressAsCurrencyAndFallsBackToOverviewTextBalance() {
        val dollarSnapshot = ProviderSnapshot(
            accountId = "d1",
            providerId = "custom",
            displayName = "DollarPlan",
            fetchedAtMs = 1_780_000_000_000L,
            lines = listOf(
                MetricLine.Progress("Balance", 9.91, 10.0, format = MetricFormat.Dollars, primaryOrder = 1),
            ),
        )

        val left = buildMiniWidgetDisplay(
            dollarSnapshot,
            boundAccountId = "d1",
            displayMode = UsageDisplayMode.LEFT,
            needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP,
        )
        assertEquals("$0.09", left.valueText)
        assertFalse(left.isPercentValue)
        assertEquals(0.991, left.usedFraction!!, 0.0001)

        val used = buildMiniWidgetDisplay(
            dollarSnapshot,
            boundAccountId = "d1",
            displayMode = UsageDisplayMode.USED,
            needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP,
        )
        assertEquals("$9.91", used.valueText)
        assertFalse(used.isPercentValue)

        val cerebras = ProviderSnapshot(
            accountId = "cb1",
            providerId = "cerebras",
            displayName = "Cerebras",
            fetchedAtMs = 1_780_000_000_000L,
            lines = listOf(MetricLine.Text("残高", "$0.09", scope = "overview")),
        )
        val textDisplay = buildMiniWidgetDisplay(
            cerebras,
            boundAccountId = "cb1",
            displayMode = UsageDisplayMode.LEFT,
            needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP,
        )
        assertEquals("$0.09", textDisplay.valueText)
        assertNull(textDisplay.usedFraction)
        assertFalse(textDisplay.isPercentValue)
        assertFalse(textDisplay.hasError)

        val detailOnlyText = cerebras.copy(
            lines = listOf(MetricLine.Text("残高", "$0.09", scope = "detail")),
        )
        val detailDisplay = buildMiniWidgetDisplay(
            detailOnlyText,
            boundAccountId = "cb1",
            displayMode = UsageDisplayMode.LEFT,
            needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP,
        )
        assertEquals("--", detailDisplay.valueText)
        assertNull(detailDisplay.usedFraction)
    }
}
