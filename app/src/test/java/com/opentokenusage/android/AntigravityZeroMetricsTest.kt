package com.opentokenusage.android

import com.opentokenusage.android.data.network.clients.AntigravityClient
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.util.selectStatusStripLines
import com.opentokenusage.android.util.usageStatusEntries
import com.opentokenusage.android.widget.buildMiniWidgetDisplay
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression coverage for Antigravity quotas at 0% remaining (100% used).
 *
 * Antigravity's protobuf-JSON API omits scalar fields that hold their default value 0,
 * so an exhausted quota arrives without a `remainingFraction` field at all. That must be
 * treated as remaining = 0.0 (used = 100%), never as "no data" that hides the whole
 * provider from cards, widgets, and the notification strip.
 */
class AntigravityZeroMetricsTest {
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

    private fun enqueueLoadAssist(project: String = "proj-1") {
        server.enqueue(ok("""{"cloudaicompanionProject":"$project"}"""))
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

    private suspend fun probe() = client().probe(
        ConfiguredAccount("ag-zero", ProviderId.ANTIGRAVITY.id),
        AccountSecret(accessToken = "ya29.test"),
    )

    private fun snapshotOf(lines: List<MetricLine>): ProviderSnapshot = ProviderSnapshot(
        accountId = "acct-1",
        providerId = ProviderId.ANTIGRAVITY.id,
        displayName = "Antigravity",
        accountLabel = "Antigravity",
        fetchedAtMs = 1_780_000_000_000L,
        lines = lines,
    )

    @Test
    fun legacyBackfillTreatsOmittedRemainingFractionAsExhausted() = runTest {
        enqueueLoadAssist()
        server.enqueue(ok(claudeOnlySummaryBody()))
        server.enqueue(
            ok(
                """
                {
                  "models": {
                    "gemini-3-pro": {
                      "displayName": "Gemini 3 Pro",
                      "quotaInfo": {"resetTime": "2026-11-15T15:00:00Z"}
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

        assertEquals(listOf("Weekly Session", "Claude", "Claude Weekly"), result.lines.map { it.label })
        val session = result.lines[0] as MetricLine.Progress
        assertEquals("Weekly Session", session.label)
        assertEquals(100.0, session.used, 0.01)
        assertEquals("overview", session.scope)
        assertEquals(1, session.primaryOrder)
        assertEquals(5L * 3600_000L, session.periodDurationMs)

        val snapshot = snapshotOf(result.lines)
        assertTrue(snapshot.overviewLines().isNotEmpty())
        assertEquals("Weekly Session", snapshot.primaryProgressLines(2).first().label)
        val selected = selectStatusStripLines(snapshot)
        assertNotNull(selected)
        assertEquals("Weekly Session", selected!!.primary.label)
        assertEquals(100.0, selected.primary.used, 0.01)
        assertEquals(1, usageStatusEntries(listOf(snapshot)).size)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun summaryBucketsWithOmittedRemainingFractionAreExhaustedNotDropped() = runTest {
        enqueueLoadAssist()
        server.enqueue(
            ok(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Shared",
                        "buckets": [
                          {"bucketId": "gemini-5h", "resetTime": "2026-11-15T15:00:00Z"},
                          {"bucketId": "gemini-weekly", "resetTime": "2026-11-20T00:00:00Z"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )
        // Only consumed if the buggy code drops the summary buckets and falls back to models.
        server.enqueue(ok("""{"models":{}}"""))

        val result = probe()

        assertEquals(listOf("Weekly Session", "Weekly"), result.lines.map { it.label })
        val byLabel = result.lines.associateBy { it.label }
        val session = byLabel.getValue("Weekly Session") as MetricLine.Progress
        val weekly = byLabel.getValue("Weekly") as MetricLine.Progress
        assertEquals(100.0, session.used, 0.01)
        assertEquals(100.0, weekly.used, 0.01)
        assertEquals("overview", session.scope)
        assertEquals("overview", weekly.scope)
        assertEquals(1, session.primaryOrder)
        assertEquals(2, weekly.primaryOrder)

        val snapshot = snapshotOf(result.lines)
        assertTrue(snapshot.overviewLines().isNotEmpty())
        assertEquals(listOf("Weekly Session", "Weekly"), snapshot.primaryProgressLines(2).map { it.label })
        assertEquals(2, server.requestCount)
    }

    @Test
    fun summaryBucketsAtZeroPercentUsedRemainVisible() = runTest {
        enqueueLoadAssist()
        server.enqueue(
            ok(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Shared",
                        "buckets": [
                          {"bucketId": "gemini-5h", "remainingFraction": 1.0, "resetTime": "2026-11-15T15:00:00Z"},
                          {"bucketId": "gemini-weekly", "remainingFraction": 1.0, "resetTime": "2026-11-20T00:00:00Z"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = probe()

        assertEquals(listOf("Weekly Session", "Weekly"), result.lines.map { it.label })
        val byLabel = result.lines.associateBy { it.label }
        val session = byLabel.getValue("Weekly Session") as MetricLine.Progress
        val weekly = byLabel.getValue("Weekly") as MetricLine.Progress
        assertEquals(0.0, session.used, 0.01)
        assertEquals(0.0, weekly.used, 0.01)

        val snapshot = snapshotOf(result.lines)
        assertTrue(snapshot.overviewLines().isNotEmpty())
        assertEquals(listOf("Weekly Session", "Weekly"), snapshot.primaryProgressLines(2).map { it.label })
        assertNotNull(selectStatusStripLines(snapshot))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun explicitZeroRemainingFractionYieldsFullUsageForSummaryAndLegacy() = runTest {
        enqueueLoadAssist()
        server.enqueue(
            ok(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Shared",
                        "buckets": [
                          {"bucketId": "gemini-5h", "remainingFraction": 0.0, "resetTime": "2026-11-15T15:00:00Z"},
                          {"bucketId": "gemini-weekly", "remainingFraction": 0.0, "resetTime": "2026-11-20T00:00:00Z"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val summaryResult = probe()
        assertEquals(listOf("Weekly Session", "Weekly"), summaryResult.lines.map { it.label })
        assertTrue(summaryResult.lines.all { kotlin.math.abs((it as MetricLine.Progress).used - 100.0) < 0.01 })

        enqueueLoadAssist()
        server.enqueue(ok(claudeOnlySummaryBody()))
        server.enqueue(
            ok(
                """
                {
                  "models": {
                    "gemini-3-pro": {
                      "displayName": "Gemini 3 Pro",
                      "quotaInfo": {"remainingFraction": 0.0, "resetTime": "2026-11-15T15:00:00Z"}
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val legacyResult = probe()
        val session = legacyResult.lines.first { it.label == "Weekly Session" } as MetricLine.Progress
        assertEquals(100.0, session.used, 0.01)
        assertEquals("overview", session.scope)
        assertEquals(1, session.primaryOrder)
        assertTrue(snapshotOf(legacyResult.lines).overviewLines().isNotEmpty())
    }

    @Test
    fun argonBucketWithOmittedRemainingFractionIsExhausted() = runTest {
        enqueueLoadAssist()
        server.enqueue(
            ok(
                """
                {
                  "response": {
                    "groups": [
                      {
                        "displayName": "Shared",
                        "buckets": [
                          {"bucketId": "gemini-5h", "remainingFraction": 0.75, "resetTime": "2026-11-15T15:00:00Z"}
                        ]
                      },
                      {
                        "displayName": "Gemini 4 Argon",
                        "buckets": [
                          {"bucketId": "argon-weekly", "window": "weekly", "resetTime": "2026-11-20T00:00:00Z"}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = probe()

        assertEquals(listOf("Weekly Session", "Argon Weekly"), result.lines.map { it.label })
        val argon = result.lines.first { it.label == "Argon Weekly" } as MetricLine.Progress
        assertEquals(100.0, argon.used, 0.01)
        assertEquals("detail", argon.scope)
        assertEquals("weekly", argon.period)
        assertEquals(7L * 24L * 3600_000L, argon.periodDurationMs)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun exhaustedPrimaryLineStillRendersInCardsWidgetsAndNotificationStrip() {
        val snapshot = snapshotOf(
            listOf(
                MetricLine.Progress(
                    label = "Weekly Session",
                    used = 100.0,
                    limit = 100.0,
                    periodDurationMs = 5L * 3600_000L,
                    primaryOrder = 1,
                    scope = "overview",
                ),
            ),
        )

        // ProviderCard shows this section only when this list is empty.
        assertTrue(snapshot.overviewLines().take(4).isNotEmpty())
        assertTrue(snapshot.primaryProgressLines(2).isNotEmpty())
        assertEquals("Weekly Session", snapshot.primaryProgressLines(2).first().label)

        val selected = selectStatusStripLines(snapshot)
        assertNotNull(selected)
        assertEquals("Weekly Session", selected!!.primary.label)
        assertEquals(100.0, selected.primary.used, 0.01)

        val entries = usageStatusEntries(listOf(snapshot))
        assertEquals(1, entries.size)
        assertEquals("Weekly Session", entries[0].primary.label)
        assertFalse(entries[0].primary.usedFraction < 1.0)

        val mini = buildMiniWidgetDisplay(
            snapshot,
            "acct-1",
            UsageDisplayMode.LEFT,
            needsSetupLabel = JAPANESE_MINI_NEEDS_SETUP,
        )
        assertNotNull(mini)
        assertEquals("0%", mini!!.valueText)
        assertEquals(1.0, mini.usedFraction!!, 0.0001)
        assertEquals("Weekly Session", snapshot.displayLineLabel(selected.primary))
    }
}
