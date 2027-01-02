package com.opentokenusage.android

import com.opentokenusage.android.data.sync.CredentialSyncCoordinator
import com.opentokenusage.android.data.sync.CredentialSyncText
import com.opentokenusage.android.domain.model.CredentialSyncExportResult
import com.opentokenusage.android.domain.model.CredentialSyncExportSummary
import com.opentokenusage.android.domain.model.CredentialSyncImportSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CredentialSyncCoordinatorTest {
    private class FakeText : CredentialSyncText {
        override fun exportSuccess(exportedCount: Int, skippedRotatingCount: Int): String =
            "exported $exportedCount skipped $skippedRotatingCount"

        override fun exportFailed(detail: String?): String = "export failed: $detail"

        override fun exportPassphraseLost(): String = "passphrase lost"

        override fun importSuccess(summary: CredentialSyncImportSummary): String =
            "imported ${summary.importedCount}"

        override fun importFailed(detail: String?): String = "import failed: $detail"
    }

    private fun exportResult(exported: Int = 2, skipped: Int = 1) = CredentialSyncExportResult(
        json = "{\"format\":\"opentokenusage-credential-sync\"}",
        summary = CredentialSyncExportSummary(exportedCount = exported, skippedRotatingCount = skipped),
    )

    private fun importSummary(imported: Int = 3) = CredentialSyncImportSummary(
        importedCount = imported,
        updatedCount = 1,
        addedCount = imported - 1,
        skippedRotatingCount = 0,
        skippedUnsupportedCount = 0,
    )

    @Test
    fun exportKeepsPassphraseOutOfUiStateAndClearsItAfterCompletion() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var capturedPassphrase: String? = null
        var capturedIncludeRotating = false
        var exportCalls = 0
        val written = mutableListOf<Pair<String, String>>()
        val deleted = mutableListOf<String>()
        val coordinator = CredentialSyncCoordinator<String>(
            scope = scope,
            exportCredentials = { passphrase, includeRotating ->
                exportCalls++
                capturedPassphrase = passphrase
                capturedIncludeRotating = includeRotating
                Result.success(exportResult())
            },
            importCredentials = { _, _, _ -> Result.success(importSummary()) },
            writeDocument = { document, content -> written += document to content },
            readDocument = { "unused" },
            deleteDocument = { deleted += it },
            text = FakeText(),
            ioContext = dispatcher,
        )

        coordinator.prepareExport("correct-horse-battery", true)
        val pending = coordinator.state.value
        assertTrue(pending.busy)
        assertFalse(pending.showExportDialog)
        assertFalse(pending.toString().contains("correct-horse-battery"))

        coordinator.onExportDocumentPicked("content://doc/export.otubak")
        advanceUntilIdle()

        assertEquals(1, exportCalls)
        assertEquals("correct-horse-battery", capturedPassphrase)
        assertTrue(capturedIncludeRotating)
        assertEquals(
            listOf("content://doc/export.otubak" to "{\"format\":\"opentokenusage-credential-sync\"}"),
            written,
        )
        val done = coordinator.state.value
        assertFalse(done.busy)
        assertEquals("exported 2 skipped 1", done.message)
        assertFalse(done.isError)
        assertTrue(deleted.isEmpty())

        // The passphrase is cleared in finally: a later SAF result without prepareExport fails loudly.
        coordinator.onExportDocumentPicked("content://doc/stale.otubak")
        advanceUntilIdle()
        assertEquals(1, exportCalls)
        assertEquals(listOf("content://doc/stale.otubak"), deleted)
        val stale = coordinator.state.value
        assertTrue(stale.isError)
        assertEquals("passphrase lost", stale.message)
        assertFalse(stale.busy)
        scope.cancel()
    }

    @Test
    fun cancelledFilePickerClearsPendingPassphraseAndBusyFlag() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var exportCalls = 0
        val deleted = mutableListOf<String>()
        val coordinator = CredentialSyncCoordinator<String>(
            scope = scope,
            exportCredentials = { _, _ ->
                exportCalls++
                Result.success(exportResult())
            },
            importCredentials = { _, _, _ -> Result.success(importSummary()) },
            writeDocument = { _, _ -> },
            readDocument = { "unused" },
            deleteDocument = { deleted += it },
            text = FakeText(),
            ioContext = dispatcher,
        )

        coordinator.prepareExport("secret-pass", false)
        assertTrue(coordinator.state.value.busy)
        coordinator.onExportDocumentPicked(null)
        assertFalse(coordinator.state.value.busy)

        coordinator.onExportDocumentPicked("content://doc/after-cancel.otubak")
        advanceUntilIdle()
        assertEquals(0, exportCalls)
        assertEquals(listOf("content://doc/after-cancel.otubak"), deleted)
        assertTrue(coordinator.state.value.isError)
        assertEquals("passphrase lost", coordinator.state.value.message)
        scope.cancel()
    }

    @Test
    fun exportFailureDeletesPartialDocumentReportsErrorAndClearsPassphrase() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val deleted = mutableListOf<String>()
        var exportCalls = 0
        val coordinator = CredentialSyncCoordinator<String>(
            scope = scope,
            exportCredentials = { _, _ ->
                exportCalls++
                Result.failure(IllegalStateException("encrypt boom"))
            },
            importCredentials = { _, _, _ -> Result.success(importSummary()) },
            writeDocument = { _, _ -> },
            readDocument = { "unused" },
            deleteDocument = { deleted += it },
            text = FakeText(),
            ioContext = dispatcher,
        )

        coordinator.prepareExport("secret-pass", false)
        coordinator.onExportDocumentPicked("content://doc/partial.otubak")
        advanceUntilIdle()

        assertEquals(listOf("content://doc/partial.otubak"), deleted)
        val failed = coordinator.state.value
        assertTrue(failed.isError)
        assertEquals("export failed: encrypt boom", failed.message)
        assertFalse(failed.busy)

        // Passphrase is cleared even after failure.
        coordinator.onExportDocumentPicked("content://doc/later.otubak")
        advanceUntilIdle()
        assertEquals(1, exportCalls)
        assertEquals("passphrase lost", coordinator.state.value.message)
        assertEquals(
            listOf("content://doc/partial.otubak", "content://doc/later.otubak"),
            deleted,
        )
        scope.cancel()
    }

    @Test
    fun exportCompletesNonCancellableIoEvenIfScopeIsCancelled() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val job = SupervisorJob()
        val scope = CoroutineScope(job + dispatcher)
        val gate = CompletableDeferred<Unit>()
        var started = false
        val written = mutableListOf<String>()
        val coordinator = CredentialSyncCoordinator<String>(
            scope = scope,
            exportCredentials = { _, _ ->
                started = true
                gate.await()
                Result.success(exportResult())
            },
            importCredentials = { _, _, _ -> Result.success(importSummary()) },
            writeDocument = { document, _ -> written += document },
            readDocument = { "unused" },
            deleteDocument = { },
            text = FakeText(),
            ioContext = dispatcher,
        )

        coordinator.prepareExport("secret-pass", false)
        coordinator.onExportDocumentPicked("content://doc/non-cancellable.otubak")
        runCurrent()
        assertTrue(started)

        job.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        // The NonCancellable I/O block still finished writing the document.
        assertEquals(listOf("content://doc/non-cancellable.otubak"), written)
        assertFalse(coordinator.state.value.busy)
        scope.cancel()
    }

    @Test
    fun importReadIsRetainedForRecreatedUiAndClearedAfterImport() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var importCalls = 0
        var captured: Triple<String, String, Boolean>? = null
        val coordinator = CredentialSyncCoordinator<String>(
            scope = scope,
            exportCredentials = { _, _ -> Result.success(exportResult()) },
            importCredentials = { rawText, passphrase, includeRotating ->
                importCalls++
                captured = Triple(rawText, passphrase, includeRotating)
                Result.success(importSummary(3))
            },
            writeDocument = { _, _ -> },
            readDocument = { "raw-otubak-json" },
            deleteDocument = { },
            text = FakeText(),
            ioContext = dispatcher,
        )

        coordinator.onImportDocumentPicked("content://doc/import.otubak")
        advanceUntilIdle()

        assertEquals(0, importCalls)
        assertTrue(coordinator.state.value.showImportDialog)
        assertFalse(coordinator.state.value.busy)
        assertFalse(coordinator.state.value.toString().contains("raw-otubak-json"))

        // Same coordinator instance survives Activity recreation, so the dialog can be confirmed.
        coordinator.confirmImport("passphrase-123", true)
        advanceUntilIdle()

        assertEquals(1, importCalls)
        assertEquals(Triple("raw-otubak-json", "passphrase-123", true), captured)
        val done = coordinator.state.value
        assertFalse(done.showImportDialog)
        assertFalse(done.busy)
        assertEquals("imported 3", done.message)
        assertFalse(done.isError)

        // Pending raw text is cleared in finally; a second confirm cannot re-run the import.
        coordinator.confirmImport("passphrase-123", true)
        advanceUntilIdle()
        assertEquals(1, importCalls)
        assertTrue(coordinator.state.value.isError)
        scope.cancel()
    }

    @Test
    fun dismissImportDialogDiscardsPendingRawText() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var importCalls = 0
        val coordinator = CredentialSyncCoordinator<String>(
            scope = scope,
            exportCredentials = { _, _ -> Result.success(exportResult()) },
            importCredentials = { _, _, _ ->
                importCalls++
                Result.success(importSummary())
            },
            writeDocument = { _, _ -> },
            readDocument = { "raw-otubak-json" },
            deleteDocument = { },
            text = FakeText(),
            ioContext = dispatcher,
        )

        coordinator.onImportDocumentPicked("content://doc/import.otubak")
        advanceUntilIdle()
        assertTrue(coordinator.state.value.showImportDialog)

        coordinator.dismissImportDialog()
        assertFalse(coordinator.state.value.showImportDialog)

        coordinator.confirmImport("passphrase-123", false)
        advanceUntilIdle()
        assertEquals(0, importCalls)
        assertTrue(coordinator.state.value.isError)
        scope.cancel()
    }

    @Test
    fun importFailureReportsErrorAndClearsPendingRawText() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var importCalls = 0
        val coordinator = CredentialSyncCoordinator<String>(
            scope = scope,
            exportCredentials = { _, _ -> Result.success(exportResult()) },
            importCredentials = { _, _, _ ->
                importCalls++
                Result.failure(IllegalArgumentException("bad passphrase"))
            },
            writeDocument = { _, _ -> },
            readDocument = { "raw-otubak-json" },
            deleteDocument = { },
            text = FakeText(),
            ioContext = dispatcher,
        )

        coordinator.onImportDocumentPicked("content://doc/import.otubak")
        advanceUntilIdle()
        coordinator.confirmImport("wrong-passphrase", false)
        advanceUntilIdle()

        assertEquals(1, importCalls)
        val failed = coordinator.state.value
        assertTrue(failed.isError)
        assertEquals("import failed: bad passphrase", failed.message)
        assertFalse(failed.busy)
        assertFalse(failed.showImportDialog)

        coordinator.confirmImport("wrong-passphrase", false)
        advanceUntilIdle()
        assertEquals(1, importCalls)
        assertTrue(coordinator.state.value.isError)
        scope.cancel()
    }
}
