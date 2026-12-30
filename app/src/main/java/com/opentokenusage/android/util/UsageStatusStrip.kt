package com.opentokenusage.android.util

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.UsageDisplayMode
import java.util.Locale
import kotlin.math.abs

/** Selected progress lines for one provider cell in the status strip. */
internal data class StatusStripLines(
    val primary: MetricLine.Progress,
    val weekly: MetricLine.Progress? = null,
    val monthly: MetricLine.Progress? = null,
    val secondaryText: String? = null,
) {
    fun toList(): List<MetricLine.Progress> = listOfNotNull(primary, weekly, monthly)
}

/** One provider cell in the status strip shared by the notification and the 1x3 widget. */
internal data class UsageStatusEntry(
    val snapshot: ProviderSnapshot,
    val primary: MetricLine.Progress? = null,
    val weekly: MetricLine.Progress? = null,
    val monthly: MetricLine.Progress? = null,
    val secondaryText: String? = null,
    val primaryText: MetricLine.Text? = null,
) {
    val lines: List<MetricLine.Progress>
        get() = listOfNotNull(primary, weekly, monthly)

    val hasError: Boolean
        get() = !snapshot.errorMessage.isNullOrBlank()

    val isStale: Boolean
        get() = snapshot.isStale

    val isOutage: Boolean
        get() = snapshot.serviceStatus?.isOutage == true
}

/**
 * A home-screen status strip cell. [entry] is null for a provider whose first fetch failed
 * before any progress line was cached, so the widget can still show an error slot for it.
 */
internal data class UsageStatusSlot(
    val snapshot: ProviderSnapshot,
    val entry: UsageStatusEntry?,
) {
    val isErrorOnly: Boolean
        get() = entry == null
}

internal data class StatusStripTextSizesSp(
    val primarySp: Float,
    val weeklySp: Float,
    val monthlySp: Float,
)

internal const val MAX_USAGE_STATUS_PROVIDERS = 4

private const val HOUR_MS = 3600_000L
private const val DAY_MS = 24L * HOUR_MS
private const val WEEK_MS = 7L * DAY_MS
private const val MONTHLY_MIN_MS = 28L * DAY_MS - 12L * HOUR_MS
private const val MONTHLY_MAX_MS = 31L * DAY_MS + 12L * HOUR_MS

/** Provider logos drawn with white glyphs need a tint that follows the strip background. */
private val MONOCHROME_GLYPH_PROVIDERS = setOf("elevenlabs", "grok", "opencode-go", "opendesign")

/**
 * Picks the same providers, in the same order, for both the persistent notification
 * and the home-screen status strip: one cell per provider, capped at four.
 */
internal fun usageStatusEntries(
    snapshots: List<ProviderSnapshot>,
    includeMonthly: Boolean = false,
    displayMode: UsageDisplayMode = UsageDisplayMode.USED,
): List<UsageStatusEntry> =
    snapshots.mapNotNull { snapshot -> statusEntryFor(snapshot, includeMonthly, displayMode) }
        .distinctBy { it.snapshot.providerId }
        .take(MAX_USAGE_STATUS_PROVIDERS)

/**
 * Widget slots keep providers with progress lines (including stale data) and add error-only
 * slots for providers that have failed before reporting any progress. Capped at four.
 */
internal fun usageStatusSlots(
    snapshots: List<ProviderSnapshot>,
    includeMonthly: Boolean = false,
    displayMode: UsageDisplayMode = UsageDisplayMode.USED,
): List<UsageStatusSlot> =
    snapshots.mapNotNull { snapshot ->
        val entry = statusEntryFor(snapshot, includeMonthly, displayMode)
        when {
            entry != null -> UsageStatusSlot(snapshot = snapshot, entry = entry)
            !snapshot.errorMessage.isNullOrBlank() -> UsageStatusSlot(snapshot = snapshot, entry = null)
            else -> null
        }
    }
        .distinctBy { it.snapshot.providerId }
        .take(MAX_USAGE_STATUS_PROVIDERS)

private fun statusEntryFor(
    snapshot: ProviderSnapshot,
    includeMonthly: Boolean,
    displayMode: UsageDisplayMode,
): UsageStatusEntry? {
    selectStatusStripLines(snapshot, includeMonthly, displayMode)?.let { selected ->
        return UsageStatusEntry(
            snapshot = snapshot,
            primary = selected.primary,
            weekly = selected.weekly,
            monthly = selected.monthly,
            secondaryText = selected.secondaryText,
        )
    }
    val primaryText = selectStatusStripText(snapshot) ?: return null
    return UsageStatusEntry(
        snapshot = snapshot,
        primary = null,
        primaryText = primaryText,
    )
}

