package com.opentokenusage.android.ui.screens

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.opentokenusage.android.BuildConfig
import com.opentokenusage.android.R
import com.opentokenusage.android.data.update.ApkInstaller
import com.opentokenusage.android.data.update.AppUpdater
import com.opentokenusage.android.data.update.AvailableUpdate
import com.opentokenusage.android.domain.logic.CurrencyFormatter
import com.opentokenusage.android.domain.logic.ManualUsdRateInputController
import com.opentokenusage.android.domain.logic.ManualUsdRateUpdate
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.AppThemeMode
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.RefreshIntervalOption
import com.opentokenusage.android.domain.model.ResetTimerMode
import com.opentokenusage.android.domain.model.SettingsBackupImportSummary
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.ui.theme.LocalOtuColors
import com.opentokenusage.android.ui.theme.ProviderVisuals
import com.opentokenusage.android.widget.UsageMiniWidgetReceiver
import com.opentokenusage.android.widget.UsageOverviewWidgetReceiver
import com.opentokenusage.android.widget.UsageSingleWidgetReceiver
import com.opentokenusage.android.widget.UsageStatusStripWidgetReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    accounts: List<ConfiguredAccount>,
    appUpdater: AppUpdater,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onToggleAccountEnabled: (String, Boolean) -> Unit,
    onMoveAccount: (String, Int) -> Unit,
    onDeleteAccount: (String) -> Unit,
    onEditAccount: (String) -> Unit,
    onExportSettingsJson: suspend () -> String,
    onImportSettingsJson: suspend (String) -> Result<SettingsBackupImportSummary>,
    onUpdateCheckCompleted: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalOtuColors.current
    val context = LocalContext.current
    var widgetPinMessage by remember { mutableStateOf<String?>(null) }
    val manualRateController = remember { ManualUsdRateInputController(settings.manualUsdRate) }
    var manualRateInput by remember { mutableStateOf(manualRateController.text) }
    LaunchedEffect(settings.manualUsdRate) {
        manualRateController.onExternalRateChanged(settings.manualUsdRate)?.let { synced ->
            manualRateInput = synced
        }
    }

    var pendingNotificationAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) pendingNotificationAction?.invoke()
        pendingNotificationAction = null
    }

    fun ensureNotificationPermission(onGranted: (() -> Unit)? = null) {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            onGranted?.invoke()
        } else {
            pendingNotificationAction = onGranted
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    var updateState by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }
    var installPermissionMissing by remember { mutableStateOf(false) }
    val updaterScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    fun showFeedback(message: String) {
        updaterScope.launch {
            // Replace the current snackbar so repeated actions do not queue stale messages.
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    var backupBusy by remember { mutableStateOf(false) }
    var backupMessage by remember { mutableStateOf<String?>(null) }
    var backupIsError by remember { mutableStateOf(false) }

    val exportDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        backupBusy = true
        backupMessage = null
        backupIsError = false
        updaterScope.launch {
            runCatching {
                val jsonText = onExportSettingsJson()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(jsonText.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error(context.getString(R.string.settings_backup_open_output_failed))
                }
            }.onSuccess {
                backupIsError = false
                val message = context.getString(R.string.settings_backup_export_success)
                backupMessage = message
                showFeedback(message)
            }.onFailure { err ->
                backupIsError = true
                val message = context.getString(
                    R.string.settings_backup_export_failed_format,
                    err.message ?: context.getString(R.string.settings_backup_write_error),
                )
                backupMessage = message
                showFeedback(message)
            }
            backupBusy = false
        }
    }

    val importDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        backupBusy = true
        backupMessage = null
        backupIsError = false
        updaterScope.launch {
            runCatching {
                val rawText = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error(context.getString(R.string.settings_backup_open_input_failed))
                }
                onImportSettingsJson(rawText).getOrThrow()
            }.onSuccess { summary ->
                backupIsError = false
                val accountNote = when {
                    summary.addedAccountCount > 0 ->
                        context.getString(
                            R.string.settings_backup_import_accounts_added,
                            summary.addedAccountCount,
                            summary.updatedAccountCount,
                        )
                    summary.updatedAccountCount > 0 ->
                        context.getString(R.string.settings_backup_import_accounts_updated, summary.updatedAccountCount)
                    else -> ""
                }
                val message = context.getString(R.string.settings_backup_import_success_format, accountNote)
                backupMessage = message
                showFeedback(message)
            }.onFailure { err ->
                backupIsError = true
                val message = err.message ?: context.getString(R.string.settings_backup_import_failed)
                backupMessage = message
                showFeedback(message)
            }
            backupBusy = false
        }
    }

    fun checkForUpdates() {
        if (updateState is UpdateUiState.Checking || updateState is UpdateUiState.Downloading) return
        updaterScope.launch {
            updateState = UpdateUiState.Checking
            appUpdater.checkForUpdate()
                .onSuccess { update ->
                    updateState = if (update == null) UpdateUiState.UpToDate else UpdateUiState.Available(update)
                    // Suppress the next startup check since GitHub was just queried successfully.
                    onUpdateCheckCompleted()
                }
                .onFailure { error ->
                    updateState = UpdateUiState.Failed(error.message ?: context.getString(R.string.settings_update_check_failed))
                }
        }
    }

    fun downloadAndInstall(update: AvailableUpdate) {
        if (!ApkInstaller.canInstall(context)) {
            installPermissionMissing = true
            ApkInstaller.openInstallPermissionSettings(context)
            return
        }
        installPermissionMissing = false
        updaterScope.launch {
            updateState = UpdateUiState.Downloading(0f)
            appUpdater.downloadApk(update) { progress ->
                updateState = UpdateUiState.Downloading(progress)
            }.onSuccess { apkFile ->
                updateState = UpdateUiState.Available(update)
                if (!ApkInstaller.install(context, apkFile)) {
                    updateState = UpdateUiState.Failed(context.getString(R.string.settings_update_installer_failed))
                }
            }.onFailure { error ->
                updateState = UpdateUiState.Failed(error.message ?: context.getString(R.string.settings_update_download_failed))
            }
        }
    }

    LaunchedEffect(Unit) { checkForUpdates() }

    fun requestPin(receiverClass: Class<*>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val awm = context.getSystemService(AppWidgetManager::class.java)
            if (awm != null && awm.isRequestPinAppWidgetSupported) {
                val ok = awm.requestPinAppWidget(ComponentName(context, receiverClass), null, null)
                widgetPinMessage = if (ok) {
                    context.getString(R.string.settings_widget_pin_requested)
                } else {
                    context.getString(R.string.settings_widget_pin_unsupported)
                }
            } else {
                widgetPinMessage = context.getString(R.string.settings_widget_pin_manual)
            }
        }
    }

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title), color = colors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = colors.textPrimary)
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
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsSection(stringResource(R.string.settings_section_widgets)) {
                Text(
                    text = stringResource(R.string.settings_widgets_description),
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, colors.border),
                        onClick = { requestPin(UsageOverviewWidgetReceiver::class.java) },
                    ) {
                        Icon(Icons.Outlined.Widgets, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.settings_widget_add_overview), fontSize = 12.sp)
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, colors.border),
                        onClick = { requestPin(UsageSingleWidgetReceiver::class.java) },
                    ) {
                        Icon(Icons.Outlined.Widgets, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.settings_widget_add_single), fontSize = 12.sp)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, colors.border),
                        onClick = { requestPin(UsageMiniWidgetReceiver::class.java) },
                    ) {
                        Icon(Icons.Outlined.Widgets, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.settings_widget_add_mini), fontSize = 12.sp)
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, colors.border),
                        onClick = { requestPin(UsageStatusStripWidgetReceiver::class.java) },
                    ) {
                        Icon(Icons.Outlined.Widgets, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.settings_widget_add_strip), fontSize = 12.sp)
                    }
                }
                if (widgetPinMessage != null) {
                    Text(widgetPinMessage!!, color = colors.textMuted, fontSize = 11.sp)
                }
            }

            SettingsSection(stringResource(R.string.settings_section_refresh_display)) {
                Text(stringResource(R.string.settings_refresh_interval_title), color = colors.textSecondary, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RefreshIntervalOption.entries.forEach { opt ->
                        FilterChip(
                            selected = settings.refreshInterval == opt,
                            onClick = { onUpdateSettings { it.copy(refreshInterval = opt) } },
                            label = { Text(stringResource(opt.labelResId), fontSize = 11.sp) },
                        )
                    }
                }
                when (settings.refreshInterval) {
                    RefreshIntervalOption.MIN_5 -> Text(
                        stringResource(R.string.settings_refresh_interval_5min_note),
                        color = colors.textMuted,
                        fontSize = 11.sp,
                    )
                    RefreshIntervalOption.SMART -> Text(
                        stringResource(R.string.settings_refresh_interval_smart_note),
                        color = colors.textMuted,
                        fontSize = 11.sp,
                    )
                    else -> Unit
                }

                Text(stringResource(R.string.settings_display_mode_title), color = colors.textSecondary, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    UsageDisplayMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.displayMode == mode,
                            onClick = { onUpdateSettings { it.copy(displayMode = mode) } },
                            label = { Text(stringResource(mode.labelResId), fontSize = 11.sp) },
                        )
                    }
                }

                SwitchRow(
                    title = stringResource(R.string.settings_show_pace_markers),
                    checked = settings.showPaceMarkers,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(showPaceMarkers = v) } },
                )
                SwitchRow(
                    title = stringResource(R.string.settings_workdays_only_pace),
                    checked = settings.workdaysOnlyWeeklyPace,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(workdaysOnlyWeeklyPace = v) } },
                )
                SwitchRow(
                    title = stringResource(R.string.settings_show_monthly_usage),
                    checked = settings.showMonthlyUsage,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(showMonthlyUsage = v) } },
                )
                Text(
                    stringResource(R.string.settings_show_monthly_usage_note),
                    color = colors.textMuted,
                    fontSize = 11.sp,
                )

                Text(stringResource(R.string.settings_reset_timer_mode_title), color = colors.textSecondary, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ResetTimerMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.resetTimerMode == mode,
                            onClick = { onUpdateSettings { it.copy(resetTimerMode = mode) } },
                            label = { Text(stringResource(mode.labelResId), fontSize = 11.sp) },
                        )
                    }
                }
                SwitchRow(
                    title = stringResource(R.string.settings_clock_24h),
                    checked = settings.clock24h,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(clock24h = v) } },
                )
                SwitchRow(
                    title = stringResource(R.string.settings_wifi_only_refresh),
                    checked = settings.wifiOnlyRefresh,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(wifiOnlyRefresh = v) } },
                )
                Text(
                    stringResource(R.string.settings_wifi_only_refresh_note),
                    color = colors.textMuted,
                    fontSize = 11.sp,
                )
            }

            SettingsSection(stringResource(R.string.settings_section_theme_currency)) {
                Text(stringResource(R.string.settings_theme_title), color = colors.textSecondary, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppThemeMode.entries.forEach { theme ->
                        FilterChip(
                            selected = settings.themeMode == theme,
                            onClick = { onUpdateSettings { it.copy(themeMode = theme) } },
                            label = { Text(stringResource(theme.labelResId), fontSize = 11.sp) },
                        )
                    }
                }

                Text(stringResource(R.string.settings_display_currency_title), color = colors.textSecondary, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CurrencyFormatter.supportedCurrencies.forEach { cur ->
                        FilterChip(
                            selected = settings.displayCurrency == cur.code,
                            onClick = { onUpdateSettings { it.copy(displayCurrency = cur.code) } },
                            label = { Text(cur.code, fontSize = 11.sp) },
                        )
                    }
                }

                if (settings.displayCurrency != "USD") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = manualRateInput,
                            onValueChange = { nextText ->
                                manualRateInput = nextText
                                val update = manualRateController.onUserInput(nextText)
                                if (update is ManualUsdRateUpdate.Commit) {
                                    onUpdateSettings { s -> s.copy(manualUsdRate = update.rate) }
                                }
                            },
                            label = { Text(stringResource(R.string.settings_manual_rate_label, settings.displayCurrency)) },
                            placeholder = { Text(stringResource(R.string.settings_manual_rate_placeholder)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            SettingsSection(stringResource(R.string.settings_section_alerts)) {
                SwitchRow(
                    title = stringResource(R.string.settings_notify_threshold_alerts),
                    checked = settings.notifyThresholdAlerts,
                    onCheckedChange = { v ->
                        if (v) ensureNotificationPermission()
                        onUpdateSettings { it.copy(notifyThresholdAlerts = v) }
                    },
                )
                val alert1Text = stringResource(R.string.alert_line1_format, settings.alertThreshold1)
                Text(alert1Text, color = colors.textSecondary, fontSize = 12.sp)
                Slider(
                    value = settings.alertThreshold1.toFloat(),
                    modifier = Modifier.semantics { contentDescription = alert1Text },
                    onValueChange = { v -> onUpdateSettings { it.copy(alertThreshold1 = v.roundToInt()) } },
                    valueRange = 20f..95f,
                )
                val alert2Text = stringResource(R.string.alert_line2_format, settings.alertThreshold2)
                Text(alert2Text, color = colors.textSecondary, fontSize = 12.sp)
                Slider(
                    value = settings.alertThreshold2.toFloat(),
                    modifier = Modifier.semantics { contentDescription = alert2Text },
                    onValueChange = { v -> onUpdateSettings { it.copy(alertThreshold2 = v.roundToInt()) } },
                    valueRange = 30f..99f,
                )
                SwitchRow(
                    title = stringResource(R.string.settings_notify_pace_alerts),
                    checked = settings.notifyPaceAlerts,
                    onCheckedChange = { v ->
                        if (v) ensureNotificationPermission()
                        onUpdateSettings { it.copy(notifyPaceAlerts = v) }
                    },
                )
                SwitchRow(
                    title = stringResource(R.string.settings_notify_reset_alerts),
                    checked = settings.notifyResetAlerts,
                    onCheckedChange = { v ->
                        if (v) ensureNotificationPermission()
                        onUpdateSettings { it.copy(notifyResetAlerts = v) }
                    },
                )
                SwitchRow(
                    title = stringResource(R.string.settings_notify_reset_expiry_alerts),
                    checked = settings.notifyResetExpiryAlerts,
                    onCheckedChange = { v ->
                        if (v) ensureNotificationPermission()
                        onUpdateSettings { it.copy(notifyResetExpiryAlerts = v) }
                    },
                )
                Text(
                    stringResource(R.string.settings_notify_reset_expiry_note),
                    color = colors.textMuted,
                    fontSize = 11.sp,
                )
                SwitchRow(
                    title = stringResource(R.string.settings_persistent_notification),
                    checked = settings.persistentNotificationEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled) {
                            ensureNotificationPermission {
                                onUpdateSettings { it.copy(persistentNotificationEnabled = true) }
                            }
                        } else {
                            onUpdateSettings { it.copy(persistentNotificationEnabled = false) }
                        }
                    },
                )
                Text(
                    stringResource(R.string.settings_persistent_notification_note),
                    color = colors.textMuted,
                    fontSize = 11.sp,
                )
            }

            SettingsSection(stringResource(R.string.settings_section_accounts_format, accounts.size)) {
                if (accounts.isEmpty()) {
                    Text(stringResource(R.string.settings_accounts_empty), color = colors.textMuted, fontSize = 12.sp)
                } else {
                    accounts.sortedBy { it.sortOrder }.forEachIndexed { idx, acc ->
                        val pid = ProviderId.fromId(acc.providerId)
                        val accountTitle = acc.effectiveTitle(pid)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onEditAccount(acc.id) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painter = painterResource(ProviderVisuals.iconRes(acc.providerId)),
                                contentDescription = null,
                                tint = ProviderVisuals.iconTint(acc.providerId, colors.isDark),
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(accountTitle, color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    if (acc.enabled) {
                                        stringResource(R.string.settings_account_enabled)
                                    } else {
                                        stringResource(R.string.settings_account_disabled)
                                    },
                                    color = colors.textMuted,
                                    fontSize = 11.sp,
                                )
                            }
                            Switch(
                                checked = acc.enabled,
                                modifier = Modifier.semantics { contentDescription = accountTitle },
                                onCheckedChange = { onToggleAccountEnabled(acc.id, it) },
                            )
                            if (idx > 0) {
                                IconButton(onClick = { onMoveAccount(acc.id, -1) }) {
                                    Icon(Icons.Outlined.ArrowUpward, contentDescription = stringResource(R.string.settings_move_up_cd), tint = colors.textSecondary, modifier = Modifier.size(16.dp))
                                }
                            }
                            if (idx < accounts.lastIndex) {
                                IconButton(onClick = { onMoveAccount(acc.id, 1) }) {
                                    Icon(Icons.Outlined.ArrowDownward, contentDescription = stringResource(R.string.settings_move_down_cd), tint = colors.textSecondary, modifier = Modifier.size(16.dp))
                                }
                            }
                            IconButton(onClick = { onDeleteAccount(acc.id) }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = stringResource(R.string.common_delete), tint = colors.paceRed, modifier = Modifier.size(17.dp))
                            }
                        }
                    }
                }
            }

            SettingsSection(stringResource(R.string.settings_section_backup)) {
                Text(
                    text = stringResource(R.string.settings_backup_description),
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, colors.border),
                        enabled = !backupBusy,
                        onClick = { exportDocumentLauncher.launch("opentokenusage-settings.json") },
                    ) {
                        Icon(Icons.Outlined.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.settings_backup_export), fontSize = 12.sp)
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, colors.border),
                        enabled = !backupBusy,
                        onClick = {
                            importDocumentLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.settings_backup_import), fontSize = 12.sp)
                    }
                }
                if (backupMessage != null) {
                    Text(
                        text = backupMessage!!,
                        color = if (backupIsError) colors.paceRed else colors.textMuted,
                        fontSize = 11.sp,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }

            SettingsSection(stringResource(R.string.settings_section_updates)) {
                Text(
                    stringResource(R.string.settings_current_version_format, BuildConfig.VERSION_NAME),
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
                SwitchRow(
                    title = stringResource(R.string.settings_auto_check_updates),
                    checked = settings.autoCheckAppUpdates,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(autoCheckAppUpdates = v) } },
                )
                Text(
                    stringResource(R.string.settings_auto_check_updates_note),
                    color = colors.textMuted,
                    fontSize = 11.sp,
                )
                when (val state = updateState) {
                    UpdateUiState.Idle -> Text(
                        stringResource(R.string.settings_update_idle),
                        color = colors.textMuted,
                        fontSize = 11.sp,
                    )

                    UpdateUiState.Checking -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val checkingText = stringResource(R.string.settings_update_checking)
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(14.dp)
                                .semantics { contentDescription = checkingText },
                            strokeWidth = 2.dp,
                        )
                        Text(checkingText, color = colors.textMuted, fontSize = 11.sp)
                    }

                    UpdateUiState.UpToDate -> Text(
                        stringResource(R.string.settings_update_up_to_date),
                        color = colors.textMuted,
                        fontSize = 11.sp,
                    )

                    is UpdateUiState.Available -> {
                        Text(
                            stringResource(R.string.settings_update_available_format, state.update.versionName),
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (state.update.notes.isNotBlank()) {
                            Text(
                                state.update.notes,
                                color = colors.textMuted,
                                fontSize = 11.sp,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (installPermissionMissing) {
                            Text(
                                stringResource(R.string.settings_update_install_permission_needed),
                                color = colors.paceRed,
                                fontSize = 11.sp,
                            )
                        }
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, colors.border),
                            onClick = { downloadAndInstall(state.update) },
                        ) {
                            Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(stringResource(R.string.settings_update_download_install), fontSize = 12.sp)
                        }
                    }

                    is UpdateUiState.Downloading -> {
                        val downloadingText = stringResource(
                            R.string.settings_update_downloading_format,
                            (state.progress * 100).roundToInt(),
                        )
                        LinearProgressIndicator(
                            progress = { state.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = downloadingText },
                        )
                        Text(
                            downloadingText,
                            color = colors.textMuted,
                            fontSize = 11.sp,
                        )
                    }

                    is UpdateUiState.Failed -> Text(
                        state.message,
                        color = colors.paceRed,
                        fontSize = 11.sp,
                    )
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, colors.border),
                    enabled = updateState !is UpdateUiState.Checking && updateState !is UpdateUiState.Downloading,
                    onClick = { checkForUpdates() },
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        if (updateState is UpdateUiState.Failed) {
                            stringResource(R.string.settings_update_retry)
                        } else {
                            stringResource(R.string.settings_update_check)
                        },
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

private sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data object UpToDate : UpdateUiState
    data class Available(val update: AvailableUpdate) : UpdateUiState
    data class Downloading(val progress: Float) : UpdateUiState
    data class Failed(val message: String) : UpdateUiState
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit,
) {
    val colors = LocalOtuColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = colors.card,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LocalOtuColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, color = colors.textSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            modifier = Modifier.semantics { contentDescription = title },
            onCheckedChange = onCheckedChange,
        )
    }
}
