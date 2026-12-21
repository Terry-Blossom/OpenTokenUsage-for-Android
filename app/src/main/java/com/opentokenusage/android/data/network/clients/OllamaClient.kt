package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.arrOrNull
import com.opentokenusage.android.data.network.doubleOrNull
import com.opentokenusage.android.data.network.runCatchingCancellable
import com.opentokenusage.android.data.network.strOrNull
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.Locale

/**
 * Ollama HTTPS API client reading /api/version, /api/tags, and /api/ps.
 * Requires no credentials; connects to a user-specified HTTPS URL (e.g. https://192.168.1.100:11434
 * via TLS / an HTTPS reverse proxy). Plain HTTP is only permitted for loopback hosts
 * (localhost / 127.0.0.1), matching network_security_config.xml; Android blocks non-loopback
 * cleartext, so LAN HTTP fails fast with an actionable HTTPS-required error.
 */
class OllamaClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {

    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val rawBase = overrides.resolve("ollama", account.customHost.trim())
        val base = normalizeBaseUrl(rawBase, strings)

        val versionResp = try {
            ProviderHttpSupport.get(http, "$base/api/version", mapOf("Accept" to "application/json"), strings = strings)
        } catch (e: ProviderProbeException) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_ollama_connect_format, base),
                isAuthError = false,
            )
        }
        if (versionResp.statusCode !in 200..299) {
            throw ProviderProbeException(
                strings.get(R.string.client_error_ollama_response_http_format, versionResp.statusCode),
                isAuthError = false,
                statusCode = versionResp.statusCode,
            )
        }
        val versionObj = ProviderHttpSupport.tryParseObject(versionResp.bodyText)
        val plan = versionObj?.strOrNull("version")?.let { "v$it" }

        val lines = mutableListOf<MetricLine>()

        val tagsObj = tryGetObject("$base/api/tags")
        val tagModels = tagsObj?.arrOrNull("models")
        if (tagModels != null) {
            var totalBytes = 0.0
            for (item in tagModels) {
                val size = (item as? JsonObject)?.doubleOrNull("size")
                if (size != null && size > 0.0) {
                    totalBytes += size
                }
            }
            val gb = String.format(Locale.US, "%.1f", totalBytes / 1_000_000_000.0)
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_installed_models),
                value = "${tagModels.size} · $gb GB",
                scope = "overview",
            )
        }

        val psObj = tryGetObject("$base/api/ps")
        val runningModels = psObj?.arrOrNull("models")
        if (runningModels != null) {
            val names = runningModels.mapNotNull { item ->
                (item as? JsonObject)?.strOrNull("name")
            }
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_loaded_models),
                value = if (names.isEmpty()) "—" else names.joinToString(", "),
                scope = "overview",
            )
        }

        if (lines.isEmpty()) {
            throw ProviderProbeException(strings.get(R.string.client_error_ollama_models_missing))
        }
        return ProbeResult(plan = plan, lines = lines)
    }

    private suspend fun tryGetObject(url: String): JsonObject? {
        val resp = runCatchingCancellable {
            ProviderHttpSupport.get(http, url, mapOf("Accept" to "application/json"), strings = strings)
        }.getOrNull() ?: return null
        if (resp.statusCode !in 200..299) return null
        return ProviderHttpSupport.tryParseObject(resp.bodyText)
    }

    companion object {
        internal fun normalizeBaseUrl(
            raw: String,
            strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
        ): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) {
                throw ProviderProbeException(strings.get(R.string.client_error_ollama_url_required))
            }
            val normalized = if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                "http://$trimmed"
            }
            val parsed = normalized.toHttpUrlOrNull()
                ?: throw ProviderProbeException(strings.get(R.string.client_error_ollama_url_required))
            if (!parsed.isHttps && !isLoopbackHost(parsed.host)) {
                throw ProviderProbeException(strings.get(R.string.client_error_ollama_https_required))
            }
            return normalized
        }

        /** Matches the exact cleartext loopback domains in network_security_config.xml. */
        internal fun isLoopbackHost(host: String): Boolean {
            val normalized = host.trim().lowercase(Locale.ROOT)
            return normalized == "localhost" || normalized == "127.0.0.1"
        }
    }
}
