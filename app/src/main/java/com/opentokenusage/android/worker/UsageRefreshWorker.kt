package com.opentokenusage.android.worker

import android.content.Context
import android.os.PowerManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.opentokenusage.android.OpenTokenUsageApp
import com.opentokenusage.android.domain.logic.BackgroundRefreshPolicy
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.RefreshIntervalOption
import com.opentokenusage.android.util.NetworkStatus
import java.util.concurrent.TimeUnit

class UsageRefreshWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? OpenTokenUsageApp ?: return Result.failure()
        val repo = app.container.repository
        repo.initialize()
        if (repo.accounts.value.none { it.enabled }) {
            repo.updateWidgets()
            return Result.success()
        }
        if (repo.settings.value.wifiOnlyRefresh && !NetworkStatus.isUnmetered(applicationContext)) {
            // Wi-Fi-only option: re-checked here as well so a settings change right after
            // WorkManager scheduled the request cannot leak a metered-network refresh.
            return Result.success()
        }
        val powerManager = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (
            BackgroundRefreshPolicy.shouldSkipForPowerSave(
                isPowerSaveMode = powerManager?.isPowerSaveMode == true,
                lastSyncMs = repo.lastSyncMs.value,
                nowMs = System.currentTimeMillis(),
            )
        ) {
            return Result.success()
        }
        return completeScheduledRefresh { repo.refreshAll(isManual = false) }
    }
}

/** A scheduled refresh always completes successfully: WorkManager must not retry it. */
internal suspend fun completeScheduledRefresh(refresh: suspend () -> Boolean): ListenableWorker.Result {
    refresh()
    return ListenableWorker.Result.success()
}

object UsageRefreshScheduler {
    private const val WORK_NAME = "open_token_usage_periodic_sync"

    /** Wi-Fi-only option maps to WorkManager's unmetered constraint, otherwise any connection. */
    internal fun requiredNetworkType(wifiOnlyRefresh: Boolean): NetworkType =
        if (wifiOnlyRefresh) NetworkType.UNMETERED else NetworkType.CONNECTED

    fun syncSchedule(context: Context, settings: AppSettings, hasAccounts: Boolean) {
        val wm = WorkManager.getInstance(context.applicationContext)
        val intervalMinutes = when (settings.refreshInterval) {
            RefreshIntervalOption.MANUAL -> null
            RefreshIntervalOption.MIN_5, RefreshIntervalOption.MIN_15, RefreshIntervalOption.SMART -> 15L
            RefreshIntervalOption.MIN_30 -> 30L
            RefreshIntervalOption.HOUR_1 -> 60L
        }
        if (!hasAccounts || intervalMinutes == null) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(requiredNetworkType(settings.wifiOnlyRefresh))
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<UsageRefreshWorker>(intervalMinutes, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()

        wm.enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}
