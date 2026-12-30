package com.opentokenusage.android

import android.graphics.Color
import com.opentokenusage.android.data.network.ProviderErrorKind
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.OpenDesignClient
import com.opentokenusage.android.data.network.clients.ProviderClientRegistry
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.domain.logic.CredentialInputParser
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderAuthMode
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.ui.theme.ProviderVisuals
import com.opentokenusage.android.util.usageStatusIconColor
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import androidx.compose.ui.graphics.Color as ComposeColor

class OpenDesignClientTest {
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

    private fun client() = OpenDesignClient(
        http = http,
        overrides = ProviderEndpointOverrides(mapOf("opendesign" to baseUrl)),
    )

    private fun account() = ConfiguredAccount("od1", ProviderId.OPENDESIGN.id)

    private fun ok(body: String) =
        MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(body)

    private fun workspaceJson(
        id: String = "ws_abc-123",
        name: String = "Personal",
        tier: String = "pro",
    ) = """
        {
          "workspaceId": "$id",
          "workspaceName": "$name",
          "personalMembershipTier": "$tier"
        }
    """.trimIndent()

    @Test
    fun providerMetadataRegistryAndMonochromeColorsMatchSpec() {
        val id = ProviderId.OPENDESIGN
        assertEquals("opendesign", id.id)
        assertEquals("OpenDesign", id.displayName)
        assertEquals(0xFF111827L, id.brandColorRgb)
        assertEquals(ProviderAuthMode.SESSION_OR_OAUTH, id.authMode)
        assertEquals("https://open-design.ai/cloud/dashboard", id.keyHelpUrl)
        assertTrue(id.localFileHintResId != 0)
        assertTrue(ProviderClientRegistry(http).clientFor("opendesign") is OpenDesignClient)

        assertEquals(R.drawable.ic_provider_opendesign, ProviderVisuals.iconRes("opendesign"))
        assertEquals(ComposeColor(0xFFF3F4F6), ProviderVisuals.iconTint("opendesign", isDark = true))
        assertEquals(ComposeColor(0xFF18181B), ProviderVisuals.iconTint("opendesign", isDark = false))
        assertNotEquals(ComposeColor(0xFF111827), ProviderVisuals.barColor("opendesign", isDark = true))

        assertEquals(Color.WHITE, usageStatusIconColor("opendesign", darkBackground = true))
        assertEquals(Color.BLACK, usageStatusIconColor("opendesign", darkBackground = false))
    }

    @Test
    fun credentialParserHandlesControlKeyCookieHeaderBareTokenAndJson() {
        val ctrl = CredentialInputParser.parse(ProviderId.OPENDESIGN, "vela_ctrl_secret123")
        assertEquals("vela_ctrl_secret123", ctrl.secret.apiKey)
        assertEquals("", ctrl.secret.sessionCookie)
        assertEquals(R.string.credential_note_opendesign_control_key, ctrl.detectedNoteResId)

        val cookieHeader = CredentialInputParser.parse(
            ProviderId.OPENDESIGN,
            "Cookie: __Secure-better-auth.session_token=tok1; other=val",
        )
        assertEquals("__Secure-better-auth.session_token=tok1; other=val", cookieHeader.secret.sessionCookie)
        assertEquals(R.string.credential_note_opendesign_session_cookie, cookieHeader.detectedNoteResId)

        val bare = CredentialInputParser.parse(ProviderId.OPENDESIGN, "raw_session_token_xyz")
        assertEquals("raw_session_token_xyz", bare.secret.sessionCookie)
        assertEquals(R.string.credential_note_opendesign_session_cookie, bare.detectedNoteResId)

        val jsonCtrl = CredentialInputParser.parse(
            ProviderId.OPENDESIGN,
            """{"controlKey":"vela_ctrl_from_json"}""",
        )
        assertEquals("vela_ctrl_from_json", jsonCtrl.secret.apiKey)
        assertEquals(R.string.credential_note_opendesign_control_key, jsonCtrl.detectedNoteResId)

        val jsonCookie = CredentialInputParser.parse(
            ProviderId.OPENDESIGN,
            """{"__Secure-better-auth.session_token":"tok_json"}""",
        )
        assertEquals("tok_json", jsonCookie.secret.sessionCookie)
        assertEquals(R.string.credential_note_opendesign_session_cookie, jsonCookie.detectedNoteResId)
    }

