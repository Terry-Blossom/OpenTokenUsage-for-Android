package com.opentokenusage.android

import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.UsageDisplayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the Antigravity "Session (5h)" display label (including cached "Session" and
 * "Weekly Session" snapshots) and the compact secondary-model summary shared by cards,
 * widgets and strips.
 */
class AntigravitySecondaryDisplayTest {
    private val fiveHoursMs = 5L * 3600_000L
    private val weekMs = 7L * 24L * 3600_000L

    private fun snapshot(providerId: String, lines: List<MetricLine>): ProviderSnapshot =
        ProviderSnapshot(
            accountId = "acct-1",
            providerId = providerId,
            displayName = providerId,
            fetchedAtMs = 1_780_000_000_000L,
            lines = lines,
        )

    @Test
    fun displayLineLabelShowsSession5hOnlyForAntigravityProgress() {
        val cachedSession = MetricLine.Progress("Session", 25.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1)
        val weeklySession = MetricLine.Progress("Weekly Session", 25.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1)
        val weekly = MetricLine.Progress("Weekly", 50.0, 100.0, periodDurationMs = weekMs, period = "weekly")
        val claude = MetricLine.Progress("Claude", 40.0, 100.0, scope = "detail")
        val sessionText = MetricLine.Text("Session", "text")

        val claudeWeekly = MetricLine.Progress("Claude Weekly", 65.0, 100.0, periodDurationMs = weekMs, period = "weekly", scope = "detail")
        val antigravity = snapshot("antigravity", listOf(cachedSession, weeklySession, weekly, claude, claudeWeekly, sessionText))
        assertEquals("Gemini (5h)", antigravity.displayLineLabel(cachedSession))
        assertEquals("Gemini (5h)", antigravity.displayLineLabel(weeklySession))
        assertEquals("Gemini (Weekly)", antigravity.displayLineLabel(weekly))
        assertEquals("Claude & GPT (5h)", antigravity.displayLineLabel(claude))
        assertEquals("Claude & GPT (Weekly)", antigravity.displayLineLabel(claudeWeekly))
        assertEquals("Session", antigravity.displayLineLabel(sessionText))

        for (providerId in listOf("claude", "opencode-go", "muse")) {
            val other = snapshot(providerId, listOf(cachedSession))
            assertEquals("Session", other.displayLineLabel(cachedSession))
        }
    }

    @Test
    fun secondaryModelLinesReturnsNonMainProgressLinesForAntigravityOnly() {
        val cachedSession = MetricLine.Progress("Session", 25.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1)
        val weeklySession = MetricLine.Progress("Weekly Session", 25.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1)
        val weekly = MetricLine.Progress("Weekly", 50.0, 100.0, periodDurationMs = weekMs, primaryOrder = 2, period = "weekly")
        val claude = MetricLine.Progress("Claude", 80.0, 100.0, periodDurationMs = fiveHoursMs, scope = "detail")
        val claudeWeekly = MetricLine.Progress(
            "Claude Weekly",
            65.0,
            100.0,
            periodDurationMs = weekMs,
            period = "weekly",
            scope = "detail",
        )
        val argonWeekly = MetricLine.Progress(
            "Argon Weekly",
            10.0,
            100.0,
            periodDurationMs = weekMs,
            period = "weekly",
            scope = "detail",
        )
        val antigravity = snapshot(
            "antigravity",
            listOf(cachedSession, weeklySession, weekly, claude, claudeWeekly, argonWeekly),
        )

        assertEquals(
            listOf("Claude", "Claude Weekly", "Argon Weekly"),
            antigravity.secondaryModelLines().map { it.label },
        )
        assertTrue(antigravity.secondaryModelLines().none { it.label in setOf("Session", "Weekly Session", "Weekly") })

        val claudeProvider = snapshot("claude", listOf(claude, claudeWeekly, argonWeekly))
        assertTrue(claudeProvider.secondaryModelLines().isEmpty())
    }

    @Test
    fun overviewLinesAcceptsMainLabelsAndRejectsSecondaryForAntigravity() {
        val cachedSession = MetricLine.Progress("Session", 25.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1)
        val weeklySession = MetricLine.Progress("Weekly Session", 30.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 2)
        val weekly = MetricLine.Progress("Weekly", 50.0, 100.0, periodDurationMs = weekMs, primaryOrder = 3, period = "weekly")
        val claude = MetricLine.Progress("Claude", 80.0, 100.0, periodDurationMs = fiveHoursMs)
        val claudeWeekly = MetricLine.Progress("Claude Weekly", 65.0, 100.0, periodDurationMs = weekMs, period = "weekly")
        val argonWeekly = MetricLine.Progress("Argon Weekly", 10.0, 100.0, periodDurationMs = weekMs, period = "weekly")
        val planText = MetricLine.Text("Plan", "Google AI Pro")
        val hiddenText = MetricLine.Text("Hidden", "secret", scope = "detail")
        val snapshot = snapshot(
            "antigravity",
            listOf(cachedSession, weeklySession, weekly, claude, claudeWeekly, argonWeekly, planText, hiddenText),
        )

        assertEquals(
            listOf<MetricLine>(cachedSession, weeklySession, weekly, planText),
            snapshot.overviewLines(),
        )
        val primaryLabels = snapshot.primaryProgressLines(2).map { it.label }
        assertEquals(listOf("Session", "Weekly Session"), primaryLabels)
        assertTrue(primaryLabels.none { it.contains("Claude") || it.contains("Argon") })
    }

