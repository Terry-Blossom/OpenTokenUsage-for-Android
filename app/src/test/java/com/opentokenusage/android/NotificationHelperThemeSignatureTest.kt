package com.opentokenusage.android

import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.util.NotificationPendingIntentKind
import com.opentokenusage.android.util.notificationPendingIntentRequestCode
import com.opentokenusage.android.util.persistentNotificationSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NotificationHelperThemeSignatureTest {
    @Test
    fun persistentNotificationSignatureChangesWithThemeColors() {
        val dark = persistentNotificationSignature(
            preview = "Claude 40%",
            updatedAt = "更新 12:34",
            displayMode = UsageDisplayMode.USED,
            baseTextColor = 0xFFFFFFFF.toInt(),
            darkStripBackground = true,
        )
        val light = persistentNotificationSignature(
            preview = "Claude 40%",
            updatedAt = "更新 12:34",
            displayMode = UsageDisplayMode.USED,
            baseTextColor = 0xFF000000.toInt(),
            darkStripBackground = false,
        )
        val darkAgain = persistentNotificationSignature(
            preview = "Claude 40%",
            updatedAt = "更新 12:34",
            displayMode = UsageDisplayMode.USED,
            baseTextColor = 0xFFFFFFFF.toInt(),
            darkStripBackground = true,
        )

        assertNotEquals(dark, light)
        assertEquals(dark, darkAgain)
        assertNotEquals(
            persistentNotificationSignature("p", "u", UsageDisplayMode.LEFT, 0xFF123456.toInt(), false),
            persistentNotificationSignature("p", "u", UsageDisplayMode.LEFT, 0xFF123456.toInt(), true),
        )
        assertNotEquals(
            persistentNotificationSignature("p", "u", UsageDisplayMode.USED, 0xFF123456.toInt(), false),
            persistentNotificationSignature("p", "u", UsageDisplayMode.LEFT, 0xFF123456.toInt(), false),
        )
    }

    @Test
    fun pendingIntentRequestCodesNeverCollideAcrossKinds() {
        val ids = listOf(0, 1, 1201, 1202, -1, Int.MIN_VALUE, "account-1".hashCode())
        for (id in ids) {
            val codes = NotificationPendingIntentKind.values()
                .map { notificationPendingIntentRequestCode(it, id) }
            assertEquals(NotificationPendingIntentKind.values().size, codes.toSet().size)
            assertEquals(
                codes,
                NotificationPendingIntentKind.values().map { notificationPendingIntentRequestCode(it, id) },
            )
        }
        assertEquals(
            notificationPendingIntentRequestCode(NotificationPendingIntentKind.OPEN_APP, 1201),
            notificationPendingIntentRequestCode(NotificationPendingIntentKind.OPEN_APP, 1201),
        )
        assertNotEquals(
            notificationPendingIntentRequestCode(NotificationPendingIntentKind.OPEN_APP, 1201),
            notificationPendingIntentRequestCode(NotificationPendingIntentKind.EDIT_CREDENTIALS, 1201),
        )
        assertNotEquals(
            notificationPendingIntentRequestCode(NotificationPendingIntentKind.OPEN_APP, 1201),
            1201,
        )
        assertNotEquals(
            notificationPendingIntentRequestCode(NotificationPendingIntentKind.REFRESH_NOW, 0),
            1202,
        )
    }
}
