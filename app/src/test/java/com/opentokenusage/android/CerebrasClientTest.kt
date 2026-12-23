package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.CerebrasClient
import com.opentokenusage.android.data.network.clients.ProviderClientRegistry
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderAuthMode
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

class CerebrasClientTest {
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

    private fun client() = CerebrasClient(
        http,
        ProviderEndpointOverrides(mapOf("cerebras" to baseUrl)),
    )

    private fun account() = ConfiguredAccount("cb1", ProviderId.CEREBRAS.id)

    private fun ok(body: String, contentType: String = "application/json") =
        MockResponse().setResponseCode(200).addHeader("Content-Type", contentType).setBody(body)

    private fun orgsJson(
        activeId: String = "org_active123",
        inactiveId: String = "org_inactive000",
    ) = """
        {
          "data": {
            "ListMyOrganizations": [
              { "id": "$inactiveId", "name": "Old", "organizationType": "TEAM_WITH_BILLING", "state": "SUSPENDED" },
              { "id": "$activeId", "name": "Main", "organizationType": "TEAM_WITH_BILLING", "state": "ACTIVE" }
            ]
          }
        }
    """.trimIndent()

    private fun platformHtml(chunkPaths: List<String>) =
        "<html><head>" +
            chunkPaths.joinToString("") { """<script src="$it"></script>""" } +
            "</head><body></body></html>"

    private fun billingChunkJs(hash: String = BILLING_HASH_1) =
        """var ref = (0,a.createServerReference)("$hash",a.callServer,void 0,a.findSourceMapURL,"getCustomerBillingId");"""

    private fun balanceChunkJs(hash: String = BALANCE_HASH_1) =
        """var ref = createServerReference("$hash",a.callServer,void 0,a.findSourceMapURL,"getCreditBalanceSummary");"""

    private fun rscCustomer(cusId: String = "cus_testCust99") =
        "0:{\"a\":\"\$@1\",\"q\":\"\",\"i\":false,\"b\":\"build1\"}\n1:\"$cusId\"\n"

    private fun rscBalance(available: Long, ledger: Long = available) =
        "0:{\"a\":\"\$@1\",\"q\":\"\",\"i\":false,\"b\":\"build1\"}\n1:{\"ok\":true,\"data\":{\"available\":$available,\"ledger\":$ledger},\"error\":null}\n"

    @Test
    fun providerMetadataAndRegistryMatchSpec() {
        val id = ProviderId.CEREBRAS
        assertEquals("cerebras", id.id)
        assertEquals("Cerebras", id.displayName)
        assertEquals(0xFFF15A24L, id.brandColorRgb)
        assertEquals(ProviderAuthMode.SESSION_OR_OAUTH, id.authMode)
        assertEquals("https://cloud.cerebras.ai", id.keyHelpUrl)
        assertTrue(id.localFileHintResId != 0)
        assertTrue(ProviderClientRegistry(http).clientFor("cerebras") is CerebrasClient)
    }

