package com.opentokenusage.android

import com.opentokenusage.android.data.auth.AntigravityOAuthCallbackServer
import com.opentokenusage.android.data.auth.AntigravityOAuthClient
import com.opentokenusage.android.data.network.ProviderErrorKind
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.JAPANESE_FALLBACK_TEMPLATES
import com.opentokenusage.android.data.network.clients.CustomBalanceClient
import com.opentokenusage.android.data.network.clients.OpenKodoClient
import com.opentokenusage.android.data.network.clients.OpenRouterClient
import com.opentokenusage.android.data.network.clients.ProviderClientRegistry
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.data.update.resolveApkDestination
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.CustomBalancePreset
import com.opentokenusage.android.domain.model.ProviderId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Issue #23 PART 2A: data-layer strings are resolved through [ProviderStrings]. Production
 * receives the Context-backed resolver from OpenTokenUsageApp, while direct client construction
 * in JVM tests keeps the legacy Japanese templates as the default fallback.
 */
class DataLayerLocalizationTest {
    private val dataKeyPrefixes = listOf(
        "http_", "client_", "auth_", "repo_", "update_",
        "format_", "account_option_", "settings_option_", "provider_hint_",
        "credential_note_", "backup_error_", "cred_sync_error_", "diagnosis_",
    )

    private class MarkerStrings : ProviderStrings {
        override fun get(resId: Int, vararg args: Any): String =
            if (args.isEmpty()) "EN#$resId" else "EN#$resId:" + args.joinToString("|")
    }