    @Test
    fun cookieModeFetchesOrderedWindowsAndOptionalWalletBalance() = runTest {
        server.enqueue(ok(workspaceJson(id = "ws_01", tier = "pro")))
        // Return 7d BEFORE 5h and use decimal strings to verify ordering independence & parsing.
        server.enqueue(
            ok(
                """
                {
                  "workspaceId": "ws_01",
                  "eligible": true,
                  "windows": [
                    {
                      "durationSeconds": 604800,
                      "usedCredits": "120.5",
                      "limitCredits": "500.0",
                      "resetsAt": "2027-01-05T00:00:00Z"
                    },
                    {
                      "durationSeconds": 18000,
                      "usedCredits": 25,
                      "limitCredits": 100,
                      "resetsAt": "2026-12-30T06:00:00Z"
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(ok("""{"balanceUsd": 14.25}"""))

        val result = client().probe(account(), AccountSecret(sessionCookie = "tok_bare"))

        assertEquals("Pro", result.plan)
        assertEquals(3, result.lines.size)

        val fiveHour = result.lines[0] as MetricLine.Progress
        assertEquals(1, fiveHour.primaryOrder)
        assertEquals("5h", fiveHour.period)
        assertEquals("overview", fiveHour.scope)
        assertEquals(18_000_000L, fiveHour.periodDurationMs)
        assertEquals(25.0, fiveHour.used, 0.001)
        assertEquals(100.0, fiveHour.limit, 0.001)
        assertEquals(MetricFormat.Percent, fiveHour.format)

        val weekly = result.lines[1] as MetricLine.Progress
        assertEquals(2, weekly.primaryOrder)
        assertEquals("weekly", weekly.period)
        assertEquals("overview", weekly.scope)
        assertEquals(604_800_000L, weekly.periodDurationMs)
        assertEquals(120.5, weekly.used, 0.001)
        assertEquals(500.0, weekly.limit, 0.001)

        val wallet = result.lines[2] as MetricLine.Text
        assertEquals("detail", wallet.scope)
        assertEquals("$14.25", wallet.value)

        val req1 = server.takeRequest()
        assertEquals("/api/v1/workspaces/current", req1.path)
        assertEquals("__Secure-better-auth.session_token=tok_bare", req1.getHeader("Cookie"))

        val req2 = server.takeRequest()
        assertEquals("/api/v1/workspaces/ws_01/billing/coding-plan-usage", req2.path)
        assertEquals("ws_01", req2.getHeader("X-Vela-Workspace-Id"))
        assertEquals("__Secure-better-auth.session_token=tok_bare", req2.getHeader("Cookie"))

        val req3 = server.takeRequest()
        assertEquals("/api/v1/workspaces/ws_01/wallet/balance", req3.path)
        assertEquals("ws_01", req3.getHeader("X-Vela-Workspace-Id"))
    }

    @Test
    fun controlKeyModeUsesPreflightAndSurvivesWalletFailure() = runTest {
        server.enqueue(ok(workspaceJson(id = "ws_ctrl", tier = "max")))
        server.enqueue(
            ok(
                """
                {
                  "codingPlan": {
                    "eligible": true,
                    "tier": "ultra",
                    "windows": [
                      {
                        "durationSeconds": 18000,
                        "usedCredits": 40,
                        "limitCredits": 200,
                        "resetsAt": "2026-12-30T08:00:00Z"
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))

        val result = client().probe(account(), AccountSecret(apiKey = "vela_ctrl_abc"))

        assertEquals("Ultra", result.plan)
        assertEquals(1, result.lines.size)
        val fiveHour = result.lines.single() as MetricLine.Progress
        assertEquals(40.0, fiveHour.used, 0.001)
        assertEquals(200.0, fiveHour.limit, 0.001)

        val req1 = server.takeRequest()
        assertEquals("Bearer vela_ctrl_abc", req1.getHeader("Authorization"))
        assertEquals("/api/v1/workspaces/current", req1.path)

        val req2 = server.takeRequest()
        assertEquals("Bearer vela_ctrl_abc", req2.getHeader("Authorization"))
        assertEquals("/api/v1/workspaces/ws_ctrl/billing/preflight", req2.path)
        assertEquals("ws_ctrl", req2.getHeader("X-Vela-Workspace-Id"))
    }

    @Test
    fun rejectsMismatchedWorkspaceIdDuplicateWindowsAndIneligible() = runTest {
        // Mismatched workspaceId in cookie mode
        server.enqueue(ok(workspaceJson(id = "ws_expected")))
        server.enqueue(ok("""{"workspaceId":"ws_other","eligible":true,"windows":[{"durationSeconds":18000,"usedCredits":1,"limitCredits":10}]}"""))
        try {
            client().probe(account(), AccountSecret(sessionCookie = "tok"))
            fail("Expected workspaceId mismatch error")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
        }

        // Duplicate 5h window rejected
        server.enqueue(ok(workspaceJson(id = "ws_dup")))
        server.enqueue(
            ok(
                """
                {
                  "workspaceId": "ws_dup",
                  "eligible": true,
                  "windows": [
                    {"durationSeconds": 18000, "usedCredits": 1, "limitCredits": 10},
                    {"durationSeconds": 18000, "usedCredits": 2, "limitCredits": 10}
                  ]
                }
                """.trimIndent(),
            ),
        )
        try {
            client().probe(account(), AccountSecret(sessionCookie = "tok"))
            fail("Expected duplicate window error")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
        }

        // Ineligible throws non-auth error
        server.enqueue(ok(workspaceJson(id = "ws_inelig")))
        server.enqueue(ok("""{"workspaceId":"ws_inelig","eligible":false,"windows":[]}"""))
        try {
            client().probe(account(), AccountSecret(sessionCookie = "tok"))
            fail("Expected unavailable error")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
        }

        // Empty windows throws unavailable
        server.enqueue(ok(workspaceJson(id = "ws_empty")))
        server.enqueue(ok("""{"workspaceId":"ws_empty","eligible":true,"windows":[]}"""))
        try {
            client().probe(account(), AccountSecret(sessionCookie = "tok"))
            fail("Expected unavailable error for empty windows")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
        }
    }

    @Test
    fun missingCredentialsAndHttpErrorsClassifyCorrectly() = runTest {
        try {
            client().probe(account(), AccountSecret())
            fail("Expected auth error for missing credentials")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(ProviderErrorKind.AUTH, e.errorKind)
        }

        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        try {
            client().probe(account(), AccountSecret(sessionCookie = "bad"))
            fail("Expected auth error for 401")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(401, e.statusCode)
        }

        server.enqueue(MockResponse().setResponseCode(403).setBody("{}"))
        try {
            client().probe(account(), AccountSecret(apiKey = "vela_ctrl_bad"))
            fail("Expected auth error for 403")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals(403, e.statusCode)
        }

        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "120").setBody("{}"))
        try {
            client().probe(account(), AccountSecret(sessionCookie = "tok"))
            fail("Expected rate limit error for 429")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertEquals(429, e.statusCode)
            assertEquals(ProviderErrorKind.RATE_LIMIT, e.errorKind)
            assertEquals(120_000L, e.retryAfterMs)
        }
    }
}
