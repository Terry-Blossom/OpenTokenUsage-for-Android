package com.opentokenusage.android

import androidx.work.OutOfQuotaPolicy
import com.opentokenusage.android.domain.model.RefreshIntervalOption
import com.opentokenusage.android.worker.ScheduledRefreshMode
import com.opentokenusage.android.worker.UsageRefreshScheduler
import com.opentokenusage.android.worker.UsageRefreshWorker
import com.opentokenusage.android.worker.scheduledRefreshMode
import com.opentokenusage.android.worker.completeScheduledRefresh
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshWorkerPolicyTest {
    @Test
    fun manualRefreshIgnoresSmartIntervalAndForcesAllAccounts() {
        assertEquals(ScheduledRefreshMode.MANUAL, scheduledRefreshMode(true, RefreshIntervalOption.SMART))
        assertEquals(ScheduledRefreshMode.MANUAL, scheduledRefreshMode(true, RefreshIntervalOption.MANUAL))
        assertEquals(ScheduledRefreshMode.MANUAL, scheduledRefreshMode(true, RefreshIntervalOption.MIN_15))
    }

    @Test
    fun automaticSmartRefreshUsesPerAccountDueCheck() {
        assertEquals(ScheduledRefreshMode.SMART_DUE, scheduledRefreshMode(false, RefreshIntervalOption.SMART))
        assertEquals(ScheduledRefreshMode.ALL_ENABLED, scheduledRefreshMode(false, RefreshIntervalOption.MIN_5))
        assertEquals(ScheduledRefreshMode.ALL_ENABLED, scheduledRefreshMode(false, RefreshIntervalOption.MIN_15))
        assertEquals(ScheduledRefreshMode.ALL_ENABLED, scheduledRefreshMode(false, RefreshIntervalOption.MIN_30))
        assertEquals(ScheduledRefreshMode.ALL_ENABLED, scheduledRefreshMode(false, RefreshIntervalOption.HOUR_1))
    }

    @Test
    fun manualRefreshRequestCarriesManualFlagAndExpeditedFallbackPolicy() {
        val inputData = UsageRefreshScheduler.manualRefreshInputData()
        assertTrue(inputData.getBoolean(UsageRefreshWorker.KEY_MANUAL_REFRESH, false))
        assertFalse(inputData.getBoolean("missing", false))

        val request = UsageRefreshScheduler.manualRefreshRequest()
        assertTrue(request.workSpec.expedited)
        assertEquals(
            OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST,
            request.workSpec.outOfQuotaPolicy,
        )
    }

    @Test
    fun completeScheduledRefreshInvokesRefreshAndReturnsSuccess() = runTest {
        var invocations = 0
        val result = completeScheduledRefresh {
            invocations++
            false
        }
        assertEquals(1, invocations)
        assertEquals(androidx.work.ListenableWorker.Result.success(), result)
    }
}
