package com.opentokenusage.android.data.repository

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import com.opentokenusage.android.R
import com.opentokenusage.android.data.auth.AntigravityOAuthSettingsStore
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.ProviderStatusClient
import com.opentokenusage.android.data.network.clients.ProviderClientRegistry
import com.opentokenusage.android.data.network.doubleOrNull
import com.opentokenusage.android.data.network.objOrNull
import com.opentokenusage.android.data.network.runCatchingCancellable
import com.opentokenusage.android.data.storage.AccountSecretsStore
import com.opentokenusage.android.data.storage.AlertDedupeState
import com.opentokenusage.android.data.storage.FxRateCache
import com.opentokenusage.android.data.storage.GateDecision
import com.opentokenusage.android.data.storage.LocalAppStores
import com.opentokenusage.android.data.storage.RateLimitGateStore
import com.opentokenusage.android.data.update.AppUpdater
import com.opentokenusage.android.data.update.AvailableUpdate
import com.opentokenusage.android.domain.logic.BackgroundRefreshPolicy
import com.opentokenusage.android.domain.logic.CredentialSyncCodec
import com.opentokenusage.android.domain.logic.SettingsBackupCodec
import com.opentokenusage.android.domain.logic.SmartRefreshPolicy
import com.opentokenusage.android.domain.logic.SmartRefreshState
import com.opentokenusage.android.domain.logic.UpdateCheckPolicy
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.CredentialSyncExportResult
import com.opentokenusage.android.domain.model.CredentialSyncImportSummary
import com.opentokenusage.android.domain.model.CustomBalanceConfig
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.MiniMaxRegion
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.ProviderServiceStatus
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.SettingsBackupImportSummary
import com.opentokenusage.android.domain.model.UsageHistoryEntry
import com.opentokenusage.android.tile.UsageQuickSettingsTileService
import com.opentokenusage.android.util.NetworkStatus
import com.opentokenusage.android.util.NotificationHelper
import com.opentokenusage.android.widget.UsageMiniWidget
import com.opentokenusage.android.widget.UsageOverviewWidget
import com.opentokenusage.android.widget.UsageSingleWidget
import com.opentokenusage.android.widget.UsageStatusStripWidget
import com.opentokenusage.android.worker.UsageRefreshScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates accounts, encrypted credentials, cached snapshots, per-account single-flight
 * probes, 429 gates, alerts, FX rates, and Jetpack Glance widget updates.
 * Strictly initializes empty with zero pre-configured accounts or placeholder metrics.
 */
