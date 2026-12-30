package com.opentokenusage.android.domain.model

import androidx.annotation.StringRes
import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderStrings
import kotlinx.serialization.Serializable

@Serializable
enum class RefreshIntervalOption(
    val minutes: Int?,
    val labelJa: String,
    @StringRes val labelResId: Int,
) {
    MANUAL(null, ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_refresh_manual), R.string.settings_option_refresh_manual),
    MIN_5(5, ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_refresh_5min), R.string.settings_option_refresh_5min),
    MIN_15(15, ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_refresh_15min), R.string.settings_option_refresh_15min),
    MIN_30(30, ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_refresh_30min), R.string.settings_option_refresh_30min),
    HOUR_1(60, ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_refresh_60min), R.string.settings_option_refresh_60min),
    SMART(15, ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_refresh_smart), R.string.settings_option_refresh_smart),
}

@Serializable
enum class UsageDisplayMode(val labelJa: String, @StringRes val labelResId: Int) {
    LEFT(ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_display_left), R.string.settings_option_display_left),
    USED(ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_display_used), R.string.settings_option_display_used),
}

@Serializable
enum class ResetTimerMode(val labelJa: String, @StringRes val labelResId: Int) {
    RELATIVE(ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_reset_timer_relative), R.string.settings_option_reset_timer_relative),
    ABSOLUTE(ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_reset_timer_absolute), R.string.settings_option_reset_timer_absolute),
}

@Serializable
enum class AppThemeMode(val labelJa: String, @StringRes val labelResId: Int) {
    OLED_DARK(ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_theme_oled_dark), R.string.settings_option_theme_oled_dark),
    LIGHT(ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_theme_light), R.string.settings_option_theme_light),
    SYSTEM(ProviderStrings.JAPANESE_FALLBACK.get(R.string.settings_option_theme_system), R.string.settings_option_theme_system),
}

@Serializable
data class AccountAlertThresholds(
    val threshold1: Int? = null,
    val threshold2: Int? = null,
) {
    fun isEmpty(): Boolean = threshold1 == null && threshold2 == null
}

@Serializable
data class AppSettings(
    val refreshInterval: RefreshIntervalOption = RefreshIntervalOption.MIN_15,
    val displayMode: UsageDisplayMode = UsageDisplayMode.LEFT,
    val workdaysOnlyWeeklyPace: Boolean = false,
    val resetTimerMode: ResetTimerMode = ResetTimerMode.RELATIVE,
    val clock24h: Boolean = true,
    val themeMode: AppThemeMode = AppThemeMode.OLED_DARK,
    val displayCurrency: String = "USD",
    val manualUsdRate: Double? = null,
    val alertThreshold1: Int = 75,
    val alertThreshold2: Int = 90,
    val accountAlertThresholds: Map<String, AccountAlertThresholds> = emptyMap(),
    val notifyThresholdAlerts: Boolean = true,
    val notifyPaceAlerts: Boolean = false,
    val notifyResetAlerts: Boolean = false,
    val notifyResetExpiryAlerts: Boolean = true,
    val persistentNotificationEnabled: Boolean = false,
    val showMonthlyUsage: Boolean = false,
    val showPaceMarkers: Boolean = true,
    val overviewMaxLines: Int = 4,
    val autoCheckAppUpdates: Boolean = true,
    val wifiOnlyRefresh: Boolean = false,
    val pinnedAccountIds: List<String> = emptyList(),
) {
    fun pinnedSnapshots(snapshots: List<ProviderSnapshot>): List<ProviderSnapshot> {
        if (pinnedAccountIds.isEmpty()) return emptyList()
        val pinnedSet = pinnedAccountIds.toSet()
        return snapshots.filter { it.accountId in pinnedSet }.take(MAX_PINNED_ACCOUNTS)
    }

    fun effectiveAlertThresholds(accountId: String): Pair<Int, Int> {
        val override = accountAlertThresholds[accountId]
        val t1 = (override?.threshold1 ?: alertThreshold1).coerceIn(1, 99)
        val t2 = (override?.threshold2 ?: alertThreshold2).coerceIn(1, 99)
        return t1 to t2
    }

    fun withAccountAlertThresholds(
        accountId: String,
        thresholds: AccountAlertThresholds?,
    ): AppSettings {
        val updated = accountAlertThresholds.toMutableMap()
        if (thresholds == null || thresholds.isEmpty()) {
            updated.remove(accountId)
        } else {
            updated[accountId] = AccountAlertThresholds(
                threshold1 = thresholds.threshold1?.coerceIn(1, 99),
                threshold2 = thresholds.threshold2?.coerceIn(1, 99),
            )
        }
        return copy(accountAlertThresholds = updated)
    }

    companion object {
        const val MAX_PINNED_ACCOUNTS = 4
    }
}
