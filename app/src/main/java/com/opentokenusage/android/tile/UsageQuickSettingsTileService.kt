package com.opentokenusage.android.tile

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.opentokenusage.android.OpenTokenUsageApp
import com.opentokenusage.android.R
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.UsageDisplayMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal data class HighestPrimaryUsage(
    val snapshot: ProviderSnapshot,
    val primary: MetricLine.Progress,
)

internal data class QuickSettingsTilePresentation(
    val label: String,
    val subtitle: String,
    val active: Boolean,
)

/**
 * Locale-dependent templates for the quick settings tile. Production supplies them from
 * string resources; tests can pass explicit Japanese or English templates.
 */
internal data class QuickSettingsTileStrings(
    val refreshing: String,
    val leftSubtitleFormat: String,
    val usedSubtitleFormat: String,
    val notConnected: String,
    val tapToRefresh: String,
) {
    companion object {
        fun from(context: Context): QuickSettingsTileStrings = QuickSettingsTileStrings(
            refreshing = context.getString(R.string.qs_tile_refreshing),
            leftSubtitleFormat = context.getString(R.string.qs_tile_subtitle_left_format),
            usedSubtitleFormat = context.getString(R.string.qs_tile_subtitle_used_format),
            notConnected = context.getString(R.string.qs_tile_not_connected),
            tapToRefresh = context.getString(R.string.qs_tile_tap_to_refresh),
        )
    }
}

internal fun selectPrimaryUsageLine(snapshot: ProviderSnapshot): MetricLine.Progress? {
    val overviewPrimary = snapshot.overviewLines()
        .filterIsInstance<MetricLine.Progress>()
        .minByOrNull { it.primaryOrder ?: Int.MAX_VALUE }
    return overviewPrimary ?: snapshot.primaryProgressLines(maxCount = 1).firstOrNull()
}

internal fun selectHighestPrimaryUsage(snapshots: List<ProviderSnapshot>): HighestPrimaryUsage? =
    snapshots.mapNotNull { snapshot ->
        selectPrimaryUsageLine(snapshot)?.let { primary ->
            HighestPrimaryUsage(snapshot = snapshot, primary = primary)
        }
    }.maxByOrNull { it.primary.usedFraction }

internal fun buildQuickSettingsTilePresentation(
    snapshots: List<ProviderSnapshot>,
    displayMode: UsageDisplayMode,
    isRefreshing: Boolean,
    tileLabel: String,
    strings: QuickSettingsTileStrings,
    displayCurrency: String = "USD",
    manualUsdRate: Double? = null,
    cachedRates: Map<String, Double> = emptyMap(),
): QuickSettingsTilePresentation {
    if (isRefreshing) {
        return QuickSettingsTilePresentation(
            label = tileLabel,
            subtitle = strings.refreshing,
            active = true,
        )
    }
    val highest = selectHighestPrimaryUsage(snapshots)
    if (highest != null) {
        val formattedValue = UsageDisplayFormatter.formatCompactStatusValue(
            line = highest.primary,
            displayMode = displayMode,
            displayCurrency = displayCurrency,
            manualUsdRate = manualUsdRate,
            cachedRates = cachedRates,
        )
        val subtitle = when (displayMode) {
            UsageDisplayMode.LEFT -> String.format(Locale.ROOT, strings.leftSubtitleFormat, highest.snapshot.displayName, formattedValue)
            UsageDisplayMode.USED -> String.format(Locale.ROOT, strings.usedSubtitleFormat, highest.snapshot.displayName, formattedValue)
        }
        return QuickSettingsTilePresentation(
            label = tileLabel,
            subtitle = subtitle,
            active = true,
        )
    }
    val emptySubtitle = if (snapshots.isEmpty()) strings.notConnected else strings.tapToRefresh
    return QuickSettingsTilePresentation(
        label = tileLabel,
        subtitle = emptySubtitle,
        active = false,
    )
}

class UsageQuickSettingsTileService : TileService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var refreshJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        serviceScope.launch {
            updateTileFromRepository()
        }
    }

    override fun onClick() {
        super.onClick()
        if (refreshJob?.isActive == true) return
        val app = applicationContext as? OpenTokenUsageApp ?: return
        val tileLabel = getString(R.string.qs_tile_label)
        val tileStrings = QuickSettingsTileStrings.from(this)
        applyPresentation(
            buildQuickSettingsTilePresentation(
                snapshots = emptyList(),
                displayMode = app.container.repository.settings.value.displayMode,
                isRefreshing = true,
                tileLabel = tileLabel,
                strings = tileStrings,
            ),
        )
        refreshJob = serviceScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    app.container.repository.initialize()
                    app.container.repository.refreshAll(isManual = true)
                }
            } finally {
                updateTileFromRepository()
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun updateTileFromRepository() {
        val app = applicationContext as? OpenTokenUsageApp ?: return
        val repo = app.container.repository
        val (snapshots, settings, refreshing, fxRates) = withContext(Dispatchers.IO) {
            repo.initialize()
            val settings = repo.settings.value
            TileRepositoryState(
                snapshots = settings.pinnedSnapshots(repo.orderedDisplaySnapshots()),
                settings = settings,
                refreshing = repo.isRefreshing.value,
                fxRates = repo.fxRates.value,
            )
        }
        val presentation = buildQuickSettingsTilePresentation(
            snapshots = snapshots,
            displayMode = settings.displayMode,
            isRefreshing = refreshing,
            tileLabel = getString(R.string.qs_tile_label),
            strings = QuickSettingsTileStrings.from(this),
            displayCurrency = settings.displayCurrency,
            manualUsdRate = settings.manualUsdRate,
            cachedRates = fxRates,
        )
        applyPresentation(presentation)
    }

    private fun applyPresentation(presentation: QuickSettingsTilePresentation) {
        val tile = qsTile ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.label = presentation.label
            tile.subtitle = presentation.subtitle
        } else {
            tile.label = presentation.subtitle
        }
        tile.state = if (presentation.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.contentDescription = "${presentation.label} ${presentation.subtitle}"
        tile.updateTile()
    }

    companion object {
        fun requestListeningState(context: Context) {
            runCatching {
                val appContext = context.applicationContext
                TileService.requestListeningState(
                    appContext,
                    ComponentName(appContext, UsageQuickSettingsTileService::class.java),
                )
            }
        }
    }

    private data class TileRepositoryState(
        val snapshots: List<ProviderSnapshot>,
        val settings: com.opentokenusage.android.domain.model.AppSettings,
        val refreshing: Boolean,
        val fxRates: Map<String, Double>,
    )
}