class UsageRepository(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val stores: LocalAppStores,
    private val secretsStore: AccountSecretsStore,
    private val antigravityOAuthSettings: AntigravityOAuthSettingsStore,
    private val gateStore: RateLimitGateStore,
    private val clientRegistry: ProviderClientRegistry,
    private val notificationHelper: NotificationHelper,
    private val statusClient: ProviderStatusClient = ProviderStatusClient(httpClient),
    private val strings: ProviderStrings = ProviderStrings.from(context),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val perAccountLocks = ConcurrentHashMap<String, Mutex>()
    private val smartRefreshStates = ConcurrentHashMap<String, SmartRefreshState>()
    private val refreshAllLock = Mutex()
    private val initMutex = Mutex()
    private val stateMutex = Mutex()
    private val alertStateMutex = Mutex()
    private val widgetUpdates = WidgetUpdateBatcher()
    @Volatile private var initialized = false

    private val _accounts = MutableStateFlow<List<ConfiguredAccount>>(emptyList())
    val accounts: StateFlow<List<ConfiguredAccount>> = _accounts.asStateFlow()

    private val _snapshots = MutableStateFlow<Map<String, ProviderSnapshot>>(emptyMap())
    val snapshots: StateFlow<Map<String, ProviderSnapshot>> = _snapshots.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _history = MutableStateFlow<Map<String, List<UsageHistoryEntry>>>(emptyMap())
    val history: StateFlow<Map<String, List<UsageHistoryEntry>>> = _history.asStateFlow()

    private val _fxRates = MutableStateFlow<Map<String, Double>>(emptyMap())
    val fxRates: StateFlow<Map<String, Double>> = _fxRates.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _lastSyncMs = MutableStateFlow<Long?>(null)
    val lastSyncMs: StateFlow<Long?> = _lastSyncMs.asStateFlow()

    private val _serviceStatuses = MutableStateFlow<Map<String, ProviderServiceStatus>>(emptyMap())
    val serviceStatuses: StateFlow<Map<String, ProviderServiceStatus>> = _serviceStatuses.asStateFlow()

    private val _availableUpdate = MutableStateFlow<AvailableUpdate?>(null)

    /** Newer build found by the startup check; drives the dismissible overview banner. */
    val availableUpdate: StateFlow<AvailableUpdate?> = _availableUpdate.asStateFlow()

    suspend fun initialize() {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return
            antigravityOAuthSettings.load()
            val savedAccounts = stores.loadAccounts()
            val (supportedAccounts, removedUnsupportedAccounts) = partitionSupportedStoredAccounts(savedAccounts)
            _accounts.value = supportedAccounts
            val savedSnapshots = stores.loadSnapshots()
            _snapshots.value = filterSupportedStoredSnapshots(savedSnapshots)
            val removedSnapshotIds = savedSnapshots.keys - _snapshots.value.keys
            _settings.value = stores.loadSettings()
            _history.value = stores.loadHistory()
            _fxRates.value = stores.loadFxCache().rates
            _serviceStatuses.value = _snapshots.value.values
                .mapNotNull { snap -> snap.serviceStatus?.let { snap.providerId to it } }
                .toMap()
            _lastSyncMs.value = _snapshots.value.values.maxOfOrNull { it.fetchedAtMs }
            if (removedUnsupportedAccounts.isNotEmpty() || removedSnapshotIds.isNotEmpty()) {
                stores.saveAccounts(_accounts.value)
                stores.saveSnapshots(_snapshots.value)
                for (account in removedUnsupportedAccounts) {
                    secretsStore.deleteSecret(account.id)
                    gateStore.clear(account.id)
                    stores.deleteAccountHistory(account.id)
                }
                var cleanedSettings = _settings.value
                for (account in removedUnsupportedAccounts) {
                    if (cleanedSettings.accountAlertThresholds.containsKey(account.id)) {
                        cleanedSettings = cleanedSettings.withAccountAlertThresholds(account.id, null)
                    }
                }
                val removedIds = removedUnsupportedAccounts.map { it.id }.toSet() + removedSnapshotIds
                val remainingPinned = cleanedSettings.pinnedAccountIds.filterNot { it in removedIds }
                if (remainingPinned != cleanedSettings.pinnedAccountIds) {
                    cleanedSettings = cleanedSettings.copy(pinnedAccountIds = remainingPinned)
                }
                if (cleanedSettings != _settings.value) {
                    _settings.value = cleanedSettings
                    stores.saveSettings(cleanedSettings)
                }
                val removedAccountIds = removedUnsupportedAccounts.map { it.id }.toSet() + removedSnapshotIds
                val staleWidgetIds = stores.loadWidgetBindings()
                    .filterValues { it in removedAccountIds || it.startsWith("sync_") }
                    .keys
                    .toIntArray()
                if (staleWidgetIds.isNotEmpty()) stores.removeWidgetBindings(staleWidgetIds)
                UsageRefreshScheduler.syncSchedule(context, _settings.value, hasAccounts = _accounts.value.isNotEmpty())
            }
            initialized = true
        }
        runCatching {
            notificationHelper.updatePersistentNotification(orderedDisplaySnapshots(), _settings.value)
        }
        UsageQuickSettingsTileService.requestListeningState(context)
    }

    /** Tests connection cleanly without persisting yet; throws ProviderProbeException on failure. */
    suspend fun testConnection(
        providerId: ProviderId,
        label: String,
        region: MiniMaxRegion,
        customHost: String,
        secret: AccountSecret,
        customBalance: CustomBalanceConfig? = null,
    ): ProviderSnapshot {
        val tempAccount = ConfiguredAccount(
            id = "test_${UUID.randomUUID()}",
            providerId = providerId.id,
            label = label.trim(),
            enabled = true,
            region = region,
            customHost = customHost.trim(),
            customBalance = customBalance,
        )
        val now = System.currentTimeMillis()
        val result = clientRegistry.clientFor(providerId.id).probe(tempAccount, secret, now)
        return ProviderSnapshot(
            accountId = tempAccount.id,
            providerId = providerId.id,
            displayName = providerId.displayName,
            accountLabel = label.trim(),
            plan = result.plan,
            lines = result.lines,
            fetchedAtMs = now,
        )
    }

    /** Adds or updates a user-configured account and immediately probes its real usage data. */
    suspend fun addAccountAndProbe(
        providerId: ProviderId,
        label: String,
        region: MiniMaxRegion,
        customHost: String,
        secret: AccountSecret,
        verifyFirst: Boolean = true,
        customBalance: CustomBalanceConfig? = null,
    ): Result<ConfiguredAccount> {
        initialize()
        val newAccount = ConfiguredAccount(
            id = UUID.randomUUID().toString(),
            providerId = providerId.id,
            label = label.trim(),
            enabled = true,
            region = region,
            customHost = customHost.trim(),
            sortOrder = (_accounts.value.maxOfOrNull { it.sortOrder } ?: -1) + 1,
            createdAtMs = System.currentTimeMillis(),
            customBalance = customBalance,
        )

        val now = System.currentTimeMillis()
        val probeResult = if (verifyFirst) {
            try {
                clientRegistry.clientFor(providerId.id).probe(newAccount, secret, now)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return Result.failure(e)
            }
        } else {
            null
        }

        val secretToStore = probeResult?.updatedSecret ?: secret
        secretsStore.saveSecret(newAccount.id, secretToStore)

        val updatedAccounts = (_accounts.value + newAccount).sortedBy { it.sortOrder }
        _accounts.value = updatedAccounts
        stores.saveAccounts(updatedAccounts)

        if (probeResult != null) {
            applyProbeResult(newAccount, probeResult, now)
        } else {
            refreshAccount(newAccount.id, isManual = true)
        }

        UsageRefreshScheduler.syncSchedule(context, _settings.value, hasAccounts = true)
        updateWidgets()
        return Result.success(newAccount)
    }

    suspend fun updateAccountCredentials(
        accountId: String,
        label: String,
        region: MiniMaxRegion,
        customHost: String,
        newSecret: AccountSecret?,
        customBalance: CustomBalanceConfig? = null,
    ) {
        initialize()
        val list = _accounts.value.map {
            if (it.id == accountId) {
                it.copy(
                    label = label.trim(),
                    region = region,
                    customHost = customHost.trim(),
                    customBalance = customBalance,
                )
            } else {
                it
            }
        }
        _accounts.value = list
        stores.saveAccounts(list)
        if (newSecret != null) {
            secretsStore.saveSecret(accountId, newSecret)
        }
        gateStore.clear(accountId)
        notificationHelper.cancelAuthRequiredNotification(accountId)
        smartRefreshStates.remove(accountId)
        refreshAccount(accountId, isManual = true)
        updateWidgets()
    }

    suspend fun setAccountEnabled(accountId: String, enabled: Boolean) {
        initialize()
        val list = _accounts.value.map { if (it.id == accountId) it.copy(enabled = enabled) else it }
        _accounts.value = list
        stores.saveAccounts(list)
        updateWidgets()
    }

    suspend fun moveAccount(accountId: String, direction: Int) {
        initialize()
        val list = _accounts.value.sortedBy { it.sortOrder }.toMutableList()
        val idx = list.indexOfFirst { it.id == accountId }
        val target = idx + direction
        if (idx < 0 || target !in list.indices) return
        val item = list.removeAt(idx)
        list.add(target, item)
        val reindexed = list.mapIndexed { i, acc -> acc.copy(sortOrder = i) }
        _accounts.value = reindexed
        stores.saveAccounts(reindexed)
        updateWidgets()
    }

    suspend fun reorderAccounts(orderedIds: List<String>) {
        initialize()
        val current = _accounts.value
        if (current.isEmpty()) return
        val byId = current.associateBy { it.id }
        val seen = HashSet<String>(orderedIds.size)
        val ordered = mutableListOf<ConfiguredAccount>()
        for (id in orderedIds) {
            if (seen.add(id)) {
                byId[id]?.let(ordered::add)
            }
        }
        val sortedCurrent = current.sortedBy { it.sortOrder }
        sortedCurrent.forEach { acc ->
            if (seen.add(acc.id)) ordered.add(acc)
        }
        val reindexed = ordered.mapIndexed { i, acc -> acc.copy(sortOrder = i) }
        if (sortedCurrent.map { it.id } == reindexed.map { it.id } &&
            sortedCurrent.map { it.sortOrder } == reindexed.map { it.sortOrder }
        ) {
            return
        }
        _accounts.value = reindexed
        stores.saveAccounts(reindexed)
        updateWidgets()
    }

    suspend fun deleteAccount(accountId: String) {
        initialize()
        val updated = _accounts.value.filterNot { it.id == accountId }
        _accounts.value = updated
        stores.saveAccounts(updated)

        secretsStore.deleteSecret(accountId)
        gateStore.clear(accountId)
        notificationHelper.cancelAuthRequiredNotification(accountId)
        smartRefreshStates.remove(accountId)
        stores.deleteAccountHistory(accountId)
        stores.delete(accountId)

        stateMutex.withLock {
            _snapshots.update { it - accountId }
            stores.saveSnapshots(_snapshots.value)
        }

        val currentSettings = _settings.value
        var cleanedSettings = currentSettings
        if (cleanedSettings.accountAlertThresholds.containsKey(accountId)) {
            cleanedSettings = cleanedSettings.withAccountAlertThresholds(accountId, null)
        }
        if (accountId in cleanedSettings.pinnedAccountIds) {
            cleanedSettings = cleanedSettings.copy(
                pinnedAccountIds = cleanedSettings.pinnedAccountIds.filterNot { it == accountId },
            )
        }
        if (cleanedSettings != currentSettings) {
            _settings.value = cleanedSettings
            stores.saveSettings(cleanedSettings)
        }

        UsageRefreshScheduler.syncSchedule(context, _settings.value, hasAccounts = updated.isNotEmpty())
        updateWidgets()
    }

    /**
     * Toggles star pinning for [accountId]. Returns false without modifying state if adding
     * another account would exceed [AppSettings.MAX_PINNED_ACCOUNTS].
     */
    suspend fun togglePinnedAccount(accountId: String): Boolean {
        initialize()
        val updated = stateMutex.withLock {
            val current = _settings.value
            val pinned = current.pinnedAccountIds
            val nextPinned = if (accountId in pinned) {
                pinned.filterNot { it == accountId }
            } else {
                if (pinned.size >= AppSettings.MAX_PINNED_ACCOUNTS) return@withLock null
                (pinned + accountId).distinct()
            }
            val nextSettings = current.copy(pinnedAccountIds = nextPinned)
            _settings.value = nextSettings
            stores.saveSettings(nextSettings)
            nextSettings
        } ?: return false
        updateWidgets()
        return true
    }

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        initialize()
        val updated = transform(_settings.value)
        _settings.value = updated
        stores.saveSettings(updated)
        UsageRefreshScheduler.syncSchedule(context, updated, hasAccounts = _accounts.value.isNotEmpty())
        updateWidgets()
    }

    /** Exports AppSettings and non-secret account metadata as versioned JSON (no credentials). */
    suspend fun exportSettingsBackupJson(): String {
        initialize()
        return SettingsBackupCodec.exportJson(
            settings = _settings.value,
            accounts = _accounts.value,
        )
    }

    /** Imports AppSettings and non-secret account metadata from versioned JSON without touching secrets. */
    suspend fun importSettingsBackupJson(rawJson: String): Result<SettingsBackupImportSummary> {
        initialize()
        val payload = SettingsBackupCodec.importJson(rawJson, strings).getOrElse { return Result.failure(it) }
        val merged = SettingsBackupCodec.mergeBackup(
            currentAccounts = _accounts.value,
            currentSettings = _settings.value,
            backup = payload,
        )
        _accounts.value = merged.accounts
        _settings.value = merged.settings
        stores.saveAccounts(merged.accounts)
        stores.saveSettings(merged.settings)
        UsageRefreshScheduler.syncSchedule(
            context = context,
            settings = merged.settings,
            hasAccounts = merged.accounts.isNotEmpty(),
        )
        updateWidgets()
        return Result.success(merged.summary)
    }

    /** Exports configured credentials as a passphrase-encrypted `.otubak` v1 envelope JSON. */
    suspend fun exportCredentialSyncFile(
        passphrase: String,
        includeRotatingTokens: Boolean,
    ): Result<CredentialSyncExportResult> {
        initialize()
        val currentAccounts = _accounts.value
        val secretsByAccountId = buildMap {
            for (account in currentAccounts) {
                secretsStore.getSecret(account.id)?.let { put(account.id, it) }
            }
        }
        return CredentialSyncCodec.exportEncryptedJson(
            accounts = currentAccounts,
            secretsByAccountId = secretsByAccountId,
            passphrase = passphrase,
            includeRotatingTokens = includeRotatingTokens,
            strings = strings,
        )
    }

    /** Decrypts and merges credentials from a `.otubak` v1 envelope JSON into local storage. */
    suspend fun importCredentialSyncFile(
        rawText: String,
        passphrase: String,
        includeRotatingTokens: Boolean,
    ): Result<CredentialSyncImportSummary> {
        initialize()
        val payload = CredentialSyncCodec.decryptPayload(
            rawText = rawText,
            passphrase = passphrase,
            strings = strings,
        ).getOrElse { return Result.failure(it) }

        val result = stateMutex.withLock {
            val previousAccounts = _accounts.value
            val merged = CredentialSyncCodec.mergeCredentials(
                currentAccounts = previousAccounts,
                payload = payload,
                includeRotatingTokens = includeRotatingTokens,
            )
            val persisted = persistCredentialSyncImport(
                previousAccounts = previousAccounts,
                mergedAccounts = merged.accounts,
                secretsToSave = merged.secretsToSave,
                readSecret = { accountId -> secretsStore.getSecret(accountId) },
                saveSecret = { accountId, secret -> secretsStore.saveSecret(accountId, secret) },
                deleteSecret = { accountId -> secretsStore.deleteSecret(accountId) },
                saveAccounts = { accounts -> stores.saveAccounts(accounts) },
                setAccountsInMemory = { accounts -> _accounts.value = accounts },
            )
            if (persisted.isSuccess) {
                for (accountId in merged.secretsToSave.keys) {
                    gateStore.clear(accountId)
                    notificationHelper.cancelAuthRequiredNotification(accountId)
                    smartRefreshStates.remove(accountId)
                }
            }
            persisted.map { merged.summary }
        }
        if (result.isSuccess) {
            UsageRefreshScheduler.syncSchedule(
                context = context,
                settings = _settings.value,
                hasAccounts = _accounts.value.isNotEmpty(),
            )
            updateWidgets()
        }
        return result
    }

    suspend fun getSecret(accountId: String): AccountSecret? = secretsStore.getSecret(accountId)

    /**
     * Startup "new version" check. Runs at most once per [UpdateCheckPolicy.CHECK_INTERVAL_MS],
     * honours the auto-check setting and the Wi-Fi-only option, stamps the attempt *before*
     * the network call so a failure/403 is not retried on every launch, and stays silent on error.
     */
    suspend fun checkForUpdateIfDue(appUpdater: AppUpdater, nowMs: Long = System.currentTimeMillis()) {
        initialize()
        val settings = _settings.value
        val state = stores.loadUpdateCheckState()
        if (!UpdateCheckPolicy.shouldAutoCheck(settings.autoCheckAppUpdates, state.lastCheckedAtMs, nowMs)) return
        if (shouldSkipAutomaticNetwork(settings)) return
        stores.saveUpdateCheckState(state.copy(lastCheckedAtMs = nowMs))

        val result = appUpdater.checkForUpdate()
        if (result.isFailure) return
        val update = result.getOrNull()
        _availableUpdate.value = update?.takeIf {
            UpdateCheckPolicy.shouldShowBanner(it.versionName, state.dismissedVersion)
        }
    }

    /** Hides the overview banner for [versionName] until an even newer build appears. */
    suspend fun dismissUpdateBanner(versionName: String) {
        val state = stores.loadUpdateCheckState()
        stores.saveUpdateCheckState(state.copy(dismissedVersion = versionName))
        _availableUpdate.value = null
    }

    /** Records a completed manual check so the startup check does not immediately run again. */
    suspend fun noteUpdateCheckCompleted(nowMs: Long = System.currentTimeMillis()) {
        val state = stores.loadUpdateCheckState()
        stores.saveUpdateCheckState(state.copy(lastCheckedAtMs = nowMs))
    }

    suspend fun getWidgetBinding(appWidgetId: Int): String? = stores.loadWidgetBindings()[appWidgetId]

    suspend fun bindWidgetAccount(appWidgetId: Int, accountId: String) {
        stores.setWidgetBinding(appWidgetId, accountId)
        updateWidgets()
    }

    suspend fun removeWidgetBindings(appWidgetIds: IntArray) {
        stores.removeWidgetBindings(appWidgetIds)
    }

    suspend fun refreshDueSmartAccounts(nowMs: Long = System.currentTimeMillis()): Boolean {
        initialize()
        if (shouldSkipAutomaticNetwork()) return true
        val enabledAccounts = _accounts.value.filter { it.enabled }
        if (enabledAccounts.isEmpty()) {
            updateWidgets()
            return true
        }
        val dueAccounts = enabledAccounts.filter { account ->
            SmartRefreshPolicy.isDue(smartRefreshStates[account.id], nowMs)
        }
        if (dueAccounts.isEmpty()) return true
        return refreshAllLock.withLock {
            widgetUpdates.batch {
                _isRefreshing.value = true
                try {
                    maybeRefreshFxRates()
                    val results = coroutineScope {
                        dueAccounts.map { account ->
                            async { refreshAccount(account.id, isManual = false) }
                        }.awaitAll()
                    }
                    _lastSyncMs.value = System.currentTimeMillis()
                    updateWidgets()
                    results.all { it }
                } finally {
                    _isRefreshing.value = false
                }
            }
        }
    }

    fun nextForegroundRefreshDelayMs(nowMs: Long = System.currentTimeMillis()): Long? =
        SmartRefreshPolicy.nextForegroundDelayMs(
            interval = _settings.value.refreshInterval,
            lastSyncMs = _lastSyncMs.value,
            smartStates = smartRefreshStates,
            enabledAccountIds = _accounts.value.filter { it.enabled }.map { it.id },
            nowMs = nowMs,
        )

    suspend fun refreshAll(isManual: Boolean = false): Boolean {
        initialize()
        if (!isManual && shouldSkipAutomaticNetwork()) return true
        val enabledAccounts = _accounts.value.filter { it.enabled }
        if (enabledAccounts.isEmpty()) {
            updateWidgets()
            return true
        }
        return refreshAllLock.withLock {
            widgetUpdates.batch {
                _isRefreshing.value = true
                try {
                    maybeRefreshFxRates()
                    val results = coroutineScope {
                        enabledAccounts.map { account ->
                            async { refreshAccount(account.id, isManual = isManual) }
                        }.awaitAll()
                    }
                    _lastSyncMs.value = System.currentTimeMillis()
                    updateWidgets()
                    results.all { it }
                } finally {
                    _isRefreshing.value = false
                }
            }
        }
    }

    suspend fun refreshAccount(accountId: String, isManual: Boolean = false): Boolean {
        initialize()
        if (!isManual && shouldSkipAutomaticNetwork()) return true
        val account = _accounts.value.firstOrNull { it.id == accountId } ?: return true
        if (!account.enabled) return true

        val lock = perAccountLocks.getOrPut(accountId) { Mutex() }
        return lock.withLock {
            val now = System.currentTimeMillis()
            val gate = gateStore.checkGate(accountId, account.providerId, isManual, now)
            if (gate is GateDecision.AuthSuspended) {
                // Credentials expired: stay quiet (no probe, status page, stale rewrite, or widget redraw)
                // so the other accounts and the manual refresh path keep working.
                return@withLock true
            }
            if (gate is GateDecision.Blocked) {
                smartRefreshStates[accountId] = SmartRefreshPolicy.onGateBlocked(
                    current = smartRefreshStates[accountId] ?: SmartRefreshState(),
                    waitMs = gate.waitMs,
                    nowMs = now,
                )
                if (gate.isHardRateLimit) {
                    val status = refreshProviderStatus(account.providerId)
                    if (isManual) {
                        markErrorStale(
                            account = account,
                            errorMsg = strings.get(
                                R.string.repo_error_rate_limited_format,
                                UsageDisplayFormatter.formatDurationJa(gate.waitMs, strings),
                            ),
                            nowMs = now,
                            errorIsAuth = false,
                            errorStatusCode = 429,
                            serviceStatus = status,
                        )
                    }
                }
                return@withLock true
            }

            val secret = secretsStore.getSecret(accountId) ?: AccountSecret()
            gateStore.recordAttempt(accountId, now)
            coroutineScope {
                val statusDeferred = if (isManual) async { refreshProviderStatus(account.providerId) } else null
                val cachedStatus = _serviceStatuses.value[account.providerId]
                try {
                    val previousSnapshot = _snapshots.value[accountId]
                    val res = executeProbeWithSecretPersistence(
                        probe = { clientRegistry.clientFor(account.providerId).probe(account, secret, now) },
                        persistSecret = { secretsStore.saveSecret(accountId, it) },
                    )
                    val serviceStatus = statusDeferred?.await() ?: cachedStatus
                    gateStore.recordSuccess(accountId, now)
                    val updatedSnapshot = applyProbeResult(account, res, now, serviceStatus)
                    val usageChanged = SmartRefreshPolicy.hasProgressUsageChanged(previousSnapshot, updatedSnapshot)
                    smartRefreshStates[accountId] = SmartRefreshPolicy.onSuccess(
                        current = smartRefreshStates[accountId] ?: SmartRefreshState(),
                        usageChanged = usageChanged,
                        nowMs = now,
                        minGapMs = RateLimitGateStore.minimumAutoGapMs(account.providerId),
                    )
                    updateWidgetsInlineIfAllowed()
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ProviderProbeException) {
                    val serviceStatus = statusDeferred?.await() ?: refreshProviderStatus(account.providerId)
                    val rateLimitDelayMs = if (e.statusCode == 429 && e.retryAfterMs != null) {
                        gateStore.recordRateLimit(accountId, e.retryAfterMs, now)
                        e.retryAfterMs.coerceIn(60_000L, 6 * 60 * 60_000L)
                    } else {
                        0L
                    }
                    if (e.isAuthError) {
                        notifyAuthFailureOnce(account, now)
                    }
                    smartRefreshStates[accountId] = SmartRefreshPolicy.onFailure(
                        current = smartRefreshStates[accountId] ?: SmartRefreshState(),
                        nowMs = now,
                        minDelayMs = rateLimitDelayMs,
                    )
                    markErrorStale(
                        account = account,
                        errorMsg = e.message,
                        nowMs = now,
                        errorIsAuth = e.isAuthError,
                        errorStatusCode = e.statusCode,
                        serviceStatus = serviceStatus,
                    )
                    updateWidgetsInlineIfAllowed()
                    false
                } catch (e: Exception) {
                    val serviceStatus = statusDeferred?.await() ?: refreshProviderStatus(account.providerId)
                    smartRefreshStates[accountId] = SmartRefreshPolicy.onFailure(
                        current = smartRefreshStates[accountId] ?: SmartRefreshState(),
                        nowMs = now,
                    )
                    markErrorStale(
                        account = account,
                        errorMsg = e.message ?: strings.get(R.string.repo_error_fetch_failed),
                        nowMs = now,
                        errorIsAuth = false,
                        errorStatusCode = null,
                        serviceStatus = serviceStatus,
                    )
                    updateWidgetsInlineIfAllowed()
                    false
                }
            }
        }
    }

    /**
     * Parks automatic polling for an account whose credentials expired and posts at most one
     * re-login notification. The account stays enabled so its card, manual refresh, and
     * credential editor remain usable.
     */
    private suspend fun notifyAuthFailureOnce(account: ConfiguredAccount, nowMs: Long) {
        val shouldNotify = gateStore.recordAuthFailure(account.id, nowMs)
        if (!shouldNotify) return
        val providerName = ProviderId.fromId(account.providerId)?.displayName ?: account.providerId
        runCatching {
            notificationHelper.postAuthRequiredNotification(account.id, providerName, account.label)
        }
    }

    /** Wi-Fi-only option: automatic refreshes and startup update checks wait for an unmetered network. */
    private fun shouldSkipAutomaticNetwork(settings: AppSettings = _settings.value): Boolean {
        // Skip the ConnectivityManager query entirely when the option is off (the common case).
        if (!settings.wifiOnlyRefresh) return false
        return BackgroundRefreshPolicy.shouldSkipForNetwork(
            wifiOnlyRefresh = true,
            isUnmetered = NetworkStatus.isUnmetered(context),
        )
    }

    private suspend fun refreshProviderStatus(providerId: String): ProviderServiceStatus? {
        val fetched = runCatchingCancellable { statusClient.fetchStatus(providerId) }.getOrNull()
        if (fetched != null) {
            stateMutex.updateStateMap(_serviceStatuses) { current ->
                current + (providerId to fetched)
            }
            return fetched
        }
        return _serviceStatuses.value[providerId]
    }

    private suspend fun applyProbeResult(
        account: ConfiguredAccount,
        result: com.opentokenusage.android.data.network.clients.ProbeResult,
        nowMs: Long,
        serviceStatus: ProviderServiceStatus? = _serviceStatuses.value[account.providerId],
    ): ProviderSnapshot {
        notificationHelper.cancelAuthRequiredNotification(account.id)
        val provider = ProviderId.fromId(account.providerId)
        val snap = ProviderSnapshot(
            accountId = account.id,
            providerId = account.providerId,
            displayName = provider?.displayName ?: account.providerId,
            accountLabel = account.label,
            plan = result.plan,
            lines = result.lines,
            fetchedAtMs = nowMs,
            errorMessage = null,
            errorIsAuth = false,
            errorStatusCode = null,
            isStale = false,
            serviceStatus = serviceStatus,
        )

        var previous: ProviderSnapshot? = null
        stateMutex.updateStateMap(
            flow = _snapshots,
            persist = { stores.saveSnapshots(it) },
        ) { currentMap ->
            previous = currentMap[account.id]
            currentMap + (account.id to snap)
        }

        val historyEntries = result.lines.filterIsInstance<MetricLine.Progress>().map { p ->
            UsageHistoryEntry(
                timestampMs = nowMs,
                lineLabel = p.label,
                usedPercent = p.usedFraction * 100.0,
            )
        }
        if (historyEntries.isNotEmpty()) {
            stateMutex.withLock {
                stores.appendHistory(account.id, historyEntries)
                val loadedHistory = stores.loadHistory()
                _history.update { loadedHistory }
            }
        }

        alertStateMutex.withLock {
            val currentAlerts = stores.loadAlertState()
            val updatedDedupe = notificationHelper.evaluateAndNotify(
                previous = previous,
                current = snap,
                settings = _settings.value,
                dedupeMap = currentAlerts.lastAlertKeys,
                nowMs = nowMs,
            )
            if (updatedDedupe != currentAlerts.lastAlertKeys) {
                stores.saveAlertState(AlertDedupeState(updatedDedupe))
            }
        }
        return snap
    }

    private suspend fun markErrorStale(
        account: ConfiguredAccount,
        errorMsg: String,
        nowMs: Long,
        errorIsAuth: Boolean = false,
        errorStatusCode: Int? = null,
        serviceStatus: ProviderServiceStatus? = _serviceStatuses.value[account.providerId],
    ) {
        stateMutex.updateStateMap(
            flow = _snapshots,
            persist = { stores.saveSnapshots(it) },
        ) { currentMap ->
            val existing = currentMap[account.id]
            val provider = ProviderId.fromId(account.providerId)
            val effectiveStatus = serviceStatus ?: existing?.serviceStatus
            val updated = existing?.copy(
                errorMessage = errorMsg,
                errorIsAuth = errorIsAuth,
                errorStatusCode = errorStatusCode,
                isStale = existing.lines.isNotEmpty(),
                serviceStatus = effectiveStatus,
            ) ?: ProviderSnapshot(
                accountId = account.id,
                providerId = account.providerId,
                displayName = provider?.displayName ?: account.providerId,
                accountLabel = account.label,
                lines = emptyList(),
                fetchedAtMs = nowMs,
                errorMessage = errorMsg,
                errorIsAuth = errorIsAuth,
                errorStatusCode = errorStatusCode,
                isStale = false,
                serviceStatus = effectiveStatus,
            )
            currentMap + (account.id to updated)
        }
    }

    private suspend fun maybeRefreshFxRates() {
        val currency = _settings.value.displayCurrency
        if (currency == "USD" || _settings.value.manualUsdRate != null) return
        val cache = stores.loadFxCache()
        val now = System.currentTimeMillis()
        if (cache.rates.isNotEmpty() && now - cache.updatedAtMs < 12L * 3600_000L) return

        val resp = runCatchingCancellable {
            ProviderHttpSupport.get(httpClient, "https://open.er-api.com/v6/latest/USD", strings = strings)
        }.getOrNull() ?: return
        if (resp.statusCode !in 200..299) return
        val ratesObj = ProviderHttpSupport.tryParseObject(resp.bodyText)?.objOrNull("rates") ?: return
        val parsed = mutableMapOf<String, Double>()
        for (key in ratesObj.keys) {
            ratesObj.doubleOrNull(key)?.takeIf { it > 0.0 }?.let { parsed[key] = it }
        }
        if (parsed.isNotEmpty()) {
            stateMutex.withLock {
                _fxRates.update { parsed }
                stores.saveFxCache(FxRateCache(parsed, now))
            }
        }
    }

    /** Returns enabled accounts in their configured display order. */
    fun orderedDisplaySnapshots(): List<ProviderSnapshot> {
        val accountsList = _accounts.value.sortedBy { it.sortOrder }.filter { it.enabled }
        val snapMap = _snapshots.value
        val statusMap = _serviceStatuses.value
        return accountsList.map { account ->
            val provider = ProviderId.fromId(account.providerId)
            val liveStatus = statusMap[account.providerId]
            val existing = snapMap[account.id]
            if (existing != null) {
                if (liveStatus != null && liveStatus != existing.serviceStatus) {
                    existing.copy(serviceStatus = liveStatus)
                } else {
                    existing
                }
            } else {
                ProviderSnapshot(
                    accountId = account.id,
                    providerId = account.providerId,
                    displayName = provider?.displayName ?: account.providerId,
                    accountLabel = account.label,
                    fetchedAtMs = 0L,
                    serviceStatus = liveStatus,
                )
            }
        }
    }

    fun refreshAsync(isManual: Boolean) {
        scope.launch { refreshAll(isManual = isManual) }
    }

    suspend fun updateWidgets() {
        val appContext = context.applicationContext
        val widgetManager = GlanceAppWidgetManager(appContext)
        runCatchingCancellable {
            if (widgetManager.getGlanceIds(UsageOverviewWidget::class.java).isNotEmpty()) {
                UsageOverviewWidget().updateAll(appContext)
            }
        }
        runCatchingCancellable {
            if (widgetManager.getGlanceIds(UsageSingleWidget::class.java).isNotEmpty()) {
                UsageSingleWidget().updateAll(appContext)
            }
        }
        runCatchingCancellable {
            if (widgetManager.getGlanceIds(UsageStatusStripWidget::class.java).isNotEmpty()) {
                UsageStatusStripWidget().updateAll(appContext)
            }
        }
        runCatchingCancellable {
            if (widgetManager.getGlanceIds(UsageMiniWidget::class.java).isNotEmpty()) {
                UsageMiniWidget().updateAll(appContext)
            }
        }
        runCatching {
            notificationHelper.updatePersistentNotification(orderedDisplaySnapshots(), _settings.value)
        }
        UsageQuickSettingsTileService.requestListeningState(context)
    }

    private suspend fun updateWidgetsInlineIfAllowed() {
        if (widgetUpdates.shouldUpdateInline()) updateWidgets()
    }
}

