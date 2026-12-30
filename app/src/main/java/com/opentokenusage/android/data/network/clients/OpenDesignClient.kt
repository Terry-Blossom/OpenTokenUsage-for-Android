package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.HttpResponseData
import com.opentokenusage.android.data.network.ProviderErrorKind
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.arrOrNull
import com.opentokenusage.android.data.network.boolOrNull
import com.opentokenusage.android.data.network.doubleOrNull
import com.opentokenusage.android.data.network.objOrNull
import com.opentokenusage.android.data.network.runCatchingCancellable
import com.opentokenusage.android.data.network.strOrNull
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import java.util.Locale

class OpenDesignClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {

    private sealed class ResolvedAuth {
        abstract val headerName: String
        abstract val headerValue: String

        data class ControlKey(val key: String) : ResolvedAuth() {
            override val headerName: String = "Authorization"
            override val headerValue: String = "Bearer $key"
        }

        data class Cookie(val cookieHeader: String) : ResolvedAuth() {
            override val headerName: String = "Cookie"
            override val headerValue: String = cookieHeader
        }
    }

    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val auth = resolveAuth(secret)
        val base = overrides.resolve("opendesign", DEFAULT_BASE_URL).trimEnd('/')

        // Step 1: Discover and validate current workspace
        val workspaceResp = ProviderHttpSupport.get(
            client = http,
            url = "$base/api/v1/workspaces/current",
            headers = mapOf(
                "Accept" to "application/json",
                auth.headerName to auth.headerValue,
            ),
            strings = strings,
        )
        checkHttpStatus(workspaceResp)

