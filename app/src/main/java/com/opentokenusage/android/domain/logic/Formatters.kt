package com.opentokenusage.android.domain.logic

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.ResetTimerMode
import com.opentokenusage.android.domain.model.UsageDisplayMode
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class CurrencyInfo(
    val code: String,
    val symbol: String,
    val defaultUsdRate: Double,
)

object CurrencyFormatter {
    val supportedCurrencies = listOf(
        CurrencyInfo("USD", "$", 1.0),
        CurrencyInfo("JPY", "¥", 154.0),
        CurrencyInfo("EUR", "€", 0.92),
        CurrencyInfo("GBP", "£", 0.79),
        CurrencyInfo("CAD", "CA$", 1.39),
        CurrencyInfo("AUD", "A$", 1.53),
        CurrencyInfo("CHF", "CHF ", 0.88),
        CurrencyInfo("CNY", "¥", 7.24),
        CurrencyInfo("INR", "₹", 84.4),
        CurrencyInfo("KRW", "₩", 1390.0),
        CurrencyInfo("BRL", "R$", 5.78),
        CurrencyInfo("MXN", "MX$", 20.1),
        CurrencyInfo("SEK", "kr ", 10.8),
    )

    fun infoFor(code: String): CurrencyInfo =
        supportedCurrencies.firstOrNull { it.code.equals(code, ignoreCase = true) }
            ?: supportedCurrencies.first()

    fun formatUsdAmount(
        usdAmount: Double,
        currencyCode: String,
        manualRate: Double? = null,
        cachedRates: Map<String, Double> = emptyMap(),
    ): String {
        val info = infoFor(currencyCode)
        val rate = when {
            info.code == "USD" -> 1.0
            manualRate != null && manualRate > 0.0 -> manualRate
            else -> cachedRates[info.code] ?: info.defaultUsdRate
        }
        val converted = usdAmount * rate
        val decimals = if (info.code == "JPY" || info.code == "KRW") 0 else 2
        val nf = NumberFormat.getNumberInstance(Locale.US).apply {
            minimumFractionDigits = if (decimals == 0) 0 else if (converted % 1.0 == 0.0) 0 else 2
            maximumFractionDigits = decimals
        }
        return "${info.symbol}${nf.format(converted)}"
    }
}

object UsageDisplayFormatter {
    fun displayedValue(used: Double, limit: Double, mode: UsageDisplayMode): Double =
        when (mode) {
            UsageDisplayMode.LEFT -> max(0.0, limit - used)
            UsageDisplayMode.USED -> max(0.0, used)
        }

    fun formatMetricValue(
        used: Double,
        limit: Double,
        format: MetricFormat,
        settings: AppSettings,
        cachedRates: Map<String, Double> = emptyMap(),
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): String {
        val displayed = displayedValue(used, limit, settings.displayMode)
        val suffixWord = if (settings.displayMode == UsageDisplayMode.LEFT) {
            strings.get(R.string.format_value_suffix_remaining)
        } else {
            strings.get(R.string.format_value_suffix_used)
        }
        return when (format) {
            is MetricFormat.Percent -> {
                val pct = if (limit > 0.0) ((displayed / limit) * 100.0).roundToInt().coerceIn(0, 100) else 0
                if (settings.displayMode == UsageDisplayMode.LEFT) {
                    strings.get(R.string.format_percent_remaining_format, pct)
                } else {
                    strings.get(R.string.format_percent_used_format, pct)
                }
            }
            is MetricFormat.Dollars -> {
                val main = CurrencyFormatter.formatUsdAmount(
                    displayed,
                    settings.displayCurrency,
                    settings.manualUsdRate,
                    cachedRates,
                )
                val total = CurrencyFormatter.formatUsdAmount(
                    limit,
                    settings.displayCurrency,
                    settings.manualUsdRate,
                    cachedRates,
                )
                "$main / $total ($suffixWord)"
            }
            is MetricFormat.Count -> {
                val u = formatCompactNumber(displayed)
                val l = formatCompactNumber(limit)
                val sfx = if (format.suffix.isNotBlank()) " ${format.suffix}" else ""
                "$u / $l$sfx ($suffixWord)"
            }
        }
    }

