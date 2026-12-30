package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.auth.AntigravityOAuthConfig
import com.opentokenusage.android.data.network.HttpResponseData
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.storage.ClaudeResetGrantsCache
import com.opentokenusage.android.data.storage.InMemoryClaudeResetGrantsCache
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderId
import okhttp3.OkHttpClient

data class ProbeResult(
    val plan: String? = null,
    val lines: List<MetricLine> = emptyList(),
    val updatedSecret: AccountSecret? = null,
)

/**
 * Optional base URL overrides keyed by ProviderId.id or specific helper endpoint keys,
 * enabling deterministic MockWebServer unit tests without mutating production code.
 */
data class ProviderEndpointOverrides(
    val baseUrls: Map<String, String> = emptyMap(),
) {
    fun resolve(key: String, defaultUrl: String): String =
        baseUrls[key]?.trimEnd('/') ?: defaultUrl
}

interface ProviderClient {
    suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long = System.currentTimeMillis(),
    ): ProbeResult
}

/**
 * Runs [block] and rethrows any [ProviderProbeException] with [updatedSecret] attached.
 *
 * OAuth refresh tokens are often single-use, so once a refresh succeeds the rotated secret must
 * still be persisted even when the following API call fails (timeouts, 5xx, 429, parse or auth
 * errors). [updatedSecret] is read lazily so a refresh performed inside [block] is included too.
 */
internal suspend fun <T> withUpdatedSecretOnFailure(
    updatedSecret: () -> AccountSecret?,
    block: suspend () -> T,
): T = try {
    block()
} catch (e: ProviderProbeException) {
    throw e.withUpdatedSecret(updatedSecret())
}

private val TOKEN_EXPIRY_BODY_MARKERS = listOf(
    "invalid_token",
    "invalid token",
    "token_expired",
    "token expired",
    "expired_token",
    "expired token",
    "token has expired",
    "token is expired",
    "token is invalid",
    "token has been revoked",
    "token revoked",
    "revoked_token",
    "invalid_grant",
    "jwt expired",
    "session expired",
    "session has expired",
    "session is expired",
    "expired session",
)

/**
 * Whether an API response should trigger an OAuth token refresh.
 *
 * HTTP 401 always does. HTTP 403 normally means "forbidden" (plan, entitlement, project or
 * quota restrictions), not an expired token, so it must not consume a single-use refresh token
 * unless the response body explicitly reports that the token/session is invalid or expired.
 */
internal fun isTokenExpiryResponse(statusCode: Int, bodyText: String): Boolean = when (statusCode) {
    401 -> true
    403 -> {
        val body = bodyText.lowercase()
        TOKEN_EXPIRY_BODY_MARKERS.any { it in body }
    }
    else -> false
}

internal fun isTokenExpiryResponse(response: HttpResponseData): Boolean =
    isTokenExpiryResponse(response.statusCode, response.bodyText)

class ProviderClientRegistry(
    httpClient: OkHttpClient,
    overrides: ProviderEndpointOverrides = ProviderEndpointOverrides(),
    antigravityOAuthClientIdProvider: () -> String = AntigravityOAuthConfig::resolveClientId,
    antigravityOAuthClientSecretProvider: () -> String = AntigravityOAuthConfig::resolveClientSecret,
    claudeResetGrantsCache: ClaudeResetGrantsCache = InMemoryClaudeResetGrantsCache(),
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) {
    private val clients: Map<String, ProviderClient> = mapOf(
        ProviderId.OPENROUTER.id to OpenRouterClient(httpClient, overrides, strings = strings),
        ProviderId.DEEPSEEK.id to DeepSeekClient(httpClient, overrides, strings = strings),
        ProviderId.ZAI.id to ZaiClient(httpClient, overrides, strings = strings),
        ProviderId.MINIMAX.id to MiniMaxClient(httpClient, overrides, strings = strings),
        ProviderId.SYNTHETIC.id to SyntheticClient(httpClient, overrides, strings = strings),
        ProviderId.OPENCODE_GO.id to OpenCodeGoClient(httpClient, overrides, strings = strings),
        ProviderId.OPENKODO.id to OpenKodoClient(httpClient, overrides, strings = strings),
        ProviderId.AMP.id to AmpClient(httpClient, overrides, strings = strings),
        ProviderId.DEVIN.id to DevinClient(httpClient, overrides, strings = strings),
        ProviderId.CLAUDE.id to ClaudeClient(httpClient, overrides, claudeResetGrantsCache, strings = strings),
        ProviderId.CODEX.id to CodexClient(httpClient, overrides, strings = strings),
        ProviderId.COPILOT.id to CopilotClient(httpClient, overrides, strings = strings),
        ProviderId.CURSOR.id to CursorClient(httpClient, overrides, strings = strings),
        ProviderId.KIMI.id to KimiClient(httpClient, overrides, strings = strings),
        ProviderId.KIMI_API.id to KimiApiClient(httpClient, overrides, strings = strings),
        ProviderId.KILO.id to KiloClient(httpClient, overrides, strings = strings),
        ProviderId.CODEBUFF.id to CodebuffClient(httpClient, overrides, strings = strings),
        ProviderId.GROK.id to GrokClient(httpClient, overrides, strings = strings),
        ProviderId.MUSE.id to MuseClient(httpClient, overrides, strings = strings),
        ProviderId.FACTORY.id to FactoryClient(httpClient, overrides, strings = strings),
        ProviderId.KIRO.id to KiroClient(httpClient, overrides, strings = strings),
        ProviderId.CUSTOM_BALANCE.id to CustomBalanceClient(httpClient, overrides, strings = strings),
        ProviderId.OLLAMA.id to OllamaClient(httpClient, overrides, strings = strings),
        ProviderId.COMMAND_CODE.id to CommandCodeClient(httpClient, overrides, strings = strings),
        ProviderId.CEREBRAS.id to CerebrasClient(httpClient, overrides, strings = strings),
        ProviderId.OPENDESIGN.id to OpenDesignClient(httpClient, overrides, strings = strings),
        ProviderId.SONIOX.id to SonioxClient(httpClient, overrides, strings = strings),
        ProviderId.ELEVENLABS.id to ElevenLabsClient(httpClient, overrides, strings = strings),
        ProviderId.DEEPGRAM.id to DeepgramClient(httpClient, overrides, strings = strings),
        ProviderId.SPEECHMATICS.id to SpeechmaticsClient(httpClient, overrides, strings = strings),
        ProviderId.GROQ.id to GroqClient(httpClient, overrides, strings = strings),
        ProviderId.SAMBANOVA.id to SambaNovaClient(httpClient, overrides, strings = strings),
        ProviderId.SILICONFLOW.id to SiliconFlowClient(httpClient, overrides, strings = strings),
        ProviderId.OPENAI_API.id to OpenAiApiClient(httpClient, overrides, strings = strings),
        ProviderId.ANTHROPIC_API.id to AnthropicApiClient(httpClient, overrides, strings = strings),
        ProviderId.ANTIGRAVITY.id to AntigravityClient(
            httpClient,
            overrides,
            oauthClientIdProvider = antigravityOAuthClientIdProvider,
            oauthClientSecretProvider = antigravityOAuthClientSecretProvider,
            strings = strings,
        ),
    )

    fun clientFor(providerId: String): ProviderClient =
        clients[providerId] ?: throw ProviderProbeException(strings.get(R.string.client_unsupported_provider_format, providerId))
}
