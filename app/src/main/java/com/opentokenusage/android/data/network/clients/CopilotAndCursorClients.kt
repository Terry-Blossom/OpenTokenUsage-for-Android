package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.HttpResponseData
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.boolOrNull
import com.opentokenusage.android.data.network.doubleOrNull
import com.opentokenusage.android.data.network.objOrNull
import com.opentokenusage.android.data.network.runCatchingCancellable
import com.opentokenusage.android.data.network.strOrNull
import com.opentokenusage.android.domain.logic.CredentialInputParser
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.max

class CopilotClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val token = secret.accessToken.ifBlank { secret.apiKey }.trim()
            .takeIf { it.isNotEmpty() }
            ?: throw ProviderProbeException(strings.get(R.string.client_error_github_token_missing), isAuthError = true)

        val rawHost = account.customHost.trim().lowercase(Locale.ROOT).ifBlank { "github.com" }
        val allowed = rawHost == "github.com" || GHE_PATTERN.matches(rawHost)
        val safeHost = if (allowed) rawHost else throw ProviderProbeException(strings.get(R.string.client_error_host_not_allowed_format, rawHost))
        val defaultBase = if (safeHost == "github.com") "https://api.github.com" else "https://api.$safeHost"
        val base = overrides.resolve("copilot", defaultBase)

        val resp = ProviderHttpSupport.get(
            http,
            "$base/copilot_internal/user",
            mapOf(
                "Authorization" to "token $token",
                "Accept" to "application/json",
                "Editor-Version" to "vscode/1.96.2",
                "Editor-Plugin-Version" to "copilot-chat/0.26.7",
                "User-Agent" to "GitHubCopilotChat/0.26.7",
                "X-Github-Api-Version" to "2025-04-01",
            ),
            strings = strings,
        )
        if (resp.statusCode == 401 || resp.statusCode == 403) {
            throw ProviderProbeException(strings.get(R.string.client_error_github_token_invalid), isAuthError = true, statusCode = resp.statusCode)
        }
        if (resp.statusCode !in 200..299) {
            throw ProviderProbeException(strings.get(R.string.client_error_fetch_http_format, "GitHub Copilot", resp.statusCode), statusCode = resp.statusCode)
        }

        val data = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_copilot_parse))

        val resetMs = ProviderHttpSupport.parseDateMs(data["quota_reset_date"] ?: data["limited_user_reset_date"])
        val monthPeriodMs = 30L * 24L * 3600_000L
        val lines = mutableListOf<MetricLine>()

        val snapshots = data.objOrNull("quota_snapshots")
        if (snapshots != null) {
            addQuotaSnapshot(snapshots.objOrNull("premium_interactions"), "Premium requests", resetMs, monthPeriodMs, 1)?.let { lines += it }
            addQuotaSnapshot(snapshots.objOrNull("chat"), "Chat", resetMs, monthPeriodMs, 2)?.let { lines += it }
            addQuotaSnapshot(snapshots.objOrNull("completions"), "Completions", resetMs, monthPeriodMs, null)?.let { lines += it }
        }

        if (lines.isEmpty()) {
            data.objOrNull("limited_user_quotas")?.let { limited ->
                val chat = limited.doubleOrNull("chat")
                val comp = limited.doubleOrNull("completions")
                if (chat != null) lines += MetricLine.Text(strings.get(R.string.client_label_chat_remaining), "${chat.toLong()}", scope = "overview")
                if (comp != null) lines += MetricLine.Text(strings.get(R.string.client_label_completions_remaining), "${comp.toLong()}", scope = "overview")
            }
        }

        val plan = data.strOrNull("copilot_plan")?.replace('_', ' ')
            ?.replaceFirstChar { it.uppercase(Locale.ROOT) }
        if (lines.isEmpty()) {
            lines += MetricLine.Badge(label = strings.get(R.string.client_label_status), text = strings.get(R.string.client_value_available_unlimited))
        }
        return ProbeResult(plan = plan, lines = lines)
    }

    private fun addQuotaSnapshot(
        quota: JsonObject?,
        label: String,
        resetMs: Long?,
        periodMs: Long,
        order: Int?,
    ): MetricLine? {
        if (quota == null) return null
        if (quota.boolOrNull("unlimited") == true) {
            return MetricLine.Badge(label = label, text = strings.get(R.string.client_value_unlimited), scope = "detail")
        }
        val ent = quota.doubleOrNull("entitlement")
        val rem = quota.doubleOrNull("remaining")
        val pctRem = quota.doubleOrNull("percent_remaining")
        return when {
            ent != null && ent > 0.0 && rem != null -> MetricLine.Progress(
                label = label,
                used = max(0.0, ent - rem),
                limit = ent,
                format = MetricFormat.Count(""),
                resetsAtMs = resetMs,
                periodDurationMs = periodMs,
                primaryOrder = order,
            )
            pctRem != null -> MetricLine.Progress(
                label = label,
                used = (100.0 - pctRem).coerceIn(0.0, 100.0),
                limit = 100.0,
                format = MetricFormat.Percent,
                resetsAtMs = resetMs,
                periodDurationMs = periodMs,
                primaryOrder = order,
            )
            else -> null
        }
    }

    companion object {
        private val GHE_PATTERN = Regex("""^([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+ghe\.com$""")
    }
}

class CursorClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        var currentSecret = secret
        var accessToken = secret.accessToken.trim()
        val refreshToken = secret.refreshToken.trim()
        val cookieToken = secret.sessionCookie.trim()
        val cursorApiKey = secret.apiKey.trim().takeIf { it.startsWith("crsr_") }.orEmpty()

        if (accessToken.isEmpty() && refreshToken.isEmpty() && cookieToken.isEmpty() && cursorApiKey.isEmpty()) {
            throw ProviderProbeException(strings.get(R.string.client_error_cursor_token_missing), isAuthError = true)
        }

        val api2Base = overrides.resolve("cursor", "https://api2.cursor.sh")
        val webBase = overrides.resolve("cursor-web", "https://cursor.com")

        val expMs = currentSecret.expiresAtMs ?: CredentialInputParser.decodeJwtExpiryMs(accessToken)
        var updatedSecret: AccountSecret? = null
        val needsRefresh = accessToken.isEmpty() || (expMs != null && nowMs >= expMs - 5 * 60_000L)
        if (needsRefresh && cursorApiKey.isNotEmpty()) {
            currentSecret = exchangeCursorCredential(
                http,
                api2Base,
                currentSecret,
                cursorApiKey,
                strings,
            )
            updatedSecret = currentSecret
            accessToken = currentSecret.accessToken
        } else if (needsRefresh && refreshToken.isNotEmpty()) {
            currentSecret = refreshCursor(api2Base, currentSecret)
            updatedSecret = currentSecret
            accessToken = currentSecret.accessToken
        }

        return withUpdatedSecretOnFailure({ updatedSecret }) {
            // Rebuild the cookie from the current token so a mid-probe refresh is reflected.
            fun currentSessionHeader(): String = cookieToken.ifBlank {
                val sub = CredentialInputParser.decodeJwtSubject(accessToken)
                val userId = sub?.substringAfter('|', sub)
                if (!userId.isNullOrBlank()) "$userId%3A%3A$accessToken" else ""
            }

            // usage-summary is the only place the membership type is exposed. Fetch it at most once.
            var summaryResponse: HttpResponseData? = null
            var summaryRequested = false

            suspend fun usageSummaryResponse(): HttpResponseData? {
                if (!summaryRequested) {
                    summaryRequested = true
                    val sessionHeader = currentSessionHeader()
                    summaryResponse = if (sessionHeader.isNotBlank()) {
                        runCatchingCancellable { fetchUsageSummary(webBase, sessionHeader) }.getOrNull()
                    } else {
                        null
                    }
                }
                return summaryResponse
            }

            fun usageSummaryJson(): JsonObject? =
                summaryResponse
                    ?.takeIf { it.statusCode in 200..299 }
                    ?.let { ProviderHttpSupport.tryParseObject(it.bodyText) }

            val lines = mutableListOf<MetricLine>()
            var planName: String? = null

            if (accessToken.isNotEmpty()) {
                var usageResp = connectPost(api2Base, "/aiserver.v1.DashboardService/GetCurrentPeriodUsage", accessToken)
                if (isTokenExpiryResponse(usageResp) &&
                    (refreshToken.isNotEmpty() || cursorApiKey.isNotEmpty()) && updatedSecret == null
                ) {
                    currentSecret = if (cursorApiKey.isNotEmpty()) {
                        exchangeCursorCredential(
                            http,
                            api2Base,
                            currentSecret,
                            cursorApiKey,
                            strings,
                        )
                    } else {
                        refreshCursor(api2Base, currentSecret)
                    }
                    updatedSecret = currentSecret
                    accessToken = currentSecret.accessToken
                    usageResp = connectPost(api2Base, "/aiserver.v1.DashboardService/GetCurrentPeriodUsage", accessToken)
                }

                if (usageResp.statusCode == 401 || usageResp.statusCode == 403) {
                    throw ProviderProbeException(strings.get(R.string.client_error_cursor_auth_expired), isAuthError = true, statusCode = usageResp.statusCode)
                }
                if (usageResp.statusCode in 200..299) {
                    val usage = ProviderHttpSupport.tryParseObject(usageResp.bodyText)
                    val planResp = runCatchingCancellable {
                        connectPost(api2Base, "/aiserver.v1.DashboardService/GetPlanInfo", accessToken)
                    }.getOrNull()
                    val planJson = planResp
                        ?.takeIf { it.statusCode in 200..299 }
                        ?.let { ProviderHttpSupport.tryParseObject(it.bodyText) }
                    val planInfo = planJson?.objOrNull("planInfo")
                    planName = planInfo?.strOrNull("planName")
                    val planInfoKnown = planJson != null
                    val mergedByPlan = planJson?.boolOrNull("isMerged") ?: planInfo?.boolOrNull("isMerged")

                    val cycleStart = ProviderHttpSupport.parseDateMs(usage?.get("billingCycleStart"))
                    val cycleEnd = ProviderHttpSupport.parseDateMs(usage?.get("billingCycleEnd"))
                    val cyclePeriodMs = if (cycleStart != null && cycleEnd != null && cycleEnd > cycleStart) {
                        cycleEnd - cycleStart
                    } else {
                        null
                    }

                    // When plan info is unavailable, fall back to the membership type from usage-summary.
                    val summary = if (!planInfoKnown) {
                        usageSummaryResponse()
                            ?.takeIf { it.statusCode in 200..299 }
                            ?.let { ProviderHttpSupport.tryParseObject(it.bodyText) }
                    } else {
                        null
                    }
                    val membership = summary?.strOrNull("membershipType")
                    if (planName.isNullOrBlank() && membership != null) {
                        planName = membershipLabel(membership)
                    }

                    val isXPlan = mergedByPlan == true ||
                        isXSubscriptionMembership(membership) ||
                        isXSubscriptionPlanName(planName) ||
                        (!planInfoKnown && looksLikeUnifiedUsage(usage?.objOrNull("planUsage")))
                    if (isXPlan) {
                        var totalPercent = usage?.objOrNull("planUsage")?.doubleOrNull("totalPercentUsed")
                        if (totalPercent == null) {
                            usageSummaryResponse()
                            totalPercent = usageSummaryJson()
                                ?.objOrNull("individualUsage")
                                ?.objOrNull("plan")
                                ?.doubleOrNull("totalPercentUsed")
                        }
                        if (totalPercent != null) {
                            var resetMs = cycleEnd
                            if (resetMs == null) {
                                usageSummaryResponse()
                                resetMs = ProviderHttpSupport.parseDateMs(usageSummaryJson()?.get("billingCycleEnd"))
                            }
                            val periodMs = cyclePeriodMs ?: WEEK_MS
                            lines += MetricLine.Progress(
                                label = "Total usage",
                                used = totalPercent.coerceIn(0.0, 100.0),
                                limit = 100.0,
                                format = MetricFormat.Percent,
                                resetsAtMs = resetMs,
                                periodDurationMs = periodMs,
                                primaryOrder = 1,
                                period = if (isWeeklyPeriod(periodMs)) "weekly" else null,
                            )
                        }
                    } else {
                        val periodMs = cyclePeriodMs ?: 30L * 24L * 3600_000L

                        usage?.objOrNull("planUsage")?.let { pu ->
                            val limitCents = pu.doubleOrNull("limit")
                            val remainingCents = pu.doubleOrNull("remaining")
                            val usedCents = pu.doubleOrNull("includedSpend")
                                ?: pu.doubleOrNull("totalSpend")
                                ?: if (limitCents != null && remainingCents != null) max(0.0, limitCents - remainingCents) else null
                            if (limitCents != null && limitCents > 0.0 && usedCents != null) {
                                lines += MetricLine.Progress(
                                    label = "Plan usage",
                                    used = usedCents / 100.0,
                                    limit = limitCents / 100.0,
                                    format = MetricFormat.Dollars,
                                    resetsAtMs = cycleEnd,
                                    periodDurationMs = periodMs,
                                    primaryOrder = 1,
                                )
                            } else {
                                val totalPct = pu.doubleOrNull("totalPercentUsed")
                                val autoPct = pu.doubleOrNull("autoPercentUsed")
                                (totalPct ?: autoPct)?.let { pct ->
                                    lines += MetricLine.Progress(
                                        label = if (totalPct != null) "Total usage" else "Auto usage",
                                        used = pct.coerceIn(0.0, 100.0),
                                        limit = 100.0,
                                        format = MetricFormat.Percent,
                                        resetsAtMs = cycleEnd,
                                        periodDurationMs = periodMs,
                                        primaryOrder = 1,
                                    )
                                }
                            }
                            appendPlanUsageDetails(lines, pu, cycleEnd, periodMs)
                        }

                        usage?.objOrNull("spendLimitUsage")?.let { su ->
                            val lim = su.doubleOrNull("individualLimit") ?: su.doubleOrNull("pooledLimit")
                            val rem = su.doubleOrNull("individualRemaining") ?: su.doubleOrNull("pooledRemaining")
                            val used = su.doubleOrNull("individualUsed") ?: su.doubleOrNull("pooledUsed") ?: su.doubleOrNull("totalSpend")
                                ?: if (lim != null && rem != null) max(0.0, lim - rem) else null
                            if (lim != null && lim > 0.0 && used != null) {
                                lines += MetricLine.Progress(
                                    label = "On-demand",
                                    used = used / 100.0,
                                    limit = lim / 100.0,
                                    format = MetricFormat.Dollars,
                                    resetsAtMs = cycleEnd,
                                    periodDurationMs = periodMs,
                                    primaryOrder = if (lines.isEmpty()) 1 else 2,
                                )
                            }
                        }

                        // Grok Bot / Sand is a separate allowance on legacy plans only.
                        runCatchingCancellable { connectPost(api2Base, "/aiserver.v1.DashboardService/GetSandUsageStatus", accessToken) }
                            .getOrNull()
                            ?.takeIf { it.statusCode in 200..299 }
                            ?.let { ProviderHttpSupport.tryParseObject(it.bodyText) }
                            ?.let { sand ->
                                if (sand.boolOrNull("usesPooledEnterpriseAllowance") != true && sand.boolOrNull("hasNonZeroIncludedLimit") != false) {
                                    sand.doubleOrNull("usagePercent")?.takeIf { it >= 0.0 }?.let { pct ->
                                        lines += MetricLine.Progress(
                                            label = "Grok Bot",
                                            used = pct.coerceIn(0.0, 100.0),
                                            limit = 100.0,
                                            format = MetricFormat.Percent,
                                            resetsAtMs = ProviderHttpSupport.parseDateMs(sand["nextResetTimestampUtc"]),
                                            periodDurationMs = WEEK_MS,
                                            scope = "detail",
                                        )
                                    }
                                }
                            }
                    }
                }
            }

            // Fallback via WorkosCursorSessionToken Cookie / usage-summary if ConnectRPC yielded nothing.
            if (lines.isEmpty()) {
                val summaryResp = usageSummaryResponse()
                val summary = usageSummaryJson()
                if (summary == null) {
                    if (summaryResp != null && (summaryResp.statusCode == 401 || summaryResp.statusCode == 403)) {
                        throw ProviderProbeException(strings.get(R.string.client_error_cursor_session_expired_short), isAuthError = true)
                    }
                } else {
                    val membership = summary.strOrNull("membershipType")
                    if (planName.isNullOrBlank() && membership != null) {
                        planName = membershipLabel(membership)
                    }
                    val isXPlan = isXSubscriptionMembership(membership)
                    val summaryEndMs = ProviderHttpSupport.parseDateMs(summary["billingCycleEnd"])
                    val summaryPeriodMs = if (isXPlan) WEEK_MS else 30L * 24L * 3600_000L
                    summary.objOrNull("individualUsage")?.objOrNull("plan")?.let { planObj ->
                        planObj.doubleOrNull("totalPercentUsed")?.let { pct ->
                            lines += MetricLine.Progress(
                                label = "Total usage",
                                used = pct.coerceIn(0.0, 100.0),
                                limit = 100.0,
                                format = MetricFormat.Percent,
                                resetsAtMs = summaryEndMs,
                                periodDurationMs = summaryPeriodMs,
                                primaryOrder = 1,
                                period = if (isXPlan) "weekly" else null,
                            )
                        }
                        if (!isXPlan) {
                            appendPlanUsageDetails(lines, planObj, summaryEndMs, summaryPeriodMs)
                        }
                    }
                }
            }

            if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_cursor_usage_missing))
            ProbeResult(plan = planName, lines = lines, updatedSecret = updatedSecret)
        }
    }

    private fun bonusMoney(spendCents: Double): String =
        String.format(Locale.US, "$%.2f", spendCents / 100.0)

    private fun appendPlanUsageDetails(
        lines: MutableList<MetricLine>,
        planUsage: JsonObject,
        resetsAtMs: Long?,
        periodDurationMs: Long,
    ) {
        planUsage.doubleOrNull("apiPercentUsed")?.let { apiPct ->
            lines += MetricLine.Progress(
                label = "API usage",
                used = apiPct.coerceIn(0.0, 100.0),
                limit = 100.0,
                format = MetricFormat.Percent,
                resetsAtMs = resetsAtMs,
                periodDurationMs = periodDurationMs,
                scope = "detail",
            )
        }
        val bonusSpendCents = planUsage.doubleOrNull("bonusSpend")?.takeIf { it > 0.0 }
        val remainingBonus = planUsage.boolOrNull("remainingBonus")
        if (bonusSpendCents != null || remainingBonus == true) {
            val bonusText = when {
                bonusSpendCents != null && remainingBonus == true ->
                    strings.get(R.string.client_value_bonus_used_remaining_format, bonusMoney(bonusSpendCents))
                bonusSpendCents != null && remainingBonus == false ->
                    strings.get(R.string.client_value_bonus_used_no_remaining_format, bonusMoney(bonusSpendCents))
                bonusSpendCents != null ->
                    strings.get(R.string.client_value_bonus_used_format, bonusMoney(bonusSpendCents))
                else -> strings.get(R.string.client_value_available)
            }
            lines += MetricLine.Text(
                label = "Bonus",
                value = bonusText,
                subtitle = planUsage.strOrNull("bonusTooltip"),
                scope = "detail",
            )
        }
    }

    private suspend fun fetchUsageSummary(webBase: String, sessionHeader: String): HttpResponseData =
        ProviderHttpSupport.get(
            http,
            "$webBase/api/usage-summary",
            mapOf("Cookie" to "WorkosCursorSessionToken=$sessionHeader", "Accept" to "application/json"),
            strings = strings,
        )

    private fun isXSubscriptionMembership(raw: String?): Boolean {
        val value = raw?.trim()?.lowercase(Locale.ROOT) ?: return false
        return value == "plus" || value == "premium" || value == "super" || value.startsWith("unified_")
    }

    private fun isXSubscriptionPlanName(raw: String?): Boolean {
        val value = raw?.trim()?.lowercase(Locale.ROOT)?.replace('_', ' ') ?: return false
        return value in setOf("plus", "premium", "super", "unified ultra")
    }

    /**
     * X Subscription responses carry only a shared percentage. Legacy responses also
     * expose a dollar-denominated included or on-demand allowance.
     */
    private fun looksLikeUnifiedUsage(planUsage: JsonObject?): Boolean {
        if (planUsage == null) return false
        if (planUsage.doubleOrNull("totalPercentUsed") == null) return false
        return listOf("limit", "remaining", "totalSpend", "includedSpend")
            .none { (planUsage.doubleOrNull(it) ?: 0.0) > 0.0 }
    }

    private fun isWeeklyPeriod(periodMs: Long): Boolean =
        kotlin.math.abs(periodMs - WEEK_MS) < 24L * 3600_000L

    private fun membershipLabel(raw: String): String {
        val spaced = raw.trim().replace('_', ' ')
        return when (spaced.lowercase(Locale.ROOT)) {
            "pro plus" -> "Pro+"
            "unified ultra" -> "Ultra"
            else -> spaced.split(' ')
                .filter { it.isNotBlank() }
                .joinToString(" ") { word -> word.replaceFirstChar { ch -> ch.uppercase(Locale.ROOT) } }
        }
    }

    private suspend fun connectPost(base: String, path: String, token: String) =
        ProviderHttpSupport.postJson(
            http,
            "$base$path",
            "{}",
            mapOf("Authorization" to "Bearer $token", "Connect-Protocol-Version" to "1", "Accept" to "application/json"),
            strings = strings,
        )

    private suspend fun refreshCursor(base: String, secret: AccountSecret): AccountSecret {
        val body = buildJsonObject {
            put("grant_type", "refresh_token")
            put("client_id", CLIENT_ID)
            put("refresh_token", secret.refreshToken)
        }.toString()
        val resp = ProviderHttpSupport.postJson(http, "$base/oauth/token", body, strings = strings)
        if (resp.statusCode == 400 || resp.statusCode == 401) {
            throw ProviderProbeException(strings.get(R.string.client_error_cursor_session_expired), isAuthError = true)
        }
        if (resp.statusCode !in 200..299) {
            throw ProviderProbeException(strings.get(R.string.client_error_cursor_token_refresh_format, resp.statusCode))
        }
        val obj = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_cursor_refresh_parse))
        val newAccess = obj.strOrNull("access_token")
            ?: throw ProviderProbeException(strings.get(R.string.client_error_cursor_refresh_no_access_token))
        // Persist a rotated refresh token when the server returns a non-blank one.
        val newRefresh = obj.strOrNull("refresh_token") ?: secret.refreshToken
        return secret.copy(
            accessToken = newAccess,
            refreshToken = newRefresh,
            expiresAtMs = CredentialInputParser.decodeJwtExpiryMs(newAccess),
        )
    }

    companion object {
        private const val CLIENT_ID = "KbZUR41cY7W6zRSdpSUJ7I7mLYBKOCmB"
        private const val WEEK_MS = 7L * 24L * 3600_000L
    }
}

