package com.opentokenusage.android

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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class AntigravitySummaryFallbackTest {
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

    private fun claudeOnlySummaryBody(): String =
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
        """.trimIndent()

    private fun modelsBody(
        geminiFraction: Double = 0.6,
        extraModels: String = "",
    ): String =
        """
        {
          "models": {
            "gemini-2.5-pro": {
              "displayName": "Gemini 2.5 Pro",
              "quotaInfo": {"remainingFraction": $geminiFraction, "resetTime": "2026-11-15T15:00:00Z"}
            },
            "claude-sonnet": {
              "displayName": "Claude Sonnet",
              "quotaInfo": {"remainingFraction": 0.40, "resetTime": "2026-11-15T15:00:00Z"}
            }$extraModels
          }
        }
        """.trimIndent()

    @Test
    fun claudeOnlySummaryBackfillsSessionFromAvailableModels() = runTest {
        enqueueLoadAssist()
        server.enqueue(MockResponse().setResponseCode(200).setBody(claudeOnlySummaryBody()))
        server.enqueue(MockResponse().setResponseCode(200).setBody(modelsBody(geminiFraction = 0.6)))

        val result = client().probe(
            ConfiguredAccount("ag1", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        assertEquals(listOf("Weekly Session", "Claude", "Claude Weekly"), result.lines.map { it.label })
        assertEquals(3, result.lines.size)
        val session = result.lines[0] as MetricLine.Progress
        assertEquals(40.0, session.used, 0.01)
        assertEquals(1, session.primaryOrder)
        assertEquals(50.0, (result.lines[1] as MetricLine.Progress).used, 0.01)
        assertEquals(20.0, (result.lines[2] as MetricLine.Progress).used, 0.01)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun availableModelsExcludeImageAndArgonEntries() = runTest {
        enqueueLoadAssist()
        server.enqueue(MockResponse().setResponseCode(200).setBody(claudeOnlySummaryBody()))
        val extra = """
            ,
            "gemini-2.5-flash-image": {
              "displayName": "Gemini 2.5 Flash Image",
              "quotaInfo": {"remainingFraction": 0.05, "resetTime": "2026-11-15T15:00:00Z"}
            },
            "MODEL_PLACEHOLDER_M421": {
              "displayName": "Gemini 4 Argon",
              "quotaInfo": {"remainingFraction": 0.01, "resetTime": "2026-11-20T00:00:00Z"}
            },
            "gemini-4-argon-pro": {
              "displayName": "Gemini 4 Argon Pro",
              "model": "gemini-4-argon-pro",
              "quotaInfo": {"remainingFraction": 0.0, "resetTime": "2026-11-20T00:00:00Z"}
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(modelsBody(geminiFraction = 0.4, extraModels = extra)))

        val result = client().probe(
            ConfiguredAccount("ag2", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        assertEquals(listOf("Weekly Session", "Claude", "Claude Weekly"), result.lines.map { it.label })
        assertEquals(3, result.lines.size)
        val session = result.lines[0] as MetricLine.Progress
        assertEquals(60.0, session.used, 0.01)
        assertEquals(1, result.lines.count { it.label == "Weekly Session" })
        assertEquals(3, server.requestCount)
    }

    @Test
    fun summaryWithGeminiBucketsDoesNotFetchAvailableModels() = runTest {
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
                          {"bucketId": "gemini-5h", "remainingFraction": 0.75, "resetTime": "2026-11-15T15:00:00Z"},
                          {"bucketId": "3p-5h", "remainingFraction": 0.50, "resetTime": "2026-11-15T15:00:00Z"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = client().probe(
            ConfiguredAccount("ag3", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        assertEquals(listOf("Weekly Session", "Claude"), result.lines.map { it.label })
        assertEquals(25.0, (result.lines[0] as MetricLine.Progress).used, 0.01)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun summaryRejectedWithProjectIsRetriedWithoutProject() = runTest {
        enqueueLoadAssist("proj-1")
        server.enqueue(
            MockResponse().setResponseCode(403).setBody("""{"error":{"message":"project denied"}}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Shared",
                        "buckets": [
                          {"bucketId": "gemini-5h", "remainingFraction": 0.90, "resetTime": "2026-11-15T15:00:00Z"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = client().probe(
            ConfiguredAccount("ag4", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        assertEquals(listOf("Weekly Session"), result.lines.map { it.label })
        assertEquals(10.0, (result.lines[0] as MetricLine.Progress).used, 0.01)
        assertEquals(3, server.requestCount)

        val assist = server.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", assist.path)
        assertEquals("{}", assist.body.readUtf8())
        val withProject = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", withProject.path)
        assertEquals("""{"project":"proj-1"}""", withProject.body.readUtf8())
        val retried = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", retried.path)
        assertEquals("{}", retried.body.readUtf8())
        assertNull(result.plan)
    }
}
