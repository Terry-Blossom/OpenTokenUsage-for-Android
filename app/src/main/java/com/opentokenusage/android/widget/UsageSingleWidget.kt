package com.opentokenusage.android.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.opentokenusage.android.MainActivity
import com.opentokenusage.android.OpenTokenUsageApp
import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.domain.logic.PaceCalculator
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.ui.theme.ProviderVisuals
import com.opentokenusage.android.util.selectStatusStripLines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class UsageSingleWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(
            DpSize(120.dp, 56.dp),
            DpSize(220.dp, 120.dp),
        ),
    )

    // Runs inside Glance's goAsync()-protected deletion coroutine, so the binding cleanup
    // survives the broadcast finishing without consuming the receiver's single PendingResult.
    override suspend fun onDelete(context: Context, glanceId: GlanceId) {
        val app = context.applicationContext as? OpenTokenUsageApp
        if (app != null) {
            val appWidgetId = runCatching {
                GlanceAppWidgetManager(context).getAppWidgetId(glanceId)
            }.getOrNull()
            if (appWidgetId != null) {
                withContext(Dispatchers.IO) {
                    app.container.repository.removeWidgetBindings(intArrayOf(appWidgetId))
                }
            }
        }
        super.onDelete(context, glanceId)
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as? OpenTokenUsageApp
        val repo = app?.container?.repository
        repo?.initialize()

        val appWidgetId = runCatching {
            GlanceAppWidgetManager(context).getAppWidgetId(id)
        }.getOrNull()

        val settings = repo?.settings?.value ?: AppSettings()
        val fxRates = repo?.fxRates?.value.orEmpty()
        val boundAccountId = appWidgetId?.let { repo?.getWidgetBinding(it) }
        val allSnapshots = repo?.orderedDisplaySnapshots().orEmpty()
        val selectedSnapshot = boundAccountId?.let { targetId ->
            allSnapshots.firstOrNull { it.accountId == targetId }
        }
        val nowMs = System.currentTimeMillis()
        val isDark = WidgetPalette.isDarkStatic(context, settings.themeMode)
        val strings = ProviderStrings.from(context)

        provideContent {
            SingleWidgetContent(
                context = context,
                appWidgetId = appWidgetId,
                boundAccountId = boundAccountId,
                snapshot = selectedSnapshot,
                settings = settings,
                fxRates = fxRates,
                nowMs = nowMs,
                isDark = isDark,
                strings = strings,
            )
        }
    }
}