/**
 * Serializes a read-modify-write of [flow] together with its disk persistence so concurrent
 * refresh coroutines cannot overwrite each other's entries. Callers sharing a flow must use
 * the same [Mutex].
 */
internal suspend fun <K, V> Mutex.updateStateMap(
    flow: MutableStateFlow<Map<K, V>>,
    persist: suspend (Map<K, V>) -> Unit = {},
    transform: (Map<K, V>) -> Map<K, V>,
): Map<K, V> = withLock {
    flow.update(transform)
    val updated = flow.value
    persist(updated)
    updated
}

/** Provider ids retired from the app that must be purged from saved accounts/snapshots. */
internal val LEGACY_DESKTOP_PROVIDER_IDS = setOf("desktop-sync", "jetbrains-ai-assistant")

/**
 * True when a stored providerId still maps to a supported [ProviderId] and is not one of the
 * retired legacy ids. Unknown ids (for example a provider removed in a later version) are
 * dropped at startup so stale accounts cannot crash the UI or refresh loop.
 */
internal fun isSupportedStoredProviderId(providerId: String): Boolean =
    providerId !in LEGACY_DESKTOP_PROVIDER_IDS && ProviderId.fromId(providerId) != null

/** Splits saved accounts into (kept, removed) so unsupported providers can be purged at startup. */
internal fun partitionSupportedStoredAccounts(
    accounts: List<ConfiguredAccount>,
): Pair<List<ConfiguredAccount>, List<ConfiguredAccount>> =
    accounts.partition { isSupportedStoredProviderId(it.providerId) }

