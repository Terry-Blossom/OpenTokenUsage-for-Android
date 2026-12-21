package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.clients.OllamaClient
import com.opentokenusage.android.data.network.clients.ProviderEndpointOverrides
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.ProviderId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class OllamaClientTest {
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

    @Test
    fun parsesVersionInstalledModelsAndLoadedModelsWithoutCredentials() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"version":"0.13.0"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"models":[{"name":"llama3.2:latest","size":2000000000},{"name":"qwen2.5:14b","size":9000000000}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"models":[{"name":"qwen2.5:14b"}]}""",
            ),
        )

        val client = OllamaClient(http, ProviderEndpointOverrides())
        val res = client.probe(
            ConfiguredAccount("ol1", ProviderId.OLLAMA.id, customHost = baseUrl),
            AccountSecret(),
        )

        assertEquals("/api/version", server.takeRequest().path)
        assertEquals("/api/tags", server.takeRequest().path)
        assertEquals("/api/ps", server.takeRequest().path)

        assertEquals("v0.13.0", res.plan)
        assertEquals(2, res.lines.size)
        assertEquals("2 · 11.0 GB", (res.lines[0] as MetricLine.Text).value)
        assertEquals("qwen2.5:14b", (res.lines[1] as MetricLine.Text).value)
    }

    @Test
    fun showsDashWhenNoModelsLoadedAndToleratesMissingPs() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"version":"0.13.1"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"models":[]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"models":[]}"""))

        val client = OllamaClient(http, ProviderEndpointOverrides())
        val emptyLoaded = client.probe(
            ConfiguredAccount("ol2", ProviderId.OLLAMA.id, customHost = baseUrl),
            AccountSecret(),
        )
        assertEquals("0 · 0.0 GB", (emptyLoaded.lines[0] as MetricLine.Text).value)
        assertEquals("—", (emptyLoaded.lines[1] as MetricLine.Text).value)

        // /api/ps failure tolerated while /api/tags succeeds
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"version":"0.13.1"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"models":[{"name":"phi4","size":4500000000}]}"""))
        server.enqueue(MockResponse().setResponseCode(500))
        val tagsOnly = client.probe(
            ConfiguredAccount("ol3", ProviderId.OLLAMA.id, customHost = baseUrl),
            AccountSecret(),
        )
        assertEquals(1, tagsOnly.lines.size)
        assertEquals("1 · 4.5 GB", (tagsOnly.lines[0] as MetricLine.Text).value)
    }

    @Test
    fun handlesServerError() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        val client = OllamaClient(http, ProviderEndpointOverrides())
        try {
            client.probe(
                ConfiguredAccount("ol4", ProviderId.OLLAMA.id, customHost = baseUrl),
                AccountSecret(),
            )
            fail("Expected error on 503")
        } catch (e: ProviderProbeException) {
            assertFalse(e.isAuthError)
            assertEquals(503, e.statusCode)
        }
    }

    @Test
    fun acceptsHttpsForAnyHostAndHttpOnlyForLoopback() = runTest {
        assertEquals("https://192.168.1.50:11434", OllamaClient.normalizeBaseUrl("https://192.168.1.50:11434/"))
        assertEquals("https://ollama.lan", OllamaClient.normalizeBaseUrl("https://ollama.lan/"))
        assertEquals("https://api.example.com", OllamaClient.normalizeBaseUrl("https://api.example.com"))
        assertEquals("http://localhost:11434", OllamaClient.normalizeBaseUrl("http://localhost:11434/"))
        assertEquals("http://127.0.0.1:11434", OllamaClient.normalizeBaseUrl("http://127.0.0.1:11434"))
        assertEquals("http://localhost:11434", OllamaClient.normalizeBaseUrl("localhost:11434/"))

        assertTrue(OllamaClient.isLoopbackHost("localhost"))
        assertTrue(OllamaClient.isLoopbackHost("LOCALHOST"))
        assertTrue(OllamaClient.isLoopbackHost("127.0.0.1"))
        assertFalse(OllamaClient.isLoopbackHost("127.0.0.1:11434"))
        assertFalse(OllamaClient.isLoopbackHost("127.0.0.2"))
        assertFalse(OllamaClient.isLoopbackHost("127.255.255.254"))
        assertFalse(OllamaClient.isLoopbackHost("::1"))
        assertFalse(OllamaClient.isLoopbackHost("localhost."))

        val rejected = listOf(
            "http://192.168.1.100:11434",
            "192.168.1.50:11434/",
            "http://10.0.0.5:11434",
            "http://172.16.0.1:11434",
            "http://api.example.com",
            "http://8.8.8.8:11434",
            "http://localhost.evil.com",
            "http://127.evil.com",
            "http://127.0.0.2:11434",
            "http://127.255.255.254:11434",
            "http://[::1]:11434",
        )
        for (bad in rejected) {
            try {
                OllamaClient.normalizeBaseUrl(bad)
                fail("Expected HTTPS-required error for '$bad'")
            } catch (e: ProviderProbeException) {
                assertEquals(
                    ProviderStrings.JAPANESE_FALLBACK.get(R.string.client_error_ollama_https_required),
                    e.message,
                )
                assertFalse(e.isAuthError)
            }
        }

        try {
            OllamaClient.normalizeBaseUrl("   ")
            fail("Expected missing-URL error")
        } catch (e: ProviderProbeException) {
            assertEquals(
                ProviderStrings.JAPANESE_FALLBACK.get(R.string.client_error_ollama_url_required),
                e.message,
            )
        }
    }

    @Test
    fun probeRejectsPlainHttpLanUrlBeforeSendingRequest() = runTest {
        val client = OllamaClient(OkHttpClient(), ProviderEndpointOverrides())
        try {
            client.probe(
                ConfiguredAccount("ol-lan", ProviderId.OLLAMA.id, customHost = "http://192.168.1.100:11434"),
                AccountSecret(),
            )
            fail("Expected HTTPS-required error")
        } catch (e: ProviderProbeException) {
            assertEquals(
                ProviderStrings.JAPANESE_FALLBACK.get(R.string.client_error_ollama_https_required),
                e.message,
            )
            assertFalse(e.isAuthError)
        }
    }

    @Test
    fun probeRethrowsCancellationInsteadOfSwallowingIt() = runBlocking {
        val tagsStarted = CountDownLatch(1)
        val releaseTags = CountDownLatch(1)
        val cancelServer = MockWebServer()
        cancelServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/version" -> MockResponse().setResponseCode(200).setBody("""{"version":"0.13.0"}""")
                "/api/tags" -> {
                    tagsStarted.countDown()
                    releaseTags.await(5, TimeUnit.SECONDS)
                    MockResponse().setResponseCode(200).setBody("""{"models":[]}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        cancelServer.start()
        try {
            val client = OllamaClient(OkHttpClient(), ProviderEndpointOverrides())
            val job = launch(Dispatchers.IO) {
                client.probe(
                    ConfiguredAccount(
                        "ol-cancel",
                        ProviderId.OLLAMA.id,
                        customHost = cancelServer.url("/").toString().trimEnd('/'),
                    ),
                    AccountSecret(),
                )
            }
            assertTrue("Expected /api/tags request to start", tagsStarted.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue("Probe should end cancelled rather than throw a swallowed error", job.isCancelled)
        } finally {
            releaseTags.countDown()
            cancelServer.shutdown()
        }
    }
}
