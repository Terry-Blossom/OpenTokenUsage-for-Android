package com.opentokenusage.android.domain.logic

/**
 * Pure decisions for scheduled background refreshes: battery-saver throttling and
 * when a provider status page is worth a network fetch outside manual refreshes.
 */
object BackgroundRefreshPolicy {
    const val POWER_SAVE_MIN_GAP_MS = 30L * 60_000L

    fun shouldSkipForPowerSave(isPowerSaveMode: Boolean, lastSyncMs: Long?, nowMs: Long): Boolean =
        isPowerSaveMode && lastSyncMs != null && nowMs - lastSyncMs < POWER_SAVE_MIN_GAP_MS

    fun shouldFetchServiceStatusInBackground(isManual: Boolean, probeFailed: Boolean): Boolean =
        isManual || probeFailed

    /**
     * Automatic refreshes (foreground interval, scheduled worker, startup update check)
     * are skipped on metered connections when the Wi-Fi-only option is on. Manual
     * refreshes are never skipped.
     */
    fun shouldSkipForNetwork(wifiOnlyRefresh: Boolean, isUnmetered: Boolean): Boolean =
        wifiOnlyRefresh && !isUnmetered
}
