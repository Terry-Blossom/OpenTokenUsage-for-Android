package com.opentokenusage.android

import com.opentokenusage.android.domain.logic.CredentialInputParser
import com.opentokenusage.android.domain.model.ProviderId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class CredentialInputParserTest {

    @Test
    fun extractsClaudeCredentialsJson() {
        val jsonText = """
            {
              "claudeAiOauth": {
                "accessToken": "sk-ant-oat01-access",
                "refreshToken": "sk-ant-ort01-refresh",
                "expiresAt": 1900000000000
              }
            }
        """.trimIndent()
        val parsed = CredentialInputParser.parse(ProviderId.CLAUDE, jsonText)
        assertEquals("sk-ant-oat01-access", parsed.secret.accessToken)
        assertEquals("sk-ant-ort01-refresh", parsed.secret.refreshToken)
        assertEquals(1900000000000L, parsed.secret.expiresAtMs)
        assertNotNull(parsed.detectedNote)
    }

    @Test
    fun extractsCodexAuthJson() {
        val jsonText = """
            {
              "tokens": {
                "access_token": "eyJhbGciOiJub25lIn0.eyJleHAiOjE5MDAwMDAwMDB9.sig",
                "refresh_token": "rt_codex_123",
                "account_id": "acc_999"
              }
            }
        """.trimIndent()
        val parsed = CredentialInputParser.parse(ProviderId.CODEX, jsonText)
        assertEquals("rt_codex_123", parsed.secret.refreshToken)
        assertEquals("acc_999", parsed.secret.accountId)
        assertEquals(1900000000_000L, parsed.secret.expiresAtMs)
    }

    @Test
    fun extractsCursorCookieSessionToken() {
        val cookie = "WorkosCursorSessionToken=user_abc123%3A%3AeyJtoken"
        val parsed = CredentialInputParser.parse(ProviderId.CURSOR, cookie)
        assertEquals("eyJtoken", parsed.secret.accessToken)
        assertEquals("user_abc123%3A%3AeyJtoken", parsed.secret.sessionCookie)
    }

    @Test
    fun recognizesCursorApiKeysForCursorAndGrok() {
        for (provider in listOf(ProviderId.CURSOR, ProviderId.GROK)) {
            val parsed = CredentialInputParser.parse(provider, "crsr_test_key")
            assertEquals("crsr_test_key", parsed.secret.apiKey)
            assertEquals("Cursor API キーを認識しました", parsed.detectedNote)
        }
    }

    @Test
    fun extractsDevinTomlCredentials() {
        val toml = """
            windsurf_api_key = "sk-ws-devin-123"
            api_server_url = "https://server.codeium.com"
        """.trimIndent()
        val parsed = CredentialInputParser.parse(ProviderId.DEVIN, toml)
        assertEquals("sk-ws-devin-123", parsed.secret.apiKey)
        assertEquals("https://server.codeium.com", parsed.secret.apiServerUrl)
    }

    @Test
    fun extractsAntigravityAccountsJsonAndPackedRefreshToken() {
        val jsonText = """
            {
              "version": 3,
              "accounts": [
                {
                  "email": "user@example.com",
                  "refreshToken": "1//0gToken|proj-alpha|managed-beta"
                }
              ]
            }
        """.trimIndent()
        val parsedJson = CredentialInputParser.parse(ProviderId.ANTIGRAVITY, jsonText)
        assertEquals("1//0gToken", parsedJson.secret.refreshToken)
        assertEquals("managed-beta", parsedJson.secret.accountId)

        val parsedRaw = CredentialInputParser.parse(ProviderId.ANTIGRAVITY, "1//0gDirect|proj-gamma")
        assertEquals("1//0gDirect", parsedRaw.secret.refreshToken)
        assertEquals("proj-gamma", parsedRaw.secret.accountId)
    }

    @Test
    fun handlesJsonNullNestedObjectsWithoutCrashing() {
        val codexNull = CredentialInputParser.parse(
            providerId = ProviderId.CODEX,
            primaryInput = """{"tokens": null}""",
            secondaryRefreshToken = "rt_fallback",
            accountIdOrArn = "acc_fallback",
        )
        assertEquals("", codexNull.secret.accessToken)
        assertEquals("rt_fallback", codexNull.secret.refreshToken)
        assertEquals("acc_fallback", codexNull.secret.accountId)

        val codexNullWithRoot = CredentialInputParser.parse(
            providerId = ProviderId.CODEX,
            primaryInput = """{"tokens": null, "access_token": "tok_root"}""",
        )
        assertEquals("tok_root", codexNullWithRoot.secret.accessToken)

        val codexWrongType = CredentialInputParser.parse(
            providerId = ProviderId.CODEX,
            primaryInput = """{"tokens": "not-an-object"}""",
        )
        assertEquals("", codexWrongType.secret.accessToken)

        val claudeNull = CredentialInputParser.parse(
            providerId = ProviderId.CLAUDE,
            primaryInput = """{"claudeAiOauth": null}""",
            secondaryRefreshToken = "rt_claude_fallback",
        )
        assertEquals("", claudeNull.secret.accessToken)
        assertEquals("rt_claude_fallback", claudeNull.secret.refreshToken)

        val claudeNullWithRoot = CredentialInputParser.parse(
            providerId = ProviderId.CLAUDE,
            primaryInput = """{"claudeAiOauth": null, "accessToken": "sk-ant-root"}""",
        )
        assertEquals("sk-ant-root", claudeNullWithRoot.secret.accessToken)

        val antigravityNull = CredentialInputParser.parse(
            providerId = ProviderId.ANTIGRAVITY,
            primaryInput = """{"accounts": [null], "refreshToken": "1//rootRefresh"}""",
        )
        assertEquals("1//rootRefresh", antigravityNull.secret.refreshToken)

        val kiloNull = CredentialInputParser.parse(ProviderId.KILO, """{"kilo": null, "apiKey": "kilo_root"}""")
        assertEquals("kilo_root", kiloNull.secret.apiKey)

        val codebuffNull = CredentialInputParser.parse(ProviderId.CODEBUFF, """{"default": null, "authToken": "cb_root"}""")
        assertEquals("cb_root", codebuffNull.secret.apiKey)
    }

    @Test
    fun extractsCommandCodeAuthJsonApiKeyAndSessionCookie() {
        val jsonText = """
            {
              "key": "user_cc_123",
              "cookie": "session=cc_sess_abc"
            }
        """.trimIndent()
        val parsedJson = CredentialInputParser.parse(ProviderId.COMMAND_CODE, jsonText)
        assertEquals("user_cc_123", parsedJson.secret.apiKey)
        assertEquals("session=cc_sess_abc", parsedJson.secret.sessionCookie)

        val parsedKey = CredentialInputParser.parse(ProviderId.COMMAND_CODE, "cmd_direct_456")
        assertEquals("cmd_direct_456", parsedKey.secret.apiKey)
        assertEquals("Command Code API キーを認識しました", parsedKey.detectedNote)

        val parsedCookie = CredentialInputParser.parse(ProviderId.COMMAND_CODE, "Cookie: __Secure-session=xyz; Path=/")
        assertEquals("__Secure-session=xyz; Path=/", parsedCookie.secret.sessionCookie)
        assertEquals("Command Code Session Cookie を認識しました", parsedCookie.detectedNote)
    }

    @Test
    fun extractsCerebrasCookiePrefixRawTokenAndJson() {
        val parsedFull = CredentialInputParser.parse(
            ProviderId.CEREBRAS,
            "Cookie: authjs.session-token=tok_abc; cf_clearance=cf_xyz",
        )
        assertEquals("authjs.session-token=tok_abc; cf_clearance=cf_xyz", parsedFull.secret.sessionCookie)
        assertEquals("Cerebras Session Cookie を認識しました", parsedFull.detectedNote)

        val parsedRaw = CredentialInputParser.parse(ProviderId.CEREBRAS, "raw_session_token_value")
        assertEquals("raw_session_token_value", parsedRaw.secret.sessionCookie)
        assertEquals("Cerebras Session Cookie を認識しました", parsedRaw.detectedNote)

        val parsedLowerPrefix = CredentialInputParser.parse(ProviderId.CEREBRAS, "cookie: authjs.session-token=lower")
        assertEquals("authjs.session-token=lower", parsedLowerPrefix.secret.sessionCookie)

        val parsedJsonCookie = CredentialInputParser.parse(
            ProviderId.CEREBRAS,
            """{"cookie":"Cookie: authjs.session-token=j1; __cf_bm=b1"}""",
        )
        assertEquals("authjs.session-token=j1; __cf_bm=b1", parsedJsonCookie.secret.sessionCookie)
        assertEquals("Cerebras Session Cookie を認識しました", parsedJsonCookie.detectedNote)

        val parsedJsonSessionCookie = CredentialInputParser.parse(
            ProviderId.CEREBRAS,
            """{"sessionCookie":"authjs.session-token=j2"}""",
        )
        assertEquals("authjs.session-token=j2", parsedJsonSessionCookie.secret.sessionCookie)

        val parsedJsonSnake = CredentialInputParser.parse(
            ProviderId.CEREBRAS,
            """{"session_cookie":"authjs.session-token=j3"}""",
        )
        assertEquals("authjs.session-token=j3", parsedJsonSnake.secret.sessionCookie)

        val parsedJsonAuthJs = CredentialInputParser.parse(
            ProviderId.CEREBRAS,
            """{"authjs.session-token":"raw_from_json"}""",
        )
        assertEquals("raw_from_json", parsedJsonAuthJs.secret.sessionCookie)
    }
}
