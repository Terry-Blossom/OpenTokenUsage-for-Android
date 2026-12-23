package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.AntigravityClient
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.ProviderSnapshot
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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.Collections

class AntigravityGemini5hRegressionTest {
    private lateinit var server: MockWebServer
    private lateinit var http: OkHttpClient
    private lateinit var baseUrl: String

    private val nowMs = Instant.parse("2026-11-15T10:00:00Z").toEpochMilli()
    private val fiveHoursMs = 5L * 3600_000L
    private val weekMs = 7L * 24L * 3600_000L
    private val withinGuardReset = "2026-11-15T15:00:00Z"
    private val boundaryGuardReset = "2026-11-15T15:30:00Z"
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

    private fun bucket(
        bucketId: String,
        remainingFraction: Double? = null,
        resetTime: String? = null,
        disabled: Boolean? = null,
        window: String? = null,
    ): String {
        val fields = mutableListOf<String>()
        fields += """"bucketId":"$bucketId""""
        if (window != null) fields += """"window":"$window""""
        if (remainingFraction != null) fields += """"remainingFraction":$remainingFraction"""
        if (resetTime != null) fields += """"resetTime":"$resetTime""""
        if (disabled != null) fields += """"disabled":$disabled"""
        return "{${fields.joinToString(",")}}"
    }

    private fun group(displayName: String, vararg buckets: String): String =
        """{"displayName":"$displayName","buckets":[${buckets.joinToString(",")}]}"""

    private fun summaryBody(vararg groups: String): String =
        """{"response":{"groups":[${groups.joinToString(",")}]}}"""

    private fun modelEntry(
        key: String,
        displayName: String,
        remainingFraction: Double? = null,
        resetTime: String? = null,
    ): String {
        val quotaFields = mutableListOf<String>()
        if (remainingFraction != null) quotaFields += """"remainingFraction":$remainingFraction"""
        if (resetTime != null) quotaFields += """"resetTime":"$resetTime""""
        return """"$key":{"displayName":"$displayName","quotaInfo":{${quotaFields.joinToString(",")}}}"""
    }

    private fun modelsBody(vararg entries: String): String =
        """{"models":{${entries.joinToString(",")}}}"""

    private fun sharedAllFourSummary(): String = summaryBody(
        group(
            "Shared",
            bucket("gemini-5h", 0.75, withinGuardReset),
            bucket("gemini-weekly", 0.50, beyondGuardReset),
            bucket("3p-5h", 0.50, withinGuardReset),
            bucket("3p-weekly", 0.80, beyondGuardReset),
        ),
    )

    @Test
    fun dailyCompleteSummarySkipsProdSummaryRequest() = runTest {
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
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(sharedAllFourSummary())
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
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(sharedAllFourSummary())
                    path.endsWith(":fetchAvailableModels") -> MockResponse().setResponseCode(500)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        prod.start()
        daily.start()
        try {
            val result = twoHostClient(prod, daily).probe(
                account("ag-daily-complete"),
                AccountSecret(accessToken = "ya29.test"),
                nowMs = nowMs,
            )

            assertEquals(
                listOf("prod:/v1internal:loadCodeAssist", "daily:/v1internal:retrieveUserQuotaSummary"),
                calls.toList(),
            )
            assertEquals(1, prod.requestCount)
            assertEquals(1, daily.requestCount)
            assertEquals(listOf("Session", "Weekly", "Claude", "Claude Weekly"), result.lines.map { it.label })
            val session = result.lines.first { it.label == "Session" } as MetricLine.Progress
            assertEquals(25.0, session.used, 0.01)
            assertEquals("overview", session.scope)
            assertEquals(1, session.primaryOrder)
            assertEquals(fiveHoursMs, session.periodDurationMs)
        } finally {
            daily.shutdown()
            prod.shutdown()
        }
    }

