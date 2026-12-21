package com.opentokenusage.android

import com.opentokenusage.android.data.network.MAX_HTTP_RESPONSE_BODY_BYTES
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ResponseBodyTooLargeException
import com.opentokenusage.android.data.network.longOrNull
import com.opentokenusage.android.data.network.readBodyTextLimited
import com.opentokenusage.android.data.network.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class HttpSupportResourceProtectionTest {
    private fun responseWithBody(body: ByteArray): Response = Response.Builder()
        .request(Request.Builder().url("https://example.com/test").build())
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(body.toResponseBody("text/plain".toMediaType()))
        .build()

    @Test
    fun boundedReaderAcceptsUpToCapAndRejectsCapPlusOne() {
        val exact = ByteArray(10) { 'a'.code.toByte() }
        val exactText = responseWithBody(exact).use { it.readBodyTextLimited(maxBytes = 10) }
        assertEquals("aaaaaaaaaa", exactText)

        val tooLarge = ByteArray(11) { 'b'.code.toByte() }
        try {
            responseWithBody(tooLarge).use { it.readBodyTextLimited(maxBytes = 10) }
            fail("Expected ResponseBodyTooLargeException")
        } catch (e: ResponseBodyTooLargeException) {
            assertTrue(e.message!!.contains("10"))
        }
    }

    @Test
    fun providerHttpSupportRejectsOversizedBody() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("x".repeat(MAX_HTTP_RESPONSE_BODY_BYTES + 1)),
            )
            try {
                ProviderHttpSupport.get(OkHttpClient(), server.url("/huge").toString())
                fail("Expected ProviderProbeException for oversized response")
            } catch (e: ProviderProbeException) {
                assertTrue(e.message.contains("上限"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cancellingCoroutineCancelsInFlightOkHttpCall() = runBlocking {
        withTimeout(15_000L) {
            val server = MockWebServer()
            server.start()
            val canceled = CountDownLatch(1)
            val client = OkHttpClient.Builder()
                .eventListener(object : EventListener() {
                    override fun canceled(call: Call) {
                        canceled.countDown()
                    }
                })
                .build()
            try {
                // NO_RESPONSE reads the request and keeps the socket open without writing a
                // response, so the call stays in flight until it is canceled. Unlike a
                // headers delay, no server thread sleeps, so MockWebServer shuts down as
                // soon as the client closes the socket on cancel (no 5s shutdown timeout race).
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setSocketPolicy(SocketPolicy.NO_RESPONSE)
                        .setBody("{}"),
                )
                val job = launch(Dispatchers.IO) {
                    ProviderHttpSupport.get(client, server.url("/slow").toString())
                }
                assertNotNull("Request should reach the server", server.takeRequest(3, TimeUnit.SECONDS))

                val cancelStartNanos = System.nanoTime()
                job.cancelAndJoin()
                val cancelElapsedMs = (System.nanoTime() - cancelStartNanos) / 1_000_000L

                assertTrue(job.isCancelled)
                assertTrue("Underlying OkHttp call must be canceled", canceled.await(3, TimeUnit.SECONDS))
                assertTrue("Cancellation must not wait for the delayed response", cancelElapsedMs < 2_000L)
            } finally {
                // Canceling any remaining call closes the client socket so the NO_RESPONSE
                // handler unblocks; cleanup must never fail or wait for a response.
                client.dispatcher.cancelAll()
                val shutdownStartNanos = System.nanoTime()
                runCatching { server.shutdown() }
                val shutdownElapsedMs = (System.nanoTime() - shutdownStartNanos) / 1_000_000L
                client.dispatcher.executorService.shutdown()
                assertTrue("MockWebServer shutdown must not wait for a response", shutdownElapsedMs < 2_000L)
            }
        }
    }

    @Test
    fun parseDateMsRejectsNaNAndInfinityForStringsAndJsonValues() {
        assertNull(ProviderHttpSupport.parseDateMs("NaN"))
        assertNull(ProviderHttpSupport.parseDateMs("Infinity"))
        assertNull(ProviderHttpSupport.parseDateMs("-Infinity"))
        assertNull(ProviderHttpSupport.parseDateMs("1e400"))
        assertNull(ProviderHttpSupport.parseDateMs("   "))
        assertNull(ProviderHttpSupport.parseDateMs(JsonPrimitive("NaN")))
        assertNull(ProviderHttpSupport.parseDateMs(JsonPrimitive("Infinity")))
        assertNull(ProviderHttpSupport.parseDateMs(JsonPrimitive("1e400")))

        assertEquals(1_790_000_000_000L, ProviderHttpSupport.parseDateMs("1790000000"))
        assertEquals(1_790_000_000_000L, ProviderHttpSupport.parseDateMs("1790000000000"))
        assertEquals(1_790_000_000_000L, ProviderHttpSupport.parseDateMs(JsonPrimitive(1_790_000_000.0)))
        assertEquals(1_790_000_000_000L, ProviderHttpSupport.parseDateMs(JsonPrimitive("1790000000")))
        assertEquals(
            ProviderHttpSupport.parseDateMs("2026-11-15T15:00:00Z"),
            ProviderHttpSupport.parseDateMs(JsonPrimitive("2026-11-15T15:00:00Z")),
        )
        assertNotNull(ProviderHttpSupport.parseDateMs("2026-11-15T15:00:00Z"))
    }

    @Test
    fun longOrNullIgnoresNonFiniteNumbers() {
        val obj = buildJsonObject {
            put("nan", JsonPrimitive("NaN"))
            put("inf", JsonPrimitive("Infinity"))
            put("negInf", JsonPrimitive("-Infinity"))
            put("ok", 42.0)
        }
        assertNull(obj.longOrNull("nan"))
        assertNull(obj.longOrNull("inf"))
        assertNull(obj.longOrNull("negInf"))
        assertEquals(42L, obj.longOrNull("ok"))
    }

    @Test
    fun runCatchingCancellableRethrowsCancellationException() = runTest {
        try {
            runCatchingCancellable {
                throw CancellationException("cancelled")
            }
            fail("Expected CancellationException to propagate")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }

        val failure = runCatchingCancellable<Int> { throw IllegalStateException("boom") }
        assertTrue(failure.isFailure)
        assertFalse(failure.isSuccess)
    }
}
