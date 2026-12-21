package com.opentokenusage.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #22: external ACTION_VIEW deep links must ignore EXTRA_EDIT_ACCOUNT_ID. */
class MainActivityIntentDefenseTest {
    @Test
    fun externalViewIntentsDoNotHonorEditAccountExtra() {
        assertFalse(shouldHonorEditAccountExtra("android.intent.action.VIEW"))
    }

    @Test
    fun internalLauncherAndNotificationIntentsKeepHonoringEditAccountExtra() {
        assertTrue(shouldHonorEditAccountExtra(null))
        assertTrue(shouldHonorEditAccountExtra("android.intent.action.MAIN"))
    }
}
