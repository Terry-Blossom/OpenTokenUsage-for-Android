package com.opentokenusage.android

import com.opentokenusage.android.data.network.clients.AntigravityClient
import com.opentokenusage.android.data.network.clients.ProbeResult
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AntigravityPlanAndCleanupTest {
    private lateinit var server: MockWebServer
    private lateinit var http: OkHttpClient
    private lateinit var baseUrl: String
    private var dailyServer: MockWebServer? = null

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        http = OkHttpClient()
        baseUrl = server.url("/").toString().trimEnd('/')
    }

    @After
    fun teardown() {
        dailyServer?.shutdown()
        server.shutdown()
    }

    private fun client() = AntigravityClient(
        http,
        ProviderEndpointOverrides(mapOf("antigravity" to baseUrl, "antigravity-daily" to baseUrl)),
    )

    private fun startDailyServer(): MockWebServer {
        val started = MockWebServer()
        started.start()
        dailyServer = started
        return started
    }

    private fun ok(body: String) = MockResponse().setResponseCode(200).setBody(body)

    private fun summaryBody(): String =
        """{"response":{"groups":[{"displayName":"Shared","buckets":[{"bucketId":"gemini-5h","remainingFraction":0.75,"resetTime":"2026-11-15T15:00:00Z"}]}]}}"""

    private suspend fun probeWithAssist(assistBody: String): ProbeResult {
        server.enqueue(ok(assistBody))
        server.enqueue(ok(summaryBody()))
        return client().probe(
            ConfiguredAccount("ag-plan", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )
    }

    private suspend fun probeWithTwoHosts(daily: MockWebServer): ProbeResult =
        AntigravityClient(
            http,
            ProviderEndpointOverrides(
                mapOf("antigravity" to baseUrl, "antigravity-daily" to daily.url("/").toString().trimEnd('/')),
            ),
        ).probe(
            ConfiguredAccount("ag-plan", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

    @Test
    fun prodLoadCodeAssistUsesEmptyJsonBodyOnExpectedPath() = runTest {
        server.enqueue(
            ok("""{"cloudaicompanionProject":"proj-1","paidTier":{"name":"Google AI Pro","id":"g1-pro-tier"}}"""),
        )
        server.enqueue(ok(summaryBody()))

        val result = client().probe(
            ConfiguredAccount("ag-plan", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        val assist = server.takeRequest()
        assertEquals("POST", assist.method)
        assertEquals("/v1internal:loadCodeAssist", assist.path)
        assertEquals("{}", assist.body.readUtf8())
        assertEquals("Bearer ya29.test", assist.getHeader("Authorization"))

        val summary = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", summary.path)
        assertEquals("""{"project":"proj-1"}""", summary.body.readUtf8())

        assertEquals("Google AI Pro", result.plan)
        assertEquals(listOf("Weekly Session"), result.lines.map { it.label })
        assertTrue(result.lines.all { it is MetricLine.Progress })
        assertEquals(2, server.requestCount)
    }

    @Test
    fun paidTierNameIsPreferredOverIdMapAndCurrentTierName() = runTest {
        val result = probeWithAssist(
            """{"paidTier":{"name":"Google AI Pro (Personal)","id":"g1-ultra-tier"},"currentTier":{"name":"Free tier"}}""",
        )

        assertEquals("Google AI Pro (Personal)", result.plan)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun paidTierIdMapResolvesPlanWhenNameMissingOrBlank() = runTest {
        val cases = listOf(
            """{"paidTier":{"id":"g1-pro-tier"}}""" to "Google AI Pro",
            """{"paidTier":{"name":"   ","id":"g1-ultra-tier"}}""" to "Google AI Ultra",
            """{"paidTier":{"name":"","id":"g1-ultra-lite-tier"},"currentTier":{"name":"Ignored"}}""" to "Google AI Ultra Lite",
        )

        for ((assistBody, expected) in cases) {
            val result = probeWithAssist(assistBody)
            assertEquals(expected, result.plan)
        }
    }

    @Test
    fun currentTierNameIsUsedWhenPaidTierIsAbsent() = runTest {
        val result = probeWithAssist(
            """{"cloudaicompanionProject":"proj-1","currentTier":{"name":"Google AI Pro","id":"g1-pro-tier"}}""",
        )

        assertEquals("Google AI Pro", result.plan)
    }

    @Test
    fun currentTierNameIsPreferredOverCurrentTierIdMap() = runTest {
        val result = probeWithAssist(
            """{"currentTier":{"name":"Team Plan","id":"g1-pro-tier"}}""",
        )

        assertEquals("Team Plan", result.plan)
    }

    @Test
    fun unknownTierIdsFallThroughWithoutInventingName() = runTest {
        val fromCurrentName = probeWithAssist(
            """{"paidTier":{"id":"g1-mystery-tier"},"currentTier":{"name":"Current Plan"}}""",
        )
        assertEquals("Current Plan", fromCurrentName.plan)

        val fromCurrentId = probeWithAssist(
            """{"paidTier":{"id":"g1-mystery-tier"},"currentTier":{"id":"g1-pro-tier"}}""",
        )
        assertEquals("Google AI Pro", fromCurrentId.plan)

        val unresolved = probeWithAssist(
            """{"paidTier":{"id":"g1-mystery-tier","name":" "},"currentTier":{"id":"g1-other-tier","name":""}}""",
        )
        assertNull(unresolved.plan)
    }

    @Test
    fun wrappedAssistResponseIsSupported() = runTest {
        val byName = probeWithAssist(
            """{"response":{"paidTier":{"name":"Google AI Ultra","id":"g1-pro-tier"},"currentTier":{"name":"Free"}}}""",
        )
        assertEquals("Google AI Ultra", byName.plan)

        val byId = probeWithAssist(
            """{"response":{"paidTier":{"id":"g1-ultra-lite-tier"}}}""",
        )
        assertEquals("Google AI Ultra Lite", byId.plan)

        val byCurrentTier = probeWithAssist(
            """{"response":{"currentTier":{"name":"Google AI Pro"}}}""",
        )
        assertEquals("Google AI Pro", byCurrentTier.plan)
    }

    @Test
    fun dailyLoadCodeAssistSuppliesPlanAndProjectWhenProdFails() = runTest {
        val daily = startDailyServer()
        server.enqueue(MockResponse().setResponseCode(500))
        daily.enqueue(ok("""{"cloudaicompanionProject":"daily-proj","paidTier":{"id":"g1-pro-tier"}}"""))
        daily.enqueue(ok(summaryBody()))
        server.enqueue(MockResponse().setResponseCode(500))

        val result = probeWithTwoHosts(daily)

        assertEquals("Google AI Pro", result.plan)
        assertEquals(listOf("Weekly Session"), result.lines.map { it.label })
        assertTrue(result.lines.all { it is MetricLine.Progress })
        assertEquals(25.0, (result.lines[0] as MetricLine.Progress).used, 0.01)

        assertEquals(2, server.requestCount)
        val prodAssist = server.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", prodAssist.path)
        assertEquals("{}", prodAssist.body.readUtf8())
        val prodSummary = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", prodSummary.path)
        assertEquals("""{"project":"daily-proj"}""", prodSummary.body.readUtf8())

        assertEquals(2, daily.requestCount)
        val dailyAssist = daily.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", dailyAssist.path)
        assertEquals("{}", dailyAssist.body.readUtf8())
        val dailySummary = daily.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", dailySummary.path)
        assertEquals("""{"project":"daily-proj"}""", dailySummary.body.readUtf8())
    }

    @Test
    fun dailyLoadCodeAssistSuppliesPlanWhenProdHasOnlyProject() = runTest {
        val daily = startDailyServer()
        server.enqueue(ok("""{"cloudaicompanionProject":"prod-proj"}"""))
        daily.enqueue(ok("""{"currentTier":{"name":"Google AI Pro"}}"""))
        daily.enqueue(ok(summaryBody()))
        server.enqueue(MockResponse().setResponseCode(500))

        val result = probeWithTwoHosts(daily)

        assertEquals("Google AI Pro", result.plan)
        assertEquals(listOf("Weekly Session"), result.lines.map { it.label })
        assertTrue(result.lines.all { it is MetricLine.Progress })

        assertEquals(2, server.requestCount)
        val prodAssist = server.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", prodAssist.path)
        val prodSummary = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", prodSummary.path)
        assertEquals("""{"project":"prod-proj"}""", prodSummary.body.readUtf8())

        assertEquals(2, daily.requestCount)
        val dailyAssist = daily.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", dailyAssist.path)
        assertEquals("{}", dailyAssist.body.readUtf8())
        val dailySummary = daily.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", dailySummary.path)
        assertEquals("""{"project":"prod-proj"}""", dailySummary.body.readUtf8())
    }

    @Test
    fun dailyLoadCodeAssistSuppliesProjectWhenProdHasOnlyPlan() = runTest {
        val daily = startDailyServer()
        server.enqueue(ok("""{"paidTier":{"name":"Google AI Ultra"}}"""))
        daily.enqueue(ok("""{"cloudaicompanionProject":"daily-proj","currentTier":{"name":"Other Plan"}}"""))
        daily.enqueue(ok(summaryBody()))
        server.enqueue(MockResponse().setResponseCode(500))

        val result = probeWithTwoHosts(daily)

        assertEquals("Google AI Ultra", result.plan)
        assertEquals(listOf("Weekly Session"), result.lines.map { it.label })
        assertTrue(result.lines.all { it is MetricLine.Progress })

        assertEquals(2, server.requestCount)
        val prodAssist = server.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", prodAssist.path)
        val prodSummary = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", prodSummary.path)
        assertEquals("""{"project":"daily-proj"}""", prodSummary.body.readUtf8())

        assertEquals(2, daily.requestCount)
        val dailyAssist = daily.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", dailyAssist.path)
        assertEquals("{}", dailyAssist.body.readUtf8())
        val dailySummary = daily.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", dailySummary.path)
        assertEquals("""{"project":"daily-proj"}""", dailySummary.body.readUtf8())
    }

    @Test
    fun dailyLoadCodeAssistIsSkippedWhenProdSuppliesProjectAndPlan() = runTest {
        val daily = startDailyServer()
        server.enqueue(ok("""{"cloudaicompanionProject":"prod-proj","paidTier":{"name":"Google AI Ultra"}}"""))
        daily.enqueue(ok(summaryBody()))
        server.enqueue(ok(summaryBody()))

        val result = probeWithTwoHosts(daily)

        assertEquals("Google AI Ultra", result.plan)
        assertEquals(listOf("Weekly Session"), result.lines.map { it.label })
        assertTrue(result.lines.all { it is MetricLine.Progress })
        assertEquals(25.0, (result.lines[0] as MetricLine.Progress).used, 0.01)

        assertEquals(1, daily.requestCount)
        val dailySummary = daily.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", dailySummary.path)
        assertEquals("""{"project":"prod-proj"}""", dailySummary.body.readUtf8())

        assertEquals(2, server.requestCount)
        val prodAssist = server.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", prodAssist.path)
        assertEquals("{}", prodAssist.body.readUtf8())
        val prodSummary = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", prodSummary.path)
    }
}
