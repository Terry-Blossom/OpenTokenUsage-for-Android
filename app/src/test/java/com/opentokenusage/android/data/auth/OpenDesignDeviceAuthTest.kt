package com.opentokenusage.android.data.auth

import com.opentokenusage.android.data.network.ProviderErrorKind
import com.opentokenusage.android.data.network.ProviderProbeException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import java.time.Instant

class OpenDesignDeviceAuthTest {
    private lateinit var server: MockWebServer
    private lateinit var http: OkHttpClient
    private lateinit var baseUrl: String
    private val fixedNowMs = Instant.parse("2026-12-30T02:00:00Z").toEpochMilli()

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

    private fun client(
        nowMs: Long = fixedNowMs,
        allowedHosts: Set<String> = OpenDesignDeviceAuthClient.ALLOWED_ACTIVATION_HOSTS,
    ) = OpenDesignDeviceAuthClient(
        http = http,
        baseUrl = baseUrl,
        nowMsProvider = { nowMs },
        allowedActivationHosts = allowedHosts,
    )

    private fun jsonResponse(code: Int, body: String) =
        MockResponse()
            .setResponseCode(code)
            .addHeader("Content-Type", "application/json")
            .setBody(body)

    private fun startPayload(
        deviceId: String = "dev_abc-123",
        userCode: String = "AB12CD",
        deviceSecret: String = "synthetic-device-secret-001",
        activationUrl: String = "https://open-design.ai/cloud/cli/activate?deviceId=dev_abc-123&userCode=AB12CD",
        pollIntervalSeconds: String = "2",
        expiresAt: String = "2026-12-30T02:15:00Z",
    ) = """
        {
          "deviceId": "$deviceId",
          "userCode": "$userCode",
          "status": "pending",
          "cliVersion": "0.3.24",
          "host": "android",
          "profile": "default",
          "expiresAt": "$expiresAt",
          "deviceSecret": "$deviceSecret",
          "activationUrl": "$activationUrl",
          "pollIntervalSeconds": $pollIntervalSeconds
        }
    """.trimIndent()

    @Test
    fun startAuthorizationHappyPathAndPayloadVerification() = runTest {
        server.enqueue(jsonResponse(201, startPayload(pollIntervalSeconds = "4")))

        val auth = client().startAuthorization(
            host = "opentokenusage-android",
            profile = "default",
            cliVersion = "0.3.24",
        )

        assertEquals("dev_abc-123", auth.deviceId)
        assertEquals("AB12CD", auth.userCode)
        assertEquals("synthetic-device-secret-001", auth.deviceSecret)
        assertEquals(
            "https://open-design.ai/cloud/cli/activate?deviceId=dev_abc-123&userCode=AB12CD",
            auth.activationUrl,
        )
        assertEquals(4, auth.pollIntervalSeconds)
        assertEquals(Instant.parse("2026-12-30T02:15:00Z").toEpochMilli(), auth.expiresAtMs)
        assertFalse(auth.toString().contains("synthetic-device-secret-001"))

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/v1/cli/device-authorizations", req.path)
        val reqJson = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("opentokenusage-android", reqJson["host"]?.jsonPrimitive?.content)
        assertEquals("default", reqJson["profile"]?.jsonPrimitive?.content)
        assertEquals("0.3.24", reqJson["cliVersion"]?.jsonPrimitive?.content)
    }

    @Test
    fun startAuthorizationRejectsInvalidDeviceId() = runTest {
        val badIds = listOf(
            "../evil",
            "dev/123",
            "dev?foo=bar",
            "dev 123",
            "",
            "a".repeat(129),
        )
        for (badId in badIds) {
            server.enqueue(jsonResponse(201, startPayload(deviceId = badId)))
            try {
                client().startAuthorization()
                fail("Expected invalid deviceId to be rejected: $badId")
            } catch (e: ProviderProbeException) {
                assertFalse(e.message.orEmpty().contains("synthetic-device-secret-001"))
                assertFalse(e.message.orEmpty().contains(badId.takeIf { it.length > 3 } ?: "___"))
            }
        }
    }

