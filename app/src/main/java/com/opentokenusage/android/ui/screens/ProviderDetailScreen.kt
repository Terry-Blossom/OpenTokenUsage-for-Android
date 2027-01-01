package com.opentokenusage.android.ui.screens

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentokenusage.android.R
import com.opentokenusage.android.domain.logic.PaceCalculator
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.AccountAlertThresholds
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.domain.model.UsageHistoryEntry
import com.opentokenusage.android.ui.components.FetchErrorBanner
import com.opentokenusage.android.ui.components.ServiceOutageBadge
import com.opentokenusage.android.ui.components.UsageProgressBar
import com.opentokenusage.android.ui.components.UsageSparklineChart
import com.opentokenusage.android.ui.components.parseLineColorOrNull
import com.opentokenusage.android.ui.rememberProviderStrings
import com.opentokenusage.android.ui.theme.LocalOtuColors
import com.opentokenusage.android.ui.theme.OtuDisplayFont
import com.opentokenusage.android.ui.theme.OtuMonoStyle
import com.opentokenusage.android.ui.theme.OtuShapes
import com.opentokenusage.android.ui.theme.ProviderVisuals
import com.opentokenusage.android.ui.theme.otuCardShadow
import com.opentokenusage.android.widget.UsageSingleWidgetReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderDetailScreen(
    snapshot: ProviderSnapshot?,
    history: List<UsageHistoryEntry>,
    settings: AppSettings,
    fxRates: Map<String, Double>,
    isOwnedAccount: Boolean,
    isRefreshing: Boolean,
    onRefresh: suspend () -> Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleResetMode: () -> Unit,
    onUpdateAlertThresholds: (AccountAlertThresholds?) -> Unit = {},
    onBack: () -> Unit,
) {
    val colors = LocalOtuColors.current
    val context = LocalContext.current
    val formatterStrings = rememberProviderStrings()
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val refreshFailedMessage = stringResource(R.string.detail_refresh_failed)
    val refreshingDescription = stringResource(R.string.a11y_refreshing)
    var showDeleteConfirm by remember { mutableStateOf(false) }

    fun triggerRefresh() {
        scope.launch {
            val ok = try {
                onRefresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (!ok) {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(refreshFailedMessage)
            }
        }
    }

    if (snapshot == null) {
        LaunchedEffectOnMissing(onBack)
        return
    }

    val provider = ProviderId.fromId(snapshot.providerId)
    val tint = ProviderVisuals.iconTint(snapshot.providerId, colors.isDark)
    val barColor = ProviderVisuals.barColor(snapshot.providerId, colors.isDark)
    val nowMs = System.currentTimeMillis()
    val tnum = OtuMonoStyle
    val tnumSans = TextStyle(fontFeatureSettings = "tnum")

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.detail_delete_dialog_title, snapshot.displayName)) },
            text = { Text(stringResource(R.string.detail_delete_dialog_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete()
                        onBack()
                    },
                ) {
                    Text(stringResource(R.string.common_delete), color = colors.paceRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            painter = painterResource(ProviderVisuals.iconRes(snapshot.providerId)),
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            snapshot.displayName,
                            color = colors.textPrimary,
                            fontFamily = OtuDisplayFont,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = colors.textPrimary)
                    }
                },
                actions = {
                    if (isOwnedAccount) {
                        IconButton(onClick = { triggerRefresh() }, enabled = !isRefreshing) {
                            if (isRefreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .semantics { contentDescription = refreshingDescription },
                                    strokeWidth = 2.dp,
                                    color = colors.accent,
                                )
                            } else {
                                Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.common_refresh), tint = colors.textPrimary)
                            }
                        }
                        IconButton(onClick = onEdit) {
                            Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.detail_edit_cd), tint = colors.textPrimary)
                        }
                        IconButton(onClick = { showDeleteConfirm = true }) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = stringResource(R.string.common_delete), tint = colors.paceRed)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val outageStatus = snapshot.serviceStatus?.takeIf { it.isOutage }
            if (outageStatus != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = OtuShapes.cardCompact,
                    color = colors.warningBg,
                    border = BorderStroke(1.dp, colors.warningBorder),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            ServiceOutageBadge()
                            val statusUrl = provider?.statusPageUrl
                            if (!statusUrl.isNullOrBlank()) {
                                Row(
                                    modifier = Modifier
                                        .clip(OtuShapes.chip)
                                        .clickable { runCatching { uriHandler.openUri(statusUrl) } }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.detail_status_page),
                                        color = colors.accentLink,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                        contentDescription = null,
                                        tint = colors.accentLink,
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                        }
                        if (outageStatus.description.isNotBlank()) {
                            Text(
                                text = outageStatus.description,
                                color = colors.textPrimary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                }
            }

            if (!snapshot.errorMessage.isNullOrBlank()) {
                FetchErrorBanner(snapshot = snapshot)
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .otuCardShadow(colors, OtuShapes.card),
                shape = OtuShapes.card,
                color = colors.card,
                border = BorderStroke(0.75.dp, colors.border.copy(alpha = if (colors.isDark) 1f else 0.7f)),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = snapshot.plan ?: stringResource(R.string.detail_no_plan),
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (snapshot.fetchedAtMs > 0L) {
                            Text(
                                text = stringResource(
                                    R.string.detail_fetched_at_format,
                                    UsageDisplayFormatter.formatTimeHm(
                                        snapshot.fetchedAtMs,
                                        settings.clock24h,
                                        strings = formatterStrings,
                                    ),
                                ),
                                style = tnumSans,
                                color = colors.textMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    snapshot.lines.forEach { line ->
                        when (line) {
                            is MetricLine.Progress -> {
                                val pace = PaceCalculator.calculate(
                                    line.used,
                                    line.limit,
                                    line.resetsAtMs,
                                    line.periodDurationMs,
                                    nowMs,
                                    settings.workdaysOnlyWeeklyPace,
                                )
                                val displayedFrac = if (settings.displayMode == UsageDisplayMode.LEFT) {
                                    line.remainingFraction.toFloat()
                                } else {
                                    line.usedFraction.toFloat()
                                }
                                val lineLabel = snapshot.displayLineLabel(line)
                                val valueText = UsageDisplayFormatter.formatMetricValue(
                                    line.used,
                                    line.limit,
                                    line.format,
                                    settings,
                                    fxRates,
                                    formatterStrings,
                                )
                                val progressBaseDescription = stringResource(
                                    R.string.components_usage_progress_cd_format,
                                    lineLabel,
                                    valueText,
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
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                                            text = lineLabel,
                                            color = colors.textPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = valueText,
                                            style = tnum,
                                            color = colors.textPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                    val (threshold1Pct, threshold2Pct) = settings.effectiveAlertThresholds(snapshot.accountId)
                                    UsageProgressBar(
                                        usedFraction = line.usedFraction.toFloat(),
                                        displayedFraction = displayedFrac,
                                        fillColor = barColor,
                                        paceElapsedFraction = if (settings.showPaceMarkers) pace?.elapsedFraction?.toFloat() else null,
                                        threshold1Pct = threshold1Pct,
                                        threshold2Pct = threshold2Pct,
                                        displayMode = settings.displayMode,
                                        contentDescription = progressDescription,
                                    )
                                    val paceText = UsageDisplayFormatter.formatPaceDetailJa(
                                        pace,
                                        line.limit,
                                        line.format,
                                        settings,
                                        fxRates,
                                        formatterStrings,
                                    )
                                    val resetText = UsageDisplayFormatter.formatResetTime(
                                        line.resetsAtMs,
                                        nowMs,
                                        settings.resetTimerMode,
                                        settings.clock24h,
                                        strings = formatterStrings,
                                    )
                                    if (paceText != null || resetText != null) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(
                                                text = paceText ?: "",
                                                style = tnumSans,
                                                color = if (pace != null) colors.paceColor(pace.tier) else colors.textMuted,
                                                fontSize = 11.sp,
                                            )
                                            if (resetText != null) {
                                                Text(
                                                    text = resetText,
                                                    style = tnumSans,
                                                    color = colors.textMuted,
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.clickable(onClick = onToggleResetMode),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            is MetricLine.Text -> Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(snapshot.displayLineLabel(line), color = colors.textSecondary, fontSize = 13.sp)
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        line.value,
                                        style = tnum,
                                        color = parseLineColorOrNull(line.colorHex) ?: colors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    if (!line.subtitle.isNullOrBlank()) {
                                        Text(line.subtitle, color = colors.textMuted, fontSize = 11.sp)
                                    }
                                }
                            }
                            is MetricLine.Badge -> Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(snapshot.displayLineLabel(line), color = colors.textSecondary, fontSize = 13.sp)
                                Text(
                                    text = line.text,
                                    color = colors.textPrimary,
                                    fontSize = 11.sp,
                                    modifier = Modifier
                                        .clip(OtuShapes.chip)
                                        .background(colors.elevatedSurface)
                                        .border(0.75.dp, colors.border, OtuShapes.chip)
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                            is MetricLine.BarChart -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                val chartLabel = snapshot.displayLineLabel(line)
                                Text(chartLabel, color = colors.textSecondary, fontSize = 12.sp)
                                UsageSparklineChart(
                                    values = line.values,
                                    barColor = barColor,
                                    contentDescription = chartLabel,
                                )
                            }
                            is MetricLine.ResetCredit -> {
                                val activeItems = line.activeItems(nowMs)
                                val activeCount = line.activeCount(nowMs)
                                if (activeCount > 0) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(snapshot.displayLineLabel(line), color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                            Text(stringResource(R.string.common_reset_credits_available, activeCount), style = tnumSans, color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                        }
                                        activeItems.forEach { item ->
                                            val itemLabel = if (item.kind != null) {
                                                "${UsageDisplayFormatter.resetCreditKindLabelJa(item.kind, formatterStrings)} ×${item.count}"
                                            } else {
                                                stringResource(R.string.detail_reset_credit_count, item.count)
                                            }
                                            val remainingMs = item.expiresAtMs?.let { it - nowMs }
                                            val expiryColor = when {
                                                remainingMs == null -> colors.textMuted
                                                remainingMs <= 24L * 3600_000L -> colors.paceRed
                                                remainingMs <= 7L * 24L * 3600_000L -> colors.paceYellow
                                                else -> colors.textMuted
                                            }
                                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(itemLabel, color = colors.textSecondary, fontSize = 12.sp)
                                                    Text(
                                                        text = UsageDisplayFormatter.formatResetCreditExpiryJa(
                                                            item.expiresAtMs,
                                                            nowMs,
                                                            settings.clock24h,
                                                            strings = formatterStrings,
                                                        ),
                                                        style = tnumSans,
                                                        color = expiryColor,
                                                        fontSize = 11.sp,
                                                    )
                                                }
                                                UsageDisplayFormatter.resetCreditKindDescriptionJa(item.kind, formatterStrings)?.let { desc ->
                                                    Text(desc, color = colors.textMuted, fontSize = 10.sp)
                                                }
                                            }
                                        }
                                    }
                                } else if (line.amount > 0.0) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(snapshot.displayLineLabel(line), color = colors.textSecondary, fontSize = 12.sp)
                                        Text("${line.currencySymbol}${line.amount}", color = colors.textPrimary, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (isOwnedAccount) {
                val customThresholds = settings.accountAlertThresholds[snapshot.accountId]
                val hasCustomThresholds = customThresholds != null && !customThresholds.isEmpty()
                val (effectiveT1, effectiveT2) = settings.effectiveAlertThresholds(snapshot.accountId)
                val thresholdTitle = stringResource(R.string.detail_alert_thresholds_title)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .otuCardShadow(colors, OtuShapes.card),
                    shape = OtuShapes.card,
                    color = colors.card,
                    border = BorderStroke(0.75.dp, colors.border.copy(alpha = if (colors.isDark) 1f else 0.7f)),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = thresholdTitle,
                                    color = colors.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = if (hasCustomThresholds) {
                                        stringResource(R.string.detail_alert_thresholds_custom, effectiveT1, effectiveT2)
                                    } else {
                                        stringResource(
                                            R.string.detail_alert_thresholds_global,
                                            settings.alertThreshold1,
                                            settings.alertThreshold2,
                                        )
                                    },
                                    color = colors.textMuted,
                                    fontSize = 11.sp,
                                )
                            }
                            Switch(
                                checked = hasCustomThresholds,
                                modifier = Modifier.semantics {
                                    contentDescription = thresholdTitle
                                },
                                onCheckedChange = { enabled ->
                                    if (enabled) {
                                        onUpdateAlertThresholds(
                                            AccountAlertThresholds(
                                                threshold1 = settings.alertThreshold1,
                                                threshold2 = settings.alertThreshold2,
                                            ),
                                        )
                                    } else {
                                        onUpdateAlertThresholds(null)
                                    }
                                },
                            )
                        }
                        if (hasCustomThresholds) {
                            val threshold1Text = stringResource(R.string.alert_line1_format, effectiveT1)
                            Text(threshold1Text, color = colors.textSecondary, fontSize = 12.sp)
                            Slider(
                                value = effectiveT1.toFloat().coerceIn(20f, 95f),
                                modifier = Modifier.semantics { contentDescription = threshold1Text },
                                onValueChange = { v ->
                                    onUpdateAlertThresholds(
                                        AccountAlertThresholds(
                                            threshold1 = v.roundToInt(),
                                            threshold2 = effectiveT2,
                                        ),
                                    )
                                },
                                valueRange = 20f..95f,
                            )
                            val threshold2Text = stringResource(R.string.alert_line2_format, effectiveT2)
                            Text(threshold2Text, color = colors.textSecondary, fontSize = 12.sp)
                            Slider(
                                value = effectiveT2.toFloat().coerceIn(30f, 99f),
                                modifier = Modifier.semantics { contentDescription = threshold2Text },
                                onValueChange = { v ->
                                    onUpdateAlertThresholds(
                                        AccountAlertThresholds(
                                            threshold1 = effectiveT1,
                                            threshold2 = v.roundToInt(),
                                        ),
                                    )
                                },
                                valueRange = 30f..99f,
                            )
                            TextButton(
                                onClick = { onUpdateAlertThresholds(null) },
                                modifier = Modifier.align(Alignment.End),
                            ) {
                                Text(stringResource(R.string.detail_alert_reset_to_global), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            if (history.size >= 2) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .otuCardShadow(colors, OtuShapes.card),
                    shape = OtuShapes.card,
                    color = colors.card,
                    border = BorderStroke(0.75.dp, colors.border.copy(alpha = if (colors.isDark) 1f else 0.7f)),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val historyTitle = stringResource(R.string.detail_history_title)
                        Text(historyTitle, color = colors.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        val firstSeriesLabel = history.first().lineLabel
                        val series = history.filter { it.lineLabel == firstSeriesLabel }.takeLast(24).map { it.usedPercent }
                        UsageSparklineChart(
                            values = series,
                            barColor = barColor,
                            contentDescription = historyTitle,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    shape = OtuShapes.control,
                    border = BorderStroke(1.dp, colors.border),
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            val awm = context.getSystemService(AppWidgetManager::class.java)
                            if (awm != null && awm.isRequestPinAppWidgetSupported) {
                                awm.requestPinAppWidget(
                                    ComponentName(context, UsageSingleWidgetReceiver::class.java),
                                    null,
                                    null,
                                )
                            }
                        }
                    },
                ) {
                    Icon(Icons.Outlined.Widgets, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.detail_pin_single_widget), fontSize = 12.sp)
                }

                if (provider != null && provider.keyHelpUrl.isNotBlank()) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = OtuShapes.control,
                        border = BorderStroke(1.dp, colors.border),
                        onClick = { runCatching { uriHandler.openUri(provider.keyHelpUrl) } },
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.detail_official_site), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun LaunchedEffectOnMissing(onBack: () -> Unit) {
    androidx.compose.runtime.LaunchedEffect(Unit) { onBack() }
}