    private fun resolveResource(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("app/$relativePath"))
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath (cwd=${File("").absolutePath})")
    }

    private fun parseJapaneseStrings(): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(resolveResource("src/main/res/values-ja/strings.xml"))
        val nodes = doc.documentElement.getElementsByTagName("string")
        return (0 until nodes.length).associate { index ->
            val element = nodes.item(index) as Element
            element.getAttribute("name") to element.textContent
        }
    }

    private fun resourceNamesById(): Map<Int, String> =
        R.string::class.java.declaredFields.associate { field ->
            field.isAccessible = true
            field.getInt(null) to field.name
        }

    @Test
    fun japaneseFallbackTemplatesMatchJapaneseResourcesForEveryDataKey() {
        val japanese = parseJapaneseStrings()
        val namesById = resourceNamesById()
        val dataKeys = japanese.keys.filter { name -> dataKeyPrefixes.any { name.startsWith(it) } }.toSet()
        assertTrue("Expected a substantial data-layer string set, got ${dataKeys.size}", dataKeys.size > 200)

        val fallbackNames = JAPANESE_FALLBACK_TEMPLATES.keys.map { id ->
            namesById[id] ?: error("Fallback template id $id is not in R.string")
        }.toSet()
        assertEquals("Data-layer keys and fallback templates must stay in sync", dataKeys, fallbackNames)

        for ((id, template) in JAPANESE_FALLBACK_TEMPLATES) {
            val name = namesById.getValue(id)
            val expected = japanese.getValue(name)
            assertEquals("Fallback wording differs from values-ja for $name", expected, template)
            assertEquals(
                "Fallback resolver did not return values-ja wording for $name",
                expected,
                ProviderStrings.JAPANESE_FALLBACK.get(id),
            )
        }
    }

    @Test
    fun defaultFallbackFormatsLegacyJapaneseWordingVerbatim() {
        val fallback = ProviderStrings.JAPANESE_FALLBACK
        assertEquals(
            "OpenKodo の認証に失敗しました (HTTP 401)",
            fallback.get(R.string.client_error_auth_http_format, "OpenKodo", 401),
        )
        assertEquals(
            "通信エラー: timeout",
            fallback.get(R.string.http_error_network_format, "timeout"),
        )
        assertEquals(
            "+10% (あと3日)",
            fallback.get(R.string.client_value_percent_days_left_format, "10", "3"),
        )
        assertEquals(
            "Antigravity の利用枠を取得できません (HTTP 403/500)。 detail",
            fallback.get(R.string.client_error_antigravity_quota_http_format, "403/500", " detail"),
        )
        assertEquals(
            "$12.50 使用・残りあり",
            fallback.get(R.string.client_value_bonus_used_remaining_format, "$12.50"),
        )
        assertTrue(fallback.get(R.string.http_error_response_too_large).contains("上限"))
    }

    @Test
    fun injectedResolverDrivesClientErrorsAndLabels() = runTest {
        val marker = MarkerStrings()
        val server = MockWebServer()
        server.start()
        try {
            // Auth error path with format args.
            server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
            val authClient = OpenKodoClient(
                http = OkHttpClient(),
                overrides = ProviderEndpointOverrides(mapOf("openkodo" to server.url("/").toString().trimEnd('/'))),
                strings = marker,
            )
            try {
                authClient.probe(
                    ConfiguredAccount("k1", ProviderId.OPENKODO.id),
                    AccountSecret(apiKey = "sk-test"),
                )
                fail("Expected ProviderProbeException")
            } catch (e: ProviderProbeException) {
                assertEquals(marker.get(R.string.client_error_auth_http_format, "OpenKodo", 401), e.message)
                assertEquals(ProviderErrorKind.AUTH, e.errorKind)
            }

            // Label path on a successful response.
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody("""{"data":{"limit":100,"limit_remaining":40}}"""),
            )
            server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
            val routerClient = OpenRouterClient(
                http = OkHttpClient(),
                overrides = ProviderEndpointOverrides(mapOf("openrouter" to server.url("/").toString().trimEnd('/'))),
                strings = marker,
            )
            val result = routerClient.probe(
                ConfiguredAccount("o1", ProviderId.OPENROUTER.id),
                AccountSecret(apiKey = "sk-test"),
            )
            assertEquals(marker.get(R.string.client_label_openrouter_limit), result.lines.first().label)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun injectedResolverDrivesRegistryHttpSupportAndUpdaterMessages() = runTest {
        val marker = MarkerStrings()

        val registry = ProviderClientRegistry(OkHttpClient(), strings = marker)
        try {
            registry.clientFor("missing-provider")
            fail("Expected ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertEquals(marker.get(R.string.client_unsupported_provider_format, "missing-provider"), e.message)
        }

        val server = MockWebServer()
        server.start()
        val deadUrl = server.url("/dead").toString()
        server.shutdown()
        try {
            ProviderHttpSupport.get(OkHttpClient(), deadUrl, strings = marker)
            fail("Expected ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertTrue(e.message!!.startsWith(marker.get(R.string.http_error_network_format) + ":"))
            assertEquals(ProviderErrorKind.NETWORK, e.errorKind)
            assertFalse(e.isAuthError)
        }

        try {
            CustomBalanceClient.normalizeBaseUrl("", CustomBalancePreset.CUSTOM, marker)
            fail("Expected ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertEquals(marker.get(R.string.client_error_base_url_required), e.message)
        }

        val dir = File(System.getProperty("java.io.tmpdir"), "otu-localization-${System.nanoTime()}")
        try {
            resolveApkDestination(dir, "../evil", marker)
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals(marker.get(R.string.update_error_version_invalid), e.message)
        }
    }

    @Test
    fun injectedResolverDrivesAntigravityAuthMessagesAndCallbackHtml() {
        val marker = MarkerStrings()
        val oauthClient = AntigravityOAuthClient(
            http = OkHttpClient(),
            clientIdProvider = { "" },
            clientSecretProvider = { "" },
            strings = marker,
        )
        try {
            oauthClient.buildAuthorizationRequest()
            fail("Expected ProviderProbeException")
        } catch (e: ProviderProbeException) {
            assertEquals(marker.get(R.string.auth_error_google_oauth_config_missing_build), e.message)
        }

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val server = AntigravityOAuthCallbackServer(
            port = 0,
            expectedState = "expected-state",
            strings = marker,
        )
        try {
            assertTrue(server.start(scope))
            val request = Request.Builder()
                .url("http://127.0.0.1:${server.boundPort}/oauth-callback?code=abc&state=wrong")
                .build()
            val body = OkHttpClient().newCall(request).execute().use { it.body?.string().orEmpty() }
            assertTrue(body.contains("lang=\"${marker.get(R.string.auth_callback_html_lang)}\""))
            assertTrue(body.contains(marker.get(R.string.auth_callback_title_denied)))
            assertTrue(body.contains(marker.get(R.string.auth_callback_heading_denied)))
            assertTrue(body.contains(marker.get(R.string.auth_callback_message_denied)))
            assertTrue(body.contains(marker.get(R.string.auth_callback_button_back)))
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun probeExceptionErrorKindIsDerivedFromStableFlags() {
        assertEquals(ProviderErrorKind.AUTH, ProviderProbeException("x", isAuthError = true).errorKind)
        assertEquals(ProviderErrorKind.RATE_LIMIT, ProviderProbeException("x", statusCode = 429).errorKind)
        assertEquals(ProviderErrorKind.HTTP, ProviderProbeException("x", statusCode = 500).errorKind)
        assertEquals(ProviderErrorKind.OTHER, ProviderProbeException("x").errorKind)
        assertEquals(
            ProviderErrorKind.NETWORK,
            ProviderProbeException("x", errorKind = ProviderErrorKind.NETWORK).withUpdatedSecret(
                AccountSecret(accessToken = "a"),
            ).errorKind,
        )
    }
}
