package com.opentokenusage.android.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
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
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.unit.ColorProvider
import com.opentokenusage.android.MainActivity
import com.opentokenusage.android.OpenTokenUsageApp
import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.domain.logic.PaceCalculator
import com.opentokenusage.android.domain.logic.PaceTier
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.AppThemeMode
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.ui.theme.LightOtuColors
import com.opentokenusage.android.ui.theme.OledDarkOtuColors
import com.opentokenusage.android.ui.theme.ProviderVisuals
import com.opentokenusage.android.ui.theme.isDarkTheme
import com.opentokenusage.android.ui.theme.otuColorsFor
import androidx.glance.color.ColorProvider as DayNightColorProvider

class RefreshWidgetsAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val app = context.applicationContext as? OpenTokenUsageApp ?: return
        app.container.repository.initialize()
        app.container.repository.refreshAll(isManual = true)
    }
}

/**
 * Maps the shared Compose palette from ui/theme/Theme.kt onto Glance color providers and raw
 * ARGB values so every widget uses the same dark (OLED) and light tokens as the app screens.
 */
internal object WidgetPalette {
    fun bg(mode: AppThemeMode) = when (mode) {
        AppThemeMode.OLED_DARK -> ColorProvider(OledDarkOtuColors.background)
        AppThemeMode.LIGHT -> ColorProvider(LightOtuColors.background)
        AppThemeMode.SYSTEM -> DayNightColorProvider(LightOtuColors.background, OledDarkOtuColors.background)
    }

    fun surface(mode: AppThemeMode) = when (mode) {
        AppThemeMode.OLED_DARK -> ColorProvider(OledDarkOtuColors.card)
        AppThemeMode.LIGHT -> ColorProvider(LightOtuColors.card)
        AppThemeMode.SYSTEM -> DayNightColorProvider(LightOtuColors.card, OledDarkOtuColors.card)
    }

    fun textPrimary(mode: AppThemeMode) = when (mode) {
        AppThemeMode.OLED_DARK -> ColorProvider(OledDarkOtuColors.textPrimary)
        AppThemeMode.LIGHT -> ColorProvider(LightOtuColors.textPrimary)
        AppThemeMode.SYSTEM -> DayNightColorProvider(LightOtuColors.textPrimary, OledDarkOtuColors.textPrimary)
    }

    fun textMuted(mode: AppThemeMode) = when (mode) {
        AppThemeMode.OLED_DARK -> ColorProvider(OledDarkOtuColors.textMuted)
        AppThemeMode.LIGHT -> ColorProvider(LightOtuColors.textMuted)
        AppThemeMode.SYSTEM -> DayNightColorProvider(LightOtuColors.textMuted, OledDarkOtuColors.textMuted)
    }

    fun isDarkStatic(context: Context, mode: AppThemeMode): Boolean {
        val mask = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return mode.isDarkTheme(mask == android.content.res.Configuration.UI_MODE_NIGHT_YES)
    }

    fun paceColor(tier: PaceTier?, isDark: Boolean): Color = otuColorsFor(isDark).paceColor(tier)

    fun baseTextColor(isDark: Boolean): Int = otuColorsFor(isDark).textPrimary.toArgb()

    fun backgroundArgb(mode: AppThemeMode, isDark: Boolean): Int = when (mode) {
        AppThemeMode.OLED_DARK -> OledDarkOtuColors.background.toArgb()
        AppThemeMode.LIGHT -> LightOtuColors.background.toArgb()
        AppThemeMode.SYSTEM -> otuColorsFor(isDark).background.toArgb()
    }

    fun trackColor(isDark: Boolean): Int = otuColorsFor(isDark).track.toArgb()

    fun markerColor(isDark: Boolean): Int = otuColorsFor(isDark).textPrimary.toArgb()

    fun tickColor(isDark: Boolean): Int = otuColorsFor(isDark).textMuted.copy(alpha = 0.5f).toArgb()
}

class UsageOverviewWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as? OpenTokenUsageApp
        val repo = app?.container?.repository
        repo?.initialize()

        val settings = repo?.settings?.value ?: AppSettings()
        val snapshots = repo?.orderedDisplaySnapshots().orEmpty()
        val lastSyncMs = repo?.lastSyncMs?.value
        val fxRates = repo?.fxRates?.value.orEmpty()
        val nowMs = System.currentTimeMillis()
        val isDark = WidgetPalette.isDarkStatic(context, settings.themeMode)
        val strings = ProviderStrings.from(context)

        provideContent {
            OverviewWidgetContent(
                context = context,
                settings = settings,
                snapshots = snapshots,
                lastSyncMs = lastSyncMs,
                fxRates = fxRates,
                nowMs = nowMs,
                isDark = isDark,
                strings = strings,
            )
        }
    }
}

