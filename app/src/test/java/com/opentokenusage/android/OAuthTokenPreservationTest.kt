package com.opentokenusage.android

import com.opentokenusage.android.data.auth.AntigravityOAuthClient
import com.opentokenusage.android.data.auth.AntigravityOAuthConfig
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.AntigravityClient
import com.opentokenusage.android.data.network.clients.ClaudeClient
import com.opentokenusage.android.data.network.clients.CodexClient
import com.opentokenusage.android.data.network.clients.CursorClient
import com.opentokenusage.android.data.network.clients.FactoryClient
import com.opentokenusage.android.data.network.clients.GrokClient
import com.opentokenusage.android.data.network.clients.KimiClient
import com.opentokenusage.android.data.network.clients.KiroClient
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.data.network.clients.isTokenExpiryResponse
import com.opentokenusage.android.data.network.objOrNull
import com.opentokenusage.android.data.network.strOrNull
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderId
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Issue #20 regressions:
 * - a successful refresh must not lose the rotated secret when the following API call fails,
 * - HTTP 403 must not trigger a single-use OAuth refresh unless the body explicitly reports an
 *   invalid/expired token,
 * - JSON request bodies built with buildJsonObject stay valid and properly escaped,
 * - Cursor persists a rotated refresh_token,
 * - Codex ignores non-finite usage-percent headers.
 */
class OAuthTokenPreservationTest {
    private lateinit var server: MockWebServer
    private lateinit var http: OkHttpClient
    private lateinit var baseUrl: String

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        http = OkHttpClient()
        baseUrl = server.url("/").toString().trimEnd('/')
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun overrides(vararg keys: String) = ProviderEndpointOverrides(keys.associateWith { baseUrl })

    private suspend fun expectProbeFailure(block: suspend () -> Any?): ProviderProbeException {
        try {
            block()
        } catch (e: ProviderProbeException) {
            return e
        }
        fail("Expected ProviderProbeException")
        throw AssertionError("Expected ProviderProbeException")
    }

    private fun geminiSummaryBody(): String =
        """{"response":{"groups":[{"displayName":"Shared","buckets":[{"bucketId":"gemini-5h","remainingFraction":0.75,"resetTime":"2026-11-15T15:00:00Z"}]}]}}"""

    private fun antigravityClient() = AntigravityClient(
        http,
        overrides("google-oauth", "antigravity", "antigravity-daily"),
        oauthClientIdProvider = { "test-client-id" },
        oauthClientSecretProvider = { "test-client-secret" },
    )

    // ---------------------------------------------------------------------
    // Post-refresh token preservation
    // ---------------------------------------------------------------------

    @Test
    fun kimiRefreshSuccessIsPreservedWhenUsageReturns500() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-kimi-access","refresh_token":"rotated-kimi-refresh","expires_in":3600}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("server error"))

        val client = KimiClient(http, overrides("kimi", "kimi-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("k1", ProviderId.KIMI.id),
                AccountSecret(accessToken = "expired-access", refreshToken = "old-refresh", expiresAtMs = 1_000L),
                nowMs = 2_000_000L,
            )
        }

        assertTrue(e.message.contains("HTTP 500"))
        assertFalse(e.isAuthError)
        assertEquals("new-kimi-access", e.updatedSecret?.accessToken)
        assertEquals("rotated-kimi-refresh", e.updatedSecret?.refreshToken)

