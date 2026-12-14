package com.opentokenusage.android

import com.opentokenusage.android.util.PersistentNotificationAction
import com.opentokenusage.android.util.PersistentNotificationState
import org.junit.Assert.assertEquals
import org.junit.Test

class PersistentNotificationStateTest {
    @Test
    fun cancelsOnlyOnceWhileDisabled() {
        val state = PersistentNotificationState()
        assertEquals(PersistentNotificationAction.CANCEL, state.decide(enabled = false, hasRows = false, signature = null))
        assertEquals(PersistentNotificationAction.NONE, state.decide(enabled = false, hasRows = false, signature = null))
        assertEquals(PersistentNotificationAction.NONE, state.decide(enabled = false, hasRows = false, signature = null))
    }

    @Test
    fun cancelsOnlyOnceWhenEnabledWithoutRows() {
        val state = PersistentNotificationState()
        assertEquals(PersistentNotificationAction.CANCEL, state.decide(enabled = true, hasRows = false, signature = "sig"))
        assertEquals(PersistentNotificationAction.NONE, state.decide(enabled = true, hasRows = false, signature = "sig"))
    }

    @Test
    fun postsNewSignatureAndSkipsUnchangedContent() {
        val state = PersistentNotificationState()
        assertEquals(PersistentNotificationAction.POST, state.decide(enabled = true, hasRows = true, signature = "sig-1"))
        assertEquals(PersistentNotificationAction.NONE, state.decide(enabled = true, hasRows = true, signature = "sig-1"))
    }

    @Test
    fun postsAgainWhenSignatureChanges() {
        val state = PersistentNotificationState()
        assertEquals(PersistentNotificationAction.POST, state.decide(enabled = true, hasRows = true, signature = "sig-1"))
        assertEquals(PersistentNotificationAction.POST, state.decide(enabled = true, hasRows = true, signature = "sig-2"))
        assertEquals(PersistentNotificationAction.NONE, state.decide(enabled = true, hasRows = true, signature = "sig-2"))
    }

    @Test
    fun cancelsOnceAfterPostAndRepostsWhenEnabledAgain() {
        val state = PersistentNotificationState()
        assertEquals(PersistentNotificationAction.POST, state.decide(enabled = true, hasRows = true, signature = "sig-1"))
        assertEquals(PersistentNotificationAction.CANCEL, state.decide(enabled = false, hasRows = false, signature = null))
        assertEquals(PersistentNotificationAction.NONE, state.decide(enabled = false, hasRows = false, signature = null))
        assertEquals(PersistentNotificationAction.POST, state.decide(enabled = true, hasRows = true, signature = "sig-1"))
        assertEquals(PersistentNotificationAction.CANCEL, state.decide(enabled = false, hasRows = false, signature = null))
        assertEquals(PersistentNotificationAction.NONE, state.decide(enabled = false, hasRows = false, signature = null))
    }
}