    fun formatPercentShort(used: Double, limit: Double, mode: UsageDisplayMode): String {
        val value = displayedValue(used, limit, mode)
        val pct = if (limit > 0.0) ((value / limit) * 100.0).roundToInt().coerceIn(0, 100) else 0
        return "$pct%"
    }

    fun formatCompactStatusValue(
        line: MetricLine.Progress,
        settings: AppSettings,
        cachedRates: Map<String, Double> = emptyMap(),
    ): String = formatCompactStatusValue(
        line = line,
        displayMode = settings.displayMode,
        displayCurrency = settings.displayCurrency,
        manualUsdRate = settings.manualUsdRate,
        cachedRates = cachedRates,
    )

    fun formatCompactStatusValue(
        line: MetricLine.Progress,
        displayMode: UsageDisplayMode,
        displayCurrency: String = "USD",
        manualUsdRate: Double? = null,
        cachedRates: Map<String, Double> = emptyMap(),
    ): String = when (line.format) {
        is MetricFormat.Dollars -> CurrencyFormatter.formatUsdAmount(
            usdAmount = displayedValue(line.used, line.limit, displayMode),
            currencyCode = displayCurrency,
            manualRate = manualUsdRate,
            cachedRates = cachedRates,
        )
        is MetricFormat.Count -> formatShortCount(
            displayedValue(line.used, line.limit, displayMode),
        )
        is MetricFormat.Percent -> formatPercentShort(line.used, line.limit, displayMode)
    }

    /**
     * Compact summary of Antigravity's secondary model bars (Claude / Claude Weekly / Argon Weekly).
     * Returns null for providers without secondary models.
     */
    fun formatSecondaryModelsCompact(
        snapshot: ProviderSnapshot,
        settings: AppSettings,
        includeLabels: Boolean = true,
    ): String? = formatSecondaryModelsCompact(snapshot, settings.displayMode, includeLabels)

    fun formatSecondaryModelsCompact(
        snapshot: ProviderSnapshot,
        displayMode: UsageDisplayMode,
        includeLabels: Boolean = true,
    ): String? {
        val secondary = snapshot.secondaryModelLines()
        if (secondary.isEmpty()) return null
        return if (includeLabels) {
            secondary.joinToString(" · ") { line ->
                "${snapshot.displayLineLabel(line)} ${formatPercentShort(line.used, line.limit, displayMode)}"
            }
        } else {
            secondary.joinToString(" / ") { line ->
                formatPercentShort(line.used, line.limit, displayMode)
            }
        }
    }

    fun formatCompactNumber(value: Double): String {
        if (value % 1.0 == 0.0) return value.toLong().toString()
        return String.format(Locale.US, "%.1f", value)
    }

    private fun formatShortCount(value: Double): String {
        val absVal = abs(value)
        val sign = if (value < 0.0) "-" else ""
        return when {
            absVal >= 1_000_000.0 -> {
                val formatted = String.format(Locale.US, "%.1f", absVal / 1_000_000.0).removeSuffix(".0")
                "$sign${formatted}M"
            }
            absVal >= 1_000.0 -> {
                val formatted = String.format(Locale.US, "%.1f", absVal / 1_000.0).removeSuffix(".0")
                if (formatted == "1000") "${sign}1M" else "$sign${formatted}k"
            }
            else -> formatCompactNumber(value)
        }
    }

    fun formatDurationJa(ms: Long, strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK): String {
        val totalMinutes = (ms / 60_000L).coerceAtLeast(0L)
        if (totalMinutes < 1L) return strings.get(R.string.format_duration_less_than_minute)
        val days = totalMinutes / (60L * 24L)
        val hours = (totalMinutes % (60L * 24L)) / 60L
        val mins = totalMinutes % 60L
        return buildString {
            if (days > 0) append(strings.get(R.string.format_duration_days_format, days))
            if (hours > 0) append(strings.get(R.string.format_duration_hours_format, hours))
            if (days == 0L && mins > 0) append(strings.get(R.string.format_duration_minutes_format, mins))
        }
    }