internal fun selectStatusStripText(snapshot: ProviderSnapshot): MetricLine.Text? =
    snapshot.overviewLines()
        .filterIsInstance<MetricLine.Text>()
        .firstOrNull { it.value.isNotBlank() }

/**
 * Compact warning marker overlaid on a status strip slot: "!" for fetch errors / stale data
 * and "⚠" for a provider outage. Returns null when the slot is healthy.
 */
internal fun statusStripWarningMarker(snapshot: ProviderSnapshot): String? = when {
    !snapshot.errorMessage.isNullOrBlank() || snapshot.isStale -> "!"
    snapshot.serviceStatus?.isOutage == true -> "⚠"
    else -> null
}

internal fun usageStatusIconColor(providerId: String, darkBackground: Boolean): Int {
    val id = providerId.lowercase()
    if (id in MONOCHROME_GLYPH_PROVIDERS) {
        return if (darkBackground) Color.WHITE else Color.BLACK
    }
    return (ProviderId.fromId(id)?.brandColorRgb ?: 0xFF9CA3AF).toInt()
}

/**
 * Blends the usage scale from the strip's base text color through yellow and orange
 * to red, then lifts contrast against the strip background.
 */
internal fun usageStatusTextColor(
    usedFraction: Double,
    baseColor: Int,
    backgroundColor: Int,
): Int {
    val usedPercent = usedFraction.coerceIn(0.0, 1.0) * 100.0
    val stops = listOf(
        0.0 to baseColor,
        45.0 to Color.rgb(250, 204, 21),
        75.0 to Color.rgb(251, 146, 60),
        92.0 to Color.rgb(239, 68, 68),
    )
    for (index in 1 until stops.size) {
        val (end, endColor) = stops[index]
        if (usedPercent <= end) {
            val (start, startColor) = stops[index - 1]
            val fraction = ((usedPercent - start) / (end - start)).toFloat()
            return readableStatusColor(ColorUtils.blendARGB(startColor, endColor, fraction), backgroundColor)
        }
    }
    return readableStatusColor(stops.last().second, backgroundColor)
}

private fun readableStatusColor(color: Int, background: Int): Int {
    if (ColorUtils.calculateContrast(color, background) >= 3.0) return color
    val target = if (ColorUtils.calculateLuminance(background) > 0.5) Color.BLACK else Color.WHITE
    for (step in 1..10) {
        val adjusted = ColorUtils.blendARGB(color, target, step / 10f)
        if (ColorUtils.calculateContrast(adjusted, background) >= 3.0) return adjusted
    }
    return target
}

internal fun isWeeklyStatusLine(line: MetricLine.Progress): Boolean =
    line.period.equals("weekly", ignoreCase = true) ||
        (line.periodDurationMs != null && abs(line.periodDurationMs - WEEK_MS) < DAY_MS)

internal fun isMonthlyStatusLine(line: MetricLine.Progress): Boolean {
    if (isWeeklyStatusLine(line)) return false
    if (line.period.equals("monthly", ignoreCase = true) || line.period.equals("month", ignoreCase = true)) {
        return true
    }
    val periodMs = line.periodDurationMs
    if (periodMs != null && periodMs in MONTHLY_MIN_MS..MONTHLY_MAX_MS) {
        return true
    }
    val lowerLabel = line.label.lowercase(Locale.ROOT)
    // Labels reach us localized from the data layer, so match both English and Japanese wording.
    return "month" in lowerLabel ||
        "30d" in lowerLabel ||
        "月間" in line.label ||
        "月次" in line.label ||
        "30日" in line.label
}

internal fun selectStatusStripLines(
    snapshot: ProviderSnapshot,
    includeMonthly: Boolean = false,
    displayMode: UsageDisplayMode = UsageDisplayMode.USED,
): StatusStripLines? {
    val overviewProgress = snapshot.overviewLines().filterIsInstance<MetricLine.Progress>()
    val primary = overviewProgress.minByOrNull { it.primaryOrder ?: Int.MAX_VALUE } ?: return null
    val weekly = overviewProgress.firstOrNull { line ->
        line != primary && isWeeklyStatusLine(line)
    }
    val monthly = if (includeMonthly && !isMonthlyStatusLine(primary)) {
        val candidates = overviewProgress + snapshot.lines
            .filter { it.scope == "detail" }
            .filterIsInstance<MetricLine.Progress>()
        candidates.firstOrNull { line ->
            line != primary && line != weekly && isMonthlyStatusLine(line)
        }
    } else {
        null
    }
    return StatusStripLines(
        primary = primary,
        weekly = weekly,
        monthly = monthly,
        secondaryText = null,
    )
}

