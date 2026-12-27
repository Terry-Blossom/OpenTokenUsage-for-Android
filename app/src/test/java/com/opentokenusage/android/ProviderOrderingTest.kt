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
    fun partitionForCatalogSeparatesStandardVoiceAiAndCustomOnEmptyQuery() {
        val partition = ProviderId.partitionForCatalog("")
        val expectedVoiceAi = listOf(
            ProviderId.DEEPGRAM,
            ProviderId.ELEVENLABS,
            ProviderId.SONIOX,
            ProviderId.SPEECHMATICS,
        )
        val expectedStandard = ProviderId.displayOrdered()
            .filter { it != ProviderId.CUSTOM_BALANCE && !it.isVoiceAi }

        assertEquals(expectedStandard, partition.standard)
        assertEquals(expectedVoiceAi, partition.voiceAi)
        assertEquals(listOf(ProviderId.CUSTOM_BALANCE), partition.custom)
        assertFalse(ProviderId.CUSTOM_BALANCE in partition.standard)
        assertFalse(ProviderId.CUSTOM_BALANCE in partition.voiceAi)
        assertTrue(partition.standard.none { it.isVoiceAi })
    }

    @Test
    fun partitionForCatalogKeepsAllThreeSectionsWhenAllMatch() {
        val partition = ProviderId.partitionForCatalog("c")

        assertTrue(partition.standard.isNotEmpty())
        assertEquals(listOf(ProviderId.SPEECHMATICS), partition.voiceAi)
        assertEquals(listOf(ProviderId.CUSTOM_BALANCE), partition.custom)
        assertFalse(ProviderId.CUSTOM_BALANCE in partition.standard)
        assertTrue(partition.standard.none { it.isVoiceAi })
    }

    @Test
    fun partitionForCatalogReturnsStandardAndVoiceAiWithoutCustom() {
        val partition = ProviderId.partitionForCatalog("deep")

        assertEquals(listOf(ProviderId.DEEPSEEK), partition.standard)
        assertEquals(listOf(ProviderId.DEEPGRAM), partition.voiceAi)
        assertTrue(partition.custom.isEmpty())
    }

    @Test
    fun partitionForCatalogReturnsOnlyVoiceAiWhenOnlyVoiceAiMatches() {
        val partition = ProviderId.partitionForCatalog("eleven")

        assertTrue(partition.standard.isEmpty())
        assertEquals(listOf(ProviderId.ELEVENLABS), partition.voiceAi)
        assertTrue(partition.custom.isEmpty())
    }

    @Test
    fun partitionForCatalogReturnsOnlyCustomWhenOnlyCustomMatches() {
        val partition = ProviderId.partitionForCatalog("custom-balance")

        assertTrue(partition.standard.isEmpty())
        assertTrue(partition.voiceAi.isEmpty())
        assertEquals(listOf(ProviderId.CUSTOM_BALANCE), partition.custom)
    }

    @Test
    fun partitionForCatalogReturnsOnlyStandardWhenOnlyStandardMatches() {
        val partition = ProviderId.partitionForCatalog("claude")

        assertEquals(listOf(ProviderId.CLAUDE), partition.standard)
        assertTrue(partition.voiceAi.isEmpty())
        assertTrue(partition.custom.isEmpty())
    }

    @Test
    fun partitionForCatalogReturnsEmptyListsWhenNothingMatches() {
        val partition = ProviderId.partitionForCatalog("zzzz-no-match")

        assertTrue(partition.standard.isEmpty())
        assertTrue(partition.voiceAi.isEmpty())
        assertTrue(partition.custom.isEmpty())
    }
}
