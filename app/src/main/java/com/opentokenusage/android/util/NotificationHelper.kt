package com.opentokenusage.android.util

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.util.TypedValue
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.opentokenusage.android.MainActivity
import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.domain.logic.PaceCalculator
import com.opentokenusage.android.domain.logic.PaceTier
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.domain.model.groupResetCreditItems
import com.opentokenusage.android.ui.theme.ProviderVisuals
import java.util.Locale
import kotlin.math.roundToInt

internal data class AlertNotification(
    val id: Int,
    val title: String,
    val body: String,
)

/**
 * Format templates used by [evaluateAlertNotifications]. Production code supplies them from
 * string resources so alert notifications follow the device language; tests can supply
 * explicit templates without an Android Context.
 */
internal data class AlertNotificationTexts(
    val thresholdHighBody: String,
    val thresholdLowBody: String,
    val paceTitle: String,
    val paceBody: String,
    val resetTitle: String,
    val resetBody: String,
    val resetExpirySoonTitle: String,
    val resetExpirySoonBody: String,
    val resetExpiryNoticeTitle: String,
    val resetExpiryNoticeBody: String,
    val resetItemWithKind: String,
    val resetItemDefault: String,
) {
    companion object {
        fun from(context: Context): AlertNotificationTexts = AlertNotificationTexts(
            thresholdHighBody = context.getString(R.string.notification_alert_threshold_high_body),
            thresholdLowBody = context.getString(R.string.notification_alert_threshold_low_body),
            paceTitle = context.getString(R.string.notification_alert_pace_title),
            paceBody = context.getString(R.string.notification_alert_pace_body),
            resetTitle = context.getString(R.string.notification_alert_reset_title),
            resetBody = context.getString(R.string.notification_alert_reset_body),
            resetExpirySoonTitle = context.getString(R.string.notification_alert_reset_expiry_soon_title),
            resetExpirySoonBody = context.getString(R.string.notification_alert_reset_expiry_soon_body),
            resetExpiryNoticeTitle = context.getString(R.string.notification_alert_reset_expiry_notice_title),
            resetExpiryNoticeBody = context.getString(R.string.notification_alert_reset_expiry_notice_body),
            resetItemWithKind = context.getString(R.string.notification_alert_reset_item_with_kind),
            resetItemDefault = context.getString(R.string.notification_alert_reset_item_default),
        )
    }
}

internal data class AlertEvaluationResult(
    val notifications: List<AlertNotification>,
    val updatedDedupeMap: Map<String, Long>,
)

private const val RESET_EXPIRY_7D_MS = 7L * 24L * 3600_000L
private const val RESET_EXPIRY_24H_MS = 24L * 3600_000L
private const val RESET_BUCKET_SHORT_MS = 60_000L
private const val RESET_BUCKET_DEFAULT_MS = 10L * 60_000L

internal enum class NotificationPendingIntentKind { OPEN_APP, EDIT_CREDENTIALS, REFRESH_NOW }

/**
 * Derives a PendingIntent requestCode from the action kind and notification/target id so
 * intents of different kinds never collide even when their ids match.
 */
internal fun notificationPendingIntentRequestCode(kind: NotificationPendingIntentKind, id: Int): Int =
    ((kind.ordinal + 1) shl 24) or (id and 0x00FFFFFF)

internal fun persistentNotificationSignature(
    preview: String,
    updatedAt: String?,
    displayMode: UsageDisplayMode,
    baseTextColor: Int,
    darkStripBackground: Boolean,
): String = "$preview|${updatedAt.orEmpty()}|$displayMode|$baseTextColor|$darkStripBackground"

/**
 * Rounds [resetsAtMs] to the nearest coarse bucket (1 minute for windows shorter than 1 hour,
 * 10 minutes otherwise) so millisecond/second drift in relative reset timestamps does not change
 * alert deduplication keys across refreshes.
 */
