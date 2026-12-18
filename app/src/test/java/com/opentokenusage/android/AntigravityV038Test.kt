package com.opentokenusage.android

import com.opentokenusage.android.data.auth.AntigravityOAuthConfig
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections

class AntigravityV038Test {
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

    private fun ok(body: String) = MockResponse().setResponseCode(200).setBody(body)

    private fun enqueueLoadAssist(project: String = "proj-1", plan: String = "Google AI Pro") {
        val planJson = if (plan.isBlank()) "" else ""","paidTier":{"name":"$plan"}"""
        server.enqueue(
            ok("""{"cloudaicompanionProject":"$project"$planJson}"""),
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

    private fun fullSummaryBody(): String =
        """
        {
          "response": {
            "groups": [
              {
                "displayName": "Shared",
                "buckets": [
                  {"bucketId": "gemini-5h", "remainingFraction": 0.75, "resetTime": "2026-11-15T15:00:00Z"},
                  {"bucketId": "gemini-weekly", "remainingFraction": 0.50, "resetTime": "2026-11-20T00:00:00Z"},
                  {"bucketId": "3p-5h", "remainingFraction": 0.50, "resetTime": "2026-11-15T15:00:00Z"},
                  {"bucketId": "3p-weekly", "remainingFraction": 0.80, "resetTime": "2026-11-20T00:00:00Z"}
                ]
              },
              {
                "displayName": "Gemini 4 Argon",
                "buckets": [
                  {"bucketId": "argon-weekly", "window": "weekly", "remainingFraction": 0.90, "resetTime": "2026-11-20T00:00:00Z"}
                ]
              }
            ]
          }
        }
        """.trimIndent()

    private fun modelsBody(geminiFraction: Double = 0.6): String =
        """
        {
          "models": {
            "gemini-3-pro": {
              "displayName": "Gemini 3 Pro",
              "quotaInfo": {"remainingFraction": $geminiFraction, "resetTime": "2026-11-15T15:00:00Z"}
            },
            "claude-sonnet": {
              "displayName": "Claude Sonnet",
              "quotaInfo": {"remainingFraction": 0.40, "resetTime": "2026-11-15T15:00:00Z"}
            }
          }
        }
        """.trimIndent()

    private fun modelsResponse(entries: List<String>): String =
        """{"models": { ${entries.joinToString(",")} }}"""

    private fun modelEntry(
        key: String,
        displayName: String? = "Gemini Legacy",
        remainingFraction: Double,
        explicitModelId: String? = null,
        label: String? = null,
    ): String {
        val fields = buildList {
            if (displayName != null) add(""""displayName": "$displayName"""")
            if (label != null) add(""""label": "$label"""")
            if (explicitModelId != null) add(""""model": "$explicitModelId"""")
            add(""""quotaInfo": {"remainingFraction": $remainingFraction, "resetTime": "2026-11-15T15:00:00Z"}""")
        }
        return """"$key": { ${fields.joinToString(",")} }"""
    }

    @Test
    fun blacklistedModelsAreExcludedFromLegacySession() = runTest {
        val blacklisted = listOf(
            "MODEL_CHAT_20706",
            "MODEL_CHAT_23310",
            "MODEL_GOOGLE_GEMINI_2_5_FLASH",
            "MODEL_GOOGLE_GEMINI_2_5_FLASH_THINKING",
            "MODEL_GOOGLE_GEMINI_2_5_FLASH_LITE",
            "MODEL_GOOGLE_GEMINI_2_5_PRO",
            "MODEL_PLACEHOLDER_M19",
            "MODEL_PLACEHOLDER_M9",
            "MODEL_PLACEHOLDER_M12",
        )
        val entries = blacklisted.mapIndexed { index, id ->
            modelEntry(
                key = id,
                displayName = "Gemini Legacy $id",
                remainingFraction = 0.01 + index * 0.01,
            )
        } + listOf(
            modelEntry(
                key = "legacy-alias",
                displayName = "Gemini 2.5 Pro Alias",
                remainingFraction = 0.001,
                explicitModelId = "MODEL_GOOGLE_GEMINI_2_5_PRO",
            ),
            modelEntry(key = "gemini-3-pro", displayName = "Gemini 3 Pro", remainingFraction = 0.6),
            modelEntry(key = "claude-sonnet", displayName = "Claude Sonnet", remainingFraction = 0.4),
        )
        enqueueLoadAssist()
        server.enqueue(ok(claudeOnlySummaryBody()))
        server.enqueue(ok(modelsResponse(entries)))

        val result = client().probe(
            ConfiguredAccount("ag-038-blacklist", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        assertEquals(listOf("Weekly Session", "Claude", "Claude Weekly"), result.lines.map { it.label })
        val session = result.lines.first { it.label == "Weekly Session" } as MetricLine.Progress
        assertEquals(40.0, session.used, 0.01)
        assertEquals(1, session.primaryOrder)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun onlyBlacklistedModelsYieldsNoSessionLine() = runTest {
        val entries = listOf(
            "MODEL_GOOGLE_GEMINI_2_5_PRO",
            "MODEL_PLACEHOLDER_M19",
            "MODEL_PLACEHOLDER_M9",
            "MODEL_PLACEHOLDER_M12",
        ).mapIndexed { index, id ->
            modelEntry(key = id, displayName = "Gemini Legacy $id", remainingFraction = 0.02 + index * 0.02)
        }
        enqueueLoadAssist()
        server.enqueue(ok(claudeOnlySummaryBody()))
        server.enqueue(ok(modelsResponse(entries)))

        val result = client().probe(
            ConfiguredAccount("ag-038-blacklist-only", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        assertEquals(listOf("Claude", "Claude Weekly"), result.lines.map { it.label })
        assertFalse(result.lines.any { it.label == "Weekly Session" })
        assertEquals(3, server.requestCount)
    }

    @Test
    fun modelsWithoutDisplayNameOrLabelAreIgnored() = runTest {
        val entries = listOf(
            modelEntry(key = "gemini-missing-label", displayName = null, remainingFraction = 0.05),
            modelEntry(key = "gemini-blank-label", displayName = "   ", remainingFraction = 0.02, label = ""),
            modelEntry(key = "gemini-3-pro", displayName = "Gemini 3 Pro", remainingFraction = 0.6),
        )
        enqueueLoadAssist()
        server.enqueue(ok(claudeOnlySummaryBody()))
        server.enqueue(ok(modelsResponse(entries)))

        val result = client().probe(
            ConfiguredAccount("ag-038-unlabeled", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        assertEquals(listOf("Weekly Session", "Claude", "Claude Weekly"), result.lines.map { it.label })
        val session = result.lines.first { it.label == "Weekly Session" } as MetricLine.Progress
        assertEquals(40.0, session.used, 0.01)
    }

    @Test
    fun onlyUnlabeledModelsYieldNoSessionLine() = runTest {
        val entries = listOf(
            modelEntry(key = "gemini-missing-label", displayName = null, remainingFraction = 0.05),
            modelEntry(key = "gemini-blank-label", displayName = " ", remainingFraction = 0.01, label = "  "),
        )
        enqueueLoadAssist()
        server.enqueue(ok(claudeOnlySummaryBody()))
        server.enqueue(ok(modelsResponse(entries)))

        val result = client().probe(
            ConfiguredAccount("ag-038-unlabeled-only", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        assertEquals(listOf("Claude", "Claude Weekly"), result.lines.map { it.label })
        assertFalse(result.lines.any { it.label == "Weekly Session" })
    }

    @Test
    fun labelFieldIsUsedWhenDisplayNameIsMissing() = runTest {
        val entries = listOf(
            modelEntry(key = "gemini-label-only", displayName = null, remainingFraction = 0.6, label = "Gemini 3 Pro"),
        )
        enqueueLoadAssist()
        server.enqueue(ok(claudeOnlySummaryBody()))
        server.enqueue(ok(modelsResponse(entries)))

        val result = client().probe(
            ConfiguredAccount("ag-038-label", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        val session = result.lines.first { it.label == "Weekly Session" } as MetricLine.Progress
        assertEquals(40.0, session.used, 0.01)
    }

    @Test
    fun hostOrderIsProdFirstForModelsAndDailyFirstForSummary() = runTest {
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val prod = MockWebServer()
        val daily = MockWebServer()
        prod.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                calls.add("prod:$path")
                return when {
                    path.endsWith(":loadCodeAssist") -> ok(
                        """{"cloudaicompanionProject":"proj-prod","paidTier":{"name":"Google AI Pro","id":"g1-pro-tier"}}""",
                    )
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(claudeOnlySummaryBody())
                    path.endsWith(":fetchAvailableModels") -> MockResponse().setResponseCode(500)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        daily.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                calls.add("daily:$path")
                return when {
                    path.endsWith(":loadCodeAssist") -> MockResponse().setResponseCode(500)
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(claudeOnlySummaryBody())
                    path.endsWith(":fetchAvailableModels") -> ok(modelsBody(geminiFraction = 0.6))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        prod.start()
        daily.start()
        try {
            val orderClient = AntigravityClient(
                http,
                ProviderEndpointOverrides(
                    mapOf(
                        "antigravity" to prod.url("/").toString().trimEnd('/'),
                        "antigravity-daily" to daily.url("/").toString().trimEnd('/'),
                    ),
                ),
            )
            val result = orderClient.probe(
                ConfiguredAccount("ag-038-order", ProviderId.ANTIGRAVITY.id),
                AccountSecret(accessToken = "ya29.test"),
            )

            assertEquals(
                listOf(
                    "prod:/v1internal:loadCodeAssist",
                    "daily:/v1internal:retrieveUserQuotaSummary",
                    "prod:/v1internal:retrieveUserQuotaSummary",
                    "prod:/v1internal:fetchAvailableModels",
                    "daily:/v1internal:fetchAvailableModels",
                ),
                calls.toList(),
            )
            assertEquals(listOf("Weekly Session", "Claude", "Claude Weekly"), result.lines.map { it.label })
            val session = result.lines.first { it.label == "Weekly Session" } as MetricLine.Progress
            assertEquals(40.0, session.used, 0.01)
            assertTrue(
                calls.filter { it.endsWith(":retrieveUserQuotaSummary") }
                    .zipWithNext()
                    .all { (first, second) -> first.startsWith("daily:") && second.startsWith("prod:") },
            )
            val modelCalls = calls.filter { it.endsWith(":fetchAvailableModels") }
            assertEquals(2, modelCalls.size)
            assertTrue(modelCalls[0].startsWith("prod:"))
            assertTrue(modelCalls[1].startsWith("daily:"))
        } finally {
            daily.shutdown()
            prod.shutdown()
        }
    }

    @Test
    fun userAgentMatches238OnAllAntigravityRequests() = runTest {
        val expected = "antigravity/2.34.0 (aidev_client; os_type=windows; arch=amd64)"
        assertEquals(expected, AntigravityOAuthConfig.ANTIGRAVITY_USER_AGENT)

        enqueueLoadAssist(plan = "")
        server.enqueue(ok(claudeOnlySummaryBody()))
        server.enqueue(ok(modelsBody()))

        client().probe(
            ConfiguredAccount("ag-038-ua", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        val expectedPaths = listOf(
            "/v1internal:loadCodeAssist",
            "/v1internal:retrieveUserQuotaSummary",
            "/v1internal:fetchAvailableModels",
        )
        for (path in expectedPaths) {
            val request = server.takeRequest()
            assertEquals(path, request.path)
            assertEquals(expected, request.getHeader("User-Agent"))
        }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun summaryClaudeAndArgonLinesAreDetailScoped() = runTest {
        enqueueLoadAssist()
        server.enqueue(ok(fullSummaryBody()))

        val result = client().probe(
            ConfiguredAccount("ag-038-summary-scope", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        assertEquals(
            listOf("Weekly Session", "Weekly", "Argon Weekly", "Claude", "Claude Weekly"),
            result.lines.map { it.label },
        )
        val byLabel = result.lines.associateBy { it.label }
        assertTrue(result.lines.all { it is MetricLine.Progress })
        assertEquals("overview", (byLabel.getValue("Weekly Session") as MetricLine.Progress).scope)
        assertEquals("overview", (byLabel.getValue("Weekly") as MetricLine.Progress).scope)
        assertEquals("detail", (byLabel.getValue("Argon Weekly") as MetricLine.Progress).scope)
        assertEquals("detail", (byLabel.getValue("Claude") as MetricLine.Progress).scope)
        assertEquals("detail", (byLabel.getValue("Claude Weekly") as MetricLine.Progress).scope)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun legacyModelsClaudeLineIsDetailScopedAndSessionIsOverview() = runTest {
        enqueueLoadAssist()
        server.enqueue(ok("""{"response":{"groups":[]}}"""))
        server.enqueue(ok(modelsBody()))

        val result = client().probe(
            ConfiguredAccount("ag-038-legacy-scope", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        assertEquals(listOf("Weekly Session", "Claude"), result.lines.map { it.label })
        val session = result.lines[0] as MetricLine.Progress
        val claude = result.lines[1] as MetricLine.Progress
        assertEquals("overview", session.scope)
        assertEquals("detail", claude.scope)
        assertEquals(40.0, session.used, 0.01)
        assertEquals(60.0, claude.used, 0.01)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun claudeOnlySummaryBackfillKeepsSessionOverviewAndClaudeDetail() = runTest {
        enqueueLoadAssist()
        server.enqueue(ok(claudeOnlySummaryBody()))
        server.enqueue(ok(modelsBody()))

        val result = client().probe(
            ConfiguredAccount("ag-038-backfill-scope", ProviderId.ANTIGRAVITY.id),
            AccountSecret(accessToken = "ya29.test"),
        )

        assertEquals(listOf("Weekly Session", "Claude", "Claude Weekly"), result.lines.map { it.label })
        val byLabel = result.lines.associateBy { it.label }
        assertEquals("overview", (byLabel.getValue("Weekly Session") as MetricLine.Progress).scope)
        assertEquals("detail", (byLabel.getValue("Claude") as MetricLine.Progress).scope)
        assertEquals("detail", (byLabel.getValue("Claude Weekly") as MetricLine.Progress).scope)
    }
}