    @Test
    fun startAuthorizationRejectsDisallowedActivationUrls() = runTest {
        val badUrls = listOf(
            "http://open-design.ai/cloud/cli/activate?deviceId=dev_1",
            "https://evil.example/cloud/cli/activate",
            "https://open-design.ai.evil.com/cloud/cli/activate",
            "https://user:pass@open-design.ai/cloud/cli/activate",
            "https://user@open-design.ai/cloud/cli/activate",
            "https://open-design.ai:8443/cloud/cli/activate",
            "javascript:alert(1)",
            "https://sub.open-design.ai/cloud/cli/activate",
        )
        for (badUrl in badUrls) {
            server.enqueue(jsonResponse(201, startPayload(activationUrl = badUrl)))
            try {
                client().startAuthorization()
                fail("Expected disallowed activationUrl to be rejected: $badUrl")
            } catch (e: ProviderProbeException) {
                assertFalse(e.message.orEmpty().contains("synthetic-device-secret-001"))
                assertFalse(e.message.orEmpty().contains(badUrl))
            }
        }
    }

    @Test
    fun pollIntervalAndExpiryAreClamped() = runTest {
        // Too small / missing / invalid pollIntervalSeconds -> 2; far future expiresAt -> +30m
        server.enqueue(
            jsonResponse(
                201,
                startPayload(
                    pollIntervalSeconds = "0",
                    expiresAt = "2026-12-30T10:00:00Z",
                ),
            ),
        )
        val clampedHigh = client().startAuthorization()
        assertEquals(2, clampedHigh.pollIntervalSeconds)
        assertEquals(fixedNowMs + 30 * 60_000L, clampedHigh.expiresAtMs)

        // Too large pollIntervalSeconds -> 30; missing expiresAt -> +15m
        server.enqueue(
            jsonResponse(
                201,
                """
                {
                  "deviceId": "dev_clamp_2",
                  "userCode": "XY98ZT",
                  "deviceSecret": "synthetic-device-secret-002",
                  "activationUrl": "https://open-design.ai/cloud/cli/activate?deviceId=dev_clamp_2",
                  "pollIntervalSeconds": 999
                }
                """.trimIndent(),
            ),
        )
        val clampedDefault = client().startAuthorization()
        assertEquals(30, clampedDefault.pollIntervalSeconds)
        assertEquals(fixedNowMs + 15 * 60_000L, clampedDefault.expiresAtMs)

        // Invalid string pollIntervalSeconds -> 2
        server.enqueue(
            jsonResponse(
                201,
                startPayload(pollIntervalSeconds = "\"not-a-number\""),
            ),
        )
        assertEquals(2, client().startAuthorization().pollIntervalSeconds)

        // Direct pure helper assertions
        assertEquals(2, OpenDesignDeviceAuthClient.clampPollIntervalSeconds(null))
        assertEquals(2, OpenDesignDeviceAuthClient.clampPollIntervalSeconds(-10))
        assertEquals(30, OpenDesignDeviceAuthClient.clampPollIntervalSeconds(45))
        assertEquals(fixedNowMs + 15 * 60_000L, OpenDesignDeviceAuthClient.clampExpiresAtMs(null, fixedNowMs))
        assertEquals(
            fixedNowMs + 30 * 60_000L,
            OpenDesignDeviceAuthClient.clampExpiresAtMs(fixedNowMs + 99 * 60_000L, fixedNowMs),
        )
    }