internal fun statusNotificationLines(
    snapshot: ProviderSnapshot,
    includeMonthly: Boolean = false,
): List<MetricLine.Progress> =
    selectStatusStripLines(snapshot, includeMonthly)?.toList().orEmpty()

internal fun formatMonthlyStatusText(
    line: MetricLine.Progress,
    displayMode: UsageDisplayMode,
    displayCurrency: String = "USD",
    manualUsdRate: Double? = null,
    cachedRates: Map<String, Double> = emptyMap(),
): String = UsageDisplayFormatter.formatCompactStatusValue(
    line = line,
    displayMode = displayMode,
    displayCurrency = displayCurrency,
    manualUsdRate = manualUsdRate,
    cachedRates = cachedRates,
)

internal fun formatStatusPreviewText(
    entries: List<UsageStatusEntry>,
    displayMode: UsageDisplayMode,
    outageLabel: String,
    errorLabel: String? = null,
    staleLabel: String? = null,
    displayCurrency: String = "USD",
    manualUsdRate: Double? = null,
    cachedRates: Map<String, Double> = emptyMap(),
): String = entries.joinToString(" · ") { entry ->
    val parts = buildList {
        val primary = entry.primary
        if (primary != null) {
            add(
                UsageDisplayFormatter.formatCompactStatusValue(
                    line = primary,
                    displayMode = displayMode,
                    displayCurrency = displayCurrency,
                    manualUsdRate = manualUsdRate,
                    cachedRates = cachedRates,
                ),
            )
            entry.weekly?.let {
                add(
                    UsageDisplayFormatter.formatCompactStatusValue(
                        line = it,
                        displayMode = displayMode,
                        displayCurrency = displayCurrency,
                        manualUsdRate = manualUsdRate,
                        cachedRates = cachedRates,
                    ),
                )
            }
            entry.monthly?.let {
                add(
                    formatMonthlyStatusText(
                        line = it,
                        displayMode = displayMode,
                        displayCurrency = displayCurrency,
                        manualUsdRate = manualUsdRate,
                        cachedRates = cachedRates,
                    ),
                )
            }
        } else {
            entry.primaryText?.value?.takeIf { it.isNotBlank() }?.let(::add)
        }
    }
    val marks = buildList {
        if (entry.isOutage) add(outageLabel)
        when {
            entry.isStale -> (staleLabel ?: errorLabel)?.let(::add)
            entry.hasError -> errorLabel?.let(::add)
        }
    }
    val markPrefix = if (marks.isEmpty()) "" else "${marks.joinToString(" ")} "
    val secondarySuffix = entry.secondaryText?.let { " ($it)" }.orEmpty()
    "${markPrefix}${entry.snapshot.displayName} ${parts.joinToString(" / ")}$secondarySuffix"
}

/**
 * Keeps exact legacy 14sp / 12sp typography whenever the monthly line is absent,
 * and compacts slightly when three lines stack so the 48dp notification strip and
 * 1x3 home-screen widget never clip vertically. When four providers share the strip
 * every cell gets a little narrower, so fonts shrink one step further.
 */
internal fun statusStripTextSizesSp(
    hasWeekly: Boolean,
    hasMonthly: Boolean,
    providerCount: Int = 1,
): StatusStripTextSizesSp = when {
    providerCount >= 4 -> if (hasWeekly && hasMonthly) {
        StatusStripTextSizesSp(primarySp = 11.5f, weeklySp = 9.5f, monthlySp = 8.5f)
    } else {
        StatusStripTextSizesSp(primarySp = 12.5f, weeklySp = 10f, monthlySp = 9f)
    }
    !hasMonthly -> StatusStripTextSizesSp(primarySp = 14f, weeklySp = 12f, monthlySp = 10f)
    hasWeekly -> StatusStripTextSizesSp(primarySp = 13f, weeklySp = 11f, monthlySp = 9f)
    else -> StatusStripTextSizesSp(primarySp = 14f, weeklySp = 12f, monthlySp = 10f)
}