internal suspend fun exchangeCursorCredential(
    http: OkHttpClient,
    base: String,
    secret: AccountSecret,
    credential: String,
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
): AccountSecret {
    val response = ProviderHttpSupport.postJson(
        http,
        "$base/auth/exchange_user_api_key",
        "{}",
        mapOf("Authorization" to "Bearer $credential", "Accept" to "application/json"),
        strings = strings,
    )
    if (response.statusCode == 401 || response.statusCode == 403) {
        val fallbackKey = secret.apiKey.trim().takeIf { it.startsWith("crsr_") }
        if (fallbackKey != null && fallbackKey != credential) {
            return exchangeCursorCredential(http, base, secret, fallbackKey, strings)
        }
        throw ProviderProbeException(
            strings.get(R.string.client_error_cursor_api_key_exchange_auth),
            isAuthError = true,
            statusCode = response.statusCode,
        )
    }
    if (response.statusCode !in 200..299) {
        throw ProviderProbeException(
            strings.get(R.string.client_error_cursor_api_key_exchange_http_format, response.statusCode),
            statusCode = response.statusCode,
        )
    }
    val obj = ProviderHttpSupport.tryParseObject(response.bodyText)
        ?: throw ProviderProbeException(strings.get(R.string.client_error_cursor_api_key_exchange_parse))
    val accessToken = obj.strOrNull("accessToken")
        ?: obj.strOrNull("access_token")
        ?: obj.strOrNull("token")
        ?: throw ProviderProbeException(strings.get(R.string.client_error_cursor_api_key_exchange_no_token))
    val refreshToken = obj.strOrNull("refreshToken") ?: obj.strOrNull("refresh_token")
    return secret.copy(
        accessToken = accessToken,
        refreshToken = refreshToken ?: secret.refreshToken,
        expiresAtMs = CredentialInputParser.decodeJwtExpiryMs(accessToken),
    )
}
