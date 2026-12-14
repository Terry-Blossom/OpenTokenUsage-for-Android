package com.opentokenusage.android

import androidx.work.NetworkType
import com.opentokenusage.android.domain.logic.BackgroundRefreshPolicy
import com.opentokenusage.android.worker.UsageRefreshScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wi-Fi-only refresh option: which networks skip automatic work and which WorkManager
 * constraint the scheduler applies.
 */
class NetworkRefreshPolicyTest {

    @Test
    fun skipsOnlyWhenWifiOnlyIsOnAndTheConnectionIsMetered() {
        assertTrue(BackgroundRefreshPolicy.shouldSkipForNetwork(wifiOnlyRefresh = true, isUnmetered = false))
        assertFalse(BackgroundRefreshPolicy.shouldSkipForNetwork(wifiOnlyRefresh = true, isUnmetered = true))
        assertFalse(BackgroundRefreshPolicy.shouldSkipForNetwork(wifiOnlyRefresh = false, isUnmetered = false))
        assertFalse(BackgroundRefreshPolicy.shouldSkipForNetwork(wifiOnlyRefresh = false, isUnmetered = true))
    }

    @Test
    fun schedulerRequiresAnyConnectionWhenWifiOnlyIsOff() {
        assertEquals(NetworkType.CONNECTED, UsageRefreshScheduler.requiredNetworkType(wifiOnlyRefresh = false))
    }

    @Test
    fun schedulerRequiresUnmeteredConnectionWhenWifiOnlyIsOn() {
        assertEquals(NetworkType.UNMETERED, UsageRefreshScheduler.requiredNetworkType(wifiOnlyRefresh = true))
    }
}
