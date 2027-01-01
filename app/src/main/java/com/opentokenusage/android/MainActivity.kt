package com.opentokenusage.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.opentokenusage.android.ui.theme.LocalOtuColors
import com.opentokenusage.android.ui.theme.isDarkTheme
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.opentokenusage.android.data.auth.AntigravityOAuthClientSettings
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.RefreshIntervalOption
import com.opentokenusage.android.domain.model.ResetTimerMode
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.ui.screens.AddProviderScreen
import com.opentokenusage.android.ui.screens.OverviewScreen
import com.opentokenusage.android.ui.screens.ProviderDetailScreen
import com.opentokenusage.android.ui.screens.SettingsScreen
import com.opentokenusage.android.ui.theme.OpenTokenUsageTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var pendingEditAccountId by mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeEditAccountExtra(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        consumeEditAccountExtra(intent)
        val container = (application as OpenTokenUsageApp).container
        val repo = container.repository
        val antigravityOAuth = container.antigravityOAuthCoordinator
        val openDesignDeviceAuth = container.openDesignDeviceAuthCoordinator

        setContent {
            val navController = rememberNavController()
            val scope = rememberCoroutineScope()

            val accounts by repo.accounts.collectAsStateWithLifecycle()
            val antigravityOAuthSettings by container.antigravityOAuthSettings.settings.collectAsStateWithLifecycle()
            val snapshots by repo.snapshots.collectAsStateWithLifecycle()
            val settings by repo.settings.collectAsStateWithLifecycle()
            val history by repo.history.collectAsStateWithLifecycle()
            val fxRates by repo.fxRates.collectAsStateWithLifecycle()
            val isRefreshing by repo.isRefreshing.collectAsStateWithLifecycle()
            val lastSyncMs by repo.lastSyncMs.collectAsStateWithLifecycle()
            val serviceStatuses by repo.serviceStatuses.collectAsStateWithLifecycle()
            val availableUpdate by repo.availableUpdate.collectAsStateWithLifecycle()

            // System bar icon colors follow the forced LIGHT / OLED_DARK / SYSTEM theme so the
            // icons keep enough contrast even when the device dark mode differs from the app theme.
            val view = LocalView.current
            val useDarkSystemBars = settings.themeMode.isDarkTheme(isSystemInDarkTheme())
            LaunchedEffect(useDarkSystemBars) {
                WindowCompat.getInsetsController(window, view).apply {
                    // isAppearanceLight*Bars means "draw dark icons for a light background".
                    isAppearanceLightStatusBars = !useDarkSystemBars
                    isAppearanceLightNavigationBars = !useDarkSystemBars
                }
            }

            LaunchedEffect(Unit) {
                repo.initialize()
                // One startup check per process; the policy limits it to once per 24h.
                repo.checkForUpdateIfDue(container.appUpdater)
            }

            LaunchedEffect(pendingEditAccountId, accounts) {
                val editId = pendingEditAccountId ?: return@LaunchedEffect
                if (accounts.any { it.id == editId }) {
                    navController.navigate("add?editAccountId=$editId") {
                        launchSingleTop = true
                    }
                    pendingEditAccountId = null
                } else if (accounts.isNotEmpty()) {
                    // Account was deleted between the notification and the tap; nothing to edit.
                    pendingEditAccountId = null
                }
            }

            LaunchedEffect(Unit) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    combine(
                        repo.settings.map { it.refreshInterval }.distinctUntilChanged(),
                        repo.accounts.map { list -> list.filter { it.enabled }.map { it.id } }.distinctUntilChanged(),
                    ) { interval, enabledIds -> interval to enabledIds }
                        .collectLatest { (interval, enabledIds) ->
                            if (interval == RefreshIntervalOption.MANUAL || enabledIds.isEmpty()) {
                                return@collectLatest
                            }
                            while (true) {
                                val waitMs = repo.nextForegroundRefreshDelayMs() ?: return@collectLatest
                                if (waitMs > 0L) {
                                    delay(waitMs)
                                }
                                if (interval == RefreshIntervalOption.SMART) {
                                    repo.refreshDueSmartAccounts()
                                } else {
                                    repo.refreshAll(isManual = false)
                                }
                                delay(1_000L)
                            }
                        }
                }
            }

            val displaySnapshots = remember(accounts, snapshots, serviceStatuses) { repo.orderedDisplaySnapshots() }

            OpenTokenUsageTheme(settings.themeMode) {
                val colors = LocalOtuColors.current
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.background),
                ) {
                    NavHost(navController = navController, startDestination = "overview") {
                        composable("overview") {
                            OverviewScreen(
                                accounts = accounts,
                                displaySnapshots = displaySnapshots,
                                settings = settings,
                                fxRates = fxRates,
                                isRefreshing = isRefreshing,
                                lastSyncMs = lastSyncMs,
                                availableUpdate = availableUpdate,
                                onRefreshAll = { repo.refreshAll(isManual = true) },
                                onDismissUpdate = { version ->
                                    scope.launch { repo.dismissUpdateBanner(version) }
                                },
                                onAddProvider = { preselected ->
                                    val route = if (preselected != null) {
                                        "add?providerId=$preselected"
                                    } else {
                                        "add"
                                    }
                                    navController.navigate(route)
                                },
                                onOpenSettings = { navController.navigate("settings") },
                                onOpenDetail = { accId -> navController.navigate("detail/$accId") },
                                onToggleDisplayMode = {
                                    scope.launch {
                                        repo.updateSettings { s ->
                                            val next = if (s.displayMode == UsageDisplayMode.LEFT) UsageDisplayMode.USED else UsageDisplayMode.LEFT
                                            s.copy(displayMode = next)
                                        }
                                    }
                                },
                                onToggleResetMode = {
                                    scope.launch {
                                        repo.updateSettings { s ->
                                            val next = if (s.resetTimerMode == ResetTimerMode.RELATIVE) ResetTimerMode.ABSOLUTE else ResetTimerMode.RELATIVE
                                            s.copy(resetTimerMode = next)
                                        }
                                    }
                                },
                                onTogglePin = { id -> repo.togglePinnedAccount(id) },
                            )
                        }

                        composable(
                            route = "add?providerId={providerId}&editAccountId={editAccountId}",
                            arguments = listOf(
                                navArgument("providerId") { type = NavType.StringType; nullable = true; defaultValue = null },
                                navArgument("editAccountId") { type = NavType.StringType; nullable = true; defaultValue = null },
                            ),
                        ) { entry ->
                            val preselected = entry.arguments?.getString("providerId")
                            val editId = entry.arguments?.getString("editAccountId")
                            val editingAccount = remember(accounts, editId) {
                                accounts.firstOrNull { it.id == editId }
                            }
                            var loadedSecret by remember(editId) { mutableStateOf<AccountSecret?>(null) }
                            LaunchedEffect(editId) {
                                if (editId != null) loadedSecret = repo.getSecret(editId)
                            }
                            AddProviderScreen(
                                preselectedProviderId = preselected,
                                editingAccount = editingAccount,
                                initialSecret = loadedSecret,
                                antigravityOAuth = antigravityOAuth,
                                openDesignDeviceAuth = openDesignDeviceAuth,
                                antigravityOAuthSettings = antigravityOAuthSettings,
                                onSaveAntigravityOAuthSettings = { id, secret ->
                                    container.antigravityOAuthSettings.save(id, secret, container.providerStrings)
                                },
                                onTestAndSaveNew = { pid, label, region, host, secret, verify, customBalance ->
                                    repo.addAccountAndProbe(pid, label, region, host, secret, verify, customBalance)
                                },
                                onUpdateExisting = { id, label, region, host, sec, customBalance ->
                                    repo.updateAccountCredentials(id, label, region, host, sec, customBalance)
                                },
                                onBack = { navController.popBackStack() },
                            )
                        }

                        composable(
                            route = "detail/{accountId}",
                            arguments = listOf(navArgument("accountId") { type = NavType.StringType }),
                        ) { entry ->
                            val accountId = entry.arguments?.getString("accountId").orEmpty()
                            val snapshot = displaySnapshots.firstOrNull { it.accountId == accountId }
                                ?: snapshots[accountId]
                            val ownedAccount = accounts.firstOrNull { it.id == accountId }

                            ProviderDetailScreen(
                                snapshot = snapshot,
                                history = history[accountId].orEmpty(),
                                settings = settings,
                                fxRates = fxRates,
                                isOwnedAccount = ownedAccount != null,
                                isRefreshing = isRefreshing,
                                onRefresh = { repo.refreshAccount(accountId, isManual = true) },
                                onEdit = {
                                    if (ownedAccount != null) {
                                        navController.navigate("add?editAccountId=${ownedAccount.id}")
                                    }
                                },
                                onDelete = {
                                    scope.launch { repo.deleteAccount(accountId) }
                                },
                                onToggleResetMode = {
                                    scope.launch {
                                        repo.updateSettings { s ->
                                            val next = if (s.resetTimerMode == ResetTimerMode.RELATIVE) ResetTimerMode.ABSOLUTE else ResetTimerMode.RELATIVE
                                            s.copy(resetTimerMode = next)
                                        }
                                    }
                                },
                                onUpdateAlertThresholds = { thresholds ->
                                    scope.launch {
                                        repo.updateSettings { s ->
                                            s.withAccountAlertThresholds(accountId, thresholds)
                                        }
                                    }
                                },
                                onBack = { navController.popBackStack() },
                            )
                        }

                        composable("settings") {
                            SettingsScreen(
                                settings = settings,
                                accounts = accounts,
                                appUpdater = container.appUpdater,
                                onUpdateSettings = { transform ->
                                    scope.launch { repo.updateSettings(transform) }
                                },
                                onToggleAccountEnabled = { id, enabled ->
                                    scope.launch { repo.setAccountEnabled(id, enabled) }
                                },
                                onReorderAccounts = { orderedIds ->
                                    scope.launch { repo.reorderAccounts(orderedIds) }
                                },
                                onDeleteAccount = { id ->
                                    scope.launch { repo.deleteAccount(id) }
                                },
                                onEditAccount = { id ->
                                    navController.navigate("add?editAccountId=$id")
                                },
                                onExportSettingsJson = { repo.exportSettingsBackupJson() },
                                onImportSettingsJson = { raw -> repo.importSettingsBackupJson(raw) },
                                onExportCredentialSync = { passphrase, includeRotating ->
                                    repo.exportCredentialSyncFile(passphrase, includeRotating)
                                },
                                onImportCredentialSync = { raw, passphrase, includeRotating ->
                                    repo.importCredentialSyncFile(raw, passphrase, includeRotating)
                                },
                                onUpdateCheckCompleted = {
                                    scope.launch { repo.noteUpdateCheckCompleted() }
                                },
                                onBack = { navController.popBackStack() },
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Reads the re-login deep link target from the incoming intent and clears the extra immediately
     * so a configuration change or intent re-delivery cannot navigate twice.
     */
    private fun consumeEditAccountExtra(incoming: Intent?) {
        if (incoming == null) return
        // External deep links (ACTION_VIEW, e.g. opentokenusage://oauth/antigravity...) must never
        // be able to steer the editor through an injected edit-account extra. Internal intents
        // (notification PendingIntent / launcher) keep honoring the extra.
        if (!shouldHonorEditAccountExtra(incoming.action)) {
            incoming.removeExtra(EXTRA_EDIT_ACCOUNT_ID)
            return
        }
        val accountId = incoming.getStringExtra(EXTRA_EDIT_ACCOUNT_ID) ?: return
        incoming.removeExtra(EXTRA_EDIT_ACCOUNT_ID)
        pendingEditAccountId = accountId
    }

    companion object {
        /** Extra set by the "re-login required" notification so the editor opens directly. */
        const val EXTRA_EDIT_ACCOUNT_ID = "edit_account_id"
    }
}

/**
 * External `ACTION_VIEW` deep links (e.g. the Antigravity OAuth return URI) are untrusted
 * entry points and must never honor [MainActivity.EXTRA_EDIT_ACCOUNT_ID]. Internal intents
 * (notification PendingIntent / launcher) keep the existing edit-account behavior.
 */
internal fun shouldHonorEditAccountExtra(action: String?): Boolean = action != Intent.ACTION_VIEW