@Composable
private fun SingleWidgetContent(
    context: Context,
    appWidgetId: Int?,
    boundAccountId: String?,
    snapshot: ProviderSnapshot?,
    settings: AppSettings,
    fxRates: Map<String, Double>,
    nowMs: Long,
    isDark: Boolean,
    strings: ProviderStrings,
) {
    val size = LocalSize.current
    val isTall = size.height >= 100.dp
    val themeMode = settings.themeMode
    val primaryColor = WidgetPalette.textPrimary(themeMode)
    val mutedColor = WidgetPalette.textMuted(themeMode)

    val configIntent = Intent(context, WidgetConfigureActivity::class.java).apply {
        if (appWidgetId != null) putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val openAppIntent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

    if (snapshot == null) {
        val emptyTitle = context.getString(
            if (boundAccountId == null) R.string.widget_single_unselected else R.string.widget_single_no_data,
        )
        val emptyHint = context.getString(R.string.widget_single_tap_to_setup)
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(WidgetPalette.bg(themeMode))
                .cornerRadius(16.dp)
                .semantics { contentDescription = "$emptyTitle, $emptyHint" }
                .clickable(actionStartActivity(if (boundAccountId == null) configIntent else openAppIntent))
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = emptyTitle,
                style = TextStyle(color = primaryColor, fontSize = 12.sp, fontWeight = FontWeight.Bold),
                maxLines = 1,
            )
            Spacer(GlanceModifier.height(2.dp))
            Text(
                text = emptyHint,
                style = TextStyle(color = mutedColor, fontSize = 10.sp),
                maxLines = 1,
            )
        }
        return
    }

    val iconColor = ProviderVisuals.iconTint(snapshot.providerId, isDark)
    val fillArgb = ProviderVisuals.barColor(snapshot.providerId, isDark).toArgb()
    val trackArgb = WidgetPalette.trackColor(isDark)
    val markerArgb = WidgetPalette.markerColor(isDark)
    val tickArgb = WidgetPalette.tickColor(isDark)

    val progressLines = if (isTall && settings.showMonthlyUsage) {
        selectStatusStripLines(
            snapshot = snapshot,
            includeMonthly = true,
            displayMode = settings.displayMode,
        )?.toList()?.takeIf { it.isNotEmpty() } ?: snapshot.primaryProgressLines(maxCount = 2)
    } else {
        snapshot.primaryProgressLines(maxCount = if (isTall) 2 else 1)
    }
    val compactThreeLines = progressLines.size >= 3
    val fallbackText = snapshot.overviewLines().firstOrNull { it is MetricLine.Text } as? MetricLine.Text
    val a11yDescription = buildString {
        append(snapshot.displayName)
        if (snapshot.accountLabel.isNotBlank()) {
            append(" (")
            append(snapshot.accountLabel)
            append(")")
        }
        progressLines.forEach { p ->
            append(", ")
            append(snapshot.displayLineLabel(p))
            append(" ")
            val compactValue = UsageDisplayFormatter.formatCompactStatusValue(p, settings, fxRates)
            append(
                if (p.format is MetricFormat.Percent) {
                    if (settings.displayMode == UsageDisplayMode.LEFT) {
                        context.getString(R.string.widget_percent_remaining_format, compactValue)
                    } else {
                        context.getString(R.string.widget_percent_used_format, compactValue)
                    }
                } else {
                    compactValue
                },
            )
        }
        if (progressLines.isEmpty() && fallbackText != null) {
            append(", ")
            append(fallbackText.value)
        }
        if (!snapshot.errorMessage.isNullOrBlank()) {
            append(", ")
            append(
                context.getString(
                    if (snapshot.isStale) R.string.a11y_stale_data else R.string.a11y_error_state,
                ),
            )
        } else if (snapshot.isStale) {
            append(", ")
            append(context.getString(R.string.a11y_stale_data))
        }
        if (snapshot.serviceStatus?.isOutage == true) {
            append(", ")
            append(context.getString(R.string.components_service_outage_badge))
        }
    }

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(WidgetPalette.bg(themeMode))
            .cornerRadius(16.dp)
            .semantics { contentDescription = a11yDescription }
            .clickable(actionStartActivity(openAppIntent))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(ProviderVisuals.iconRes(snapshot.providerId)),
                contentDescription = null,
                colorFilter = ColorFilter.tint(ColorProvider(iconColor)),
                modifier = GlanceModifier.size(15.dp),
            )
            Spacer(GlanceModifier.width(6.dp))
            Text(
                text = snapshot.displayName,
                style = TextStyle(color = primaryColor, fontSize = 12.sp, fontWeight = FontWeight.Bold),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            val refreshLabel = context.getString(R.string.common_refresh)
            Box(
                modifier = GlanceModifier
                    .size(22.dp)
                    .cornerRadius(6.dp)
                    .semantics { contentDescription = refreshLabel }
                    .clickable(actionRunCallback<RefreshWidgetsAction>()),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_refresh),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(mutedColor),
                    modifier = GlanceModifier.size(13.dp),
                )
            }
        }

        if (progressLines.isEmpty()) {
            Spacer(GlanceModifier.height(4.dp))
            Text(
                text = fallbackText?.value ?: snapshot.errorMessage ?: context.getString(R.string.widget_single_waiting_for_update),
                style = TextStyle(color = primaryColor, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                maxLines = 1,
            )
        } else {
            progressLines.forEach { p ->
                val pace = PaceCalculator.calculate(
                    p.used,
                    p.limit,
                    p.resetsAtMs,
                    p.periodDurationMs,
                    nowMs,
                    settings.workdaysOnlyWeeklyPace,
                )
                val compactValue = UsageDisplayFormatter.formatCompactStatusValue(p, settings, fxRates)
                val valueText = if (p.format is MetricFormat.Percent) {
                    if (settings.displayMode == UsageDisplayMode.LEFT) {
                        context.getString(R.string.widget_percent_remaining_format, compactValue)
                    } else {
                        context.getString(R.string.widget_percent_used_format, compactValue)
                    }
                } else {
                    compactValue
                }
                val lineLabel = snapshot.displayLineLabel(p)
                val displayedFrac = if (settings.displayMode == UsageDisplayMode.LEFT) {
                    p.remainingFraction.toFloat()
                } else {
                    p.usedFraction.toFloat()
                }
                val (threshold1Pct, threshold2Pct) = settings.effectiveAlertThresholds(snapshot.accountId)
                val bmp = WidgetBitmapRenderer.renderProgressBarBitmap(
                    displayedFraction = displayedFrac,
                    fillColorArgb = fillArgb,
                    trackColorArgb = trackArgb,
                    markerColorArgb = markerArgb,
                    tickColorArgb = tickArgb,
                    paceElapsedFraction = if (settings.showPaceMarkers) pace?.elapsedFraction?.toFloat() else null,
                    isLeftMode = settings.displayMode == UsageDisplayMode.LEFT,
                    threshold1Pct = threshold1Pct,
                    threshold2Pct = threshold2Pct,
                )
                Spacer(GlanceModifier.height(if (compactThreeLines) 2.dp else 4.dp))
                Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (isTall) lineLabel else "",
                        style = TextStyle(color = mutedColor, fontSize = 10.sp),
                        maxLines = 1,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    Text(
                        text = valueText,
                        style = TextStyle(
                            color = ColorProvider(WidgetPalette.paceColor(pace?.tier, isDark)),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
                Spacer(GlanceModifier.height(2.dp))
                Image(
                    provider = ImageProvider(bmp),
                    contentDescription = null,
                    modifier = GlanceModifier.fillMaxWidth().height(if (compactThreeLines) 6.dp else 8.dp),
                )
                val reset = UsageDisplayFormatter.formatResetTime(
                    p.resetsAtMs,
                    nowMs,
                    settings.resetTimerMode,
                    settings.clock24h,
                    strings = strings,
                )
                if (reset != null && !compactThreeLines && (isTall || progressLines.size == 1)) {
                    Text(
                        text = reset,
                        style = TextStyle(color = mutedColor, fontSize = 9.sp),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

class UsageSingleWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = UsageSingleWidget()
}
