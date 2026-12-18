package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.OpenCodeGoClient
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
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

class OpenCodeClientV039Test {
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

    private fun ok(body: String) = MockResponse().setResponseCode(200).setBody(body)

    private fun client() = OpenCodeGoClient(http, ProviderEndpointOverrides(mapOf("opencode-go" to baseUrl)))

    private suspend fun probe(secret: AccountSecret = AccountSecret(apiKey = "oc_test")) =
        client().probe(ConfiguredAccount("o1", ProviderId.OPENCODE_GO.id), secret)

    @Test
    fun displayNameIsOpenCodeWhileIdStaysBackwardCompatible() {
        val id = ProviderId.OPENCODE_GO
        assertEquals("opencode-go", id.id)
        assertEquals("OpenCode", id.displayName)
        assertEquals("https://opencode.ai/console", id.keyHelpUrl)
        assertEquals("OpenCode API キー / OpenCode Go", id.localFileHint)
    }

    @Test
    fun goUsagePathStillParsesUnderOpenCodeNaming() = runTest {
        server.enqueue(
            ok(
                """{"usage":{"rolling":{"percent":14,"resetsAt":"2026-11-15T12:00:00Z"},"weekly":{"percent":33,"resetsAt":"2026-11-20T00:00:00Z"},"monthly":{"percent":58,"resetsAt":"2026-12-01T00:00:00Z"}}}""",
            ),
        )

        val result = probe()

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/zen/go/v1/usage", request.path)
        assertEquals("Bearer oc_test", request.getHeader("Authorization"))
        assertEquals("application/json", request.getHeader("Accept"))
        assertEquals(1, server.requestCount)

        assertEquals("Go", result.plan)
        assertEquals(listOf("Session", "Weekly", "Monthly"), result.lines.map { it.label })
        assertEquals(14.0, (result.lines[0] as MetricLine.Progress).used, 0.001)
        assertEquals("weekly", (result.lines[1] as MetricLine.Progress).period)
        assertEquals("detail", result.lines[2].scope)
        assertEquals("monthly", (result.lines[2] as MetricLine.Progress).period)
    }

    @Test
    fun forbiddenUsageFallsBackToZenBillingBalanceNumber() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(ok("""{"balanceMicroCents": 1234567890}"""))

        val result = probe()

        assertEquals("Zen", result.plan)
        val line = result.lines.single() as MetricLine.Text
        assertEquals("残高", line.label)
        assertEquals("$12.35", line.value)
        assertEquals("overview", line.scope)

        val usageRequest = server.takeRequest()
        assertEquals("/zen/go/v1/usage", usageRequest.path)
        assertEquals("Bearer oc_test", usageRequest.getHeader("Authorization"))
        val billingRequest = server.takeRequest()
        assertEquals("GET", billingRequest.method)
        assertEquals("/console/api/billing/status", billingRequest.path)
        assertEquals("Bearer oc_test", billingRequest.getHeader("Authorization"))
        assertEquals("application/json", billingRequest.getHeader("Accept"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun forbiddenUsageFallsBackToZenBillingBalanceNumericString() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(ok("""{"balanceMicroCents": "5000000000"}"""))

        val result = probe()

        assertEquals("Zen", result.plan)
        val line = result.lines.single() as MetricLine.Text
        assertEquals("残高", line.label)
        assertEquals("$50.00", line.value)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun notFoundUsageFallsBackToAvailableMicroCents() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(ok("""{"availableMicroCents": 250000000}"""))

        val result = probe()

        assertEquals("Zen", result.plan)
        val line = result.lines.single() as MetricLine.Text
        assertEquals("残高", line.label)
        assertEquals("$2.50", line.value)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun availableMicroCentsAlsoAcceptsNumericString() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(ok("""{"availableMicroCents": "100000000"}"""))

        val result = probe()

        assertEquals("Zen", result.plan)
        assertEquals("$1.00", (result.lines.single() as MetricLine.Text).value)
    }

    @Test
    fun bothFailedKeepsOriginalForbiddenErrorWithOpenCodeName() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setResponseCode(403))

        try {
            probe()
            fail("Expected 403 auth error")
        } catch (e: ProviderProbeException) {
            assertEquals(403, e.statusCode)
            assertTrue(e.isAuthError)
            assertEquals("OpenCode の認証に失敗しました (HTTP 403)", e.message)
            assertFalse(e.message.contains("OpenCode Go"))
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun bothFailedKeepsOriginalNotFoundErrorWithOpenCodeName() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404))

        try {
            probe()
            fail("Expected 404 failure")
        } catch (e: ProviderProbeException) {
            assertEquals(404, e.statusCode)
            assertFalse(e.isAuthError)
            assertEquals("OpenCode の取得に失敗 (HTTP 404)", e.message)
            assertFalse(e.message.contains("OpenCode Go"))
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun billingResponseWithoutBalanceKeepsOriginalError() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(ok("""{"status":"ok","balanceMicroCents":"unknown"}"""))

        try {
            probe()
            fail("Expected original 403 auth error")
        } catch (e: ProviderProbeException) {
            assertEquals(403, e.statusCode)
            assertTrue(e.isAuthError)
            assertEquals("OpenCode の認証に失敗しました (HTTP 403)", e.message)
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun unauthorizedRateLimitedAndServerErrorsNeverFallBackToBilling() = runTest {
        for (status in listOf(401, 429, 500)) {
            val before = server.requestCount
            val response = MockResponse().setResponseCode(status)
            if (status == 429) response.addHeader("Retry-After", "90")
            server.enqueue(response)

            try {
                probe()
                fail("Expected ProviderProbeException for HTTP $status")
            } catch (e: ProviderProbeException) {
                assertEquals(status, e.statusCode)
                assertTrue(e.message.startsWith("OpenCode"))
                assertFalse(e.message.contains("OpenCode Go"))
            }
            assertEquals(before + 1, server.requestCount)
            assertEquals("/zen/go/v1/usage", server.takeRequest().path)
        }
    }

    @Test
    fun missingKeyAndUsageErrorsUseOpenCodeName() = runTest {
        try {
            probe(AccountSecret())
            fail("Expected missing key error")
        } catch (e: ProviderProbeException) {
            assertEquals("OpenCode の API Key が未設定です", e.message)
            assertTrue(e.isAuthError)
        }

        server.enqueue(ok("not json"))
        try {
            probe()
            fail("Expected parse failure")
        } catch (e: ProviderProbeException) {
            assertEquals("OpenCode のレスポンス解析に失敗", e.message)
        }

        server.enqueue(ok("""{"usage":{}}"""))
        try {
            probe()
            fail("Expected empty usage failure")
        } catch (e: ProviderProbeException) {
            assertEquals("OpenCode の利用枠が見つかりません", e.message)
        }
    }
}
