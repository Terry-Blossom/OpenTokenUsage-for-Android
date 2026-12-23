package com.opentokenusage.android

import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.util.selectStatusStripLines
import com.opentokenusage.android.util.statusNotificationLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderSnapshotScopeTest {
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
    fun oldCachedOverviewScopedClaudeLinesAreFilteredForAntigravity() {
        val session = MetricLine.Progress(
            "Session",
            25.0,
            100.0,
            periodDurationMs = fiveHoursMs,
            primaryOrder = 1,
            scope = "overview",
        )
        val claude = MetricLine.Progress(
            "Claude",
            50.0,
            100.0,
            periodDurationMs = fiveHoursMs,
            primaryOrder = 2,
            scope = "overview",
        )
        val claudeWeekly = MetricLine.Progress(
            "Claude Weekly",
            20.0,
            100.0,
            periodDurationMs = weekMs,
            primaryOrder = 3,
            period = "weekly",
            scope = "overview",
        )
        val argonWeekly = MetricLine.Progress(
            "Argon Weekly",
            10.0,
            100.0,
            periodDurationMs = weekMs,
            primaryOrder = 4,
            period = "weekly",
            scope = "overview",
        )
        val snapshot = snapshot("antigravity", listOf(session, claude, claudeWeekly, argonWeekly))

        assertEquals(listOf<MetricLine>(session), snapshot.overviewLines())
        assertEquals(listOf(session), snapshot.primaryProgressLines(2))

        val selected = selectStatusStripLines(snapshot)!!
        assertEquals("Session", selected.primary.label)
        assertNull(selected.weekly)
        assertNull(selected.monthly)
        assertEquals(listOf("Session"), selected.toList().map { it.label })
        assertEquals(listOf("Session"), statusNotificationLines(snapshot).map { it.label })

        val visibleLabels = snapshot.overviewLines().map { it.label } +
            snapshot.primaryProgressLines(2).map { it.label } +
            selected.toList().map { it.label }
        assertFalse(visibleLabels.any { it.contains("Claude") || it.contains("Argon") })
    }

    @Test
    fun sessionAndWeeklyAreKeptWhenPresentInCachedAntigravitySnapshot() {
        val session = MetricLine.Progress(
            "Session",
            25.0,
            100.0,
            periodDurationMs = fiveHoursMs,
            primaryOrder = 1,
            scope = "overview",
        )
        val weekly = MetricLine.Progress(
            "Weekly",
            50.0,
            100.0,
            periodDurationMs = weekMs,
            primaryOrder = 2,
            period = "weekly",
            scope = "overview",
        )
        val claude = MetricLine.Progress(
            "Claude",
            40.0,
            100.0,
            periodDurationMs = fiveHoursMs,
            scope = "overview",
        )
        val claudeWeekly = MetricLine.Progress(
            "Claude Weekly",
            20.0,
            100.0,
            periodDurationMs = weekMs,
            period = "weekly",
            scope = "overview",
        )
        val snapshot = snapshot("antigravity", listOf(session, weekly, claude, claudeWeekly))

        assertEquals(listOf<MetricLine>(session, weekly), snapshot.overviewLines())
        assertEquals(listOf(session, weekly), snapshot.primaryProgressLines(2))

        val selected = selectStatusStripLines(snapshot)!!
        assertEquals("Session", selected.primary.label)
        assertEquals("Weekly", selected.weekly?.label)
        assertNull(selected.monthly)
        assertEquals(listOf("Session", "Weekly"), selected.toList().map { it.label })
        assertFalse(selected.toList().any { it.label.contains("Claude") })
    }

    @Test
    fun antigravityDetailScopedLinesStayAvailableButAreNotOverviewOrPrimary() {
        val session = MetricLine.Progress("Session", 25.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1)
        val weekly = MetricLine.Progress(
            "Weekly",
            50.0,
            100.0,
            periodDurationMs = weekMs,
            primaryOrder = 2,
            period = "weekly",
        )
        val claude = MetricLine.Progress("Claude", 50.0, 100.0, periodDurationMs = fiveHoursMs, scope = "detail")
        val claudeWeekly = MetricLine.Progress(
            "Claude Weekly",
            20.0,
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
        val snapshot = snapshot("antigravity", listOf(session, weekly, claude, claudeWeekly, argonWeekly))

        assertEquals(listOf("Session", "Weekly", "Claude", "Claude Weekly", "Argon Weekly"), snapshot.lines.map { it.label })
        assertEquals(listOf<MetricLine>(session, weekly), snapshot.overviewLines())
        assertEquals(listOf(session, weekly), snapshot.primaryProgressLines(2))
        assertEquals(
            listOf<MetricLine>(session, weekly, claude, claudeWeekly, argonWeekly),
            snapshot.homeOverviewLines(),
        )

        val selected = selectStatusStripLines(snapshot)!!
        assertEquals("Session", selected.primary.label)
        assertEquals("Weekly", selected.weekly?.label)
        assertNull(selected.secondaryText)
        assertEquals(listOf("Session", "Weekly"), selected.toList().map { it.label })
    }

    @Test
    fun nonProgressOverviewLinesStillPassForAntigravity() {
        val session = MetricLine.Progress("Session", 25.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1)
        val claude = MetricLine.Progress("Claude", 50.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 2)
        val note = MetricLine.Text("Plan", "Google AI Pro", scope = "overview")
        val badge = MetricLine.Badge("Status", "OK", scope = "overview")
        val detailNote = MetricLine.Text("Hidden", "secret", scope = "detail")
        val snapshot = snapshot("antigravity", listOf(session, claude, note, badge, detailNote))

        assertEquals(listOf<MetricLine>(session, note, badge), snapshot.overviewLines())
        assertEquals(listOf(session), snapshot.primaryProgressLines(2))
    }

    @Test
    fun nonAntigravityProvidersAreUnaffectedByAntigravityLabelFilter() {
        for (providerId in listOf("claude", "commandcode")) {
            val first = MetricLine.Progress("Claude", 30.0, 100.0, primaryOrder = 1)
            val second = MetricLine.Progress("Extra", 20.0, 100.0, primaryOrder = 2)
            val weekly = MetricLine.Progress(
                "Claude Weekly",
                10.0,
                100.0,
                periodDurationMs = weekMs,
                period = "weekly",
            )
            val snapshot = snapshot(providerId, listOf(first, second, weekly))

            assertEquals(listOf<MetricLine>(first, second, weekly), snapshot.overviewLines())
            assertEquals(listOf(first, second), snapshot.primaryProgressLines(2))

            val selected = selectStatusStripLines(snapshot)!!
            assertEquals("Claude", selected.primary.label)
            assertEquals("Claude Weekly", selected.weekly?.label)
        }
    }

    @Test
    fun detailScopedProgressLinesAreExcludedFromPrimaryProgressLinesForNonAntigravityProviders() {
        val session = MetricLine.Progress("Session", 25.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1)
        val weekly = MetricLine.Progress(
            "Weekly",
            50.0,
            100.0,
            periodDurationMs = weekMs,
            primaryOrder = 2,
            period = "weekly",
        )
        val detailPriority = MetricLine.Progress(
            "Extra",
            90.0,
            100.0,
            periodDurationMs = fiveHoursMs,
            primaryOrder = 0,
            scope = "detail",
        )
        val snapshot = snapshot("claude", listOf(session, weekly, detailPriority))

        assertEquals(listOf<MetricLine>(session, weekly), snapshot.overviewLines())
        assertEquals(listOf(session, weekly), snapshot.primaryProgressLines(2))
        assertEquals(listOf("Session"), snapshot.primaryProgressLines(1).map { it.label })

        val detailOnly = snapshot.copy(lines = listOf(detailPriority))
        assertTrue(detailOnly.overviewLines().isEmpty())
        assertTrue(detailOnly.primaryProgressLines(2).isEmpty())
        assertNull(selectStatusStripLines(detailOnly))
    }
}
