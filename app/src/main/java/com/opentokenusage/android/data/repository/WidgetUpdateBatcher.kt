package com.opentokenusage.android.data.repository

import java.util.concurrent.atomic.AtomicInteger

/**
 * Tracks whether widget updates must be written immediately or deferred to the end of a batch.
 */
internal class WidgetUpdateBatcher {
    private val depth = AtomicInteger(0)

    suspend fun <T> batch(block: suspend () -> T): T {
        depth.incrementAndGet()
        try {
            return block()
        } finally {
            depth.decrementAndGet()
        }
    }

    fun shouldUpdateInline(): Boolean = depth.get() == 0
}
