package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.HttpResponseData
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.arrOrNull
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
import java.util.Locale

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

internal fun formatCurrency(symbol: String, amount: Double): String =
    String.format(Locale.US, "%s%.2f", symbol, amount)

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
