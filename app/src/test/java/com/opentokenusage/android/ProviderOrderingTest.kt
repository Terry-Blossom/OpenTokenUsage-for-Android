package com.opentokenusage.android

import com.opentokenusage.android.domain.model.ProviderId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun partitionForCatalogSeparatesCustomBalanceFromStandardOnEmptyQuery() {
        val partition = ProviderId.partitionForCatalog("")
        val expectedStandard = ProviderId.displayOrdered().filter { it != ProviderId.CUSTOM_BALANCE }

        assertEquals(expectedStandard, partition.standard)
        assertFalse(ProviderId.CUSTOM_BALANCE in partition.standard)
        assertEquals(listOf(ProviderId.CUSTOM_BALANCE), partition.custom)
    }

    @Test
    fun partitionForCatalogKeepsBothWhenBothMatch() {
        val partition = ProviderId.partitionForCatalog("c")

        assertTrue(partition.standard.isNotEmpty())
        assertFalse(ProviderId.CUSTOM_BALANCE in partition.standard)
        assertEquals(listOf(ProviderId.CUSTOM_BALANCE), partition.custom)
    }

    @Test
    fun partitionForCatalogReturnsOnlyCustomWhenOnlyCustomMatches() {
        val partition = ProviderId.partitionForCatalog("custom-balance")

        assertTrue(partition.standard.isEmpty())
        assertEquals(listOf(ProviderId.CUSTOM_BALANCE), partition.custom)
    }

    @Test
    fun partitionForCatalogReturnsOnlyStandardWhenOnlyStandardMatches() {
        val partition = ProviderId.partitionForCatalog("claude")

        assertEquals(listOf(ProviderId.CLAUDE), partition.standard)
        assertTrue(partition.custom.isEmpty())
    }

    @Test
    fun partitionForCatalogReturnsEmptyListsWhenNothingMatches() {
        val partition = ProviderId.partitionForCatalog("zzzz-no-match")

        assertTrue(partition.standard.isEmpty())
        assertTrue(partition.custom.isEmpty())
    }
}
