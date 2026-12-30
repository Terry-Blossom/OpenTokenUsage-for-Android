package com.opentokenusage.android.data.sync

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.opentokenusage.android.R
import com.opentokenusage.android.domain.model.CredentialSyncImportSummary
import com.opentokenusage.android.domain.model.EncryptedCredentialEnvelope
import java.io.ByteArrayOutputStream

class AndroidCredentialSyncText(private val context: Context) : CredentialSyncText {
    override fun exportSuccess(exportedCount: Int, skippedRotatingCount: Int): String =
        context.getString(
            R.string.settings_cred_sync_export_success_format,
            exportedCount,
            skippedRotatingCount,
        )

    override fun exportFailed(detail: String?): String =
        context.getString(
            R.string.settings_cred_sync_export_failed_format,
            detail ?: context.getString(R.string.settings_backup_write_error),
        )

    override fun exportPassphraseLost(): String =
        context.getString(R.string.settings_cred_sync_export_session_lost)

    override fun importSuccess(summary: CredentialSyncImportSummary): String {
        val base = context.getString(
            R.string.settings_cred_sync_import_success_format,
            summary.importedCount,
            summary.addedCount,
            summary.updatedCount,
            summary.skippedRotatingCount,
        )
        return if (summary.skippedUnsupportedCount > 0) {
            base + context.getString(
                R.string.settings_cred_sync_import_unsupported_suffix_format,
                summary.skippedUnsupportedCount,
            )
        } else {
            base
        }
    }

    override fun importFailed(detail: String?): String =
        detail ?: context.getString(R.string.settings_cred_sync_import_failed)
}

suspend fun writeCredentialSyncDocument(context: Context, uri: Uri, content: String) {
    val out = context.contentResolver.openOutputStream(uri, "wt")
        ?: throw IllegalStateException(context.getString(R.string.settings_backup_open_output_failed))
    out.use { stream ->
        stream.write(content.toByteArray(Charsets.UTF_8))
        stream.flush()
    }
}

suspend fun readCredentialSyncDocument(context: Context, uri: Uri): String {
    val maxBytes = EncryptedCredentialEnvelope.MAX_INPUT_BYTES
    val input = context.contentResolver.openInputStream(uri)
        ?: throw IllegalStateException(context.getString(R.string.settings_backup_open_input_failed))
    return input.use { stream ->
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            if (out.size() + read > maxBytes) {
                throw IllegalArgumentException(context.getString(R.string.cred_sync_error_file_too_large))
            }
            out.write(buffer, 0, read)
        }
        out.toString(Charsets.UTF_8.name())
    }
}

suspend fun deleteCredentialSyncDocument(context: Context, uri: Uri) {
    val resolver = context.contentResolver
    runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        .onFailure { runCatching { resolver.delete(uri, null, null) } }
}
