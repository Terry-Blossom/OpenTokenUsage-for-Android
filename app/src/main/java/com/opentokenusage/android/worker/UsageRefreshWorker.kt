package com.opentokenusage.android.worker

import android.content.Context
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.opentokenusage.android.OpenTokenUsageApp
import com.opentokenusage.android.domain.logic.BackgroundRefreshPolicy
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.RefreshIntervalOption
import com.opentokenusage.android.util.NetworkStatus
import java.util.concurrent.TimeUnit

internal enum class ScheduledRefreshMode { MANUAL, SMART_DUE, ALL_ENABLED }

internal fun scheduledRefreshMode(
    isManual: Boolean,
    refreshInterval: RefreshIntervalOption,
): ScheduledRefreshMode = when {
    isManual -> ScheduledRefreshMode.MANUAL
    refreshInterval == RefreshIntervalOption.SMART -> ScheduledRefreshMode.SMART_DUE
    else -> ScheduledRefreshMode.ALL_ENABLED
}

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
        val isManual = inputData.getBoolean(KEY_MANUAL_REFRESH, false)
        val mode = scheduledRefreshMode(isManual, repo.settings.value.refreshInterval)
        if (!isManual) {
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
        }
        return completeScheduledRefresh {
            when (mode) {
                ScheduledRefreshMode.MANUAL -> repo.refreshAll(isManual = true)
                ScheduledRefreshMode.SMART_DUE -> repo.refreshDueSmartAccounts()
                ScheduledRefreshMode.ALL_ENABLED -> repo.refreshAll(isManual = false)
            }
        }
    }

    companion object {
        /** Input flag for one-off user-triggered refreshes (for example the notification action). */
        const val KEY_MANUAL_REFRESH = "manual_refresh"
    }
}

/** A scheduled refresh always completes successfully: WorkManager must not retry it. */
internal suspend fun completeScheduledRefresh(refresh: suspend () -> Boolean): ListenableWorker.Result {
    refresh()
    return ListenableWorker.Result.success()
}

object UsageRefreshScheduler {
    private const val WORK_NAME = "open_token_usage_periodic_sync"
    internal const val MANUAL_WORK_NAME = "open_token_usage_manual_refresh"

    /** Wi-Fi-only option maps to WorkManager's unmetered constraint, otherwise any connection. */
    internal fun requiredNetworkType(wifiOnlyRefresh: Boolean): NetworkType =
        if (wifiOnlyRefresh) NetworkType.UNMETERED else NetworkType.CONNECTED

    /**
     * One-off expedited refresh for user-triggered actions. WorkManager falls back to a normal
     * (non-expedited) job when the expedited quota is exhausted or on older Android versions.
     * The worker always reports success, so no backoff/retry criteria are configured.
     */
    internal fun manualRefreshInputData() =
        workDataOf(UsageRefreshWorker.KEY_MANUAL_REFRESH to true)

    internal fun manualRefreshRequest(): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<UsageRefreshWorker>()
            .setInputData(manualRefreshInputData())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()

    fun enqueueManualRefresh(context: Context) {
        val wm = WorkManager.getInstance(context.applicationContext)
        wm.enqueueUniqueWork(MANUAL_WORK_NAME, ExistingWorkPolicy.KEEP, manualRefreshRequest())
    }

    fun syncSchedule(context: Context, settings: AppSettings, hasAccounts: Boolean) {
        val wm = WorkManager.getInstance(context.applicationContext)
        val intervalMinutes = when (settings.refreshInterval) {
            RefreshIntervalOption.MANUAL -> null
            // SMART uses the same 15-minute background ceiling; the worker checks per-account due times.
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
            .build()

        wm.enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}
