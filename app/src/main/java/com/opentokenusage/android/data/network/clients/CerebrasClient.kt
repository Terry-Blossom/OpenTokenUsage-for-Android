package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.HttpResponseData
import com.opentokenusage.android.data.network.ProviderErrorKind
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.arrOrNull
import com.opentokenusage.android.data.network.boolOrNull
import com.opentokenusage.android.data.network.longOrNull
import com.opentokenusage.android.data.network.objOrNull
import com.opentokenusage.android.data.network.strOrNull
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class CerebrasClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {

    private data class CacheKey(
        val baseUrl: String,
        val orgId: String,
    )

    private data class CachedMetadata(
        val billingIdHash: String,
        val balanceSummaryHash: String,
        val cusId: String?,
    )

    private class StaleActionException(val causeError: ProviderProbeException) : RuntimeException(causeError.message)

    private val metadataCache = ConcurrentHashMap<CacheKey, CachedMetadata>()

    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val cookieHeader = normalizeCookieHeader(secret.sessionCookie)
            ?: throw ProviderProbeException(
                strings.get(R.string.client_error_cerebras_cookie_missing),
                isAuthError = true,
            )

        val base = overrides.resolve("cerebras", DEFAULT_BASE_URL).trimEnd('/')
        val orgId = fetchOrganizationId(base, cookieHeader)
        val cacheKey = CacheKey(baseUrl = base, orgId = orgId)
        val cached = metadataCache[cacheKey]

        if (cached != null && !cached.cusId.isNullOrBlank()) {
            try {
                return fetchCreditBalance(base, orgId, cookieHeader, cached.balanceSummaryHash, cached.cusId, allowStaleRetry = true)
            } catch (_: StaleActionException) {
                metadataCache.remove(cacheKey)
            }
        }

        val hashes = discoverActionHashes(base, orgId, cookieHeader)
        val cusId = fetchCustomerBillingId(base, orgId, cookieHeader, hashes.first)
        metadataCache[cacheKey] = CachedMetadata(
            billingIdHash = hashes.first,
            balanceSummaryHash = hashes.second,
            cusId = cusId,
        )
        return fetchCreditBalance(base, orgId, cookieHeader, hashes.second, cusId, allowStaleRetry = false)
    }

    private suspend fun fetchOrganizationId(base: String, cookieHeader: String): String {
        val payload = buildJsonObject {
            put("query", LIST_MY_ORGANIZATIONS_QUERY)
            put("variables", buildJsonObject {})
        }.toString()

        val resp = ProviderHttpSupport.postJson(
            client = http,
            url = "$base/api/graphql",
            bodyJson = payload,
            headers = mapOf(
                "Accept" to "application/json",
                "Cookie" to cookieHeader,
                "Origin" to base,
                "Referer" to "$base/platform",
            ),
            strings = strings,
        )
        checkCommonHttpStatus(resp, expectStructuredResponse = true)

        val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_cerebras_parse))

        root.arrOrNull("errors")?.let { errors ->
            val hasAuthIssue = errors.any { element ->
                val obj = element as? JsonObject ?: return@any false
                val message = obj.strOrNull("message")?.lowercase().orEmpty()
                val code = obj.objOrNull("extensions")?.strOrNull("code")?.lowercase().orEmpty()
                AUTH_ERROR_MARKERS.any { it in message || it in code }
            }
            if (hasAuthIssue) {
                throwAuthExpired(resp.statusCode)
            }
        }

        val orgs = root.objOrNull("data")?.arrOrNull("ListMyOrganizations")
            ?: throw ProviderProbeException(strings.get(R.string.client_error_cerebras_org_missing))

        val candidates = orgs.mapNotNull { it as? JsonObject }
            .mapNotNull { obj ->
                val id = obj.strOrNull("id")?.takeIf { ORG_ID_REGEX.matches(it) } ?: return@mapNotNull null
                val state = obj.strOrNull("state").orEmpty()
                id to state
            }

        val selected = candidates.firstOrNull { (_, state) -> state.equals("ACTIVE", ignoreCase = true) }
            ?: candidates.firstOrNull()
            ?: throw ProviderProbeException(strings.get(R.string.client_error_cerebras_org_missing))

        return selected.first
    }

    private suspend fun discoverActionHashes(
        base: String,
        orgId: String,
        cookieHeader: String,
    ): Pair<String, String> {
        val pageUrl = "$base/platform/$orgId"
        val htmlResp = ProviderHttpSupport.get(
            client = http,
            url = pageUrl,
            headers = mapOf(
                "Accept" to "text/html,application/xhtml+xml",
                "Cookie" to cookieHeader,
                "Referer" to "$base/platform",
            ),
            strings = strings,
        )
        checkCommonHttpStatus(htmlResp, expectStructuredResponse = false)

        val chunkUrls = extractChunkUrls(base, htmlResp.bodyText)
        if (chunkUrls.isEmpty()) {
            throw ProviderProbeException(strings.get(R.string.client_error_cerebras_action_missing))
        }

        var billingIdHash: String? = null
        var balanceSummaryHash: String? = null

        for (chunkUrl in chunkUrls) {
            val jsResp = ProviderHttpSupport.get(
                client = http,
                url = chunkUrl,
                headers = mapOf(
                    "Accept" to "*/*",
                    "Cookie" to cookieHeader,
                    "Referer" to pageUrl,
                ),
                strings = strings,
            )
            checkCommonHttpStatus(jsResp, expectStructuredResponse = false, throwOnNon2xx = false)
            if (jsResp.statusCode !in 200..299) continue

            for (match in SERVER_REFERENCE_REGEX.findAll(jsResp.bodyText)) {
                val hash = match.groupValues[1]
                when (match.groupValues[2]) {
                    ACTION_GET_CUSTOMER_BILLING_ID -> if (billingIdHash == null) billingIdHash = hash
                    ACTION_GET_CREDIT_BALANCE_SUMMARY -> if (balanceSummaryHash == null) balanceSummaryHash = hash
                }
            }
            if (billingIdHash != null && balanceSummaryHash != null) {
                return billingIdHash to balanceSummaryHash
            }
        }

        throw ProviderProbeException(strings.get(R.string.client_error_cerebras_action_missing))
    }

    private suspend fun fetchCustomerBillingId(
        base: String,
        orgId: String,
        cookieHeader: String,
        actionHash: String,
    ): String {
        val body = buildJsonArray { add(orgId) }.toString()
        val resp = postServerAction(base, orgId, cookieHeader, actionHash, body)
        checkCommonHttpStatus(resp, expectStructuredResponse = true)

        checkActionAuthFailure(resp.bodyText, resp.statusCode)

        val flightLine = findFlightPayloadLine(resp.bodyText)
        val fromJsonString = flightLine
            ?.let { runCatching { ProviderHttpSupport.json.parseToJsonElement(it) as? JsonPrimitive }.getOrNull() }
            ?.contentOrNull
            ?.trim()
            ?.takeIf { CUS_ID_REGEX.matches(it) }

        return fromJsonString
            ?: CUS_ID_FALLBACK_REGEX.find(flightLine ?: resp.bodyText)?.groupValues?.get(1)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_cerebras_customer_missing))
    }

    private suspend fun fetchCreditBalance(
        base: String,
        orgId: String,
        cookieHeader: String,
        actionHash: String,
        cusId: String,
        allowStaleRetry: Boolean,
    ): ProbeResult {
        val body = buildJsonArray { add(cusId) }.toString()
        val resp = try {
            postServerAction(base, orgId, cookieHeader, actionHash, body)
        } catch (e: ProviderProbeException) {
            throw e
        }

        if (isCloudflareChallenge(resp)) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_cerebras_cloudflare),
                isAuthError = false,
                statusCode = resp.statusCode,
            )
        }
        if (resp.statusCode == 401 || resp.statusCode == 403) {
            throwAuthExpired(resp.statusCode)
        }
        if (resp.statusCode == 429) {
            throwRateLimit(resp)
        }
        if (looksLikeHtmlDocument(resp.bodyText)) {
            throwAuthExpired(resp.statusCode)
        }
        if (allowStaleRetry && isLikelyStaleActionResponse(resp)) {
            throw StaleActionException(
                ProviderProbeException(
                    strings.get(R.string.client_error_fetch_http_format, PROVIDER_NAME, resp.statusCode),
                    statusCode = resp.statusCode,
                ),
            )
        }
        if (resp.statusCode !in 200..299) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_fetch_http_format, PROVIDER_NAME, resp.statusCode),
                statusCode = resp.statusCode,
            )
        }

        val payloadJson = findFlightObjectPayload(resp.bodyText)
            ?: run {
                val err = ProviderProbeException(strings.get(R.string.client_error_cerebras_parse))
                if (allowStaleRetry) throw StaleActionException(err) else throw err
            }

        val ok = payloadJson.boolOrNull("ok")
        if (ok == false) {
            val errorText = payloadJson.strOrNull("error")?.lowercase().orEmpty()
            if (AUTH_ERROR_MARKERS.any { it in errorText }) {
                throwAuthExpired(resp.statusCode)
            }
            val err = ProviderProbeException(strings.get(R.string.client_error_cerebras_parse))
            if (allowStaleRetry) throw StaleActionException(err) else throw err
        }

        val data = payloadJson.objOrNull("data")
        val available = data?.longOrNull("available")
            ?: run {
                val err = ProviderProbeException(strings.get(R.string.client_error_cerebras_parse))
                if (allowStaleRetry) throw StaleActionException(err) else throw err
            }

        val ledger = data.longOrNull("ledger")
        val lines = mutableListOf<MetricLine>(
            MetricLine.Text(
                label = strings.get(R.string.client_label_balance),
                value = formatUsdCents(available),
            ),
        )
        if (ledger != null && ledger != available) {
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_ledger_balance),
                value = formatUsdCents(ledger),
                scope = "detail",
            )
        }
        return ProbeResult(lines = lines)
    }

    private suspend fun postServerAction(
        base: String,
        orgId: String,
        cookieHeader: String,
        actionHash: String,
        body: String,
    ): HttpResponseData = ProviderHttpSupport.postText(
        client = http,
        url = "$base/platform/$orgId",
        bodyText = body,
        contentType = "text/plain;charset=UTF-8",
        headers = mapOf(
            "Accept" to "text/x-component",
            "Next-Action" to actionHash,
            "Cookie" to cookieHeader,
            "Origin" to base,
            "Referer" to "$base/platform/$orgId",
        ),
        strings = strings,
    )

    private fun checkCommonHttpStatus(
        resp: HttpResponseData,
        expectStructuredResponse: Boolean,
        throwOnNon2xx: Boolean = true,
    ) {
        if (isCloudflareChallenge(resp)) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_cerebras_cloudflare),
                isAuthError = false,
                statusCode = resp.statusCode,
            )
        }
        if (resp.statusCode == 401 || resp.statusCode == 403) {
            throwAuthExpired(resp.statusCode)
        }
        if (resp.statusCode == 429) {
            throwRateLimit(resp)
        }
        if (expectStructuredResponse && looksLikeHtmlDocument(resp.bodyText)) {
            throwAuthExpired(resp.statusCode)
        }
        if (throwOnNon2xx && resp.statusCode !in 200..299) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_fetch_http_format, PROVIDER_NAME, resp.statusCode),
                statusCode = resp.statusCode,
            )
        }
    }

    private fun checkActionAuthFailure(bodyText: String, statusCode: Int) {
        val obj = findFlightObjectPayload(bodyText) ?: return
        if (obj.boolOrNull("ok") == false) {
            val errorText = obj.strOrNull("error")?.lowercase().orEmpty()
            if (AUTH_ERROR_MARKERS.any { it in errorText }) {
                throwAuthExpired(statusCode)
            }
        }
    }

    private fun isCloudflareChallenge(resp: HttpResponseData): Boolean {
        if (!resp.firstHeader("cf-mitigated").isNullOrBlank()) return true
        if (resp.statusCode != 403 && resp.statusCode != 503) return false
        val body = resp.bodyText.lowercase()
        return CLOUDFLARE_MARKERS.any { it in body }
    }

    private fun isLikelyStaleActionResponse(resp: HttpResponseData): Boolean {
        if (resp.statusCode == 404 || resp.statusCode == 400) return true
        val lower = resp.bodyText.lowercase()
        if (resp.statusCode in 500..599 && STALE_ACTION_MARKERS.any { it in lower }) return true
        if (resp.statusCode in 200..299 && resp.bodyText.lineSequence().any { it.trimStart().startsWith("1:E") }) {
            return true
        }
        return false
    }

    private fun looksLikeHtmlDocument(bodyText: String): Boolean {
        val head = bodyText.trimStart().take(64).lowercase()
        return head.startsWith("<!doctype html") || head.startsWith("<html")
    }

    private fun extractChunkUrls(base: String, html: String): List<String> {
        val baseHttpUrl = base.toHttpUrlOrNull()
        val seen = LinkedHashSet<String>()
        for (match in SCRIPT_SRC_REGEX.findAll(html)) {
            val rawSrc = match.groupValues[1].trim()
            val resolved = if (rawSrc.startsWith("/")) {
                "$base$rawSrc"
            } else {
                val parsed = rawSrc.toHttpUrlOrNull() ?: continue
                if (baseHttpUrl != null &&
                    (parsed.scheme != baseHttpUrl.scheme ||
                        parsed.host != baseHttpUrl.host ||
                        parsed.port != baseHttpUrl.port)
                ) {
                    continue
                }
                rawSrc
            }
            seen += resolved
        }
        return seen.toList()
    }

    private fun findFlightPayloadLine(bodyText: String): String? {
        for (rawLine in bodyText.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("1:")) {
                return line.removePrefix("1:").trim()
            }
        }
        return null
    }

    private fun findFlightObjectPayload(bodyText: String): JsonObject? {
        val preferred = findFlightPayloadLine(bodyText)
        if (preferred != null && !preferred.startsWith("E")) {
            ProviderHttpSupport.tryParseObject(preferred)?.let { return it }
        }
        for (rawLine in bodyText.lineSequence()) {
            val line = rawLine.trim()
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) continue
            val prefix = line.substring(0, colonIdx)
            if (prefix.all { it.isDigit() }) {
                val candidate = line.substring(colonIdx + 1).trim()
                val obj = ProviderHttpSupport.tryParseObject(candidate) ?: continue
                if (obj.containsKey("ok") || obj.containsKey("data")) {
                    return obj
                }
            }
        }
        return null
    }

    private fun normalizeCookieHeader(raw: String): String? {
        val cleaned = COOKIE_PREFIX_REGEX.replaceFirst(raw.trim(), "").trim()
        if (cleaned.isEmpty()) return null
        return if ('=' in cleaned) cleaned else "authjs.session-token=$cleaned"
    }

    private fun formatUsdCents(cents: Long): String {
        val dollars = cents / 100.0
        return if (cents < 0L) {
            String.format(Locale.US, "-$%.2f", -dollars)
        } else {
            String.format(Locale.US, "$%.2f", dollars)
        }
    }

    private fun throwAuthExpired(statusCode: Int): Nothing {
        throw ProviderProbeException(
            message = strings.get(R.string.client_error_cerebras_auth_expired),
            isAuthError = true,
            statusCode = statusCode.takeIf { it in 400..599 },
            errorKind = ProviderErrorKind.AUTH,
        )
    }

    private fun throwRateLimit(resp: HttpResponseData): Nothing {
        throw ProviderProbeException(
            message = strings.get(R.string.client_error_rate_limited_format, PROVIDER_NAME),
            isAuthError = false,
            retryAfterMs = ProviderHttpSupport.parseRetryAfterMs(resp.firstHeader("Retry-After")),
            statusCode = 429,
        )
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://cloud.cerebras.ai"
        private const val PROVIDER_NAME = "Cerebras"
        private const val ACTION_GET_CUSTOMER_BILLING_ID = "getCustomerBillingId"
        private const val ACTION_GET_CREDIT_BALANCE_SUMMARY = "getCreditBalanceSummary"
        private const val LIST_MY_ORGANIZATIONS_QUERY =
            "query ListMyOrganizations { ListMyOrganizations { id name organizationType state __typename } }"

        private val COOKIE_PREFIX_REGEX = Regex("""^cookie:\s*""", RegexOption.IGNORE_CASE)
        private val ORG_ID_REGEX = Regex("""^[A-Za-z0-9_-]+$""")
        private val CUS_ID_REGEX = Regex("""^cus_[A-Za-z0-9]+$""")
        private val CUS_ID_FALLBACK_REGEX = Regex("""(cus_[A-Za-z0-9]+)""")
        private val SCRIPT_SRC_REGEX = Regex(
            """<script[^>]+src=["']((?:https?://[^"']+)?/_next/static/chunks/[^"'?#]+\.js(?:\?[^"']*)?)["']""",
            RegexOption.IGNORE_CASE,
        )
        private val SERVER_REFERENCE_REGEX = Regex(
            """createServerReference\)?\("([a-f0-9]{40,44})",[^)]{0,160}"(getCustomerBillingId|getCreditBalanceSummary)"\)""",
        )

        private val AUTH_ERROR_MARKERS = listOf(
            "unauthorized",
            "unauthenticated",
            "forbidden",
            "expired",
            "session",
        )
        private val CLOUDFLARE_MARKERS = listOf(
            "just a moment",
            "cf-browser-verification",
            "challenge-platform",
        )
        private val STALE_ACTION_MARKERS = listOf(
            "action",
            "not found",
            "server reference",
        )
    }
}
