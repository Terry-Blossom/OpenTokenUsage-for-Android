package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.data.network.HttpResponseData
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.util.Locale

/** Removes an optional leading `Cookie:` header prefix (case-insensitive) and trims the input. */
internal fun stripCookieHeaderPrefix(raw: String): String {
    val trimmed = raw.trim()
    return if (trimmed.startsWith("Cookie:", ignoreCase = true)) {
        trimmed.substring(7).trim()
    } else {
        trimmed
    }
}

/**
 * Extracts the value of the exact `SAPISID` cookie from a pasted cookie header string.
 * Similar names such as `SAPISID1PHASH` or `__Secure-3PAPISID` are not matched.
 */
internal fun extractSapisid(cookie: String): String? {
    for (part in stripCookieHeaderPrefix(cookie).split(';')) {
        val piece = part.trim()
        val eq = piece.indexOf('=')
        if (eq <= 0) continue
        val name = piece.substring(0, eq).trim()
        if (name != "SAPISID") continue
        val value = piece.substring(eq + 1).trim()
        if (value.isNotEmpty()) return value
    }
    return null
}

/** Builds Google's `SAPISIDHASH <ts>_<sha1hex>` Authorization header value for AI Studio. */
internal fun buildSapisidHash(sapisid: String, nowMs: Long): String {
    val ts = nowMs / 1000L
    val digest = MessageDigest.getInstance("SHA-1")
        .digest("$ts $sapisid https://aistudio.google.com".toByteArray(Charsets.UTF_8))
    val hex = buildString {
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            append("0123456789abcdef"[value ushr 4])
            append("0123456789abcdef"[value and 0x0F])
        }
    }
    return "SAPISIDHASH ${ts}_$hex"
}

internal fun formatGeminiCreditMoney(currency: String, amount: Double): String {
    val code = currency.trim().uppercase(Locale.ROOT)
    return when (code) {
        "JPY" -> String.format(Locale.US, "\uFFE5%.2f", amount)
        "USD" -> String.format(Locale.US, "\$%.2f", amount)
        else -> String.format(Locale.US, "%s %.2f", code, amount)
    }
}

class GeminiApiClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
) : ProviderClient {
    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val rawCookie = secret.sessionCookie.trim()
        if (rawCookie.isEmpty()) {
            throw ProviderProbeException(
                "Gemini API（AI Studio）の Cookie が未設定です",
                isAuthError = true,
            )
        }
        val cookie = stripCookieHeaderPrefix(rawCookie)
        val sapisid = extractSapisid(cookie)
            ?: throw ProviderProbeException(
                "Cookie に SAPISID が含まれていません。AI Studio の cookie ヘッダーをそのまま貼り付けてください",
                isAuthError = true,
            )

        val base = overrides.resolve("gemini-api", DEFAULT_BASE_URL).trimEnd('/') + "/"
        val headers = mapOf(
            "Authorization" to buildSapisidHash(sapisid, nowMs),
            "X-Goog-Api-Key" to AI_STUDIO_API_KEY,
            "X-Goog-AuthUser" to "0",
            "X-User-Agent" to "grpc-web-javascript/0.1",
            "Cookie" to cookie,
        )

        // 1) Resolve the first billing account shown on the AI Studio billing page.
        val billingResp = ProviderHttpSupport.postJson(
            client = http,
            url = "${base}ListBillingAccounts",
            bodyJson = "[]",
            headers = headers,
            contentType = CONTENT_TYPE_PROTOBUF,
        )
        checkHttpStatus(billingResp)
        val billingRoot = parseJsonStructure(billingResp.bodyText)
            ?: throw cookieExpiredError()
        val billingAccount = extractFirstBillingAccount(billingRoot)
            ?: throw ProviderProbeException("AI Studio の請求先アカウントが見つかりません")

        // 2) Fetch credits for that billing account and sum the available money ([4]) per currency.
        val creditsBody = buildJsonArray { add(JsonPrimitive(billingAccount)) }.toString()
        val creditsResp = ProviderHttpSupport.postJson(
            client = http,
            url = "${base}BatchGetCredits",
            bodyJson = creditsBody,
            headers = headers,
            contentType = CONTENT_TYPE_PROTOBUF,
        )
        checkHttpStatus(creditsResp)
        val creditsRoot = parseJsonStructure(creditsResp.bodyText)
            ?: throw cookieExpiredError()
        val creditRecords = ((creditsRoot as? JsonArray)?.getOrNull(0) as? JsonArray)
            ?: throw ProviderProbeException("Gemini API（AI Studio）のレスポンス解析に失敗")

        val credits = mutableListOf<GeminiCredit>()
        for (recordElement in creditRecords) {
            val record = recordElement as? JsonArray ?: continue
            val money = parseGeminiMoney(record.getOrNull(4)) ?: continue
            val namePrimitive = record.getOrNull(0) as? JsonPrimitive
            val displayName = namePrimitive
                ?.takeIf { it.isString }
                ?.contentOrNull
                ?.trim()
                .orEmpty()
            credits += GeminiCredit(displayName = displayName, currency = money.first, available = money.second)
        }

        val totals = linkedMapOf<String, Double>()
        for (credit in credits) {
            totals[credit.currency] = (totals[credit.currency] ?: 0.0) + credit.available
        }

        val lines = mutableListOf<MetricLine>()
        if (totals.isEmpty()) {
            lines += MetricLine.Text(
                label = "残高",
                value = formatGeminiCreditMoney("JPY", 0.0),
                subtitle = "AI Studio 利用可能クレジット",
                scope = "overview",
            )
        } else {
            val singleCurrency = totals.size == 1
            for ((currency, total) in totals) {
                lines += MetricLine.Text(
                    label = if (singleCurrency) "残高" else "残高 ($currency)",
                    value = formatGeminiCreditMoney(currency, total),
                    subtitle = "AI Studio 利用可能クレジット",
                    scope = "overview",
                )
            }
        }
        for (credit in credits) {
            lines += MetricLine.Text(
                label = credit.displayName.ifBlank { "クレジット" },
                value = formatGeminiCreditMoney(credit.currency, credit.available),
                scope = "detail",
            )
        }
        return ProbeResult(plan = "AI Studio", lines = lines)
    }

    private fun checkHttpStatus(resp: HttpResponseData) {
        val code = resp.statusCode
        if (code in 200..299) return
        if (code == 401 || code == 403 || (code == 400 && resp.bodyText.contains("Request unsafe"))) {
            throw cookieExpiredError(code)
        }
        if (code == 429) {
            throw ProviderProbeException(
                message = "Gemini API（AI Studio）がレート制限中 (HTTP 429)",
                isAuthError = false,
                retryAfterMs = ProviderHttpSupport.parseRetryAfterMs(resp.firstHeader("Retry-After")),
                statusCode = 429,
            )
        }
        throw ProviderProbeException(
            "Gemini API（AI Studio）の取得に失敗 (HTTP $code)",
            statusCode = code,
        )
    }

    private fun cookieExpiredError(statusCode: Int? = null): ProviderProbeException {
        val httpSuffix = if (statusCode != null) " (HTTP $statusCode)" else ""
        return ProviderProbeException(
            "Gemini API（AI Studio）の Cookie が期限切れ、または無効です$httpSuffix。AI Studio にログインし直して Cookie を再設定してください",
            isAuthError = true,
            statusCode = statusCode,
        )
    }

    private data class GeminiCredit(
        val displayName: String,
        val currency: String,
        val available: Double,
    )

    private companion object {
        const val DEFAULT_BASE_URL =
            "https://alkalimakersuite-pa.clients6.google.com/\$rpc/google.internal.alkali.applications.makersuite.v1.MakerSuiteService/"
        const val AI_STUDIO_API_KEY = "AIzaSyDdP816MREB3SkjZO04QXbjsigfcI0GWOs"
        const val CONTENT_TYPE_PROTOBUF = "application/json+protobuf"
    }
}

/**
 * Parses a 2xx body as a JSON container. HTML login pages and other non-JSON payloads
 * (which lenient JSON parsing may turn into a scalar primitive) are returned as null so
 * callers can surface an expired-cookie auth error.
 */
private fun parseJsonStructure(bodyText: String): JsonElement? {
    val trimmed = bodyText.trim()
    if (trimmed.isEmpty()) return null
    val element = runCatching { ProviderHttpSupport.json.parseToJsonElement(trimmed) }.getOrNull() ?: return null
    return when (element) {
        is JsonArray, is JsonObject -> element
        else -> null
    }
}

private fun extractFirstBillingAccount(root: JsonElement): String? {
    val accounts = (root as? JsonArray)?.getOrNull(0) as? JsonArray ?: return null
    val firstRecord = accounts.firstOrNull() as? JsonArray ?: return null
    val namePrimitive = firstRecord.getOrNull(0) as? JsonPrimitive ?: return null
    if (!namePrimitive.isString) return null
    return namePrimitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}

/** Parses a Money array like `["JPY","980","241992000"]` into (currency, units + nanos / 1e9). */
private fun parseGeminiMoney(element: JsonElement?): Pair<String, Double>? {
    val arr = element as? JsonArray ?: return null
    val currencyPrimitive = arr.getOrNull(0) as? JsonPrimitive ?: return null
    if (!currencyPrimitive.isString) return null
    val currency = currencyPrimitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val units = parseJsonNumber(arr.getOrNull(1)) ?: return null
    val nanos = if (arr.size > 2) parseJsonNumber(arr.getOrNull(2)) ?: return null else 0.0
    if (units < 0.0 || nanos < 0.0) return null
    val value = units + nanos / 1_000_000_000.0
    if (!value.isFinite() || value < 0.0) return null
    return currency.uppercase(Locale.ROOT) to value
}

private fun parseJsonNumber(element: JsonElement?): Double? {
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    val value = primitive.doubleOrNull ?: primitive.contentOrNull?.trim()?.toDoubleOrNull() ?: return null
    return value.takeIf { it.isFinite() }
}