    fun formatResetTime(
        resetsAtMs: Long?,
        nowMs: Long,
        mode: ResetTimerMode,
        clock24h: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault(),
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): String? {
        if (resetsAtMs == null) return null
        val diff = resetsAtMs - nowMs
        if (diff <= 0L) return strings.get(R.string.format_reset_soon)

        return when (mode) {
            ResetTimerMode.RELATIVE -> strings.get(
                R.string.format_reset_relative_suffix_format,
                formatDurationJa(diff, strings),
            )
            ResetTimerMode.ABSOLUTE -> {
                val target = Instant.ofEpochMilli(resetsAtMs).atZone(zoneId)
                val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
                val timeFmt = DateTimeFormatter.ofPattern(
                    if (clock24h) "HH:mm" else strings.get(R.string.format_time_pattern_12h),
                    strings.locale,
                )
                val dateFmt = DateTimeFormatter.ofPattern("M/d", strings.locale)
                if (target.toLocalDate() == today) {
                    strings.get(R.string.format_reset_absolute_today_format, target.format(timeFmt))
                } else {
                    "${target.format(dateFmt)} ${target.format(timeFmt)}"
                }
            }
        }
    }

    fun formatPaceDetailJa(
        pace: PaceResult?,
        limit: Double,
        format: MetricFormat,
        settings: AppSettings,
        cachedRates: Map<String, Double> = emptyMap(),
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): String? {
        if (pace == null) return null
        val prefix = when (pace.tier) {
            PaceTier.AHEAD -> strings.get(R.string.format_pace_tier_ahead)
            PaceTier.ON_TRACK -> strings.get(R.string.format_pace_tier_on_track)
            PaceTier.BEHIND -> strings.get(R.string.format_pace_tier_behind)
        }
        val extra = buildList {
            if (pace.deficit != null && pace.deficit > 0.0) {
                val defStr = when (format) {
                    is MetricFormat.Percent -> "${pace.deficit.roundToInt()}%"
                    is MetricFormat.Dollars -> CurrencyFormatter.formatUsdAmount(
                        pace.deficit,
                        settings.displayCurrency,
                        settings.manualUsdRate,
                        cachedRates,
                    )
                    is MetricFormat.Count -> formatCompactNumber(pace.deficit)
                }
                add(strings.get(R.string.format_pace_deficit_over_format, defStr))
            }
            if (pace.etaToLimitMs != null) {
                add(strings.get(R.string.format_pace_eta_to_limit_format, formatDurationJa(pace.etaToLimitMs, strings)))
            }
        }
        return if (extra.isEmpty()) {
            prefix
        } else {
            "$prefix (${extra.joinToString(strings.get(R.string.format_pace_detail_separator))})"
        }
    }

    fun formatTimeHm(
        timestampMs: Long,
        clock24h: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault(),
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): String {
        val fmt = DateTimeFormatter.ofPattern(if (clock24h) "HH:mm" else "h:mm", strings.locale)
        return Instant.ofEpochMilli(timestampMs).atZone(zoneId).format(fmt)
    }

    fun resetCreditKindLabelJa(kind: String?, strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK): String = when (kind) {
        "fable" -> strings.get(R.string.format_reset_credit_kind_fable)
        "session" -> strings.get(R.string.format_reset_credit_kind_session)
        "weekly" -> strings.get(R.string.format_reset_credit_kind_weekly)
        "full" -> strings.get(R.string.format_reset_credit_kind_full)
        else -> strings.get(R.string.format_reset_credit_kind_default)
    }

    fun resetCreditKindDescriptionJa(kind: String?, strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK): String? = when (kind) {
        "fable" -> strings.get(R.string.format_reset_credit_desc_fable)
        else -> null
    }

    fun formatResetCreditExpiryJa(
        expiresAtMs: Long?,
        nowMs: Long,
        clock24h: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault(),
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): String {
        if (expiresAtMs == null) return strings.get(R.string.format_reset_credit_expiry_unknown)
        val diff = expiresAtMs - nowMs
        if (diff <= 0L) return strings.get(R.string.format_reset_credit_expiry_expired)
        val target = Instant.ofEpochMilli(expiresAtMs).atZone(zoneId)
        val dateFmt = DateTimeFormatter.ofPattern("M/d", strings.locale)
        val timeFmt = DateTimeFormatter.ofPattern(
            if (clock24h) "HH:mm" else strings.get(R.string.format_time_pattern_12h),
            strings.locale,
        )
        return strings.get(
            R.string.format_reset_credit_expiry_format,
            formatDurationJa(diff, strings),
            target.format(dateFmt),
            target.format(timeFmt),
        )
    }
}
