package com.opentokenusage.android

import androidx.work.ListenableWorker
import com.opentokenusage.android.worker.completeScheduledRefresh
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledRefreshResultTest {
    @Test
    fun scheduledRefreshIsSuccessWhenProbeSucceeds() = runTest {
        val result = completeScheduledRefresh { true }
        assertTrue(result is ListenableWorker.Result.Success)
        assertEquals(ListenableWorker.Result.success(), result)
    }

    @Test
    fun scheduledRefreshIsSuccessWhenProbeFails() = runTest {
        val result = completeScheduledRefresh { false }
        assertTrue(result is ListenableWorker.Result.Success)
        assertEquals(ListenableWorker.Result.success(), result)
    }
}
