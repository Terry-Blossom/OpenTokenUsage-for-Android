package com.opentokenusage.android

import com.opentokenusage.android.domain.model.AccountAlertThresholds
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.util.evaluateAlertNotifications
import com.opentokenusage.android.util.normalizeResetBucketMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountAlertThresholdsTest {
    private fun snapshot(accountId: String, displayName: String, usedPct: Double) = ProviderSnapshot(
        accountId = accountId,
        providerId = "claude",
        displayName = displayName,
        fetchedAtMs = 1_780_000_000_000L,
        lines = listOf(
            MetricLine.Progress(
                label = "Session (5h)",
                used = usedPct,
                limit = 100.0,
                resetsAtMs = 1_780_018_000_000L,
                primaryOrder = 1,
            ),
        ),
    )

    @Test
    fun usesGlobalThresholdsWhenAccountOverrideIsAbsent() {
        val settings = AppSettings(
            alertThreshold1 = 75,
            alertThreshold2 = 90,
            notifyThresholdAlerts = true,
        )
        assertEquals(75 to 90, settings.effectiveAlertThresholds("acc1"))

        val below = evaluateAlertNotifications(
            previous = null,
            current = snapshot("acc1", "Claude", 70.0),
            settings = settings,
            dedupeMap = emptyMap(),
            texts = japaneseAlertNotificationTexts,
            nowMs = 1_780_000_000_000L,
        )
        assertTrue(below.notifications.isEmpty())

        val hit = evaluateAlertNotifications(
            previous = null,
            current = snapshot("acc1", "Claude", 76.0),
            settings = settings,
            dedupeMap = emptyMap(),
            texts = japaneseAlertNotificationTexts,
            nowMs = 1_780_000_000_000L,
        )
        assertEquals(1, hit.notifications.size)
        assertTrue(hit.notifications.single().body.contains("75%"))
    }

    @Test
    fun appliesPerAccountThresholdOverrideWithoutAffectingOtherAccounts() {
        val settings = AppSettings(
            alertThreshold1 = 75,
            alertThreshold2 = 90,
            notifyThresholdAlerts = true,
        ).withAccountAlertThresholds(
            accountId = "acc_custom",
            thresholds = AccountAlertThresholds(threshold1 = 50, threshold2 = 80),
        )

        assertEquals(50 to 80, settings.effectiveAlertThresholds("acc_custom"))
        assertEquals(75 to 90, settings.effectiveAlertThresholds("acc_default"))

        // 55% triggers alert for acc_custom (override 50%), but not for acc_default (global 75%).
        val customLow = evaluateAlertNotifications(
            previous = null,
            current = snapshot("acc_custom", "Claude", 55.0),
            settings = settings,
            dedupeMap = emptyMap(),
            texts = japaneseAlertNotificationTexts,
            nowMs = 1_780_000_000_000L,
        )
        assertEquals(1, customLow.notifications.size)
        assertTrue(customLow.notifications.single().body.contains("50%"))

        val defaultLow = evaluateAlertNotifications(
            previous = null,
            current = snapshot("acc_default", "Codex", 55.0),
            settings = settings,
            dedupeMap = emptyMap(),
            texts = japaneseAlertNotificationTexts,
            nowMs = 1_780_000_000_000L,
        )
        assertTrue(defaultLow.notifications.isEmpty())

        // 82% triggers high threshold (80%) for acc_custom, only low threshold (75%) for acc_default.
        val customHigh = evaluateAlertNotifications(
            previous = null,
            current = snapshot("acc_custom", "Claude", 82.0),
            settings = settings,
            dedupeMap = customLow.updatedDedupeMap,
            texts = japaneseAlertNotificationTexts,
            nowMs = 1_780_000_100_000L,
        )
        assertEquals(1, customHigh.notifications.size)
        assertTrue(customHigh.notifications.single().body.contains("上限警告 80%"))

        val defaultMid = evaluateAlertNotifications(
            previous = null,
            current = snapshot("acc_default", "Codex", 82.0),
            settings = settings,
            dedupeMap = emptyMap(),
            texts = japaneseAlertNotificationTexts,
            nowMs = 1_780_000_100_000L,
        )
        assertEquals(1, defaultMid.notifications.size)
        assertTrue(defaultMid.notifications.single().body.contains("設定しきい値 75%"))
    }

    @Test
    fun supportsPartialOverrideReorderedThresholdsAndClearingToGlobal() {
        val partial = AppSettings(alertThreshold1 = 75, alertThreshold2 = 90)
            .withAccountAlertThresholds("acc1", AccountAlertThresholds(threshold1 = 60, threshold2 = null))
        assertEquals(60 to 90, partial.effectiveAlertThresholds("acc1"))

        val reversed = AppSettings(alertThreshold1 = 75, alertThreshold2 = 90, notifyThresholdAlerts = true)
            .withAccountAlertThresholds("acc1", AccountAlertThresholds(threshold1 = 85, threshold2 = 40))
        val res = evaluateAlertNotifications(
            previous = null,
            current = snapshot("acc1", "Claude", 45.0),
            settings = reversed,
            dedupeMap = emptyMap(),
            texts = japaneseAlertNotificationTexts,
            nowMs = 1_780_000_000_000L,
        )
        assertEquals(1, res.notifications.size)
        assertTrue(res.notifications.single().body.contains("40%"))

        val cleared = partial.withAccountAlertThresholds("acc1", null)
        assertFalse(cleared.accountAlertThresholds.containsKey("acc1"))
        assertEquals(75 to 90, cleared.effectiveAlertThresholds("acc1"))

        val clearedEmpty = partial.withAccountAlertThresholds("acc1", AccountAlertThresholds(null, null))
        assertTrue(clearedEmpty.accountAlertThresholds.isEmpty())
    }

    @Test
    fun crossingHighThresholdMarksLowThresholdNotifiedToPreventDelayedFiring() {
        val settings = AppSettings(
            alertThreshold1 = 75,
            alertThreshold2 = 90,
            notifyThresholdAlerts = true,
        )
        // Jumps straight to 92% -> fires only high alert (90%) and marks both t2 and t1.
        val first = evaluateAlertNotifications(
            previous = null,
            current = snapshot("acc1", "Claude", 92.0),
            settings = settings,
            dedupeMap = emptyMap(),
            texts = japaneseAlertNotificationTexts,
            nowMs = 1_780_000_000_000L,
        )
        assertEquals(1, first.notifications.size)
        assertTrue(first.notifications.single().body.contains("上限警告 90%"))
        assertTrue(first.updatedDedupeMap.keys.any { it.startsWith("t2:") })
        assertTrue(first.updatedDedupeMap.keys.any { it.startsWith("t1:") })

        // Subsequent refresh still at 92% must NOT fire delayed low alert (75%).
        val second = evaluateAlertNotifications(
            previous = null,
            current = snapshot("acc1", "Claude", 92.0),
            settings = settings,
            dedupeMap = first.updatedDedupeMap,
            texts = japaneseAlertNotificationTexts,
            nowMs = 1_780_000_060_000L,
        )
        assertTrue(second.notifications.isEmpty())

        // Even if usage dips slightly to 85% within the same window, low alert stays suppressed.
        val third = evaluateAlertNotifications(
            previous = null,
            current = snapshot("acc1", "Claude", 85.0),
            settings = settings,
            dedupeMap = second.updatedDedupeMap,
            texts = japaneseAlertNotificationTexts,
            nowMs = 1_780_000_120_000L,
        )
        assertTrue(third.notifications.isEmpty())
    }

    @Test
    fun roundsResetsAtMsToPreventDuplicateAlertsOnRelativeTimestampJitter() {
        val baseResetMs = 1_780_020_000_000L // exact 10-minute boundary
        val fiveHoursMs = 5L * 3600_000L

        assertEquals(
            normalizeResetBucketMs(baseResetMs - 450L, fiveHoursMs),
            normalizeResetBucketMs(baseResetMs + 850L, fiveHoursMs),
        )
        // Short window (< 1h) rounds to 1-minute buckets
        assertEquals(
            normalizeResetBucketMs(1_780_020_060_000L - 300L, 15L * 60_000L),
            normalizeResetBucketMs(1_780_020_060_000L + 400L, 15L * 60_000L),
        )

        fun codexSnapshot(usedPct: Double, resetsAtMs: Long) = ProviderSnapshot(
            accountId = "codex1",
            providerId = "codex",
            displayName = "Codex",
            fetchedAtMs = baseResetMs - 2L * 3600_000L,
            lines = listOf(
                MetricLine.Progress(
                    label = "Session (5h)",
                    used = usedPct,
                    limit = 100.0,
                    resetsAtMs = resetsAtMs,
                    periodDurationMs = fiveHoursMs,
                    primaryOrder = 1,
                ),
            ),
        )

        val settings = AppSettings(
            alertThreshold1 = 75,
            alertThreshold2 = 90,
            notifyThresholdAlerts = true,
            notifyPaceAlerts = true,
            notifyResetAlerts = true,
        )
        val nowMs = baseResetMs - 4L * 3600_000L // 1h elapsed in 5h window, 80% used -> BEHIND pace too

        val first = evaluateAlertNotifications(
            previous = null,
            current = codexSnapshot(80.0, baseResetMs - 350L),
            settings = settings,
            dedupeMap = emptyMap(),
            texts = japaneseAlertNotificationTexts,
            nowMs = nowMs,
        )
        assertEquals(2, first.notifications.size) // 75% threshold + pace alert

        // Next refresh has millisecond/second jitter in relative resetsAtMs -> must NOT duplicate alerts
        val jittered = evaluateAlertNotifications(
            previous = codexSnapshot(80.0, baseResetMs - 350L),
            current = codexSnapshot(82.0, baseResetMs + 1_250L),
            settings = settings,
            dedupeMap = first.updatedDedupeMap,
            texts = japaneseAlertNotificationTexts,
            nowMs = nowMs + 120_000L,
        )
        assertTrue(jittered.notifications.isEmpty())

        // Genuine next window (+5h) fires reset alert once and allows alerts in the new window
        val newWindowReset = baseResetMs + fiveHoursMs
        val resetFirst = evaluateAlertNotifications(
            previous = codexSnapshot(82.0, baseResetMs + 1_250L),
            current = codexSnapshot(2.0, newWindowReset - 400L),
            settings = settings,
            dedupeMap = jittered.updatedDedupeMap,
            texts = japaneseAlertNotificationTexts,
            nowMs = baseResetMs + 60_000L,
        )
        assertEquals(1, resetFirst.notifications.size)
        assertTrue(resetFirst.notifications.single().title.contains("リセット完了"))

        val resetJittered = evaluateAlertNotifications(
            previous = codexSnapshot(82.0, baseResetMs + 1_250L),
            current = codexSnapshot(3.0, newWindowReset + 700L),
            settings = settings,
            dedupeMap = resetFirst.updatedDedupeMap,
            texts = japaneseAlertNotificationTexts,
            nowMs = baseResetMs + 180_000L,
        )
        assertTrue(resetJittered.notifications.isEmpty())
    }
}