@Composable
private fun OverviewWidgetContent(
    context: Context,
    settings: AppSettings,
    snapshots: List<ProviderSnapshot>,
    lastSyncMs: Long?,
    fxRates: Map<String, Double>,
    nowMs: Long,
    isDark: Boolean,
    strings: ProviderStrings,
) {
    val openAppIntent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val themeMode = settings.themeMode
    val primaryColor = WidgetPalette.textPrimary(themeMode)
    val mutedColor = WidgetPalette.textMuted(themeMode)

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(WidgetPalette.bg(themeMode))
            .cornerRadius(16.dp)
            .padding(12.dp),
    ) {
        // Header Bar
        Row(
            modifier = GlanceModifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = GlanceModifier.defaultWeight().clickable(actionStartActivity(openAppIntent)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = context.getString(R.string.app_name),
                    style = TextStyle(color = primaryColor, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                )
                if (lastSyncMs != null) {
                    Spacer(GlanceModifier.width(6.dp))
                    Text(
                        text = UsageDisplayFormatter.formatTimeHm(lastSyncMs, settings.clock24h, strings = strings),
                        style = TextStyle(color = mutedColor, fontSize = 11.sp),
                    )
                }
            }
            val refreshLabel = context.getString(R.string.common_refresh)
            Box(
                modifier = GlanceModifier
                    .size(28.dp)
                    .cornerRadius(8.dp)
                    .background(WidgetPalette.surface(themeMode))
                    .semantics { contentDescription = refreshLabel }
                    .clickable(actionRunCallback<RefreshWidgetsAction>()),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_refresh),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(primaryColor),
                    modifier = GlanceModifier.size(16.dp),
                )
            }
        }

        if (snapshots.isEmpty()) {
            // Strict empty state: never pre-populate placeholder or fake metrics.
            val emptyDescription = "${context.getString(R.string.widget_empty_no_providers)}. " +
                context.getString(R.string.widget_overview_empty_hint)
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(WidgetPalette.surface(themeMode))
                    .cornerRadius(10.dp)
                    .semantics { contentDescription = emptyDescription }
                    .clickable(actionStartActivity(openAppIntent))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = context.getString(R.string.widget_empty_no_providers),
                    style = TextStyle(color = primaryColor, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                )
                Spacer(GlanceModifier.height(4.dp))
                Text(
                    text = context.getString(R.string.widget_overview_empty_hint),
                    style = TextStyle(color = mutedColor, fontSize = 11.sp),
                )
            }
        } else {
            LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                items(snapshots, itemId = { it.accountId.hashCode().toLong() }) { snap ->
                    WidgetProviderRow(
                        context = context,
                        snap = snap,
                        settings = settings,
                        fxRates = fxRates,
                        nowMs = nowMs,
                        isDark = isDark,
                        openAppIntent = openAppIntent,
                        strings = strings,
                    )
                }
            }
        }
    }
}

