package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.CommandCodeClient
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderId
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class CommandCodeClientTest {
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

    private fun client() = CommandCodeClient(
        http,
        ProviderEndpointOverrides(mapOf("commandcode" to baseUrl)),
    )

    @Test
    fun fetchesAlphaBillingCreditsAndParsesWindowsAndMonthly() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "plan": "GOAT",
                  "windowLimits": {
                    "fiveHour": { "used": 4.5, "cap": 15.0, "exceeded": false, "resetAt": "2026-12-10T10:00:00Z" },
                    "weekly": { "used": 22.0, "cap": 60.0, "exceeded": false, "resetAt": "2026-12-15T00:00:00Z" }
                  },
                  "credits": {
                    "monthlyCredits": 72.5,
                    "creditThreshold": 100.0,
                    "premiumMonthlyCredits": 50.0,
                    "openSourceMonthlyCredits": 22.5,
                    "purchasedCredits": 10.0
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = client().probe(
            ConfiguredAccount("cc1", ProviderId.COMMAND_CODE.id),
            AccountSecret(apiKey = "user_test_123"),
        )

        val req = server.takeRequest()
        assertEquals("/alpha/billing/credits", req.path)
        assertEquals("Bearer user_test_123", req.getHeader("Authorization"))
        assertEquals("GOAT", result.plan)

        val progress = result.lines.filterIsInstance<MetricLine.Progress>()
        assertEquals(3, progress.size)

        assertEquals("5時間枠 (5h)", progress[0].label)
        assertEquals(4.5, progress[0].used, 0.001)
        assertEquals(15.0, progress[0].limit, 0.001)
        assertEquals(MetricFormat.Percent, progress[0].format)
        assertEquals(1, progress[0].primaryOrder)

        assertEquals("週間枠 (7d)", progress[1].label)
        assertEquals(22.0, progress[1].used, 0.001)
        assertEquals(60.0, progress[1].limit, 0.001)
        assertEquals(MetricFormat.Percent, progress[1].format)
        assertEquals("weekly", progress[1].period)
        assertEquals(2, progress[1].primaryOrder)

        assertEquals("月間クレジット (30d)", progress[2].label)
        assertEquals(27.5, progress[2].used, 0.001)
        assertEquals(100.0, progress[2].limit, 0.001)
        assertEquals(MetricFormat.Percent, progress[2].format)
        assertEquals("monthly", progress[2].period)

        val texts = result.lines.filterIsInstance<MetricLine.Text>()
        assertEquals(3, texts.size)
        assertEquals("$50.00", texts[0].value)
        assertEquals("$22.50", texts[1].value)
        assertEquals("$10.00", texts[2].value)
    }

    @Test
    fun fallsBackToInternalEndpointWithSessionCookieWhenAlphaReturns401() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "windowLimits": {
                    "fiveHour": { "used": 1.0, "cap": 10.0, "resetAt": "2026-12-10T10:00:00Z" }
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = client().probe(
            ConfiguredAccount("cc1", ProviderId.COMMAND_CODE.id),
            AccountSecret(apiKey = "user_expired", sessionCookie = "session=abc123"),
        )

        val alphaReq = server.takeRequest()
        assertEquals("/alpha/billing/credits", alphaReq.path)

        val internalReq = server.takeRequest()
        assertEquals("/internal/billing/credits", internalReq.path)
        assertEquals("session=abc123", internalReq.getHeader("Cookie"))
        assertEquals(1, result.lines.filterIsInstance<MetricLine.Progress>().size)
    }

    @Test
    fun usesInternalEndpointDirectlyWhenOnlySessionCookieIsProvided() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"credits":{"monthlyCredits":90.0}}""",
            ),
        )

        val result = client().probe(
            ConfiguredAccount("cc1", ProviderId.COMMAND_CODE.id),
            AccountSecret(sessionCookie = "__Secure-session=xyz"),
        )

        assertEquals(1, server.requestCount)
        val req = server.takeRequest()
        assertEquals("/internal/billing/credits", req.path)
        assertEquals("__Secure-session=xyz", req.getHeader("Cookie"))
        val monthly = result.lines.filterIsInstance<MetricLine.Progress>().single()
        assertEquals("monthly", monthly.period)
        assertEquals(MetricFormat.Percent, monthly.format)
        assertEquals(10.0, monthly.used, 0.001)
        assertEquals(100.0, monthly.limit, 0.001)
    }

    @Test
    fun throwsAuthErrorOn401FromInternal() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(403))

        try {
            client().probe(
                ConfiguredAccount("cc1", ProviderId.COMMAND_CODE.id),
                AccountSecret(apiKey = "user_bad", sessionCookie = "session=bad"),
            )
            fail("Expected ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(403, e.statusCode)
        }
    }

    @Test
    fun throwsRateLimitWithRetryAfterOn429() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "120"))

        try {
            client().probe(
                ConfiguredAccount("cc1", ProviderId.COMMAND_CODE.id),
                AccountSecret(apiKey = "user_rate_limited"),
            )
            fail("Expected ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertEquals(429, e.statusCode)
            assertEquals(120_000L, e.retryAfterMs)
        }
    }
}