internal fun normalizeResetBucketMs(
    resetsAtMs: Long?,
    periodDurationMs: Long? = null,
): Long {
    val raw = resetsAtMs ?: return 0L
    if (raw <= 0L) return 0L
    val bucketMs = if (periodDurationMs != null && periodDurationMs < 60L * 60_000L) {
        RESET_BUCKET_SHORT_MS
    } else {
        RESET_BUCKET_DEFAULT_MS
    }
    return ((raw + bucketMs / 2L) / bucketMs) * bucketMs
}

internal fun evaluateAlertNotifications(
    previous: ProviderSnapshot?,
    current: ProviderSnapshot,
    settings: AppSettings,
    dedupeMap: Map<String, Long>,
    texts: AlertNotificationTexts,
    nowMs: Long = System.currentTimeMillis(),
    formatterStrings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
): AlertEvaluationResult {
    if (current.isStale || current.lines.isEmpty()) {
        return AlertEvaluationResult(emptyList(), dedupeMap)
    }
    val mutable = dedupeMap.toMutableMap()
    val notifications = mutableListOf<AlertNotification>()

    val progressLines = current.lines.filterIsInstance<MetricLine.Progress>()
    for (line in progressLines) {
        val pct = (line.usedFraction * 100.0).roundToInt()
        val resetBucketMs = normalizeResetBucketMs(line.resetsAtMs, line.periodDurationMs)
        val windowKey = "${current.accountId}:${line.label}:$resetBucketMs"

        if (settings.notifyThresholdAlerts) {
            val (t1, t2) = settings.effectiveAlertThresholds(current.accountId)
            val high = maxOf(t1, t2)
            val low = minOf(t1, t2)
            if (pct >= high) {
                if (!mutable.containsKey("t2:$windowKey")) {
                    mutable["t2:$windowKey"] = nowMs
                    mutable.putIfAbsent("t1:$windowKey", nowMs)
                    notifications += AlertNotification(
                        id = "t2:$windowKey".hashCode(),
                        title = "${current.displayName} (${current.displayLineLabel(line)})",
                        body = String.format(Locale.ROOT, texts.thresholdHighBody, pct, high),
                    )
                } else {
                    mutable.putIfAbsent("t1:$windowKey", nowMs)
                }
            } else if (pct >= low && !mutable.containsKey("t1:$windowKey")) {
                mutable["t1:$windowKey"] = nowMs
                notifications += AlertNotification(
                    id = "t1:$windowKey".hashCode(),
                    title = "${current.displayName} (${current.displayLineLabel(line)})",
                    body = String.format(Locale.ROOT, texts.thresholdLowBody, pct, low),
                )
            }
        }

        if (settings.notifyPaceAlerts) {
            val pace = PaceCalculator.calculate(
                used = line.used,
                limit = line.limit,
                resetsAtMs = line.resetsAtMs,
                periodDurationMs = line.periodDurationMs,
                nowMs = nowMs,
                workdays = settings.workdaysOnlyWeeklyPace,
            )
            if (pace != null && pace.tier == PaceTier.BEHIND && pace.etaToLimitMs != null && !mutable.containsKey("pace:$windowKey")) {
                mutable["pace:$windowKey"] = nowMs
                notifications += AlertNotification(
                    id = "pace:$windowKey".hashCode(),
                    title = String.format(Locale.ROOT, texts.paceTitle, current.displayName),
                    body = String.format(Locale.ROOT, texts.paceBody, current.displayLineLabel(line)),
                )
            }
        }
    }

    if (settings.notifyResetAlerts && previous != null) {
        val prevMap = previous.lines.filterIsInstance<MetricLine.Progress>().associateBy { it.label }
        for (curLine in progressLines) {
            val prevLine = prevMap[curLine.label] ?: continue
            val prevBucket = normalizeResetBucketMs(prevLine.resetsAtMs, prevLine.periodDurationMs)
            val curBucket = normalizeResetBucketMs(curLine.resetsAtMs, curLine.periodDurationMs)
            if (prevLine.usedFraction >= 0.25 && curLine.usedFraction <= 0.05 && prevBucket != curBucket) {
                val resetBucket = if (curBucket > 0L) curBucket else normalizeResetBucketMs(nowMs, curLine.periodDurationMs)
                val resetKey = "reset:${current.accountId}:${curLine.label}:$resetBucket"
                if (!mutable.containsKey(resetKey)) {
                    mutable[resetKey] = nowMs
                    notifications += AlertNotification(
                        id = resetKey.hashCode(),
                        title = String.format(Locale.ROOT, texts.resetTitle, current.displayName),
                        body = String.format(Locale.ROOT, texts.resetBody, current.displayLineLabel(curLine)),
                    )
                }
            }
        }
    }

    if (settings.notifyResetExpiryAlerts) {
        val resetItems = groupResetCreditItems(
            current.lines
                .filterIsInstance<MetricLine.ResetCredit>()
                .flatMap { it.activeItems(nowMs) },
        )
        for (item in resetItems) {
            val expiresAtMs = item.expiresAtMs ?: continue
            val remainingMs = expiresAtMs - nowMs
            if (remainingMs <= 0L || remainingMs > RESET_EXPIRY_7D_MS) continue

            val kindKey = item.kind ?: "default"
            val expirySec = expiresAtMs / 1000L
            val baseKey = "reset_expiry:${current.accountId}:$kindKey:$expirySec"
            val itemDesc = if (item.kind != null) {
                String.format(
                    Locale.ROOT,
                    texts.resetItemWithKind,
                    UsageDisplayFormatter.resetCreditKindLabelJa(item.kind, formatterStrings),
                    item.count,
                )
            } else {
                String.format(Locale.ROOT, texts.resetItemDefault, item.count)
            }
            val durationText = UsageDisplayFormatter.formatDurationJa(remainingMs, formatterStrings)

            if (remainingMs <= RESET_EXPIRY_24H_MS) {
                val key24h = "$baseKey:24h"
                if (!mutable.containsKey(key24h)) {
                    mutable[key24h] = nowMs
                    notifications += AlertNotification(
                        id = key24h.hashCode(),
                        title = String.format(Locale.ROOT, texts.resetExpirySoonTitle, current.displayName),
                        body = String.format(Locale.ROOT, texts.resetExpirySoonBody, itemDesc, durationText),
                    )
                }
            } else {
                val key7d = "$baseKey:7d"
                if (!mutable.containsKey(key7d)) {
                    mutable[key7d] = nowMs
                    notifications += AlertNotification(
                        id = key7d.hashCode(),
                        title = String.format(Locale.ROOT, texts.resetExpiryNoticeTitle, current.displayName),
                        body = String.format(Locale.ROOT, texts.resetExpiryNoticeBody, itemDesc, durationText),
                    )
                }
            }
        }
    }

    // Prune keys older than 30 days
    val cutoff = nowMs - 30L * 24L * 3600_000L
    return AlertEvaluationResult(
        notifications = notifications,
        updatedDedupeMap = mutable.filterValues { it >= cutoff },
    )
}

