package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.HttpResponseData
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.arrOrNull
import com.opentokenusage.android.data.network.boolOrNull
import com.opentokenusage.android.data.network.doubleOrNull
import com.opentokenusage.android.data.network.objOrNull
import com.opentokenusage.android.data.network.strOrNull
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

private const val MAX_COST_REPORT_PAGES = 5
private const val DAY_MS = 24L * 3600_000L
private const val MINUTE_MS = 60_000L

private val NON_CHAT_MODEL_TOKENS = listOf(
    "distil-whisper",
    "whisper",
    "tts",
    "guard",
    "embed",
    "orpheus",
    "playai",
    "moderation",
    "rerank",
)

private val DURATION_TOKEN_REGEX = Regex("""(\d+(?:\.\d+)?)(ms|h|m|s)""", RegexOption.IGNORE_CASE)

private fun formatCurrency(symbol: String, amount: Double): String =
    String.format(Locale.US, "%s%.2f", symbol, amount)

private fun utcMonthStart(nowMs: Long) =
    Instant.ofEpochMilli(nowMs)
        .atZone(ZoneOffset.UTC)
        .toLocalDate()
        .withDayOfMonth(1)
        .atStartOfDay(ZoneOffset.UTC)

/**
 * Parses Go-style duration strings returned in rate-limit reset headers
 * (e.g. "2m59.56s", "1h2m3s", "7.66s", "500ms") as well as plain numeric seconds.
 * Returns total milliseconds when > 0, otherwise null.
 */
internal fun parseRateLimitResetDurationMs(raw: String?): Long? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null

    trimmed.toDoubleOrNull()?.let { seconds ->
        if (!seconds.isFinite() || seconds <= 0.0) return null
        val ms = seconds * 1000.0
        return if (ms.isFinite() && ms > 0.0) ms.toLong().takeIf { it > 0L } else null
    }

    val compact = trimmed.replace(Regex("""\s+"""), "")
    val matches = DURATION_TOKEN_REGEX.findAll(compact).toList()
    if (matches.isEmpty()) return null
    val covered = matches.joinToString(separator = "") { it.value }
    if (covered.length != compact.length) return null

    var totalMs = 0.0
    for (match in matches) {
        val value = match.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        val unit = match.groupValues[2].lowercase(Locale.ROOT)
        totalMs += when (unit) {
            "ms" -> value
            "s" -> value * 1000.0
            "m" -> value * 60_000.0
            "h" -> value * 3_600_000.0
            else -> return null
        }
    }
    if (!totalMs.isFinite() || totalMs <= 0.0) return null
    return totalMs.toLong().takeIf { it > 0L }
}

private fun HttpResponseData.doubleHeader(name: String): Double? =
    firstHeader(name)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }

private fun selectPreferredChatModel(
    modelIds: List<String>,
    preferredModels: List<String>,
): String? {
    if (modelIds.isEmpty()) return null
    for (preferred in preferredModels) {
        modelIds.firstOrNull { it.equals(preferred, ignoreCase = true) }?.let { return it }
    }
    return modelIds.firstOrNull { id ->
        val lower = id.lowercase(Locale.ROOT)
        NON_CHAT_MODEL_TOKENS.none { token -> token in lower }
    } ?: modelIds.firstOrNull()
}

/**
 * Reusable client for OpenAI-compatible providers that expose usage limits exclusively via
 * `x-ratelimit-*` HTTP response headers on chat completion requests.
 */
