package com.opentokenusage.android

import com.opentokenusage.android.data.repository.updateStateMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Verifies the mutex-guarded state update primitive shared by UsageRepository snapshots
 * and service statuses: concurrent read-modify-write + persistence must never lose entries.
 */
class RepositoryStateUpdateTest {
    @Test
    fun concurrentUpdatesPreserveEveryEntryAndPersistMonotonically() = runTest {
        val mutex = Mutex()
        val flow = MutableStateFlow<Map<String, Int>>(emptyMap())
        val persistedSizes = mutableListOf<Int>()
        val updateCount = 64

        val jobs = (0 until updateCount).map { index ->
            launch {
                mutex.updateStateMap(
                    flow = flow,
                    persist = { map ->
                        delay(1)
                        persistedSizes += map.size
                    },
                ) { current ->
                    current + ("account-$index" to index)
                }
            }
        }
        jobs.joinAll()

        assertEquals(updateCount, flow.value.size)
        (0 until updateCount).forEach { index ->
            assertEquals(index, flow.value["account-$index"])
        }
        assertEquals(updateCount, persistedSizes.size)
        assertEquals((1..updateCount).toList(), persistedSizes)
    }

    @Test
    fun transformSeesLatestMapAndSupportsRemoval() = runTest {
        val mutex = Mutex()
        val flow = MutableStateFlow<Map<String, String>>(mapOf("keep" to "old", "remove" to "x"))
        val persisted = mutableListOf<Map<String, String>>()

        mutex.updateStateMap(flow, { persisted += it }) { current ->
            (current - "remove") + ("keep" to "new") + ("added" to "y")
        }
        mutex.updateStateMap(flow, { persisted += it }) { current ->
            current - "remove"
        }

        assertEquals(mapOf("keep" to "new", "added" to "y"), flow.value)
        assertEquals(2, persisted.size)
        assertEquals(mapOf("keep" to "new", "added" to "y"), persisted.last())
    }
}
