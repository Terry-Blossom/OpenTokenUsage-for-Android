package com.opentokenusage.android.ui.screens

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.opentokenusage.android.R
import com.opentokenusage.android.data.update.AvailableUpdate
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.ResetTimerMode
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.ui.components.ProviderCard
import com.opentokenusage.android.ui.rememberProviderStrings
import com.opentokenusage.android.ui.theme.LocalOtuColors
import com.opentokenusage.android.ui.theme.OtuDisplayFont
import com.opentokenusage.android.ui.theme.OtuMonoStyle
import com.opentokenusage.android.ui.theme.OtuShapes
import com.opentokenusage.android.ui.theme.otuCardShadow
import com.opentokenusage.android.widget.UsageOverviewWidgetReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverviewScreen(
    accounts: List<ConfiguredAccount>,
    displaySnapshots: List<ProviderSnapshot>,
    settings: AppSettings,
    fxRates: Map<String, Double>,
    isRefreshing: Boolean,
    lastSyncMs: Long?,
    availableUpdate: AvailableUpdate?,
    onRefreshAll: suspend () -> Boolean,
    onAddProvider: (String?) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onDismissUpdate: (String) -> Unit,
    onToggleDisplayMode: () -> Unit,
    onToggleResetMode: () -> Unit,
    onTogglePin: suspend (String) -> Boolean,
) {
    val colors = LocalOtuColors.current
    val context = LocalContext.current
    val formatterStrings = rememberProviderStrings()
    val nowMsState = remember { mutableLongStateOf(System.currentTimeMillis()) }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(30_000L)
                nowMsState.longValue = System.currentTimeMillis()
            }
        }
    }
    val nowMs = nowMsState.longValue
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val refreshFailedMessage = stringResource(R.string.overview_refresh_failed)
    val pinLimitMessage = stringResource(R.string.overview_pin_limit_reached)
    val refreshingDescription = stringResource(R.string.a11y_refreshing)

    fun triggerRefreshAll() {
        scope.launch {
            val ok = try {
                onRefreshAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (!ok) {
                // Replace any visible failure snackbar instead of stacking duplicates.
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(refreshFailedMessage)
            }
        }
    }

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Surface(
                modifier = Modifier.statusBarsPadding(),
                color = colors.background,
                border = BorderStroke(0.dp, Color.Transparent),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        color = colors.textPrimary,
                        fontFamily = OtuDisplayFont,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Light,
                        letterSpacing = (-0.3).sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (accounts.isNotEmpty()) {
                        IconButton(onClick = { triggerRefreshAll() }, enabled = !isRefreshing) {
                            if (isRefreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .semantics { contentDescription = refreshingDescription },
                                    strokeWidth = 2.dp,
                                    color = colors.accent,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = stringResource(R.string.overview_refresh_all_cd),
                                    tint = colors.textPrimary,
                                )
                            }
                        }
                    }
                    IconButton(onClick = { onAddProvider(null) }) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = stringResource(R.string.add_provider_title),
                            tint = colors.textPrimary,
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = stringResource(R.string.settings_title),
                            tint = colors.textPrimary,
                        )
                    }
                }
            }
        },
        bottomBar = {
            if (accounts.isNotEmpty()) {
                Surface(
                    modifier = Modifier.navigationBarsPadding(),
                    color = colors.card,
                    border = BorderStroke(0.75.dp, colors.border),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CompactChipButton(
                                label = if (settings.displayMode == UsageDisplayMode.LEFT) {
                                    stringResource(R.string.overview_display_mode_left)
                                } else {
                                    stringResource(R.string.overview_display_mode_used)
                                },
                                onClick = onToggleDisplayMode,
                            )
                            CompactChipButton(
                                label = if (settings.resetTimerMode == ResetTimerMode.RELATIVE) {
                                    stringResource(R.string.overview_reset_mode_relative)
                                } else {
                                    stringResource(R.string.overview_reset_mode_absolute)
                                },
                                onClick = onToggleResetMode,
                            )
                        }
                        Text(
                            text = lastSyncMs?.let {
                                stringResource(
                                    R.string.overview_last_sync_format,
                                    UsageDisplayFormatter.formatTimeHm(it, settings.clock24h, strings = formatterStrings),
                                )
                            } ?: stringResource(R.string.overview_not_synced),
                            style = OtuMonoStyle,
                            color = colors.textMuted,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (accounts.isEmpty()) {
                EmptyDashboardView(
                    onAddProvider = { onAddProvider(null) },
                    onPinOverviewWidget = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            val awm = context.getSystemService(AppWidgetManager::class.java)
                            if (awm != null && awm.isRequestPinAppWidgetSupported) {
                                awm.requestPinAppWidget(
                                    ComponentName(context, UsageOverviewWidgetReceiver::class.java),
                                    null,
                                    null,
                                )
                            }
                        }
                    },
                )
            } else {
                PullToRefreshBox(
                    isRefreshing = isRefreshing,
                    onRefresh = { triggerRefreshAll() },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (availableUpdate != null) {
                            item(key = "update_banner") {
                                UpdateBannerCard(
                                    versionName = availableUpdate.versionName,
                                    onOpenSettings = onOpenSettings,
                                    onDismiss = { onDismissUpdate(availableUpdate.versionName) },
                                )
                            }
                        }
                        items(displaySnapshots, key = { it.accountId }) { snap ->
                            ProviderCard(
                                snapshot = snap,
                                settings = settings,
                                cachedRates = fxRates,
                                nowMs = nowMs,
                                isPinned = snap.accountId in settings.pinnedAccountIds,
                                onTogglePin = {
                                    scope.launch {
                                        if (!onTogglePin(snap.accountId)) {
                                            snackbarHostState.currentSnackbarData?.dismiss()
                                            snackbarHostState.showSnackbar(pinLimitMessage)
                                        }
                                    }
                                },
                                onCardClick = { onOpenDetail(snap.accountId) },
                                onToggleResetMode = onToggleResetMode,
                            )
                        }
                        item { Spacer(Modifier.height(12.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateBannerCard(
    versionName: String,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalOtuColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .otuCardShadow(colors, OtuShapes.card),
        shape = OtuShapes.card,
        color = colors.card,
        border = BorderStroke(0.75.dp, colors.border.copy(alpha = if (colors.isDark) 1f else 0.7f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.overview_update_available_format, versionName),
                color = colors.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    shape = OtuShapes.control,
                    border = BorderStroke(1.dp, colors.border),
                    onClick = onOpenSettings,
                ) {
                    Text(stringResource(R.string.overview_open_settings), color = colors.textPrimary, fontSize = 12.sp)
                }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    shape = OtuShapes.control,
                    border = BorderStroke(1.dp, colors.border),
                    onClick = onDismiss,
                ) {
                    Text(stringResource(R.string.overview_close), color = colors.textSecondary, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun CompactChipButton(
    label: String,
    onClick: () -> Unit,
) {
    val colors = LocalOtuColors.current
    Box(
        modifier = Modifier
            .clip(OtuShapes.pill)
            .background(colors.elevatedSurface)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun EmptyDashboardView(
    onAddProvider: () -> Unit,
    onPinOverviewWidget: () -> Unit,
) {
    val colors = LocalOtuColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .otuCardShadow(colors, OtuShapes.card),
            shape = OtuShapes.card,
            color = colors.card,
            border = BorderStroke(0.75.dp, colors.border.copy(alpha = if (colors.isDark) 1f else 0.7f)),
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.overview_empty_title),
                    color = colors.textPrimary,
                    fontFamily = OtuDisplayFont,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Normal,
                )
                Text(
                    text = stringResource(R.string.overview_empty_body),
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = onAddProvider,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = OtuShapes.control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.add_provider_title), fontWeight = FontWeight.Medium)
                }
                OutlinedButton(
                    onClick = onPinOverviewWidget,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = OtuShapes.control,
                    border = BorderStroke(1.dp, colors.border),
                ) {
                    Icon(
                        Icons.Outlined.Widgets,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.overview_add_widget), color = colors.textSecondary)
                }
            }
        }
    }
}