        val workspaceRoot = ProviderHttpSupport.tryParseObject(workspaceResp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_opendesign_parse))
        val workspaceId = workspaceRoot.strOrNull("workspaceId")
            ?.takeIf { WORKSPACE_ID_REGEX.matches(it) }
            ?: throw ProviderProbeException(strings.get(R.string.client_error_opendesign_parse))
        val personalMembershipTier = workspaceRoot.strOrNull("personalMembershipTier")

        // Step 2: Fetch coding plan usage (different endpoint for Cookie vs Control Key)
        val isControlKey = auth is ResolvedAuth.ControlKey
        val usagePath = if (isControlKey) {
            "/api/v1/workspaces/$workspaceId/billing/preflight"
        } else {
            "/api/v1/workspaces/$workspaceId/billing/coding-plan-usage"
        }
        val workspaceHeaders = mapOf(
            "Accept" to "application/json",
            auth.headerName to auth.headerValue,
            "X-Vela-Workspace-Id" to workspaceId,
        )
        val usageResp = ProviderHttpSupport.get(
            client = http,
            url = "$base$usagePath",
            headers = workspaceHeaders,
            strings = strings,
        )
        checkHttpStatus(usageResp)

        val usageRoot = ProviderHttpSupport.tryParseObject(usageResp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_opendesign_parse))

        val usage = if (isControlKey) {
            usageRoot.objOrNull("codingPlan")
                ?: throw ProviderProbeException(
                    strings.get(R.string.client_error_opendesign_unavailable),
                    isAuthError = false,
                )
        } else {
            usageRoot
        }

        val responseWorkspaceId = usage.strOrNull("workspaceId")
        if (isControlKey) {
            if (responseWorkspaceId != null && responseWorkspaceId != workspaceId) {
                throw ProviderProbeException(strings.get(R.string.client_error_opendesign_parse))
            }
        } else {
            if (responseWorkspaceId != workspaceId) {
                throw ProviderProbeException(strings.get(R.string.client_error_opendesign_parse))
            }
        }

        val eligible = usage.boolOrNull("eligible")
            ?: throw ProviderProbeException(strings.get(R.string.client_error_opendesign_parse))
        if (!eligible) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_opendesign_unavailable),
                isAuthError = false,
            )
        }

        val windows = usage.arrOrNull("windows")
            ?: throw ProviderProbeException(strings.get(R.string.client_error_opendesign_parse))

        var fiveHourLine: MetricLine.Progress? = null
        var weeklyLine: MetricLine.Progress? = null

        for (element in windows) {
            val windowObj = element as? JsonObject ?: continue
            val durationSeconds = windowObj.exactLongOrNull("durationSeconds") ?: continue
            when (durationSeconds) {
                FIVE_HOUR_SECONDS -> {
                    if (fiveHourLine != null) {
                        throw ProviderProbeException(strings.get(R.string.client_error_opendesign_parse))
                    }
                    fiveHourLine = parseWindowProgress(
                        obj = windowObj,
                        label = strings.get(R.string.client_label_5h_5h),
                        periodDurationMs = FIVE_HOUR_DURATION_MS,
                        primaryOrder = 1,
                        period = "5h",
                    )
                }
                WEEKLY_SECONDS -> {
                    if (weeklyLine != null) {
                        throw ProviderProbeException(strings.get(R.string.client_error_opendesign_parse))
                    }
                    weeklyLine = parseWindowProgress(
                        obj = windowObj,
                        label = strings.get(R.string.client_label_weekly_7d),
                        periodDurationMs = WEEKLY_DURATION_MS,
                        primaryOrder = 2,
                        period = "weekly",
                    )
                }
            }
        }

        val lines = mutableListOf<MetricLine>()
        fiveHourLine?.let(lines::add)
        weeklyLine?.let(lines::add)
        if (lines.isEmpty()) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_opendesign_unavailable),
                isAuthError = false,
            )
        }

        // Step 3 (optional): wallet balance as a detail row; never fail the probe.
        val walletLine = runCatchingCancellable {
            val walletResp = ProviderHttpSupport.get(
                client = http,
                url = "$base/api/v1/workspaces/$workspaceId/wallet/balance",
                headers = workspaceHeaders,
                strings = strings,
            )
            if (walletResp.statusCode !in 200..299) return@runCatchingCancellable null
            val walletObj = ProviderHttpSupport.tryParseObject(walletResp.bodyText)
                ?: return@runCatchingCancellable null
            val balance = walletObj.doubleOrNull("balanceUsd")
                ?: walletObj.doubleOrNull("availableBalanceUsd")
                ?: walletObj.doubleOrNull("walletBalanceUsd")
                ?: walletObj.doubleOrNull("balance")
                ?: return@runCatchingCancellable null
            MetricLine.Text(
                label = strings.get(R.string.client_label_balance),
                value = formatUsd(balance),
                scope = "detail",
            )
        }.getOrNull()
        walletLine?.let(lines::add)

        val plan = (usage.strOrNull("tier") ?: usage.strOrNull("plan") ?: personalMembershipTier)
            ?.let(::formatPlanName)

        return ProbeResult(plan = plan, lines = lines)
    }

    private fun resolveAuth(secret: AccountSecret): ResolvedAuth {
        val apiKey = secret.apiKey.trim()
        if (apiKey.startsWith(CONTROL_KEY_PREFIX)) {
            return ResolvedAuth.ControlKey(apiKey)
        }
        val accessToken = secret.accessToken.trim()
        if (accessToken.startsWith(CONTROL_KEY_PREFIX)) {
            return ResolvedAuth.ControlKey(accessToken)
        }
        val rawCookie = secret.sessionCookie
            .ifBlank { secret.apiKey }
            .ifBlank { secret.accessToken }
            .trim()
        val cleaned = COOKIE_PREFIX_REGEX.replaceFirst(rawCookie, "").trim()
        if (cleaned.isEmpty()) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_opendesign_credentials_missing),
                isAuthError = true,
                errorKind = ProviderErrorKind.AUTH,
            )
        }
        val headerValue = if ('=' in cleaned) cleaned else "$DEFAULT_COOKIE_NAME=$cleaned"
        return ResolvedAuth.Cookie(headerValue)
    }

    private fun parseWindowProgress(
        obj: JsonObject,
        label: String,
        periodDurationMs: Long,
        primaryOrder: Int,
        period: String,
    ): MetricLine.Progress {
        val used = obj.doubleOrNull("usedCredits")
        val limit = obj.doubleOrNull("limitCredits")
        if (used == null || used < 0.0 || limit == null || limit <= 0.0) {
            throw ProviderProbeException(strings.get(R.string.client_error_opendesign_parse))
        }
        val resetsAtMs = ProviderHttpSupport.parseDateMs(obj["resetsAt"])
        return MetricLine.Progress(
            label = label,
            used = used,
            limit = limit,
            format = MetricFormat.Percent,
            resetsAtMs = resetsAtMs,
            periodDurationMs = periodDurationMs,
            primaryOrder = primaryOrder,
            period = period,
            scope = "overview",
        )
    }

    private fun checkHttpStatus(resp: HttpResponseData) {
        when {
            resp.statusCode == 401 || resp.statusCode == 403 -> {
                throw ProviderProbeException(
                    message = strings.get(R.string.client_error_auth_http_format, PROVIDER_NAME, resp.statusCode),
                    isAuthError = true,
                    statusCode = resp.statusCode,
                    errorKind = ProviderErrorKind.AUTH,
                )
            }
            resp.statusCode == 429 -> {
                throw ProviderProbeException(
                    message = strings.get(R.string.client_error_rate_limited_format, PROVIDER_NAME),
                    isAuthError = false,
                    retryAfterMs = ProviderHttpSupport.parseRetryAfterMs(resp.firstHeader("Retry-After")),
                    statusCode = 429,
                )
            }
            resp.statusCode !in 200..299 -> {
                throw ProviderProbeException(
                    message = strings.get(R.string.client_error_fetch_http_format, PROVIDER_NAME, resp.statusCode),
                    isAuthError = false,
                    statusCode = resp.statusCode,
                )
            }
        }
    }

    private fun JsonObject.exactLongOrNull(key: String): Long? {
        val prim = this[key] as? JsonPrimitive ?: return null
        return prim.longOrNull
            ?: prim.intOrNull?.toLong()
            ?: prim.contentOrNull?.trim()?.toLongOrNull()
    }

    private fun formatUsd(amount: Double): String =
        if (amount < 0.0) {
            String.format(Locale.US, "-$%.2f", -amount)
        } else {
            String.format(Locale.US, "$%.2f", amount)
        }

    private fun formatPlanName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        return if (trimmed == trimmed.lowercase(Locale.ROOT)) {
            trimmed.replaceFirstChar { it.titlecase(Locale.ROOT) }
        } else {
            trimmed
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://amr-api.open-design.ai"
        internal const val CONTROL_KEY_PREFIX = "vela_ctrl_"
        internal const val DEFAULT_COOKIE_NAME = "__Secure-better-auth.session_token"
        private const val PROVIDER_NAME = "OpenDesign"
        private const val FIVE_HOUR_SECONDS = 18_000L
        private const val WEEKLY_SECONDS = 604_800L
        private const val FIVE_HOUR_DURATION_MS = 18_000_000L
        private const val WEEKLY_DURATION_MS = 604_800_000L
        private val COOKIE_PREFIX_REGEX = Regex("""^cookie:\s*""", RegexOption.IGNORE_CASE)
        private val WORKSPACE_ID_REGEX = Regex("""^[A-Za-z0-9_-]{1,128}$""")
    }
}
