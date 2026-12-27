package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.DeepgramClient
import com.opentokenusage.android.data.network.clients.ElevenLabsClient
import com.opentokenusage.android.data.network.clients.ProviderClientRegistry
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.data.network.clients.SonioxClient
import com.opentokenusage.android.data.network.clients.SpeechmaticsClient
import com.opentokenusage.android.data.network.clients.requireApiKey
import com.opentokenusage.android.data.network.clients.resolveSonioxProjectBaseUrl
import com.opentokenusage.android.data.network.clients.resolveSpeechmaticsBaseUrl
import com.opentokenusage.android.domain.logic.CredentialInputParser
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderAuthMode
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.util.selectStatusStripLines
import com.opentokenusage.android.util.usageStatusEntries
import com.opentokenusage.android.util.usageStatusIconColor
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.time.Instant

class VoiceAiProviderClientsTest {
    private lateinit var server: MockWebServer
    private lateinit var http: OkHttpClient
    private lateinit var baseUrl: String
    private val fixedNowMs = Instant.parse("2026-12-27T12:00:00Z").toEpochMilli()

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

    private fun overrides(id: String) = ProviderEndpointOverrides(mapOf(id to baseUrl))

    private fun ok(body: String) = MockResponse().setResponseCode(200).setBody(body)

    @Test
    fun metadataRegistryAndCredentialParsingMatchSpec() {
        val voiceAi = listOf(
            ProviderId.SONIOX,
            ProviderId.ELEVENLABS,
            ProviderId.DEEPGRAM,
            ProviderId.SPEECHMATICS,
        )
        for (p in voiceAi) {
            assertTrue("${p.id} must have isVoiceAi=true", p.isVoiceAi)
            assertEquals(ProviderAuthMode.API_KEY, p.authMode)
            val parsed = CredentialInputParser.parse(p, "test-key-${p.id}")
            assertEquals("test-key-${p.id}", parsed.secret.apiKey)
        }
        assertTrue(ProviderId.SPEECHMATICS.supportsCustomHost)
        assertFalse(ProviderId.SONIOX.supportsCustomHost)
        assertFalse(ProviderId.ELEVENLABS.supportsCustomHost)
        assertFalse(ProviderId.DEEPGRAM.supportsCustomHost)

        val registry = ProviderClientRegistry(http)
        assertTrue(registry.clientFor("soniox") is SonioxClient)
        assertTrue(registry.clientFor("elevenlabs") is ElevenLabsClient)
        assertTrue(registry.clientFor("deepgram") is DeepgramClient)
        assertTrue(registry.clientFor("speechmatics") is SpeechmaticsClient)
    }

    @Test
    fun sonioxOrganizationBalanceParsesStringAndNumericFieldsWithBudget() = runTest {
        server.enqueue(
            ok(
                """{
                    "available_balance_usd": "185.50",
                    "used_balance_usd": 14.5,
                    "free_balance_usd": "25.00",
                    "balance_exhausted": true
                }""",
            ),
        )
        server.enqueue(
            ok(
                """{
                    "total_cost_usd": "12.25",
                    "budget_usd": 50
                }""",
            ),
        )

        val client = SonioxClient(http, overrides("soniox"))
        val result = client.probe(
            ConfiguredAccount("s1", ProviderId.SONIOX.id),
            AccountSecret(apiKey = "snx_org_secret"),
            fixedNowMs,
        )

        assertEquals("Organization", result.plan)
        val req1 = server.takeRequest()
        assertEquals("/v1/organization/balance", req1.path)
        assertEquals("Bearer snx_org_secret", req1.getHeader("Authorization"))
        val req2 = server.takeRequest()
        assertEquals("/v1/organization/usage/monthly", req2.path)

        val bal = result.lines[0] as MetricLine.Text
        assertEquals("残高", bal.label)
        assertEquals("$185.50", bal.value)
        assertEquals("overview", bal.scope)

        val used = result.lines[1] as MetricLine.Text
        assertEquals("$14.50", used.value)
        assertEquals("detail", used.scope)

        val free = result.lines[2] as MetricLine.Text
        assertEquals("$25.00", free.value)
        assertEquals("detail", free.scope)

        val status = result.lines[3] as MetricLine.Text
        assertEquals("残高不足", status.value)
        assertEquals("detail", status.scope)

        val monthly = result.lines[4] as MetricLine.Progress
        assertEquals(12.25, monthly.used, 0.001)
        assertEquals(50.0, monthly.limit, 0.001)
        assertEquals(MetricFormat.Dollars, monthly.format)
        assertEquals("monthly", monthly.period)
        assertEquals("detail", monthly.scope)
        assertNull(monthly.primaryOrder)
    }

