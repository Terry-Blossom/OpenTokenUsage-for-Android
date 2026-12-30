package com.opentokenusage.android.data.auth

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderErrorKind
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.clients.OpenDesignClient
import com.opentokenusage.android.data.network.longOrNull
import com.opentokenusage.android.data.network.objOrNull
import com.opentokenusage.android.data.network.strOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.util.Locale

data class OpenDesignDeviceAuthorization(
    val deviceId: String,
    val deviceSecret: String,
    val userCode: String,
    val activationUrl: String,
    val pollIntervalSeconds: Int,
    val expiresAtMs: Long,
) {
    override fun toString(): String =
        "OpenDesignDeviceAuthorization(deviceId=$deviceId, userCode=$userCode, pollIntervalSeconds=$pollIntervalSeconds, expiresAtMs=$expiresAtMs, deviceSecret=<redacted>)"
}

sealed interface OpenDesignDevicePollResult {
    data object Pending : OpenDesignDevicePollResult
    data object Denied : OpenDesignDevicePollResult
    data object Expired : OpenDesignDevicePollResult
    data class RetryLater(val retryAfterMs: Long) : OpenDesignDevicePollResult
    data class Approved(
        val controlKey: String,
        val accountLabelHint: String?,
    ) : OpenDesignDevicePollResult {
        override fun toString(): String =
            "Approved(controlKey=<redacted>, accountLabelHint=$accountLabelHint)"
    }
}

/**
 * Client for OpenDesign's official Device Authorization flow.
 *
 * Security invariants:
 * - Only `https://` activation URLs on [ALLOWED_ACTIVATION_HOSTS] with no userinfo/non-443 port are accepted.
 * - `deviceId` is strictly validated before being interpolated into the polling endpoint path.
 * - `runtimeKey` (`sk-amr-...`) returned on approval is discarded immediately and never stored or logged.
 * - Error messages never include `deviceSecret`, `controlKey`, `runtimeKey`, or raw response bodies.
 */
