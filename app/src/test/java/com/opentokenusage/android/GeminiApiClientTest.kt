package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.clients.GeminiApiClient
import com.opentokenusage.android.data.network.clients.ProviderClientRegistry
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.data.network.clients.buildSapisidHash
import com.opentokenusage.android.data.network.clients.extractSapisid
import com.opentokenusage.android.data.network.clients.formatGeminiCreditMoney
import com.opentokenusage.android.domain.logic.CredentialInputParser
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderAuthMode
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.ui.theme.ProviderVisuals
import kotlinx.coroutines.test.runTest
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

class GeminiApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var http: OkHttpClient
    private lateinit var baseUrl: String

    private val dummyCookie = "SAPISID=dummy; SID=abc"
    private val nowMs = 1_794_720_000_000L

    private val billingResponse =
        """[[["billingAccounts/0141E5-578ABD-AEA78B","請求先アカウント"]]]"""

    private val creditsResponse =
        """[[["Google Developer Program premium benefit - CREDIT_TYPE_MONTHLY","billingAccounts/0141E5-578ABD-AEA78B",["JPY","1583"],["JPY","602","758008000"],["JPY","980","241992000"],"credit-id-1",[1],["1795161600"],["1826766161","831552362"]]]]"""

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

    private fun ok(body: String) = MockResponse().setResponseCode(200).setBody(body)

    private fun client(override: String = baseUrl) = GeminiApiClient(
        http,
        ProviderEndpointOverrides(mapOf("gemini-api" to override)),
    )

    private fun account() = ConfiguredAccount("g1", ProviderId.GEMINI_API.id)

    private suspend fun expectProbeError(
        secret: AccountSecret = AccountSecret(sessionCookie = dummyCookie),
        target: GeminiApiClient = client(),
    ): ProviderProbeException {
        try {
            target.probe(account(), secret, nowMs)
            fail("Expected ProviderProbeException")
            throw AssertionError("unreachable")
        } catch (e: ProviderProbeException) {
            return e
        }
    }

    @Test
    fun providerMetadataParserRegistryAndIconMatchSpec() {
        val id = ProviderId.GEMINI_API
        assertEquals("gemini-api", id.id)
        assertEquals("Gemini API", id.displayName)
        assertEquals(0xFF4285F4L, id.brandColorRgb)
        assertEquals(ProviderAuthMode.API_KEY, id.authMode)
        assertEquals("https://aistudio.google.com/billing", id.keyHelpUrl)
        assertEquals(
            "AI Studio（aistudio.google.com）にログインしたブラウザの Cookie を貼り付けてください。取得手順: https://aistudio.google.com/billing を開く → 開発者ツールの Network で再読み込み → 「BatchGetCredits」リクエストの Request Headers にある cookie ヘッダーの値を全部コピー（Cookie: 接頭辞付きでも可）→ この欄に貼り付け。SAPISID が含まれている必要があります。ログイン期限が切れたら再取得・再設定が必要です。",
            id.localFileHint,
        )
        assertFalse(id.supportsCustomHost)
        assertEquals(ProviderId.GEMINI_API, ProviderId.fromId("gemini-api"))
        assertEquals(ProviderId.GEMINI_API, ProviderId.fromId("GEMINI-API"))

        val parsed = CredentialInputParser.parse(ProviderId.GEMINI_API, "Cookie: SAPISID=abc; SID=xyz")
        assertEquals("SAPISID=abc; SID=xyz", parsed.secret.sessionCookie)
        assertEquals("", parsed.secret.apiKey)
        assertEquals("", parsed.secret.accessToken)
        assertEquals("AI Studio の Cookie を認識しました", parsed.detectedNote)

        assertTrue(ProviderClientRegistry(http).clientFor("gemini-api") is GeminiApiClient)
        assertEquals(R.drawable.ic_provider_gemini, ProviderVisuals.iconRes("gemini-api"))
    }

    @Test
    fun sapisidExtractionAndHashFollowGoogleAlgorithm() {
        assertEquals("abc", extractSapisid("SAPISID=abc; SID=xyz"))
        assertEquals("abc", extractSapisid("Cookie: SAPISID=abc; SID=xyz"))
        assertEquals("abc", extractSapisid("cookie: SID=xyz; SAPISID = abc "))
        assertEquals("abc", extractSapisid("  Cookie:  SAPISID=abc; SID=xyz  "))

        assertNull(extractSapisid("SID=abc; HSID=def"))
        assertNull(extractSapisid("SAPISID1PHASH=abc; __Secure-3PAPISID=def; SID=xyz"))
        assertNull(extractSapisid("__Secure-3PAPISID=def"))
        assertNull(extractSapisid("SAPISID=; SID=xyz"))
        assertNull(extractSapisid("sapisid=abc"))
        assertNull(extractSapisid(""))

        assertEquals(
            "SAPISIDHASH 1794720000_c14a9939ca7a22773739bf37914b0d67cebe0472",
            buildSapisidHash("dummy", nowMs),
        )
    }

    @Test
    fun normalCaseSendsSapisidHashAndParsesBillingCredits() = runTest {
        server.enqueue(ok(billingResponse))
        server.enqueue(ok(creditsResponse))

        val result = client().probe(account(), AccountSecret(sessionCookie = dummyCookie), nowMs)

        val billingReq = server.takeRequest()
        assertEquals("POST", billingReq.method)
        assertEquals("/ListBillingAccounts", billingReq.path)
        assertEquals("[]", billingReq.body.readUtf8())
        assertTrue(billingReq.getHeader("Content-Type")!!.startsWith("application/json+protobuf"))
        assertEquals("AIzaSyDdP816MREB3SkjZO04QXbjsigfcI0GWOs", billingReq.getHeader("X-Goog-Api-Key"))
        assertEquals("0", billingReq.getHeader("X-Goog-AuthUser"))
        assertEquals("grpc-web-javascript/0.1", billingReq.getHeader("X-User-Agent"))
        assertEquals("SAPISID=dummy; SID=abc", billingReq.getHeader("Cookie"))
        assertEquals(
            "SAPISIDHASH 1794720000_c14a9939ca7a22773739bf37914b0d67cebe0472",
            billingReq.getHeader("Authorization"),
        )

        val creditsReq = server.takeRequest()
        assertEquals("POST", creditsReq.method)
        assertEquals("/BatchGetCredits", creditsReq.path)
        assertEquals("""["billingAccounts/0141E5-578ABD-AEA78B"]""", creditsReq.body.readUtf8())
        assertTrue(creditsReq.getHeader("Content-Type")!!.startsWith("application/json+protobuf"))
        assertEquals("AIzaSyDdP816MREB3SkjZO04QXbjsigfcI0GWOs", creditsReq.getHeader("X-Goog-Api-Key"))
        assertEquals("0", creditsReq.getHeader("X-Goog-AuthUser"))
        assertEquals("grpc-web-javascript/0.1", creditsReq.getHeader("X-User-Agent"))
        assertEquals("SAPISID=dummy; SID=abc", creditsReq.getHeader("Cookie"))
        assertEquals(billingReq.getHeader("Authorization"), creditsReq.getHeader("Authorization"))
        assertEquals(2, server.requestCount)

        assertEquals("AI Studio", result.plan)

        val overview = result.lines.filter { it.scope == "overview" }
        assertEquals(1, overview.size)
        val overviewText = overview.single() as MetricLine.Text
        assertEquals("残高", overviewText.label)
        assertEquals("\uFFE5980.24", overviewText.value)
        assertEquals("AI Studio 利用可能クレジット", overviewText.subtitle)
        assertEquals("overview", overviewText.scope)

        val details = result.lines.filter { it.scope == "detail" }
        assertEquals(1, details.size)
        val detailText = details.single() as MetricLine.Text
        assertEquals("Google Developer Program premium benefit - CREDIT_TYPE_MONTHLY", detailText.label)
        assertEquals("\uFFE5980.24", detailText.value)
        assertEquals("detail", detailText.scope)
    }

    @Test
    fun cookiePrefixInSecretIsStrippedAndOverrideTrailingSlashStillWorks() = runTest {
        server.enqueue(ok(billingResponse))
        server.enqueue(ok(creditsResponse))

        val result = client(override = "$baseUrl/").probe(
            account(),
            AccountSecret(sessionCookie = "Cookie: SAPISID=dummy; SID=abc"),
            nowMs,
        )

        val firstReq = server.takeRequest()
        assertEquals("/ListBillingAccounts", firstReq.path)
        assertEquals("SAPISID=dummy; SID=abc", firstReq.getHeader("Cookie"))
        assertEquals(
            "SAPISIDHASH 1794720000_c14a9939ca7a22773739bf37914b0d67cebe0472",
            firstReq.getHeader("Authorization"),
        )
        val secondReq = server.takeRequest()
        assertEquals("/BatchGetCredits", secondReq.path)
        assertEquals("SAPISID=dummy; SID=abc", secondReq.getHeader("Cookie"))
        assertEquals("AI Studio", result.plan)
    }

    @Test
    fun sumsMultipleCreditsAndFormatsValues() = runTest {
        server.enqueue(ok(billingResponse))
        server.enqueue(
            ok(
                """[[["Google Developer Program premium benefit - CREDIT_TYPE_MONTHLY","billingAccounts/0141E5-578ABD-AEA78B",["JPY","1583"],["JPY","602","758008000"],["JPY","980","241992000"],"credit-id-1",[1]],["Extra credit","billingAccounts/0141E5-578ABD-AEA78B",["JPY","100"],["JPY","80"],["JPY","20"]]]]""",
            ),
        )

        val result = client().probe(account(), AccountSecret(sessionCookie = dummyCookie), nowMs)

        val overview = result.lines.filter { it.scope == "overview" }.single() as MetricLine.Text
        assertEquals("残高", overview.label)
        assertEquals("\uFFE51000.24", overview.value)
        assertEquals("AI Studio 利用可能クレジット", overview.subtitle)

        val details = result.lines.filterIsInstance<MetricLine.Text>().filter { it.scope == "detail" }
        assertEquals(listOf("Google Developer Program premium benefit - CREDIT_TYPE_MONTHLY", "Extra credit"), details.map { it.label })
        assertEquals(listOf("\uFFE5980.24", "\uFFE520.00"), details.map { it.value })

        assertEquals("\uFFE5980.24", formatGeminiCreditMoney("JPY", 980.241992))
        assertEquals("\uFFE50.00", formatGeminiCreditMoney("jpy", 0.0))
        assertEquals("\$12.34", formatGeminiCreditMoney("USD", 12.34))
        assertEquals("EUR 12.35", formatGeminiCreditMoney("EUR", 12.346))
    }

    @Test
    fun formatsUsdAndMixedCurrenciesPerCurrencyOverview() = runTest {
        server.enqueue(ok(billingResponse))
        server.enqueue(
            ok(
                """[[["Google Developer Program premium benefit - CREDIT_TYPE_MONTHLY","billingAccounts/0141E5-578ABD-AEA78B",["JPY","1583"],["JPY","602","758008000"],["JPY","980","241992000"],"credit-id-1",[1]],["USD credit","billingAccounts/0141E5-578ABD-AEA78B",["USD","20"],["USD","0"],["USD","12","340000000"]]]]""",
            ),
        )

        val result = client().probe(account(), AccountSecret(sessionCookie = dummyCookie), nowMs)

        val overviews = result.lines.filterIsInstance<MetricLine.Text>().filter { it.scope == "overview" }
        assertEquals(listOf("残高 (JPY)", "残高 (USD)"), overviews.map { it.label })
        assertEquals(listOf("\uFFE5980.24", "\$12.34"), overviews.map { it.value })
        assertTrue(overviews.all { it.subtitle == "AI Studio 利用可能クレジット" })

        val details = result.lines.filterIsInstance<MetricLine.Text>().filter { it.scope == "detail" }
        assertEquals(listOf("\uFFE5980.24", "\$12.34"), details.map { it.value })
    }

    @Test
    fun singleUsdCreditUsesPlainBalanceLabel() = runTest {
        server.enqueue(ok(billingResponse))
        server.enqueue(
            ok("""[[["USD credit","billingAccounts/0141E5-578ABD-AEA78B",["USD","20"],["USD","0"],["USD","12","340000000"]]]]"""),
        )

        val result = client().probe(account(), AccountSecret(sessionCookie = dummyCookie), nowMs)

        val overview = result.lines.filter { it.scope == "overview" }.single() as MetricLine.Text
        assertEquals("残高", overview.label)
        assertEquals("\$12.34", overview.value)
        val detail = result.lines.filter { it.scope == "detail" }.single() as MetricLine.Text
        assertEquals("USD credit", detail.label)
        assertEquals("\$12.34", detail.value)
    }

    @Test
    fun zeroCreditsShowsZeroYenWithoutCrashing() = runTest {
        server.enqueue(ok(billingResponse))
        server.enqueue(ok("[[]]"))

        val result = client().probe(account(), AccountSecret(sessionCookie = dummyCookie), nowMs)

        assertEquals("AI Studio", result.plan)
        val overview = result.lines.single() as MetricLine.Text
        assertEquals("残高", overview.label)
        assertEquals("\uFFE50.00", overview.value)
        assertEquals("AI Studio 利用可能クレジット", overview.subtitle)
        assertEquals("overview", overview.scope)
        assertTrue(result.lines.none { it.scope == "detail" })
    }

    @Test
    fun acceptsNumericJsonNumbersAndMissingNanos() = runTest {
        server.enqueue(ok(billingResponse))
        server.enqueue(
            ok(
                """[[["Numeric credit","billingAccounts/x",["JPY",0,0],["JPY",0,0],["JPY",3,500000000]],["No nanos","billingAccounts/x",["JPY",0],["JPY",0],["JPY","4"]]]]""",
            ),
        )

        val result = client().probe(account(), AccountSecret(sessionCookie = dummyCookie), nowMs)

        val overview = result.lines.filter { it.scope == "overview" }.single() as MetricLine.Text
        assertEquals("\uFFE57.50", overview.value)
        val details = result.lines.filter { it.scope == "detail" }
        assertEquals(listOf("Numeric credit", "No nanos"), details.map { it.label })
        assertEquals(listOf("\uFFE53.50", "\uFFE54.00"), details.map { (it as MetricLine.Text).value })
    }

    @Test
    fun malformedCreditRecordsAreSkippedWithoutFailing() = runTest {
        server.enqueue(ok(billingResponse))
        server.enqueue(
            ok(
                """[[["Valid credit","billingAccounts/x",["JPY","0"],["JPY","0"],["JPY","5"]],["Missing money","billingAccounts/x",["JPY","0"],["JPY","0"]],["String money","billingAccounts/x",["JPY","0"],["JPY","0"],"oops"],["Bad units","billingAccounts/x",["JPY","0"],["JPY","0"],["JPY","abc"]],["Blank currency","billingAccounts/x",["JPY","0"],["JPY","0"],["","5"]],["Numeric currency","billingAccounts/x",["JPY","0"],["JPY","0"],[123,"5"]],["Negative money","billingAccounts/x",["JPY","0"],["JPY","0"],["JPY","-5"]],"not-a-record"]]""",
            ),
        )

        val result = client().probe(account(), AccountSecret(sessionCookie = dummyCookie), nowMs)

        val overview = result.lines.filter { it.scope == "overview" }.single() as MetricLine.Text
        assertEquals("\uFFE55.00", overview.value)
        val details = result.lines.filter { it.scope == "detail" }
        assertEquals(1, details.size)
        val detail = details.single() as MetricLine.Text
        assertEquals("Valid credit", detail.label)
        assertEquals("\uFFE55.00", detail.value)
    }

    @Test
    fun missingCookieOrSapisidThrowsAuthErrorWithoutRequests() = runTest {
        val missing = expectProbeError(secret = AccountSecret())
        assertTrue(missing.isAuthError)
        assertEquals("Gemini API（AI Studio）の Cookie が未設定です", missing.message)

        val blank = expectProbeError(secret = AccountSecret(sessionCookie = "   "))
        assertTrue(blank.isAuthError)
        assertEquals("Gemini API（AI Studio）の Cookie が未設定です", blank.message)

        for (badCookie in listOf(
            "SID=abc; HSID=def",
            "SAPISID1PHASH=abc; SID=xyz",
            "__Secure-3PAPISID=def",
            "SAPISID=; SID=xyz",
        )) {
            val err = expectProbeError(secret = AccountSecret(sessionCookie = badCookie))
            assertTrue("$badCookie should be an auth error", err.isAuthError)
            assertEquals(
                "Cookie に SAPISID が含まれていません。AI Studio の cookie ヘッダーをそのまま貼り付けてください",
                err.message,
            )
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun httpErrorsMapToAuthRateLimitAndGenericErrors() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        var err = expectProbeError()
        assertTrue(err.isAuthError)
        assertEquals(401, err.statusCode)
        assertEquals(
            "Gemini API（AI Studio）の Cookie が期限切れ、または無効です (HTTP 401)。AI Studio にログインし直して Cookie を再設定してください",
            err.message,
        )

        server.enqueue(MockResponse().setResponseCode(403))
        err = expectProbeError()
        assertTrue(err.isAuthError)
        assertEquals(403, err.statusCode)
        assertEquals(
            "Gemini API（AI Studio）の Cookie が期限切れ、または無効です (HTTP 403)。AI Studio にログインし直して Cookie を再設定してください",
            err.message,
        )

        server.enqueue(MockResponse().setResponseCode(400).setBody("Request unsafe for this account"))
        err = expectProbeError()
        assertTrue(err.isAuthError)
        assertEquals(400, err.statusCode)
        assertEquals(
            "Gemini API（AI Studio）の Cookie が期限切れ、または無効です (HTTP 400)。AI Studio にログインし直して Cookie を再設定してください",
            err.message,
        )

        server.enqueue(MockResponse().setResponseCode(400).setBody("bad request"))
        err = expectProbeError()
        assertFalse(err.isAuthError)
        assertEquals(400, err.statusCode)
        assertEquals("Gemini API（AI Studio）の取得に失敗 (HTTP 400)", err.message)

        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "120"))
        err = expectProbeError()
        assertFalse(err.isAuthError)
        assertEquals(429, err.statusCode)
        assertTrue(err.retryAfterMs != null && err.retryAfterMs!! >= 115_000L)
        assertTrue(err.message.contains("Gemini API（AI Studio）"))
        assertTrue(err.message.contains("レート制限"))

        server.enqueue(MockResponse().setResponseCode(500))
        err = expectProbeError()
        assertFalse(err.isAuthError)
        assertEquals(500, err.statusCode)
        assertEquals("Gemini API（AI Studio）の取得に失敗 (HTTP 500)", err.message)

        assertEquals(6, server.requestCount)
    }

    @Test
    fun htmlOrNonJsonSuccessBodyIsTreatedAsExpiredCookieAuthError() = runTest {
        server.enqueue(ok("<!DOCTYPE html><html><body>Sign in - Google Accounts</body></html>"))
        var err = expectProbeError()
        assertTrue(err.isAuthError)
        assertTrue(err.message.contains("Cookie が期限切れ"))
        assertNull(err.statusCode)

        server.enqueue(ok("not json"))
        err = expectProbeError()
        assertTrue(err.isAuthError)
        assertTrue(err.message.contains("Cookie が期限切れ"))

        server.enqueue(ok(billingResponse))
        server.enqueue(ok("<html><body>Sign in</body></html>"))
        err = expectProbeError()
        assertTrue(err.isAuthError)
        assertTrue(err.message.contains("Cookie が期限切れ"))
        assertEquals(4, server.requestCount)
    }

    @Test
    fun missingBillingAccountAndMalformedCreditsShapeAreNonAuthErrors() = runTest {
        server.enqueue(ok("[[]]"))
        var err = expectProbeError()
        assertFalse(err.isAuthError)
        assertEquals("AI Studio の請求先アカウントが見つかりません", err.message)

        server.enqueue(ok("""[[[""]]]"""))
        err = expectProbeError()
        assertFalse(err.isAuthError)
        assertEquals("AI Studio の請求先アカウントが見つかりません", err.message)

        server.enqueue(ok(billingResponse))
        server.enqueue(ok("""{"unexpected":true}"""))
        err = expectProbeError()
        assertFalse(err.isAuthError)
        assertEquals("Gemini API（AI Studio）のレスポンス解析に失敗", err.message)

        server.enqueue(ok(billingResponse))
        server.enqueue(ok("[]"))
        err = expectProbeError()
        assertFalse(err.isAuthError)
        assertEquals("Gemini API（AI Studio）のレスポンス解析に失敗", err.message)

        assertEquals(6, server.requestCount)
    }
}
