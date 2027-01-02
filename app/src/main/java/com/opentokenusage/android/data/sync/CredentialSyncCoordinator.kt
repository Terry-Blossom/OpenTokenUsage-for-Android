package com.opentokenusage.android.data.sync

import com.opentokenusage.android.domain.model.CredentialSyncExportResult
import com.opentokenusage.android.domain.model.CredentialSyncImportSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * Process-memory UI state for credential sync. Deliberately contains no passphrase or
 * imported file contents so it can be observed by Compose after Activity recreation.
 */
data class CredentialSyncUiState(
    val busy: Boolean = false,
    val message: String? = null,
    val isError: Boolean = false,
    val showExportDialog: Boolean = false,
    val showImportDialog: Boolean = false,
)

interface CredentialSyncText {
    fun exportSuccess(exportedCount: Int, skippedRotatingCount: Int): String
    fun exportFailed(detail: String?): String
    fun exportPassphraseLost(): String
    fun importSuccess(summary: CredentialSyncImportSummary): String
    fun importFailed(detail: String?): String
}

/**
 * Application-scoped coordinator for `.otubak` export/import.
 *
 * Temporary secrets and imported text live only in process memory (never in SavedStateHandle
 * or rememberSaveable), while file I/O and PBKDF2 work run in an application-lifetime scope
 * inside NonCancellable so navigating away or rotating cannot cancel them mid-write.
 */
class CredentialSyncCoordinator<T>(
    private val scope: CoroutineScope,
    private val exportCredentials: suspend (passphrase: String, includeRotatingTokens: Boolean) -> Result<CredentialSyncExportResult>,
    private val importCredentials: suspend (rawText: String, passphrase: String, includeRotatingTokens: Boolean) -> Result<CredentialSyncImportSummary>,
    private val writeDocument: suspend (document: T, content: String) -> Unit,
    private val readDocument: suspend (document: T) -> String,
    private val deleteDocument: suspend (document: T) -> Unit,
    private val text: CredentialSyncText,
    private val ioContext: CoroutineContext = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(CredentialSyncUiState())
    val state: StateFlow<CredentialSyncUiState> = _state.asStateFlow()

    private val pendingLock = Any()
    private var pendingExportPassphrase: String? = null
    private var pendingExportIncludeRotating: Boolean = false
    private var pendingImportRawText: String? = null

    fun openExportDialog() {
        _state.update { it.copy(showExportDialog = true) }
    }

    fun dismissExportDialog() {
        _state.update { it.copy(showExportDialog = false) }
    }

    fun prepareExport(passphrase: String, includeRotatingTokens: Boolean) {
        synchronized(pendingLock) {
            pendingExportPassphrase = passphrase
            pendingExportIncludeRotating = includeRotatingTokens
        }
        _state.update {
            it.copy(showExportDialog = false, busy = true, message = null, isError = false)
        }
    }

    fun onExportDocumentPicked(document: T?) {
        if (document == null) {
            clearPendingExport()
            _state.update { it.copy(busy = false) }
            return
        }
        val passphrase: String?
        val includeRotatingTokens: Boolean
        synchronized(pendingLock) {
            passphrase = pendingExportPassphrase
            includeRotatingTokens = pendingExportIncludeRotating
        }
        if (passphrase == null) {
            scope.launch {
                _state.update {
                    it.copy(busy = true, message = text.exportPassphraseLost(), isError = true)
                }
                try {
                    withContext(NonCancellable + ioContext) {
                        runCatching { deleteDocument(document) }
                    }
                } finally {
                    clearPendingExport()
                    _state.update { it.copy(busy = false) }
                }
            }
            return
        }
        scope.launch {
            _state.update { it.copy(busy = true, message = null, isError = false) }
            try {
                val exported = withContext(NonCancellable + ioContext) {
                    val result = exportCredentials(passphrase, includeRotatingTokens).getOrThrow()
                    writeDocument(document, result.json)
                    result
                }
                _state.update {
                    it.copy(
                        message = text.exportSuccess(
                            exported.summary.exportedCount,
                            exported.summary.skippedRotatingCount,
                        ),
                        isError = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(NonCancellable + ioContext) {
                    runCatching { deleteDocument(document) }
                }
                _state.update {
                    it.copy(message = text.exportFailed(e.message), isError = true)
                }
            } finally {
                clearPendingExport()
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun onImportDocumentPicked(document: T?) {
        if (document == null) return
        synchronized(pendingLock) {
            pendingImportRawText = null
        }
        scope.launch {
            _state.update { it.copy(busy = true, message = null, isError = false) }
            try {
                val rawText = withContext(NonCancellable + ioContext) {
                    readDocument(document)
                }
                synchronized(pendingLock) {
                    pendingImportRawText = rawText
                }
                _state.update { it.copy(showImportDialog = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = text.importFailed(e.message), isError = true) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun dismissImportDialog() {
        synchronized(pendingLock) {
            pendingImportRawText = null
        }
        _state.update { it.copy(showImportDialog = false) }
    }

    fun confirmImport(passphrase: String, includeRotatingTokens: Boolean) {
        val rawText = synchronized(pendingLock) { pendingImportRawText }
        if (rawText == null) {
            _state.update {
                it.copy(
                    showImportDialog = false,
                    message = text.importFailed(null),
                    isError = true,
                )
            }
            return
        }
        _state.update {
            it.copy(showImportDialog = false, busy = true, message = null, isError = false)
        }
        scope.launch {
            try {
                val summary = withContext(NonCancellable + ioContext) {
                    importCredentials(rawText, passphrase, includeRotatingTokens).getOrThrow()
                }
                _state.update {
                    it.copy(message = text.importSuccess(summary), isError = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(message = text.importFailed(e.message), isError = true)
                }
            } finally {
                synchronized(pendingLock) {
                    pendingImportRawText = null
                }
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private fun clearPendingExport() {
        synchronized(pendingLock) {
            pendingExportPassphrase = null
            pendingExportIncludeRotating = false
        }
    }
}