    @Test
    fun fetchesBalanceWithDynamicHashDiscoveryAndLedgerDiff() = runTest {
        server.enqueue(ok(orgsJson()))
        server.enqueue(
            ok(
                platformHtml(
                    listOf(
                        "/_next/static/chunks/billing.js",
                        "$baseUrl/_next/static/chunks/balance.js",
                        "https://evil.example/_next/static/chunks/ignored.js",
                    ),
                ),
                contentType = "text/html",
            ),
        )
        server.enqueue(ok(billingChunkJs(), contentType = "application/javascript"))
        server.enqueue(ok(balanceChunkJs(), contentType = "application/javascript"))
        server.enqueue(ok(rscCustomer("cus_abc123"), contentType = "text/x-component"))
        server.enqueue(ok(rscBalance(available = 1234L, ledger = 1500L), contentType = "text/x-component"))

        val fullCookie = "authjs.session-token=sess_tok; cf_clearance=cf_tok"
        val result = client().probe(account(), AccountSecret(sessionCookie = fullCookie))

        val texts = result.lines.filterIsInstance<MetricLine.Text>()
        assertEquals(2, texts.size)
        assertEquals("残高", texts[0].label)
        assertEquals("$12.34", texts[0].value)
        assertEquals("overview", texts[0].scope)
        assertEquals("台帳残高", texts[1].label)
        assertEquals("$15.00", texts[1].value)
        assertEquals("detail", texts[1].scope)

        val req1 = server.takeRequest()
        assertEquals("POST", req1.method)
        assertEquals("/api/graphql", req1.path)
        assertEquals(fullCookie, req1.getHeader("Cookie"))
        assertEquals(baseUrl, req1.getHeader("Origin"))

        val req2 = server.takeRequest()
        assertEquals("GET", req2.method)
        assertEquals("/platform/org_active123", req2.path)

        val req3 = server.takeRequest()
        assertEquals("/_next/static/chunks/billing.js", req3.path)

        val req4 = server.takeRequest()
        assertEquals("/_next/static/chunks/balance.js", req4.path)

        val req5 = server.takeRequest()
        assertEquals("POST", req5.method)
        assertEquals("/platform/org_active123", req5.path)
        assertEquals(BILLING_HASH_1, req5.getHeader("Next-Action"))
        assertEquals("text/x-component", req5.getHeader("Accept"))
        assertTrue(req5.getHeader("Content-Type")!!.startsWith("text/plain"))
        assertEquals("""["org_active123"]""", req5.body.readUtf8())

        val req6 = server.takeRequest()
        assertEquals("POST", req6.method)
        assertEquals("/platform/org_active123", req6.path)
        assertEquals(BALANCE_HASH_1, req6.getHeader("Next-Action"))
        assertEquals("""["cus_abc123"]""", req6.body.readUtf8())
        assertEquals(6, server.requestCount)
    }

    @Test
    fun omitsLedgerDetailLineWhenEqualToAvailableAndNormalizesRawToken() = runTest {
        server.enqueue(ok(orgsJson()))
        server.enqueue(ok(platformHtml(listOf("/_next/static/chunks/both.js")), contentType = "text/html"))
        server.enqueue(ok(billingChunkJs() + "\n" + balanceChunkJs(), contentType = "application/javascript"))
        server.enqueue(ok(rscCustomer("cus_raw99"), contentType = "text/x-component"))
        server.enqueue(ok(rscBalance(available = 500L, ledger = 500L), contentType = "text/x-component"))

        val result = client().probe(account(), AccountSecret(sessionCookie = "raw_jwt_without_equals"))

        val texts = result.lines.filterIsInstance<MetricLine.Text>()
        assertEquals(1, texts.size)
        assertEquals("残高", texts[0].label)
        assertEquals("$5.00", texts[0].value)

        val req1 = server.takeRequest()
        assertEquals("authjs.session-token=raw_jwt_without_equals", req1.getHeader("Cookie"))
    }

    @Test
    fun reusesCacheAndRetriesOnceOnStaleActionHash() = runTest {
        val c = client()
        val secret = AccountSecret(sessionCookie = "authjs.session-token=secret_cookie_val")

        // First probe populates cache
        server.enqueue(ok(orgsJson()))
        server.enqueue(ok(platformHtml(listOf("/_next/static/chunks/v1.js")), contentType = "text/html"))
        server.enqueue(ok(billingChunkJs(BILLING_HASH_1) + "\n" + balanceChunkJs(BALANCE_HASH_1), contentType = "application/javascript"))
        server.enqueue(ok(rscCustomer("cus_v1"), contentType = "text/x-component"))
        server.enqueue(ok(rscBalance(available = 1000L), contentType = "text/x-component"))

        val r1 = c.probe(account(), secret)
        assertEquals("$10.00", (r1.lines.single() as MetricLine.Text).value)
        assertEquals(5, server.requestCount)

        // Second probe hits cache: only GraphQL + balance action
        server.enqueue(ok(orgsJson()))
        server.enqueue(ok(rscBalance(available = 900L), contentType = "text/x-component"))

        val r2 = c.probe(account(), secret)
        assertEquals("$9.00", (r2.lines.single() as MetricLine.Text).value)
        assertEquals(7, server.requestCount)

        // Third probe gets stale hash 404 -> invalidates cache and retries once with fresh hashes
        server.enqueue(ok(orgsJson()))
        server.enqueue(MockResponse().setResponseCode(404).setBody("Server action not found"))
        server.enqueue(ok(platformHtml(listOf("/_next/static/chunks/v2.js")), contentType = "text/html"))
        server.enqueue(ok(billingChunkJs(BILLING_HASH_2) + "\n" + balanceChunkJs(BALANCE_HASH_2), contentType = "application/javascript"))
        server.enqueue(ok(rscCustomer("cus_v2"), contentType = "text/x-component"))
        server.enqueue(ok(rscBalance(available = 750L), contentType = "text/x-component"))

        val r3 = c.probe(account(), secret)
        assertEquals("$7.50", (r3.lines.single() as MetricLine.Text).value)
        assertEquals(13, server.requestCount)
    }

