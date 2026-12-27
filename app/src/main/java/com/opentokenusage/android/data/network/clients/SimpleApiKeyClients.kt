package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.HttpResponseData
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull as primitiveDoubleOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.max
import kotlin.math.round

internal fun requireApiKey(
    secret: AccountSecret,
    name: String,
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
): String {
    val raw = secret.apiKey.ifBlank { secret.accessToken }.trim()
    val stripped = raw.replaceFirst(Regex("""^Bearer\s+""", RegexOption.IGNORE_CASE), "").trim()
    return stripped.takeIf { it.isNotEmpty() }
        ?: throw ProviderProbeException(
            strings.get(R.string.client_api_key_missing_format, name),
            isAuthError = true,
        )
}

internal fun checkHttpErrors(
    status: Int,
    providerName: String,
    retryAfterHeader: String? = null,
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) {
    if (status == 401 || status == 403) {
        throw ProviderProbeException(
            strings.get(R.string.client_error_auth_http_format, providerName, status),
            isAuthError = true,
            statusCode = status,
        )
    }
    if (status == 429) {
        throw ProviderProbeException(
            message = strings.get(R.string.client_error_rate_limited_format, providerName),
            isAuthError = false,
            retryAfterMs = ProviderHttpSupport.parseRetryAfterMs(retryAfterHeader),
            statusCode = 429,
        )
    }
    if (status !in 200..299) {
        throw ProviderProbeException(
            strings.get(R.string.client_error_fetch_http_format, providerName, status),
            statusCode = status,
        )
    }
}

class OpenRouterClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "OpenRouter", strings)
        val base = overrides.resolve("openrouter", "https://openrouter.ai")
        val headers = mapOf("Authorization" to "Bearer $key", "Accept" to "application/json")

        val keyResp = ProviderHttpSupport.get(http, "$base/api/v1/key", headers, strings = strings)
        checkHttpErrors(keyResp.statusCode, "OpenRouter", keyResp.firstHeader("Retry-After"), strings)
        val keyObj = ProviderHttpSupport.tryParseObject(keyResp.bodyText)?.objOrNull("data")
            ?: throw ProviderProbeException(strings.get(R.string.client_error_openrouter_parse))

        val lines = mutableListOf<MetricLine>()
        val limit = keyObj.doubleOrNull("limit")
        val limitRemaining = keyObj.doubleOrNull("limit_remaining")
        val limitReset = keyObj.strOrNull("limit_reset")?.lowercase(Locale.ROOT)
        val (resetsAtMs, periodMs) = openRouterResetWindow(limitReset, nowMs)

        if (limit != null && limit > 0.0 && limitRemaining != null) {
            lines += MetricLine.Progress(
                label = strings.get(R.string.client_label_openrouter_limit),
                used = max(0.0, limit - limitRemaining),
                limit = limit,
                format = MetricFormat.Dollars,
                resetsAtMs = resetsAtMs,
                periodDurationMs = periodMs,
                primaryOrder = 1,
                period = when (limitReset) {
                    "weekly" -> "weekly"
                    "monthly" -> "monthly"
                    else -> null
                },
            )
        }

        val creditsResp = runCatchingCancellable {
            ProviderHttpSupport.get(http, "$base/api/v1/credits", headers, strings = strings)
        }.getOrNull()
        val creditsObj = if (creditsResp != null && creditsResp.statusCode in 200..299) {
            ProviderHttpSupport.tryParseObject(creditsResp.bodyText)?.objOrNull("data")
        } else {
            null
        }

        val totalCredits = creditsObj?.doubleOrNull("total_credits")
        val totalUsage = creditsObj?.doubleOrNull("total_usage")
        if (totalCredits != null && totalCredits > 0.0 && totalUsage != null) {
            lines += MetricLine.Progress(
                label = strings.get(R.string.client_label_credit_balance),
                used = max(0.0, totalUsage),
                limit = totalCredits,
                format = MetricFormat.Dollars,
                primaryOrder = if (lines.isEmpty()) 1 else 2,
            )
        }

        keyObj.doubleOrNull("usage_daily")?.let { daily ->
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_usage_today),
                value = String.format(Locale.US, "$%.3f", daily),
                scope = if (lines.isEmpty()) "overview" else "detail",
            )
        }
        keyObj.doubleOrNull("usage_monthly")?.let { monthly ->
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_usage_this_month),
                value = String.format(Locale.US, "$%.2f", monthly),
                scope = "detail",
            )
        }

        val tier = if (keyObj.boolOrNull("is_free_tier") == true) "Free" else "Paid"
        if (lines.isEmpty()) {
            lines += MetricLine.Text(label = strings.get(R.string.client_label_status), value = strings.get(R.string.client_value_available_no_limit))
        }
        return ProbeResult(plan = tier, lines = lines)
    }

    private fun openRouterResetWindow(limitReset: String?, nowMs: Long): Pair<Long?, Long?> {
        val utcNow = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC)
        return when (limitReset) {
            "daily" -> {
                val next = utcNow.toLocalDate().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                next to 24L * 3600_000L
            }
            "weekly" -> {
                val nextMon = utcNow.toLocalDate().with(TemporalAdjusters.next(DayOfWeek.MONDAY))
                    .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                nextMon to 7L * 24L * 3600_000L
            }
            "monthly" -> {
                val nextFirst = utcNow.toLocalDate().withDayOfMonth(1).plusMonths(1)
                    .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                nextFirst to 30L * 24L * 3600_000L
            }
            else -> null to null
        }
    }
}

class DeepSeekClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "DeepSeek", strings)
        val base = overrides.resolve("deepseek", "https://api.deepseek.com")
        val resp = ProviderHttpSupport.get(
            http,
            "$base/user/balance",
            mapOf("Authorization" to "Bearer $key", "Accept" to "application/json"),
            strings = strings,
        )
        checkHttpErrors(resp.statusCode, "DeepSeek", resp.firstHeader("Retry-After"), strings)
        val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_deepseek_parse))

        val isAvailable = root.boolOrNull("is_available") ?: false
        val infos = root.arrOrNull("balance_infos") ?: JsonArray(emptyList())
        val firstInfo = infos.firstOrNull() as? JsonObject
        val currency = firstInfo?.strOrNull("currency") ?: "USD"
        val total = firstInfo?.doubleOrNull("total_balance") ?: 0.0
        val granted = firstInfo?.doubleOrNull("granted_balance")
        val toppedUp = firstInfo?.doubleOrNull("topped_up_balance")
        val sym = when (currency.uppercase(Locale.ROOT)) {
            "CNY" -> "¥"
            "USD" -> "$"
            else -> "$currency "
        }

        val lines = mutableListOf<MetricLine>(
            MetricLine.Text(
                label = strings.get(R.string.client_label_balance_currency_format, currency),
                value = String.format(Locale.US, "%s%.2f", sym, total),
                subtitle = if (isAvailable) strings.get(R.string.client_value_available) else strings.get(R.string.client_value_insufficient_balance),
                scope = "overview",
            ),
            MetricLine.Badge(
                label = strings.get(R.string.client_label_status),
                text = if (isAvailable) strings.get(R.string.client_value_active) else strings.get(R.string.client_value_suspended),
                colorHex = if (isAvailable) "#22C55E" else "#EF4444",
                scope = "overview",
            ),
        )
        if (toppedUp != null) {
            lines += MetricLine.Text(strings.get(R.string.client_label_topped_up_balance), String.format(Locale.US, "%s%.2f", sym, toppedUp), scope = "detail")
        }
        if (granted != null && granted > 0.0) {
            lines += MetricLine.Text(strings.get(R.string.client_label_granted_credits), String.format(Locale.US, "%s%.2f", sym, granted), scope = "detail")
        }
        return ProbeResult(plan = currency, lines = lines)
    }
}

class ZaiClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "Z.ai", strings)
        val base = overrides.resolve("zai", "https://api.z.ai")
        val headers = mapOf("Authorization" to "Bearer $key", "Accept" to "application/json")

        val subResp = runCatchingCancellable {
            ProviderHttpSupport.get(http, "$base/api/biz/subscription/list", headers, strings = strings)
        }.getOrNull()
        val planName = if (subResp != null && subResp.statusCode in 200..299) {
            val arr = ProviderHttpSupport.tryParseObject(subResp.bodyText)?.arrOrNull("data")
            (arr?.firstOrNull() as? JsonObject)?.strOrNull("productName")
        } else {
            null
        }

        val quotaResp = ProviderHttpSupport.get(http, "$base/api/monitor/usage/quota/limit", headers, strings = strings)
        checkHttpErrors(quotaResp.statusCode, "Z.ai", quotaResp.firstHeader("Retry-After"), strings)
        val root = ProviderHttpSupport.tryParseObject(quotaResp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_zai_parse))

        if (root.boolOrNull("success") == false) {
            val msg = root.strOrNull("msg") ?: strings.get(R.string.client_error_zai_quota)
            throw ProviderProbeException(msg)
        }
        val dataObj = root.objOrNull("data") ?: root
        val limits = dataObj.arrOrNull("limits") ?: throw ProviderProbeException(strings.get(R.string.client_error_zai_quota_missing))

        val lines = mutableListOf<MetricLine>()
        for (item in limits) {
            val obj = item as? JsonObject ?: continue
            val type = obj.strOrNull("type") ?: continue
            val unit = obj.longOrNull("unit")
            val pct = obj.doubleOrNull("percentage")
            val resetMs = ProviderHttpSupport.parseDateMs(obj["nextResetTime"])
            when {
                type == "TOKENS_LIMIT" || type == "CREDIT_LIMIT" -> {
                    if (unit == 3L && pct != null) {
                        lines += MetricLine.Progress(
                            label = "Session (5h)",
                            used = pct.coerceIn(0.0, 100.0),
                            limit = 100.0,
                            format = MetricFormat.Percent,
                            resetsAtMs = resetMs,
                            periodDurationMs = 5L * 3600_000L,
                            primaryOrder = 1,
                        )
                    } else if (unit == 6L && pct != null) {
                        lines += MetricLine.Progress(
                            label = "Weekly (7d)",
                            used = pct.coerceIn(0.0, 100.0),
                            limit = 100.0,
                            format = MetricFormat.Percent,
                            resetsAtMs = resetMs,
                            periodDurationMs = 7L * 24L * 3600_000L,
                            primaryOrder = 2,
                            period = "weekly",
                        )
                    }
                }
                type == "TIME_LIMIT" -> {
                    val used = obj.doubleOrNull("currentValue") ?: continue
                    val limit = obj.doubleOrNull("usage") ?: continue
                    if (limit > 0.0) {
                        lines += MetricLine.Progress(
                            label = strings.get(R.string.client_label_web_search),
                            used = used.coerceAtLeast(0.0),
                            limit = limit,
                            format = MetricFormat.Count(strings.get(R.string.client_unit_times)),
                            resetsAtMs = resetMs,
                            scope = "overview",
                        )
                    }
                }
            }
        }
        if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_no_valid_quota))
        return ProbeResult(plan = planName, lines = lines)
    }
}

class MiniMaxClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "MiniMax", strings)
        val url = overrides.resolve("minimax", account.region.baseUrl)
        val resp = ProviderHttpSupport.get(
            http,
            url,
            mapOf(
                "Authorization" to "Bearer $key",
                "Content-Type" to "application/json",
                "Accept" to "application/json",
            ),
            strings = strings,
        )
        checkHttpErrors(resp.statusCode, "MiniMax", resp.firstHeader("Retry-After"), strings)
        val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_minimax_parse))

        val data = root.objOrNull("data") ?: root
        val baseResp = data.objOrNull("base_resp") ?: root.objOrNull("base_resp")
        val statusCode = baseResp?.longOrNull("status_code")
        if (statusCode != null && statusCode != 0L) {
            val msg = baseResp.strOrNull("status_msg") ?: strings.get(R.string.client_error_status_code_format, statusCode ?: 0L)
            val isAuth = statusCode == 1004L || msg.contains("login", ignoreCase = true) || msg.contains("cookie", ignoreCase = true)
            throw ProviderProbeException(strings.get(R.string.client_error_minimax_format, msg), isAuthError = isAuth)
        }

        val remainsArr = data.arrOrNull("model_remains") ?: root.arrOrNull("model_remains")
        val firstModel = remainsArr?.firstOrNull() as? JsonObject ?: data
        val isCn = account.region == com.opentokenusage.android.domain.model.MiniMaxRegion.CN
        val divisor = if (isCn) 15.0 else 1.0

        val totalRaw = firstModel.doubleOrNull("current_interval_total_count")
        val remainingRaw = firstModel.doubleOrNull("current_interval_usage_count")
        val remainingPct = firstModel.doubleOrNull("current_interval_remaining_percent")
        val endTimeMs = ProviderHttpSupport.parseDateMs(firstModel["end_time"])
        val startTimeMs = ProviderHttpSupport.parseDateMs(firstModel["start_time"])
        val remainsMsRaw = firstModel.longOrNull("remains_time")
        val resetsAtMs = endTimeMs ?: remainsMsRaw?.let {
            nowMs + if (it < 100_000L) it * 1000L else it
        }
        val periodMs = if (startTimeMs != null && endTimeMs != null && endTimeMs > startTimeMs) {
            endTimeMs - startTimeMs
        } else {
            5L * 3600_000L
        }

        val lines = mutableListOf<MetricLine>()
        if (totalRaw != null && totalRaw > 0.0 && remainingRaw != null) {
            val limit = round(totalRaw / divisor)
            val remaining = (remainingRaw / divisor).coerceIn(0.0, limit)
            lines += MetricLine.Progress(
                label = "Session (5h)",
                used = max(0.0, limit - remaining),
                limit = limit,
                format = MetricFormat.Count(strings.get(R.string.client_unit_times)),
                resetsAtMs = resetsAtMs,
                periodDurationMs = periodMs,
                primaryOrder = 1,
            )
        } else if (remainingPct != null) {
            lines += MetricLine.Progress(
                label = "Session (5h)",
                used = (100.0 - remainingPct).coerceIn(0.0, 100.0),
                limit = 100.0,
                format = MetricFormat.Percent,
                resetsAtMs = resetsAtMs,
                periodDurationMs = periodMs,
                primaryOrder = 1,
            )
        }

        if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_minimax_empty))
        return ProbeResult(plan = if (isCn) "CN" else "Global", lines = lines)
    }
}

class SyntheticClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "Synthetic", strings)
        val base = overrides.resolve("synthetic", "https://api.synthetic.new")
        val resp = ProviderHttpSupport.get(
            http,
            "$base/v2/quotas",
            mapOf("Authorization" to "Bearer $key", "Accept" to "application/json"),
            strings = strings,
        )
        checkHttpErrors(resp.statusCode, "Synthetic", resp.firstHeader("Retry-After"), strings)
        val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_synthetic_parse))

        val lines = mutableListOf<MetricLine>()
        root.objOrNull("rollingFiveHourLimit")?.let { rolling ->
            val maxVal = rolling.doubleOrNull("max")
            val remVal = rolling.doubleOrNull("remaining")
            if (maxVal != null && maxVal > 0.0 && remVal != null) {
                lines += MetricLine.Progress(
                    label = strings.get(R.string.client_label_five_hour_window),
                    used = max(0.0, maxVal - remVal),
                    limit = maxVal,
                    format = MetricFormat.Count("req"),
                    resetsAtMs = ProviderHttpSupport.parseDateMs(rolling["nextTickAt"] ?: rolling["renewsAt"]),
                    periodDurationMs = 5L * 3600_000L,
                    primaryOrder = 1,
                )
            }
        }
        root.objOrNull("weeklyTokenLimit")?.let { weekly ->
            val remPct = weekly.doubleOrNull("percentRemaining")
            if (remPct != null) {
                lines += MetricLine.Progress(
                    label = strings.get(R.string.client_label_weekly_tokens),
                    used = (100.0 - remPct).coerceIn(0.0, 100.0),
                    limit = 100.0,
                    format = MetricFormat.Percent,
                    resetsAtMs = ProviderHttpSupport.parseDateMs(weekly["nextRegenAt"] ?: weekly["renewsAt"]),
                    periodDurationMs = 7L * 24L * 3600_000L,
                    primaryOrder = 2,
                    period = "weekly",
                )
            }
        }
        root.objOrNull("subscription")?.let { sub ->
            val requests = sub.doubleOrNull("requests")
            val limit = sub.doubleOrNull("limit")
            if (requests != null && limit != null && limit > 0.0) {
                lines += MetricLine.Progress(
                    label = strings.get(R.string.client_label_subscription_window),
                    used = requests,
                    limit = limit,
                    format = MetricFormat.Count("req"),
                    resetsAtMs = ProviderHttpSupport.parseDateMs(sub["renewsAt"]),
                    scope = if (lines.isEmpty()) "overview" else "detail",
                )
            }
        }
        root.objOrNull("search")?.objOrNull("hourly")?.let { search ->
            val requests = search.doubleOrNull("requests")
            val limit = search.doubleOrNull("limit")
            if (requests != null && limit != null && limit > 0.0) {
                lines += MetricLine.Progress(
                    label = strings.get(R.string.client_label_search_hourly),
                    used = requests,
                    limit = limit,
                    format = MetricFormat.Count(strings.get(R.string.client_unit_times)),
                    resetsAtMs = ProviderHttpSupport.parseDateMs(search["renewsAt"]),
                    periodDurationMs = 3600_000L,
                    scope = "detail",
                )
            }
        }

        if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_synthetic_quota_missing))
        return ProbeResult(lines = lines)
    }
}

class OpenCodeGoClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "OpenCode", strings)
        val base = overrides.resolve("opencode-go", "https://opencode.ai")
        val headers = mapOf("Authorization" to "Bearer $key", "Accept" to "application/json")
        val resp = ProviderHttpSupport.get(http, "$base/zen/go/v1/usage", headers, strings = strings)

        if (resp.statusCode in 200..299) {
            val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
                ?: throw ProviderProbeException(strings.get(R.string.client_error_opencode_parse))

            val usage = root.objOrNull("usage") ?: root
            val lines = mutableListOf<MetricLine>()

            fun addWindow(
                keyName: String,
                label: String,
                periodMs: Long,
                order: Int?,
                scope: String = "overview",
                period: String? = null,
            ) {
                val w = usage.objOrNull(keyName) ?: return
                val pct = w.doubleOrNull("percent") ?: return
                lines += MetricLine.Progress(
                    label = label,
                    used = pct.coerceIn(0.0, 100.0),
                    limit = 100.0,
                    format = MetricFormat.Percent,
                    resetsAtMs = ProviderHttpSupport.parseDateMs(w["resetsAt"]),
                    periodDurationMs = periodMs,
                    primaryOrder = order,
                    period = period,
                    scope = scope,
                )
            }

            addWindow("rolling", "Session", 5L * 3600_000L, 1)
            addWindow("weekly", "Weekly", 7L * 24L * 3600_000L, 2, period = "weekly")
            addWindow("monthly", "Monthly", 30L * 24L * 3600_000L, null, scope = "detail", period = "monthly")

            if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_opencode_quota_missing))
            return ProbeResult(plan = "Go", lines = lines)
        }

        // OpenCode Zen API keys are rejected by the Go usage endpoint (403/404); when the
        // account turns out to be a Zen key that exposes a balance, show it instead.
        if (resp.statusCode == 403 || resp.statusCode == 404) {
            val billingResp = runCatchingCancellable {
                ProviderHttpSupport.get(http, "$base/console/api/billing/status", headers, strings = strings)
            }.getOrNull()
            if (billingResp != null && billingResp.statusCode in 200..299) {
                val billingRoot = ProviderHttpSupport.tryParseObject(billingResp.bodyText)
                val microCents = billingRoot?.let { billing ->
                    parseOpenCodeBalanceMicroCents(billing["balanceMicroCents"])
                        ?: parseOpenCodeBalanceMicroCents(billing["availableMicroCents"])
                }
                if (microCents != null) {
                    val balanceUsd = microCents / 100_000_000.0
                    return ProbeResult(
                        plan = "Zen",
                        lines = listOf(
                            MetricLine.Text(
                                label = strings.get(R.string.client_label_balance),
                                value = String.format(Locale.US, "$%.2f", balanceUsd),
                            ),
                        ),
                    )
                }
            }
        }

        checkHttpErrors(resp.statusCode, "OpenCode", resp.firstHeader("Retry-After"), strings)
        throw ProviderProbeException(strings.get(R.string.client_error_fetch_http_format, "OpenCode", resp.statusCode), statusCode = resp.statusCode)
    }
}

internal fun parseOpenCodeBalanceMicroCents(value: JsonElement?): Double? {
    val prim = value as? JsonPrimitive ?: return null
    val num = prim.primitiveDoubleOrNull ?: prim.contentOrNull?.trim()?.toDoubleOrNull() ?: return null
    return num.takeIf { it.isFinite() }
}

internal val OPENKODO_DEFAULT_HOSTS = listOf("https://api.openkodo.ai", "https://api.openkodo.dev")

internal fun openKodoHosts(
    customHost: String,
    overrides: ProviderEndpointOverrides,
    defaultHosts: List<String> = OPENKODO_DEFAULT_HOSTS,
): List<String> {
    val trimmedCustom = customHost.trim()
    if (trimmedCustom.isNotEmpty()) {
        return listOf(overrides.resolve("openkodo", trimmedCustom).trimEnd('/'))
    }
    if (overrides.baseUrls.containsKey("openkodo")) {
        return listOf(overrides.resolve("openkodo", OPENKODO_DEFAULT_HOSTS.first()).trimEnd('/'))
    }
    return defaultHosts
}

class OpenKodoClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val defaultHosts: List<String> = OPENKODO_DEFAULT_HOSTS,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "OpenKodo", strings)
        val headers = mapOf("Authorization" to "Bearer $key", "Accept" to "application/json")
        val hosts = openKodoHosts(account.customHost, overrides, defaultHosts)

        // The .ai host is tried first; only a 404 or a connection failure falls back to .dev.
        var response: HttpResponseData? = null
        var connectionError: ProviderProbeException? = null
        for ((index, rawHost) in hosts.withIndex()) {
            val host = rawHost.trimEnd('/')
            val attempt = runCatchingCancellable {
                ProviderHttpSupport.get(http, "$host/api/plugin/usage", headers, strings = strings)
            }
            val got = attempt.getOrNull()
            if (got != null) {
                val isLastHost = index == hosts.lastIndex
                if (got.statusCode == 404 && !isLastHost) continue
                response = got
                break
            }
            val failure = attempt.exceptionOrNull()
            val probeError = failure as? ProviderProbeException
                ?: ProviderProbeException(strings.get(R.string.http_error_network_format, failure?.message ?: strings.get(R.string.http_error_cannot_connect)))
            connectionError = probeError
            if (index == hosts.lastIndex) throw probeError
        }
        val resp = response ?: throw (connectionError ?: ProviderProbeException(strings.get(R.string.client_error_openkodo_fetch)))

        checkHttpErrors(resp.statusCode, "OpenKodo", resp.firstHeader("Retry-After"), strings)
        val parsed = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_openkodo_parse))
        val root = parsed.objOrNull("data") ?: parsed
        val plan = root.strOrNull("plan") ?: root.strOrNull("plan_code")
        val lines = mutableListOf<MetricLine>()

        root.doubleOrNull("window_5h_used_pct")?.let { rawPct ->
            lines += MetricLine.Progress(
                label = strings.get(R.string.client_label_5h_5h),
                used = rawPct.coerceIn(0.0, 100.0),
                limit = 100.0,
                format = MetricFormat.Percent,
                resetsAtMs = ProviderHttpSupport.parseDateMs(root["window_5h_resets_at"]),
                periodDurationMs = 5L * 3600_000L,
                primaryOrder = 1,
            )
        }
        root.doubleOrNull("window_7d_used_pct")?.let { rawPct ->
            lines += MetricLine.Progress(
                label = strings.get(R.string.client_label_weekly_7d),
                used = rawPct.coerceIn(0.0, 100.0),
                limit = 100.0,
                format = MetricFormat.Percent,
                resetsAtMs = ProviderHttpSupport.parseDateMs(root["window_7d_resets_at"]),
                periodDurationMs = 7L * 24L * 3600_000L,
                primaryOrder = 2,
                period = "weekly",
            )
        }
        root.doubleOrNull("plan_used_pct")?.let { rawPct ->
            lines += MetricLine.Progress(
                label = strings.get(R.string.client_label_monthly_plan_30d),
                used = rawPct.coerceIn(0.0, 100.0),
                limit = 100.0,
                format = MetricFormat.Percent,
                periodDurationMs = 30L * 24L * 3600_000L,
                primaryOrder = null,
                scope = "detail",
                period = "monthly",
            )
        }

        if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_openkodo_quota_missing))
        return ProbeResult(plan = plan, lines = lines)
    }
}

class AmpClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "Amp", strings)
        val base = overrides.resolve("amp", "https://ampcode.com")
        val resp = ProviderHttpSupport.postJson(
            http,
            "$base/api/internal",
            """{"method":"userDisplayBalanceInfo","params":{}}""",
            mapOf("Authorization" to "Bearer $key", "Accept" to "application/json"),
            strings = strings,
        )
        checkHttpErrors(resp.statusCode, "Amp", resp.firstHeader("Retry-After"), strings)
        val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_amp_parse))

        val displayText = root.objOrNull("result")?.strOrNull("displayText")
            ?: throw ProviderProbeException(strings.get(R.string.client_error_amp_balance_missing))

        val lines = mutableListOf<MetricLine>()
        val remMatch = Regex("""\$([\d.]+)/\$([\d.]+)\s*remaining""", RegexOption.IGNORE_CASE).find(displayText)
        val rateMatch = Regex("""replenishes\s*\+\$([\d.]+)/hour""", RegexOption.IGNORE_CASE).find(displayText)
        val bonusMatch = Regex("""\+(\d+)%\s*bonus\s*for\s*(\d+)\s*more\s*days""", RegexOption.IGNORE_CASE).find(displayText)
        val indMatch = Regex("""Individual credits:\s*\$([\d.]+)\s*remaining""", RegexOption.IGNORE_CASE).find(displayText)

        if (remMatch != null) {
            val remaining = remMatch.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            val total = remMatch.groupValues[2].toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            val ratePerHour = rateMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.takeIf { it.isFinite() }
            val etaDeltaMs = if (ratePerHour != null && ratePerHour > 0.0 && total > remaining) {
                ((total - remaining) / ratePerHour) * 3600_000.0
            } else {
                null
            }
            val etaMs = etaDeltaMs?.takeIf { it.isFinite() }?.let { nowMs + it.toLong() }
            if (total > 0.0) {
                lines += MetricLine.Progress(
                    label = "Amp Free",
                    used = max(0.0, total - remaining),
                    limit = total,
                    format = MetricFormat.Dollars,
                    resetsAtMs = etaMs,
                    primaryOrder = 1,
                )
            }
        }
        if (indMatch != null) {
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_individual_credits),
                value = strings.get(R.string.client_value_amp_individual_remaining_format, indMatch.groupValues[1]),
                scope = if (lines.isEmpty()) "overview" else "detail",
            )
        }
        if (bonusMatch != null) {
            lines += MetricLine.Badge(
                label = strings.get(R.string.client_label_bonus),
                text = strings.get(R.string.client_value_percent_days_left_format, bonusMatch.groupValues[1], bonusMatch.groupValues[2]),
                scope = "detail",
            )
        }
        if (lines.isEmpty()) {
            lines += MetricLine.Text(label = strings.get(R.string.client_label_balance_info), value = displayText.lines().firstOrNull().orEmpty())
        }
        return ProbeResult(plan = if (indMatch != null) "Paid" else "Free", lines = lines)
    }
}

class DevinClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val key = requireApiKey(secret, "Devin", strings)
        val base = overrides.resolve(
            "devin",
            account.customHost.takeIf { it.startsWith("http") }
                ?: secret.apiServerUrl.takeIf { it.startsWith("http") }
                ?: "https://server.codeium.com",
        )
        val payload = buildJsonObject {
            put(
                "metadata",
                buildJsonObject {
                    put("apiKey", key)
                    put("ideName", "devin")
                    put("ideVersion", "1.95.4")
                    put("extensionName", "devin")
                    put("extensionVersion", "1.95.4")
                    put("locale", "en")
                },
            )
        }.toString()
        val resp = ProviderHttpSupport.postJson(
            http,
            "$base/exa.seat_management_pb.SeatManagementService/GetUserStatus",
            payload,
            mapOf("Connect-Protocol-Version" to "1", "Accept" to "application/json"),
            strings = strings,
        )
        checkHttpErrors(resp.statusCode, "Devin", resp.firstHeader("Retry-After"), strings)
        val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_devin_parse))

        val planStatus = root.objOrNull("planStatus") ?: root
        val planInfo = planStatus.objOrNull("planInfo")
        val planName = planInfo?.strOrNull("planName")

        val lines = mutableListOf<MetricLine>()
        planStatus.doubleOrNull("dailyQuotaRemainingPercent")?.let { remPct ->
            lines += MetricLine.Progress(
                label = "Daily",
                used = (100.0 - remPct).coerceIn(0.0, 100.0),
                limit = 100.0,
                format = MetricFormat.Percent,
                resetsAtMs = ProviderHttpSupport.parseDateMs(planStatus["dailyQuotaResetAtUnix"]),
                periodDurationMs = 24L * 3600_000L,
                primaryOrder = 1,
            )
        }
        planStatus.doubleOrNull("weeklyQuotaRemainingPercent")?.let { remPct ->
            lines += MetricLine.Progress(
                label = "Weekly",
                used = (100.0 - remPct).coerceIn(0.0, 100.0),
                limit = 100.0,
                format = MetricFormat.Percent,
                resetsAtMs = ProviderHttpSupport.parseDateMs(planStatus["weeklyQuotaResetAtUnix"]),
                periodDurationMs = 7L * 24L * 3600_000L,
                primaryOrder = 2,
                period = "weekly",
            )
        }
        planStatus.doubleOrNull("availablePromptCredits")?.takeIf { it.isFinite() }?.let { credits ->
            lines += MetricLine.Text(strings.get(R.string.client_label_prompt_credits), credits.toLong().toString(), scope = "detail")
        }
        if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_devin_quota_missing))
        return ProbeResult(plan = planName, lines = lines)
    }
}