        val refreshReq = server.takeRequest()
        assertEquals("/api/oauth/token", refreshReq.path)
        assertTrue(refreshReq.body.readUtf8().contains("grant_type=refresh_token"))
        val usageReq = server.takeRequest()
        assertEquals("/coding/v1/usages", usageReq.path)
        assertEquals("Bearer new-kimi-access", usageReq.getHeader("Authorization"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun grokRefreshSuccessIsPreservedWhenUsageReturns500() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-grok-access","refresh_token":"rotated-grok-refresh","expires_in":3600}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("server error"))

        val client = GrokClient(http, overrides("grok", "grok-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("g1", ProviderId.GROK.id),
                AccountSecret(accessToken = "expired-access", refreshToken = "old-refresh", expiresAtMs = 1_000L),
                nowMs = 2_000_000L,
            )
        }

        assertEquals(500, e.statusCode)
        assertEquals("new-grok-access", e.updatedSecret?.accessToken)
        assertEquals("rotated-grok-refresh", e.updatedSecret?.refreshToken)

        assertEquals("/oauth2/token", server.takeRequest().path)
        val usageReq = server.takeRequest()
        assertEquals("/v1/billing?format=credits", usageReq.path)
        assertEquals("Bearer new-grok-access", usageReq.getHeader("Authorization"))
    }

    @Test
    fun grokRefreshSuccessIsPreservedOnConnectionDrop() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-grok-access","refresh_token":"rotated-grok-refresh","expires_in":3600}""",
            ),
        )
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))

        val client = GrokClient(http, overrides("grok", "grok-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("g1", ProviderId.GROK.id),
                AccountSecret(accessToken = "expired-access", refreshToken = "old-refresh", expiresAtMs = 1_000L),
                nowMs = 2_000_000L,
            )
        }

        assertTrue("message=${e.message} auth=${e.isAuthError} status=${e.statusCode}", e.message.contains("通信エラー"))
        assertEquals("new-grok-access", e.updatedSecret?.accessToken)
        assertEquals("rotated-grok-refresh", e.updatedSecret?.refreshToken)
        assertEquals("/oauth2/token", server.takeRequest().path)
    }

    @Test
    fun probeCursorGrokBotExchangeIsPreservedWhenUsageReturns500() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"accessToken":"fresh-cursor-session","refreshToken":"rotated-cursor-refresh"}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("server error"))

        val client = GrokClient(http, overrides("cursor"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("g1", ProviderId.GROK.id),
                AccountSecret(
                    apiKey = "crsr_test_key",
                    accessToken = "expired-session",
                    expiresAtMs = 1_000L,
                ),
                nowMs = 2_000_000L,
            )
        }

        assertEquals(500, e.statusCode)
        assertEquals("crsr_test_key", e.updatedSecret?.apiKey)
        assertEquals("fresh-cursor-session", e.updatedSecret?.accessToken)
        assertEquals("rotated-cursor-refresh", e.updatedSecret?.refreshToken)

        val exchangeReq = server.takeRequest()
        assertEquals("/auth/exchange_user_api_key", exchangeReq.path)
        assertEquals("Bearer crsr_test_key", exchangeReq.getHeader("Authorization"))
        val usageReq = server.takeRequest()
        assertEquals("/aiserver.v1.DashboardService/GetSandUsageStatus", usageReq.path)
        assertEquals("Bearer fresh-cursor-session", usageReq.getHeader("Authorization"))
    }

    @Test
    fun factoryRefreshSuccessIsPreservedWhenUsageReturns500() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-factory-access","refresh_token":"rotated-factory-refresh"}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("server error"))

        val client = FactoryClient(http, overrides("factory", "factory-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("f1", ProviderId.FACTORY.id),
                AccountSecret(accessToken = "expired-access", refreshToken = "old-refresh", expiresAtMs = 1_000L),
                nowMs = 2_000_000L,
            )
        }

        assertTrue(e.message.contains("HTTP 500"))
        assertEquals("new-factory-access", e.updatedSecret?.accessToken)
        assertEquals("rotated-factory-refresh", e.updatedSecret?.refreshToken)

        assertEquals("/user_management/authenticate", server.takeRequest().path)
        val usageReq = server.takeRequest()
        assertEquals("/api/organization/subscription/usage", usageReq.path)
        assertEquals("Bearer new-factory-access", usageReq.getHeader("Authorization"))
    }

    @Test
    fun factoryRefreshSuccessIsPreservedOnConnectionDrop() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-factory-access","refresh_token":"rotated-factory-refresh"}""",
            ),
        )
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))

        val client = FactoryClient(http, overrides("factory", "factory-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("f1", ProviderId.FACTORY.id),
                AccountSecret(accessToken = "expired-access", refreshToken = "old-refresh", expiresAtMs = 1_000L),
                nowMs = 2_000_000L,
            )
        }

        assertTrue("message=${e.message} auth=${e.isAuthError} status=${e.statusCode}", e.message.contains("通信エラー"))
        assertEquals("new-factory-access", e.updatedSecret?.accessToken)
        assertEquals("rotated-factory-refresh", e.updatedSecret?.refreshToken)
    }

    @Test
    fun kiroRefreshSuccessIsPreservedWhenUsageReturns500AndRefreshBodyEscapesJson() = runTest {
        val originalRefresh = "old\"ref\\resh"
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"accessToken":"new-kiro-access","refreshToken":"rotated-kiro-refresh","expiresIn":3600}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("server error"))

        val client = KiroClient(http, overrides("kiro", "kiro-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("kr1", ProviderId.KIRO.id),
                AccountSecret(accessToken = "expired-access", refreshToken = originalRefresh, expiresAtMs = 1_000L),
                nowMs = 2_000_000L,
            )
        }

        assertTrue(e.message.contains("HTTP 500"))
        assertEquals("new-kiro-access", e.updatedSecret?.accessToken)
        assertEquals("rotated-kiro-refresh", e.updatedSecret?.refreshToken)

        val refreshReq = server.takeRequest()
        assertEquals("/refreshToken", refreshReq.path)
        val refreshBody = refreshReq.body.readUtf8()
        val parsedBody = ProviderHttpSupport.tryParseObject(refreshBody)
        assertTrue("refresh body must be valid JSON: $refreshBody", parsedBody != null)
        assertEquals(originalRefresh, parsedBody?.strOrNull("refreshToken"))

        val usageReq = server.takeRequest()
        assertTrue(usageReq.path.orEmpty().startsWith("/getUsageLimits?"))
        assertEquals("Bearer new-kiro-access", usageReq.getHeader("Authorization"))
    }

    @Test
    fun antigravityRefreshSuccessIsPreservedWhenFollowingCallsFail() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"ya29.new-antigravity","refresh_token":"1//rotated","expires_in":3600}""",
            ),
        )
        repeat(3) { server.enqueue(MockResponse().setResponseCode(500).setBody("server error")) }

        val e = expectProbeFailure {
            antigravityClient().probe(
                ConfiguredAccount("ag1", ProviderId.ANTIGRAVITY.id),
                AccountSecret(accessToken = "ya29.expired", refreshToken = "1//old", expiresAtMs = 1_000L),
                nowMs = 2_000_000L,
            )
        }

        assertEquals("ya29.new-antigravity", e.updatedSecret?.accessToken)
        assertEquals("1//rotated", e.updatedSecret?.refreshToken)

        assertEquals("/token", server.takeRequest().path)
        val loadReq = server.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", loadReq.path)
        assertEquals("Bearer ya29.new-antigravity", loadReq.getHeader("Authorization"))
        assertEquals("/v1internal:retrieveUserQuotaSummary", server.takeRequest().path)
        assertEquals("/v1internal:fetchAvailableModels", server.takeRequest().path)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun cursorRefreshSuccessIsPreservedWhenUsageReturns500() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-cursor-access","refresh_token":"rotated-cursor-refresh","expires_in":3600}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("server error"))

        val client = CursorClient(http, overrides("cursor", "cursor-web"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("c1", ProviderId.CURSOR.id),
                AccountSecret(accessToken = "expired-access", refreshToken = "old-refresh", expiresAtMs = 1_000L),
                nowMs = 2_000_000L,
            )
        }

        assertEquals("new-cursor-access", e.updatedSecret?.accessToken)
        assertEquals("rotated-cursor-refresh", e.updatedSecret?.refreshToken)

        val refreshReq = server.takeRequest()
        assertEquals("/oauth/token", refreshReq.path)
        val refreshBody = ProviderHttpSupport.tryParseObject(refreshReq.body.readUtf8())
        assertEquals("refresh_token", refreshBody?.strOrNull("grant_type"))
        assertEquals("old-refresh", refreshBody?.strOrNull("refresh_token"))
        assertTrue(!refreshBody?.strOrNull("client_id").isNullOrBlank())
        val usageReq = server.takeRequest()
        assertEquals("/aiserver.v1.DashboardService/GetCurrentPeriodUsage", usageReq.path)
        assertEquals("Bearer new-cursor-access", usageReq.getHeader("Authorization"))
    }

    // ---------------------------------------------------------------------
    // HTTP 403 must not trigger a single-use refresh unless the body says so
    // ---------------------------------------------------------------------

    @Test
    fun tokenExpiryResponseClassificationIsConservative() {
        assertTrue(isTokenExpiryResponse(401, ""))
        assertTrue(isTokenExpiryResponse(401, """{"error":"unauthorized"}"""))
        assertFalse(isTokenExpiryResponse(403, ""))
        assertFalse(isTokenExpiryResponse(403, """{"error":{"message":"project denied"}}"""))
        assertFalse(isTokenExpiryResponse(403, "Forbidden"))
        assertFalse(isTokenExpiryResponse(403, """{"error":"insufficient_scope"}"""))
        assertTrue(isTokenExpiryResponse(403, """{"error":"invalid_token"}"""))
        assertTrue(isTokenExpiryResponse(403, """{"error_description":"Token has expired"}"""))
        assertTrue(isTokenExpiryResponse(403, """{"message":"JWT expired"}"""))
        assertFalse(isTokenExpiryResponse(500, """{"error":"invalid_token"}"""))
    }

    @Test
    fun claude403WithoutTokenExpiryBodyDoesNotRefresh() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(403).setBody("""{"error":{"type":"forbidden","message":"plan restricted"}}"""),
        )

        val client = ClaudeClient(http, overrides("claude", "claude-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("c1", ProviderId.CLAUDE.id),
                AccountSecret(accessToken = "tok", refreshToken = "old-refresh"),
            )
        }

        assertTrue(e.isAuthError)
        assertEquals(403, e.statusCode)
        assertNull(e.updatedSecret)
        assertEquals(1, server.requestCount)
        assertEquals("/api/oauth/usage", server.takeRequest().path)
    }

    @Test
    fun claude403WithExplicitInvalidTokenBodyRefreshes() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(403).setBody("""{"error":"invalid_token"}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-claude-access","refresh_token":"rotated-claude-refresh","expires_in":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"five_hour":{"utilization":10.0,"resets_at":"2099-01-01T00:00:00Z"}}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"organization":{"plan_display_name":"Max"}}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"cedar_ember":null}"""))

        val client = ClaudeClient(http, overrides("claude", "claude-oauth"))
        val result = client.probe(
            ConfiguredAccount("c1", ProviderId.CLAUDE.id),
            AccountSecret(accessToken = "stale-access", refreshToken = "old-refresh"),
        )

        assertEquals("new-claude-access", result.updatedSecret?.accessToken)
        assertEquals("rotated-claude-refresh", result.updatedSecret?.refreshToken)
        assertEquals("/api/oauth/usage", server.takeRequest().path)
        assertEquals("/v1/oauth/token", server.takeRequest().path)
        assertEquals("/api/oauth/usage", server.takeRequest().path)
    }

    @Test
    fun codex403WithoutTokenExpiryBodyDoesNotRefresh() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("Forbidden"))

        val client = CodexClient(http, overrides("codex", "codex-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("x1", ProviderId.CODEX.id),
                AccountSecret(accessToken = "tok", refreshToken = "old-refresh"),
            )
        }

        assertTrue(e.isAuthError)
        assertNull(e.updatedSecret)
        assertEquals(1, server.requestCount)
        assertEquals("/backend-api/wham/usage", server.takeRequest().path)
    }

    @Test
    fun codex403WithExplicitInvalidTokenBodyRefreshes() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"invalid_token"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-codex-access","refresh_token":"rotated-codex-refresh","expires_in":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"plan_type":"pro","rate_limit":{"primary_window":{"used_percent":12,"reset_after_seconds":3600,"limit_window_seconds":18000}}}""",
            ),
        )

        val client = CodexClient(http, overrides("codex", "codex-oauth"))
        val result = client.probe(
            ConfiguredAccount("x1", ProviderId.CODEX.id),
            AccountSecret(accessToken = "stale-access", refreshToken = "old-refresh"),
        )

        assertEquals("new-codex-access", result.updatedSecret?.accessToken)
        assertEquals("rotated-codex-refresh", result.updatedSecret?.refreshToken)
        assertEquals("/backend-api/wham/usage", server.takeRequest().path)
        assertEquals("/oauth/token", server.takeRequest().path)
        assertEquals("/backend-api/wham/usage", server.takeRequest().path)
    }

    @Test
    fun codex401RefreshesAndRetries() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-codex-access","refresh_token":"rotated-codex-refresh","expires_in":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"plan_type":"pro","rate_limit":{"primary_window":{"used_percent":12,"reset_after_seconds":3600,"limit_window_seconds":18000}}}""",
            ),
        )

        val client = CodexClient(http, overrides("codex", "codex-oauth"))
        val result = client.probe(
            ConfiguredAccount("x1", ProviderId.CODEX.id),
            AccountSecret(accessToken = "stale-access", refreshToken = "old-refresh"),
        )

        assertEquals("pro", result.plan)
        assertEquals("new-codex-access", result.updatedSecret?.accessToken)
        assertEquals("/backend-api/wham/usage", server.takeRequest().path)
        assertEquals("/oauth/token", server.takeRequest().path)
        assertEquals("/backend-api/wham/usage", server.takeRequest().path)
    }

    @Test
    fun kimi403WithoutTokenExpiryBodyDoesNotRefresh() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(403).setBody("""{"error":"Forbidden","message":"plan restricted"}"""),
        )

        val client = KimiClient(http, overrides("kimi", "kimi-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("k1", ProviderId.KIMI.id),
                AccountSecret(accessToken = "tok", refreshToken = "old-refresh"),
            )
        }

        assertTrue(e.isAuthError)
        assertEquals(1, server.requestCount)
        assertEquals("/coding/v1/usages", server.takeRequest().path)
        assertNull(e.updatedSecret)
    }

    @Test
    fun kimi401RefreshesAndRetries() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-kimi-access","refresh_token":"rotated-kimi-refresh","expires_in":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"limits":[{"window":{"duration":5,"timeUnit":"HOUR"},"detail":{"limit":100,"used":20}}]}""",
            ),
        )

        val client = KimiClient(http, overrides("kimi", "kimi-oauth"))
        val result = client.probe(
            ConfiguredAccount("k1", ProviderId.KIMI.id),
            AccountSecret(accessToken = "stale-access", refreshToken = "old-refresh"),
        )

        assertEquals("new-kimi-access", result.updatedSecret?.accessToken)
        assertEquals("rotated-kimi-refresh", result.updatedSecret?.refreshToken)
        assertEquals("/coding/v1/usages", server.takeRequest().path)
        assertEquals("/api/oauth/token", server.takeRequest().path)
        assertEquals("/coding/v1/usages", server.takeRequest().path)
    }

    @Test
    fun grok403WithoutTokenExpiryBodyDoesNotRefresh() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("Forbidden"))

        val client = GrokClient(http, overrides("grok", "grok-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("g1", ProviderId.GROK.id),
                AccountSecret(accessToken = "tok", refreshToken = "old-refresh"),
            )
        }

        assertTrue(e.isAuthError)
        assertEquals(403, e.statusCode)
        assertEquals(1, server.requestCount)
        assertEquals("/v1/billing?format=credits", server.takeRequest().path)
        assertNull(e.updatedSecret)
    }

    @Test
    fun grok401RefreshesAndRetries() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-grok-access","refresh_token":"rotated-grok-refresh","expires_in":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"remaining_credits":10,"total_credits":100}""",
            ),
        )

        val client = GrokClient(http, overrides("grok", "grok-oauth"))
        val result = client.probe(
            ConfiguredAccount("g1", ProviderId.GROK.id),
            AccountSecret(accessToken = "stale-access", refreshToken = "old-refresh"),
        )

        assertEquals("new-grok-access", result.updatedSecret?.accessToken)
        val line = result.lines.single() as MetricLine.Progress
        assertEquals(90.0, line.used, 0.01)
        assertEquals("/v1/billing?format=credits", server.takeRequest().path)
        assertEquals("/oauth2/token", server.takeRequest().path)
        assertEquals("/v1/billing?format=credits", server.takeRequest().path)
    }

    @Test
    fun probeCursorGrokBot403WithoutTokenExpiryBodyDoesNotReExchange() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("Forbidden"))

        val client = GrokClient(http, overrides("cursor"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("g1", ProviderId.GROK.id),
                AccountSecret(
                    apiKey = "crsr_test_key",
                    accessToken = "valid-session",
                    refreshToken = "some-refresh",
                ),
            )
        }

        assertFalse(e.isAuthError)
        assertEquals(403, e.statusCode)
        assertNull(e.updatedSecret)
        assertEquals(1, server.requestCount)
        assertEquals("/aiserver.v1.DashboardService/GetSandUsageStatus", server.takeRequest().path)
    }

    @Test
    fun factory403WithoutTokenExpiryBodyDoesNotRefresh() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"forbidden"}"""))

        val client = FactoryClient(http, overrides("factory", "factory-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("f1", ProviderId.FACTORY.id),
                AccountSecret(accessToken = "tok", refreshToken = "old-refresh"),
            )
        }

        assertTrue(e.isAuthError)
        assertEquals(1, server.requestCount)
        assertEquals("/api/organization/subscription/usage", server.takeRequest().path)
        assertNull(e.updatedSecret)
    }

    @Test
    fun factory401RefreshesAndRetries() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-factory-access","refresh_token":"rotated-factory-refresh"}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"usage":{"standard":{"orgTotalTokensUsed":10,"totalAllowance":100}}}""",
            ),
        )

        val client = FactoryClient(http, overrides("factory", "factory-oauth"))
        val result = client.probe(
            ConfiguredAccount("f1", ProviderId.FACTORY.id),
            AccountSecret(accessToken = "stale-access", refreshToken = "old-refresh"),
        )

        assertEquals("new-factory-access", result.updatedSecret?.accessToken)
        assertEquals("rotated-factory-refresh", result.updatedSecret?.refreshToken)
        val line = result.lines.single() as MetricLine.Progress
        assertEquals(10.0, line.used, 0.01)
        assertEquals("/api/organization/subscription/usage", server.takeRequest().path)
        assertEquals("/user_management/authenticate", server.takeRequest().path)
        assertEquals("/api/organization/subscription/usage", server.takeRequest().path)
    }

    @Test
    fun kiro403WithoutTokenExpiryBodyDoesNotRefresh() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("Forbidden"))

        val client = KiroClient(http, overrides("kiro", "kiro-oauth"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("kr1", ProviderId.KIRO.id),
                AccountSecret(accessToken = "tok", refreshToken = "old-refresh"),
            )
        }

        assertTrue(e.isAuthError)
        assertEquals(1, server.requestCount)
        assertTrue(server.takeRequest().path.orEmpty().startsWith("/getUsageLimits?"))
        assertNull(e.updatedSecret)
    }

    @Test
    fun kiro401RefreshesAndRetries() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"accessToken":"new-kiro-access","refreshToken":"rotated-kiro-refresh","expiresIn":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"usageBreakdownList":[{"currentUsageWithPrecision":20,"usageLimitWithPrecision":100,"displayName":"Credits"}],"subscriptionInfo":{"subscriptionTitle":"Pro"}}""",
            ),
        )

        val client = KiroClient(http, overrides("kiro", "kiro-oauth"))
        val result = client.probe(
            ConfiguredAccount("kr1", ProviderId.KIRO.id),
            AccountSecret(accessToken = "stale-access", refreshToken = "old-refresh"),
        )

        assertEquals("Pro", result.plan)
        assertEquals("new-kiro-access", result.updatedSecret?.accessToken)
        assertEquals("rotated-kiro-refresh", result.updatedSecret?.refreshToken)
        val line = result.lines.single() as MetricLine.Progress
        assertEquals(20.0, line.used, 0.01)

        assertTrue(server.takeRequest().path.orEmpty().startsWith("/getUsageLimits?"))
        val refreshReq = server.takeRequest()
        assertEquals("/refreshToken", refreshReq.path)
        val body = ProviderHttpSupport.tryParseObject(refreshReq.body.readUtf8())
        assertEquals("old-refresh", body?.strOrNull("refreshToken"))
        assertTrue(server.takeRequest().path.orEmpty().startsWith("/getUsageLimits?"))
    }

    @Test
    fun antigravity403WithoutTokenExpiryBodyDoesNotRefresh() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(403).setBody("""{"error":{"message":"project denied"}}"""),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiSummaryBody()))

        val result = antigravityClient().probe(
            ConfiguredAccount("ag1", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.tok", refreshToken = "1//old"),
        )

        assertNull(result.updatedSecret)
        val line = result.lines.single() as MetricLine.Progress
        assertEquals(25.0, line.used, 0.01)
        assertEquals(2, server.requestCount)
        assertEquals("/v1internal:loadCodeAssist", server.takeRequest().path)
        assertEquals("/v1internal:retrieveUserQuotaSummary", server.takeRequest().path)
    }

    @Test
    fun antigravity403WithExplicitInvalidTokenBodyRefreshes() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"invalid_token"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"ya29.refreshed","refresh_token":"1//rotated","expires_in":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"cloudaicompanionProject":"proj-1"}"""),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiSummaryBody()))

        val result = antigravityClient().probe(
            ConfiguredAccount("ag1", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.stale", refreshToken = "1//old"),
        )

        assertEquals("ya29.refreshed", result.updatedSecret?.accessToken)
        assertEquals("1//rotated", result.updatedSecret?.refreshToken)
        assertEquals("/v1internal:loadCodeAssist", server.takeRequest().path)
        assertEquals("/token", server.takeRequest().path)
        val retriedLoad = server.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", retriedLoad.path)
        assertEquals("Bearer ya29.refreshed", retriedLoad.getHeader("Authorization"))
        val summaryReq = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", summaryReq.path)
        assertEquals("Bearer ya29.refreshed", summaryReq.getHeader("Authorization"))
    }

    @Test
    fun antigravity401RefreshesAndRetries() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"ya29.refreshed","refresh_token":"1//rotated","expires_in":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"cloudaicompanionProject":"proj-1"}"""),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiSummaryBody()))

        val result = antigravityClient().probe(
            ConfiguredAccount("ag1", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.stale", refreshToken = "1//old"),
        )

        assertEquals("ya29.refreshed", result.updatedSecret?.accessToken)
        assertEquals("1//rotated", result.updatedSecret?.refreshToken)
        assertEquals("/v1internal:loadCodeAssist", server.takeRequest().path)
        assertEquals("/token", server.takeRequest().path)
        assertEquals("/v1internal:loadCodeAssist", server.takeRequest().path)
        assertEquals("/v1internal:retrieveUserQuotaSummary", server.takeRequest().path)
    }

    @Test
    fun cursor403WithoutTokenExpiryBodyDoesNotRefresh() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("Forbidden"))

        val client = CursorClient(http, overrides("cursor", "cursor-web"))
        val e = expectProbeFailure {
            client.probe(
                ConfiguredAccount("c1", ProviderId.CURSOR.id),
                AccountSecret(accessToken = "tok", refreshToken = "old-refresh"),
            )
        }

        assertTrue(e.isAuthError)
        assertEquals(403, e.statusCode)
        assertEquals(1, server.requestCount)
        assertEquals("/aiserver.v1.DashboardService/GetCurrentPeriodUsage", server.takeRequest().path)
        assertNull(e.updatedSecret)
    }

    @Test
    fun cursor403WithExplicitInvalidTokenBodyRefreshes() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"invalid_token"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-cursor-access","refresh_token":"rotated-cursor-refresh","expires_in":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"billingCycleStart":"2026-10-18T06:32:13Z","billingCycleEnd":"2026-10-25T06:32:13Z","planUsage":{"totalPercentUsed":42.5}}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"isMerged":true,"planInfo":{"planName":"Ultra"}}"""),
        )

        val client = CursorClient(http, overrides("cursor", "cursor-web"))
        val result = client.probe(
            ConfiguredAccount("c1", ProviderId.CURSOR.id),
            AccountSecret(accessToken = "stale-access", refreshToken = "old-refresh"),
        )

        assertEquals("Ultra", result.plan)
        assertEquals("new-cursor-access", result.updatedSecret?.accessToken)
        assertEquals("rotated-cursor-refresh", result.updatedSecret?.refreshToken)
        assertEquals("/aiserver.v1.DashboardService/GetCurrentPeriodUsage", server.takeRequest().path)
        assertEquals("/oauth/token", server.takeRequest().path)
        assertEquals("/aiserver.v1.DashboardService/GetCurrentPeriodUsage", server.takeRequest().path)
    }

    // ---------------------------------------------------------------------
    // Cursor refresh_token persistence
    // ---------------------------------------------------------------------

    @Test
    fun cursor401RefreshPersistsNewRefreshToken() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-cursor-access","refresh_token":"rotated-cursor-refresh","expires_in":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"billingCycleStart":"2026-10-18T06:32:13Z","billingCycleEnd":"2026-10-25T06:32:13Z","planUsage":{"totalPercentUsed":42.5}}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"isMerged":true,"planInfo":{"planName":"Ultra"}}"""),
        )

        val client = CursorClient(http, overrides("cursor", "cursor-web"))
        val result = client.probe(
            ConfiguredAccount("c1", ProviderId.CURSOR.id),
            AccountSecret(accessToken = "stale-access", refreshToken = "old-refresh"),
        )

        assertEquals("new-cursor-access", result.updatedSecret?.accessToken)
        assertEquals("rotated-cursor-refresh", result.updatedSecret?.refreshToken)
        assertEquals("Ultra", result.plan)
    }

    @Test
    fun cursorRefreshIgnoresBlankOrMissingRefreshToken() = runTest {
        val client = CursorClient(http, overrides("cursor", "cursor-web"))

        // Blank refresh_token in the response keeps the stored one.
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-cursor-access","refresh_token":"   ","expires_in":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"billingCycleStart":"2026-10-18T06:32:13Z","billingCycleEnd":"2026-10-25T06:32:13Z","planUsage":{"totalPercentUsed":42.5}}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"isMerged":true,"planInfo":{"planName":"Ultra"}}"""),
        )

        val blankResult = client.probe(
            ConfiguredAccount("c1", ProviderId.CURSOR.id),
            AccountSecret(accessToken = "stale-access", refreshToken = "old-refresh"),
        )
        assertEquals("new-cursor-access", blankResult.updatedSecret?.accessToken)
        assertEquals("old-refresh", blankResult.updatedSecret?.refreshToken)

        // Missing refresh_token in the response keeps the stored one too.
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"new-cursor-access-2","expires_in":3600}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"billingCycleStart":"2026-10-18T06:32:13Z","billingCycleEnd":"2026-10-25T06:32:13Z","planUsage":{"totalPercentUsed":42.5}}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"isMerged":true,"planInfo":{"planName":"Ultra"}}"""),
        )

        val missingResult = client.probe(
            ConfiguredAccount("c1", ProviderId.CURSOR.id),
            AccountSecret(accessToken = "stale-access", refreshToken = "old-refresh"),
        )
        assertEquals("new-cursor-access-2", missingResult.updatedSecret?.accessToken)
        assertEquals("old-refresh", missingResult.updatedSecret?.refreshToken)
    }

    // ---------------------------------------------------------------------
    // buildJsonObject request bodies
    // ---------------------------------------------------------------------

    @Test
    fun antigravityProjectRequestBodyIsValidJsonAndEscapesProjectId() = runTest {
        val projectId = "proj-\"quoted\"\\path"
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiSummaryBody()))

        val client = AntigravityClient(http, overrides("antigravity", "antigravity-daily"))
        val result = client.probe(
            ConfiguredAccount("ag1", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.tok", accountId = projectId),
        )

        assertEquals(1, result.lines.size)
        assertEquals(2, server.requestCount)
        val loadReq = server.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", loadReq.path)
        assertEquals("{}", loadReq.body.readUtf8())
        val summaryReq = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", summaryReq.path)
        val rawBody = summaryReq.body.readUtf8()
        val parsed = ProviderHttpSupport.tryParseObject(rawBody)
        assertTrue("summary body must be valid JSON: $rawBody", parsed != null)
        assertEquals(projectId, parsed?.strOrNull("project"))
    }

    @Test
    fun antigravityOAuthOnboardRequestBodiesAreValidJsonAndEscaped() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"ya29.acc","refresh_token":"1//ref","expires_in":3600}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"email":"dev@example.com"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"allowedTiers":[{"id":"tier-\"quoted\"","isDefault":true}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"done":true,"response":{"cloudaicompanionProject":"proj-onboard"}}""",
            ),
        )

        val client = AntigravityOAuthClient(
            http = http,
            overrides = overrides("google-oauth", "google-userinfo", "antigravity-daily"),
            clientIdProvider = { "test-client-id" },
            clientSecretProvider = { "test-client-secret" },
        )
        val res = client.exchangeCodeForTokens("code-1", "verifier-1")

        assertEquals("proj-onboard", res.projectId)
        assertEquals("/token", server.takeRequest().path)
        assertEquals("/oauth2/v1/userinfo?alt=json", server.takeRequest().path)

        val loadReq = server.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", loadReq.path)
        val loadRaw = loadReq.body.readUtf8()
        val loadJson = ProviderHttpSupport.tryParseObject(loadRaw)
        assertTrue("loadCodeAssist body must be valid JSON: $loadRaw", loadJson != null)
        assertEquals("ANTIGRAVITY", loadJson?.objOrNull("metadata")?.strOrNull("ideType"))

        val onboardReq = server.takeRequest()
        assertEquals("/v1internal:onboardUser", onboardReq.path)
        val onboardRaw = onboardReq.body.readUtf8()
        val onboardJson = ProviderHttpSupport.tryParseObject(onboardRaw)
        assertTrue("onboardUser body must be valid JSON: $onboardRaw", onboardJson != null)
        assertEquals("tier-\"quoted\"", onboardJson?.strOrNull("tier_id"))
        val metadata = onboardJson?.objOrNull("metadata")
        assertEquals("ANTIGRAVITY", metadata?.strOrNull("ide_type"))
        assertEquals(AntigravityOAuthConfig.ANTIGRAVITY_IDE_VERSION, metadata?.strOrNull("ide_version"))
        assertEquals("antigravity", metadata?.strOrNull("ide_name"))
    }

    // ---------------------------------------------------------------------
    // Codex non-finite numeric guards
    // ---------------------------------------------------------------------

    @Test
    fun codexIgnoresNaNAndInfinityUsagePercentHeaders() = runTest {
        val client = CodexClient(http, overrides("codex"))

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("x-codex-primary-used-percent", "NaN")
                .addHeader("x-codex-secondary-used-percent", "Infinity")
                .setBody(
                    """{"plan_type":"pro","rate_limit":{"primary_window":{"reset_after_seconds":3600,"limit_window_seconds":18000},"secondary_window":{"used_percent":40,"reset_after_seconds":86400,"limit_window_seconds":604800}}}""",
                ),
        )

        val first = client.probe(
            ConfiguredAccount("x1", ProviderId.CODEX.id),
            AccountSecret(accessToken = "tok"),
        )
        assertTrue(first.lines.none { it.label == "Session (5h)" })
        assertTrue(first.lines.all { it is MetricLine.Progress && it.used.isFinite() })
        val only = first.lines.single() as MetricLine.Progress
        assertEquals("Weekly (7d)", only.label)
        assertEquals(40.0, only.used, 0.01)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("x-codex-primary-used-percent", "NaN")
                .addHeader("x-codex-secondary-used-percent", "Infinity")
                .setBody(
                    """{"plan_type":"pro","rate_limit":{"primary_window":{"used_percent":12,"reset_after_seconds":3600,"limit_window_seconds":18000},"secondary_window":{"used_percent":40,"reset_after_seconds":86400,"limit_window_seconds":604800}}}""",
                ),
        )

        val second = client.probe(
            ConfiguredAccount("x1", ProviderId.CODEX.id),
            AccountSecret(accessToken = "tok"),
        )
        val session = second.lines.first { it.label == "Session (5h)" } as MetricLine.Progress
        assertEquals(12.0, session.used, 0.01)
        assertTrue(session.used.isFinite())
        val weekly = second.lines.first { it.label == "Weekly (7d)" } as MetricLine.Progress
        assertEquals(40.0, weekly.used, 0.01)
        assertTrue(weekly.used.isFinite())
    }
}
