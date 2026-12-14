package com.opentokenusage.android.data.storage

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class RateLimitGateEntry(
    val blockedUntilMs: Long = 0L,
    val lastSuccessMs: Long = 0L,
    val lastAttemptMs: Long = 0L,
    val authSuspended: Boolean = false,
    val authNotified: Boolean = false,
)

/**
 * Persistent HTTP 429 Retry-After backoff and minimum polling gap store
 * matching OpenTokenUsage http-gates semantics.
 *
 * [authSuspended] additionally parks automatic polling for accounts whose credentials
 * expired (401/403) so background refreshes stop retrying until the user re-authenticates.
 */
class RateLimitGateStore(
    private val file: File,
    private val json: Json,
) {
    constructor(context: Context, json: Json) : this(
        File(File(context.applicationContext.filesDir, "otu_store").apply { mkdirs() }, "gates.json"),
        json,
    )

    private val mutex = Mutex()

    suspend fun checkGate(
        accountId: String,
        providerId: String,
        isManual: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): GateDecision = mutex.withLock {
        val entries = loadLocked()
        val entry = entries[accountId] ?: return@withLock GateDecision.Allowed

        if (!isManual && entry.authSuspended) {
            return@withLock GateDecision.AuthSuspended
        }

        if (entry.blockedUntilMs > nowMs) {
            val remainingMs = entry.blockedUntilMs - nowMs
            return@withLock GateDecision.Blocked(remainingMs, isHardRateLimit = true)
        }

        if (!isManual) {
            val minGapMs = minimumAutoGapMs(providerId)
            if (minGapMs > 0L && entry.lastAttemptMs > 0L) {
                val nextAllowed = entry.lastAttemptMs + minGapMs
                if (nextAllowed > nowMs) {
                    return@withLock GateDecision.Blocked(nextAllowed - nowMs, isHardRateLimit = false)
                }
            }
        }
        GateDecision.Allowed
    }

    suspend fun recordAttempt(accountId: String, nowMs: Long = System.currentTimeMillis()) = mutex.withLock {
        val map = loadLocked().toMutableMap()
        val current = map[accountId] ?: RateLimitGateEntry()
        map[accountId] = current.copy(lastAttemptMs = nowMs)
        saveLocked(map)
    }

    suspend fun recordSuccess(accountId: String, nowMs: Long = System.currentTimeMillis()) = mutex.withLock {
        val map = loadLocked().toMutableMap()
        val current = map[accountId] ?: RateLimitGateEntry()
        map[accountId] = current.copy(
            blockedUntilMs = 0L,
            lastSuccessMs = nowMs,
            lastAttemptMs = nowMs,
            authSuspended = false,
            authNotified = false,
        )
        saveLocked(map)
    }

    suspend fun recordRateLimit(
        accountId: String,
        retryAfterMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ) = mutex.withLock {
        val map = loadLocked().toMutableMap()
        val clampedBackoff = retryAfterMs.coerceIn(60_000L, 6 * 60 * 60_000L)
        val current = map[accountId] ?: RateLimitGateEntry()
        map[accountId] = current.copy(
            blockedUntilMs = maxOf(current.blockedUntilMs, nowMs + clampedBackoff),
            lastAttemptMs = nowMs,
        )
        saveLocked(map)
    }

    /**
     * Marks the account as authentication-suspended and stops automatic polling.
     * Returns true only for the first auth failure since the last success/clear so the
     * caller posts the re-login notification exactly once.
     */
    suspend fun recordAuthFailure(
        accountId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = mutex.withLock {
        val map = loadLocked().toMutableMap()
        val current = map[accountId] ?: RateLimitGateEntry()
        val shouldNotify = !current.authNotified
        map[accountId] = current.copy(
            authSuspended = true,
            authNotified = current.authNotified || shouldNotify,
            lastAttemptMs = nowMs,
        )
        saveLocked(map)
        shouldNotify
    }

    suspend fun clear(accountId: String) = mutex.withLock {
        val map = loadLocked().toMutableMap()
        if (map.remove(accountId) != null) saveLocked(map)
    }

    private fun loadLocked(): Map<String, RateLimitGateEntry> {
        if (!file.exists()) return emptyMap()
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (text.isBlank()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, RateLimitGateEntry>>(text) }.getOrElse { emptyMap() }
    }

    private fun saveLocked(map: Map<String, RateLimitGateEntry>) {
        file.parentFile?.takeUnless { it.exists() }?.mkdirs()
        file.writeText(json.encodeToString(map), Charsets.UTF_8)
    }

    companion object {
        fun minimumAutoGapMs(providerId: String): Long = when (providerId) {
            "claude" -> 10 * 60_000L
            "muse" -> 5 * 60_000L
            else -> 0L
        }
    }
}

sealed interface GateDecision {
    data object Allowed : GateDecision

    /** Automatic polling is parked until the user updates credentials; manual checks stay allowed. */
    data object AuthSuspended : GateDecision

    data class Blocked(val waitMs: Long, val isHardRateLimit: Boolean) : GateDecision
}
