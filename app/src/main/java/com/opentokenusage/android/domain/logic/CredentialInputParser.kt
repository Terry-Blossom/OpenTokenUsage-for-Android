package com.opentokenusage.android.domain.logic

import androidx.annotation.StringRes
import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ProviderId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.util.Base64

data class ParsedCredentialInput(
    val secret: AccountSecret,
    val detectedNote: String? = null,
    @StringRes val detectedNoteResId: Int? = null,
)

/**
 * Extracts structured credentials whether the user pastes a raw token/key
 * or pastes an entire desktop CLI auth JSON / TOML snippet.
 */
object CredentialInputParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(
        providerId: ProviderId,
        primaryInput: String,
        secondaryRefreshToken: String = "",
        accountIdOrArn: String = "",
        awsRegion: String = "us-east-1",
    ): ParsedCredentialInput {
        val raw = primaryInput.trim()
        val refreshOverride = secondaryRefreshToken.trim()
        val extraId = accountIdOrArn.trim()

        if (raw.startsWith("{")) {
            val parsedObj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            if (parsedObj != null) {
                return parseJsonObject(providerId, parsedObj, refreshOverride, extraId, awsRegion)
            }
        }

        // Support Devin credentials.toml snippets (windsurf_api_key / api_key / apiKey)
        if (providerId == ProviderId.DEVIN && raw.contains("=")) {
            val apiKeyMatch = Regex("""(?:windsurf_api_key|api_key|apiKey)\s*=\s*["']([^"']+)["']""").find(raw)
            val urlMatch = Regex("""api_server_url\s*=\s*["']([^"']+)["']""").find(raw)
            if (apiKeyMatch != null) {
                return ParsedCredentialInput(
                    secret = AccountSecret(
                        apiKey = apiKeyMatch.groupValues[1].trim(),
                        apiServerUrl = urlMatch?.groupValues?.getOrNull(1)?.trim().orEmpty(),
                    ),
                    detectedNote = note(R.string.credential_note_devin_toml),
                    detectedNoteResId = R.string.credential_note_devin_toml,
                )
            }
        }

        // Cursor WorkosCursorSessionToken=... paste
        if (providerId == ProviderId.CURSOR && raw.contains("%3A%3A")) {
            val cleanCookie = raw.removePrefix("WorkosCursorSessionToken=").trim()
            val access = cleanCookie.substringAfter("%3A%3A", cleanCookie)
            return ParsedCredentialInput(
                secret = AccountSecret(
                    accessToken = access,
                    refreshToken = refreshOverride,
                    sessionCookie = cleanCookie,
                    expiresAtMs = decodeJwtExpiryMs(access),
                ),
                detectedNote = note(R.string.credential_note_cursor_session_token),
                detectedNoteResId = R.string.credential_note_cursor_session_token,
            )
        }

        if (providerId in setOf(ProviderId.CURSOR, ProviderId.GROK) && raw.startsWith("crsr_")) {
            return ParsedCredentialInput(
                secret = AccountSecret(apiKey = raw),
                detectedNote = note(R.string.credential_note_cursor_api_key),
                detectedNoteResId = R.string.credential_note_cursor_api_key,
            )
        }

        if (providerId == ProviderId.CEREBRAS) {
            val cleanedCookie = stripCookiePrefix(raw)
            return ParsedCredentialInput(
                secret = AccountSecret(sessionCookie = cleanedCookie),
                detectedNote = note(R.string.credential_note_cerebras_session_cookie),
                detectedNoteResId = R.string.credential_note_cerebras_session_cookie,
            )
        }

        if (providerId == ProviderId.OPENDESIGN) {
            if (raw.startsWith("vela_ctrl_")) {
                return ParsedCredentialInput(
                    secret = AccountSecret(apiKey = raw),
                    detectedNote = note(R.string.credential_note_opendesign_control_key),
                    detectedNoteResId = R.string.credential_note_opendesign_control_key,
                )
            }
            val cleanedCookie = stripCookiePrefix(raw)
            return ParsedCredentialInput(
                secret = AccountSecret(sessionCookie = cleanedCookie),
                detectedNote = note(R.string.credential_note_opendesign_session_cookie),
                detectedNoteResId = R.string.credential_note_opendesign_session_cookie,
            )
        }

        if (providerId == ProviderId.COMMAND_CODE) {
            val cleanedCookie = raw.removePrefix("Cookie:").removePrefix("cookie:").trim()
            val looksLikeCookie = raw.startsWith("Cookie:", ignoreCase = true) ||
                (cleanedCookie.contains("=") && (cleanedCookie.contains(";") ||
                    cleanedCookie.contains("session", ignoreCase = true) ||
                    cleanedCookie.contains("__Secure-", ignoreCase = true) ||
                    cleanedCookie.contains("auth", ignoreCase = true)))
            if (looksLikeCookie) {
                return ParsedCredentialInput(
                    secret = AccountSecret(sessionCookie = cleanedCookie),
                    detectedNote = note(R.string.credential_note_command_code_session_cookie),
                    detectedNoteResId = R.string.credential_note_command_code_session_cookie,
                )
            }
            val isPrefixedKey = raw.startsWith("user_") || raw.startsWith("cmd_") || raw.startsWith("cc_")
            return ParsedCredentialInput(
                secret = AccountSecret(apiKey = raw),
                detectedNote = if (isPrefixedKey) note(R.string.credential_note_command_code_api_key) else null,
                detectedNoteResId = if (isPrefixedKey) R.string.credential_note_command_code_api_key else null,
            )
        }

        val isApiKey = providerId in setOf(
            ProviderId.OPENROUTER,
            ProviderId.DEEPSEEK,
            ProviderId.ZAI,
            ProviderId.MINIMAX,
            ProviderId.SYNTHETIC,
            ProviderId.OPENCODE_GO,
            ProviderId.OPENKODO,
            ProviderId.AMP,
            ProviderId.DEVIN,
            ProviderId.KIMI_API,
            ProviderId.KILO,
            ProviderId.CODEBUFF,
            ProviderId.CUSTOM_BALANCE,
            ProviderId.SONIOX,
            ProviderId.ELEVENLABS,
            ProviderId.DEEPGRAM,
            ProviderId.SPEECHMATICS,
            ProviderId.GROQ,
            ProviderId.SAMBANOVA,
            ProviderId.SILICONFLOW,
            ProviderId.OPENAI_API,
            ProviderId.ANTHROPIC_API,
        )

        if (providerId == ProviderId.ANTIGRAVITY && raw.startsWith("1//")) {
            val parts = raw.split('|')
            val cleanRefresh = parts.first().trim()
            val project = parts.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }
                ?: parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
                ?: extraId
            return ParsedCredentialInput(
                secret = AccountSecret(
                    refreshToken = cleanRefresh,
                    accountId = project,
                ),
                detectedNote = note(R.string.credential_note_google_refresh_token),
                detectedNoteResId = R.string.credential_note_google_refresh_token,
            )
        }

        return if (isApiKey) {
            ParsedCredentialInput(secret = AccountSecret(apiKey = raw))
        } else {
            // Treat as access token, or refresh token if prefixed/chosen as refresh-only when primary is blank
            val expMs = decodeJwtExpiryMs(raw)
            ParsedCredentialInput(
                secret = AccountSecret(
                    accessToken = raw,
                    refreshToken = refreshOverride,
                    expiresAtMs = expMs,
                    accountId = extraId,
                    profileArn = extraId,
                    awsRegion = awsRegion.ifBlank { "us-east-1" },
                ),
            )
        }
    }

    private fun parseJsonObject(
        providerId: ProviderId,
        root: JsonObject,
        refreshOverride: String,
        extraId: String,
        awsRegion: String,
    ): ParsedCredentialInput {
        return when (providerId) {
            ProviderId.CLAUDE -> {
                val oauth = (root["claudeAiOauth"] as? JsonObject) ?: root
                val access = oauth.str("accessToken") ?: oauth.str("access_token").orEmpty()
                val refresh = (oauth.str("refreshToken") ?: oauth.str("refresh_token")).orEmpty()
                    .ifBlank { refreshOverride }
                val exp = oauth.timestampMs("expiresAt") ?: decodeJwtExpiryMs(access)
                ParsedCredentialInput(
                    secret = AccountSecret(accessToken = access, refreshToken = refresh, expiresAtMs = exp),
                    detectedNote = note(R.string.credential_note_claude_json),
                    detectedNoteResId = R.string.credential_note_claude_json,
                )
            }
            ProviderId.CODEX -> {
                val tokens = (root["tokens"] as? JsonObject) ?: root
                val access = (tokens.str("access_token") ?: tokens.str("accessToken")).orEmpty()
                val refresh = (tokens.str("refresh_token") ?: tokens.str("refreshToken")).orEmpty()
                    .ifBlank { refreshOverride }
                val accId = (tokens.str("account_id") ?: tokens.str("accountId")).orEmpty()
                    .ifBlank { extraId }
                val exp = tokens.timestampMs("expires_at") ?: decodeJwtExpiryMs(access)
                ParsedCredentialInput(
                    secret = AccountSecret(
                        accessToken = access,
                        refreshToken = refresh,
                        accountId = accId,
                        expiresAtMs = exp,
                    ),
                    detectedNote = note(R.string.credential_note_codex_json),
                    detectedNoteResId = R.string.credential_note_codex_json,
                )
            }
            ProviderId.KIRO -> {
                val access = (root.str("accessToken") ?: root.str("access_token")).orEmpty()
                val refresh = (root.str("refreshToken") ?: root.str("refresh_token")).orEmpty()
                    .ifBlank { refreshOverride }
                val profileArn = (root.str("profileArn") ?: root.str("profile_arn")).orEmpty()
                    .ifBlank { extraId }
                val region = (root.str("region") ?: awsRegion).ifBlank { "us-east-1" }
                val exp = root.timestampMs("expiresAt") ?: decodeJwtExpiryMs(access)
                ParsedCredentialInput(
                    secret = AccountSecret(
                        accessToken = access,
                        refreshToken = refresh,
                        profileArn = profileArn,
                        awsRegion = region,
                        expiresAtMs = exp,
                    ),
                    detectedNote = note(R.string.credential_note_kiro_json),
                    detectedNoteResId = R.string.credential_note_kiro_json,
                )
            }
            ProviderId.ANTIGRAVITY -> {
                val firstAccount = (root["accounts"] as? JsonArray)?.firstOrNull() as? JsonObject
                val source = firstAccount ?: root
                val access = (source.str("accessToken") ?: source.str("access_token") ?: source.str("access")).orEmpty()
                val rawRefresh = (
                    source.str("refreshToken")
                        ?: source.str("refresh_token")
                        ?: source.str("refresh")
                    ).orEmpty().ifBlank { refreshOverride }
                val refreshParts = rawRefresh.split('|')
                val cleanRefresh = refreshParts.firstOrNull()?.trim().orEmpty()
                val projectId = (
                    source.str("managedProjectId")
                        ?: source.str("projectId")
                        ?: source.str("project_id")
                        ?: refreshParts.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }
                        ?: refreshParts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
                    ).orEmpty().ifBlank { extraId }
                val exp = source.timestampMs("expiresAt")
                    ?: source.timestampMs("expires_at")
                    ?: source.timestampMs("expires")
                    ?: decodeJwtExpiryMs(access)
                ParsedCredentialInput(
                    secret = AccountSecret(
                        accessToken = access,
                        refreshToken = cleanRefresh,
                        expiresAtMs = exp,
                        accountId = projectId,
                    ),
                    detectedNote = note(R.string.credential_note_antigravity_json),
                    detectedNoteResId = R.string.credential_note_antigravity_json,
                )
            }
            ProviderId.KILO -> {
                val kiloObj = (root["kilo"] as? JsonObject) ?: root
                val token = (
                    kiloObj.str("access")
                        ?: root.str("apiKey")
                        ?: root.str("api_key")
                        ?: root.str("accessToken")
                        ?: root.str("token")
                    ).orEmpty()
                ParsedCredentialInput(
                    secret = AccountSecret(apiKey = token),
                    detectedNote = note(R.string.credential_note_kilo_json),
                    detectedNoteResId = R.string.credential_note_kilo_json,
                )
            }
            ProviderId.CODEBUFF -> {
                val defObj = root["default"] as? JsonObject
                val token = (
                    defObj?.str("authToken")
                        ?: root.str("authToken")
                        ?: root.str("apiKey")
                        ?: root.str("api_key")
                        ?: root.str("token")
                    ).orEmpty()
                ParsedCredentialInput(
                    secret = AccountSecret(apiKey = token),
                    detectedNote = note(R.string.credential_note_codebuff_json),
                    detectedNoteResId = R.string.credential_note_codebuff_json,
                )
            }
            ProviderId.CEREBRAS -> {
                val cookie = (
                    root.str("cookie")
                        ?: root.str("sessionCookie")
                        ?: root.str("session_cookie")
                        ?: root.str("authjs.session-token")
                    ).orEmpty().let(::stripCookiePrefix)
                ParsedCredentialInput(
                    secret = AccountSecret(sessionCookie = cookie),
                    detectedNote = note(R.string.credential_note_cerebras_session_cookie),
                    detectedNoteResId = R.string.credential_note_cerebras_session_cookie,
                )
            }
            ProviderId.OPENDESIGN -> {
                val rawKey = (
                    root.str("controlKey")
                        ?: root.str("control_key")
                        ?: root.str("apiKey")
                        ?: root.str("api_key")
                    ).orEmpty()
                val rawCookie = (
                    root.str("cookie")
                        ?: root.str("sessionCookie")
                        ?: root.str("session_cookie")
                        ?: root.str("__Secure-better-auth.session_token")
                    ).orEmpty().let(::stripCookiePrefix)
                val rawToken = (root.str("accessToken") ?: root.str("access_token") ?: root.str("token")).orEmpty()
                when {
                    rawKey.startsWith("vela_ctrl_") -> ParsedCredentialInput(
                        secret = AccountSecret(apiKey = rawKey),
                        detectedNote = note(R.string.credential_note_opendesign_control_key),
                        detectedNoteResId = R.string.credential_note_opendesign_control_key,
                    )
                    rawToken.startsWith("vela_ctrl_") -> ParsedCredentialInput(
                        secret = AccountSecret(apiKey = rawToken),
                        detectedNote = note(R.string.credential_note_opendesign_control_key),
                        detectedNoteResId = R.string.credential_note_opendesign_control_key,
                    )
                    rawCookie.isNotEmpty() -> ParsedCredentialInput(
                        secret = AccountSecret(sessionCookie = rawCookie),
                        detectedNote = note(R.string.credential_note_opendesign_session_cookie),
                        detectedNoteResId = R.string.credential_note_opendesign_session_cookie,
                    )
                    rawKey.isNotEmpty() -> ParsedCredentialInput(
                        secret = AccountSecret(apiKey = rawKey),
                        detectedNote = note(R.string.credential_note_opendesign_control_key),
                        detectedNoteResId = R.string.credential_note_opendesign_control_key,
                    )
                    else -> ParsedCredentialInput(
                        secret = AccountSecret(sessionCookie = stripCookiePrefix(rawToken)),
                        detectedNote = note(R.string.credential_note_opendesign_session_cookie),
                        detectedNoteResId = R.string.credential_note_opendesign_session_cookie,
                    )
                }
            }
            ProviderId.COMMAND_CODE -> {
                val apiKey = (
                    root.str("key")
                        ?: root.str("apiKey")
                        ?: root.str("api_key")
                        ?: root.str("token")
                        ?: root.str("accessToken")
                        ?: root.str("access_token")
                    ).orEmpty()
                val cookie = (
                    root.str("cookie")
                        ?: root.str("sessionCookie")
                        ?: root.str("session_cookie")
                    ).orEmpty().removePrefix("Cookie:").removePrefix("cookie:").trim()
                val refresh = (root.str("refreshToken") ?: root.str("refresh_token")).orEmpty()
                    .ifBlank { refreshOverride }
                val exp = root.timestampMs("expiresAt")
                    ?: root.timestampMs("expires_at")
                    ?: decodeJwtExpiryMs(apiKey)
                ParsedCredentialInput(
                    secret = AccountSecret(
                        apiKey = apiKey,
                        accessToken = apiKey,
                        refreshToken = refresh,
                        sessionCookie = cookie,
                        expiresAtMs = exp,
                        accountId = extraId,
                    ),
                    detectedNote = note(R.string.credential_note_command_code_json),
                    detectedNoteResId = R.string.credential_note_command_code_json,
                )
            }
            else -> {
                val apiKey = (root.str("apiKey") ?: root.str("api_key")).orEmpty()
                val access = (root.str("accessToken") ?: root.str("access_token") ?: root.str("token")).orEmpty()
                val refresh = (root.str("refreshToken") ?: root.str("refresh_token")).orEmpty()
                    .ifBlank { refreshOverride }
                val exp = root.timestampMs("expiresAt")
                    ?: root.timestampMs("expires_at")
                    ?: decodeJwtExpiryMs(access)
                ParsedCredentialInput(
                    secret = AccountSecret(
                        apiKey = apiKey,
                        accessToken = access,
                        refreshToken = refresh,
                        expiresAtMs = exp,
                        accountId = extraId,
                    ),
                    detectedNote = note(R.string.credential_note_generic_json),
                    detectedNoteResId = R.string.credential_note_generic_json,
                )
            }
        }
    }

    fun decodeJwtExpiryMs(token: String): Long? {
        val parts = token.split('.')
        if (parts.size < 2) return null
        return runCatching {
            val decoded = String(Base64.getUrlDecoder().decode(padBase64(parts[1])), Charsets.UTF_8)
            val payload = json.parseToJsonElement(decoded) as? JsonObject ?: return null
            val expSec = (payload["exp"] as? JsonPrimitive)?.doubleOrNull ?: return null
            (expSec * 1000.0).toLong()
        }.getOrNull()
    }

    fun decodeJwtSubject(token: String): String? {
        val parts = token.split('.')
        if (parts.size < 2) return null
        return runCatching {
            val decoded = String(Base64.getUrlDecoder().decode(padBase64(parts[1])), Charsets.UTF_8)
            val payload = json.parseToJsonElement(decoded) as? JsonObject ?: return null
            val sub = payload["sub"]
            if (sub is JsonNull) return null
            (sub as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun stripCookiePrefix(raw: String): String =
        raw.trim().replaceFirst(Regex("""^cookie:\s*""", RegexOption.IGNORE_CASE), "").trim()

    private fun note(@StringRes resId: Int): String = ProviderStrings.JAPANESE_FALLBACK.get(resId)

    private fun padBase64(segment: String): String {
        val mod = segment.length % 4
        return if (mod == 0) segment else segment + "=".repeat(4 - mod)
    }

    private fun JsonObject.str(key: String): String? {
        val el = this[key] ?: return null
        if (el is JsonNull) return null
        return (el as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.timestampMs(key: String): Long? {
        val el: JsonElement = this[key] ?: return null
        val prim = el as? JsonPrimitive ?: return null
        prim.doubleOrNull?.let { num ->
            if (!num.isFinite()) return null
            // Kimi stores expires_at in seconds (< 1e12), Claude in ms (>= 1e12)
            return if (num < 1_000_000_000_000.0) (num * 1000.0).toLong() else num.toLong()
        }
        prim.longOrNull?.let { num ->
            return if (num < 1_000_000_000_000L) num * 1000L else num
        }
        val text = prim.contentOrNull ?: return null
        return runCatching { java.time.Instant.parse(text).toEpochMilli() }.getOrNull()
    }
}
