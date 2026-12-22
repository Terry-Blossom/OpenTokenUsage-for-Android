package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.auth.AntigravityOAuthClient
import com.opentokenusage.android.data.auth.AntigravityOAuthConfig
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
import com.opentokenusage.android.domain.logic.CredentialInputParser
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.net.URLEncoder
import kotlin.math.max
import kotlin.math.round

class KimiClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        var cur = secret
        var access = cur.accessToken.trim()
        val refresh = cur.refreshToken.trim()
        if (access.isEmpty() && refresh.isEmpty()) {
            throw ProviderProbeException(strings.get(R.string.client_error_kimi_code_token_missing), isAuthError = true)
        }
        var updated: AccountSecret? = null
        val exp = cur.expiresAtMs ?: CredentialInputParser.decodeJwtExpiryMs(access)
        if ((access.isEmpty() || (exp != null && nowMs >= exp - 60_000L)) && refresh.isNotEmpty()) {
            cur = refreshKimi(cur)
            updated = cur
            access = cur.accessToken
        }

        return withUpdatedSecretOnFailure({ updated }) {
            val base = overrides.resolve("kimi", "https://api.kimi.com")
            var resp = ProviderHttpSupport.get(
                http,
                "$base/coding/v1/usages",
                mapOf("Authorization" to "Bearer $access", "Accept" to "application/json", "User-Agent" to "OpenTokenUsage"),
                strings = strings,
            )
            if (isTokenExpiryResponse(resp) && cur.refreshToken.isNotBlank() && updated == null) {
                cur = refreshKimi(cur)
                updated = cur
                access = cur.accessToken
                resp = ProviderHttpSupport.get(
                    http,
                    "$base/coding/v1/usages",
                    mapOf("Authorization" to "Bearer $access", "Accept" to "application/json", "User-Agent" to "OpenTokenUsage"),
                    strings = strings,
                )
            }
            if (resp.statusCode == 401 || resp.statusCode == 403) {
                throw ProviderProbeException(strings.get(R.string.client_error_kimi_code_session_expired), isAuthError = true)
            }
            if (resp.statusCode !in 200..299) {
                throw ProviderProbeException(strings.get(R.string.client_error_fetch_http_format, "Kimi Code", resp.statusCode))
            }
            val data = ProviderHttpSupport.tryParseObject(resp.bodyText)
                ?: throw ProviderProbeException(strings.get(R.string.client_error_kimi_code_parse))

            val lines = mutableListOf<MetricLine>()
            data.arrOrNull("limits")?.forEachIndexed { idx, el ->
                val obj = el as? JsonObject ?: return@forEachIndexed
                val detail = obj.objOrNull("detail") ?: obj
                val win = obj.objOrNull("window")
                val periodMs = parseKimiPeriodMs(win)
                val label = when {
                    periodMs != null && periodMs <= 6L * 3600_000L -> strings.get(R.string.client_label_five_hour_window)
                    periodMs != null && periodMs in (28L * 24L * 3600_000L - 12L * 3600_000L)..(31L * 24L * 3600_000L + 12L * 3600_000L) -> "Monthly"
                    periodMs != null && periodMs >= 6L * 24L * 3600_000L -> "Weekly"
                    else -> strings.get(R.string.client_label_quota_window_format, idx + 1)
                }
                parseKimiRow(detail, label, periodMs, idx + 1)?.let { lines += it }
            }
            data.objOrNull("usage")?.let { u ->
                parseKimiRow(u, strings.get(R.string.client_label_monthly_total), 30L * 24L * 3600_000L, if (lines.isEmpty()) 1 else null)?.let { lines += it }
            }

            if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_kimi_code_quota_missing))
            ProbeResult(plan = data.objOrNull("user")?.strOrNull("membership") ?: "Kimi Code", lines = lines, updatedSecret = updated)
        }
    }

    private fun parseKimiRow(row: JsonObject, label: String, periodMs: Long?, order: Int?): MetricLine.Progress? {
        val limit = row.doubleOrNull("limit") ?: return null
        if (limit <= 0.0) return null
        val used = row.doubleOrNull("used")
            ?: row.doubleOrNull("remaining")?.let { max(0.0, limit - it) }
            ?: return null
        return MetricLine.Progress(
            label = label,
            used = used.coerceIn(0.0, limit),
            limit = limit,
            format = if (limit == 100.0) MetricFormat.Percent else MetricFormat.Count(""),
            resetsAtMs = ProviderHttpSupport.parseDateMs(row["resetTime"] ?: row["reset_time"]),
            periodDurationMs = periodMs,
            primaryOrder = order,
            period = when {
                periodMs != null && kotlin.math.abs(periodMs - 7L * 24L * 3600_000L) < 24L * 3600_000L -> "weekly"
                periodMs != null && periodMs in (28L * 24L * 3600_000L - 12L * 3600_000L)..(31L * 24L * 3600_000L + 12L * 3600_000L) -> "monthly"
                else -> null
            },
        )
    }

    private fun parseKimiPeriodMs(win: JsonObject?): Long? {
        if (win == null) return null
        val dur = win.doubleOrNull("duration")?.toLong() ?: return null
        if (dur <= 0L) return null
        val unit = (win.strOrNull("timeUnit") ?: win.strOrNull("time_unit")).orEmpty().uppercase()
        return when {
            "MINUTE" in unit -> dur * 60_000L
            "HOUR" in unit -> dur * 3600_000L
            "DAY" in unit -> dur * 24L * 3600_000L
            "SECOND" in unit -> dur * 1000L
            else -> null
        }
    }

    private suspend fun refreshKimi(secret: AccountSecret): AccountSecret {
        val authBase = overrides.resolve("kimi-oauth", "https://auth.kimi.com")
        val form = "grant_type=refresh_token&client_id=17e5f671-d194-4dfb-9706-5516cb48c098&refresh_token=${URLEncoder.encode(secret.refreshToken, "UTF-8")}"
        val resp = ProviderHttpSupport.postForm(http, "$authBase/api/oauth/token", form, strings = strings)
        if (resp.statusCode == 400 || resp.statusCode == 401 || resp.statusCode == 403) {
            throw ProviderProbeException(strings.get(R.string.client_error_kimi_code_session_expired), isAuthError = true)
        }
        if (resp.statusCode !in 200..299) throw ProviderProbeException(strings.get(R.string.client_error_kimi_refresh_http_format, resp.statusCode))
        val obj = ProviderHttpSupport.tryParseObject(resp.bodyText) ?: throw ProviderProbeException(strings.get(R.string.client_error_kimi_refresh_invalid))
        val access = obj.strOrNull("access_token") ?: throw ProviderProbeException(strings.get(R.string.client_error_kimi_refresh_no_access_token))
        val refresh = obj.strOrNull("refresh_token") ?: secret.refreshToken
        val exp = obj.doubleOrNull("expires_in")?.toLong()?.let { System.currentTimeMillis() + it * 1000L }
            ?: CredentialInputParser.decodeJwtExpiryMs(access)
        return secret.copy(accessToken = access, refreshToken = refresh, expiresAtMs = exp)
    }
}

class GrokClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val cursorApiKey = secret.apiKey.trim().takeIf { it.startsWith("crsr_") }
        if (cursorApiKey != null) return probeCursorGrokBot(secret, cursorApiKey, nowMs)

        var cur = secret
        var access = cur.accessToken.trim()
        val refresh = cur.refreshToken.trim()
        if (access.isEmpty() && refresh.isEmpty()) {
            throw ProviderProbeException(strings.get(R.string.client_error_grok_token_missing), isAuthError = true)
        }
        var updated: AccountSecret? = null
        val exp = cur.expiresAtMs ?: CredentialInputParser.decodeJwtExpiryMs(access)
        if ((access.isEmpty() || (exp != null && nowMs >= exp - 60_000L)) && refresh.isNotEmpty()) {
            cur = refreshGrok(cur)
            updated = cur
            access = cur.accessToken
        }

        return withUpdatedSecretOnFailure({ updated }) {
            val base = overrides.resolve("grok", "https://cli-chat-proxy.grok.com")
            val headers = mapOf(
                "Authorization" to "Bearer $access",
                "X-XAI-Token-Auth" to "xai-grok-cli",
                "Accept" to "application/json",
            )
            var resp = ProviderHttpSupport.get(http, "$base/v1/billing?format=credits", headers, strings = strings)
            if (isTokenExpiryResponse(resp) && cur.refreshToken.isNotBlank() && updated == null) {
                cur = refreshGrok(cur)
                updated = cur
                access = cur.accessToken
                resp = ProviderHttpSupport.get(
                    http,
                    "$base/v1/billing?format=credits",
                    headers + ("Authorization" to "Bearer $access"),
                    strings = strings,
                )
            }
            if (resp.statusCode == 401 || resp.statusCode == 403) {
                throw ProviderProbeException(
                    strings.get(R.string.client_error_grok_auth_expired),
                    isAuthError = true,
                    statusCode = resp.statusCode,
                )
            }
            if (resp.statusCode !in 200..299) {
                throw ProviderProbeException(
                    strings.get(R.string.client_error_grok_usage_http_format, resp.statusCode),
                    statusCode = resp.statusCode,
                )
            }
            val data = ProviderHttpSupport.tryParseObject(resp.bodyText)
                ?: throw ProviderProbeException(strings.get(R.string.client_error_grok_parse))

            val lines = mutableListOf<MetricLine>()
            val rem = data.doubleOrNull("remaining_credits") ?: data.doubleOrNull("remainingCredits")
            val total = data.doubleOrNull("total_credits") ?: data.doubleOrNull("totalCredits")
            if (total != null && total > 0.0 && rem != null) {
                lines += MetricLine.Progress(
                    label = strings.get(R.string.client_label_credits),
                    used = max(0.0, total - rem),
                    limit = total,
                    format = MetricFormat.Dollars,
                    resetsAtMs = ProviderHttpSupport.parseDateMs(data["reset_at"] ?: data["resets_at"]),
                    primaryOrder = 1,
                )
            } else {
                val pct = data.doubleOrNull("percent_used") ?: data.doubleOrNull("used_percent")
                if (pct != null) {
                    lines += MetricLine.Progress(
                        label = strings.get(R.string.client_label_quota),
                        used = pct.coerceIn(0.0, 100.0),
                        limit = 100.0,
                        format = MetricFormat.Percent,
                        resetsAtMs = ProviderHttpSupport.parseDateMs(data["reset_at"] ?: data["resets_at"]),
                        primaryOrder = 1,
                    )
                } else if (rem != null) {
                    lines += MetricLine.Text(strings.get(R.string.client_label_remaining_credits), String.format(java.util.Locale.US, "$%.2f", rem))
                }
            }
            val plan = data.strOrNull("tier") ?: data.strOrNull("plan")
            if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_grok_usage_missing))
            ProbeResult(plan = plan, lines = lines, updatedSecret = updated)
        }
    }

    private suspend fun probeCursorGrokBot(
        secret: AccountSecret,
        cursorApiKey: String,
        nowMs: Long,
    ): ProbeResult {
        val base = overrides.resolve("cursor", "https://api2.cursor.sh")
        var currentSecret = secret
        var accessToken = currentSecret.accessToken.trim()
        var updatedSecret: AccountSecret? = null
        val expiresAt = currentSecret.expiresAtMs ?: CredentialInputParser.decodeJwtExpiryMs(accessToken)
        if (accessToken.isEmpty() || (expiresAt != null && nowMs >= expiresAt - 5 * 60_000L)) {
            currentSecret = exchangeCursorCredential(
                http,
                base,
                currentSecret,
                cursorApiKey,
                strings,
            )
            updatedSecret = currentSecret
            accessToken = currentSecret.accessToken
        }

        return withUpdatedSecretOnFailure({ updatedSecret }) {
            var response = fetchGrokBotUsage(base, accessToken)
            if (isTokenExpiryResponse(response) && updatedSecret == null) {
                currentSecret = exchangeCursorCredential(
                    http,
                    base,
                    currentSecret,
                    cursorApiKey,
                    strings,
                )
                updatedSecret = currentSecret
                accessToken = currentSecret.accessToken
                response = fetchGrokBotUsage(base, accessToken)
            }
            if (response.statusCode == 401 || response.statusCode == 403) {
                throw ProviderProbeException(
                    strings.get(R.string.client_error_cursor_grok_bot_unavailable_http_format, response.statusCode),
                    isAuthError = false,
                    statusCode = response.statusCode,
                )
            }
            if (response.statusCode !in 200..299) {
                throw ProviderProbeException(
                    strings.get(R.string.client_error_cursor_grok_bot_http_format, response.statusCode),
                    statusCode = response.statusCode,
                )
            }
            val usage = ProviderHttpSupport.tryParseObject(response.bodyText)
                ?: throw ProviderProbeException(strings.get(R.string.client_error_cursor_grok_bot_parse))
            if (usage.boolOrNull("usesPooledEnterpriseAllowance") == true ||
                usage.boolOrNull("hasNonZeroIncludedLimit") == false
            ) {
                throw ProviderProbeException(
                    strings.get(R.string.client_error_cursor_grok_bot_no_quota),
                    isAuthError = false,
                )
            }
            val percent = usage.doubleOrNull("usagePercent")?.takeIf { it >= 0.0 }
                ?: throw ProviderProbeException(
                    strings.get(R.string.client_error_cursor_grok_bot_not_found),
                    isAuthError = false,
                )
            val line = MetricLine.Progress(
                label = "Grok Bot",
                used = percent.coerceIn(0.0, 100.0),
                limit = 100.0,
                format = MetricFormat.Percent,
                resetsAtMs = ProviderHttpSupport.parseDateMs(usage["nextResetTimestampUtc"]),
                periodDurationMs = 7L * 24L * 3600_000L,
                primaryOrder = 1,
                period = "weekly",
            )
            ProbeResult(plan = "Grok Bot", lines = listOf(line), updatedSecret = updatedSecret)
        }
    }

    private suspend fun fetchGrokBotUsage(base: String, token: String) = ProviderHttpSupport.postJson(
        http,
        "$base/aiserver.v1.DashboardService/GetSandUsageStatus",
        "{}",
        mapOf("Authorization" to "Bearer $token", "Connect-Protocol-Version" to "1", "Accept" to "application/json"),
        strings = strings,
    )

    private suspend fun refreshGrok(secret: AccountSecret): AccountSecret {
        val authBase = overrides.resolve("grok-oauth", "https://auth.x.ai")
        val form = "grant_type=refresh_token&client_id=b1a00492-073a-47ea-816f-4c329264a828&refresh_token=${URLEncoder.encode(secret.refreshToken, "UTF-8")}"
        val resp = ProviderHttpSupport.postForm(http, "$authBase/oauth2/token", form, strings = strings)
        if (resp.statusCode == 400 || resp.statusCode == 401 || resp.statusCode == 403) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_grok_refresh_auth),
                isAuthError = true,
                statusCode = resp.statusCode,
            )
        }
        if (resp.statusCode !in 200..299) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_grok_refresh_http_format, resp.statusCode),
                statusCode = resp.statusCode,
            )
        }
        val obj = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_grok_refresh_invalid))
        val access = obj.strOrNull("access_token")
            ?: throw ProviderProbeException(strings.get(R.string.client_error_grok_refresh_no_access_token))
        val refresh = obj.strOrNull("refresh_token") ?: secret.refreshToken
        val exp = obj.doubleOrNull("expires_in")?.toLong()?.let { System.currentTimeMillis() + it * 1000L }
            ?: CredentialInputParser.decodeJwtExpiryMs(access)
        return secret.copy(accessToken = access, refreshToken = refresh, expiresAtMs = exp)
    }
}

class MuseClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        val token = secret.accessToken.ifBlank { secret.apiKey }.trim()
            .takeIf { it.isNotEmpty() }
            ?: throw ProviderProbeException(strings.get(R.string.client_error_muse_token_missing), isAuthError = true)

        val base = overrides.resolve("muse", "https://api.meta.ai")
        val resp = ProviderHttpSupport.postJson(
            http,
            "$base/muse-code/key",
            """{"onboard":false}""",
            mapOf("Authorization" to "Bearer $token", "x-api-version" to "1.0.0", "Accept" to "application/json"),
            strings = strings,
        )
        if (resp.statusCode == 401 || resp.statusCode == 403) {
            throw ProviderProbeException(strings.get(R.string.client_error_muse_auth_failed), isAuthError = true)
        }
        if (resp.statusCode == 429) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_muse_rate_limited),
                retryAfterMs = ProviderHttpSupport.parseRetryAfterMs(resp.firstHeader("Retry-After")),
                statusCode = 429,
            )
        }
        if (resp.statusCode !in 200..299) throw ProviderProbeException(strings.get(R.string.client_error_muse_fetch_http_format, resp.statusCode))
        val data = ProviderHttpSupport.tryParseObject(resp.bodyText) ?: throw ProviderProbeException(strings.get(R.string.client_error_muse_parse))
        val subs = data.objOrNull("subs_usage") ?: data

        val lines = mutableListOf<MetricLine>()
        fun addMuseWindow(key: String, label: String, defaultPeriodMs: Long, order: Int, isWeekly: Boolean) {
            val w = subs.objOrNull(key) ?: return
            val pctUsed = w.doubleOrNull("percent_used")
                ?: w.doubleOrNull("used_percent")
                ?: run {
                    val u = w.doubleOrNull("used")
                    val l = w.doubleOrNull("limit")
                    if (u != null && l != null && l > 0.0) (u / l) * 100.0 else null
                } ?: return
            lines += MetricLine.Progress(
                label = label,
                used = pctUsed.coerceIn(0.0, 100.0),
                limit = 100.0,
                format = MetricFormat.Percent,
                resetsAtMs = ProviderHttpSupport.parseDateMs(w["reset_at"] ?: w["resets_at"]),
                periodDurationMs = defaultPeriodMs,
                primaryOrder = order,
                period = if (isWeekly) "weekly" else null,
            )
        }
        addMuseWindow("window", "Session", 5L * 3600_000L, 1, false)
        addMuseWindow("weekly", "Weekly", 7L * 24L * 3600_000L, 2, true)
        if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_muse_quota_missing))
        return ProbeResult(lines = lines)
    }
}

class FactoryClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        var cur = secret
        var access = cur.accessToken.trim()
        val refresh = cur.refreshToken.trim()
        if (access.isEmpty() && refresh.isEmpty()) {
            throw ProviderProbeException(strings.get(R.string.client_error_factory_token_missing), isAuthError = true)
        }
        var updated: AccountSecret? = null
        val exp = cur.expiresAtMs ?: CredentialInputParser.decodeJwtExpiryMs(access)
        if ((access.isEmpty() || (exp != null && nowMs >= exp - 30 * 60_000L)) && refresh.isNotEmpty()) {
            cur = refreshFactory(cur)
            updated = cur
            access = cur.accessToken
        }

        return withUpdatedSecretOnFailure({ updated }) {
            val base = overrides.resolve("factory", "https://api.factory.ai")
            var resp = ProviderHttpSupport.postJson(
                http,
                "$base/api/organization/subscription/usage",
                """{"useCache":true}""",
                mapOf("Authorization" to "Bearer $access", "Accept" to "application/json"),
                strings = strings,
            )
            if (resp.statusCode == 405) {
                resp = ProviderHttpSupport.get(
                    http,
                    "$base/api/organization/subscription/usage",
                    mapOf("Authorization" to "Bearer $access", "Accept" to "application/json"),
                    strings = strings,
                )
            }
            if (isTokenExpiryResponse(resp) && cur.refreshToken.isNotBlank() && updated == null) {
                cur = refreshFactory(cur)
                updated = cur
                access = cur.accessToken
                resp = ProviderHttpSupport.postJson(
                    http,
                    "$base/api/organization/subscription/usage",
                    """{"useCache":true}""",
                    mapOf("Authorization" to "Bearer $access", "Accept" to "application/json"),
                    strings = strings,
                )
            }
            if (resp.statusCode == 401 || resp.statusCode == 403) {
                throw ProviderProbeException(strings.get(R.string.client_error_factory_session_expired), isAuthError = true)
            }
            if (resp.statusCode !in 200..299) throw ProviderProbeException(strings.get(R.string.client_error_factory_fetch_http_format, resp.statusCode))
            val usage = ProviderHttpSupport.tryParseObject(resp.bodyText)?.objOrNull("usage")
                ?: throw ProviderProbeException(strings.get(R.string.client_error_factory_usage_missing))

            val startMs = ProviderHttpSupport.parseDateMs(usage["startDate"])
            val endMs = ProviderHttpSupport.parseDateMs(usage["endDate"])
            val periodMs = if (startMs != null && endMs != null && endMs > startMs) endMs - startMs else 30L * 24L * 3600_000L

            val lines = mutableListOf<MetricLine>()
            usage.objOrNull("standard")?.let { std ->
                val used = std.doubleOrNull("orgTotalTokensUsed") ?: 0.0
                val allow = std.doubleOrNull("totalAllowance") ?: std.doubleOrNull("basicAllowance") ?: 0.0
                if (allow > 0.0) {
                    val pct = ((used / allow) * 100.0).coerceIn(0.0, 100.0)
                    lines += MetricLine.Progress("Standard", pct, 100.0, MetricFormat.Percent, endMs, periodMs, primaryOrder = 1)
                }
            }
            usage.objOrNull("premium")?.let { prem ->
                val used = prem.doubleOrNull("orgTotalTokensUsed") ?: 0.0
                val allow = prem.doubleOrNull("totalAllowance") ?: prem.doubleOrNull("basicAllowance") ?: 0.0
                if (allow > 0.0) {
                    val pct = ((used / allow) * 100.0).coerceIn(0.0, 100.0)
                    lines += MetricLine.Progress("Premium", pct, 100.0, MetricFormat.Percent, endMs, periodMs, primaryOrder = 2)
                }
            }
            if (lines.isEmpty()) lines += MetricLine.Badge(strings.get(R.string.client_label_status), strings.get(R.string.client_value_no_usage_data))
            ProbeResult(lines = lines, updatedSecret = updated)
        }
    }

    private suspend fun refreshFactory(secret: AccountSecret): AccountSecret {
        val workosBase = overrides.resolve("factory-oauth", "https://api.workos.com")
        val form = "grant_type=refresh_token&refresh_token=${URLEncoder.encode(secret.refreshToken, "UTF-8")}&client_id=client_01HNM792M5G5G1A2THWPXKFMXB"
        val resp = ProviderHttpSupport.postForm(http, "$workosBase/user_management/authenticate", form, strings = strings)
        if (resp.statusCode == 400 || resp.statusCode == 401) {
            throw ProviderProbeException(strings.get(R.string.client_error_factory_refresh_expired), isAuthError = true)
        }
        if (resp.statusCode !in 200..299) throw ProviderProbeException(strings.get(R.string.client_error_factory_refresh_http_format, resp.statusCode))
        val obj = ProviderHttpSupport.tryParseObject(resp.bodyText) ?: throw ProviderProbeException(strings.get(R.string.client_error_factory_refresh_invalid))
        val access = obj.strOrNull("access_token") ?: throw ProviderProbeException(strings.get(R.string.client_error_factory_refresh_no_access_token))
        val refresh = obj.strOrNull("refresh_token") ?: secret.refreshToken
        return secret.copy(accessToken = access, refreshToken = refresh, expiresAtMs = CredentialInputParser.decodeJwtExpiryMs(access))
    }
}

class KiroClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        var cur = secret
        var access = cur.accessToken.trim()
        val refresh = cur.refreshToken.trim()
        if (access.isEmpty() && refresh.isEmpty()) {
            throw ProviderProbeException(strings.get(R.string.client_error_kiro_token_missing), isAuthError = true)
        }
        var updated: AccountSecret? = null
        val exp = cur.expiresAtMs ?: CredentialInputParser.decodeJwtExpiryMs(access)
        if ((access.isEmpty() || (exp != null && nowMs >= exp - 60_000L)) && refresh.isNotEmpty()) {
            cur = refreshKiro(cur)
            updated = cur
            access = cur.accessToken
        }

        return withUpdatedSecretOnFailure({ updated }) {
            val arn = cur.profileArn.trim()
            val region = arn.split(':').getOrNull(3)?.takeIf { it.isNotBlank() }
                ?: cur.awsRegion.ifBlank { "us-east-1" }
            val base = overrides.resolve("kiro", "https://q.$region.amazonaws.com")
            val query = buildString {
                append("$base/getUsageLimits?origin=${URLEncoder.encode("AI_EDITOR", "UTF-8")}")
                if (arn.isNotBlank()) append("&profileArn=${URLEncoder.encode(arn, "UTF-8")}")
                append("&resourceType=${URLEncoder.encode("AGENTIC_REQUEST", "UTF-8")}")
            }

            var resp = ProviderHttpSupport.get(http, query, mapOf("Authorization" to "Bearer $access", "Accept" to "application/json"), strings = strings)
            if (isTokenExpiryResponse(resp) && cur.refreshToken.isNotBlank() && updated == null) {
                cur = refreshKiro(cur)
                updated = cur
                access = cur.accessToken
                resp = ProviderHttpSupport.get(http, query, mapOf("Authorization" to "Bearer $access", "Accept" to "application/json"), strings = strings)
            }
            if (resp.statusCode == 401 || resp.statusCode == 403) {
                throw ProviderProbeException(strings.get(R.string.client_error_kiro_session_expired), isAuthError = true)
            }
            if (resp.statusCode !in 200..299) throw ProviderProbeException(strings.get(R.string.client_error_kiro_fetch_http_format, resp.statusCode))
            val data = ProviderHttpSupport.tryParseObject(resp.bodyText) ?: throw ProviderProbeException(strings.get(R.string.client_error_kiro_parse))

            val lines = mutableListOf<MetricLine>()
            val breakdowns = data.arrOrNull("usageBreakdownList")
            breakdowns?.forEachIndexed { idx, el ->
                val raw = el as? JsonObject ?: return@forEachIndexed
                val used = raw.doubleOrNull("currentUsageWithPrecision") ?: raw.doubleOrNull("currentUsage") ?: return@forEachIndexed
                val limit = raw.doubleOrNull("usageLimitWithPrecision") ?: raw.doubleOrNull("usageLimit") ?: return@forEachIndexed
                if (limit <= 0.0) return@forEachIndexed
                val label = raw.strOrNull("displayName") ?: raw.strOrNull("resourceType")?.lowercase()?.replace('_', ' ') ?: "Credits"
                lines += MetricLine.Progress(
                    label = label,
                    used = used.coerceAtLeast(0.0),
                    limit = limit,
                    format = MetricFormat.Count("cr"),
                    resetsAtMs = ProviderHttpSupport.parseDateMs(raw["nextDateReset"] ?: raw["resetDate"]),
                    periodDurationMs = 30L * 24L * 3600_000L,
                    primaryOrder = if (idx == 0) 1 else null,
                )
                raw.objOrNull("freeTrialInfo")?.let { trial ->
                    if (trial.strOrNull("freeTrialStatus") == "ACTIVE") {
                        val tUsed = trial.doubleOrNull("currentUsageWithPrecision") ?: trial.doubleOrNull("currentUsage")
                        val tLim = trial.doubleOrNull("usageLimitWithPrecision") ?: trial.doubleOrNull("usageLimit")
                        if (tUsed != null && tLim != null && tLim > 0.0) {
                            lines += MetricLine.Progress(
                                label = "Free Trial",
                                used = tUsed,
                                limit = tLim,
                                format = MetricFormat.Count("cr"),
                                resetsAtMs = ProviderHttpSupport.parseDateMs(trial["freeTrialExpiry"]),
                                scope = "detail",
                            )
                        }
                    }
                }
            }
            val plan = data.objOrNull("subscriptionInfo")?.strOrNull("subscriptionTitle")
            if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_kiro_quota_missing))
            ProbeResult(plan = plan, lines = lines, updatedSecret = updated)
        }
    }

    private suspend fun refreshKiro(secret: AccountSecret): AccountSecret {
        val refreshUrl = overrides.resolve("kiro-oauth", "https://prod.us-east-1.auth.desktop.kiro.dev") + "/refreshToken"
        val body = buildJsonObject {
            put("refreshToken", secret.refreshToken)
        }.toString()
        val resp = ProviderHttpSupport.postJson(http, refreshUrl, body, strings = strings)
        if (resp.statusCode == 400 || resp.statusCode == 401 || resp.statusCode == 403) {
            throw ProviderProbeException(strings.get(R.string.client_error_kiro_refresh_failed), isAuthError = true)
        }
        if (resp.statusCode !in 200..299) throw ProviderProbeException(strings.get(R.string.client_error_kiro_refresh_http_format, resp.statusCode))
        val obj = ProviderHttpSupport.tryParseObject(resp.bodyText) ?: throw ProviderProbeException(strings.get(R.string.client_error_kiro_refresh_invalid))
        val access = obj.strOrNull("accessToken") ?: throw ProviderProbeException(strings.get(R.string.client_error_kiro_refresh_no_access_token))
        val refresh = obj.strOrNull("refreshToken") ?: secret.refreshToken
        val exp = obj.doubleOrNull("expiresIn")?.toLong()?.let { System.currentTimeMillis() + it * 1000L }
            ?: CredentialInputParser.decodeJwtExpiryMs(access)
        return secret.copy(accessToken = access, refreshToken = refresh, expiresAtMs = exp)
    }
}

class AntigravityClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val oauthClientIdProvider: () -> String = AntigravityOAuthConfig::resolveClientId,
    private val oauthClientSecretProvider: () -> String = AntigravityOAuthConfig::resolveClientSecret,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(account: ConfiguredAccount, secret: AccountSecret, nowMs: Long): ProbeResult {
        var cur = secret
        var access = cur.accessToken.trim()
        val refresh = cur.refreshToken.trim()
        if (access.isEmpty() && refresh.isEmpty()) {
            throw ProviderProbeException(strings.get(R.string.client_error_antigravity_token_missing), isAuthError = true)
        }
        var updated: AccountSecret? = null
        val exp = cur.expiresAtMs
        if ((access.isEmpty() || (exp != null && nowMs >= exp - 60_000L)) && refresh.isNotEmpty()) {
            cur = refreshGoogleToken(cur)
            updated = cur
            access = cur.accessToken
        }

        return withUpdatedSecretOnFailure({ updated }) {
            val dailyHost = overrides.resolve("antigravity-daily", AntigravityOAuthConfig.DEFAULT_DAILY_ENDPOINT)
            val prodHost = overrides.resolve("antigravity", AntigravityOAuthConfig.DEFAULT_PROD_ENDPOINT)
            val hosts = listOf(dailyHost, prodHost).distinct()
            val modelHosts = listOf(dailyHost, prodHost).distinct()

            val headers = mapOf(
                "Authorization" to "Bearer $access",
                "Accept" to "application/json",
                "User-Agent" to AntigravityOAuthConfig.ANTIGRAVITY_USER_AGENT,
            )
            val loadCodeAssistBody = "{}"

            var assistResp = runCatchingCancellable {
                ProviderHttpSupport.postJson(http, "$prodHost/v1internal:loadCodeAssist", loadCodeAssistBody, headers, strings = strings)
            }.getOrNull()
            if (assistResp != null && isTokenExpiryResponse(assistResp) && refresh.isNotEmpty() && updated == null) {
                cur = refreshGoogleToken(cur)
                updated = cur
                access = cur.accessToken
                assistResp = runCatchingCancellable {
                    ProviderHttpSupport.postJson(http, "$prodHost/v1internal:loadCodeAssist", loadCodeAssistBody, headers + ("Authorization" to "Bearer $access"), strings = strings)
                }.getOrNull()
            }

            val assistJson = assistResp?.takeIf { it.statusCode in 200..299 }?.let { ProviderHttpSupport.tryParseObject(it.bodyText) }
            var projectId = AntigravityOAuthClient.extractProjectId(assistJson)
            var plan = readPlanName(assistJson)
            if (dailyHost != prodHost && (projectId == null || plan == null)) {
                val dailyAssistResp = runCatchingCancellable {
                    ProviderHttpSupport.postJson(
                        http,
                        "$dailyHost/v1internal:loadCodeAssist",
                        loadCodeAssistBody,
                        headers + ("Authorization" to "Bearer $access"),
                        strings = strings,
                    )
                }.getOrNull()
                val dailyJson = dailyAssistResp?.takeIf { it.statusCode in 200..299 }?.let { ProviderHttpSupport.tryParseObject(it.bodyText) }
                projectId = projectId ?: AntigravityOAuthClient.extractProjectId(dailyJson)
                plan = plan ?: readPlanName(dailyJson)
            }
            if (projectId == null) {
                projectId = cur.accountId.substringBefore('|').trim().takeIf { it.isNotEmpty() }
            }

            var authHeaders = headers + ("Authorization" to "Bearer $access")
            val resolvedProjectId = projectId
            val reqBody = if (resolvedProjectId != null) {
                buildJsonObject { put("project", resolvedProjectId) }.toString()
            } else {
                "{}"
            }

            var summary = fetchSummaryResponses(hosts, reqBody, authHeaders)
            if (summary.bodies.isEmpty() &&
                summary.authErrors.any { it.first == 401 } &&
                updated == null &&
                refresh.isNotEmpty()
            ) {
                cur = refreshGoogleToken(cur)
                updated = cur
                access = cur.accessToken
                authHeaders = headers + ("Authorization" to "Bearer $access")
                summary = fetchSummaryResponses(hosts, reqBody, authHeaders)
            }
            val summaryBodies = summary.bodies
            if (summaryBodies.isEmpty() && summary.authErrors.isNotEmpty()) {
                val statuses = summary.authErrors.map { it.first }
                if (statuses.all { it == 401 }) {
                    throw ProviderProbeException(strings.get(R.string.client_error_antigravity_session_expired), isAuthError = true, statusCode = 401)
                }
                val detail = summary.authErrors.firstNotNullOfOrNull { it.second }
                    ?.take(160)
                    ?.takeIf { it.isNotBlank() }
                    ?.let { " $it" }
                    .orEmpty()
                throw ProviderProbeException(
                    strings.get(
                        R.string.client_error_antigravity_quota_http_format,
                        statuses.distinct().joinToString("/"),
                        detail,
                    ).trimEnd(),
                    isAuthError = true,
                    statusCode = statuses.first(),
                )
            }

            val groups = collectSummaryGroups(summaryBodies)
            val summaryLines = parseSummaryBuckets(groups)
            val hasSessionSummary = summaryLines.any { it.label == "Session" }
            val hasWeeklySummary = summaryLines.any { it.label == "Weekly" }
            val hasClaudeSummary = summaryLines.any { it.label == "Claude" }
            val hasClaudeWeeklySummary = summaryLines.any { it.label == "Claude Weekly" }
            val needsClaudeBackfill = !hasClaudeSummary && hasClaudeWeeklySummary
            val lines = summaryLines.toMutableList()
            val fallbackLines = if (lines.isEmpty() || !hasSessionSummary || needsClaudeBackfill) {
                val modelsObj = fetchAvailableModels(authHeaders, modelHosts, resolvedProjectId)
                if (modelsObj != null) {
                    parseLegacyModels(
                        modelsObj,
                        nowMs,
                        hasWeekly = hasWeeklySummary,
                        hasClaudeWeekly = hasClaudeWeeklySummary,
                    )
                } else if (summaryBodies.isNotEmpty()) {
                    fetchUserQuotaBuckets(authHeaders, modelHosts, resolvedProjectId)?.let { buckets ->
                        parseUserQuotaBuckets(
                            buckets,
                            nowMs,
                            hasWeekly = hasWeeklySummary,
                            hasClaudeWeekly = hasClaudeWeeklySummary,
                        )
                    }.orEmpty()
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }
            if (lines.isEmpty()) {
                // Fallback to legacy fetchAvailableModels / retrieveUserQuota
                lines += fallbackLines
            } else {
                if (!hasSessionSummary) {
                    // The summary has no usable Gemini 5h bucket; backfill it from per-model quotas.
                    fallbackLines.firstOrNull { it.label == "Session" }?.let {
                        lines.add(0, it)
                    } ?: fallbackLines.firstOrNull { it.label == "Weekly" }?.let {
                        lines.add(0, it)
                    }
                }
                if (needsClaudeBackfill) {
                    // The summary has 3p-weekly but omitted 3p-5h; backfill Claude & GPT 5h if within guard.
                    fallbackLines.firstOrNull { it.label == "Claude" }?.let { claudeLine ->
                        val insertIdx = lines.indexOfFirst { it.label == "Claude Weekly" }
                        if (insertIdx >= 0) lines.add(insertIdx, claudeLine) else lines.add(claudeLine)
                    }
                }
            }
            if (lines.isEmpty()) throw ProviderProbeException(strings.get(R.string.client_error_antigravity_quota_missing))
            ProbeResult(plan = plan, lines = lines, updatedSecret = updated)
        }
    }

    private suspend fun fetchAvailableModels(
        headers: Map<String, String>,
        hosts: List<String>,
        projectId: String?,
    ): JsonObject? {
        val primaryBody = if (projectId != null) {
            buildJsonObject { put("project", projectId) }.toString()
        } else {
            "{}"
        }
        val refusedHosts = mutableListOf<String>()
        for (h in hosts) {
            val r = runCatchingCancellable {
                ProviderHttpSupport.postJson(http, "$h/v1internal:fetchAvailableModels", primaryBody, headers, strings = strings)
            }.getOrNull() ?: continue
            if (r.statusCode == 401 || r.statusCode == 403) {
                refusedHosts += h
                continue
            }
            if (r.statusCode in 200..299) {
                val modelsObj = ProviderHttpSupport.tryParseObject(r.bodyText)?.objOrNull("models")
                if (modelsObj != null) return modelsObj
            }
        }
        if (refusedHosts.isNotEmpty() && primaryBody != "{}") {
            for (h in refusedHosts) {
                val r = runCatchingCancellable {
                    ProviderHttpSupport.postJson(http, "$h/v1internal:fetchAvailableModels", "{}", headers, strings = strings)
                }.getOrNull() ?: continue
                if (r.statusCode in 200..299) {
                    val modelsObj = ProviderHttpSupport.tryParseObject(r.bodyText)?.objOrNull("models")
                    if (modelsObj != null) return modelsObj
                }
            }
        }
        return null
    }

    private suspend fun fetchUserQuotaBuckets(
        headers: Map<String, String>,
        hosts: List<String>,
        projectId: String?,
    ): kotlinx.serialization.json.JsonArray? {
        val primaryBody = if (projectId != null) {
            buildJsonObject { put("project", projectId) }.toString()
        } else {
            "{}"
        }
        val refusedHosts = mutableListOf<String>()
        for (h in hosts) {
            val r = runCatchingCancellable {
                ProviderHttpSupport.postJson(http, "$h/v1internal:retrieveUserQuota", primaryBody, headers, strings = strings)
            }.getOrNull() ?: continue
            if (r.statusCode == 401 || r.statusCode == 403) {
                refusedHosts += h
                continue
            }
            if (r.statusCode in 200..299) {
                val parsed = ProviderHttpSupport.tryParseObject(r.bodyText)
                val buckets = parsed?.objOrNull("response")?.arrOrNull("buckets") ?: parsed?.arrOrNull("buckets")
                if (buckets != null) return buckets
            }
        }
        if (refusedHosts.isNotEmpty() && primaryBody != "{}") {
            for (h in refusedHosts) {
                val r = runCatchingCancellable {
                    ProviderHttpSupport.postJson(http, "$h/v1internal:retrieveUserQuota", "{}", headers, strings = strings)
                }.getOrNull() ?: continue
                if (r.statusCode in 200..299) {
                    val parsed = ProviderHttpSupport.tryParseObject(r.bodyText)
                    val buckets = parsed?.objOrNull("response")?.arrOrNull("buckets") ?: parsed?.arrOrNull("buckets")
                    if (buckets != null) return buckets
                }
            }
        }
        return null
    }

    private data class SummaryBucket(
        val bucketId: String,
        val window: String?,
        val remainingFraction: Double?,
        val resetsAtMs: Long?,
        val disabled: Boolean,
    )

    private data class SummaryGroup(
        val displayName: String?,
        val buckets: List<SummaryBucket>,
    )

    private data class SummaryFetchResult(
        val bodies: List<JsonObject>,
        val authErrors: List<Pair<Int, String?>>,
    )

    private fun summaryAuthErrorDetail(body: String): String? =
        ProviderHttpSupport.tryParseObject(body)
            ?.let { it.objOrNull("error")?.strOrNull("message") ?: it.strOrNull("message") }

    private suspend fun fetchSummaryResponses(
        hosts: List<String>,
        requestBody: String,
        headers: Map<String, String>,
    ): SummaryFetchResult {
        val bodies = mutableListOf<JsonObject>()
        val authErrors = mutableListOf<Pair<Int, String?>>()
        val refusedHosts = mutableListOf<String>()
        var complete = false
        for (h in hosts) {
            val r = runCatchingCancellable { ProviderHttpSupport.postJson(http, "$h/v1internal:retrieveUserQuotaSummary", requestBody, headers, strings = strings) }.getOrNull() ?: continue
            if (r.statusCode == 401 || r.statusCode == 403) {
                authErrors += r.statusCode to summaryAuthErrorDetail(r.bodyText)
                refusedHosts += h
                continue
            }
            if (r.statusCode in 200..299) {
                ProviderHttpSupport.tryParseObject(r.bodyText)?.let {
                    bodies += it
                    if (isCompleteSummary(bodies)) complete = true
                }
            }
            if (complete) break
        }
        // The project can be what the host rejects: ask the refused hosts once more without it.
        if (bodies.isEmpty() && refusedHosts.isNotEmpty() && requestBody != "{}") {
            authErrors.clear()
            for (h in refusedHosts) {
                val r = runCatchingCancellable { ProviderHttpSupport.postJson(http, "$h/v1internal:retrieveUserQuotaSummary", "{}", headers, strings = strings) }.getOrNull() ?: continue
                if (r.statusCode == 401 || r.statusCode == 403) {
                    authErrors += r.statusCode to summaryAuthErrorDetail(r.bodyText)
                    continue
                }
                if (r.statusCode in 200..299) {
                    val body = ProviderHttpSupport.tryParseObject(r.bodyText)
                    if (body != null) {
                        bodies += body
                        if (isCompleteSummary(bodies)) break
                    }
                }
            }
        }
        return SummaryFetchResult(bodies, authErrors)
    }

    private fun collectSummaryGroups(bodies: List<JsonObject>): List<SummaryGroup> {
        val grouped = linkedMapOf<String?, MutableList<SummaryBucket>>()
        for (body in bodies) {
            val groupArray = body.objOrNull("response")?.arrOrNull("groups") ?: body.arrOrNull("groups") ?: continue
            for (gEl in groupArray) {
                val group = gEl as? JsonObject ?: continue
                val buckets = group.arrOrNull("buckets") ?: continue
                val displayName = group.strOrNull("displayName")
                val target = grouped.getOrPut(displayName) { mutableListOf() }
                for (bEl in buckets) {
                    val b = bEl as? JsonObject ?: continue
                    val bucketId = b.strOrNull("bucketId") ?: continue
                    if (displayName == ARGON_GROUP_NAME && target.any { it.bucketId == bucketId }) continue
                    target += SummaryBucket(
                        bucketId = bucketId,
                        window = b.strOrNull("window"),
                        remainingFraction = b.doubleOrNull("remainingFraction")?.coerceIn(0.0, 1.0),
                        resetsAtMs = ProviderHttpSupport.parseDateMs(b["resetTime"]),
                        disabled = b.boolOrNull("disabled") == true,
                    )
                }
            }
        }
        return grouped.map { (displayName, buckets) -> SummaryGroup(displayName, buckets) }
    }

    private fun isUsableSharedBucket(bucket: SummaryBucket): Boolean {
        if (bucket.disabled) return false
        if (bucket.remainingFraction == null) return bucket.resetsAtMs != null
        return true
    }

    private fun isConsumedOrTimed(rem: Double, resetsAtMs: Long?): Boolean =
        rem < 1.0 || resetsAtMs != null

    private fun poolSharedBuckets(groups: List<SummaryGroup>): Map<String, Pair<Double, Long?>> {
        val pooled = linkedMapOf<String, Pair<Double, Long?>>()
        for (group in groups) {
            if (group.displayName == ARGON_GROUP_NAME) continue
            for (bucket in group.buckets) {
                if (SUMMARY_BUCKET_SPECS.none { it.first == bucket.bucketId }) continue
                if (!isUsableSharedBucket(bucket)) continue
                // An exhausted bucket omits remainingFraction entirely; treat it as 0.0.
                val rem = bucket.remainingFraction ?: 0.0
                val existing = pooled[bucket.bucketId]
                if (existing == null ||
                    (!isConsumedOrTimed(existing.first, existing.second) && isConsumedOrTimed(rem, bucket.resetsAtMs))
                ) {
                    pooled[bucket.bucketId] = rem to bucket.resetsAtMs
                }
            }
        }
        return pooled
    }

    private fun isCompleteSummary(bodies: List<JsonObject>): Boolean {
        val pooled = poolSharedBuckets(collectSummaryGroups(bodies))
        return SUMMARY_BUCKET_SPECS.all { pooled.containsKey(it.first) }
    }

    private fun parseSummaryBuckets(groups: List<SummaryGroup>): List<MetricLine> {
        val pooled = poolSharedBuckets(groups)
        var argonLine: MetricLine? = null

        for (group in groups) {
            if (group.displayName == ARGON_GROUP_NAME && argonLine == null && group.buckets.size == 1) {
                val bucket = group.buckets.first()
                val recognizedBucket = SUMMARY_BUCKET_SPECS.any { it.first == bucket.bucketId }
                if (!recognizedBucket && bucket.window == "weekly" && !bucket.disabled) {
                    // Protobuf-JSON omits scalar fields at their default value 0: a missing
                    // remainingFraction means 0% remaining (100% used), not "no data".
                    val rem = bucket.remainingFraction ?: 0.0
                    argonLine = MetricLine.Progress(
                        label = "Argon Weekly",
                        used = round((1.0 - rem) * 100.0),
                        limit = 100.0,
                        format = MetricFormat.Percent,
                        resetsAtMs = bucket.resetsAtMs,
                        periodDurationMs = 7L * 24L * 3600_000L,
                        period = "weekly",
                        scope = "detail",
                    )
                }
            }
        }

        val result = mutableListOf<MetricLine>()
        SUMMARY_BUCKET_SPECS.forEachIndexed { idx, (bucketId, label, periodMs) ->
            val entry = pooled[bucketId] ?: return@forEachIndexed
            result += MetricLine.Progress(
                label = label,
                used = round((1.0 - entry.first) * 100.0),
                limit = 100.0,
                format = MetricFormat.Percent,
                resetsAtMs = entry.second,
                periodDurationMs = periodMs,
                primaryOrder = if (idx < 2) idx + 1 else null,
                period = if (periodMs >= 7L * 24L * 3600_000L) "weekly" else null,
                scope = if (label == "Claude" || label == "Claude Weekly") "detail" else "overview",
            )
        }
        if (argonLine != null) {
            val claudeIdx = result.indexOfFirst { it.label.startsWith("Claude") }
            if (claudeIdx >= 0) result.add(claudeIdx, argonLine) else result.add(argonLine)
        }
        return result
    }

    private fun parseLegacyModels(
        modelsObj: JsonObject,
        nowMs: Long,
        hasWeekly: Boolean,
        hasClaudeWeekly: Boolean,
    ): List<MetricLine> {
        var minGeminiRem: Double? = null
        var geminiReset: Long? = null
        var minClaudeRem: Double? = null
        var claudeReset: Long? = null
        for ((key, el) in modelsObj) {
            val m = el as? JsonObject ?: continue
            if (m.boolOrNull("isInternal") == true) continue
            val modelId = m.strOrNull("model") ?: key
            if (modelId in CC_MODEL_BLACKLIST) continue
            val displayName = m.strOrNull("displayName") ?: m.strOrNull("label") ?: continue
            val label = displayName.lowercase()
            if ("image" in label) continue
            if (isArgonModel(label, modelId)) continue
            val q = m.objOrNull("quotaInfo") ?: continue
            // Protobuf-JSON omits scalar fields at their default value 0: a quotaInfo without
            // remainingFraction is an exhausted model (0% remaining = 100% used), not no data.
            val rem = (q.doubleOrNull("remainingFraction") ?: 0.0).coerceIn(0.0, 1.0)
            val rst = ProviderHttpSupport.parseDateMs(q["resetTime"])
            if ("gemini" in label) {
                if (minGeminiRem == null || rem < minGeminiRem) {
                    minGeminiRem = rem
                    geminiReset = rst
                }
            } else {
                if (minClaudeRem == null || rem < minClaudeRem) {
                    minClaudeRem = rem
                    claudeReset = rst
                }
            }
        }
        return buildLegacyQuotaLines(
            minGeminiRem = minGeminiRem,
            geminiReset = geminiReset,
            minClaudeRem = minClaudeRem,
            claudeReset = claudeReset,
            nowMs = nowMs,
            hasWeekly = hasWeekly,
            hasClaudeWeekly = hasClaudeWeekly,
        )
    }

    private fun parseUserQuotaBuckets(
        buckets: kotlinx.serialization.json.JsonArray,
        nowMs: Long,
        hasWeekly: Boolean,
        hasClaudeWeekly: Boolean,
    ): List<MetricLine> {
        var minGeminiRem: Double? = null
        var geminiReset: Long? = null
        var minClaudeRem: Double? = null
        var claudeReset: Long? = null
        for (el in buckets) {
            val b = el as? JsonObject ?: continue
            val modelId = b.strOrNull("modelId") ?: continue
            if (modelId in CC_MODEL_BLACKLIST) continue
            val label = modelId.lowercase()
            if ("image" in label) continue
            if (isArgonModel(label, modelId)) continue
            val rem = b.doubleOrNull("remainingFraction")?.coerceIn(0.0, 1.0)
            val rst = ProviderHttpSupport.parseDateMs(b["resetTime"])
            if (rem == null && rst == null) continue
            val effectiveRem = rem ?: 0.0
            if ("gemini" in label) {
                if (minGeminiRem == null || effectiveRem < minGeminiRem) {
                    minGeminiRem = effectiveRem
                    geminiReset = rst
                }
            } else {
                if (minClaudeRem == null || effectiveRem < minClaudeRem) {
                    minClaudeRem = effectiveRem
                    claudeReset = rst
                }
            }
        }
        return buildLegacyQuotaLines(
            minGeminiRem = minGeminiRem,
            geminiReset = geminiReset,
            minClaudeRem = minClaudeRem,
            claudeReset = claudeReset,
            nowMs = nowMs,
            hasWeekly = hasWeekly,
            hasClaudeWeekly = hasClaudeWeekly,
        )
    }

    private fun buildLegacyQuotaLines(
        minGeminiRem: Double?,
        geminiReset: Long?,
        minClaudeRem: Double?,
        claudeReset: Long?,
        nowMs: Long,
        hasWeekly: Boolean,
        hasClaudeWeekly: Boolean,
    ): List<MetricLine> = buildList {
        minGeminiRem?.let { rem ->
            val used = round((1.0 - rem) * 100.0)
            // A resetTime beyond 5.5h is the weekly-limited effective quota, not the 5h window.
            if (geminiReset != null && geminiReset - nowMs > SESSION_WINDOW_GUARD_MS) {
                if (!hasWeekly) {
                    add(
                        MetricLine.Progress(
                            label = "Weekly",
                            used = used,
                            limit = 100.0,
                            format = MetricFormat.Percent,
                            resetsAtMs = geminiReset,
                            periodDurationMs = 7L * 24L * 3600_000L,
                            primaryOrder = 2,
                            period = "weekly",
                            scope = "overview",
                        ),
                    )
                }
            } else {
                add(MetricLine.Progress("Session", used, 100.0, MetricFormat.Percent, geminiReset, 5L * 3600_000L, primaryOrder = 1))
            }
        }
        minClaudeRem?.let { rem ->
            val used = round((1.0 - rem) * 100.0)
            if (claudeReset != null && claudeReset - nowMs > SESSION_WINDOW_GUARD_MS) {
                if (!hasClaudeWeekly) {
                    add(
                        MetricLine.Progress(
                            label = "Claude Weekly",
                            used = used,
                            limit = 100.0,
                            format = MetricFormat.Percent,
                            resetsAtMs = claudeReset,
                            periodDurationMs = 7L * 24L * 3600_000L,
                            period = "weekly",
                            scope = "detail",
                        ),
                    )
                }
            } else {
                add(MetricLine.Progress("Claude", used, 100.0, MetricFormat.Percent, claudeReset, 5L * 3600_000L, scope = "detail"))
            }
        }
    }

    private fun isArgonModel(label: String, modelId: String): Boolean {
        if (modelId == "MODEL_PLACEHOLDER_M421") return true
        return listOf(label, modelId).any { value ->
            val normalized = value.lowercase().replace(" ", "-")
            normalized == "gemini-4-argon" || normalized.startsWith("gemini-4-argon-")
        }
    }

    private companion object {
        const val ARGON_GROUP_NAME = "Gemini 4 Argon"
        const val SESSION_WINDOW_GUARD_MS = 19_800_000L
        val CC_MODEL_BLACKLIST = setOf(
            "MODEL_CHAT_20706",
            "MODEL_CHAT_23310",
            "MODEL_GOOGLE_GEMINI_2_5_FLASH",
            "MODEL_GOOGLE_GEMINI_2_5_FLASH_THINKING",
            "MODEL_GOOGLE_GEMINI_2_5_FLASH_LITE",
            "MODEL_GOOGLE_GEMINI_2_5_PRO",
            "MODEL_PLACEHOLDER_M19",
            "MODEL_PLACEHOLDER_M9",
            "MODEL_PLACEHOLDER_M12",
        )
        val SUMMARY_BUCKET_SPECS = listOf(
            Triple("gemini-5h", "Session", 5L * 3600_000L),
            Triple("gemini-weekly", "Weekly", 7L * 24L * 3600_000L),
            Triple("3p-5h", "Claude", 5L * 3600_000L),
            Triple("3p-weekly", "Claude Weekly", 7L * 24L * 3600_000L),
        )
        val PAID_TIER_PLANS = mapOf(
            "g1-pro-tier" to "Google AI Pro",
            "g1-ultra-tier" to "Google AI Ultra",
            "g1-ultra-lite-tier" to "Google AI Ultra Lite",
        )
    }

    private fun readPlanName(assist: JsonObject?): String? {
        val root = assist?.objOrNull("response") ?: assist
        root?.objOrNull("paidTier")?.strOrNull("name")?.let { return it }
        root?.objOrNull("paidTier")?.strOrNull("id")?.let { id -> PAID_TIER_PLANS[id]?.let { return it } }
        root?.objOrNull("currentTier")?.strOrNull("name")?.let { return it }
        root?.objOrNull("currentTier")?.strOrNull("id")?.let { id -> PAID_TIER_PLANS[id]?.let { return it } }
        return null
    }

    private suspend fun refreshGoogleToken(secret: AccountSecret): AccountSecret {
        val clientId = oauthClientIdProvider().trim()
        val clientSecret = oauthClientSecretProvider().trim()
        if (clientId.isBlank() || clientSecret.isBlank()) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_antigravity_oauth_unconfigured),
                isAuthError = true,
            )
        }
        val parts = secret.refreshToken.split('|')
        val cleanRefresh = parts.firstOrNull()?.trim().orEmpty()
        val embeddedProject = parts.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }
            ?: parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        val oauthUrl = overrides.resolve("google-oauth", AntigravityOAuthConfig.DEFAULT_OAUTH_BASE_URL) + "/token"
        val form = "client_id=${URLEncoder.encode(clientId, "UTF-8")}" +
            "&client_secret=${URLEncoder.encode(clientSecret, "UTF-8")}" +
            "&refresh_token=${URLEncoder.encode(cleanRefresh, "UTF-8")}" +
            "&grant_type=refresh_token"
        val resp = ProviderHttpSupport.postForm(http, oauthUrl, form, strings = strings)
        if (resp.statusCode == 400 || resp.statusCode == 401 || resp.statusCode == 403) {
            throw ProviderProbeException(strings.get(R.string.client_error_google_refresh_token_invalid), isAuthError = true)
        }
        if (resp.statusCode !in 200..299) throw ProviderProbeException(strings.get(R.string.client_error_google_token_refresh_http_format, resp.statusCode))
        val obj = ProviderHttpSupport.tryParseObject(resp.bodyText) ?: throw ProviderProbeException(strings.get(R.string.client_error_google_token_refresh_invalid))
        val access = obj.strOrNull("access_token") ?: throw ProviderProbeException(strings.get(R.string.client_error_google_token_refresh_no_access_token))
        val rotatedRefresh = obj.strOrNull("refresh_token") ?: cleanRefresh
        val exp = (obj.longOrNull("expires_in") ?: 3600L) * 1000L + System.currentTimeMillis()
        return secret.copy(
            accessToken = access,
            refreshToken = rotatedRefresh,
            expiresAtMs = exp,
            accountId = secret.accountId.ifBlank { embeddedProject.orEmpty() },
        )
    }
}