    @Test
    fun throwsAuthErrorWhenCookieMissing() = runTest {
        try {
            client().probe(account(), AccountSecret())
            fail("Expected ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertEquals("Cerebras の Session Cookie が未設定です", e.message)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun throwsAuthErrorOn401AndNonCloudflare403WithoutLeakingSecrets() = runTest {
        val secretValue = "super_secret_cookie_token_12345"
        for (status in listOf(401, 403)) {
            server.enqueue(MockResponse().setResponseCode(status).setBody("denied"))
            try {
                client().probe(account(), AccountSecret(sessionCookie = "authjs.session-token=$secretValue"))
                fail("Expected ProviderProbeException for HTTP $status")
            } catch (e: ProviderProbeException) {
                assertTrue(e.isAuthError)
                assertEquals(status, e.statusCode)
                assertFalse(e.message.contains(secretValue))
            }
        }
    }

    @Test
    fun classifiesCloudflareChallengeAsNonAuthError() = runTest {
        val secretValue = "cf_secret_token_987"
        // Via cf-mitigated header
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .addHeader("cf-mitigated", "challenge")
                .setBody("<html>blocked</html>"),
        )
        try {
            client().probe(account(), AccountSecret(sessionCookie = "authjs.session-token=$secretValue"))
            fail("Expected Cloudflare ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertEquals(403, e.statusCode)
            assertTrue(e.message.contains("Cloudflare"))
            assertFalse(e.message.contains(secretValue))
        }

        // Via 403 HTML "Just a moment"
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("<!doctype html><html><title>Just a moment...</title></html>"),
        )
        try {
            client().probe(account(), AccountSecret(sessionCookie = "authjs.session-token=$secretValue"))
            fail("Expected Cloudflare ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertTrue(e.message.contains("Cloudflare"))
        }

        // Via 503 HTML challenge-platform
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setBody("<html><script src='/cdn-cgi/challenge-platform/main.js'></script></html>"),
        )
        try {
            client().probe(account(), AccountSecret(sessionCookie = "authjs.session-token=$secretValue"))
            fail("Expected Cloudflare ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertEquals(503, e.statusCode)
            assertTrue(e.message.contains("Cloudflare"))
        }
    }

    @Test
    fun treatsHtmlLoginRedirectAndGraphqlAuthErrorsAsAuthExpired() = runTest {
        server.enqueue(ok("<!doctype html><html><body>Sign in</body></html>", contentType = "text/html"))
        try {
            client().probe(account(), AccountSecret(sessionCookie = "authjs.session-token=expired"))
            fail("Expected auth error for HTML login redirect")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
        }

        server.enqueue(ok("""{"errors":[{"message":"Unauthenticated access"}],"data":null}"""))
        try {
            client().probe(account(), AccountSecret(sessionCookie = "authjs.session-token=expired"))
            fail("Expected auth error for GraphQL Unauthenticated")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
        }
    }

    @Test
    fun doesNotRetryOnActionUnauthenticatedOrCloudflareOr429WhenCached() = runTest {
        val c = client()
        val secret = AccountSecret(sessionCookie = "authjs.session-token=tok_leak_check")

        // Seed cache
        server.enqueue(ok(orgsJson()))
        server.enqueue(ok(platformHtml(listOf("/_next/static/chunks/v1.js")), contentType = "text/html"))
        server.enqueue(ok(billingChunkJs() + "\n" + balanceChunkJs(), contentType = "application/javascript"))
        server.enqueue(ok(rscCustomer("cus_secretCust42"), contentType = "text/x-component"))
        server.enqueue(ok(rscBalance(available = 100L), contentType = "text/x-component"))
        c.probe(account(), secret)
        assertEquals(5, server.requestCount)

        // Unauthenticated from cached action -> isAuthError = true, NO retry (only 2 requests: graphql + action)
        server.enqueue(ok(orgsJson()))
        server.enqueue(ok("1:{\"ok\":false,\"data\":null,\"error\":\"Unauthenticated\"}\n", contentType = "text/x-component"))
        try {
            c.probe(account(), secret)
            fail("Expected auth error")
        } catch (e: ProviderProbeException) {
            assertTrue(e.isAuthError)
            assertFalse(e.message.contains("tok_leak_check"))
            assertFalse(e.message.contains("cus_secretCust42"))
            assertFalse(e.message.contains("org_active123"))
        }
        assertEquals(7, server.requestCount)

        // 429 from cached action -> isAuthError = false, Retry-After parsed, NO retry
        server.enqueue(ok(orgsJson()))
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "120"))
        try {
            c.probe(account(), secret)
            fail("Expected 429 error")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertEquals(429, e.statusCode)
            assertEquals(120_000L, e.retryAfterMs)
        }
        assertEquals(9, server.requestCount)

        // Cloudflare challenge from cached action -> isAuthError = false, NO retry
        server.enqueue(ok(orgsJson()))
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("<!doctype html><html>Just a moment</html>"),
        )
        try {
            c.probe(account(), secret)
            fail("Expected Cloudflare error")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertTrue(e.message.contains("Cloudflare"))
        }
        assertEquals(11, server.requestCount)
    }

    @Test
    fun reportsMissingActionHashesAndParseFailureWithoutLeakingIdentifiers() = runTest {
        server.enqueue(ok(orgsJson("org_hiddenId99")))
        server.enqueue(ok(platformHtml(listOf("/_next/static/chunks/empty.js")), contentType = "text/html"))
        server.enqueue(ok("console.log('nothing here')", contentType = "application/javascript"))
        try {
            client().probe(account(), AccountSecret(sessionCookie = "authjs.session-token=secret_abc"))
            fail("Expected missing action hash error")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertEquals("Cerebras の課金アクションを検出できませんでした（画面構成が変更された可能性があります）", e.message)
            assertFalse(e.message.contains("org_hiddenId99"))
            assertFalse(e.message.contains("secret_abc"))
        }

        server.enqueue(ok(orgsJson("org_hiddenId99")))
        server.enqueue(ok(platformHtml(listOf("/_next/static/chunks/v1.js")), contentType = "text/html"))
        server.enqueue(ok(billingChunkJs() + "\n" + balanceChunkJs(), contentType = "application/javascript"))
        server.enqueue(ok(rscCustomer("cus_hiddenCust"), contentType = "text/x-component"))
        server.enqueue(ok("not-valid-rsc", contentType = "text/x-component"))
        try {
            client().probe(account(), AccountSecret(sessionCookie = "authjs.session-token=secret_abc"))
            fail("Expected parse failure")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertEquals("Cerebras のレスポンス解析に失敗", e.message)
            assertFalse(e.message.contains("cus_hiddenCust"))
            assertFalse(e.message.contains("secret_abc"))
        }
    }

    private companion object {
        const val BILLING_HASH_1 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val BALANCE_HASH_1 = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        const val BILLING_HASH_2 = "cccccccccccccccccccccccccccccccccccccccccc"
        const val BALANCE_HASH_2 = "dddddddddddddddddddddddddddddddddddddddddd"
    }
}
