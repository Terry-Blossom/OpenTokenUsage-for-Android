package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.HttpResponseData
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.doubleOrNull
import com.opentokenusage.android.data.network.objOrNull
import com.opentokenusage.android.data.network.strOrNull
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.util.Locale
import kotlin.math.max

class CommandCodeClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {

    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val apiKey = secret.apiKey.ifBlank { secret.accessToken }.trim()
        val sessionCookie = secret.sessionCookie.trim()
        if (apiKey.isEmpty() && sessionCookie.isEmpty()) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_command_code_credentials_missing),
                isAuthError = true,
            )
        }

        val base = overrides.resolve("commandcode", DEFAULT_BASE_URL)
        val response = fetchCreditsResponse(base, apiKey, sessionCookie)
        val parsed = ProviderHttpSupport.tryParseObject(response.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_command_code_parse))
        val root = parsed.objOrNull("data") ?: parsed

        val lines = mutableListOf<MetricLine>()
        val windowLimits = root.objOrNull("windowLimits")
        parseWindowLimit(
            obj = windowLimits?.objOrNull("fiveHour"),
            label = strings.get(R.string.client_label_5h_5h),
            periodDurationMs = FIVE_HOURS_MS,
            primaryOrder = 1,
            period = null,
        )?.let(lines::add)

        parseWindowLimit(
            obj = windowLimits?.objOrNull("weekly"),
            label = strings.get(R.string.client_label_weekly_7d),
            periodDurationMs = SEVEN_DAYS_MS,
            primaryOrder = 2,
            period = "weekly",
        )?.let(lines::add)

        val credits = root.objOrNull("credits")
        credits?.doubleOrNull("premiumMonthlyCredits")?.let { value ->
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_premium_monthly_balance),
                value = String.format(Locale.US, "$%.2f", value),
                scope = "detail",
            )
        }
        credits?.doubleOrNull("openSourceMonthlyCredits")?.let { value ->
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_oss_monthly_balance),
                value = String.format(Locale.US, "$%.2f", value),
                scope = "detail",
            )
        }
        credits?.doubleOrNull("purchasedCredits")?.let { value ->
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_purchased_credits),
                value = String.format(Locale.US, "$%.2f", value),
                scope = "detail",
            )
        }

        if (lines.isEmpty()) {
            lines += MetricLine.Text(label = strings.get(R.string.client_label_status), value = strings.get(R.string.client_value_available))
        }

        val plan = root.strOrNull("plan")
            ?: root.strOrNull("tier")
            ?: root.objOrNull("subscription")?.strOrNull("plan")
            ?: "GOAT"

        return ProbeResult(plan = plan, lines = lines)
    }

    private suspend fun fetchCreditsResponse(
        base: String,
        apiKey: String,
        sessionCookie: String,
    ): HttpResponseData {
        if (apiKey.isNotEmpty()) {
            val alphaResp = ProviderHttpSupport.get(
                http,
                "$base/alpha/billing/credits",
                mapOf("Authorization" to "Bearer $apiKey", "Accept" to "application/json"),
                strings = strings,
            )
            if (alphaResp.statusCode in 200..299) {
                return alphaResp
            }
            if (alphaResp.statusCode == 429) {
                throwRateLimit(alphaResp)
            }
            if (alphaResp.statusCode !in setOf(401, 403, 404)) {
                throw ProviderProbeException(
                    strings.get(R.string.client_error_fetch_http_format, "Command Code", alphaResp.statusCode),
                    statusCode = alphaResp.statusCode,
                )
            }
        }

        val internalHeaders = buildMap {
            put("Accept", "application/json")
            if (sessionCookie.isNotEmpty()) {
                put("Cookie", sessionCookie)
            } else {
                put("Authorization", "Bearer $apiKey")
            }
        }
        val internalResp = ProviderHttpSupport.get(
            http,
            "$base/internal/billing/credits",
            internalHeaders,
            strings = strings,
        )
        checkHttpStatus(internalResp)
        return internalResp
    }

    private fun parseWindowLimit(
        obj: JsonObject?,
        label: String,
        periodDurationMs: Long,
        primaryOrder: Int,
        period: String?,
    ): MetricLine.Progress? {
        if (obj == null) return null
        val used = obj.doubleOrNull("used") ?: return null
        val cap = obj.doubleOrNull("cap") ?: return null
        if (cap <= 0.0) return null
        val resetAt = ProviderHttpSupport.parseDateMs(obj["resetAt"])
        return MetricLine.Progress(
            label = label,
            used = max(0.0, used),
            limit = cap,
            format = MetricFormat.Percent,
            resetsAtMs = resetAt,
            periodDurationMs = periodDurationMs,
            primaryOrder = primaryOrder,
            period = period,
        )
    }

    private fun checkHttpStatus(resp: HttpResponseData) {
        if (resp.statusCode == 401 || resp.statusCode == 403) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_auth_http_format, "Command Code", resp.statusCode),
                isAuthError = true,
                statusCode = resp.statusCode,
            )
        }
        if (resp.statusCode == 429) {
            throwRateLimit(resp)
        }
        if (resp.statusCode !in 200..299) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_fetch_http_format, "Command Code", resp.statusCode),
                statusCode = resp.statusCode,
            )
        }
    }

    private fun throwRateLimit(resp: HttpResponseData): Nothing {
        throw ProviderProbeException(
            message = strings.get(R.string.client_error_rate_limited_format, "Command Code"),
            isAuthError = false,
            retryAfterMs = ProviderHttpSupport.parseRetryAfterMs(resp.firstHeader("Retry-After")),
            statusCode = 429,
        )
    }

    private companion object {
        const val DEFAULT_BASE_URL = "https://api.commandcode.ai"
        const val FIVE_HOURS_MS = 5L * 3600_000L
        const val SEVEN_DAYS_MS = 7L * 24L * 3600_000L
    }
}
