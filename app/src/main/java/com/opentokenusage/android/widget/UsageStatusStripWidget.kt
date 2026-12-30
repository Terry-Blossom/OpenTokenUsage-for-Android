package com.opentokenusage.android.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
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
import com.opentokenusage.android.domain.logic.PaceTier
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.ui.theme.ProviderVisuals
import com.opentokenusage.android.util.UsageStatusSlot
import com.opentokenusage.android.util.formatMonthlyStatusText
import com.opentokenusage.android.util.statusStripTextSizesSp
import com.opentokenusage.android.util.statusStripWarningMarker
import com.opentokenusage.android.util.usageStatusIconColor
import com.opentokenusage.android.util.usageStatusSlots
import com.opentokenusage.android.util.usageStatusTextColor

/**
 * Resizable home-screen mirror of the persistent notification strip: one cell per provider
 * with the provider icon and the primary / weekly percentages. Defaults to 3x1 and can be
 * widened horizontally to 4x1 for up to four providers; failed or stale providers keep a
 * visible warning marker in their slot.
 */
class UsageStatusStripWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as? OpenTokenUsageApp
        val repo = app?.container?.repository
        repo?.initialize()

        val settings = repo?.settings?.value ?: AppSettings()
        val fxRates = repo?.fxRates?.value.orEmpty()
        val allSnapshots = repo?.orderedDisplaySnapshots().orEmpty()
        val pinnedSnapshots = settings.pinnedSnapshots(allSnapshots)
        val slots = usageStatusSlots(
            snapshots = pinnedSnapshots,
            includeMonthly = settings.showMonthlyUsage,
            displayMode = settings.displayMode,
        )
        val isDark = WidgetPalette.isDarkStatic(context, settings.themeMode)

        provideContent {
            StatusStripContent(
                context = context,
                slots = slots,
                hasAccounts = allSnapshots.isNotEmpty(),
                settings = settings,
                fxRates = fxRates,
                isDark = isDark,
            )
        }
    }
}

