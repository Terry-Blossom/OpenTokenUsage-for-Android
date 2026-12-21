package com.opentokenusage.android.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.opentokenusage.android.worker.UsageRefreshScheduler

internal fun isRefreshNowAction(action: String?): Boolean =
    action == NotificationRefreshReceiver.ACTION_REFRESH_NOW

internal fun handleNotificationRefreshAction(
    action: String?,
    enqueueRefresh: () -> Unit,
): Boolean {
    if (!isRefreshNowAction(action)) return false
    enqueueRefresh()
    return true
}

class NotificationRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        handleNotificationRefreshAction(intent?.action) {
            // Enqueueing the expedited worker returns immediately; the refresh itself must not
            // run inside the broadcast callback (goAsync() has a ~10s ANR/ANR-like limit).
            UsageRefreshScheduler.enqueueManualRefresh(context)
        }
    }

    companion object {
        const val ACTION_REFRESH_NOW = "com.opentokenusage.android.action.REFRESH_USAGE_NOW"

        fun createRefreshIntent(context: Context): Intent =
            Intent(context, NotificationRefreshReceiver::class.java).apply {
                action = ACTION_REFRESH_NOW
            }
    }
}
