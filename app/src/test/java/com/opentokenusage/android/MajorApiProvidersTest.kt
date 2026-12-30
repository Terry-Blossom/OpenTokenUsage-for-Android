package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.AnthropicApiClient
import com.opentokenusage.android.data.network.clients.GroqClient
import com.opentokenusage.android.data.network.clients.MAX_COST_REPORT_PAGES
import com.opentokenusage.android.data.network.clients.OpenAiApiClient
import com.opentokenusage.android.data.network.clients.ProviderClientRegistry
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.data.network.clients.SambaNovaClient
import com.opentokenusage.android.data.network.clients.SiliconFlowClient
import com.opentokenusage.android.data.network.clients.parseRateLimitResetDurationMs
import com.opentokenusage.android.domain.logic.CredentialInputParser
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.MiniMaxRegion
import com.opentokenusage.android.domain.model.ProviderAuthMode
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.ui.theme.ProviderVisuals
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.time.Instant

class MajorApiProvidersTest {
    private lateinit var server: MockWebServer
    private lateinit var cnServer: MockWebServer
    private val http = OkHttpClient()
    private val fixedNowMs = Instant.parse("2026-11-15T12:00:00Z").toEpochMilli()
    private val expectedMonthStartEpochSec = Instant.parse("2026-11-01T00:00:00Z").epochSecond
    private val expectedMonthStartIso = "2026-11-01T00:00:00Z"

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        cnServer = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
        cnServer.shutdown()
    }

    private fun baseUrl(s: MockWebServer = server): String = s.url("/").toString().trimEnd('/')

    private fun overrides(id: String): ProviderEndpointOverrides =
        ProviderEndpointOverrides(mapOf(id to baseUrl()))

    @Test
    fun parseRateLimitResetDurationHandlesCompoundSimpleAndInvalidValues() {
        assertEquals(179_560L, parseRateLimitResetDurationMs("2m59.56s"))
        assertEquals(3_723_000L, parseRateLimitResetDurationMs("1h2m3s"))
        assertEquals(7_660L, parseRateLimitResetDurationMs("7.66s"))
        assertEquals(500L, parseRateLimitResetDurationMs("500ms"))
        assertEquals(150L, parseRateLimitResetDurationMs("150ms"))
        assertEquals(12_000L, parseRateLimitResetDurationMs("12"))
        assertEquals(12_500L, parseRateLimitResetDurationMs("12.5"))
        assertEquals(1_000L, parseRateLimitResetDurationMs("1s"))
        assertNull(parseRateLimitResetDurationMs(null))
        assertNull(parseRateLimitResetDurationMs(""))
        assertNull(parseRateLimitResetDurationMs("   "))
        assertNull(parseRateLimitResetDurationMs("0s"))
        assertNull(parseRateLimitResetDurationMs("invalid"))
        assertNull(parseRateLimitResetDurationMs("2m5x"))
    }

    @Test
    fun registryCatalogAndParserSupportAllFiveMajorProviders() {
        val registry = ProviderClientRegistry(http)
        val expected = listOf(
            ProviderId.GROQ to GroqClient::class.java,
            ProviderId.SAMBANOVA to SambaNovaClient::class.java,
            ProviderId.SILICONFLOW to SiliconFlowClient::class.java,
            ProviderId.OPENAI_API to OpenAiApiClient::class.java,
            ProviderId.ANTHROPIC_API to AnthropicApiClient::class.java,
        )

        for ((provider, clientClass) in expected) {
            assertEquals(ProviderAuthMode.API_KEY, provider.authMode)
            assertFalse(provider.isVoiceAi)
            assertTrue(clientClass.isInstance(registry.clientFor(provider.id)))
            assertNotEquals(R.drawable.ic_launcher_foreground, ProviderVisuals.iconRes(provider.id))

            val parsed = CredentialInputParser.parse(provider, "  sk-test-${provider.id}  ")
            assertEquals("sk-test-${provider.id}", parsed.secret.apiKey)
            assertEquals("", parsed.secret.accessToken)
        }
        assertEquals(36, ProviderId.entries.size)
        assertTrue(ProviderId.MINIMAX.supportsRegion)
        assertTrue(ProviderId.SILICONFLOW.supportsRegion)
        assertFalse(ProviderId.OPENAI_API.supportsRegion)
    }

    @Test
    fun groqSelectsPreferredModelSendsMinChatRequestAndParsesRateLimitHeaders() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "data": [
                    {"id": "whisper-large-v3"},
                    {"id": "playai-tts"},
                    {"id": "llama-3.3-70b-versatile"},
                    {"id": "LLAMA-3.1-8B-INSTANT"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("X-RateLimit-Limit-Requests", "14400")
                .addHeader("X-RateLimit-Remaining-Requests", "14399")
                .addHeader("X-RateLimit-Reset-Requests", "2m59.56s")
                .addHeader("X-RateLimit-Limit-Tokens", "6000")
                .addHeader("X-RateLimit-Remaining-Tokens", "5990")
                .addHeader("X-RateLimit-Reset-Tokens", "7.66s")
                .setBody("""{"id":"chatcmpl-1","choices":[]}"""),
        )

        val client = GroqClient(http, overrides("groq"))
        val result = client.probe(
            ConfiguredAccount("gq1", ProviderId.GROQ.id),
            AccountSecret(apiKey = "gsk_test"),
            fixedNowMs,
        )

        assertEquals("LLAMA-3.1-8B-INSTANT", result.plan)
        val modelsReq = server.takeRequest()
        assertEquals("/models", modelsReq.path)
        assertEquals("Bearer gsk_test", modelsReq.getHeader("Authorization"))

        val chatReq = server.takeRequest()
        assertEquals("/chat/completions", chatReq.path)
        assertEquals("POST", chatReq.method)
        val reqJson = Json.parseToJsonElement(chatReq.body.readUtf8()).jsonObject
        assertEquals("LLAMA-3.1-8B-INSTANT", reqJson["model"]?.jsonPrimitive?.content)
        assertEquals(1, reqJson["max_tokens"]?.jsonPrimitive?.int)
        assertEquals(".", reqJson["messages"]?.jsonArray?.first()?.jsonObject?.get("content")?.jsonPrimitive?.content)

        assertEquals(2, result.lines.size)
        val rpd = result.lines[0] as MetricLine.Progress
        assertEquals("RPD", rpd.label)
        assertEquals(1.0, rpd.used, 0.001)
        assertEquals(14400.0, rpd.limit, 0.001)
        assertEquals(MetricFormat.Count("req"), rpd.format)
        assertEquals("overview", rpd.scope)
        assertEquals("daily", rpd.period)
        assertEquals(1, rpd.primaryOrder)
        assertEquals(fixedNowMs + 179_560L, rpd.resetsAtMs)

        val tpm = result.lines[1] as MetricLine.Progress
        assertEquals("TPM", tpm.label)
        assertEquals(10.0, tpm.used, 0.001)
        assertEquals(6000.0, tpm.limit, 0.001)
        assertEquals(MetricFormat.Count("tok"), tpm.format)
        assertEquals("detail", tpm.scope)
        assertEquals(2, tpm.primaryOrder)
        assertEquals(fixedNowMs + 7_660L, tpm.resetsAtMs)
    }

    @Test
    fun sambaNovaSkipsNonChatModelsAndEscapesModelId() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "data": [
                    {"id": "distil-whisper-large"},
                    {"id": "llama-guard-3-8b"},
                    {"id": "text-embed-v1"},
                    {"id": "orpheus-tts"},
                    {"id": "omni-moderation"},
                    {"id": "bge-reranker"},
                    {"id": "custom/chat\"model"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("x-ratelimit-limit-requests", "100")
                .addHeader("x-ratelimit-remaining-requests", "75")
                .addHeader("x-ratelimit-reset-requests", "500ms")
                .setBody("""{"choices":[]}"""),
        )

        val client = SambaNovaClient(http, overrides("sambanova"))
        val result = client.probe(
            ConfiguredAccount("sn1", ProviderId.SAMBANOVA.id),
            AccountSecret(apiKey = "sn_test"),
            fixedNowMs,
        )

        assertEquals("custom/chat\"model", result.plan)
        server.takeRequest()
        val chatReq = server.takeRequest()
        val reqJson = Json.parseToJsonElement(chatReq.body.readUtf8()).jsonObject
        assertEquals("custom/chat\"model", reqJson["model"]?.jsonPrimitive?.content)
        val rpd = result.lines.single() as MetricLine.Progress
        assertEquals(25.0, rpd.used, 0.001)
        assertEquals(fixedNowMs + 500L, rpd.resetsAtMs)
    }

    @Test
    fun groqHandlesMissingHeadersAndAuthOrRateLimitErrors() = runTest {
        val client = GroqClient(http, overrides("groq"))
        val account = ConfiguredAccount("gq1", ProviderId.GROQ.id)

        // Missing headers -> parse error
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"llama-3.1-8b-instant"}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[]}"""))
        try {
            client.probe(account, AccountSecret(apiKey = "gsk"), fixedNowMs)
            fail("Expected parse error when rate limit headers are missing")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertTrue(e.message.contains("Groq"))
        }

        // 401 on /models
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            client.probe(account, AccountSecret(apiKey = "bad"), fixedNowMs)
            fail("Expected auth error")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
        }

        // 429 on /chat/completions
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"llama-3.1-8b-instant"}]}"""))
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "60"))
        try {
            client.probe(account, AccountSecret(apiKey = "gsk"), fixedNowMs)
            fail("Expected rate limit error")
        } catch (e: ProviderProbeException) {
            assertEquals(429, e.statusCode)
            assertEquals(60_000L, e.retryAfterMs)
        }
    }

    @Test
    fun siliconFlowUsesSelectedRegionEndpointOnlyWithoutCrossDomainFallback() = runTest {
        val dualOverrides = ProviderEndpointOverrides(
            mapOf(
                "siliconflow-global" to baseUrl(server),
                "siliconflow-cn" to baseUrl(cnServer),
            ),
        )
        val client = SiliconFlowClient(http, dualOverrides)
        val globalAccount = ConfiguredAccount("sf-global", ProviderId.SILICONFLOW.id, region = MiniMaxRegion.GLOBAL)
        val cnAccount = ConfiguredAccount("sf-cn", ProviderId.SILICONFLOW.id, region = MiniMaxRegion.CN)

        // Global .com success: only the .com endpoint is called.
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "data": {
                    "totalBalance": "12.50",
                    "chargeBalance": "10.00",
                    "balance": "2.50",
                    "status": "normal"
                  }
                }
                """.trimIndent(),
            ),
        )
        val globalResult = client.probe(globalAccount, AccountSecret(apiKey = "sf-global"), fixedNowMs)
        assertEquals("Global", globalResult.plan)
        assertEquals("/v1/user/info", server.takeRequest().path)
        assertEquals("$12.50", (globalResult.lines[0] as MetricLine.Text).value)
        assertEquals("overview", globalResult.lines[0].scope)
        assertEquals("$10.00", (globalResult.lines[1] as MetricLine.Text).value)
        assertEquals("$2.50", (globalResult.lines[2] as MetricLine.Text).value)
        assertEquals("normal", (globalResult.lines[3] as MetricLine.Text).value)
        assertEquals(0, cnServer.requestCount)

        // CN account sends only to .cn even when .com would accept the key.
        val globalRequestsBeforeCn = server.requestCount
        cnServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"data":{"totalBalance":88.4,"chargeBalance":80.0,"balance":8.4,"status":"active"}}""",
            ),
        )
        val cnResult = client.probe(cnAccount, AccountSecret(apiKey = "sf-cn"), fixedNowMs)
        assertEquals("CN", cnResult.plan)
        assertEquals("/v1/user/info", cnServer.takeRequest().path)
        assertEquals("¥88.40", (cnResult.lines[0] as MetricLine.Text).value)
        assertEquals("¥80.00", (cnResult.lines[1] as MetricLine.Text).value)
        assertEquals("¥8.40", (cnResult.lines[2] as MetricLine.Text).value)
        assertEquals("active", (cnResult.lines[3] as MetricLine.Text).value)
        assertEquals(globalRequestsBeforeCn, server.requestCount)

        // 401 on .cn must not fall back to .com.
        val cnRequestsBefore401 = cnServer.requestCount
        cnServer.enqueue(MockResponse().setResponseCode(401))
        try {
            client.probe(cnAccount, AccountSecret(apiKey = "bad-cn"), fixedNowMs)
            fail("Expected auth error on .cn")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
        }
        assertEquals(cnRequestsBefore401 + 1, cnServer.requestCount)
        assertEquals(globalRequestsBeforeCn, server.requestCount)

        // 401 on .com must not fall back to .cn.
        val cnRequestsBeforeGlobal401 = cnServer.requestCount
        val globalRequestsBefore401 = server.requestCount
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            client.probe(globalAccount, AccountSecret(apiKey = "bad-global"), fixedNowMs)
            fail("Expected auth error on .com")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
        }
        assertEquals(globalRequestsBefore401 + 1, server.requestCount)
        assertEquals(cnRequestsBeforeGlobal401, cnServer.requestCount)

        // Parse error on .com
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":{}}"""))
        try {
            client.probe(globalAccount, AccountSecret(apiKey = "sf-global"), fixedNowMs)
            fail("Expected parse error")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertTrue(e.message.contains("SiliconFlow"))
        }
    }

    @Test
    fun siliconFlowLegacyOverrideKeySendsSingleRequest() = runTest {
        val client = SiliconFlowClient(http, overrides("siliconflow"))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"data":{"totalBalance":3.5}}""",
            ),
        )
        val result = client.probe(
            ConfiguredAccount("sf-legacy", ProviderId.SILICONFLOW.id, region = MiniMaxRegion.CN),
            AccountSecret(apiKey = "sf-legacy-key"),
            fixedNowMs,
        )
        assertEquals("Global", result.plan)
        assertEquals("$3.50", (result.lines.single() as MetricLine.Text).value)
        assertEquals(1, server.requestCount)
        assertEquals(0, cnServer.requestCount)
    }

    @Test
    fun openAiApiSumsMultiPageMonthlyCostsAndHandlesErrors() = runTest {
        val client = OpenAiApiClient(http, overrides("openai-api"))
        val account = ConfiguredAccount("oa1", ProviderId.OPENAI_API.id)

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "data": [
                    {
                      "results": [
                        {"amount": {"value": 12.34, "currency": "usd"}},
                        {"amount": {"value": "7.66", "currency": "usd"}}
                      ]
                    }
                  ],
                  "has_more": true,
                  "next_page": "cur/1+2"
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "data": [
                    {"results": [{"amount": {"value": 5.5, "currency": "usd"}}]}
                  ],
                  "has_more": false,
                  "next_page": null
                }
                """.trimIndent(),
            ),
        )

        val result = client.probe(account, AccountSecret(apiKey = "sk-admin-test"), fixedNowMs)
        assertEquals("API", result.plan)
        assertEquals("$25.50", (result.lines.single() as MetricLine.Text).value)

        val req1 = server.takeRequest()
        assertEquals("/v1/organization/costs?start_time=$expectedMonthStartEpochSec&limit=31", req1.path)
        assertEquals("Bearer sk-admin-test", req1.getHeader("Authorization"))
        val req2 = server.takeRequest()
        assertEquals("/v1/organization/costs?start_time=$expectedMonthStartEpochSec&limit=31&page=cur%2F1%2B2", req2.path)

        // 401
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            client.probe(account, AccountSecret(apiKey = "bad"), fixedNowMs)
            fail("Expected 401")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
        }

        // 429
        server.enqueue(MockResponse().setResponseCode(429))
        try {
            client.probe(account, AccountSecret(apiKey = "sk-admin-test"), fixedNowMs)
            fail("Expected 429")
        } catch (e: ProviderProbeException) {
            assertEquals(429, e.statusCode)
        }

        // Parse error
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"oops":true}"""))
        try {
            client.probe(account, AccountSecret(apiKey = "sk-admin-test"), fixedNowMs)
            fail("Expected parse error")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertTrue(e.message.contains("OpenAI API"))
        }
    }

    @Test
    fun anthropicApiConvertsCentsAcrossPagesSendsVersionHeaderAndHandlesErrors() = runTest {
        val client = AnthropicApiClient(http, overrides("anthropic-api"))
        val account = ConfiguredAccount("aa1", ProviderId.ANTHROPIC_API.id)

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "data": [
                    {"results": [{"amount": "41280.000000"}]}
                  ],
                  "has_more": true,
                  "next_page": "page_2"
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "data": [
                    {"results": [{"amount": "120.000000"}]}
                  ],
                  "has_more": false,
                  "next_page": null
                }
                """.trimIndent(),
            ),
        )

        val result = client.probe(account, AccountSecret(apiKey = "sk-ant-admin-test"), fixedNowMs)
        assertEquals("API", result.plan)
        assertEquals("$414.00", (result.lines.single() as MetricLine.Text).value)

        val req1 = server.takeRequest()
        assertEquals("/v1/organizations/cost_report?starting_at=$expectedMonthStartIso&limit=31", req1.path)
        assertEquals("sk-ant-admin-test", req1.getHeader("x-api-key"))
        assertEquals("2023-06-01", req1.getHeader("anthropic-version"))
        val req2 = server.takeRequest()
        assertEquals("/v1/organizations/cost_report?starting_at=$expectedMonthStartIso&limit=31&page=page_2", req2.path)

        // 401
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            client.probe(account, AccountSecret(apiKey = "bad"), fixedNowMs)
            fail("Expected 401")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
        }

        // 429
        server.enqueue(MockResponse().setResponseCode(429))
        try {
            client.probe(account, AccountSecret(apiKey = "sk-ant-admin-test"), fixedNowMs)
            fail("Expected 429")
        } catch (e: ProviderProbeException) {
            assertEquals(429, e.statusCode)
        }

        // Parse error
        server.enqueue(MockResponse().setResponseCode(200).setBody("""not-json"""))
        try {
            client.probe(account, AccountSecret(apiKey = "sk-ant-admin-test"), fixedNowMs)
            fail("Expected parse error")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertTrue(e.message.contains("Anthropic API"))
        }
    }

    @Test
    fun openAiApiAddsDetailNoteWhenCostReportPagesHitLimit() = runTest {
        val client = OpenAiApiClient(http, overrides("openai-api"))
        val account = ConfiguredAccount("oa1", ProviderId.OPENAI_API.id)
        repeat(MAX_COST_REPORT_PAGES) { page ->
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "data": [{"results": [{"amount": {"value": 1.25, "currency": "usd"}}]}],
                      "has_more": true,
                      "next_page": "page-${page + 2}"
                    }
                    """.trimIndent(),
                ),
            )
        }

        val result = client.probe(account, AccountSecret(apiKey = "sk-admin-test"), fixedNowMs)
        assertEquals(2, result.lines.size)
        val usage = result.lines[0] as MetricLine.Text
        assertEquals("$6.25", usage.value)
        val note = result.lines[1] as MetricLine.Text
        assertEquals("注記", note.label)
        assertEquals("一部のみ集計（5ページ上限に到達）", note.value)
        assertEquals("detail", note.scope)
        assertEquals(MAX_COST_REPORT_PAGES, server.requestCount)
        assertEquals(
            "/v1/organization/costs?start_time=$expectedMonthStartEpochSec&limit=31",
            server.takeRequest().path,
        )
        assertEquals(
            "/v1/organization/costs?start_time=$expectedMonthStartEpochSec&limit=31&page=page-2",
            server.takeRequest().path,
        )
        repeat(MAX_COST_REPORT_PAGES - 2) { server.takeRequest() }
    }

    @Test
    fun anthropicApiAddsDetailNoteWhenCostReportPagesHitLimit() = runTest {
        val client = AnthropicApiClient(http, overrides("anthropic-api"))
        val account = ConfiguredAccount("aa1", ProviderId.ANTHROPIC_API.id)
        repeat(MAX_COST_REPORT_PAGES) { page ->
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "data": [{"results": [{"amount": "100.000000"}]}],
                      "has_more": true,
                      "next_page": "p${page + 2}"
                    }
                    """.trimIndent(),
                ),
            )
        }

        val result = client.probe(account, AccountSecret(apiKey = "sk-ant-admin-test"), fixedNowMs)
        assertEquals(2, result.lines.size)
        val usage = result.lines[0] as MetricLine.Text
        assertEquals("$5.00", usage.value)
        val note = result.lines[1] as MetricLine.Text
        assertEquals("注記", note.label)
        assertEquals("一部のみ集計（5ページ上限に到達）", note.value)
        assertEquals("detail", note.scope)
        assertEquals(MAX_COST_REPORT_PAGES, server.requestCount)
        assertEquals(
            "/v1/organizations/cost_report?starting_at=$expectedMonthStartIso&limit=31",
            server.takeRequest().path,
        )
        assertEquals(
            "/v1/organizations/cost_report?starting_at=$expectedMonthStartIso&limit=31&page=p2",
            server.takeRequest().path,
        )
        repeat(MAX_COST_REPORT_PAGES - 2) { server.takeRequest() }
    }

    @Test
    fun costReportOmitsLimitNoteWhenLastPageCompletesWithinLimit() = runTest {
        val client = OpenAiApiClient(http, overrides("openai-api"))
        val account = ConfiguredAccount("oa1", ProviderId.OPENAI_API.id)
        repeat(MAX_COST_REPORT_PAGES - 1) { page ->
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "data": [{"results": [{"amount": {"value": 1.0, "currency": "usd"}}]}],
                      "has_more": true,
                      "next_page": "page-${page + 2}"
                    }
                    """.trimIndent(),
                ),
            )
        }
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "data": [{"results": [{"amount": {"value": 1.0, "currency": "usd"}}]}],
                  "has_more": false,
                  "next_page": null
                }
                """.trimIndent(),
            ),
        )

        val result = client.probe(account, AccountSecret(apiKey = "sk-admin-test"), fixedNowMs)
        assertEquals(1, result.lines.size)
        assertEquals("$5.00", (result.lines.single() as MetricLine.Text).value)
        assertEquals(MAX_COST_REPORT_PAGES, server.requestCount)
        repeat(MAX_COST_REPORT_PAGES) { server.takeRequest() }
    }
}
