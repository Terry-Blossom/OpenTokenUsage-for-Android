package com.opentokenusage.android.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class RefreshIntervalOption(val minutes: Int?, val labelJa: String) {
    MANUAL(null, "手動のみ"),
    MIN_5(5, "5分ごと（アプリ表示中）"),
    MIN_15(15, "15分ごと"),
    MIN_30(30, "30分ごと"),
    HOUR_1(60, "60分ごと"),
    SMART(15, "スマート更新"),
}

@Serializable
enum class UsageDisplayMode(val labelJa: String) {
    LEFT("残り表示"),
    USED("使用済み表示"),
}

@Serializable
enum class ResetTimerMode(val labelJa: String) {
    RELATIVE("残り時間"),
    ABSOLUTE("日時表示"),
}

@Serializable
enum class AppThemeMode(val labelJa: String) {
    OLED_DARK("OLED ダーク"),
    LIGHT("ライト"),
    SYSTEM("端末設定に合わせる"),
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
) {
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
}
