package com.opentokenusage.android

import com.opentokenusage.android.util.NotificationRefreshReceiver
import com.opentokenusage.android.util.handleNotificationRefreshAction
import com.opentokenusage.android.util.isRefreshNowAction
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// The refresh action label now comes from R.string.notification_action_refresh_now
// ("今すぐ更新" in values-ja); LocalizationResourcesTest verifies the Japanese wording.
class NotificationRefreshActionTest {
    @Test
    fun matchesOnlyRefreshNowAction() {
        assertTrue(isRefreshNowAction(NotificationRefreshReceiver.ACTION_REFRESH_NOW))
        assertFalse(isRefreshNowAction(null))
        assertFalse(isRefreshNowAction(""))
        assertFalse(isRefreshNowAction("com.opentokenusage.android.action.OTHER"))
    }

    @Test
    fun triggersRefreshOnlyForRefreshNowAction() = runTest {
        var count = 0

        assertFalse(handleNotificationRefreshAction(null) { count++ })
        assertFalse(handleNotificationRefreshAction("other.action") { count++ })
        assertEquals(0, count)

        assertTrue(handleNotificationRefreshAction(NotificationRefreshReceiver.ACTION_REFRESH_NOW) { count++ })
        assertEquals(1, count)
    }
}
