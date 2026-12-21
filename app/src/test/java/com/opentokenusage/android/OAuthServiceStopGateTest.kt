package com.opentokenusage.android

import com.opentokenusage.android.data.auth.AntigravityOAuthServiceStopGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthServiceStopGateTest {
    @Test
    fun normalStartKeepsServiceRunningAfterForegroundPromotion() {
        val gate = AntigravityOAuthServiceStopGate()
        gate.onStartRequested()
        assertFalse(gate.shouldStopAfterForeground(isStopAction = false))
    }

    @Test
    fun stopRequestedBeforeStartCommandStopsRightAfterForegroundPromotion() {
        val gate = AntigravityOAuthServiceStopGate()
        gate.onStartRequested()
        gate.requestStop()
        assertTrue(gate.shouldStopAfterForeground(isStopAction = false))
    }

    @Test
    fun stopActionStopsEvenWhenNoPriorStopWasRequested() {
        val gate = AntigravityOAuthServiceStopGate()
        gate.onStartRequested()
        assertTrue(gate.shouldStopAfterForeground(isStopAction = true))
    }

    @Test
    fun nextLoginStartClearsPreviousStopRequest() {
        val gate = AntigravityOAuthServiceStopGate()
        gate.onStartRequested()
        gate.requestStop()
        assertTrue(gate.shouldStopAfterForeground(isStopAction = false))

        gate.onStartRequested()
        assertFalse(gate.shouldStopAfterForeground(isStopAction = false))
    }
}
