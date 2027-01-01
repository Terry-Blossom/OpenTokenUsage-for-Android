package com.opentokenusage.android.ui.screens

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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
import com.opentokenusage.android.domain.model.CredentialSyncExportResult
import com.opentokenusage.android.domain.model.CredentialSyncImportSummary
import com.opentokenusage.android.domain.model.EncryptedCredentialEnvelope
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.RefreshIntervalOption
import com.opentokenusage.android.domain.model.ResetTimerMode
import com.opentokenusage.android.domain.model.SettingsBackupImportSummary
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.ui.theme.LocalOtuColors
import com.opentokenusage.android.ui.theme.OtuDisplayFont
import com.opentokenusage.android.ui.theme.OtuShapes
import com.opentokenusage.android.ui.theme.ProviderVisuals
import com.opentokenusage.android.ui.theme.otuCardShadow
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
    onReorderAccounts: (List<String>) -> Unit,
    onDeleteAccount: (String) -> Unit,
    onEditAccount: (String) -> Unit,
    onExportSettingsJson: suspend () -> String,
    onImportSettingsJson: suspend (String) -> Result<SettingsBackupImportSummary>,
    onExportCredentialSync: suspend (passphrase: String, includeRotatingTokens: Boolean) -> Result<CredentialSyncExportResult>,
    onImportCredentialSync: suspend (rawText: String, passphrase: String, includeRotatingTokens: Boolean) -> Result<CredentialSyncImportSummary>,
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

    var credSyncMessage by remember { mutableStateOf<String?>(null) }
    var credSyncIsError by remember { mutableStateOf(false) }

    var showCredSyncExportDialog by remember { mutableStateOf(false) }
    var exportPassphrase by remember { mutableStateOf("") }
    var exportPassphraseConfirm by remember { mutableStateOf("") }
    var exportPassphraseVisible by remember { mutableStateOf(false) }
    var exportIncludeRotating by remember { mutableStateOf(false) }
    var exportDialogError by remember { mutableStateOf<String?>(null) }
    var pendingExportPassphrase by remember { mutableStateOf<String?>(null) }
    var pendingExportIncludeRotating by remember { mutableStateOf(false) }

    var showCredSyncImportDialog by remember { mutableStateOf(false) }
    var importPassphrase by remember { mutableStateOf("") }
    var importPassphraseVisible by remember { mutableStateOf(false) }
    var importIncludeRotating by remember { mutableStateOf(false) }
    var importDialogError by remember { mutableStateOf<String?>(null) }
    var pendingImportRawText by remember { mutableStateOf<String?>(null) }

    fun clearExportDialogState() {
        showCredSyncExportDialog = false
        exportPassphrase = ""
        exportPassphraseConfirm = ""
        exportPassphraseVisible = false
        exportIncludeRotating = false
        exportDialogError = null
    }

    fun clearImportDialogState() {
        showCredSyncImportDialog = false
        importPassphrase = ""
        importPassphraseVisible = false
        importIncludeRotating = false
        importDialogError = null
        pendingImportRawText = null
    }

    val credSyncExportDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val passphrase = pendingExportPassphrase
        val includeRotating = pendingExportIncludeRotating
        pendingExportPassphrase = null
        pendingExportIncludeRotating = false
        if (uri == null || passphrase == null) return@rememberLauncherForActivityResult
        backupBusy = true
        credSyncMessage = null
        credSyncIsError = false
        updaterScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    onExportCredentialSync(passphrase, includeRotating).getOrThrow()
                }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(result.json.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error(context.getString(R.string.settings_backup_open_output_failed))
                }
                credSyncIsError = false
                val message = context.getString(
                    R.string.settings_cred_sync_export_success_format,
                    result.summary.exportedCount,
                    result.summary.skippedRotatingCount,
                )
                credSyncMessage = message
                showFeedback(message)
            } catch (err: Exception) {
                credSyncIsError = true
                val message = context.getString(
                    R.string.settings_cred_sync_export_failed_format,
                    err.message ?: context.getString(R.string.settings_backup_write_error),
                )
                credSyncMessage = message
                showFeedback(message)
            } finally {
                backupBusy = false
            }
        }
    }

    val credSyncImportDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        backupBusy = true
        credSyncMessage = null
        credSyncIsError = false
        updaterScope.launch {
            try {
                val rawText = withContext(Dispatchers.IO) {
                    val maxBytes = EncryptedCredentialEnvelope.MAX_INPUT_BYTES
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val buffer = ByteArray(8192)
                        val out = java.io.ByteArrayOutputStream()
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            if (out.size() + read > maxBytes) {
                                error(context.getString(R.string.cred_sync_error_file_too_large))
                            }
                            out.write(buffer, 0, read)
                        }
                        out.toString(Charsets.UTF_8.name())
                    } ?: error(context.getString(R.string.settings_backup_open_input_failed))
                }
                importPassphrase = ""
                importPassphraseVisible = false
                importIncludeRotating = false
                importDialogError = null
                pendingImportRawText = rawText
                showCredSyncImportDialog = true
            } catch (err: Exception) {
                credSyncIsError = true
                val message = err.message ?: context.getString(R.string.settings_cred_sync_import_failed)
                credSyncMessage = message
                showFeedback(message)
            } finally {
                backupBusy = false
            }
        }
    }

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
                title = {
                    Text(
                        stringResource(R.string.settings_title),
                        color = colors.textPrimary,
                        fontFamily = OtuDisplayFont,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp,
                    )
                },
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
                        shape = OtuShapes.control,
                        border = BorderStroke(1.dp, colors.border),
                        onClick = { requestPin(UsageOverviewWidgetReceiver::class.java) },
                    ) {
                        Icon(Icons.Outlined.Widgets, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.settings_widget_add_overview), fontSize = 12.sp)
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = OtuShapes.control,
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
                        shape = OtuShapes.control,
                        border = BorderStroke(1.dp, colors.border),
                        onClick = { requestPin(UsageMiniWidgetReceiver::class.java) },
                    ) {
                        Icon(Icons.Outlined.Widgets, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.settings_widget_add_mini), fontSize = 12.sp)
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = OtuShapes.control,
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
                            shape = OtuShapes.control,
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
                    val haptic = LocalHapticFeedback.current
                    val sortedAccounts = remember(accounts) { accounts.sortedBy { it.sortOrder } }
                    val displayedAccounts = remember { mutableStateListOf<ConfiguredAccount>() }
                    val rowHeights = remember { mutableStateMapOf<String, Float>() }
                    var draggingAccountId by remember { mutableStateOf<String?>(null) }
                    var dragOffsetY by remember { mutableFloatStateOf(0f) }

                    LaunchedEffect(sortedAccounts, draggingAccountId) {
                        if (draggingAccountId == null) {
                            displayedAccounts.clear()
                            displayedAccounts.addAll(sortedAccounts)
                        }
                    }

                    fun commitAndResetDrag() {
                        val finalIds = displayedAccounts.map { it.id }
                        val originalIds = sortedAccounts.map { it.id }
                        draggingAccountId = null
                        dragOffsetY = 0f
                        if (finalIds != originalIds && finalIds.isNotEmpty()) {
                            onReorderAccounts(finalIds)
                        }
                    }

                    val canDrag = displayedAccounts.size > 1
                    val dragReorderCd = stringResource(R.string.settings_drag_reorder_cd)

                    Column(modifier = Modifier.fillMaxWidth()) {
                        displayedAccounts.forEachIndexed { idx, acc ->
                            key(acc.id) {
                                val isDragging = draggingAccountId == acc.id
                                val prevDragging = idx > 0 && draggingAccountId == displayedAccounts[idx - 1].id
                                if (idx > 0 && !isDragging && !prevDragging) {
                                    HorizontalDivider(color = colors.border.copy(alpha = 0.6f))
                                }
                                val pid = ProviderId.fromId(acc.providerId)
                                val accountTitle = acc.effectiveTitle(pid)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .zIndex(if (isDragging) 1f else 0f)
                                        .graphicsLayer {
                                            translationY = if (isDragging) dragOffsetY else 0f
                                        }
                                        .onGloballyPositioned { coords ->
                                            rowHeights[acc.id] = coords.size.height.toFloat()
                                        }
                                        .clip(OtuShapes.cardCompact)
                                        .background(if (isDragging) colors.elevatedSurface else Color.Transparent)
                                        .clickable(enabled = draggingAccountId == null) { onEditAccount(acc.id) }
                                        .padding(vertical = 4.dp, horizontal = 4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .semantics { contentDescription = dragReorderCd }
                                                .pointerInput(acc.id, canDrag) {
                                                    if (!canDrag) return@pointerInput
                                                    detectDragGestures(
                                                        onDragStart = {
                                                            if (displayedAccounts.size <= 1) return@detectDragGestures
                                                            draggingAccountId = acc.id
                                                            dragOffsetY = 0f
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        },
                                                        onDrag = { change, dragAmount ->
                                                            if (draggingAccountId != acc.id) return@detectDragGestures
                                                            change.consume()
                                                            dragOffsetY += dragAmount.y
                                                            var currentIdx = displayedAccounts.indexOfFirst { it.id == acc.id }
                                                            if (currentIdx < 0) return@detectDragGestures
                                                            while (currentIdx < displayedAccounts.lastIndex) {
                                                                val nextId = displayedAccounts[currentIdx + 1].id
                                                                val nextHeight = rowHeights[nextId] ?: 1f
                                                                if (dragOffsetY > nextHeight * 0.5f) {
                                                                    val moved = displayedAccounts.removeAt(currentIdx)
                                                                    displayedAccounts.add(currentIdx + 1, moved)
                                                                    dragOffsetY -= nextHeight
                                                                    currentIdx += 1
                                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                } else {
                                                                    break
                                                                }
                                                            }
                                                            while (currentIdx > 0) {
                                                                val prevId = displayedAccounts[currentIdx - 1].id
                                                                val prevHeight = rowHeights[prevId] ?: 1f
                                                                if (dragOffsetY < -prevHeight * 0.5f) {
                                                                    val moved = displayedAccounts.removeAt(currentIdx)
                                                                    displayedAccounts.add(currentIdx - 1, moved)
                                                                    dragOffsetY += prevHeight
                                                                    currentIdx -= 1
                                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                } else {
                                                                    break
                                                                }
                                                            }
                                                        },
                                                        onDragEnd = { commitAndResetDrag() },
                                                        onDragCancel = { commitAndResetDrag() },
                                                    )
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DragHandle,
                                                contentDescription = null,
                                                tint = when {
                                                    isDragging -> colors.textPrimary
                                                    canDrag -> colors.textMuted
                                                    else -> colors.textMuted.copy(alpha = 0.35f)
                                                },
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            painter = painterResource(ProviderVisuals.iconRes(acc.providerId)),
                                            contentDescription = null,
                                            tint = ProviderVisuals.iconTint(acc.providerId, colors.isDark),
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = accountTitle,
                                                color = colors.textPrimary,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = if (acc.enabled) {
                                                    stringResource(R.string.settings_account_enabled)
                                                } else {
                                                    stringResource(R.string.settings_account_disabled)
                                                },
                                                color = colors.textMuted,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        Switch(
                                            checked = acc.enabled,
                                            modifier = Modifier.semantics { contentDescription = accountTitle },
                                            onCheckedChange = { onToggleAccountEnabled(acc.id, it) },
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        IconButton(
                                            onClick = { onEditAccount(acc.id) },
                                            modifier = Modifier.size(36.dp),
                                        ) {
                                            Icon(
                                                Icons.Outlined.Edit,
                                                contentDescription = stringResource(R.string.detail_edit_cd),
                                                tint = colors.textSecondary,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                        IconButton(
                                            onClick = { onDeleteAccount(acc.id) },
                                            modifier = Modifier.size(36.dp),
                                        ) {
                                            Icon(
                                                Icons.Outlined.DeleteOutline,
                                                contentDescription = stringResource(R.string.common_delete),
                                                tint = colors.paceRed,
                                                modifier = Modifier.size(17.dp),
                                            )
                                        }
                                    }
                                }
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
                        shape = OtuShapes.control,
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
                        shape = OtuShapes.control,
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
                HorizontalDivider(color = colors.border)
                Text(
                    text = stringResource(R.string.settings_cred_sync_title),
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.settings_cred_sync_description),
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = OtuShapes.control,
                        border = BorderStroke(1.dp, colors.border),
                        enabled = !backupBusy,
                        onClick = {
                            exportPassphrase = ""
                            exportPassphraseConfirm = ""
                            exportPassphraseVisible = false
                            exportIncludeRotating = false
                            exportDialogError = null
                            showCredSyncExportDialog = true
                        },
                    ) {
                        Icon(Icons.Outlined.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.settings_cred_sync_export), fontSize = 12.sp)
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = OtuShapes.control,
                        border = BorderStroke(1.dp, colors.border),
                        enabled = !backupBusy,
                        onClick = { credSyncImportDocumentLauncher.launch(arrayOf("*/*")) },
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.settings_cred_sync_import), fontSize = 12.sp)
                    }
                }
                if (credSyncMessage != null) {
                    Text(
                        text = credSyncMessage!!,
                        color = if (credSyncIsError) colors.paceRed else colors.textMuted,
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
                            shape = OtuShapes.control,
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
                    shape = OtuShapes.control,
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

    if (showCredSyncExportDialog) {
        AlertDialog(
            onDismissRequest = { clearExportDialogState() },
            title = { Text(stringResource(R.string.settings_cred_sync_export_dialog_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = exportPassphrase,
                        onValueChange = {
                            exportPassphrase = it
                            exportDialogError = null
                        },
                        label = { Text(stringResource(R.string.settings_cred_sync_passphrase_label)) },
                        singleLine = true,
                        visualTransformation = if (exportPassphraseVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
                        trailingIcon = {
                            IconButton(onClick = { exportPassphraseVisible = !exportPassphraseVisible }) {
                                Icon(
                                    imageVector = if (exportPassphraseVisible) {
                                        Icons.Outlined.VisibilityOff
                                    } else {
                                        Icons.Outlined.Visibility
                                    },
                                    contentDescription = stringResource(
                                        if (exportPassphraseVisible) {
                                            R.string.settings_cred_sync_hide_passphrase
                                        } else {
                                            R.string.settings_cred_sync_show_passphrase
                                        },
                                    ),
                                )
                            }
                        },
                        shape = OtuShapes.control,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = exportPassphraseConfirm,
                        onValueChange = {
                            exportPassphraseConfirm = it
                            exportDialogError = null
                        },
                        label = { Text(stringResource(R.string.settings_cred_sync_passphrase_confirm_label)) },
                        singleLine = true,
                        visualTransformation = if (exportPassphraseVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
                        shape = OtuShapes.control,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (exportDialogError != null) {
                        Text(
                            text = exportDialogError!!,
                            color = colors.paceRed,
                            fontSize = 11.sp,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { exportIncludeRotating = !exportIncludeRotating },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = exportIncludeRotating,
                            onCheckedChange = { exportIncludeRotating = it },
                        )
                        Text(
                            text = stringResource(R.string.settings_cred_sync_include_rotating),
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        text = stringResource(R.string.settings_cred_sync_rotating_warning),
                        color = if (exportIncludeRotating) colors.paceRed else colors.textMuted,
                        fontSize = 11.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when {
                            exportPassphrase.length < EncryptedCredentialEnvelope.MIN_PASSPHRASE_LENGTH -> {
                                exportDialogError = context.getString(R.string.settings_cred_sync_passphrase_too_short)
                            }
                            exportPassphrase != exportPassphraseConfirm -> {
                                exportDialogError = context.getString(R.string.settings_cred_sync_passphrase_mismatch)
                            }
                            else -> {
                                pendingExportPassphrase = exportPassphrase
                                pendingExportIncludeRotating = exportIncludeRotating
                                clearExportDialogState()
                                credSyncExportDocumentLauncher.launch("opentokenusage-credentials.otubak")
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.settings_cred_sync_dialog_export_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { clearExportDialogState() }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    if (showCredSyncImportDialog) {
        AlertDialog(
            onDismissRequest = { clearImportDialogState() },
            title = { Text(stringResource(R.string.settings_cred_sync_import_dialog_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = importPassphrase,
                        onValueChange = {
                            importPassphrase = it
                            importDialogError = null
                        },
                        label = { Text(stringResource(R.string.settings_cred_sync_passphrase_label)) },
                        singleLine = true,
                        visualTransformation = if (importPassphraseVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
                        trailingIcon = {
                            IconButton(onClick = { importPassphraseVisible = !importPassphraseVisible }) {
                                Icon(
                                    imageVector = if (importPassphraseVisible) {
                                        Icons.Outlined.VisibilityOff
                                    } else {
                                        Icons.Outlined.Visibility
                                    },
                                    contentDescription = stringResource(
                                        if (importPassphraseVisible) {
                                            R.string.settings_cred_sync_hide_passphrase
                                        } else {
                                            R.string.settings_cred_sync_show_passphrase
                                        },
                                    ),
                                )
                            }
                        },
                        shape = OtuShapes.control,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (importDialogError != null) {
                        Text(
                            text = importDialogError!!,
                            color = colors.paceRed,
                            fontSize = 11.sp,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { importIncludeRotating = !importIncludeRotating },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = importIncludeRotating,
                            onCheckedChange = { importIncludeRotating = it },
                        )
                        Text(
                            text = stringResource(R.string.settings_cred_sync_include_rotating),
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        text = stringResource(R.string.settings_cred_sync_rotating_warning),
                        color = if (importIncludeRotating) colors.paceRed else colors.textMuted,
                        fontSize = 11.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (importPassphrase.length < EncryptedCredentialEnvelope.MIN_PASSPHRASE_LENGTH) {
                            importDialogError = context.getString(R.string.settings_cred_sync_passphrase_too_short)
                            return@TextButton
                        }
                        val rawText = pendingImportRawText
                        val passphrase = importPassphrase
                        val includeRotating = importIncludeRotating
                        clearImportDialogState()
                        if (rawText == null) return@TextButton
                        backupBusy = true
                        credSyncMessage = null
                        credSyncIsError = false
                        updaterScope.launch {
                            try {
                                val summary = withContext(Dispatchers.IO) {
                                    onImportCredentialSync(rawText, passphrase, includeRotating).getOrThrow()
                                }
                                credSyncIsError = false
                                val base = context.getString(
                                    R.string.settings_cred_sync_import_success_format,
                                    summary.importedCount,
                                    summary.addedCount,
                                    summary.updatedCount,
                                    summary.skippedRotatingCount,
                                )
                                val message = if (summary.skippedUnsupportedCount > 0) {
                                    base + context.getString(
                                        R.string.settings_cred_sync_import_unsupported_suffix_format,
                                        summary.skippedUnsupportedCount,
                                    )
                                } else {
                                    base
                                }
                                credSyncMessage = message
                                showFeedback(message)
                            } catch (err: Exception) {
                                credSyncIsError = true
                                val message = err.message ?: context.getString(R.string.settings_cred_sync_import_failed)
                                credSyncMessage = message
                                showFeedback(message)
                            } finally {
                                backupBusy = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.settings_cred_sync_dialog_import_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { clearImportDialogState() }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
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
        modifier = Modifier
            .fillMaxWidth()
            .otuCardShadow(colors, OtuShapes.card),
        shape = OtuShapes.card,
        color = colors.card,
        border = BorderStroke(0.75.dp, colors.border.copy(alpha = if (colors.isDark) 1f else 0.7f)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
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
