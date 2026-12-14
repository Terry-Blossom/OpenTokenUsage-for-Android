package com.opentokenusage.android

import com.opentokenusage.android.data.repository.WidgetUpdateBatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WidgetUpdateBatcherTest {
    @Test
    fun allowsInlineUpdatesOutsideBatch() {
        assertTrue(WidgetUpdateBatcher().shouldUpdateInline())
    }

    @Test
    fun suppressesInlineUpdatesInsideBatch() = runTest {
        val batcher = WidgetUpdateBatcher()
        val inside = batcher.batch {
            batcher.shouldUpdateInline()
        }
        assertFalse(inside)
    }

    @Test
    fun restoresInlineUpdatesAfterBatch() = runTest {
        val batcher = WidgetUpdateBatcher()
        batcher.batch { 1 }
        assertTrue(batcher.shouldUpdateInline())
    }

    @Test
    fun restoresInlineUpdatesWhenBatchThrows() = runTest {
        val batcher = WidgetUpdateBatcher()
        try {
            batcher.batch<Unit> { throw IllegalStateException("probe failed") }
            fail("Expected the batch to rethrow")
        } catch (_: IllegalStateException) {
        }
        assertTrue(batcher.shouldUpdateInline())
    }

    @Test
    fun keepsUpdatesSuppressedAcrossNestedBatches() = runTest {
        val batcher = WidgetUpdateBatcher()
        val depths = batcher.batch {
            val outer = batcher.shouldUpdateInline()
            val inner = batcher.batch { batcher.shouldUpdateInline() }
            listOf(outer, inner, batcher.shouldUpdateInline())
        }
        assertEquals(listOf(false, false, false), depths)
        assertTrue(batcher.shouldUpdateInline())
    }
}
