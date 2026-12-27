package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.arrOrNull
import com.opentokenusage.android.data.network.boolOrNull
import com.opentokenusage.android.data.network.doubleOrNull
import com.opentokenusage.android.data.network.longOrNull
import com.opentokenusage.android.data.network.objOrNull
import com.opentokenusage.android.data.network.runCatchingCancellable
import com.opentokenusage.android.data.network.strOrNull
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

private const val THIRTY_DAYS_MS = 30L * 24L * 3600_000L
private const val EPOCH_SECONDS_THRESHOLD = 1_000_000_000_000L
private const val DEEPGRAM_MAX_PROJECTS = 5
private val DEEPGRAM_PROJECT_ID_REGEX = Regex("^[A-Za-z0-9_-]+$")
private const val SPEECHMATICS_DEFAULT_BASE_URL = "https://eu1.asr.api.speechmatics.com"
private const val SPEECHMATICS_ROOT_HOST = "asr.api.speechmatics.com"

private fun formatUsd(amount: Double): String = String.format(Locale.US, "$%.2f", amount)

private fun utcMonthBounds(nowMs: Long): Pair<String, String>? {
    val date = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate()
    if (date.dayOfMonth == 1) return null
    return date.withDayOfMonth(1).toString() to date.minusDays(1).toString()
}

private fun utcMonthTimeWindow(nowMs: Long): Pair<String, String> {
    val date = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate()
    val start = date.withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant().toString()
    val end = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toString()
    return start to end
}

internal fun resolveSpeechmaticsBaseUrl(
    customHost: String,
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
): String {
    val trimmed = customHost.trim()
    if (trimmed.isEmpty()) return SPEECHMATICS_DEFAULT_BASE_URL
    if (trimmed.startsWith("http://", ignoreCase = true)) {
        throw ProviderProbeException(strings.get(R.string.client_error_host_not_allowed_format, trimmed))
    }
    val candidate = if (trimmed.startsWith("https://", ignoreCase = true)) trimmed else "https://$trimmed"
    val parsed = candidate.toHttpUrlOrNull()
        ?: throw ProviderProbeException(strings.get(R.string.client_error_host_not_allowed_format, trimmed))
    val host = parsed.host.lowercase(Locale.ROOT).trimEnd('.')
    val hostAllowed = host == SPEECHMATICS_ROOT_HOST || host.endsWith(".$SPEECHMATICS_ROOT_HOST")
    val hasExtraComponents = parsed.username.isNotEmpty() ||
        parsed.password.isNotEmpty() ||
        parsed.encodedQuery != null ||
        parsed.encodedFragment != null ||
        (parsed.encodedPath.isNotEmpty() && parsed.encodedPath != "/") ||
        parsed.port != 443
    if (parsed.scheme != "https" || !hostAllowed || hasExtraComponents) {
        throw ProviderProbeException(strings.get(R.string.client_error_host_not_allowed_format, trimmed))
    }
    return "https://$host"
}

class SonioxClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "Soniox", strings)
        val base = overrides.resolve("soniox", "https://api.soniox.com")
        val headers = mapOf("Authorization" to "Bearer $key", "Accept" to "application/json")

        val balResp = ProviderHttpSupport.get(http, "$base/v1/organization/balance", headers, strings = strings)
        if (balResp.statusCode == 429) {
            checkHttpErrors(balResp.statusCode, "Soniox", balResp.firstHeader("Retry-After"), strings)
        }

        if ((balResp.statusCode == 401 || balResp.statusCode == 403) && !key.startsWith("snx_org_")) {
            return probeProjectUsageSummary(base, headers, nowMs)
        }

        checkHttpErrors(balResp.statusCode, "Soniox", balResp.firstHeader("Retry-After"), strings)
        val root = ProviderHttpSupport.tryParseObject(balResp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_soniox_parse))
        val available = root.doubleOrNull("available_balance_usd")
            ?: throw ProviderProbeException(strings.get(R.string.client_error_soniox_parse))

        val lines = mutableListOf<MetricLine>(
            MetricLine.Text(
                label = strings.get(R.string.client_label_balance),
                value = formatUsd(available),
            ),
        )
        root.doubleOrNull("used_balance_usd")?.let { used ->
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_used),
                value = formatUsd(used),
                scope = "detail",
            )
        }
        root.doubleOrNull("free_balance_usd")?.let { free ->
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_granted_credits),
                value = formatUsd(free),
                scope = "detail",
            )
        }
        if (root.boolOrNull("balance_exhausted") == true) {
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_status),
                value = strings.get(R.string.client_value_insufficient_balance),
                scope = "detail",
            )
        }

        val monthlyResp = runCatchingCancellable {
            ProviderHttpSupport.get(http, "$base/v1/organization/usage/monthly", headers, strings = strings)
        }.getOrNull()
        if (monthlyResp != null && monthlyResp.statusCode in 200..299) {
            val monthly = ProviderHttpSupport.tryParseObject(monthlyResp.bodyText)
            val totalCost = monthly?.doubleOrNull("usage_usd") ?: monthly?.doubleOrNull("total_cost_usd")
            val budget = monthly?.doubleOrNull("budget_usd") ?: monthly?.doubleOrNull("monthly_budget_usd")
            if (totalCost != null && budget != null && budget > 0.0) {
                lines += MetricLine.Progress(
                    label = strings.get(R.string.client_label_monthly_plan_30d),
                    used = totalCost.coerceAtLeast(0.0),
                    limit = budget,
                    format = MetricFormat.Dollars,
                    periodDurationMs = THIRTY_DAYS_MS,
                    scope = "detail",
                    period = "monthly",
                )
            } else if (totalCost != null) {
                lines += MetricLine.Text(
                    label = strings.get(R.string.client_label_usage_this_month),
                    value = formatUsd(totalCost),
                    scope = "detail",
                )
            }
        }

        return ProbeResult(plan = "Organization", lines = lines)
    }

    private suspend fun probeProjectUsageSummary(
        base: String,
        headers: Map<String, String>,
        nowMs: Long,
    ): ProbeResult {
        val (startTime, endTime) = utcMonthTimeWindow(nowMs)
        val resp = ProviderHttpSupport.get(
            http,
            "$base/v1/usage/summary?start_time=$startTime&end_time=$endTime",
            headers,
            strings = strings,
        )
        checkHttpErrors(resp.statusCode, "Soniox", resp.firstHeader("Retry-After"), strings)
        val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_soniox_parse))
        val totalCost = parseUsageSummaryCostUsd(root)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_soniox_parse))

        return ProbeResult(
            plan = "Project",
            lines = listOf(
                MetricLine.Text(
                    label = strings.get(R.string.client_label_usage_this_month),
                    value = formatUsd(totalCost),
                ),
            ),
        )
    }

    private fun parseUsageSummaryCostUsd(root: JsonObject): Double? {
        root.objOrNull("total")?.let { total ->
            total.doubleOrNull("total_cost_usd")?.let { return it }
            val api = total.doubleOrNull("total_api_cost_usd")
            val playground = total.doubleOrNull("total_playground_cost_usd")
            if (api != null || playground != null) {
                return (api ?: 0.0) + (playground ?: 0.0)
            }
        }
        val directApi = root.doubleOrNull("api_cost_usd")
        val directPlayground = root.doubleOrNull("playground_cost_usd")
        if (directApi != null || directPlayground != null) {
            return (directApi ?: 0.0) + (directPlayground ?: 0.0)
        }
        val items = root.arrOrNull("summary")
            ?: root.arrOrNull("items")
            ?: root.arrOrNull("data")
            ?: root.arrOrNull("daily")
            ?: return null
        var sum = 0.0
        var sawCost = false
        for (el in items) {
            val obj = el as? JsonObject ?: continue
            val api = obj.doubleOrNull("api_cost_usd")
            val playground = obj.doubleOrNull("playground_cost_usd")
            if (api != null || playground != null) {
                sum += (api ?: 0.0) + (playground ?: 0.0)
                sawCost = true
            }
        }
        return if (sawCost || items.isEmpty()) sum else null
    }
}

class ElevenLabsClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "ElevenLabs", strings)
        val base = overrides.resolve("elevenlabs", "https://api.elevenlabs.io")
        val resp = ProviderHttpSupport.get(
            http,
            "$base/v1/user/subscription",
            mapOf("xi-api-key" to key, "Accept" to "application/json"),
            strings = strings,
        )
        checkHttpErrors(resp.statusCode, "ElevenLabs", resp.firstHeader("Retry-After"), strings)
        val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_elevenlabs_parse))

        val count = root.doubleOrNull("character_count")
        val limit = root.doubleOrNull("character_limit")
        if (count == null || limit == null || limit <= 0.0) {
            throw ProviderProbeException(strings.get(R.string.client_error_elevenlabs_parse))
        }
        val nextResetRaw = root.longOrNull("next_character_count_reset_unix")
        val resetsAtMs = nextResetRaw
            ?.takeIf { it > 0L }
            ?.let { if (it < EPOCH_SECONDS_THRESHOLD) it * 1000L else it }
        val plan = root.strOrNull("tier")?.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
        }

        return ProbeResult(
            plan = plan,
            lines = listOf(
                MetricLine.Progress(
                    label = strings.get(R.string.client_label_monthly_plan_30d),
                    used = count.coerceAtLeast(0.0),
                    limit = limit,
                    format = MetricFormat.Count(),
                    resetsAtMs = resetsAtMs,
                    periodDurationMs = THIRTY_DAYS_MS,
                    primaryOrder = 1,
                    period = "monthly",
                ),
            ),
        )
    }
}

class DeepgramClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "Deepgram", strings)
        val base = overrides.resolve("deepgram", "https://api.deepgram.com")
        val headers = mapOf("Authorization" to "Token $key", "Accept" to "application/json")

        val projectsResp = ProviderHttpSupport.get(http, "$base/v1/projects", headers, strings = strings)
        checkHttpErrors(projectsResp.statusCode, "Deepgram", projectsResp.firstHeader("Retry-After"), strings)
        val projectsRoot = ProviderHttpSupport.tryParseObject(projectsResp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_deepgram_parse))
        val rawProjects = projectsRoot.arrOrNull("projects")
            ?: throw ProviderProbeException(strings.get(R.string.client_error_deepgram_parse))
        if (rawProjects.isEmpty()) {
            throw ProviderProbeException(strings.get(R.string.client_error_deepgram_no_project), isAuthError = false)
        }

        val projectIds = rawProjects.mapNotNull { el ->
            val id = (el as? JsonObject)?.strOrNull("project_id") ?: return@mapNotNull null
            if (!DEEPGRAM_PROJECT_ID_REGEX.matches(id)) {
                throw ProviderProbeException(strings.get(R.string.client_error_deepgram_parse))
            }
            id
        }.distinct().take(DEEPGRAM_MAX_PROJECTS)
        if (projectIds.isEmpty()) {
            throw ProviderProbeException(strings.get(R.string.client_error_deepgram_no_project), isAuthError = false)
        }

        val totalsByUnit = linkedMapOf<String, Double>()
        for (projectId in projectIds) {
            val balResp = ProviderHttpSupport.get(
                http,
                "$base/v1/projects/$projectId/balances",
                headers,
                strings = strings,
            )
            checkHttpErrors(balResp.statusCode, "Deepgram", balResp.firstHeader("Retry-After"), strings)
            val balRoot = ProviderHttpSupport.tryParseObject(balResp.bodyText)
                ?: throw ProviderProbeException(strings.get(R.string.client_error_deepgram_parse))
            val balances = balRoot.arrOrNull("balances")
                ?: throw ProviderProbeException(strings.get(R.string.client_error_deepgram_parse))
            for (el in balances) {
                val obj = el as? JsonObject ?: continue
                val amount = obj.doubleOrNull("amount") ?: continue
                val units = (obj.strOrNull("units") ?: "USD").uppercase(Locale.ROOT)
                totalsByUnit[units] = (totalsByUnit[units] ?: 0.0) + amount
            }
        }

        val lines = if (totalsByUnit.isEmpty()) {
            listOf(
                MetricLine.Text(
                    label = strings.get(R.string.client_label_balance),
                    value = "$0.00",
                ),
            )
        } else {
            totalsByUnit.entries
                .sortedBy { if (it.key == "USD") 0 else 1 }
                .map { (unit, total) ->
                    if (unit == "USD") {
                        MetricLine.Text(
                            label = strings.get(R.string.client_label_balance),
                            value = formatUsd(total),
                        )
                    } else {
                        MetricLine.Text(
                            label = strings.get(R.string.client_label_balance_currency_format, unit),
                            value = String.format(Locale.US, "%.2f %s", total, unit),
                        )
                    }
                }
        }

        return ProbeResult(lines = lines)
    }
}

class SpeechmaticsClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "Speechmatics", strings)
        val base = overrides.resolve("speechmatics", resolveSpeechmaticsBaseUrl(account.customHost, strings))
        val bounds = utcMonthBounds(nowMs)
        val (since, until) = bounds ?: run {
            val yesterday = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate().minusDays(1).toString()
            yesterday to yesterday
        }
        val resp = ProviderHttpSupport.get(
            http,
            "$base/v2/usage?since=$since&until=$until",
            mapOf("Authorization" to "Bearer $key", "Accept" to "application/json"),
            strings = strings,
        )
        checkHttpErrors(resp.statusCode, "Speechmatics", resp.firstHeader("Retry-After"), strings)
        if (bounds == null) {
            return ProbeResult(
                lines = listOf(
                    MetricLine.Text(
                        label = strings.get(R.string.client_label_usage_this_month),
                        value = "0.00h",
                    ),
                    MetricLine.Text(
                        label = strings.get(R.string.client_label_speechmatics_jobs),
                        value = "0",
                        scope = "detail",
                    ),
                ),
            )
        }
        val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_speechmatics_parse))

        val summary = root.arrOrNull("summary")
        val details = root.arrOrNull("details")
        val rows = when {
            !summary.isNullOrEmpty() -> summary
            !details.isNullOrEmpty() -> details
            summary != null || details != null -> emptyList()
            else -> throw ProviderProbeException(strings.get(R.string.client_error_speechmatics_parse))
        }

        var totalDurationHrs = 0.0
        var totalJobs = 0L
        for (el in rows) {
            val obj = el as? JsonObject ?: continue
            totalDurationHrs += obj.doubleOrNull("duration_hrs") ?: 0.0
            totalJobs += obj.longOrNull("count") ?: 0L
        }

        return ProbeResult(
            lines = listOf(
                MetricLine.Text(
                    label = strings.get(R.string.client_label_usage_this_month),
                    value = String.format(Locale.US, "%.2fh", totalDurationHrs),
                ),
                MetricLine.Text(
                    label = strings.get(R.string.client_label_speechmatics_jobs),
                    value = "$totalJobs",
                    scope = "detail",
                ),
            ),
        )
    }
}