@Composable
private fun WidgetProviderRow(
    context: Context,
    snap: ProviderSnapshot,
    settings: AppSettings,
    fxRates: Map<String, Double>,
    nowMs: Long,
    isDark: Boolean,
    openAppIntent: Intent,
    strings: ProviderStrings,
) {
    val themeMode = settings.themeMode
    val primaryColor = WidgetPalette.textPrimary(themeMode)
    val mutedColor = WidgetPalette.textMuted(themeMode)
    val iconColor = ProviderVisuals.iconTint(snap.providerId, isDark)
    val fillArgb = ProviderVisuals.barColor(snap.providerId, isDark).toArgb()
    val trackArgb = WidgetPalette.trackColor(isDark)
    val markerArgb = WidgetPalette.markerColor(isDark)
    val tickArgb = WidgetPalette.tickColor(isDark)

    val primaryProgress = snap.primaryProgressLines(maxCount = 1).firstOrNull()
    val firstText = snap.overviewLines().firstOrNull { it is MetricLine.Text } as? MetricLine.Text
    val displayNameText = if (snap.accountLabel.isNotBlank()) {
        "${snap.displayName} (${snap.accountLabel})"
    } else {
        snap.displayName
    }
    val primaryPace = primaryProgress?.let { progress ->
        PaceCalculator.calculate(
            progress.used,
            progress.limit,
            progress.resetsAtMs,
            progress.periodDurationMs,
            nowMs,
            settings.workdaysOnlyWeeklyPace,
        )
    }
    val primaryValueText = when {
        primaryProgress != null -> {
            val valueText = UsageDisplayFormatter.formatPercentShort(
                primaryProgress.used,
                primaryProgress.limit,
                settings.displayMode,
            )
            if (settings.displayMode == UsageDisplayMode.LEFT) {
                context.getString(R.string.widget_percent_remaining_format, valueText)
            } else {
                context.getString(R.string.widget_percent_used_format, valueText)
            }
        }
        firstText != null -> firstText.value
        !snap.errorMessage.isNullOrBlank() -> context.getString(R.string.widget_error_label)
        else -> null
    }
    val primaryLabel = primaryProgress?.let { snap.displayLineLabel(it) }.orEmpty()
    val secondaryText = UsageDisplayFormatter.formatSecondaryModelsCompact(
        snapshot = snap,
        settings = settings,
        includeLabels = true,
    )
    val rowDescription = buildString {
        append(displayNameText)
        if (primaryValueText != null) {
            append(", ")
            append(primaryValueText)
        }
        if (!snap.errorMessage.isNullOrBlank()) {
            append(", ")
            append(
                context.getString(
                    if (snap.isStale) R.string.a11y_stale_data else R.string.a11y_error_state,
                ),
            )
        } else if (snap.isStale) {
            append(", ")
            append(context.getString(R.string.a11y_stale_data))
        }
        if (snap.serviceStatus?.isOutage == true) {
            append(", ")
            append(context.getString(R.string.components_service_outage_badge))
        }
        if (secondaryText != null) {
            append(", ")
            append(secondaryText)
        }
    }

    Column(modifier = GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .background(WidgetPalette.surface(themeMode))
                .cornerRadius(10.dp)
                .semantics { contentDescription = rowDescription }
                .clickable(actionStartActivity(openAppIntent))
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(ProviderVisuals.iconRes(snap.providerId)),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(ColorProvider(iconColor)),
                    modifier = GlanceModifier.size(16.dp),
                )
                Spacer(GlanceModifier.width(7.dp))
                Text(
                    text = displayNameText,
                    style = TextStyle(color = primaryColor, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    modifier = GlanceModifier.defaultWeight(),
                )
                if (primaryValueText != null) {
                    Text(
                        text = primaryValueText,
                        style = TextStyle(
                            color = when {
                                primaryProgress != null ->
                                    ColorProvider(WidgetPalette.paceColor(primaryPace?.tier, isDark))
                                !snap.errorMessage.isNullOrBlank() ->
                                    ColorProvider(WidgetPalette.paceColor(PaceTier.BEHIND, isDark))
                                else -> primaryColor
                            },
                            fontSize = if (primaryProgress != null) 12.sp else 11.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
            }

            if (primaryProgress != null) {
                val displayedFrac = if (settings.displayMode == UsageDisplayMode.LEFT) {
                    primaryProgress.remainingFraction.toFloat()
                } else {
                    primaryProgress.usedFraction.toFloat()
                }
                val (threshold1Pct, threshold2Pct) = settings.effectiveAlertThresholds(snap.accountId)
                val bmp = WidgetBitmapRenderer.renderProgressBarBitmap(
                    displayedFraction = displayedFrac,
                    fillColorArgb = fillArgb,
                    trackColorArgb = trackArgb,
                    markerColorArgb = markerArgb,
                    tickColorArgb = tickArgb,
                    paceElapsedFraction = if (settings.showPaceMarkers) primaryPace?.elapsedFraction?.toFloat() else null,
                    isLeftMode = settings.displayMode == UsageDisplayMode.LEFT,
                    threshold1Pct = threshold1Pct,
                    threshold2Pct = threshold2Pct,
                )
                Spacer(GlanceModifier.height(4.dp))
                Image(
                    provider = ImageProvider(bmp),
                    contentDescription = null,
                    modifier = GlanceModifier.fillMaxWidth().height(9.dp),
                )
                val resetText = UsageDisplayFormatter.formatResetTime(
                    primaryProgress.resetsAtMs,
                    nowMs,
                    settings.resetTimerMode,
                    settings.clock24h,
                    strings = strings,
                )
                if (resetText != null || primaryLabel.isNotBlank()) {
                    Spacer(GlanceModifier.height(2.dp))
                    Row(modifier = GlanceModifier.fillMaxWidth()) {
                        Text(
                            text = primaryLabel,
                            style = TextStyle(color = mutedColor, fontSize = 10.sp),
                            modifier = GlanceModifier.defaultWeight(),
                        )
                        if (resetText != null) {
                            Text(
                                text = resetText,
                                style = TextStyle(color = mutedColor, fontSize = 10.sp),
                            )
                        }
                    }
                }
            } else if (!snap.errorMessage.isNullOrBlank()) {
                Spacer(GlanceModifier.height(2.dp))
                Text(
                    text = snap.errorMessage,
                    style = TextStyle(color = mutedColor, fontSize = 10.sp),
                    maxLines = 1,
                )
            }

            if (secondaryText != null) {
                Spacer(GlanceModifier.height(2.dp))
                Text(
                    text = secondaryText,
                    style = TextStyle(color = mutedColor, fontSize = 9.sp),
                    maxLines = 1,
                )
            }
        }
    }
}

class UsageOverviewWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = UsageOverviewWidget()
}