    private fun antigravityWithSecondary(): ProviderSnapshot = snapshot(
        "antigravity",
        listOf(
            MetricLine.Progress("Weekly Session", 30.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1),
            MetricLine.Progress("Claude", 80.0, 100.0, periodDurationMs = fiveHoursMs, scope = "detail"),
            MetricLine.Progress(
                "Claude Weekly",
                65.0,
                100.0,
                periodDurationMs = weekMs,
                period = "weekly",
                scope = "detail",
            ),
        ),
    )

    @Test
    fun formatSecondaryModelsCompactSupportsLabelledAndBareForms() {
        val snapshot = antigravityWithSecondary()
        val usedSettings = AppSettings(displayMode = UsageDisplayMode.USED)
        val leftSettings = AppSettings(displayMode = UsageDisplayMode.LEFT)

        assertEquals(
            "Claude & GPT (5h) 80% · Claude & GPT (Weekly) 65%",
            UsageDisplayFormatter.formatSecondaryModelsCompact(snapshot, usedSettings, includeLabels = true),
        )
        assertEquals(
            "80% / 65%",
            UsageDisplayFormatter.formatSecondaryModelsCompact(snapshot, usedSettings, includeLabels = false),
        )
        assertEquals(
            "Claude & GPT (5h) 20% · Claude & GPT (Weekly) 35%",
            UsageDisplayFormatter.formatSecondaryModelsCompact(snapshot, leftSettings, includeLabels = true),
        )
        assertEquals(
            "20% / 35%",
            UsageDisplayFormatter.formatSecondaryModelsCompact(snapshot, leftSettings, includeLabels = false),
        )
        assertEquals(
            "20% / 35%",
            UsageDisplayFormatter.formatSecondaryModelsCompact(snapshot, UsageDisplayMode.LEFT, includeLabels = false),
        )
        assertEquals(
            "80% / 65%",
            UsageDisplayFormatter.formatSecondaryModelsCompact(snapshot, UsageDisplayMode.USED, includeLabels = false),
        )
    }

    @Test
    fun formatSecondaryModelsCompactReturnsNullWithoutSecondaryLines() {
        val mainOnly = snapshot(
            "antigravity",
            listOf(
                MetricLine.Progress("Weekly Session", 30.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1),
                MetricLine.Progress("Weekly", 50.0, 100.0, periodDurationMs = weekMs, period = "weekly"),
            ),
        )
        val settings = AppSettings(displayMode = UsageDisplayMode.USED)
        assertNull(UsageDisplayFormatter.formatSecondaryModelsCompact(mainOnly, settings, includeLabels = true))
        assertNull(UsageDisplayFormatter.formatSecondaryModelsCompact(mainOnly, settings, includeLabels = false))

        val nonAntigravity = snapshot(
            "claude",
            listOf(
                MetricLine.Progress("Claude", 80.0, 100.0, periodDurationMs = fiveHoursMs, scope = "detail"),
                MetricLine.Progress("Claude Weekly", 65.0, 100.0, periodDurationMs = weekMs, scope = "detail"),
            ),
        )
        assertNull(UsageDisplayFormatter.formatSecondaryModelsCompact(nonAntigravity, settings, includeLabels = true))
    }

    @Test
    fun homeOverviewLinesIncludesFourBucketsBeforeTrailingTextWhileKeepingOverviewGeminiOnly() {
        val session = MetricLine.Progress("Session", 25.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1)
        val weekly = MetricLine.Progress("Weekly", 50.0, 100.0, periodDurationMs = weekMs, primaryOrder = 2, period = "weekly")
        val claude = MetricLine.Progress("Claude", 80.0, 100.0, periodDurationMs = fiveHoursMs, scope = "detail")
        val claudeWeekly = MetricLine.Progress(
            "Claude Weekly",
            65.0,
            100.0,
            periodDurationMs = weekMs,
            period = "weekly",
            scope = "detail",
        )
        val planText = MetricLine.Text("Plan", "Google AI Pro")
        val hiddenText = MetricLine.Text("Hidden", "secret", scope = "detail")
        val antigravity = snapshot("antigravity", listOf(session, weekly, claude, claudeWeekly, planText, hiddenText))

        val homeLines = antigravity.homeOverviewLines()
        assertEquals(
            listOf<MetricLine>(session, weekly, claude, claudeWeekly, planText),
            homeLines,
        )
        assertEquals(
            listOf("Gemini (5h)", "Gemini (Weekly)", "Claude & GPT (5h)", "Claude & GPT (Weekly)"),
            homeLines.filterIsInstance<MetricLine.Progress>().map { antigravity.displayLineLabel(it) },
        )
        // overviewLines and primaryProgressLines stay Gemini-only
        assertEquals(listOf<MetricLine>(session, weekly, planText), antigravity.overviewLines())
        assertEquals(listOf(session, weekly), antigravity.primaryProgressLines(2))

        // Secondary lines without any main progress lines precede non-progress base lines
        val secondaryOnly = snapshot("antigravity", listOf(claude, claudeWeekly, planText))
        assertEquals(listOf<MetricLine>(claude, claudeWeekly, planText), secondaryOnly.homeOverviewLines())
        assertEquals(listOf<MetricLine>(planText), secondaryOnly.overviewLines())

        // Non-Antigravity providers match overviewLines() exactly
        val otherProvider = snapshot("claude", listOf(session, weekly, claude, claudeWeekly, planText, hiddenText))
        assertEquals(otherProvider.overviewLines(), otherProvider.homeOverviewLines())
    }
}
