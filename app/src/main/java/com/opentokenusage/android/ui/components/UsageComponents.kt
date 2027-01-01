package com.opentokenusage.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentokenusage.android.R
import com.opentokenusage.android.domain.logic.PaceCalculator
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.FetchFailureCause
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.domain.model.diagnoseFetchFailure
import com.opentokenusage.android.ui.rememberProviderStrings
import com.opentokenusage.android.ui.theme.LocalOtuColors
import com.opentokenusage.android.ui.theme.OtuMonoStyle
import com.opentokenusage.android.ui.theme.OtuShapes
import com.opentokenusage.android.ui.theme.ProviderVisuals
import com.opentokenusage.android.ui.theme.otuCardShadow

/**
 * Renders an OpenTokenUsage-faithful horizontal progress bar with uniform-pace
 * vertical marker needle and alert threshold ticks.
 */
@Composable
fun UsageProgressBar(
    usedFraction: Float,
    displayedFraction: Float,
    fillColor: Color,
    paceElapsedFraction: Float?,
    threshold1Pct: Int,
    threshold2Pct: Int,
    displayMode: UsageDisplayMode,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val colors = LocalOtuColors.current
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(14.dp)
            .semantics {
                if (contentDescription != null) this.contentDescription = contentDescription
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = usedFraction.coerceIn(0f, 1f),
                    range = 0f..1f,
                )
            },
    ) {
        val trackHeight = 7.dp.toPx()
        val topY = (size.height - trackHeight) / 2f
        val corner = CornerRadius(trackHeight / 2f, trackHeight / 2f)

        // Background track
        drawRoundRect(
            color = colors.track,
            topLeft = Offset(0f, topY),
            size = Size(size.width, trackHeight),
            cornerRadius = corner,
        )

        // Alert threshold notches inside track (flipped in LEFT mode to match bar fill position)
        listOf(threshold1Pct, threshold2Pct)
            .filter { it in 1..99 }
            .forEach { pct ->
                val rawPos = pct / 100f
                val pos = if (displayMode == UsageDisplayMode.LEFT) 1f - rawPos else rawPos
                val x = (size.width * pos).coerceIn(2f, size.width - 2f)
                drawLine(
                    color = colors.textMuted.copy(alpha = 0.5f),
                    start = Offset(x, topY + 1f),
                    end = Offset(x, topY + trackHeight - 1f),
                    strokeWidth = 1.dp.toPx(),
                )
            }

        // Filled bar
        val clampedFill = displayedFraction.coerceIn(0f, 1f)
        if (clampedFill > 0.005f) {
            drawRoundRect(
                color = fillColor,
                topLeft = Offset(0f, topY),
                size = Size((size.width * clampedFill).coerceAtLeast(trackHeight), trackHeight),
                cornerRadius = corner,
            )
        }

        // Uniform-pace marker needle (extends above & below track)
        if (paceElapsedFraction != null && paceElapsedFraction in 0.02f..0.99f) {
            val markerFraction = if (displayMode == UsageDisplayMode.LEFT) {
                1f - paceElapsedFraction
            } else {
                paceElapsedFraction
            }
            val x = (size.width * markerFraction).coerceIn(2f, size.width - 2f)
            drawLine(
                color = colors.textPrimary.copy(alpha = 0.85f),
                start = Offset(x, 1.dp.toPx()),
                end = Offset(x, size.height - 1.dp.toPx()),
                strokeWidth = 1.8.dp.toPx(),
            )
        }
    }
}

@Composable
fun UsageSparklineChart(
    values: List<Double>,
    barColor: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val colors = LocalOtuColors.current
    if (values.isEmpty()) return
    val maxVal = (values.maxOrNull() ?: 100.0).coerceAtLeast(1.0)
    val semanticsModifier = if (contentDescription != null) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else {
        Modifier
    }
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .then(semanticsModifier),
    ) {
        val count = values.size
        val gap = 3.dp.toPx()
        val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2.dp.toPx())
        values.forEachIndexed { idx, v ->
            val hFraction = (v / maxVal).toFloat().coerceIn(0f, 1f)
            val barHeight = (size.height * hFraction).coerceAtLeast(2.dp.toPx())
            val x = idx * (barWidth + gap)
            drawRoundRect(
                color = if (hFraction > 0.85f) colors.paceRed else barColor.copy(alpha = 0.85f),
                topLeft = Offset(x, size.height - barHeight),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
            )
        }
    }
}