class NotificationHelper(private val context: Context) {

    private val strings: ProviderStrings = ProviderStrings.from(context)
    private val persistentNotificationState = PersistentNotificationState()

    fun ensureChannels() {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val alertChannel = NotificationChannel(
            CHANNEL_ALERTS,
            context.getString(R.string.notification_channel_alerts_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.notification_channel_alerts_description)
        }
        nm.createNotificationChannel(alertChannel)

        val statusChannel = NotificationChannel(
            CHANNEL_STATUS,
            context.getString(R.string.notification_channel_status_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notification_channel_status_description)
            setShowBadge(false)
        }
        nm.createNotificationChannel(statusChannel)
    }

    /**
     * Keeps a single silent, non-dismissible notification in the shade with the latest
     * usage per account. Called whenever snapshots or settings change.
     */
    @SuppressLint("MissingPermission")
    fun updatePersistentNotification(
        snapshots: List<ProviderSnapshot>,
        settings: AppSettings,
    ) {
        val pinned = settings.pinnedSnapshots(snapshots)
        if (!settings.persistentNotificationEnabled || pinned.isEmpty()) {
            cancelPersistentNotificationIfNeeded()
            return
        }
        if (!canPostNotifications()) return

        val rows = usageStatusEntries(
            snapshots = pinned,
            includeMonthly = settings.showMonthlyUsage,
            displayMode = settings.displayMode,
        )
        if (rows.isEmpty()) {
            cancelPersistentNotificationIfNeeded()
            return
        }

        val baseTextColor = ContextCompat.getColor(context, R.color.notification_text)
        val stripBackground = if (ColorUtils.calculateLuminance(baseTextColor) < 0.5) {
            Color.WHITE
        } else {
            Color.rgb(32, 33, 36)
        }
        val darkStripBackground = ColorUtils.calculateLuminance(stripBackground) < 0.5
        val mutedTextColor = ColorUtils.setAlphaComponent(
            baseTextColor,
            (Color.alpha(baseTextColor) * 0.65f).roundToInt().coerceIn(0, 255),
        )

        val remoteViews = RemoteViews(context.packageName, R.layout.notification_usage_strip)
        val slots = listOf(
            StatusSlot(R.id.usage_slot_1, R.id.usage_icon_1, R.id.usage_percent_1, R.id.usage_weekly_1, R.id.usage_monthly_1),
            StatusSlot(R.id.usage_slot_2, R.id.usage_icon_2, R.id.usage_percent_2, R.id.usage_weekly_2, R.id.usage_monthly_2),
            StatusSlot(R.id.usage_slot_3, R.id.usage_icon_3, R.id.usage_percent_3, R.id.usage_weekly_3, R.id.usage_monthly_3),
            StatusSlot(R.id.usage_slot_4, R.id.usage_icon_4, R.id.usage_percent_4, R.id.usage_weekly_4, R.id.usage_monthly_4),
        )
        rows.forEachIndexed { index, entry ->
            val slot = slots[index]
            val secondaryText = entry.secondaryText
            val hasSecond = entry.weekly != null || secondaryText != null
            val hasThird = entry.monthly != null || (entry.weekly != null && secondaryText != null)
            val sizes = statusStripTextSizesSp(
                hasWeekly = hasSecond,
                hasMonthly = hasThird,
                providerCount = rows.size,
            )
            remoteViews.setViewVisibility(slot.container, android.view.View.VISIBLE)
            remoteViews.setViewVisibility(slot.icon, android.view.View.VISIBLE)
            remoteViews.setImageViewResource(slot.icon, ProviderVisuals.iconRes(entry.snapshot.providerId))
            remoteViews.setContentDescription(slot.icon, entry.snapshot.displayName)
            remoteViews.setInt(
                slot.icon,
                "setColorFilter",
                usageStatusIconColor(entry.snapshot.providerId, darkStripBackground),
            )

            remoteViews.setViewVisibility(slot.primary, android.view.View.VISIBLE)
            val primary = entry.primary
            if (primary != null) {
                remoteViews.setTextViewText(slot.primary, statusValueText(primary, settings))
                remoteViews.setTextColor(
                    slot.primary,
                    usageStatusTextColor(primary.usedFraction, baseTextColor, stripBackground),
                )
            } else {
                remoteViews.setTextViewText(slot.primary, entry.primaryText?.value.orEmpty())
                remoteViews.setTextColor(slot.primary, baseTextColor)
            }
            remoteViews.setTextViewTextSize(slot.primary, TypedValue.COMPLEX_UNIT_SP, sizes.primarySp)
            remoteViews.setTextViewTextSize(slot.weekly, TypedValue.COMPLEX_UNIT_SP, sizes.weeklySp)
            remoteViews.setTextViewTextSize(slot.monthly, TypedValue.COMPLEX_UNIT_SP, sizes.monthlySp)

            val weekly = if (primary != null) entry.weekly else null
            when {
                weekly != null -> {
                    remoteViews.setViewVisibility(slot.weekly, android.view.View.VISIBLE)
                    remoteViews.setTextViewText(slot.weekly, statusValueText(weekly, settings))
                    remoteViews.setTextColor(
                        slot.weekly,
                        usageStatusTextColor(weekly.usedFraction, baseTextColor, stripBackground),
                    )
                }
                primary != null && secondaryText != null -> {
                    remoteViews.setViewVisibility(slot.weekly, android.view.View.VISIBLE)
                    remoteViews.setTextViewText(slot.weekly, secondaryText)
                    remoteViews.setTextColor(slot.weekly, mutedTextColor)
                    remoteViews.setTextViewTextSize(slot.weekly, TypedValue.COMPLEX_UNIT_SP, sizes.monthlySp)
                }
                else -> remoteViews.setViewVisibility(slot.weekly, android.view.View.GONE)
            }

            val monthly = if (primary != null) entry.monthly else null
            when {
                monthly != null -> {
                    remoteViews.setViewVisibility(slot.monthly, android.view.View.VISIBLE)
                    remoteViews.setTextViewText(
                        slot.monthly,
                        formatMonthlyStatusText(
                            line = monthly,
                            displayMode = settings.displayMode,
                            displayCurrency = settings.displayCurrency,
                            manualUsdRate = settings.manualUsdRate,
                        ),
                    )
                    remoteViews.setTextColor(
                        slot.monthly,
                        usageStatusTextColor(monthly.usedFraction, baseTextColor, stripBackground),
                    )
                }
                primary != null && secondaryText != null && weekly != null -> {
                    remoteViews.setViewVisibility(slot.monthly, android.view.View.VISIBLE)
                    remoteViews.setTextViewText(slot.monthly, secondaryText)
                    remoteViews.setTextColor(slot.monthly, mutedTextColor)
                }
                else -> remoteViews.setViewVisibility(slot.monthly, android.view.View.GONE)
            }
        }
        for (index in rows.size until slots.size) {
            val slot = slots[index]
            remoteViews.setViewVisibility(slot.container, android.view.View.GONE)
            remoteViews.setViewVisibility(slot.icon, android.view.View.GONE)
            remoteViews.setViewVisibility(slot.primary, android.view.View.GONE)
            remoteViews.setViewVisibility(slot.weekly, android.view.View.GONE)
            remoteViews.setViewVisibility(slot.monthly, android.view.View.GONE)
        }
        val preview = formatStatusPreviewText(
            entries = rows,
            displayMode = settings.displayMode,
            outageLabel = context.getString(R.string.status_preview_outage_label),
            errorLabel = context.getString(R.string.status_preview_error_label),
            staleLabel = context.getString(R.string.status_preview_stale_label),
            displayCurrency = settings.displayCurrency,
            manualUsdRate = settings.manualUsdRate,
        )
        val updatedAt = pinned.maxOfOrNull { it.fetchedAtMs }
            ?.takeIf { it > 0L }
            ?.let {
                context.getString(
                    R.string.notification_updated_at_format,
                    UsageDisplayFormatter.formatTimeHm(it, settings.clock24h, strings = strings),
                )
            }
        val signature = persistentNotificationSignature(
            preview = preview,
            updatedAt = updatedAt,
            displayMode = settings.displayMode,
            baseTextColor = baseTextColor,
            darkStripBackground = darkStripBackground,
        )
        val action = persistentNotificationState.decide(enabled = true, hasRows = true, signature = signature)
        if (action != PersistentNotificationAction.POST) return

        val notification = NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_usage)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(preview)
            .setSubText(updatedAt)
            .setCustomContentView(remoteViews)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openAppIntent(PERSISTENT_ID))
            .addAction(
                R.drawable.ic_widget_refresh,
                context.getString(R.string.notification_action_refresh_now),
                refreshNowIntent(),
            )
            .build()

        runCatching { NotificationManagerCompat.from(context).notify(PERSISTENT_ID, notification) }
    }

    fun cancelPersistentNotification() {
        runCatching { NotificationManagerCompat.from(context).cancel(PERSISTENT_ID) }
    }

    private fun cancelPersistentNotificationIfNeeded() {
        val action = persistentNotificationState.decide(enabled = false, hasRows = false, signature = null)
        if (action == PersistentNotificationAction.CANCEL) cancelPersistentNotification()
    }

    private fun statusValueText(line: MetricLine.Progress, settings: AppSettings): String =
        UsageDisplayFormatter.formatCompactStatusValue(line, settings)

    /**
     * Evaluates threshold, pace, quota reset, and reset credit expiry notifications and
     * deduplicates across refreshes. Returns updated dedupe timestamps.
     */
    fun evaluateAndNotify(
        previous: ProviderSnapshot?,
        current: ProviderSnapshot,
        settings: AppSettings,
        dedupeMap: Map<String, Long>,
        nowMs: Long = System.currentTimeMillis(),
    ): Map<String, Long> {
        val result = evaluateAlertNotifications(
            previous = previous,
            current = current,
            settings = settings,
            dedupeMap = dedupeMap,
            texts = AlertNotificationTexts.from(context),
            nowMs = nowMs,
            formatterStrings = strings,
        )
        for (notification in result.notifications) {
            postNotification(
                id = notification.id,
                title = notification.title,
                body = notification.body,
            )
        }
        return result.updatedDedupeMap
    }

    @SuppressLint("MissingPermission")
    private fun postNotification(id: Int, title: String, body: String) {
        if (!canPostNotifications()) return
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openAppIntent(id))
            .setAutoCancel(true)
            .build()

        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }

    /**
     * Posts the one-time "re-login required" alert for an account whose credentials expired.
     * The notification is tagged per account so [cancelAuthRequiredNotification] can clear
     * exactly that alert, and tapping it opens the credential editor for the account.
     */
    @SuppressLint("MissingPermission")
    fun postAuthRequiredNotification(
        accountId: String,
        providerName: String,
        accountLabel: String,
    ) {
        if (!canPostNotifications()) return
        val displayLabel = accountLabel.trim().takeIf { it.isNotEmpty() }
            ?.let { context.getString(R.string.notification_auth_required_account_label, providerName, it) }
            ?: context.getString(R.string.notification_auth_required_provider_label, providerName)
        val body = context.getString(R.string.notification_auth_required_body)
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(context.getString(R.string.notification_auth_required_title, displayLabel))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(editCredentialsIntent(accountId))
            .setAutoCancel(true)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(authNotificationTag(accountId), AUTH_NOTIFICATION_ID, notification)
        }
    }

    fun cancelAuthRequiredNotification(accountId: String) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(authNotificationTag(accountId), AUTH_NOTIFICATION_ID)
        }
    }

    private fun authNotificationTag(accountId: String): String = "$AUTH_NOTIFICATION_TAG_PREFIX$accountId"

    private fun editCredentialsIntent(accountId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_EDIT_ACCOUNT_ID, accountId)
        }
        return PendingIntent.getActivity(
            context,
            notificationPendingIntentRequestCode(
                NotificationPendingIntentKind.EDIT_CREDENTIALS,
                accountId.hashCode(),
            ),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun refreshNowIntent(): PendingIntent {
        val intent = NotificationRefreshReceiver.createRefreshIntent(context)
        return PendingIntent.getBroadcast(
            context,
            notificationPendingIntentRequestCode(NotificationPendingIntentKind.REFRESH_NOW, 0),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun openAppIntent(notificationId: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            notificationPendingIntentRequestCode(NotificationPendingIntentKind.OPEN_APP, notificationId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val CHANNEL_ALERTS = "usage_alerts"
        const val CHANNEL_STATUS = "usage_status"
        internal const val AUTH_NOTIFICATION_ID = 1300
        private const val AUTH_NOTIFICATION_TAG_PREFIX = "auth_"
        private const val PERSISTENT_ID = 1201
    }

    private data class StatusSlot(
        val container: Int,
        val icon: Int,
        val primary: Int,
        val weekly: Int,
        val monthly: Int,
    )
}
