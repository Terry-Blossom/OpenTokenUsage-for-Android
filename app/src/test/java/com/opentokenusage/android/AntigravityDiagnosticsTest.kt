package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.AntigravityClient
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

class AntigravityDiagnosticsTest {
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

    private fun client() = AntigravityClient(
        http,
        ProviderEndpointOverrides(mapOf("antigravity" to baseUrl, "antigravity-daily" to baseUrl)),
    )

    private fun enqueueLoadAssist(project: String = "proj-1") {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"cloudaicompanionProject":"$project"}""",
            ),
        )
    }

    private suspend fun probe() = client().probe(
        ConfiguredAccount("ag-diag", ProviderId.ANTIGRAVITY.id),
        AccountSecret(accessToken = "ya29.test"),
    )

    private fun diagnosticOf(result: com.opentokenusage.android.data.network.clients.ProbeResult): MetricLine.Text {
        val diagnostics = result.lines.filterIsInstance<MetricLine.Text>().filter { it.label == "取得診断" }
        assertEquals(1, diagnostics.size)
        return diagnostics.single()
    }

    @Test
    fun summaryWithBothGeminiBucketsYieldsLinesAndOneDetailDiagnostic() = runTest {
        enqueueLoadAssist("proj-1")
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Shared",
                        "buckets": [
                          {"bucketId": "gemini-5h", "remainingFraction": 0.75, "resetTime": "2026-11-15T15:00:00Z"},
                          {"bucketId": "gemini-weekly", "remainingFraction": 0.50, "resetTime": "2026-11-20T00:00:00Z"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = probe()

        assertEquals(listOf("Session", "Weekly", "取得診断"), result.lines.map { it.label })
        assertEquals(25.0, (result.lines[0] as MetricLine.Progress).used, 0.01)
        assertEquals(50.0, (result.lines[1] as MetricLine.Progress).used, 0.01)

        val diagnostic = diagnosticOf(result)
        assertEquals("detail", diagnostic.scope)
        assertTrue(diagnostic.value.contains("取得元=summary"))
        assertTrue(diagnostic.value.contains("groups=Shared"))
        assertTrue(diagnostic.value.contains("gemini-5h"))
        assertTrue(diagnostic.value.contains("gemini-weekly"))
        assertTrue(diagnostic.value.contains("projectなし再試行=なし"))
        assertFalse(diagnostic.value.contains("ya29.test"))
        assertFalse(diagnostic.value.contains("proj-1"))
        assertFalse(diagnostic.value.contains("Bearer"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun geminiWeeklyBucketInsideArgonGroupIsNotDropped() = runTest {
        enqueueLoadAssist()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Gemini 4 Argon",
                        "buckets": [
                          {"bucketId": "gemini-5h", "remainingFraction": 0.90, "resetTime": "2026-11-15T15:00:00Z"},
                          {"bucketId": "gemini-weekly", "remainingFraction": 0.70, "resetTime": "2026-11-20T00:00:00Z"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = probe()

        assertEquals(listOf("Session", "Weekly", "取得診断"), result.lines.map { it.label })
        assertEquals(10.0, (result.lines[0] as MetricLine.Progress).used, 0.01)
        assertEquals(30.0, (result.lines[1] as MetricLine.Progress).used, 0.01)
        val diagnostic = diagnosticOf(result)
        assertTrue(diagnostic.value.contains("Gemini 4 Argon"))
        assertTrue(diagnostic.value.contains("gemini-weekly"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun recognizedWeeklyBucketInArgonGroupIsNotDoubleCountedAsArgonWeekly() = runTest {
        enqueueLoadAssist()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Gemini 4 Argon",
                        "buckets": [
                          {"bucketId": "gemini-weekly", "window": "weekly", "remainingFraction": 0.70, "resetTime": "2026-11-20T00:00:00Z"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = probe()

        assertEquals(listOf("Weekly", "取得診断"), result.lines.map { it.label })
        assertEquals(30.0, (result.lines[0] as MetricLine.Progress).used, 0.01)
        assertFalse(result.lines.any { it.label == "Argon Weekly" })
        assertEquals(2, server.requestCount)
    }

    @Test
    fun unknownBucketIdsAreNotTurnedIntoGeminiLines() = runTest {
        enqueueLoadAssist()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Shared",
                        "buckets": [
                          {"bucketId": "mystery-5h", "remainingFraction": 0.10, "resetTime": "2026-11-15T15:00:00Z"},
                          {"bucketId": "gemini-monthly", "remainingFraction": 0.20, "resetTime": "2026-11-15T15:00:00Z"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "models": {
                    "claude-sonnet": {
                      "displayName": "Claude Sonnet",
                      "quotaInfo": {"remainingFraction": 0.40, "resetTime": "2026-11-15T15:00:00Z"}
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = probe()

        assertEquals(listOf("Claude", "取得診断"), result.lines.map { it.label })
        assertTrue(result.lines.none { it.label == "Session" || it.label == "Weekly" })
        val diagnostic = diagnosticOf(result)
        assertTrue(diagnostic.value.contains("取得元=legacy"))
        assertTrue(diagnostic.value.contains("mystery-5h"))
    }

    @Test
    fun summaryPlusFallbackIsReportedInDiagnostics() = runTest {
        enqueueLoadAssist()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Claude",
                        "buckets": [
                          {"bucketId": "3p-5h", "remainingFraction": 0.50, "resetTime": "2026-11-15T15:00:00Z"},
                          {"bucketId": "3p-weekly", "remainingFraction": 0.80, "resetTime": "2026-11-20T00:00:00Z"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "models": {
                    "gemini-2.5-pro": {
                      "displayName": "Gemini 2.5 Pro",
                      "quotaInfo": {"remainingFraction": 0.60, "resetTime": "2026-11-15T15:00:00Z"}
                    },
                    "claude-sonnet": {
                      "displayName": "Claude Sonnet",
                      "quotaInfo": {"remainingFraction": 0.40, "resetTime": "2026-11-15T15:00:00Z"}
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = probe()

        assertEquals(listOf("Session", "Claude", "Claude Weekly", "取得診断"), result.lines.map { it.label })
        val diagnostic = diagnosticOf(result)
        assertTrue(diagnostic.value.contains("取得元=summary+fallback"))
        assertTrue(diagnostic.value.contains("projectなし再試行=なし"))
    }

    @Test
    fun diagnosticsAreOnlyAddedAfterQuotaLinesExist() = runTest {
        enqueueLoadAssist()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"response":{"groups":[]}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"models":{}}"""))

        try {
            probe()
            fail("Expected ProviderProbeException when no quota lines are available")
        } catch (expected: ProviderProbeException) {
            assertFalse(expected.message.orEmpty().contains("取得診断"))
        }
    }
}