    @Test
    fun pollPendingThenApprovedReturnsControlKeyAndDiscardsRuntimeKey() = runTest {
        val deviceSecret = "synthetic-device-secret-poll"
        val controlKey = "vela_ctrl_synthetic_control_key_123"
        val runtimeKey = "sk-amr-synthetic_runtime_key_must_discard"

        server.enqueue(
            jsonResponse(
                200,
                """
                {
                  "deviceId": "dev_abc-123",
                  "userCode": "AB12CD",
                  "status": "pending",
                  "controlKey": null,
                  "runtimeKey": null,
                  "user": null
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            jsonResponse(
                200,
                """
                {
                  "deviceId": "dev_abc-123",
                  "userCode": "AB12CD",
                  "status": "approved",
                  "controlKey": "  $controlKey  ",
                  "runtimeKey": "$runtimeKey",
                  "user": {
                    "email": "test@example.com",
                    "name": "Test User"
                  }
                }
                """.trimIndent(),
            ),
        )

        val pending = client().pollAuthorization("dev_abc-123", deviceSecret)
        assertEquals(OpenDesignDevicePollResult.Pending, pending)

        val approved = client().pollAuthorization("dev_abc-123", deviceSecret)
        assertTrue(approved is OpenDesignDevicePollResult.Approved)
        approved as OpenDesignDevicePollResult.Approved
        assertEquals(controlKey, approved.controlKey)
        assertEquals("test@example.com", approved.accountLabelHint)
        assertFalse(approved.toString().contains(controlKey))
        assertFalse(approved.toString().contains(runtimeKey))
        assertFalse(approved.toString().contains(deviceSecret))

        val req1 = server.takeRequest()
        assertEquals("POST", req1.method)
        assertEquals("/api/v1/cli/device-authorizations/dev_abc-123/token", req1.path)
        val reqJson = Json.parseToJsonElement(req1.body.readUtf8()).jsonObject
        assertEquals(deviceSecret, reqJson["deviceSecret"]?.jsonPrimitive?.content)
    }

    @Test
    fun pollApprovedWithNameFallbackAndAuthorizedStatus() = runTest {
        server.enqueue(
            jsonResponse(
                200,
                """
                {
                  "status": "authorized",
                  "controlKey": "vela_ctrl_synthetic_ok_456",
                  "user": { "name": "Design Tester" }
                }
                """.trimIndent(),
            ),
        )

        val result = client().pollAuthorization("dev_2", "synthetic-secret-2")
        assertTrue(result is OpenDesignDevicePollResult.Approved)
        result as OpenDesignDevicePollResult.Approved
        assertEquals("vela_ctrl_synthetic_ok_456", result.controlKey)
        assertEquals("Design Tester", result.accountLabelHint)
    }

    @Test
    fun pollApprovedWithInvalidOrBlankControlKeyRejectedWithoutLeakingSecrets() = runTest {
        val deviceSecret = "synthetic-device-secret-leakcheck"
        val badKey = "sk-amr-not-a-control-key-999"
        val runtimeKey = "sk-amr-runtime-leakcheck-888"

        val bodies = listOf(
            """{"status":"approved","controlKey":"$badKey","runtimeKey":"$runtimeKey"}""",
            """{"status":"approved","controlKey":"   ","runtimeKey":"$runtimeKey"}""",
            """{"status":"approved","controlKey":"vela_ctrl_","runtimeKey":"$runtimeKey"}""",
            """{"status":"approved","controlKey":null,"runtimeKey":"$runtimeKey"}""",
        )

        for (body in bodies) {
            server.enqueue(jsonResponse(200, body))
            try {
                client().pollAuthorization("dev_leak", deviceSecret)
                fail("Expected invalid controlKey rejection")
            } catch (e: ProviderProbeException) {
                val msg = e.message.orEmpty()
                assertFalse(msg.contains(deviceSecret))
                assertFalse(msg.contains(badKey))
                assertFalse(msg.contains(runtimeKey))
            }
        }
    }

    @Test
    fun pollHandlesDeniedCanceledExpiredAndHttpStatusesSafely() = runTest {
        val deviceSecret = "synthetic-device-secret-http"
        val rawBodySecret = "raw-secret-body-token-should-never-surface"

        for (status in listOf("denied", "rejected", "canceled", "cancelled")) {
            server.enqueue(jsonResponse(200, """{"status":"$status"}"""))
            assertEquals(OpenDesignDevicePollResult.Denied, client().pollAuthorization("dev_s", deviceSecret))
        }

        server.enqueue(jsonResponse(200, """{"status":"expired"}"""))
        assertEquals(OpenDesignDevicePollResult.Expired, client().pollAuthorization("dev_s", deviceSecret))

        // HTTP 429 with Retry-After clamped to <= 60s
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "45")
                .setBody("""{"error":"$rawBodySecret"}"""),
        )
        val retry45 = client().pollAuthorization("dev_s", deviceSecret)
        assertEquals(OpenDesignDevicePollResult.RetryLater(45_000L), retry45)

        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "300")
                .setBody("""{"error":"$rawBodySecret"}"""),
        )
        val retryClamped = client().pollAuthorization("dev_s", deviceSecret)
        assertEquals(OpenDesignDevicePollResult.RetryLater(60_000L), retryClamped)

        // HTTP 500 -> transient retryable HTTP error (no raw body or secret)
        server.enqueue(jsonResponse(500, """{"error":"$rawBodySecret"}"""))
        try {
            client().pollAuthorization("dev_s", deviceSecret)
            fail("Expected 500 exception")
        } catch (e: ProviderProbeException) {
            assertEquals(500, e.statusCode)
            assertTrue(OpenDesignDeviceAuthCoordinator.isTransientPollFailure(e))
            assertFalse(e.message.orEmpty().contains(rawBodySecret))
            assertFalse(e.message.orEmpty().contains(deviceSecret))
        }

        // HTTP 404 -> non-retryable HTTP error
        server.enqueue(jsonResponse(404, """{"error":"$rawBodySecret"}"""))
        try {
            client().pollAuthorization("dev_s", deviceSecret)
            fail("Expected 404 exception")
        } catch (e: ProviderProbeException) {
            assertEquals(404, e.statusCode)
            assertFalse(e.isAuthError)
            assertFalse(OpenDesignDeviceAuthCoordinator.isTransientPollFailure(e))
            assertFalse(e.message.orEmpty().contains(rawBodySecret))
            assertFalse(e.message.orEmpty().contains(deviceSecret))
        }

        // HTTP 401 -> non-retryable auth error
        server.enqueue(jsonResponse(401, """{"error":"$rawBodySecret"}"""))
        try {
            client().pollAuthorization("dev_s", deviceSecret)
            fail("Expected 401 exception")
        } catch (e: ProviderProbeException) {
            assertEquals(401, e.statusCode)
            assertTrue(e.isAuthError)
            assertEquals(ProviderErrorKind.AUTH, e.errorKind)
            assertFalse(OpenDesignDeviceAuthCoordinator.isTransientPollFailure(e))
            assertFalse(e.message.orEmpty().contains(rawBodySecret))
            assertFalse(e.message.orEmpty().contains(deviceSecret))
        }
    }

    @Test
    fun pollRejectsInvalidDeviceIdBeforeSendingRequest() = runTest {
        val before = server.requestCount
        try {
            client().pollAuthorization("bad/id", "synthetic-secret")
            fail("Expected invalid deviceId rejection")
        } catch (e: ProviderProbeException) {
            assertFalse(e.message.orEmpty().contains("synthetic-secret"))
            assertEquals(before, server.requestCount)
        }
        assertNull(server.takeRequest(50, java.util.concurrent.TimeUnit.MILLISECONDS))
    }

    @Test
    fun browserLauncherValidatesHttpsUrlsStrictly() {
        assertTrue(BrowserLauncher.isAllowedHttpsUrl("https://accounts.google.com/o/oauth2/v2/auth?x=1"))
        assertTrue(
            BrowserLauncher.isAllowedHttpsUrl(
                "https://open-design.ai/cloud/cli/activate?deviceId=dev_1&userCode=AB12",
                OpenDesignDeviceAuthClient.ALLOWED_ACTIVATION_HOSTS,
            ),
        )
        assertTrue(
            BrowserLauncher.isAllowedHttpsUrl(
                "https://open-design.ai:443/cloud/cli/activate",
                OpenDesignDeviceAuthClient.ALLOWED_ACTIVATION_HOSTS,
            ),
        )
        assertTrue(
            BrowserLauncher.isAllowedHttpsUrl(
                "https://OPEN-DESIGN.AI/cloud/cli/activate",
                OpenDesignDeviceAuthClient.ALLOWED_ACTIVATION_HOSTS,
            ),
        )

        assertFalse(BrowserLauncher.isAllowedHttpsUrl(""))
        assertFalse(BrowserLauncher.isAllowedHttpsUrl("http://open-design.ai/cloud/cli/activate"))
        assertFalse(BrowserLauncher.isAllowedHttpsUrl("https://user:pass@open-design.ai/cloud/cli/activate"))
        assertFalse(BrowserLauncher.isAllowedHttpsUrl("https://@open-design.ai/cloud/cli/activate"))
        assertFalse(BrowserLauncher.isAllowedHttpsUrl("https://open-design.ai:8443/cloud/cli/activate"))
        assertFalse(
            BrowserLauncher.isAllowedHttpsUrl(
                "https://open-design.ai.evil.com/cloud/cli/activate",
                OpenDesignDeviceAuthClient.ALLOWED_ACTIVATION_HOSTS,
            ),
        )
        assertFalse(
            BrowserLauncher.isAllowedHttpsUrl(
                "https://sub.open-design.ai/cloud/cli/activate",
                OpenDesignDeviceAuthClient.ALLOWED_ACTIVATION_HOSTS,
            ),
        )
        assertFalse(BrowserLauncher.isAllowedHttpsUrl(" https://open-design.ai/cloud/cli/activate"))
        assertFalse(BrowserLauncher.isAllowedHttpsUrl("https://open-design.ai/a\nb"))
    }
}
