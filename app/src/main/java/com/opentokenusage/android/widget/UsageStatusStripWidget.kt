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
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.opentokenusage.android.MainActivity
import com.opentokenusage.android.OpenTokenUsageApp
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.AppThemeMode
import com.opentokenusage.android.ui.theme.ProviderVisuals
import com.opentokenusage.android.util.UsageStatusEntry
import com.opentokenusage.android.util.formatMonthlyStatusText
import com.opentokenusage.android.util.statusStripTextSizesSp
import com.opentokenusage.android.util.usageStatusEntries
import com.opentokenusage.android.util.usageStatusIconColor
import com.opentokenusage.android.util.usageStatusTextColor

/**
 * 3x1 home-screen mirror of the persistent notification strip: one cell per provider
 * with the provider icon and the primary / weekly percentages.
 */
class UsageStatusStripWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as? OpenTokenUsageApp
        val repo = app?.container?.repository
        repo?.initialize()

        val settings = repo?.settings?.value ?: AppSettings()
        val entries = usageStatusEntries(
            snapshots = repo?.orderedDisplaySnapshots().orEmpty(),
            includeMonthly = settings.showMonthlyUsage,
            displayMode = settings.displayMode,
        )
        val isDark = WidgetPalette.isDarkStatic(context, settings.themeMode)

        provideContent {
            StatusStripContent(
                context = context,
                entries = entries,
                settings = settings,
                isDark = isDark,
            )
        }
    }
}

@Composable
private fun StatusStripContent(
    context: Context,
    entries: List<UsageStatusEntry>,
    settings: AppSettings,
    isDark: Boolean,
) {
    val openAppIntent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val themeMode = settings.themeMode
    val mutedColor = WidgetPalette.textMuted(themeMode)
    val backgroundArgb = statusStripBackground(themeMode, isDark)
    val baseTextColor = if (isDark) Color(0xFFFFFFFF).toArgb() else Color(0xFF1A1A1A).toArgb()
    val compactFour = entries.size >= 4

    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(WidgetPalette.bg(themeMode))
            .cornerRadius(16.dp)
            .clickable(actionStartActivity(openAppIntent))
            .padding(horizontal = if (compactFour) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entries.isEmpty()) {
            Box(
                modifier = GlanceModifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "プロバイダー未接続",
                    style = TextStyle(color = mutedColor, fontSize = 12.sp),
                    maxLines = 1,
                )
            }
        } else {
            entries.forEach { entry ->
                Row(
                    modifier = GlanceModifier.defaultWeight(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        provider = ImageProvider(ProviderVisuals.iconRes(entry.snapshot.providerId)),
                        contentDescription = entry.snapshot.displayName,
                        colorFilter = ColorFilter.tint(
                            ColorProvider(Color(usageStatusIconColor(entry.snapshot.providerId, isDark))),
                        ),
                        modifier = GlanceModifier.size(if (compactFour) 19.dp else 22.dp),
                    )
                    Spacer(GlanceModifier.width(if (compactFour) 4.dp else 6.dp))
                    Column {
                        val secondaryText = entry.secondaryText
                        val weeklyLine = entry.weekly
                        val monthlyLine = entry.monthly
                        val hasSecond = weeklyLine != null || secondaryText != null
                        val hasThird = monthlyLine != null || (weeklyLine != null && secondaryText != null)
                        val sizes = statusStripTextSizesSp(
                            hasWeekly = hasSecond,
                            hasMonthly = hasThird,
                            providerCount = entries.size,
                        )
                        Text(
                            text = UsageDisplayFormatter.formatPercentShort(
                                entry.primary.used,
                                entry.primary.limit,
                                settings.displayMode,
                            ),
                            style = TextStyle(
                                color = ColorProvider(
                                    Color(usageStatusTextColor(entry.primary.usedFraction, baseTextColor, backgroundArgb)),
                                ),
                                fontSize = sizes.primarySp.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                        )
                        when {
                            weeklyLine != null -> {
                                Text(
                                    text = UsageDisplayFormatter.formatPercentShort(
                                        weeklyLine.used,
                                        weeklyLine.limit,
                                        settings.displayMode,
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
                                    text = formatMonthlyStatusText(monthlyLine, settings.displayMode),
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
                    }
                }
            }
        }
    }
}

private fun statusStripBackground(mode: AppThemeMode, isDark: Boolean): Int = when (mode) {
    AppThemeMode.OLED_DARK -> Color(0xFF000000).toArgb()
    AppThemeMode.LIGHT -> Color(0xFFFAFAFA).toArgb()
    AppThemeMode.SYSTEM -> if (isDark) Color(0xFF000000).toArgb() else Color(0xFFFAFAFA).toArgb()
}

class UsageStatusStripWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = UsageStatusStripWidget()
}
