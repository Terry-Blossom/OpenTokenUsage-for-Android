package com.opentokenusage.android.data.network

import com.opentokenusage.android.R
import com.opentokenusage.android.domain.model.AccountSecret
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import kotlin.coroutines.resumeWithException
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Stable machine-readable classification for a probe failure so consumers can reason about the
 * error without parsing localized message text.
 */
enum class ProviderErrorKind {
    AUTH,
    RATE_LIMIT,
    NETWORK,
    RESPONSE_TOO_LARGE,
    HTTP,
    OTHER,
}

private fun deriveProviderErrorKind(isAuthError: Boolean, statusCode: Int?): ProviderErrorKind = when {
    isAuthError -> ProviderErrorKind.AUTH
    statusCode == 429 -> ProviderErrorKind.RATE_LIMIT
    statusCode != null -> ProviderErrorKind.HTTP
    else -> ProviderErrorKind.OTHER
}

class ProviderProbeException(
    override val message: String,
    val isAuthError: Boolean = false,
    val retryAfterMs: Long? = null,
    val statusCode: Int? = null,
    val updatedSecret: AccountSecret? = null,
    val errorKind: ProviderErrorKind = deriveProviderErrorKind(isAuthError, statusCode),
) : RuntimeException(message) {
    fun withUpdatedSecret(secret: AccountSecret?): ProviderProbeException =
        if (secret == null || this.updatedSecret != null) {
            this
        } else {
            ProviderProbeException(
                message = message,
                isAuthError = isAuthError,
                retryAfterMs = retryAfterMs,
                statusCode = statusCode,
                updatedSecret = secret,
                errorKind = errorKind,
            )
        }
}

data class HttpResponseData(
    val statusCode: Int,
    val bodyText: String,
    val headers: Map<String, List<String>>,
) {
    fun firstHeader(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
}

/** Upper bound for textual HTTP response bodies read into memory (4 MiB). */
internal const val MAX_HTTP_RESPONSE_BODY_BYTES: Int = 4 * 1024 * 1024

internal class ResponseBodyTooLargeException(maxBytes: Int) :
    IOException("Response body exceeds $maxBytes bytes")

/**
 * Reads the response body as UTF-8 with a hard byte cap. Reads at most [maxBytes] + 1 bytes so
 * an oversized payload is rejected without buffering it entirely.
 */
internal fun Response.readBodyTextLimited(maxBytes: Int = MAX_HTTP_RESPONSE_BODY_BYTES): String {
    val body = body ?: return ""
    val source = body.source()
    val buffer = Buffer()
    val limit = maxBytes.toLong()
    var total = 0L
    while (total <= limit) {
        val read = source.read(buffer, limit + 1L - total)
        if (read == -1L) break
        total += read
    }
    if (total > limit) throw ResponseBodyTooLargeException(maxBytes)
    return buffer.readString(Charsets.UTF_8)
}

/** Suspending enqueue wrapper: coroutine cancellation cancels the underlying OkHttp call. */
internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        try {
            cancel()
        } catch (_: Throwable) {
        }
    }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, value, _ -> value.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            if (cont.isCancelled) return
            cont.resumeWithException(e)
        }
    })
}

