package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.OPENKODO_DEFAULT_HOSTS
import com.opentokenusage.android.data.network.clients.OpenKodoClient
import com.opentokenusage.android.data.network.clients.ProviderClientRegistry
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.data.network.clients.openKodoHosts
import com.opentokenusage.android.domain.logic.CredentialInputParser
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderAuthMode
import com.opentokenusage.android.domain.model.ProviderId
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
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

class OpenKodoClientTest {
    private lateinit var server: MockWebServer
    private lateinit var http: OkHttpClient
    private lateinit var baseUrl: String
    private val extraServers = mutableListOf<MockWebServer>()

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        http = OkHttpClient()
        baseUrl = server.url("/").toString().trimEnd('/')
    }

    @After
    fun teardown() {
        extraServers.forEach { runCatching { it.shutdown() } }
        server.shutdown()
    }

    private fun startExtraServer(): MockWebServer {
        val started = MockWebServer()
        started.start()
        extraServers += started
        return started
    }

    private fun ok(body: String) = MockResponse().setResponseCode(200).setBody(body)

    private fun client(overrides: ProviderEndpointOverrides = ProviderEndpointOverrides(mapOf("openkodo" to baseUrl))) =
        OpenKodoClient(http, overrides)

    private suspend fun probe(target: OpenKodoClient, account: ConfiguredAccount = ConfiguredAccount("k1", ProviderId.OPENKODO.id)) =
        target.probe(account, AccountSecret(apiKey = "ok_live_test"))

    @Test
    fun providerMetadataAndCredentialParsingMatchSpec() {
        val id = ProviderId.OPENKODO
        assertEquals("openkodo", id.id)
        assertEquals("OpenKodo", id.displayName)
        assertEquals(0xFF6366F1L, id.brandColorRgb)
        assertEquals(ProviderAuthMode.API_KEY, id.authMode)
        assertEquals("https://openkodo.ai", id.keyHelpUrl)
        assertEquals("OPENKODO_API_KEY (ok_live_...)", id.localFileHint)
        assertTrue(id.supportsCustomHost)

        val parsed = CredentialInputParser.parse(ProviderId.OPENKODO, "ok_live_abc123")
        assertEquals("ok_live_abc123", parsed.secret.apiKey)

        assertTrue(ProviderClientRegistry(http).clientFor("openkodo") is OpenKodoClient)
    }

    @Test
    fun hostResolutionFollowsCustomHostOverrideAndFallbackRules() {
        assertEquals(
            listOf("https://api.openkodo.ai", "https://api.openkodo.dev"),
            openKodoHosts("", ProviderEndpointOverrides()),
        )
        assertEquals(OPENKODO_DEFAULT_HOSTS, openKodoHosts("   ", ProviderEndpointOverrides()))

        assertEquals(
            listOf("http://10.0.0.5:8080"),
            openKodoHosts(" http://10.0.0.5:8080/ ", ProviderEndpointOverrides()),
        )

        // The override key wins over customHost just like ProviderEndpointOverrides.resolve does everywhere.
        assertEquals(
            listOf("http://override.example"),
            openKodoHosts(
                "http://10.0.0.5:8080",
                ProviderEndpointOverrides(mapOf("openkodo" to "http://override.example")),
            ),
        )

        // An explicit override never falls back to the default .ai/.dev pair.
        assertEquals(
            listOf("http://override.example"),
            openKodoHosts("", ProviderEndpointOverrides(mapOf("openkodo" to "http://override.example/"))),
        )

        assertEquals(
            listOf("http://a", "http://b"),
            openKodoHosts("", ProviderEndpointOverrides(), listOf("http://a", "http://b")),
        )
    }

    @Test
    fun parsesUsageFromDataWrapperOnAiHost() = runTest {
        server.enqueue(
            ok(
                """
                {
                  "data": {
                    "plan": "Pro",
                    "window_5h_used_pct": 12.5,
                    "window_5h_resets_at": "2026-11-15T15:00:00Z",
                    "window_7d_used_pct": 34.0,
                    "window_7d_resets_at": "2026-11-20T00:00:00Z",
                    "plan_used_pct": 56.0
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = probe(client())

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/plugin/usage", request.path)
        assertEquals("Bearer ok_live_test", request.getHeader("Authorization"))
        assertEquals("application/json", request.getHeader("Accept"))
        assertEquals(1, server.requestCount)

        assertEquals("Pro", result.plan)
        assertEquals(listOf("5時間枠 (5h)", "週間枠 (7d)", "月間プラン (30d)"), result.lines.map { it.label })

        val fiveHour = result.lines[0] as MetricLine.Progress
        assertEquals(12.5, fiveHour.used, 0.001)
        assertEquals(100.0, fiveHour.limit, 0.001)
        assertEquals(MetricFormat.Percent, fiveHour.format)
        assertEquals(1, fiveHour.primaryOrder)
        assertEquals(5L * 3600_000L, fiveHour.periodDurationMs)
        assertEquals(ProviderHttpSupport.parseDateMs("2026-11-15T15:00:00Z"), fiveHour.resetsAtMs)
        assertEquals("overview", fiveHour.scope)

        val weekly = result.lines[1] as MetricLine.Progress
        assertEquals(34.0, weekly.used, 0.001)
        assertEquals(100.0, weekly.limit, 0.001)
        assertEquals(MetricFormat.Percent, weekly.format)
        assertEquals(2, weekly.primaryOrder)
        assertEquals(7L * 24L * 3600_000L, weekly.periodDurationMs)
        assertEquals("weekly", weekly.period)
        assertEquals(ProviderHttpSupport.parseDateMs("2026-11-20T00:00:00Z"), weekly.resetsAtMs)
        assertEquals("overview", weekly.scope)

        val monthly = result.lines[2] as MetricLine.Progress
        assertEquals(56.0, monthly.used, 0.001)
        assertEquals(100.0, monthly.limit, 0.001)
        assertEquals(MetricFormat.Percent, monthly.format)
        assertNull(monthly.primaryOrder)
        assertNull(monthly.resetsAtMs)
        assertEquals(30L * 24L * 3600_000L, monthly.periodDurationMs)
        assertEquals("monthly", monthly.period)
        assertEquals("detail", monthly.scope)
    }

    @Test
    fun supportsRootPayloadPlanCodeAndClampsPercentages() = runTest {
        server.enqueue(
            ok("""{"plan_code":"Team","window_5h_used_pct":150.0,"window_7d_used_pct":-5.0}"""),
        )

        val result = probe(client())

        assertEquals("Team", result.plan)
        assertEquals(listOf("5時間枠 (5h)", "週間枠 (7d)"), result.lines.map { it.label })
        assertEquals(100.0, (result.lines[0] as MetricLine.Progress).used, 0.001)
        assertEquals(0.0, (result.lines[1] as MetricLine.Progress).used, 0.001)
    }

    @Test
    fun fallsBackFromAiToDevOnlyOn404() = runTest {
        val ai = startExtraServer()
        val dev = startExtraServer()
        ai.enqueue(MockResponse().setResponseCode(404))
        dev.enqueue(ok("""{"plan":"Starter","window_5h_used_pct":11.0}"""))

        val result = OpenKodoClient(
            http,
            ProviderEndpointOverrides(),
            defaultHosts = listOf(
                ai.url("/").toString().trimEnd('/'),
                dev.url("/").toString().trimEnd('/'),
            ),
        ).probe(ConfiguredAccount("k1", ProviderId.OPENKODO.id), AccountSecret(apiKey = "ok_live_test"))

        assertEquals("Starter", result.plan)
        assertEquals(11.0, (result.lines.single() as MetricLine.Progress).used, 0.001)
        assertEquals("/api/plugin/usage", ai.takeRequest().path)
        val devRequest = dev.takeRequest()
        assertEquals("/api/plugin/usage", devRequest.path)
        assertEquals("Bearer ok_live_test", devRequest.getHeader("Authorization"))
        assertEquals(1, ai.requestCount)
        assertEquals(1, dev.requestCount)
    }

    @Test
    fun fallsBackFromAiToDevOnlyOnConnectionFailure() = runTest {
        val dead = MockWebServer()
        dead.start()
        val deadUrl = dead.url("/").toString().trimEnd('/')
        dead.shutdown()
        val dev = startExtraServer()
        dev.enqueue(ok("""{"plan":"Starter","window_5h_used_pct":22.0}"""))

        val result = OpenKodoClient(
            http,
            ProviderEndpointOverrides(),
            defaultHosts = listOf(deadUrl, dev.url("/").toString().trimEnd('/')),
        ).probe(ConfiguredAccount("k1", ProviderId.OPENKODO.id), AccountSecret(apiKey = "ok_live_test"))

        assertEquals("Starter", result.plan)
        assertEquals(22.0, (result.lines.single() as MetricLine.Progress).used, 0.001)
        assertEquals(1, dev.requestCount)
    }

    @Test
    fun doesNotFallBackOnAuthRateLimitOrServerErrors() = runTest {
        for (status in listOf(401, 429, 500)) {
            val ai = startExtraServer()
            val dev = startExtraServer()
            ai.enqueue(MockResponse().setResponseCode(status))
            dev.enqueue(ok("""{"window_5h_used_pct":5.0}"""))

            try {
                OpenKodoClient(
                    http,
                    ProviderEndpointOverrides(),
                    defaultHosts = listOf(
                        ai.url("/").toString().trimEnd('/'),
                        dev.url("/").toString().trimEnd('/'),
                    ),
                ).probe(ConfiguredAccount("k1", ProviderId.OPENKODO.id), AccountSecret(apiKey = "ok_live_test"))
                fail("Expected ProviderProbeException for HTTP $status")
            } catch (e: ProviderProbeException) {
                assertEquals(status, e.statusCode)
                assertTrue(e.message.contains("OpenKodo"))
            }
            assertEquals(1, ai.requestCount)
            assertEquals(0, dev.requestCount)
        }
    }

    @Test
    fun customHostAndOverrideTryOnlyTheirOwnHost() = runTest {
        val fallback = startExtraServer()
        val customServer = startExtraServer()
        customServer.enqueue(MockResponse().setResponseCode(404))

        try {
            OpenKodoClient(
                http,
                ProviderEndpointOverrides(),
                defaultHosts = listOf(fallback.url("/").toString().trimEnd('/')),
            ).probe(
                ConfiguredAccount("k1", ProviderId.OPENKODO.id, customHost = customServer.url("/").toString()),
                AccountSecret(apiKey = "ok_live_test"),
            )
            fail("Expected 404 failure for custom host")
        } catch (e: ProviderProbeException) {
            assertEquals(404, e.statusCode)
            assertEquals("OpenKodo の取得に失敗 (HTTP 404)", e.message)
        }
        assertEquals(1, customServer.requestCount)
        assertEquals(0, fallback.requestCount)

        val overrideServer = startExtraServer()
        overrideServer.enqueue(MockResponse().setResponseCode(404))
        try {
            OpenKodoClient(
                http,
                ProviderEndpointOverrides(mapOf("openkodo" to overrideServer.url("/").toString().trimEnd('/'))),
                defaultHosts = listOf(fallback.url("/").toString().trimEnd('/')),
            ).probe(ConfiguredAccount("k2", ProviderId.OPENKODO.id), AccountSecret(apiKey = "ok_live_test"))
            fail("Expected 404 failure for overridden host")
        } catch (e: ProviderProbeException) {
            assertEquals(404, e.statusCode)
            assertEquals("OpenKodo の取得に失敗 (HTTP 404)", e.message)
        }
        assertEquals(1, overrideServer.requestCount)
        assertEquals(0, fallback.requestCount)
    }

    @Test
    fun reportsAuthAndRateLimitErrorsWithRetryAfter() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            probe(client())
            fail("Expected 401 auth error")
        } catch (e: ProviderProbeException) {
            assertEquals(401, e.statusCode)
            assertTrue(e.isAuthError)
            assertEquals("OpenKodo の認証に失敗しました (HTTP 401)", e.message)
        }

        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "120"))
        try {
            probe(client())
            fail("Expected 429 rate limit error")
        } catch (e: ProviderProbeException) {
            assertEquals(429, e.statusCode)
            assertFalse(e.isAuthError)
            assertTrue(e.retryAfterMs != null && e.retryAfterMs!! >= 115_000L)
            assertTrue(e.message.contains("OpenKodo"))
        }
    }

    @Test
    fun reportsMissingKeyParseFailureAndEmptyUsage() = runTest {
        try {
            client().probe(ConfiguredAccount("k1", ProviderId.OPENKODO.id), AccountSecret())
            fail("Expected missing key error")
        } catch (e: ProviderProbeException) {
            assertEquals("OpenKodo の API Key が未設定です", e.message)
            assertTrue(e.isAuthError)
        }

        server.enqueue(ok("not json"))
        try {
            probe(client())
            fail("Expected parse failure")
        } catch (e: ProviderProbeException) {
            assertEquals("OpenKodo のレスポンス解析に失敗", e.message)
        }

        server.enqueue(ok("""{"plan":"Pro"}"""))
        try {
            probe(client())
            fail("Expected empty usage failure")
        } catch (e: ProviderProbeException) {
            assertEquals("OpenKodo の利用枠が見つかりません", e.message)
        }
    }
}
