package com.opentokenusage.android

import com.opentokenusage.android.domain.logic.UpdateCheckPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Startup update-check cadence: at most one GitHub query per 24 hours, and the overview
 * banner stays hidden for a version the user already dismissed.
 */
class UpdateCheckPolicyTest {
    private val hourMs = 60L * 60L * 1000L
    private val intervalMs = UpdateCheckPolicy.CHECK_INTERVAL_MS
    private val now = 1_800_000_000_000L

    @Test
    fun doesNotCheckWhenAutoCheckIsDisabled() {
        assertFalse(UpdateCheckPolicy.shouldAutoCheck(enabled = false, lastCheckedAtMs = 0L, nowMs = now))
        assertFalse(
            UpdateCheckPolicy.shouldAutoCheck(
                enabled = false,
                lastCheckedAtMs = now - intervalMs * 3L,
                nowMs = now,
            ),
        )
    }

    @Test
    fun checksWhenNeverCheckedBefore() {
        assertTrue(UpdateCheckPolicy.shouldAutoCheck(enabled = true, lastCheckedAtMs = 0L, nowMs = now))
        assertTrue(UpdateCheckPolicy.shouldAutoCheck(enabled = true, lastCheckedAtMs = -1L, nowMs = now))
    }

    @Test
    fun doesNotCheckWithinTwentyFourHours() {
        assertFalse(UpdateCheckPolicy.shouldAutoCheck(enabled = true, lastCheckedAtMs = now - hourMs, nowMs = now))
        assertFalse(
            UpdateCheckPolicy.shouldAutoCheck(
                enabled = true,
                lastCheckedAtMs = now - intervalMs + 1L,
                nowMs = now,
            ),
        )
    }

    @Test
    fun checksAtOrAfterTwentyFourHours() {
        assertTrue(
            UpdateCheckPolicy.shouldAutoCheck(
                enabled = true,
                lastCheckedAtMs = now - intervalMs,
                nowMs = now,
            ),
        )
        assertTrue(
            UpdateCheckPolicy.shouldAutoCheck(
                enabled = true,
                lastCheckedAtMs = now - intervalMs * 2L,
                nowMs = now,
            ),
        )
    }

    @Test
    fun checksAgainWhenTheClockRolledBack() {
        assertTrue(
            UpdateCheckPolicy.shouldAutoCheck(
                enabled = true,
                lastCheckedAtMs = now + hourMs,
                nowMs = now,
            ),
        )
    }

    @Test
    fun intervalIsTwentyFourHours() {
        assertTrue(intervalMs == 24L * 60L * 60L * 1000L)
    }

    @Test
    fun bannerIsHiddenWithoutAnAvailableVersion() {
        assertFalse(UpdateCheckPolicy.shouldShowBanner(null, null))
        assertFalse(UpdateCheckPolicy.shouldShowBanner("", null))
        assertFalse(UpdateCheckPolicy.shouldShowBanner("   ", "0.3.5"))
    }

    @Test
    fun bannerIsHiddenForTheDismissedVersion() {
        assertFalse(UpdateCheckPolicy.shouldShowBanner("0.3.6", "0.3.6"))
    }

    @Test
    fun bannerIsShownForADifferentOrNewerVersion() {
        assertTrue(UpdateCheckPolicy.shouldShowBanner("0.3.6", null))
        assertTrue(UpdateCheckPolicy.shouldShowBanner("0.3.6", "0.3.5"))
        assertTrue(UpdateCheckPolicy.shouldShowBanner("0.4.0", "0.3.6"))
    }
}