/** Like [runCatching] but never swallows coroutine cancellation. */
internal suspend fun <T> runCatchingCancellable(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

object ProviderHttpSupport {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val FORM_MEDIA = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
    val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun get(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String> = emptyMap(),
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): HttpResponseData = execute(client, Request.Builder().url(url).get().applyHeaders(headers).build(), strings)

    suspend fun postJson(
        client: OkHttpClient,
        url: String,
        bodyJson: String = "{}",
        headers: Map<String, String> = emptyMap(),
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): HttpResponseData = execute(
        client,
        Request.Builder()
            .url(url)
            .post(bodyJson.toRequestBody(JSON_MEDIA))
            .applyHeaders(headers)
            .build(),
        strings,
    )

    suspend fun postForm(
        client: OkHttpClient,
        url: String,
        formBody: String,
        headers: Map<String, String> = emptyMap(),
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): HttpResponseData = execute(
        client,
        Request.Builder()
            .url(url)
            .post(formBody.toRequestBody(FORM_MEDIA))
            .applyHeaders(headers)
            .build(),
        strings,
    )

    suspend fun postText(
        client: OkHttpClient,
        url: String,
        bodyText: String,
        contentType: String = "text/plain; charset=utf-8",
        headers: Map<String, String> = emptyMap(),
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): HttpResponseData = execute(
        client,
        Request.Builder()
            .url(url)
            .post(bodyText.toRequestBody(contentType.toMediaType()))
            .applyHeaders(headers)
            .build(),
        strings,
    )

    private fun Request.Builder.applyHeaders(headers: Map<String, String>): Request.Builder {
        headers.forEach { (k, v) -> header(k, v) }
        return this
    }

    private suspend fun execute(
        client: OkHttpClient,
        request: Request,
        strings: ProviderStrings,
    ): HttpResponseData =
        withContext(Dispatchers.IO) {
            try {
                client.newCall(request).awaitResponse().use { resp ->
                    val text = resp.readBodyTextLimited()
                    HttpResponseData(
                        statusCode = resp.code,
                        bodyText = text,
                        headers = resp.headers.toMultimap(),
                    )
                }
            } catch (e: ResponseBodyTooLargeException) {
                throw ProviderProbeException(
                    strings.get(R.string.http_error_response_too_large),
                    isAuthError = false,
                    errorKind = ProviderErrorKind.RESPONSE_TOO_LARGE,
                )
            } catch (e: IOException) {
                val detail = e.message ?: strings.get(R.string.http_error_cannot_connect)
                throw ProviderProbeException(
                    strings.get(R.string.http_error_network_format, detail),
                    isAuthError = false,
                    errorKind = ProviderErrorKind.NETWORK,
                )
            }
        }

    fun tryParseObject(bodyText: String): JsonObject? {
        if (bodyText.isBlank()) return null
        return runCatching { json.parseToJsonElement(bodyText) as? JsonObject }.getOrNull()
    }

    fun tryParseArray(bodyText: String): JsonArray? {
        if (bodyText.isBlank()) return null
        return runCatching { json.parseToJsonElement(bodyText) as? JsonArray }.getOrNull()
    }

    fun parseRetryAfterMs(headerVal: String?, defaultMs: Long = 15 * 60_000L): Long {
        if (headerVal.isNullOrBlank()) return defaultMs
        val trimmed = headerVal.trim()
        trimmed.toLongOrNull()?.let { sec ->
            if (sec > 0L) return (sec * 1000L).coerceAtLeast(30_000L)
        }
        return runCatching {
            val zdt = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
            val diff = zdt.toInstant().toEpochMilli() - System.currentTimeMillis()
            if (diff > 0L) diff else defaultMs
        }.getOrElse { defaultMs }
    }

    fun parseDateMs(value: JsonElement?): Long? {
        val prim = value as? JsonPrimitive ?: return null
        prim.doubleOrNull?.takeIf { it.isFinite() }?.let { num ->
            return numericDateToMs(num)
        }
        val text = prim.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        text.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { num ->
            return numericDateToMs(num)
        }
        return runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
            ?: runCatching { ZonedDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
    }

    fun parseDateMs(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val t = raw.trim()
        t.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { num ->
            return numericDateToMs(num)
        }
        return runCatching { Instant.parse(t).toEpochMilli() }.getOrNull()
            ?: runCatching { ZonedDateTime.parse(t).toInstant().toEpochMilli() }.getOrNull()
    }

    // Convert seconds vs milliseconds cleanly; reject non-finite values and overflow.
    private fun numericDateToMs(num: Double): Long? {
        if (!num.isFinite()) return null
        val ms = if (num < 1_000_000_000_000.0) num * 1000.0 else num
        if (!ms.isFinite()) return null
        return ms.toLong()
    }
}

fun JsonObject.strOrNull(key: String): String? {
    val el = this[key] ?: return null
    if (el is JsonNull) return null
    return (el as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}

fun JsonObject.doubleOrNull(key: String): Double? {
    val el = this[key] ?: return null
    val prim = el as? JsonPrimitive ?: return null
    val num = prim.doubleOrNull ?: prim.contentOrNull?.trim()?.toDoubleOrNull() ?: return null
    return num.takeIf { it.isFinite() }
}

fun JsonObject.longOrNull(key: String): Long? {
    val el = this[key] ?: return null
    val prim = el as? JsonPrimitive ?: return null
    return prim.longOrNull ?: prim.intOrNull?.toLong()
        ?: prim.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
}

fun JsonObject.boolOrNull(key: String): Boolean? {
    val el = this[key] ?: return null
    return (el as? JsonPrimitive)?.booleanOrNull
}

fun JsonObject.objOrNull(key: String): JsonObject? =
    runCatching { this[key]?.takeIf { it !is JsonNull }?.jsonObject }.getOrNull()

fun JsonObject.arrOrNull(key: String): JsonArray? =
    runCatching { this[key]?.takeIf { it !is JsonNull }?.jsonArray }.getOrNull()
