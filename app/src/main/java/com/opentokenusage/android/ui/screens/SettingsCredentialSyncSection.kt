package com.opentokenusage.android.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opentokenusage.android.R
import com.opentokenusage.android.data.sync.CredentialSyncCoordinator
import com.opentokenusage.android.domain.model.EncryptedCredentialEnvelope
import com.opentokenusage.android.ui.theme.LocalOtuColors
import com.opentokenusage.android.ui.theme.OtuShapes

@Composable
fun SettingsCredentialSyncSection(
    coordinator: CredentialSyncCoordinator<Uri>,
    onShowFeedback: (String) -> Unit,
) {
    val colors = LocalOtuColors.current
    val context = LocalContext.current
    val state by coordinator.state.collectAsStateWithLifecycle()

    val exportDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        coordinator.onExportDocumentPicked(uri)
    }

    val importDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        coordinator.onImportDocumentPicked(uri)
    }

    var exportPassphrase by remember { mutableStateOf("") }
    var exportPassphraseConfirm by remember { mutableStateOf("") }
    var exportPassphraseVisible by remember { mutableStateOf(false) }
    var exportIncludeRotating by remember { mutableStateOf(false) }
    var exportDialogError by remember { mutableStateOf<String?>(null) }

    var importPassphrase by remember { mutableStateOf("") }
    var importPassphraseVisible by remember { mutableStateOf(false) }
    var importIncludeRotating by remember { mutableStateOf(false) }
    var importDialogError by remember { mutableStateOf<String?>(null) }

    fun clearExportDialogState() {
        exportPassphrase = ""
        exportPassphraseConfirm = ""
        exportPassphraseVisible = false
        exportIncludeRotating = false
        exportDialogError = null
    }

    fun clearImportDialogState() {
        importPassphrase = ""
        importPassphraseVisible = false
        importIncludeRotating = false
        importDialogError = null
    }

    LaunchedEffect(state.message) {
        state.message?.let(onShowFeedback)
    }

    HorizontalDivider(color = colors.border)
    Text(
        text = stringResource(R.string.settings_cred_sync_title),
        color = colors.textPrimary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = stringResource(R.string.settings_cred_sync_description),
        color = colors.textSecondary,
        fontSize = 12.sp,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            modifier = Modifier.weight(1f),
            shape = OtuShapes.control,
            border = BorderStroke(1.dp, colors.border),
            enabled = !state.busy,
            onClick = {
                clearExportDialogState()
                coordinator.openExportDialog()
            },
        ) {
            Icon(Icons.Outlined.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
            Text(stringResource(R.string.settings_cred_sync_export), fontSize = 12.sp)
        }
        OutlinedButton(
            modifier = Modifier.weight(1f),
            shape = OtuShapes.control,
            border = BorderStroke(1.dp, colors.border),
            enabled = !state.busy,
            onClick = { importDocumentLauncher.launch(arrayOf("*/*")) },
        ) {
            Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
            Text(stringResource(R.string.settings_cred_sync_import), fontSize = 12.sp)
        }
    }
    if (state.message != null) {
        Text(
            text = state.message!!,
            color = if (state.isError) colors.paceRed else colors.textMuted,
            fontSize = 11.sp,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }

    if (state.showExportDialog) {
        AlertDialog(
            onDismissRequest = {
                clearExportDialogState()
                coordinator.dismissExportDialog()
            },
            title = { Text(stringResource(R.string.settings_cred_sync_export_dialog_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = exportPassphrase,
                        onValueChange = {
                            exportPassphrase = it
                            exportDialogError = null
                        },
                        label = { Text(stringResource(R.string.settings_cred_sync_passphrase_label)) },
                        singleLine = true,
                        visualTransformation = if (exportPassphraseVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
                        trailingIcon = {
                            IconButton(onClick = { exportPassphraseVisible = !exportPassphraseVisible }) {
                                Icon(
                                    imageVector = if (exportPassphraseVisible) {
                                        Icons.Outlined.VisibilityOff
                                    } else {
                                        Icons.Outlined.Visibility
                                    },
                                    contentDescription = stringResource(
                                        if (exportPassphraseVisible) {
                                            R.string.settings_cred_sync_hide_passphrase
                                        } else {
                                            R.string.settings_cred_sync_show_passphrase
                                        },
                                    ),
                                )
                            }
                        },
                        shape = OtuShapes.control,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = exportPassphraseConfirm,
                        onValueChange = {
                            exportPassphraseConfirm = it
                            exportDialogError = null
                        },
                        label = { Text(stringResource(R.string.settings_cred_sync_passphrase_confirm_label)) },
                        singleLine = true,
                        visualTransformation = if (exportPassphraseVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
                        shape = OtuShapes.control,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (exportDialogError != null) {
                        Text(
                            text = exportDialogError!!,
                            color = colors.paceRed,
                            fontSize = 11.sp,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { exportIncludeRotating = !exportIncludeRotating },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = exportIncludeRotating,
                            onCheckedChange = { exportIncludeRotating = it },
                        )
                        Text(
                            text = stringResource(R.string.settings_cred_sync_include_rotating),
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        text = stringResource(R.string.settings_cred_sync_rotating_warning),
                        color = if (exportIncludeRotating) colors.paceRed else colors.textMuted,
                        fontSize = 11.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when {
                            exportPassphrase.length < EncryptedCredentialEnvelope.MIN_PASSPHRASE_LENGTH -> {
                                exportDialogError = context.getString(R.string.settings_cred_sync_passphrase_too_short)
                            }
                            exportPassphrase != exportPassphraseConfirm -> {
                                exportDialogError = context.getString(R.string.settings_cred_sync_passphrase_mismatch)
                            }
                            else -> {
                                val passphrase = exportPassphrase
                                val includeRotating = exportIncludeRotating
                                clearExportDialogState()
                                coordinator.prepareExport(passphrase, includeRotating)
                                exportDocumentLauncher.launch("opentokenusage-credentials.otubak")
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.settings_cred_sync_dialog_export_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        clearExportDialogState()
                        coordinator.dismissExportDialog()
                    },
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    if (state.showImportDialog) {
        AlertDialog(
            onDismissRequest = {
                clearImportDialogState()
                coordinator.dismissImportDialog()
            },
            title = { Text(stringResource(R.string.settings_cred_sync_import_dialog_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = importPassphrase,
                        onValueChange = {
                            importPassphrase = it
                            importDialogError = null
                        },
                        label = { Text(stringResource(R.string.settings_cred_sync_passphrase_label)) },
                        singleLine = true,
                        visualTransformation = if (importPassphraseVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
                        trailingIcon = {
                            IconButton(onClick = { importPassphraseVisible = !importPassphraseVisible }) {
                                Icon(
                                    imageVector = if (importPassphraseVisible) {
                                        Icons.Outlined.VisibilityOff
                                    } else {
                                        Icons.Outlined.Visibility
                                    },
                                    contentDescription = stringResource(
                                        if (importPassphraseVisible) {
                                            R.string.settings_cred_sync_hide_passphrase
                                        } else {
                                            R.string.settings_cred_sync_show_passphrase
                                        },
                                    ),
                                )
                            }
                        },
                        shape = OtuShapes.control,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (importDialogError != null) {
                        Text(
                            text = importDialogError!!,
                            color = colors.paceRed,
                            fontSize = 11.sp,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { importIncludeRotating = !importIncludeRotating },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = importIncludeRotating,
                            onCheckedChange = { importIncludeRotating = it },
                        )
                        Text(
                            text = stringResource(R.string.settings_cred_sync_include_rotating),
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        text = stringResource(R.string.settings_cred_sync_rotating_warning),
                        color = if (importIncludeRotating) colors.paceRed else colors.textMuted,
                        fontSize = 11.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (importPassphrase.length < EncryptedCredentialEnvelope.MIN_PASSPHRASE_LENGTH) {
                            importDialogError = context.getString(R.string.settings_cred_sync_passphrase_too_short)
                            return@TextButton
                        }
                        val passphrase = importPassphrase
                        val includeRotating = importIncludeRotating
                        clearImportDialogState()
                        coordinator.confirmImport(passphrase, includeRotating)
                    },
                ) {
                    Text(stringResource(R.string.settings_cred_sync_dialog_import_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        clearImportDialogState()
                        coordinator.dismissImportDialog()
                    },
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}
