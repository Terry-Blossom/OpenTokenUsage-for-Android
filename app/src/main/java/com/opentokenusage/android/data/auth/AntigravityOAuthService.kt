package com.opentokenusage.android.data.auth

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.opentokenusage.android.MainActivity
import com.opentokenusage.android.R
import com.opentokenusage.android.util.NotificationHelper
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tracks start/stop requests for [AntigravityOAuthService] across the startForegroundService()
 * to onStartCommand() handoff, where a stop request can arrive before foreground promotion.
 */
internal class AntigravityOAuthServiceStopGate {
    private val stopRequested = AtomicBoolean(false)

    fun onStartRequested() {
        stopRequested.set(false)
    }

    fun requestStop() {
        stopRequested.set(true)
    }

    /** True when this start command should stop the service right after foreground promotion. */
    fun shouldStopAfterForeground(isStopAction: Boolean): Boolean {
        if (isStopAction) stopRequested.set(true)
        return stopRequested.get()
    }
}

/**
 * Short-lived foreground service active only while waiting for the Google OAuth browser redirect,
 * preventing Android 14+ Cached App Freezer from suspending the local callback socket mid-login.
 */
class AntigravityOAuthService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A startForegroundService() immediately followed by stopService()/ACTION_STOP still
        // requires startForeground() to be called; promote first, then honor the stop request.
        promoteToForeground()
        if (stopGate.shouldStopAfterForeground(isStopAction = intent?.action == ACTION_STOP)) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun promoteToForeground() {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            this.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(this, NotificationHelper.CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_usage)
            .setContentTitle(getString(R.string.oauth_service_notification_title))
            .setContentText(getString(R.string.oauth_service_notification_text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pendingIntent)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    companion object {
        private const val NOTIFICATION_ID = 1202
        private const val ACTION_STOP = "com.opentokenusage.android.action.STOP_ANTIGRAVITY_OAUTH"
        private val stopGate = AntigravityOAuthServiceStopGate()

        fun start(context: Context) {
            val appCtx = context.applicationContext
            stopGate.onStartRequested()
            runCatching {
                ContextCompat.startForegroundService(appCtx, Intent(appCtx, AntigravityOAuthService::class.java))
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            stopGate.requestStop()
            runCatching {
                appCtx.stopService(Intent(appCtx, AntigravityOAuthService::class.java))
            }
        }
    }
}