    @Test
    fun weeklyOnlySummaryBackfillsSessionFromDailyModelsWithinGuard() = runTest {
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
                    path.endsWith(":retrieveUserQuotaSummary") -> MockResponse().setResponseCode(500)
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
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(
                        summaryBody(group("Shared", bucket("gemini-weekly", 0.50, beyondGuardReset))),
                    )
                    path.endsWith(":fetchAvailableModels") -> ok(
                        modelsBody(
                            modelEntry("gemini-2.5-pro", "Gemini 2.5 Pro", 0.60, withinGuardReset),
                            modelEntry("claude-sonnet", "Claude Sonnet", 0.40, withinGuardReset),
                        ),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        prod.start()
        daily.start()
        try {
            val result = twoHostClient(prod, daily).probe(
                account("ag-weekly-only"),
                AccountSecret(accessToken = "ya29.test"),
                nowMs = nowMs,
            )

            assertEquals(
                listOf(
                    "prod:/v1internal:loadCodeAssist",
                    "daily:/v1internal:retrieveUserQuotaSummary",
                    "prod:/v1internal:retrieveUserQuotaSummary",
                    "daily:/v1internal:fetchAvailableModels",
                ),
                calls.toList(),
            )
            assertEquals(listOf("Session", "Weekly"), result.lines.map { it.label })
            val session = result.lines.first { it.label == "Session" } as MetricLine.Progress
            assertEquals(40.0, session.used, 0.01)
            assertEquals(fiveHoursMs, session.periodDurationMs)
            assertEquals(1, session.primaryOrder)
            val weekly = result.lines.first { it.label == "Weekly" } as MetricLine.Progress
            assertEquals(50.0, weekly.used, 0.01)
            assertEquals(weekMs, weekly.periodDurationMs)
            assertTrue(calls.none { it == "prod:/v1internal:fetchAvailableModels" })
        } finally {
            daily.shutdown()
            prod.shutdown()
        }
    }

    @Test
    fun weeklyOnlySummaryBeyondGuardDoesNotAddSessionOrDuplicateWeekly() = runTest {
        server.enqueue(ok("""{"cloudaicompanionProject":"proj-1"}"""))
        server.enqueue(ok(summaryBody(group("Shared", bucket("gemini-weekly", 0.50, beyondGuardReset)))))
        server.enqueue(
            ok(modelsBody(modelEntry("gemini-2.5-pro", "Gemini 2.5 Pro", 0.60, "2026-11-20T12:00:00Z"))),
        )

        val result = client().probe(
            account("ag-weekly-only-guard"),
            AccountSecret(accessToken = "ya29.test"),
            nowMs = nowMs,
        )

        assertEquals(listOf("Weekly"), result.lines.map { it.label })
        val weekly = result.lines.single() as MetricLine.Progress
        assertEquals(50.0, weekly.used, 0.01)
        assertEquals(weekMs, weekly.periodDurationMs)
        assertEquals(Instant.parse(beyondGuardReset).toEpochMilli(), weekly.resetsAtMs)
        assertFalse(result.lines.any { it.label == "Session" })
        assertEquals(3, server.requestCount)
    }

    @Test
    fun legacyFallbackBeyondGuardBecomesWeeklyWhenNoWeeklyExists() = runTest {
        server.enqueue(ok("""{"cloudaicompanionProject":"proj-1"}"""))
        server.enqueue(ok("""{"response":{"groups":[]}}"""))
        server.enqueue(
            ok(
                modelsBody(
                    modelEntry("gemini-2.5-pro", "Gemini 2.5 Pro", 0.60, beyondGuardReset),
                    modelEntry("claude-sonnet", "Claude Sonnet", 0.40, withinGuardReset),
                ),
            ),
        )

        val result = client().probe(
            account("ag-legacy-weekly-guard"),
            AccountSecret(accessToken = "ya29.test"),
            nowMs = nowMs,
        )

        assertEquals(listOf("Weekly", "Claude"), result.lines.map { it.label })
        val weekly = result.lines[0] as MetricLine.Progress
        assertEquals(40.0, weekly.used, 0.01)
        assertEquals(100.0, weekly.limit, 0.01)
        assertEquals(Instant.parse(beyondGuardReset).toEpochMilli(), weekly.resetsAtMs)
        assertEquals(weekMs, weekly.periodDurationMs)
        assertEquals("weekly", weekly.period)
        assertEquals("overview", weekly.scope)
        assertEquals(2, weekly.primaryOrder)
        val claude = result.lines[1] as MetricLine.Progress
        assertEquals(60.0, claude.used, 0.01)
        assertEquals(fiveHoursMs, claude.periodDurationMs)
        assertEquals("detail", claude.scope)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun legacyFallbackAtFiveAndHalfHourBoundaryRemainsSession() = runTest {
        server.enqueue(ok("""{"cloudaicompanionProject":"proj-1"}"""))
        server.enqueue(ok("""{"response":{"groups":[]}}"""))
        server.enqueue(
            ok(modelsBody(modelEntry("gemini-2.5-pro", "Gemini 2.5 Pro", 0.60, boundaryGuardReset))),
        )

        val result = client().probe(
            account("ag-legacy-boundary"),
            AccountSecret(accessToken = "ya29.test"),
            nowMs = nowMs,
        )

        assertEquals(listOf("Session"), result.lines.map { it.label })
        val session = result.lines.single() as MetricLine.Progress
        assertEquals(40.0, session.used, 0.01)
        assertEquals(fiveHoursMs, session.periodDurationMs)
        assertEquals(1, session.primaryOrder)
        assertEquals("overview", session.scope)
        assertEquals(Instant.parse(boundaryGuardReset).toEpochMilli(), session.resetsAtMs)
    }

    @Test
    fun disabledGemini5hOnDailyDoesNotHideProdValidBucket() = runTest {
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
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(
                        summaryBody(group("Shared", bucket("gemini-5h", 0.75, withinGuardReset))),
                    )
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
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(
                        summaryBody(group("Shared", bucket("gemini-5h", resetTime = withinGuardReset, disabled = true))),
                    )
                    path.endsWith(":fetchAvailableModels") -> MockResponse().setResponseCode(500)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        prod.start()
        daily.start()
        try {
            val result = twoHostClient(prod, daily).probe(
                account("ag-disabled-5h"),
                AccountSecret(accessToken = "ya29.test"),
                nowMs = nowMs,
            )

            assertEquals(
                listOf(
                    "prod:/v1internal:loadCodeAssist",
                    "daily:/v1internal:retrieveUserQuotaSummary",
                    "prod:/v1internal:retrieveUserQuotaSummary",
                ),
                calls.toList(),
            )
            assertEquals(2, prod.requestCount)
            assertEquals(1, daily.requestCount)
            assertEquals(listOf("Session"), result.lines.map { it.label })
            val session = result.lines.single() as MetricLine.Progress
            assertEquals(25.0, session.used, 0.01)
            assertEquals(fiveHoursMs, session.periodDurationMs)
            assertEquals("overview", session.scope)
        } finally {
            daily.shutdown()
            prod.shutdown()
        }
    }

    @Test
    fun summaryBucketWithoutRemainingFractionButWithResetTimeIsExhausted() = runTest {
        server.enqueue(ok("""{"cloudaicompanionProject":"proj-1"}"""))
        server.enqueue(
            ok(
                summaryBody(
                    group(
                        "Shared",
                        bucket("gemini-5h", resetTime = withinGuardReset),
                        bucket("gemini-weekly", resetTime = beyondGuardReset),
                    ),
                ),
            ),
        )

        val result = client().probe(
            account("ag-exhausted-reset"),
            AccountSecret(accessToken = "ya29.test"),
            nowMs = nowMs,
        )

        assertEquals(listOf("Session", "Weekly"), result.lines.map { it.label })
        val byLabel = result.lines.associateBy { it.label }
        val session = byLabel.getValue("Session") as MetricLine.Progress
        val weekly = byLabel.getValue("Weekly") as MetricLine.Progress
        assertEquals(100.0, session.used, 0.01)
        assertEquals(100.0, weekly.used, 0.01)
        assertEquals("overview", session.scope)
        assertEquals("overview", weekly.scope)
        assertEquals(1, session.primaryOrder)
        assertEquals(2, weekly.primaryOrder)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun summaryBucketMissingRemainingFractionAndResetTimeIsSkippedForLaterHost() = runTest {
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
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(
                        summaryBody(group("Shared", bucket("gemini-5h", 0.75, withinGuardReset))),
                    )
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
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(summaryBody(group("Shared", bucket("gemini-5h"))))
                    path.endsWith(":fetchAvailableModels") -> MockResponse().setResponseCode(500)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        prod.start()
        daily.start()
        try {
            val result = twoHostClient(prod, daily).probe(
                account("ag-incomplete-bucket"),
                AccountSecret(accessToken = "ya29.test"),
                nowMs = nowMs,
            )

            assertEquals(
                listOf(
                    "prod:/v1internal:loadCodeAssist",
                    "daily:/v1internal:retrieveUserQuotaSummary",
                    "prod:/v1internal:retrieveUserQuotaSummary",
                ),
                calls.toList(),
            )
            assertEquals(listOf("Session"), result.lines.map { it.label })
            val session = result.lines.single() as MetricLine.Progress
            assertEquals(25.0, session.used, 0.01)
            assertEquals(fiveHoursMs, session.periodDurationMs)
        } finally {
            daily.shutdown()
            prod.shutdown()
        }
    }

    @Test
    fun unconsumedDummyBucketOnDailyIsSkippedWithoutBlockingProd() = runTest {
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
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(
                        summaryBody(group("Shared", bucket("gemini-5h", 0.75, withinGuardReset))),
                    )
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
                    path.endsWith(":retrieveUserQuotaSummary") -> ok(
                        summaryBody(
                            group(
                                "Shared",
                                bucket("gemini-5h", remainingFraction = 1.0),
                                bucket("gemini-weekly", 0.50, beyondGuardReset),
                            ),
                        ),
                    )
                    path.endsWith(":fetchAvailableModels") -> MockResponse().setResponseCode(500)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        prod.start()
        daily.start()
        try {
            val result = twoHostClient(prod, daily).probe(
                account("ag-dummy-bucket"),
                AccountSecret(accessToken = "ya29.test"),
                nowMs = nowMs,
            )

            assertEquals(
                listOf(
                    "prod:/v1internal:loadCodeAssist",
                    "daily:/v1internal:retrieveUserQuotaSummary",
                    "prod:/v1internal:retrieveUserQuotaSummary",
                ),
                calls.toList(),
            )
            assertEquals(listOf("Session", "Weekly"), result.lines.map { it.label })
            val byLabel = result.lines.associateBy { it.label }
            val session = byLabel.getValue("Session") as MetricLine.Progress
            val weekly = byLabel.getValue("Weekly") as MetricLine.Progress
            assertEquals(25.0, session.used, 0.01)
            assertEquals(50.0, weekly.used, 0.01)
        } finally {
            daily.shutdown()
            prod.shutdown()
        }
    }

    @Test
    fun loadCodeAssistFailureThenSummary401RefreshesOnceAndRetries() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(ok("""{"access_token":"ya29.new-token","refresh_token":"1//rotated","expires_in":3600}"""))
        server.enqueue(ok(summaryBody(group("Shared", bucket("gemini-5h", 0.75, withinGuardReset)))))

        val result = oauthClient().probe(
            account("ag-refresh-retry"),
            AccountSecret(accessToken = "ya29.old", refreshToken = "1//old"),
            nowMs = nowMs,
        )

        assertEquals("ya29.new-token", result.updatedSecret?.accessToken)
        assertEquals("1//rotated", result.updatedSecret?.refreshToken)
        val session = result.lines.single() as MetricLine.Progress
        assertEquals("Session", session.label)
        assertEquals(25.0, session.used, 0.01)
        assertEquals(4, server.requestCount)

        val loadReq = server.takeRequest()
        assertEquals("/v1internal:loadCodeAssist", loadReq.path)
        assertEquals("Bearer ya29.old", loadReq.getHeader("Authorization"))
        val firstSummary = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", firstSummary.path)
        assertEquals("Bearer ya29.old", firstSummary.getHeader("Authorization"))
        assertEquals("{}", firstSummary.body.readUtf8())
        val tokenReq = server.takeRequest()
        assertEquals("/token", tokenReq.path)
        assertTrue(tokenReq.body.readUtf8().contains("grant_type=refresh_token"))
        val retriedSummary = server.takeRequest()
        assertEquals("/v1internal:retrieveUserQuotaSummary", retriedSummary.path)
        assertEquals("Bearer ya29.new-token", retriedSummary.getHeader("Authorization"))
        assertEquals("{}", retriedSummary.body.readUtf8())
    }

    @Test
    fun summary403AfterFailedLoadCodeAssistDoesNotRefresh() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"message":"project denied"}}"""))

        try {
            oauthClient().probe(
                account("ag-403-no-refresh"),
                AccountSecret(accessToken = "ya29.old", refreshToken = "1//old"),
                nowMs = nowMs,
            )
            fail("Expected ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(403, e.statusCode)
            assertNull(e.updatedSecret)
        }

        assertEquals(2, server.requestCount)
        assertEquals("/v1internal:loadCodeAssist", server.takeRequest().path)
        assertEquals("/v1internal:retrieveUserQuotaSummary", server.takeRequest().path)
    }

    @Test
    fun summary401DoesNotRefreshAgainAfterLoadCodeAssistRefresh() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(ok("""{"access_token":"ya29.refreshed","refresh_token":"1//rotated","expires_in":3600}"""))
        server.enqueue(ok("""{"cloudaicompanionProject":"proj-1"}"""))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(401))

        try {
            oauthClient().probe(
                account("ag-no-double-refresh"),
                AccountSecret(accessToken = "ya29.stale", refreshToken = "1//old"),
                nowMs = nowMs,
            )
            fail("Expected ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
            assertEquals("ya29.refreshed", e.updatedSecret?.accessToken)
            assertEquals("1//rotated", e.updatedSecret?.refreshToken)
        }

        assertEquals(5, server.requestCount)
        assertEquals(
            listOf(
                "/v1internal:loadCodeAssist",
                "/token",
                "/v1internal:loadCodeAssist",
                "/v1internal:retrieveUserQuotaSummary",
                "/v1internal:retrieveUserQuotaSummary",
            ),
            (1..5).map { server.takeRequest().path },
        )
    }

    @Test
    fun summary401RetryFailureKeepsAuthErrorAndPreservesRefreshedSecret() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(ok("""{"access_token":"ya29.new-token","refresh_token":"1//rotated","expires_in":3600}"""))
        server.enqueue(MockResponse().setResponseCode(401))

        try {
            oauthClient().probe(
                account("ag-retry-fails"),
                AccountSecret(accessToken = "ya29.old", refreshToken = "1//old"),
                nowMs = nowMs,
            )
            fail("Expected ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
            assertEquals("ya29.new-token", e.updatedSecret?.accessToken)
            assertEquals("1//rotated", e.updatedSecret?.refreshToken)
        }

        assertEquals(4, server.requestCount)
        assertEquals(
            listOf(
                "/v1internal:loadCodeAssist",
                "/v1internal:retrieveUserQuotaSummary",
                "/token",
                "/v1internal:retrieveUserQuotaSummary",
            ),
            (1..4).map { server.takeRequest().path },
        )
    }

    @Test
    fun cachedWeeklySessionSnapshotStaysInOverviewAndDisplaysAsSession5h() {
        val legacySession = MetricLine.Progress(
            "Weekly Session",
            30.0,
            100.0,
            periodDurationMs = fiveHoursMs,
            primaryOrder = 1,
        )
        val session = MetricLine.Progress("Session", 25.0, 100.0, periodDurationMs = fiveHoursMs, primaryOrder = 1)
        val weekly = MetricLine.Progress("Weekly", 50.0, 100.0, periodDurationMs = weekMs, primaryOrder = 2, period = "weekly")
        val claude = MetricLine.Progress("Claude", 40.0, 100.0, periodDurationMs = fiveHoursMs, scope = "detail")
        val snapshot = ProviderSnapshot(
            accountId = "acct-1",
            providerId = "antigravity",
            displayName = "Antigravity",
            fetchedAtMs = 1_780_000_000_000L,
            lines = listOf(legacySession, weekly, claude),
        )

        assertEquals(listOf<MetricLine>(legacySession, weekly), snapshot.overviewLines())
        assertEquals(listOf(legacySession, weekly), snapshot.primaryProgressLines(2))
        assertEquals(listOf<MetricLine>(legacySession, weekly, claude), snapshot.homeOverviewLines())
        assertEquals("Gemini (5h)", snapshot.displayLineLabel(legacySession))
        assertEquals("Gemini (Weekly)", snapshot.displayLineLabel(weekly))
        assertEquals("Claude & GPT (5h)", snapshot.displayLineLabel(claude))

        val current = snapshot.copy(lines = listOf(session, weekly))
        assertEquals(listOf<MetricLine>(session, weekly), current.overviewLines())
        assertEquals("Gemini (5h)", current.displayLineLabel(session))

        for (providerId in listOf("claude", "muse", "opencode-go")) {
            val otherCurrent = snapshot.copy(providerId = providerId, lines = listOf(session))
            assertEquals("Session", otherCurrent.displayLineLabel(session))
            val otherLegacy = snapshot.copy(providerId = providerId, lines = listOf(legacySession))
            assertEquals("Weekly Session", otherLegacy.displayLineLabel(legacySession))
        }

        val text = MetricLine.Text("Session", "value")
        assertEquals("Session", snapshot.copy(lines = listOf(text)).displayLineLabel(text))
    }
}