@Composable
fun ServiceOutageBadge(
    modifier: Modifier = Modifier,
) {
    val colors = LocalOtuColors.current
    val badgeDescription = stringResource(R.string.components_service_outage_badge)
    Row(
        modifier = modifier
            .clip(OtuShapes.chip)
            .background(colors.warningBg)
            .border(1.dp, colors.warningBorder, OtuShapes.chip)
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .clearAndSetSemantics { contentDescription = badgeDescription },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.WarningAmber,
            contentDescription = null,
            tint = colors.paceRed,
            modifier = Modifier.size(11.dp),
        )
        Text(
            text = stringResource(R.string.components_service_outage_badge),
            color = colors.paceRed,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
fun FetchErrorBanner(
    snapshot: ProviderSnapshot,
    modifier: Modifier = Modifier,
) {
    val errorMessage = snapshot.errorMessage?.takeIf { it.isNotBlank() } ?: return
    val colors = LocalOtuColors.current
    val diagnosis = diagnoseFetchFailure(
        errorMessage = errorMessage,
        serviceStatus = snapshot.serviceStatus,
        isAuthError = snapshot.errorIsAuth,
        statusCode = snapshot.errorStatusCode,
    )
    val accentColor = when (diagnosis?.cause) {
        FetchFailureCause.SERVICE_OUTAGE -> colors.paceYellow
        else -> colors.paceRed
    }
    val summaryText = diagnosis?.let { stringResource(it.summaryResId) }
    val serviceDescription = diagnosis?.serviceDescription?.takeIf { it.isNotBlank() }
    val messageText = if (snapshot.isStale) {
        stringResource(R.string.components_stale_data_format, errorMessage)
    } else {
        errorMessage
    }
    val bannerDescription = listOfNotNull(summaryText, serviceDescription, messageText).joinToString(". ")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(OtuShapes.control)
            .background(colors.warningBg)
            .border(1.dp, colors.warningBorder, OtuShapes.control)
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .clearAndSetSemantics { contentDescription = bannerDescription },
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.WarningAmber,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(15.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (summaryText != null) {
                Text(
                    text = summaryText,
                    color = accentColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 15.sp,
                )
                if (serviceDescription != null) {
                    Text(
                        text = serviceDescription,
                        color = colors.textSecondary,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                    )
                }
            }
            Text(
                text = messageText,
                color = colors.textPrimary,
                fontSize = 11.sp,
                lineHeight = 15.sp,
            )
        }
    }
}

@Composable
fun ProviderCard(
    snapshot: ProviderSnapshot,
    settings: AppSettings,
    cachedRates: Map<String, Double>,
    nowMs: Long,
    onCardClick: () -> Unit,
    onToggleResetMode: () -> Unit,
    modifier: Modifier = Modifier,
    isPinned: Boolean = false,
    onTogglePin: (() -> Unit)? = null,
) {
    val colors = LocalOtuColors.current
    val formatterStrings = rememberProviderStrings()
    val tint = ProviderVisuals.iconTint(snapshot.providerId, colors.isDark)
    val barColor = ProviderVisuals.barColor(snapshot.providerId, colors.isDark)
    val tnumStyle = OtuMonoStyle
    val tnumSansStyle = TextStyle(fontFeatureSettings = "tnum")
    val cardStateDescription = when {
        !snapshot.errorMessage.isNullOrBlank() && snapshot.isStale ->
            stringResource(R.string.a11y_stale_data)
        !snapshot.errorMessage.isNullOrBlank() ->
            stringResource(R.string.a11y_error_state)
        snapshot.isStale ->
            stringResource(R.string.a11y_stale_data)
        snapshot.serviceStatus?.isOutage == true ->
            stringResource(R.string.components_service_outage_badge)
        else -> null
    }
    val detailsLabel = stringResource(R.string.components_details_cd)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .otuCardShadow(colors, OtuShapes.card)
            .semantics {
                if (cardStateDescription != null) stateDescription = cardStateDescription
            }
            .clickable(onClickLabel = detailsLabel, onClick = onCardClick),
        shape = OtuShapes.card,
        color = colors.card,
        border = BorderStroke(0.75.dp, colors.border.copy(alpha = if (colors.isDark) 1f else 0.7f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Card Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(OtuShapes.chip)
                        .background(colors.elevatedSurface)
                        .border(0.75.dp, colors.border, OtuShapes.chip),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(ProviderVisuals.iconRes(snapshot.providerId)),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(16.dp),
                    )
                }

                Spacer(Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = snapshot.displayName,
                            color = colors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (!snapshot.plan.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(OtuShapes.chip)
                                    .background(colors.elevatedSurface)
                                    .border(0.75.dp, colors.border, OtuShapes.chip)
                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                            ) {
                                Text(
                                    text = snapshot.plan,
                                    color = colors.textSecondary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    if (snapshot.accountLabel.isNotBlank()) {
                        Text(
                            text = snapshot.accountLabel,
                            color = colors.textMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (snapshot.serviceStatus?.isOutage == true) {
                    Spacer(Modifier.width(6.dp))
                    ServiceOutageBadge()
                    Spacer(Modifier.width(4.dp))
                }

                if (onTogglePin != null) {
                    IconButton(
                        onClick = onTogglePin,
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            imageVector = if (isPinned) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            contentDescription = stringResource(
                                if (isPinned) R.string.a11y_unpin_provider else R.string.a11y_pin_provider,
                            ),
                            tint = if (isPinned) colors.paceYellow else colors.textMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(2.dp))
                }

                Icon(
                    imageVector = Icons.Outlined.ChevronRight,
                    contentDescription = null,
                    tint = colors.textMuted,
                    modifier = Modifier.size(18.dp),
                )
            }

            // Error / Stale Banner
            if (!snapshot.errorMessage.isNullOrBlank()) {
                FetchErrorBanner(snapshot = snapshot)
            }

            // Metrics
            val overview = snapshot.homeOverviewLines().take(settings.overviewMaxLines)
            if (overview.isEmpty() && snapshot.errorMessage.isNullOrBlank()) {
                Text(
                    text = if (snapshot.fetchedAtMs == 0L) {
                        stringResource(R.string.components_waiting_for_update)
                    } else {
                        stringResource(R.string.components_no_metrics)
                    },
                    color = colors.textMuted,
                    fontSize = 12.sp,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    for (line in overview) {
                        when (line) {
                            is MetricLine.Progress -> {
                                val pace = PaceCalculator.calculate(
                                    used = line.used,
                                    limit = line.limit,
                                    resetsAtMs = line.resetsAtMs,
                                    periodDurationMs = line.periodDurationMs,
                                    nowMs = nowMs,
                                    workdays = settings.workdaysOnlyWeeklyPace,
                                )
                                val displayedFrac = if (settings.displayMode == UsageDisplayMode.LEFT) {
                                    line.remainingFraction.toFloat()
                                } else {
                                    line.usedFraction.toFloat()
                                }
                                val valueStr = UsageDisplayFormatter.formatMetricValue(
                                    line.used,
                                    line.limit,
                                    line.format,
                                    settings,
                                    cachedRates,
                                    formatterStrings,
                                )
                                val resetStr = UsageDisplayFormatter.formatResetTime(
                                    line.resetsAtMs,
                                    nowMs,
                                    settings.resetTimerMode,
                                    settings.clock24h,
                                    strings = formatterStrings,
                                )
                                val paceDetail = if (pace?.tier != null) {
                                    UsageDisplayFormatter.formatPaceDetailJa(
                                        pace = pace,
                                        limit = line.limit,
                                        format = line.format,
                                        settings = settings,
                                        cachedRates = cachedRates,
                                        strings = formatterStrings,
                                    )
                                } else {
                                    null
                                }

                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (pace != null) {
                                            Box(
                                                modifier = Modifier
                                                    .size(7.dp)
                                                    .clip(CircleShape)
                                                    .background(colors.paceColor(pace.tier)),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        Text(
                                            text = snapshot.displayLineLabel(line),
                                            color = colors.textSecondary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = valueStr,
                                            style = tnumStyle,
                                            color = colors.textPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }

                                    val (threshold1Pct, threshold2Pct) = settings.effectiveAlertThresholds(snapshot.accountId)
                                    val progressBaseDescription = stringResource(
                                        R.string.components_usage_progress_cd_format,
                                        snapshot.displayLineLabel(line),
                                        valueStr,
                                    )
                                    val progressStateSuffix = when {
                                        snapshot.isStale -> stringResource(R.string.a11y_stale_data)
                                        !snapshot.errorMessage.isNullOrBlank() -> stringResource(R.string.a11y_error_state)
                                        else -> null
                                    }
                                    val progressDescription = if (progressStateSuffix != null) {
                                        "$progressBaseDescription, $progressStateSuffix"
                                    } else {
                                        progressBaseDescription
                                    }
                                    UsageProgressBar(
                                        usedFraction = line.usedFraction.toFloat(),
                                        displayedFraction = displayedFrac,
                                        fillColor = barColor,
                                        paceElapsedFraction = if (settings.showPaceMarkers) {
                                            pace?.elapsedFraction?.toFloat()
                                        } else {
                                            null
                                        },
                                        threshold1Pct = threshold1Pct,
                                        threshold2Pct = threshold2Pct,
                                        displayMode = settings.displayMode,
                                        contentDescription = progressDescription,
                                    )

                                    if (resetStr != null || paceDetail != null) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = paceDetail ?: "",
                                                style = tnumSansStyle,
                                                color = if (pace != null) colors.paceColor(pace.tier) else colors.textMuted,
                                                fontSize = 10.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (resetStr != null) {
                                                Text(
                                                    text = resetStr,
                                                    style = tnumSansStyle,
                                                    color = colors.textMuted,
                                                    fontSize = 10.sp,
                                                    modifier = Modifier
                                                        .clip(OtuShapes.chip)
                                                        .clickable(onClick = onToggleResetMode)
                                                        .padding(horizontal = 3.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            is MetricLine.Text -> {
                                val valueColor = parseLineColorOrNull(line.colorHex) ?: colors.textPrimary
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = snapshot.displayLineLabel(line),
                                        color = colors.textSecondary,
                                        fontSize = 12.sp,
                                    )
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = line.value,
                                            style = tnumStyle,
                                            color = valueColor,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        if (!line.subtitle.isNullOrBlank()) {
                                            Text(
                                                text = line.subtitle,
                                                color = colors.textMuted,
                                                fontSize = 10.sp,
                                            )
                                        }
                                    }
                                }
                            }

                            is MetricLine.Badge -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = snapshot.displayLineLabel(line),
                                        color = colors.textSecondary,
                                        fontSize = 12.sp,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(OtuShapes.chip)
                                            .background(colors.elevatedSurface)
                                            .border(0.75.dp, colors.border, OtuShapes.chip)
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = line.text,
                                            color = colors.textPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }

                            is MetricLine.BarChart -> {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    val chartLabel = snapshot.displayLineLabel(line)
                                    Text(chartLabel, color = colors.textSecondary, fontSize = 11.sp)
                                    UsageSparklineChart(
                                        values = line.values,
                                        barColor = barColor,
                                        contentDescription = chartLabel,
                                    )
                                }
                            }

                            is MetricLine.ResetCredit -> {
                                val activeCount = line.activeCount(nowMs)
                                if (activeCount > 0) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(snapshot.displayLineLabel(line), color = colors.textSecondary, fontSize = 12.sp)
                                        Text(
                                            text = stringResource(R.string.common_reset_credits_available, activeCount),
                                            style = tnumSansStyle,
                                            color = colors.textPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun parseLineColorOrNull(colorHex: String?): Color? {
    val trimmed = colorHex?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { Color(android.graphics.Color.parseColor(trimmed)) }.getOrNull()
}
