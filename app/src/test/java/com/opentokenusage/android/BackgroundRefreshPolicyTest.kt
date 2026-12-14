package com.opentokenusage.android

import com.opentokenusage.android.domain.logic.BackgroundRefreshPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundRefreshPolicyTest {
    private val now = 10_000_000L

    @Test
    fun skipsPowerSaveRefreshWithinMinimumGap() {
        assertTrue(BackgroundRefreshPolicy.shouldSkipForPowerSave(true, now - 60_000L, now))
        assertTrue(
            BackgroundRefreshPolicy.shouldSkipForPowerSave(
                true,
                now - BackgroundRefreshPolicy.POWER_SAVE_MIN_GAP_MS + 1L,
                now,
            ),
        )
    }

    @Test
    fun allowsPowerSaveRefreshAfterMinimumGap() {
        assertFalse(
            BackgroundRefreshPolicy.shouldSkipForPowerSave(
                true,
                now - BackgroundRefreshPolicy.POWER_SAVE_MIN_GAP_MS - 1L,
                now,
            ),
        )
    }

    @Test
    fun doesNotSkipWithoutLastSync() {
        assertFalse(BackgroundRefreshPolicy.shouldSkipForPowerSave(true, null, now))
    }

    @Test
    fun doesNotSkipWhenPowerSaveIsOff() {
        assertFalse(BackgroundRefreshPolicy.shouldSkipForPowerSave(false, now - 60_000L, now))
        assertFalse(BackgroundRefreshPolicy.shouldSkipForPowerSave(false, null, now))
    }

    @Test
    fun doesNotSkipAtExactlyMinimumGap() {
        assertFalse(
            BackgroundRefreshPolicy.shouldSkipForPowerSave(
                true,
                now - BackgroundRefreshPolicy.POWER_SAVE_MIN_GAP_MS,
                now,
            ),
        )
    }

    @Test
    fun fetchesServiceStatusForManualOrFailedProbesOnly() {
        assertTrue(BackgroundRefreshPolicy.shouldFetchServiceStatusInBackground(isManual = true, probeFailed = false))
        assertTrue(BackgroundRefreshPolicy.shouldFetchServiceStatusInBackground(isManual = false, probeFailed = true))
        assertTrue(BackgroundRefreshPolicy.shouldFetchServiceStatusInBackground(isManual = true, probeFailed = true))
        assertFalse(BackgroundRefreshPolicy.shouldFetchServiceStatusInBackground(isManual = false, probeFailed = false))
    }
}