class OpenDesignDeviceAuthClient(
    private val http: OkHttpClient,
    private val baseUrl: String = OpenDesignClient.DEFAULT_BASE_URL,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val allowedActivationHosts: Set<String> = ALLOWED_ACTIVATION_HOSTS,
) {
    private val normalizedBase = baseUrl.trimEnd('/')

    suspend fun startAuthorization(
        host: String = DEFAULT_HOST,
        profile: String = DEFAULT_PROFILE,
        cliVersion: String = "android",
    ): OpenDesignDeviceAuthorization {
        val payload = buildJsonObject {
            put("host", host)
            put("profile", profile)
            put("cliVersion", cliVersion)
        }.toString()

        val resp = ProviderHttpSupport.postJson(
            client = http,
            url = "$normalizedBase/api/v1/cli/device-authorizations",
            bodyJson = payload,
            headers = mapOf("Accept" to "application/json"),
            strings = strings,
        )

        if (resp.statusCode == 429) {
            throw ProviderProbeException(
                message = strings.get(R.string.auth_error_opendesign_start_http_format, resp.statusCode),
                isAuthError = false,
                retryAfterMs = parseBoundedRetryAfterMs(resp.firstHeader("Retry-After")),
                statusCode = 429,
                errorKind = ProviderErrorKind.RATE_LIMIT,
            )
        }
        if (resp.statusCode !in 200..299) {
            throw ProviderProbeException(
                message = strings.get(R.string.auth_error_opendesign_start_http_format, resp.statusCode),
                isAuthError = false,
                statusCode = resp.statusCode,
                errorKind = ProviderErrorKind.HTTP,
            )
        }

        val obj = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.auth_error_opendesign_start_invalid))

        val deviceId = obj.strOrNull("deviceId")
            ?.takeIf(::isValidDeviceId)
            ?: throw ProviderProbeException(strings.get(R.string.auth_error_opendesign_start_invalid))
        val deviceSecret = obj.strOrNull("deviceSecret")
            ?: throw ProviderProbeException(strings.get(R.string.auth_error_opendesign_start_invalid))
        val userCode = obj.strOrNull("userCode")
            ?: throw ProviderProbeException(strings.get(R.string.auth_error_opendesign_start_invalid))
        val activationUrl = obj.strOrNull("activationUrl")
            ?.takeIf { isAllowedActivationUrl(it, allowedActivationHosts) }
            ?: throw ProviderProbeException(strings.get(R.string.auth_error_opendesign_disallowed_url))

        val pollIntervalSeconds = clampPollIntervalSeconds(obj.longOrNull("pollIntervalSeconds"))
        val expiresAtMs = clampExpiresAtMs(
            parsedMs = ProviderHttpSupport.parseDateMs(obj["expiresAt"]),
            nowMs = nowMsProvider(),
        )

        return OpenDesignDeviceAuthorization(
            deviceId = deviceId,
            deviceSecret = deviceSecret,
            userCode = userCode,
            activationUrl = activationUrl,
            pollIntervalSeconds = pollIntervalSeconds,
            expiresAtMs = expiresAtMs,
        )
    }

    suspend fun pollAuthorization(
        deviceId: String,
        deviceSecret: String,
    ): OpenDesignDevicePollResult {
        if (!isValidDeviceId(deviceId) || deviceSecret.isBlank()) {
            throw ProviderProbeException(strings.get(R.string.auth_error_opendesign_poll_invalid))
        }

        val payload = buildJsonObject {
            put("deviceSecret", deviceSecret)
        }.toString()

        val resp = ProviderHttpSupport.postJson(
            client = http,
            url = "$normalizedBase/api/v1/cli/device-authorizations/$deviceId/token",
            bodyJson = payload,
            headers = mapOf("Accept" to "application/json"),
            strings = strings,
        )

        when {
            resp.statusCode == 429 -> {
                return OpenDesignDevicePollResult.RetryLater(
                    retryAfterMs = parseBoundedRetryAfterMs(resp.firstHeader("Retry-After")),
                )
            }
            resp.statusCode in 500..599 -> {
                throw ProviderProbeException(
                    message = strings.get(R.string.auth_error_opendesign_poll_http_format, resp.statusCode),
                    isAuthError = false,
                    statusCode = resp.statusCode,
                    errorKind = ProviderErrorKind.HTTP,
                )
            }
            resp.statusCode !in 200..299 -> {
                val isAuth = resp.statusCode == 401 || resp.statusCode == 403
                throw ProviderProbeException(
                    message = strings.get(R.string.auth_error_opendesign_poll_http_format, resp.statusCode),
                    isAuthError = isAuth,
                    statusCode = resp.statusCode,
                    errorKind = if (isAuth) ProviderErrorKind.AUTH else ProviderErrorKind.HTTP,
                )
            }
        }

        val obj = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.auth_error_opendesign_poll_invalid))

        val status = obj.strOrNull("status")?.lowercase(Locale.ROOT)
        // Intentionally never read or retain `runtimeKey` (`sk-amr-...`).
        val controlKey = obj.strOrNull("controlKey")

        return when {
            status == "denied" || status == "rejected" || status == "canceled" || status == "cancelled" ->
                OpenDesignDevicePollResult.Denied
            status == "expired" ->
                OpenDesignDevicePollResult.Expired
            status == "approved" || status == "authorized" || controlKey != null -> {
                val validKey = controlKey?.takeIf {
                    it.startsWith(OpenDesignClient.CONTROL_KEY_PREFIX) &&
                        it.length > OpenDesignClient.CONTROL_KEY_PREFIX.length
                } ?: throw ProviderProbeException(
                    strings.get(R.string.auth_error_opendesign_invalid_control_key),
                )
                val labelHint = obj.objOrNull("user")?.let { user ->
                    user.strOrNull("email") ?: user.strOrNull("name")
                }
                OpenDesignDevicePollResult.Approved(
                    controlKey = validKey,
                    accountLabelHint = labelHint,
                )
            }
            status == "pending" ->
                OpenDesignDevicePollResult.Pending
            else ->
                throw ProviderProbeException(strings.get(R.string.auth_error_opendesign_poll_invalid))
        }
    }

    private fun parseBoundedRetryAfterMs(rawHeader: String?): Long =
        ProviderHttpSupport.parseRetryAfterMs(rawHeader, defaultMs = DEFAULT_RETRY_AFTER_MS)
            .coerceIn(MIN_POLL_INTERVAL_SECONDS * 1000L, MAX_RETRY_AFTER_MS)

    companion object {
        val ALLOWED_ACTIVATION_HOSTS: Set<String> = setOf("open-design.ai")
        const val DEFAULT_HOST = "opentokenusage-android"
        const val DEFAULT_PROFILE = "default"
        internal const val MIN_POLL_INTERVAL_SECONDS = 2
        internal const val MAX_POLL_INTERVAL_SECONDS = 30
        internal const val DEFAULT_EXPIRY_MS = 15 * 60_000L
        internal const val MAX_EXPIRY_MS = 30 * 60_000L
        internal const val DEFAULT_RETRY_AFTER_MS = 5_000L
        internal const val MAX_RETRY_AFTER_MS = 60_000L
        private val DEVICE_ID_REGEX = Regex("""^[A-Za-z0-9_-]{1,128}$""")

        internal fun isValidDeviceId(raw: String?): Boolean =
            raw != null && DEVICE_ID_REGEX.matches(raw)

        internal fun isAllowedActivationUrl(
            rawUrl: String?,
            allowedHosts: Set<String> = ALLOWED_ACTIVATION_HOSTS,
        ): Boolean = rawUrl != null && BrowserLauncher.isAllowedHttpsUrl(rawUrl, allowedHosts)

        internal fun clampPollIntervalSeconds(raw: Long?): Int =
            (raw ?: MIN_POLL_INTERVAL_SECONDS.toLong())
                .coerceIn(MIN_POLL_INTERVAL_SECONDS.toLong(), MAX_POLL_INTERVAL_SECONDS.toLong())
                .toInt()

        internal fun clampExpiresAtMs(parsedMs: Long?, nowMs: Long): Long {
            val raw = parsedMs ?: (nowMs + DEFAULT_EXPIRY_MS)
            return raw.coerceAtMost(nowMs + MAX_EXPIRY_MS)
        }
    }
}
