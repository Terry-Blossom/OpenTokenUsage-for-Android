package com.opentokenusage.android

import com.opentokenusage.android.data.network.clients.AntigravityClient
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderId
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.Collections

class AntigravityFourBucketsRegressionTest {
    private lateinit var server: MockWebServer
    private lateinit var http: OkHttpClient
    private lateinit var baseUrl: String

    private val nowMs = Instant.parse("2026-11-15T10:00:00Z").toEpochMilli()
    private val fiveHoursMs = 5L * 3600_000L
    private val weekMs = 7L * 24L * 3600_000L
    private val withinGuardReset = "2026-11-15T15:00:00Z"
    private val beyondGuardReset = "2026-11-20T00:00:00Z"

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

    private fun client(baseUrl: String = this.baseUrl) = AntigravityClient(
        http,
        ProviderEndpointOverrides(mapOf("antigravity" to baseUrl, "antigravity-daily" to baseUrl)),
    )

    private fun oauthClient(baseUrl: String = this.baseUrl) = AntigravityClient(
        http,
        ProviderEndpointOverrides(
            mapOf(
                "google-oauth" to baseUrl,
                "antigravity" to baseUrl,
                "antigravity-daily" to baseUrl,
            ),
        ),
        oauthClientIdProvider = { "test-client-id" },
        oauthClientSecretProvider = { "test-client-secret" },
    )

    private fun twoHostClient(prod: MockWebServer, daily: MockWebServer) = AntigravityClient(
        http,
        ProviderEndpointOverrides(
            mapOf(
                "antigravity" to prod.url("/").toString().trimEnd('/'),
                "antigravity-daily" to daily.url("/").toString().trimEnd('/'),
            ),
        ),
    )

    private fun account(id: String) = ConfiguredAccount(id, ProviderId.ANTIGRAVITY.id)

    private fun ok(body: String) = MockResponse().setResponseCode(200).setBody(body)