    @Test
    fun sonioxOrganizationMonthlyUsesOfficialUsageUsdAndDoesNotShadowBalance() = runTest {
        server.enqueue(ok("""{"available_balance_usd": "185.50"}"""))
        server.enqueue(
            ok(
                """{
                    "usage_usd": 12.25,
                    "monthly_budget_usd": "50.00"
                }""",
            ),
        )

        val client = SonioxClient(http, overrides("soniox"))
        val result = client.probe(
            ConfiguredAccount("s1", ProviderId.SONIOX.id),
            AccountSecret(apiKey = "snx_org_secret"),
            fixedNowMs,
        )

        val monthly = result.lines[1] as MetricLine.Progress
        assertEquals(12.25, monthly.used, 0.001)
        assertEquals(50.0, monthly.limit, 0.001)
        assertEquals(MetricFormat.Dollars, monthly.format)
        assertEquals("monthly", monthly.period)
        assertEquals("detail", monthly.scope)

        val snapshot = ProviderSnapshot(
            accountId = "s1",
            providerId = ProviderId.SONIOX.id,
            displayName = "Soniox",
            plan = result.plan,
            lines = result.lines,
            fetchedAtMs = fixedNowMs,
        )
        assertNull(selectStatusStripLines(snapshot))
        val entry = usageStatusEntries(listOf(snapshot)).single()
        assertNull(entry.primary)
        assertEquals("$185.50", entry.primaryText?.value)
    }

    @Test
    fun elevenLabsStatusIconUsesMonochromeTintForLightAndDarkBackgrounds() {
        assertEquals(0xFFFFFFFF.toInt(), usageStatusIconColor("elevenlabs", darkBackground = true))
        assertEquals(0xFF000000.toInt(), usageStatusIconColor("elevenlabs", darkBackground = false))
    }

    @Test
    fun sonioxOrganizationMonthlyWithoutBudgetAddsDetailTextAndHandlesMonthlyFailure() = runTest {
        server.enqueue(ok("""{"available_balance_usd": 42.1}"""))
        server.enqueue(ok("""{"total_cost_usd": 3.45}"""))
        val client = SonioxClient(http, overrides("soniox"))
        val withMonthlyText = client.probe(
            ConfiguredAccount("s1", ProviderId.SONIOX.id),
            AccountSecret(apiKey = "snx_org_1"),
            fixedNowMs,
        )
        assertEquals(2, withMonthlyText.lines.size)
        val detail = withMonthlyText.lines[1] as MetricLine.Text
        assertEquals("$3.45", detail.value)
        assertEquals("detail", detail.scope)

        server.enqueue(ok("""{"available_balance_usd": 10.0}"""))
        server.enqueue(MockResponse().setResponseCode(500).setBody("{}"))
        val withoutMonthly = client.probe(
            ConfiguredAccount("s1", ProviderId.SONIOX.id),
            AccountSecret(apiKey = "snx_org_1"),
            fixedNowMs,
        )
        assertEquals(1, withoutMonthly.lines.size)
        assertEquals("$10.00", (withoutMonthly.lines[0] as MetricLine.Text).value)
    }

