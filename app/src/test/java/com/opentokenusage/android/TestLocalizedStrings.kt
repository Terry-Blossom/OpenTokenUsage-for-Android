package com.opentokenusage.android

import com.opentokenusage.android.tile.QuickSettingsTileStrings
import com.opentokenusage.android.util.AlertNotificationTexts

/**
 * Explicit Japanese resource values used by JVM unit tests. The production helpers receive
 * templates resolved from Android string resources, so tests stay independent of the host
 * machine locale while still asserting the unchanged Japanese wording.
 */
internal const val JAPANESE_OUTAGE_LABEL = "⚠障害"
internal const val JAPANESE_MINI_NEEDS_SETUP = "設定"
internal const val JAPANESE_TILE_LABEL = "AI使用率"

internal val japaneseAlertNotificationTexts = AlertNotificationTexts(
    thresholdHighBody = "使用率が %1\$d%% に到達しました（上限警告 %2\$d%%）",
    thresholdLowBody = "使用率が %1\$d%% に達しました（設定しきい値 %2\$d%%）",
    paceTitle = "%1\$s: ペース超過",
    paceBody = "%1\$s が現在のペースではリセット前に上限に達します",
    resetTitle = "%1\$s: リセット完了",
    resetBody = "%1\$s の利用枠がリセットされました",
    resetExpirySoonTitle = "%1\$s: リセット期限まもなく",
    resetExpirySoonBody = "%1\$s の有効期限まであと%2\$sです（24時間以内）",
    resetExpiryNoticeTitle = "%1\$s: リセット期限のお知らせ",
    resetExpiryNoticeBody = "%1\$s の有効期限まであと%2\$sです（7日以内）",
    resetItemWithKind = "%1\$s (%2\$d回)",
    resetItemDefault = "リセットクレジット (%1\$d回)",
)

internal val japaneseQuickSettingsTileStrings = QuickSettingsTileStrings(
    refreshing = "更新中...",
    leftSubtitleFormat = "%1\$s 残り %2\$s",
    usedSubtitleFormat = "%1\$s %2\$s 使用",
    notConnected = "未接続",
    tapToRefresh = "タップして更新",
)