    @Test
    fun dailySummaryWithUntouchedBucketsKeepsAllFourAndSkipsProd() = runTest {
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val prod = MockWebServer()
        val daily = MockWebServer()
        prod.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                calls.add("prod:$path")
                return when {
                    path.endsWith(":loadCodeAssist") -> ok(
                        """{"cloudaicompanionProject":"proj-prod","paidTier":{"name":"Google AI Pro"}}""",
                    )
                    else -> MockResponse().setResponseCode(500)
                }
            }
        }
        daily.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                calls.add("daily:$path")
                return when {
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(
                        """
                        {
                          "response": {
                            "groups": [
                              {
                                "displayName": "Gemini Models",
                                "buckets": [
                                  {"bucketId": "gemini-5h", "remainingFraction": 0.70, "resetTime": "$withinGuardReset"},
                                  {"bucketId": "gemini-weekly", "remainingFraction": 0.85, "resetTime": "$beyondGuardReset"}
                                ]
                              },
                              {
                                "displayName": "Claude and GPT Models",
                                "buckets": [
                                  {"bucketId": "3p-5h", "remainingFraction": 1.0},
                                  {"bucketId": "3p-weekly", "remainingFraction": 1.0}
                                ]
                              }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(500)
                }
            }
        }
        prod.start()
        daily.start()
        try {
            val result = twoHostClient(prod, daily).probe(
                account("ag-untouched-four"),
                AccountSecret(accessToken = "ya29.test"),
                nowMs = nowMs,
            )

            assertEquals(
                listOf("prod:/v1internal:loadCodeAssist", "daily:/v1internal:retrieveUserQuotaSummary"),
                calls.toList(),
            )
            assertEquals(listOf("Session", "Weekly", "Claude", "Claude Weekly"), result.lines.map { it.label })
            val byLabel = result.lines.associateBy { it.label }
            assertEquals(30.0, (byLabel.getValue("Session") as MetricLine.Progress).used, 0.01)
            assertEquals(15.0, (byLabel.getValue("Weekly") as MetricLine.Progress).used, 0.01)
            val claude5h = byLabel.getValue("Claude") as MetricLine.Progress
            val claudeWeekly = byLabel.getValue("Claude Weekly") as MetricLine.Progress
            assertEquals(0.0, claude5h.used, 0.01)
            assertNull(claude5h.resetsAtMs)
            assertEquals(fiveHoursMs, claude5h.periodDurationMs)
            assertEquals(0.0, claudeWeekly.used, 0.01)
            assertNull(claudeWeekly.resetsAtMs)
            assertEquals(weekMs, claudeWeekly.periodDurationMs)
        } finally {
            daily.shutdown()
            prod.shutdown()
        }
    }

    @Test
    fun consumedBucketOnDailyIsNotOverwrittenByUntouchedBucketOnProd() = runTest {
        val prod = MockWebServer()
        val daily = MockWebServer()
        prod.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith(":loadCodeAssist") -> ok(
                        """{"cloudaicompanionProject":"proj-prod","paidTier":{"name":"Google AI Pro"}}""",
                    )
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(
                        """
                        {
                          "response": {
                            "groups": [
                              {
                                "displayName": "Shared",
                                "buckets": [
                                  {"bucketId": "gemini-5h", "remainingFraction": 1.0},
                                  {"bucketId": "gemini-weekly", "remainingFraction": 1.0},
                                  {"bucketId": "3p-5h", "remainingFraction": 1.0},
                                  {"bucketId": "3p-weekly", "remainingFraction": 1.0}
                                ]
                              }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(500)
                }
            }
        }
        daily.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(
                        """
                        {
                          "response": {
                            "groups": [
                              {
                                "displayName": "Gemini Models",
                                "buckets": [
                                  {"bucketId": "gemini-5h", "remainingFraction": 0.60, "resetTime": "$withinGuardReset"},
                                  {"bucketId": "gemini-weekly", "remainingFraction": 0.80, "resetTime": "$beyondGuardReset"}
                                ]
                              }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(500)
                }
            }
        }
        prod.start()
        daily.start()
        try {
            val result = twoHostClient(prod, daily).probe(
                account("ag-prefer-consumed"),
                AccountSecret(accessToken = "ya29.test"),
                nowMs = nowMs,
            )

            assertEquals(listOf("Session", "Weekly", "Claude", "Claude Weekly"), result.lines.map { it.label })
            val byLabel = result.lines.associateBy { it.label }
            assertEquals(40.0, (byLabel.getValue("Session") as MetricLine.Progress).used, 0.01)
            assertEquals(20.0, (byLabel.getValue("Weekly") as MetricLine.Progress).used, 0.01)
            assertEquals(0.0, (byLabel.getValue("Claude") as MetricLine.Progress).used, 0.01)
            assertEquals(0.0, (byLabel.getValue("Claude Weekly") as MetricLine.Progress).used, 0.01)
        } finally {
            daily.shutdown()
            prod.shutdown()
        }
    }

    @Test
    fun claudeWeeklyWithoutClaude5hBackfillsFromAvailableModelsWithinGuard() = runTest {
        server.enqueue(ok("""{"cloudaicompanionProject":"proj-1"}"""))
        server.enqueue(
            ok(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Shared",
                        "buckets": [
                          {"bucketId": "gemini-5h", "remainingFraction": 0.75, "resetTime": "$withinGuardReset"},
                          {"bucketId": "gemini-weekly", "remainingFraction": 0.50, "resetTime": "$beyondGuardReset"},
                          {"bucketId": "3p-weekly", "remainingFraction": 0.80, "resetTime": "$beyondGuardReset"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            ok(
                """
                {
                  "models": {
                    "claude-sonnet": {
                      "displayName": "Claude Sonnet",
                      "quotaInfo": {"remainingFraction": 0.45, "resetTime": "$withinGuardReset"}
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = client().probe(
            account("ag-claude-backfill"),
            AccountSecret(accessToken = "ya29.test"),
            nowMs = nowMs,
        )

        assertEquals(listOf("Session", "Weekly", "Claude", "Claude Weekly"), result.lines.map { it.label })
        val claude = result.lines[2] as MetricLine.Progress
        assertEquals(55.0, claude.used, 0.01)
        assertEquals(fiveHoursMs, claude.periodDurationMs)
        assertEquals("detail", claude.scope)
    }

    @Test
    fun claudeFallbackBeyondGuardIsNotMisrepresentedAsFiveHourWindow() = runTest {
        server.enqueue(ok("""{"cloudaicompanionProject":"proj-1"}"""))
        server.enqueue(
            ok(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Shared",
                        "buckets": [
                          {"bucketId": "gemini-5h", "remainingFraction": 0.75, "resetTime": "$withinGuardReset"},
                          {"bucketId": "3p-weekly", "remainingFraction": 0.80, "resetTime": "$beyondGuardReset"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            ok(
                """
                {
                  "models": {
                    "claude-sonnet": {
                      "displayName": "Claude Sonnet",
                      "quotaInfo": {"remainingFraction": 0.80, "resetTime": "$beyondGuardReset"}
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = client().probe(
            account("ag-claude-guard"),
            AccountSecret(accessToken = "ya29.test"),
            nowMs = nowMs,
        )

        assertEquals(listOf("Session", "Claude Weekly"), result.lines.map { it.label })
        assertFalse(result.lines.any { it.label == "Claude" })
    }

    @Test
    fun fetchAvailableModelsSendsProjectAndRetriesWithoutProjectOn403() = runTest {
        server.enqueue(ok("""{"cloudaicompanionProject":"proj-1"}"""))
        server.enqueue(ok("""{"response":{"groups":[]}}"""))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"message":"denied"}}"""))
        server.enqueue(
            ok(
                """
                {
                  "models": {
                    "gemini-3-pro": {
                      "displayName": "Gemini 3 Pro",
                      "quotaInfo": {"remainingFraction": 0.70, "resetTime": "$withinGuardReset"}
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = client().probe(
            account("ag-models-project-retry"),
            AccountSecret(accessToken = "ya29.test"),
            nowMs = nowMs,
        )

        assertEquals(listOf("Session"), result.lines.map { it.label })
        assertEquals(30.0, (result.lines.single() as MetricLine.Progress).used, 0.01)

        assertEquals("/v1internal:loadCodeAssist", server.takeRequest().path)
        assertEquals("/v1internal:retrieveUserQuotaSummary", server.takeRequest().path)
        val firstModels = server.takeRequest()
        assertEquals("/v1internal:fetchAvailableModels", firstModels.path)
        assertEquals("""{"project":"proj-1"}""", firstModels.body.readUtf8())
        val retriedModels = server.takeRequest()
        assertEquals("/v1internal:fetchAvailableModels", retriedModels.path)
        assertEquals("{}", retriedModels.body.readUtf8())
    }

    @Test
    fun retrieveUserQuotaFallbackUsedWhenAvailableModelsFails() = runTest {
        server.enqueue(ok("""{"cloudaicompanionProject":"proj-1"}"""))
        server.enqueue(ok("""{"response":{"groups":[]}}"""))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(
            ok(
                """
                {
                  "buckets": [
                    {"modelId": "gemini-3-pro", "remainingFraction": 0.65, "resetTime": "$withinGuardReset"},
                    {"modelId": "claude-sonnet-4", "remainingFraction": 0.40, "resetTime": "$withinGuardReset"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val result = client().probe(
            account("ag-retrieve-user-quota"),
            AccountSecret(accessToken = "ya29.test"),
            nowMs = nowMs,
        )

        assertEquals(listOf("Session", "Claude"), result.lines.map { it.label })
        assertEquals(35.0, (result.lines[0] as MetricLine.Progress).used, 0.01)
        assertEquals(60.0, (result.lines[1] as MetricLine.Progress).used, 0.01)
        assertEquals("/v1internal:loadCodeAssist", server.takeRequest().path)
        assertEquals("/v1internal:retrieveUserQuotaSummary", server.takeRequest().path)
        assertEquals("/v1internal:fetchAvailableModels", server.takeRequest().path)
        val quotaReq = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuota", quotaReq.path)
        assertEquals("""{"project":"proj-1"}""", quotaReq.body.readUtf8())
    }

    @Test
    fun summary401AfterSuccessfulLoadCodeAssistRefreshesOnceAndRetries() = runTest {
        server.enqueue(ok("""{"cloudaicompanionProject":"proj-1"}"""))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(ok("""{"access_token":"ya29.refreshed","refresh_token":"1//rotated","expires_in":3600}"""))
        server.enqueue(
            ok(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Shared",
                        "buckets": [
                          {"bucketId": "gemini-5h", "remainingFraction": 0.80, "resetTime": "$withinGuardReset"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = oauthClient().probe(
            account("ag-summary-401-after-assist"),
            AccountSecret(accessToken = "ya29.stale", refreshToken = "1//old"),
            nowMs = nowMs,
        )

        assertEquals("ya29.refreshed", result.updatedSecret?.accessToken)
        assertEquals("1//rotated", result.updatedSecret?.refreshToken)
        assertEquals(listOf("Session"), result.lines.map { it.label })
        assertEquals(20.0, (result.lines.single() as MetricLine.Progress).used, 0.01)
        assertTrue(server.requestCount == 5)
    }
}
