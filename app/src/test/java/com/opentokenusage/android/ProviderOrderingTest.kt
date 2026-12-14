package com.opentokenusage.android

import com.opentokenusage.android.domain.model.ProviderId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderOrderingTest {
    @Test
    fun displayOrderIsCaseInsensitiveAlphabetical() {
        val ordered = ProviderId.displayOrdered()

        assertEquals(ProviderId.entries.size, ordered.size)
        assertEquals(
            ordered.map { it.displayName.lowercase() }.sorted(),
            ordered.map { it.displayName.lowercase() },
        )
        ordered.zipWithNext().forEach { (a, b) ->
            assertTrue(
                "${a.displayName} should come before ${b.displayName}",
                a.displayName.lowercase() <= b.displayName.lowercase(),
            )
        }
    }

    @Test
    fun searchResultsKeepAlphabeticalOrder() {
        val filtered = ProviderId.searchOrdered("code")

        assertTrue(filtered.isNotEmpty())
        assertEquals(
            filtered.map { it.displayName.lowercase() }.sorted(),
            filtered.map { it.displayName.lowercase() },
        )
        assertTrue(filtered.all { it.displayName.lowercase().contains("code") || it.id.lowercase().contains("code") })
    }
}