    @Test
    fun sonioxProjectKeyFallsBackToUsageSummaryOn401AndSupportsTotalAndArray() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("{}"))
        server.enqueue(
            ok(
                """{
                    "total": {
                        "total_api_cost_usd": "4.20",
                        "total_playground_cost_usd": 1.30
                    }
                }""",
            ),
        )
        val client = SonioxClient(http, overrides("soniox"))
        val totalResult = client.probe(
            ConfiguredAccount("s2", ProviderId.SONIOX.id),
            AccountSecret(apiKey = "proj_key_abc"),
            fixedNowMs,
        )
        assertEquals("Project", totalResult.plan)
        assertEquals("$5.50", (totalResult.lines.single() as MetricLine.Text).value)
        server.takeRequest()
        assertEquals(
            "/v1/usage/summary?start_time=2026-12-01T00:00:00Z&end_time=2026-12-28T00:00:00Z",
            server.takeRequest().path,
        )

        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        server.enqueue(
            ok(
                """{
                    "summary": [
                        {"api_cost_usd": "1.10", "playground_cost_usd": 0.40},
                        {"api_cost_usd": 2.00}
                    ]
                }""",
            ),
        )
        val arrayResult = client.probe(
            ConfiguredAccount("s2", ProviderId.SONIOX.id),
            AccountSecret(apiKey = "proj_key_abc"),
            fixedNowMs,
        )
        assertEquals("$3.50", (arrayResult.lines.single() as MetricLine.Text).value)
        server.takeRequest()
        server.takeRequest()

        // First day of month must still produce end_time strictly after start_time
        val firstDayMs = Instant.parse("2026-12-01T00:15:00Z").toEpochMilli()
        server.enqueue(MockResponse().setResponseCode(403).setBody("{}"))
        server.enqueue(
            ok(
                """{
                    "total": {
                        "total_cost_usd": "0.2567250000",
                        "total_api_cost_usd": "0.10",
                        "total_playground_cost_usd": "0.10"
                    }
                }""",
            ),
        )
        val totalCostResult = client.probe(
            ConfiguredAccount("s2", ProviderId.SONIOX.id),
            AccountSecret(apiKey = "proj_key_abc"),
            firstDayMs,
        )
        assertEquals("Project", totalCostResult.plan)
        assertEquals("$0.26", (totalCostResult.lines.single() as MetricLine.Text).value)
        server.takeRequest()
        assertEquals(
            "/v1/usage/summary?start_time=2026-12-01T00:00:00Z&end_time=2026-12-02T00:00:00Z",
            server.takeRequest().path,
        )
    }

    @Test
    fun sonioxErrorsCoverAuthRateLimitParseAndMissingKey() = runTest {
        val client = SonioxClient(http, overrides("soniox"))
        try {
            client.probe(ConfiguredAccount("s", "soniox"), AccountSecret(), fixedNowMs)
            fail("Expected missing key error")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
        }

        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        try {
            client.probe(ConfiguredAccount("s", "soniox"), AccountSecret(apiKey = "snx_org_bad"), fixedNowMs)
            fail("Expected 401 without fallback for org key")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
        }

        server.enqueue(MockResponse().setResponseCode(403).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        try {
            client.probe(ConfiguredAccount("s", "soniox"), AccountSecret(apiKey = "proj_bad"), fixedNowMs)
            fail("Expected auth error after fallback 401")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
        }

        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "90"))
        try {
            client.probe(ConfiguredAccount("s", "soniox"), AccountSecret(apiKey = "proj_key"), fixedNowMs)
            fail("Expected 429 rate limit")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertEquals(429, e.statusCode)
            assertEquals(90_000L, e.retryAfterMs)
        }

        server.enqueue(ok("not-json"))
        try {
            client.probe(ConfiguredAccount("s", "soniox"), AccountSecret(apiKey = "snx_org_x"), fixedNowMs)
            fail("Expected parse error")
        } catch (e: ProviderProbeException) {
            assertTrue(e.message.contains("Soniox"))
        }

        // Invalid customHost rejected even when overrides exist
        try {
            client.probe(
                ConfiguredAccount("s", "soniox", customHost = "https://evil.example.com"),
                AccountSecret(apiKey = "snx_org_x"),
                fixedNowMs,
            )
            fail("Expected host allowlist rejection")
        } catch (e: ProviderProbeException) {
            assertTrue(e.message.contains("許可されないホスト"))
        }
    }

    @Test
    fun requireApiKeyAndSonioxStripLeadingBearerPrefix() = runTest {
        assertEquals("snx_org_123", requireApiKey(AccountSecret(apiKey = "Bearer snx_org_123"), "Soniox"))
        assertEquals("snx_org_123", requireApiKey(AccountSecret(apiKey = "  bearer   snx_org_123  "), "Soniox"))
        assertEquals("Bearer snx_org_123", requireApiKey(AccountSecret(apiKey = "Bearer Bearer snx_org_123"), "Soniox"))
        assertEquals("tok_abc", requireApiKey(AccountSecret(accessToken = "BEARER\ttok_abc"), "Soniox"))
        try {
            requireApiKey(AccountSecret(apiKey = "   "), "Soniox")
            fail("Expected missing key error")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
        }

        server.enqueue(ok("""{"available_balance_usd": "10.00"}"""))
        server.enqueue(ok("""{"usage_usd": 1.0}"""))
        val client = SonioxClient(http, overrides("soniox"))
        client.probe(
            ConfiguredAccount("s1", ProviderId.SONIOX.id),
            AccountSecret(apiKey = "Bearer snx_org_secret"),
            fixedNowMs,
        )
        val req = server.takeRequest()
        assertEquals("Bearer snx_org_secret", req.getHeader("Authorization"))
        server.takeRequest()
    }

    @Test
    fun sonioxHostAllowlistValidatesAllowedRegionsAndRejectsUnsafeHosts() {
        assertEquals("https://api.soniox.com", resolveSonioxProjectBaseUrl(""))
        assertEquals("https://api.soniox.com", resolveSonioxProjectBaseUrl("api.soniox.com"))
        assertEquals("https://api.jp.soniox.com", resolveSonioxProjectBaseUrl("api.jp.soniox.com"))
        assertEquals("https://api.eu.soniox.com", resolveSonioxProjectBaseUrl("api.eu.soniox.com"))
        assertEquals("https://api.in.soniox.com", resolveSonioxProjectBaseUrl("api.in.soniox.com"))
        assertEquals("https://api.jp.soniox.com", resolveSonioxProjectBaseUrl("https://api.jp.soniox.com/"))

        val rejected = listOf(
            "http://api.jp.soniox.com",
            "https://evil.example.com",
            "https://api.jp.soniox.com.evil.com",
            "https://api.jp.soniox.com:8443",
            "https://api.jp.soniox.com/x",
            "https://user:pass@api.soniox.com",
        )
        for (bad in rejected) {
            try {
                resolveSonioxProjectBaseUrl(bad)
                fail("Expected host rejection for: $bad")
            } catch (e: ProviderProbeException) {
                assertTrue("Unexpected message for $bad: ${e.message}", e.message.contains("許可されないホスト"))
            }
        }
    }

    @Test
    fun sonioxSurfacesSanitizedRedactedAndTruncatedErrorDetails() = runTest {
        val client = SonioxClient(http, overrides("soniox"))

        server.enqueue(
            MockResponse().setResponseCode(401).setBody(
                """{"error_type":"unauthorized","message":"Invalid\n key snx_org_echoed123 and secret proj_raw_secret_99"}""",
            ),
        )
        try {
            client.probe(
                ConfiguredAccount("s", "soniox"),
                AccountSecret(apiKey = "snx_org_actual999"),
                fixedNowMs,
            )
            fail("Expected 401 with detail")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
            assertTrue("Expected error_type in: ${e.message}", e.message.contains("unauthorized"))
            assertTrue("Expected collapsed message in: ${e.message}", e.message.contains("Invalid key [redacted]"))
            assertFalse("Must redact snx_ token: ${e.message}", e.message.contains("snx_org_echoed123"))
            assertFalse("Must not contain newline: ${e.message}", e.message.contains("\n"))
        }

        // Redacts raw apiKey (non-snx_ prefix) and caps detail at 160 chars
        val longTail = "x".repeat(220)
        server.enqueue(MockResponse().setResponseCode(403).setBody("{}"))
        server.enqueue(
            MockResponse().setResponseCode(401).setBody(
                """{"error_type":"invalid_key","message":"bad proj_custom_key_777 $longTail"}""",
            ),
        )
        try {
            client.probe(
                ConfiguredAccount("s", "soniox"),
                AccountSecret(apiKey = "proj_custom_key_777"),
                fixedNowMs,
            )
            fail("Expected fallback 401 with truncated detail")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
            assertFalse("Must redact raw apiKey: ${e.message}", e.message.contains("proj_custom_key_777"))
            val detail = e.message.substringAfter(" — ")
            assertEquals(160, detail.length)
            assertTrue(detail.startsWith("invalid_key: bad [redacted]"))
        }
    }

    @Test
    fun sonioxRoutesOrgEndpointsToMainHostAndProjectFallbackToSelectedRegion() = runTest {
        val capturedUrls = mutableListOf<String>()
        val responses = ArrayDeque<Pair<Int, String>>()
        val interceptHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                capturedUrls += chain.request().url.toString()
                val (code, body) = responses.removeFirst()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val client = SonioxClient(interceptHttp, ProviderEndpointOverrides())

        // Org key with JP region selected must still call api.soniox.com for /v1/organization/*
        responses += 200 to """{"available_balance_usd": "12.00"}"""
        responses += 200 to """{"usage_usd": 1.5}"""
        val orgResult = client.probe(
            ConfiguredAccount("s1", ProviderId.SONIOX.id, customHost = "api.jp.soniox.com"),
            AccountSecret(apiKey = "snx_org_secret"),
            fixedNowMs,
        )
        assertEquals("Organization", orgResult.plan)
        assertEquals(
            listOf(
                "https://api.soniox.com/v1/organization/balance",
                "https://api.soniox.com/v1/organization/usage/monthly",
            ),
            capturedUrls,
        )

        // Project key with JP region selected tries org balance on api.soniox.com, then summary on api.jp.soniox.com
        capturedUrls.clear()
        responses += 401 to """{"error_type":"unauthorized","message":"not an org key"}"""
        responses += 200 to """{"total":{"total_cost_usd":"3.25"}}"""
        val projResult = client.probe(
            ConfiguredAccount("s2", ProviderId.SONIOX.id, customHost = "api.jp.soniox.com"),
            AccountSecret(apiKey = "proj_secret"),
            fixedNowMs,
        )
        assertEquals("Project", projResult.plan)
        assertEquals("$3.25", (projResult.lines.single() as MetricLine.Text).value)
        assertEquals(
            listOf(
                "https://api.soniox.com/v1/organization/balance",
                "https://api.jp.soniox.com/v1/usage/summary?start_time=2026-12-01T00:00:00Z&end_time=2026-12-28T00:00:00Z",
            ),
            capturedUrls,
        )
    }

    @Test
    fun elevenLabsParsesSubscriptionUsesXiApiKeyAndHandlesResetUnix() = runTest {
        server.enqueue(
            ok(
                """{
                    "tier": "creator",
                    "character_count": 25000,
                    "character_limit": 100000,
                    "next_character_count_reset_unix": 1767225600
                }""",
            ),
        )
        val client = ElevenLabsClient(http, overrides("elevenlabs"))
        val result = client.probe(
            ConfiguredAccount("e1", ProviderId.ELEVENLABS.id),
            AccountSecret(apiKey = "el_secret"),
            fixedNowMs,
        )
        val req = server.takeRequest()
        assertEquals("/v1/user/subscription", req.path)
        assertEquals("el_secret", req.getHeader("xi-api-key"))
        assertEquals("Creator", result.plan)

        val line = result.lines.single() as MetricLine.Progress
        assertEquals(25000.0, line.used, 0.001)
        assertEquals(100000.0, line.limit, 0.001)
        assertEquals(1767225600_000L, line.resetsAtMs)
        assertEquals("monthly", line.period)

        server.enqueue(
            ok("""{"tier":"Free","character_count":0,"character_limit":10000,"next_character_count_reset_unix":0}"""),
        )
        val zeroReset = client.probe(
            ConfiguredAccount("e1", ProviderId.ELEVENLABS.id),
            AccountSecret(apiKey = "el_secret"),
            fixedNowMs,
        )
        assertNull((zeroReset.lines.single() as MetricLine.Progress).resetsAtMs)
    }

    @Test
    fun elevenLabsErrorsCoverAuthRateLimitParseAndMissingKey() = runTest {
        val client = ElevenLabsClient(http, overrides("elevenlabs"))
        try {
            client.probe(ConfiguredAccount("e", "elevenlabs"), AccountSecret(), fixedNowMs)
            fail("Expected missing key")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
        }

        server.enqueue(MockResponse().setResponseCode(401))
        try {
            client.probe(ConfiguredAccount("e", "elevenlabs"), AccountSecret(apiKey = "bad"), fixedNowMs)
            fail("Expected 401")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
        }

        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "60"))
        try {
            client.probe(ConfiguredAccount("e", "elevenlabs"), AccountSecret(apiKey = "ok"), fixedNowMs)
            fail("Expected 429")
        } catch (e: ProviderProbeException) {
            assertEquals(429, e.statusCode)
            assertEquals(60_000L, e.retryAfterMs)
        }

        server.enqueue(ok("""{"character_count":10,"character_limit":0}"""))
        try {
            client.probe(ConfiguredAccount("e", "elevenlabs"), AccountSecret(apiKey = "ok"), fixedNowMs)
            fail("Expected parse error for zero limit")
        } catch (e: ProviderProbeException) {
            assertTrue(e.message.contains("ElevenLabs"))
        }
    }

    @Test
    fun deepgramSumsBalancesCapsAtFiveProjectsAndHandlesEmptyBalances() = runTest {
        server.enqueue(
            ok(
                """{
                    "projects": [
                        {"project_id": "p1"},
                        {"project_id": "p2"},
                        {"project_id": "p3"},
                        {"project_id": "p4"},
                        {"project_id": "p5"},
                        {"project_id": "p6"}
                    ]
                }""",
            ),
        )
        repeat(5) { idx ->
            server.enqueue(
                ok("""{"balances": [{"amount": ${idx + 1}.0, "units": "usd"}, {"amount": 2.5, "units": "hrs"}]}"""),
            )
        }

        val client = DeepgramClient(http, overrides("deepgram"))
        val result = client.probe(
            ConfiguredAccount("d1", ProviderId.DEEPGRAM.id),
            AccountSecret(apiKey = "dg_key"),
            fixedNowMs,
        )
        assertEquals(6, server.requestCount)
        val firstReq = server.takeRequest()
        assertEquals("/v1/projects", firstReq.path)
        assertEquals("Token dg_key", firstReq.getHeader("Authorization"))

        val usd = result.lines[0] as MetricLine.Text
        assertEquals("$15.00", usd.value)
        val hrs = result.lines[1] as MetricLine.Text
        assertEquals("12.50 HRS", hrs.value)

        // Empty balances -> $0.00
        server.enqueue(ok("""{"projects":[{"project_id":"only_one"}]}"""))
        server.enqueue(ok("""{"balances":[]}"""))
        val emptyBal = client.probe(
            ConfiguredAccount("d1", ProviderId.DEEPGRAM.id),
            AccountSecret(apiKey = "dg_key"),
            fixedNowMs,
        )
        assertEquals("$0.00", (emptyBal.lines.single() as MetricLine.Text).value)
    }

    @Test
    fun deepgramErrorsCoverNoProjectInvalidProjectIdAuthRateLimitParseAndMissingKey() = runTest {
        val client = DeepgramClient(http, overrides("deepgram"))
        try {
            client.probe(ConfiguredAccount("d", "deepgram"), AccountSecret(), fixedNowMs)
            fail("Expected missing key")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
        }

        server.enqueue(ok("""{"projects":[]}"""))
        try {
            client.probe(ConfiguredAccount("d", "deepgram"), AccountSecret(apiKey = "dg"), fixedNowMs)
            fail("Expected no project error")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertTrue(e.message.contains("Deepgram"))
        }

        server.enqueue(ok("""{"projects":[{"project_id":"../admin"}]}"""))
        try {
            client.probe(ConfiguredAccount("d", "deepgram"), AccountSecret(apiKey = "dg"), fixedNowMs)
            fail("Expected invalid project_id rejection")
        } catch (e: ProviderProbeException) {
            assertTrue(e.message.contains("Deepgram"))
        }

        server.enqueue(ok("""{"projects":[{"project_id":"p1"}]}"""))
        server.enqueue(MockResponse().setResponseCode(403))
        try {
            client.probe(ConfiguredAccount("d", "deepgram"), AccountSecret(apiKey = "dg"), fixedNowMs)
            fail("Expected 403 error on balance call")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(403, e.statusCode)
        }

        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "45"))
        try {
            client.probe(ConfiguredAccount("d", "deepgram"), AccountSecret(apiKey = "dg"), fixedNowMs)
            fail("Expected 429 error")
        } catch (e: ProviderProbeException) {
            assertEquals(429, e.statusCode)
            assertEquals(45_000L, e.retryAfterMs)
        }

        server.enqueue(ok("bad-json"))
        try {
            client.probe(ConfiguredAccount("d", "deepgram"), AccountSecret(apiKey = "dg"), fixedNowMs)
            fail("Expected parse error")
        } catch (e: ProviderProbeException) {
            assertTrue(e.message.contains("Deepgram"))
        }
    }

    @Test
    fun speechmaticsHostAllowlistValidatesDefaultSubdomainAndRejectsUnsafeHosts() {
        assertEquals("https://eu1.asr.api.speechmatics.com", resolveSpeechmaticsBaseUrl(""))
        assertEquals("https://us1.asr.api.speechmatics.com", resolveSpeechmaticsBaseUrl("us1.asr.api.speechmatics.com"))
        assertEquals("https://asr.api.speechmatics.com", resolveSpeechmaticsBaseUrl("https://asr.api.speechmatics.com/"))

        val rejected = listOf(
            "http://eu1.asr.api.speechmatics.com",
            "https://evil.example.com",
            "https://evil-asr.api.speechmatics.com",
            "https://eu1.asr.api.speechmatics.com.evil.com",
            "https://eu1.asr.api.speechmatics.com:8443",
            "https://eu1.asr.api.speechmatics.com/extra",
            "https://user:pass@eu1.asr.api.speechmatics.com",
        )
        for (bad in rejected) {
            try {
                resolveSpeechmaticsBaseUrl(bad)
                fail("Expected host rejection for: $bad")
            } catch (e: ProviderProbeException) {
                assertTrue("Unexpected message for $bad: ${e.message}", e.message.contains("許可されないホスト"))
            }
        }
    }

    @Test
    fun speechmaticsSummarizesUsageFallsBackToDetailsAndHandlesErrors() = runTest {
        server.enqueue(
            ok(
                """{
                    "summary": [
                        {"duration_hrs": 1.25, "count": 4},
                        {"duration_hrs": "2.50", "count": 6}
                    ]
                }""",
            ),
        )
        val client = SpeechmaticsClient(http, overrides("speechmatics"))
        val summaryRes = client.probe(
            ConfiguredAccount("sp1", ProviderId.SPEECHMATICS.id, customHost = "us1.asr.api.speechmatics.com"),
            AccountSecret(apiKey = "sm_key"),
            fixedNowMs,
        )
        val req = server.takeRequest()
        assertEquals("/v2/usage?since=2026-12-01&until=2026-12-26", req.path)
        assertEquals("Bearer sm_key", req.getHeader("Authorization"))
        assertEquals("3.75h", (summaryRes.lines[0] as MetricLine.Text).value)
        assertEquals("10", (summaryRes.lines[1] as MetricLine.Text).value)
        assertEquals("detail", summaryRes.lines[1].scope)

        // Fallback to details[] when summary is empty
        server.enqueue(
            ok(
                """{
                    "summary": [],
                    "details": [
                        {"duration_hrs": 0.5, "count": 2},
                        {"duration_hrs": 0.25, "count": 1}
                    ]
                }""",
            ),
        )
        val detailsRes = client.probe(
            ConfiguredAccount("sp1", ProviderId.SPEECHMATICS.id),
            AccountSecret(apiKey = "sm_key"),
            fixedNowMs,
        )
        assertEquals("0.75h", (detailsRes.lines[0] as MetricLine.Text).value)
        assertEquals("3", (detailsRes.lines[1] as MetricLine.Text).value)

        // Reject evil customHost even when override exists
        try {
            client.probe(
                ConfiguredAccount("sp1", ProviderId.SPEECHMATICS.id, customHost = "https://evil.example.com"),
                AccountSecret(apiKey = "sm_key"),
                fixedNowMs,
            )
            fail("Expected host allowlist rejection")
        } catch (e: ProviderProbeException) {
            assertTrue(e.message.contains("許可されないホスト"))
        }

        // Missing key
        try {
            client.probe(ConfiguredAccount("sp1", ProviderId.SPEECHMATICS.id), AccountSecret(), fixedNowMs)
            fail("Expected missing key")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
        }

        // 401
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            client.probe(ConfiguredAccount("sp1", ProviderId.SPEECHMATICS.id), AccountSecret(apiKey = "bad"), fixedNowMs)
            fail("Expected 401")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
        }

        // 429
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))
        try {
            client.probe(ConfiguredAccount("sp1", ProviderId.SPEECHMATICS.id), AccountSecret(apiKey = "sm"), fixedNowMs)
            fail("Expected 429")
        } catch (e: ProviderProbeException) {
            assertEquals(429, e.statusCode)
            assertEquals(120_000L, e.retryAfterMs)
        }

        // Parse error
        server.enqueue(ok("""{"unexpected":true}"""))
        try {
            client.probe(ConfiguredAccount("sp1", ProviderId.SPEECHMATICS.id), AccountSecret(apiKey = "sm"), fixedNowMs)
            fail("Expected parse error")
        } catch (e: ProviderProbeException) {
            assertTrue(e.message.contains("Speechmatics"))
        }
    }

    @Test
    fun speechmaticsFirstDayOfMonthProbesYesterdayReturnsZeroAndChecksAuth() = runTest {
        val firstDayMs = Instant.parse("2026-12-01T00:15:00Z").toEpochMilli()
        server.enqueue(
            ok(
                """{
                    "summary": [
                        {"duration_hrs": 5.5, "count": 12}
                    ]
                }""",
            ),
        )
        val client = SpeechmaticsClient(http, overrides("speechmatics"))
        val res = client.probe(
            ConfiguredAccount("sp1", ProviderId.SPEECHMATICS.id),
            AccountSecret(apiKey = "sm_key"),
            firstDayMs,
        )
        val req = server.takeRequest()
        assertEquals("/v2/usage?since=2026-11-30&until=2026-11-30", req.path)
        assertEquals("Bearer sm_key", req.getHeader("Authorization"))
        assertEquals("0.00h", (res.lines[0] as MetricLine.Text).value)
        assertEquals("0", (res.lines[1] as MetricLine.Text).value)
        assertEquals("detail", res.lines[1].scope)

        server.enqueue(MockResponse().setResponseCode(401))
        try {
            client.probe(
                ConfiguredAccount("sp1", ProviderId.SPEECHMATICS.id),
                AccountSecret(apiKey = "bad_key"),
                firstDayMs,
            )
            fail("Expected 401 on day 1")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
        }
    }
}