open class OpenAiRateLimitHeaderClient(
    private val providerId: String,
    private val displayName: String,
    private val defaultBaseUrl: String,
    private val preferredModels: List<String>,
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val key = requireApiKey(secret, displayName, strings)
        val base = overrides.resolve(providerId, defaultBaseUrl)
        val headers = mapOf(
            "Authorization" to "Bearer $key",
            "Accept" to "application/json",
        )

        val modelsResp = ProviderHttpSupport.get(http, "$base/models", headers, strings = strings)
        checkHttpErrors(modelsResp.statusCode, displayName, modelsResp.firstHeader("Retry-After"), strings)
        val modelsRoot = ProviderHttpSupport.tryParseObject(modelsResp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_models_parse_format, displayName))
        val modelIds = modelsRoot.arrOrNull("data")
            ?.mapNotNull { el -> (el as? JsonObject)?.strOrNull("id") }
            .orEmpty()
        val selectedModel = selectPreferredChatModel(modelIds, preferredModels)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_models_parse_format, displayName))

        val payload = buildJsonObject {
            put("model", selectedModel)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", ".")
                        },
                    )
                },
            )
            put("max_tokens", 1)
        }.toString()

        val resp = ProviderHttpSupport.postJson(
            http,
            "$base/chat/completions",
            payload,
            headers,
            strings = strings,
        )
        checkHttpErrors(resp.statusCode, displayName, resp.firstHeader("Retry-After"), strings)

        val lines = mutableListOf<MetricLine>()

        val reqLimit = resp.doubleHeader("x-ratelimit-limit-requests")
        val reqRemaining = resp.doubleHeader("x-ratelimit-remaining-requests")
        if (reqLimit != null && reqLimit > 0.0 && reqRemaining != null && reqRemaining >= 0.0) {
            val resetMs = parseRateLimitResetDurationMs(resp.firstHeader("x-ratelimit-reset-requests"))
            lines += MetricLine.Progress(
                label = "RPD",
                used = (reqLimit - reqRemaining).coerceIn(0.0, reqLimit),
                limit = reqLimit,
                format = MetricFormat.Count("req"),
                resetsAtMs = resetMs?.let { nowMs + it },
                periodDurationMs = DAY_MS,
                primaryOrder = 1,
                period = "daily",
                scope = "overview",
            )
        }

        val tokLimit = resp.doubleHeader("x-ratelimit-limit-tokens")
        val tokRemaining = resp.doubleHeader("x-ratelimit-remaining-tokens")
        if (tokLimit != null && tokLimit > 0.0 && tokRemaining != null && tokRemaining >= 0.0) {
            val resetMs = parseRateLimitResetDurationMs(resp.firstHeader("x-ratelimit-reset-tokens"))
            lines += MetricLine.Progress(
                label = "TPM",
                used = (tokLimit - tokRemaining).coerceIn(0.0, tokLimit),
                limit = tokLimit,
                format = MetricFormat.Count("tok"),
                resetsAtMs = resetMs?.let { nowMs + it },
                periodDurationMs = MINUTE_MS,
                primaryOrder = 2,
                scope = "detail",
            )
        }

        if (lines.isEmpty()) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_rate_limit_headers_missing_format, displayName),
            )
        }
        return ProbeResult(plan = selectedModel, lines = lines)
    }
}

class GroqClient(
    http: OkHttpClient,
    overrides: ProviderEndpointOverrides,
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : OpenAiRateLimitHeaderClient(
    providerId = "groq",
    displayName = "Groq",
    defaultBaseUrl = "https://api.groq.com/openai/v1",
    preferredModels = listOf("llama-3.1-8b-instant", "llama-3.3-70b-versatile", "gemma2-9b-it"),
    http = http,
    overrides = overrides,
    strings = strings,
)

class SambaNovaClient(
    http: OkHttpClient,
    overrides: ProviderEndpointOverrides,
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : OpenAiRateLimitHeaderClient(
    providerId = "sambanova",
    displayName = "SambaNova",
    defaultBaseUrl = "https://api.sambanova.ai/v1",
    preferredModels = listOf("Meta-Llama-3.1-8B-Instruct", "Llama-3.3-70B-Instruct"),
    http = http,
    overrides = overrides,
    strings = strings,
)

class SiliconFlowClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    private data class Endpoint(
        val baseUrl: String,
        val currencySymbol: String,
        val regionLabel: String,
    )

    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val key = requireApiKey(secret, "SiliconFlow", strings)
        val headers = mapOf(
            "Authorization" to "Bearer $key",
            "Accept" to "application/json",
        )
        val endpoints = if (overrides.baseUrls.containsKey("siliconflow")) {
            listOf(
                Endpoint(
                    baseUrl = overrides.resolve("siliconflow", "https://api.siliconflow.com"),
                    currencySymbol = "$",
                    regionLabel = "Global",
                ),
            )
        } else {
            listOf(
                Endpoint(
                    baseUrl = overrides.resolve("siliconflow-global", "https://api.siliconflow.com"),
                    currencySymbol = "$",
                    regionLabel = "Global",
                ),
                Endpoint(
                    baseUrl = overrides.resolve("siliconflow-cn", "https://api.siliconflow.cn"),
                    currencySymbol = "¥",
                    regionLabel = "CN",
                ),
            )
        }

        for ((index, endpoint) in endpoints.withIndex()) {
            val resp = ProviderHttpSupport.get(http, "${endpoint.baseUrl}/v1/user/info", headers, strings = strings)
            if (resp.statusCode == 401 && index < endpoints.lastIndex) {
                continue
            }
            checkHttpErrors(resp.statusCode, "SiliconFlow", resp.firstHeader("Retry-After"), strings)
            val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
                ?: throw ProviderProbeException(strings.get(R.string.client_error_siliconflow_parse))
            val data = root.objOrNull("data") ?: root
            val totalBalance = data.doubleOrNull("totalBalance")
                ?: throw ProviderProbeException(strings.get(R.string.client_error_siliconflow_parse))

            val lines = mutableListOf<MetricLine>(
                MetricLine.Text(
                    label = strings.get(R.string.client_label_balance),
                    value = formatCurrency(endpoint.currencySymbol, totalBalance),
                    scope = "overview",
                ),
            )
            data.doubleOrNull("chargeBalance")?.let { chargeBalance ->
                lines += MetricLine.Text(
                    label = strings.get(R.string.client_label_topped_up_balance),
                    value = formatCurrency(endpoint.currencySymbol, chargeBalance),
                    scope = "detail",
                )
            }
            data.doubleOrNull("balance")?.let { grantedBalance ->
                lines += MetricLine.Text(
                    label = strings.get(R.string.client_label_granted_credits),
                    value = formatCurrency(endpoint.currencySymbol, grantedBalance),
                    scope = "detail",
                )
            }
            data.strOrNull("status")?.let { status ->
                lines += MetricLine.Text(
                    label = strings.get(R.string.client_label_status),
                    value = status,
                    scope = "detail",
                )
            }
            return ProbeResult(plan = endpoint.regionLabel, lines = lines)
        }

        throw ProviderProbeException(
            strings.get(R.string.client_error_auth_http_format, "SiliconFlow", 401),
            isAuthError = true,
            statusCode = 401,
        )
    }
}

class OpenAiApiClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val key = requireApiKey(secret, "OpenAI API", strings)
        val base = overrides.resolve("openai-api", "https://api.openai.com")
        val headers = mapOf(
            "Authorization" to "Bearer $key",
            "Accept" to "application/json",
        )
        val startTimeSec = utcMonthStart(nowMs).toEpochSecond()

        var totalUsd = 0.0
        var nextPage: String? = null
        repeat(MAX_COST_REPORT_PAGES) {
            val pageQuery = nextPage?.let {
                "&page=${URLEncoder.encode(it, StandardCharsets.UTF_8.name())}"
            }.orEmpty()
            val url = "$base/v1/organization/costs?start_time=$startTimeSec&limit=31$pageQuery"
            val resp = ProviderHttpSupport.get(http, url, headers, strings = strings)
            checkHttpErrors(resp.statusCode, "OpenAI API", resp.firstHeader("Retry-After"), strings)
            val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
                ?: throw ProviderProbeException(strings.get(R.string.client_error_openai_api_parse))
            val buckets = root.arrOrNull("data")
                ?: throw ProviderProbeException(strings.get(R.string.client_error_openai_api_parse))

            for (bucket in buckets) {
                val results = (bucket as? JsonObject)?.arrOrNull("results") ?: continue
                for (result in results) {
                    val value = (result as? JsonObject)?.objOrNull("amount")?.doubleOrNull("value") ?: continue
                    totalUsd += value
                }
            }

            val hasMore = root.boolOrNull("has_more") == true
            val cursor = root.strOrNull("next_page")
            if (!hasMore || cursor == null) {
                return ProbeResult(
                    plan = "API",
                    lines = listOf(
                        MetricLine.Text(
                            label = strings.get(R.string.client_label_usage_this_month),
                            value = formatCurrency("$", totalUsd),
                        ),
                    ),
                )
            }
            nextPage = cursor
        }

        return ProbeResult(
            plan = "API",
            lines = listOf(
                MetricLine.Text(
                    label = strings.get(R.string.client_label_usage_this_month),
                    value = formatCurrency("$", totalUsd),
                ),
            ),
        )
    }
}

class AnthropicApiClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val key = requireApiKey(secret, "Anthropic API", strings)
        val base = overrides.resolve("anthropic-api", "https://api.anthropic.com")
        val headers = mapOf(
            "x-api-key" to key,
            "anthropic-version" to "2023-06-01",
            "Accept" to "application/json",
        )
        val startingAt = utcMonthStart(nowMs).toInstant().toString()

        var totalCents = 0.0
        var nextPage: String? = null
        repeat(MAX_COST_REPORT_PAGES) {
            val pageQuery = nextPage?.let {
                "&page=${URLEncoder.encode(it, StandardCharsets.UTF_8.name())}"
            }.orEmpty()
            val url = "$base/v1/organizations/cost_report?starting_at=$startingAt&limit=31$pageQuery"
            val resp = ProviderHttpSupport.get(http, url, headers, strings = strings)
            checkHttpErrors(resp.statusCode, "Anthropic API", resp.firstHeader("Retry-After"), strings)
            val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
                ?: throw ProviderProbeException(strings.get(R.string.client_error_anthropic_api_parse))
            val buckets = root.arrOrNull("data")
                ?: throw ProviderProbeException(strings.get(R.string.client_error_anthropic_api_parse))

            for (bucket in buckets) {
                val results = (bucket as? JsonObject)?.arrOrNull("results") ?: continue
                for (result in results) {
                    val amountCents = (result as? JsonObject)?.doubleOrNull("amount") ?: continue
                    totalCents += amountCents
                }
            }

            val hasMore = root.boolOrNull("has_more") == true
            val cursor = root.strOrNull("next_page")
            if (!hasMore || cursor == null) {
                return ProbeResult(
                    plan = "API",
                    lines = listOf(
                        MetricLine.Text(
                            label = strings.get(R.string.client_label_usage_this_month),
                            value = formatCurrency("$", totalCents / 100.0),
                        ),
                    ),
                )
            }
            nextPage = cursor
        }

        return ProbeResult(
            plan = "API",
            lines = listOf(
                MetricLine.Text(
                    label = strings.get(R.string.client_label_usage_this_month),
                    value = formatCurrency("$", totalCents / 100.0),
                ),
            ),
        )
    }
}