/** Keeps only snapshots backed by a supported provider, dropping legacy `sync_` ids as well. */
internal fun filterSupportedStoredSnapshots(
    snapshots: Map<String, ProviderSnapshot>,
): Map<String, ProviderSnapshot> = snapshots.filter { (id, snapshot) ->
    !id.startsWith("sync_") && isSupportedStoredProviderId(snapshot.providerId)
}

internal suspend fun executeProbeWithSecretPersistence(
    probe: suspend () -> com.opentokenusage.android.data.network.clients.ProbeResult,
    persistSecret: suspend (AccountSecret) -> Unit,
): com.opentokenusage.android.data.network.clients.ProbeResult = try {
    val result = probe()
    result.updatedSecret?.let { persistSecret(it) }
    result
} catch (e: ProviderProbeException) {
    e.updatedSecret?.let { persistSecret(it) }
    throw e
}

/**
 * Persists a merged credential sync import as one unit. Existing secrets are snapshotted first
 * so any failure while writing secrets or accounts rolls back new entries (delete), restores
 * overwritten secrets, and restores both the in-memory and persisted account list.
 */
internal suspend fun persistCredentialSyncImport(
    previousAccounts: List<ConfiguredAccount>,
    mergedAccounts: List<ConfiguredAccount>,
    secretsToSave: Map<String, AccountSecret>,
    readSecret: suspend (String) -> AccountSecret?,
    saveSecret: suspend (String, AccountSecret) -> Unit,
    deleteSecret: suspend (String) -> Unit,
    saveAccounts: suspend (List<ConfiguredAccount>) -> Unit,
    setAccountsInMemory: (List<ConfiguredAccount>) -> Unit,
): Result<Unit> {
    val previousSecrets = secretsToSave.keys.associateWith { readSecret(it) }
    return try {
        for ((accountId, secret) in secretsToSave) {
            saveSecret(accountId, secret)
        }
        setAccountsInMemory(mergedAccounts)
        saveAccounts(mergedAccounts)
        Result.success(Unit)
    } catch (e: CancellationException) {
        rollbackCredentialSyncImport(
            previousAccounts = previousAccounts,
            previousSecrets = previousSecrets,
            saveSecret = saveSecret,
            deleteSecret = deleteSecret,
            saveAccounts = saveAccounts,
            setAccountsInMemory = setAccountsInMemory,
        )
        throw e
    } catch (e: Exception) {
        rollbackCredentialSyncImport(
            previousAccounts = previousAccounts,
            previousSecrets = previousSecrets,
            saveSecret = saveSecret,
            deleteSecret = deleteSecret,
            saveAccounts = saveAccounts,
            setAccountsInMemory = setAccountsInMemory,
        )
        Result.failure(e)
    }
}

private suspend fun rollbackCredentialSyncImport(
    previousAccounts: List<ConfiguredAccount>,
    previousSecrets: Map<String, AccountSecret?>,
    saveSecret: suspend (String, AccountSecret) -> Unit,
    deleteSecret: suspend (String) -> Unit,
    saveAccounts: suspend (List<ConfiguredAccount>) -> Unit,
    setAccountsInMemory: (List<ConfiguredAccount>) -> Unit,
) {
    withContext(NonCancellable) {
        for ((accountId, previousSecret) in previousSecrets) {
            runCatching {
                if (previousSecret == null) {
                    deleteSecret(accountId)
                } else {
                    saveSecret(accountId, previousSecret)
                }
            }
        }
        runCatching { setAccountsInMemory(previousAccounts) }
        runCatching { saveAccounts(previousAccounts) }
    }
}