@Composable
private fun StatusStripContent(
    context: Context,
    slots: List<UsageStatusSlot>,
    hasAccounts: Boolean,
    settings: AppSettings,
    fxRates: Map<String, Double>,
    isDark: Boolean,
) {
    val openAppIntent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val themeMode = settings.themeMode
    val mutedColor = WidgetPalette.textMuted(themeMode)
    val backgroundArgb = WidgetPalette.backgroundArgb(themeMode, isDark)
    val baseTextColor = WidgetPalette.baseTextColor(isDark)
    val compactFour = slots.size >= 4

    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(WidgetPalette.bg(themeMode))
            .cornerRadius(16.dp)
            .clickable(actionStartActivity(openAppIntent))
            .padding(horizontal = if (compactFour) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (slots.isEmpty()) {
            val emptyLabel = context.getString(
                if (hasAccounts) R.string.widget_empty_no_pinned else R.string.widget_empty_no_providers,
            )
            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .semantics { contentDescription = emptyLabel },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = emptyLabel,
                    style = TextStyle(color = mutedColor, fontSize = 12.sp),
                    maxLines = 1,
                )
            }
        } else {
            slots.forEach { slot ->
                val snapshot = slot.snapshot
                val entry = slot.entry
                val marker = statusStripWarningMarker(snapshot)
                val markerIsError = !snapshot.errorMessage.isNullOrBlank() || snapshot.isStale
                val markerColor = ColorProvider(
                    WidgetPalette.paceColor(
                        if (markerIsError) PaceTier.BEHIND else PaceTier.ON_TRACK,
                        isDark,
                    ),
                )
                val slotDescription = buildString {
                    append(snapshot.displayName)
                    if (entry == null) {
                        append(", ")
                        append(context.getString(R.string.widget_error_label))
                    } else {
                        val primary = entry.primary
                        if (primary != null) {
                            append(", ")
                            append(UsageDisplayFormatter.formatCompactStatusValue(primary, settings, fxRates))
                            entry.weekly?.let { weekly ->
                                append(", ")
                                append(UsageDisplayFormatter.formatCompactStatusValue(weekly, settings, fxRates))
                            }
                            entry.monthly?.let { monthly ->
                                append(", ")
                                append(
                                    formatMonthlyStatusText(
                                        line = monthly,
                                        displayMode = settings.displayMode,
                                        displayCurrency = settings.displayCurrency,
                                        manualUsdRate = settings.manualUsdRate,
                                        cachedRates = fxRates,
                                    ),
                                )
                            }
                        } else {
                            entry.primaryText?.value?.takeIf { it.isNotBlank() }?.let { textValue ->
                                append(", ")
                                append(textValue)
                            }
                        }
                        entry.secondaryText?.let { secondary ->
                            append(", ")
                            append(secondary)
                        }
                        if (entry.hasError) {
                            append(", ")
                            append(
                                context.getString(
                                    if (entry.isStale) R.string.a11y_stale_data else R.string.a11y_error_state,
                                ),
                            )
                        } else if (entry.isStale) {
                            append(", ")
                            append(context.getString(R.string.a11y_stale_data))
                        }
                        if (entry.isOutage) {
                            append(", ")
                            append(context.getString(R.string.components_service_outage_badge))
                        }
                    }
                }
                Row(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .semantics { contentDescription = slotDescription },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        provider = ImageProvider(ProviderVisuals.iconRes(snapshot.providerId)),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(
                            ColorProvider(Color(usageStatusIconColor(snapshot.providerId, isDark))),
                        ),
                        modifier = GlanceModifier.size(if (compactFour) 19.dp else 22.dp),
                    )
                    Spacer(GlanceModifier.width(if (compactFour) 4.dp else 6.dp))
                    if (entry == null) {
                        val errorSizes = statusStripTextSizesSp(
                            hasWeekly = false,
                            hasMonthly = false,
                            providerCount = slots.size,
                        )
                        Text(
                            text = "!",
                            style = TextStyle(
                                color = markerColor,
                                fontSize = errorSizes.primarySp.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                        )
                    } else {
                        val secondaryText = entry.secondaryText
                        val weeklyLine = entry.weekly
                        val monthlyLine = entry.monthly
                        val hasSecond = weeklyLine != null || secondaryText != null
                        val hasThird = monthlyLine != null || (weeklyLine != null && secondaryText != null)
                        val sizes = statusStripTextSizesSp(
                            hasWeekly = hasSecond,
                            hasMonthly = hasThird,
                            providerCount = slots.size,
                        )
                        if (marker != null) {
                            Text(
                                text = marker,
                                style = TextStyle(
                                    color = markerColor,
                                    fontSize = if (compactFour) 8.sp else 9.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                maxLines = 1,
                            )
                            Spacer(GlanceModifier.width(1.dp))
                        }
                        Column {
                            val primary = entry.primary
                            if (primary != null) {
                                Text(
                                    text = UsageDisplayFormatter.formatCompactStatusValue(
                                        line = primary,
                                        settings = settings,
                                        cachedRates = fxRates,
                                    ),
                                    style = TextStyle(
                                        color = ColorProvider(
                                            Color(usageStatusTextColor(primary.usedFraction, baseTextColor, backgroundArgb)),
                                        ),
                                        fontSize = sizes.primarySp.sp,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    maxLines = 1,
                                )
                                when {
                                    weeklyLine != null -> {
                                        Text(
                                            text = UsageDisplayFormatter.formatCompactStatusValue(
                                                line = weeklyLine,
                                                settings = settings,
                                                cachedRates = fxRates,
                                            ),
                                            style = TextStyle(
                                                color = ColorProvider(
                                                    Color(usageStatusTextColor(weeklyLine.usedFraction, baseTextColor, backgroundArgb)),
                                                ),
                                                fontSize = sizes.weeklySp.sp,
                                                fontWeight = FontWeight.Bold,
                                            ),
                                            maxLines = 1,
                                        )
                                    }
                                    secondaryText != null -> {
                                        Text(
                                            text = secondaryText,
                                            style = TextStyle(
                                                color = mutedColor,
                                                fontSize = sizes.monthlySp.sp,
                                            ),
                                            maxLines = 1,
                                        )
                                    }
                                }
                                when {
                                    monthlyLine != null -> {
                                        Text(
                                            text = formatMonthlyStatusText(
                                                line = monthlyLine,
                                                displayMode = settings.displayMode,
                                                displayCurrency = settings.displayCurrency,
                                                manualUsdRate = settings.manualUsdRate,
                                                cachedRates = fxRates,
                                            ),
                                            style = TextStyle(
                                                color = ColorProvider(
                                                    Color(usageStatusTextColor(monthlyLine.usedFraction, baseTextColor, backgroundArgb)),
                                                ),
                                                fontSize = sizes.monthlySp.sp,
                                                fontWeight = FontWeight.Bold,
                                            ),
                                            maxLines = 1,
                                        )
                                    }
                                    secondaryText != null && weeklyLine != null -> {
                                        Text(
                                            text = secondaryText,
                                            style = TextStyle(
                                                color = mutedColor,
                                                fontSize = sizes.monthlySp.sp,
                                            ),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    text = entry.primaryText?.value.orEmpty(),
                                    style = TextStyle(
                                        color = ColorProvider(Color(baseTextColor)),
                                        fontSize = sizes.primarySp.sp,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

class UsageStatusStripWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = UsageStatusStripWidget()
}
