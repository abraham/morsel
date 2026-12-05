package fyi.morsel.ui.sync

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.ui.common.IncognitoTextInput

@Composable
internal fun SyncSettingsDialogs(
    uiState: SyncSettingsUiState,
    showCadenceDialog: Boolean,
    onDismissCadenceDialog: () -> Unit,
    onCadenceSelected: (SyncCadence) -> Unit,
    removeDeviceCandidate: SyncPairedDeviceItem?,
    removeConfirmStep: Int,
    onAdvanceRemoveConfirm: () -> Unit,
    onDismissRemoveConfirm: () -> Unit,
    onConfirmRemoveDevice: (String) -> Unit,
    rekeyConfirmStep: Int,
    onAdvanceRekeyConfirm: () -> Unit,
    onDismissRekeyConfirm: () -> Unit,
    onConfirmRekeyVault: () -> Unit,
    showTurnOffDialog: Boolean,
    onDismissTurnOffDialog: () -> Unit,
    onConfirmTurnOffSync: () -> Unit,
    deleteRemoteConfirmStep: Int,
    onAdvanceDeleteRemoteConfirm: () -> Unit,
    onDismissDeleteRemoteConfirm: () -> Unit,
    onConfirmDeleteRemoteData: () -> Unit,
    onOpenRecoveryPhrase: () -> Unit,
    onDownloadPendingPhotosThenRekey: () -> Unit,
    onDismissManagementDialog: () -> Unit,
    onWebDavUrlChanged: (String) -> Unit,
    onWebDavUsernameChanged: (String) -> Unit,
    onWebDavPasswordChanged: (String) -> Unit,
    onToggleWebDavPasswordVisibility: () -> Unit,
    onSaveWebDavCredentials: () -> Unit,
    onDismissWebDavDialog: () -> Unit,
    onContinueWebDavUrl: () -> Unit = onSaveWebDavCredentials,
    onOpenWebDavBrowserAgain: () -> Unit = {},
    onWebDavUsePasswordInstead: () -> Unit = {}
) {
    if (showCadenceDialog) {
        CadencePickerDialog(
            selected = uiState.cadence,
            onSelect = { cadence ->
                onDismissCadenceDialog()
                onCadenceSelected(cadence)
            },
            onDismiss = onDismissCadenceDialog
        )
    }

    // Double-confirmed Remove Device flow (Section 2.3 & 8.2).
    if (removeDeviceCandidate != null && removeConfirmStep > 0) {
        AlertDialog(
            onDismissRequest = onDismissRemoveConfirm,
            title = {
                Text(
                    stringResource(
                        if (removeConfirmStep == 1) {
                            R.string.sync_manage_remove_step1_title
                        } else {
                            R.string.sync_manage_remove_step2_title
                        },
                        removeDeviceCandidate.displayName
                    )
                )
            },
            text = {
                Text(
                    stringResource(
                        if (removeConfirmStep == 1) {
                            R.string.sync_manage_remove_step1_body
                        } else {
                            R.string.sync_manage_remove_step2_body
                        },
                        removeDeviceCandidate.displayName
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (removeConfirmStep == 1) {
                            onAdvanceRemoveConfirm()
                        } else {
                            val id = removeDeviceCandidate.deviceId
                            onDismissRemoveConfirm()
                            onConfirmRemoveDevice(id)
                        }
                    }
                ) {
                    Text(
                        stringResource(
                            if (removeConfirmStep == 1) {
                                R.string.sync_manage_continue_action
                            } else {
                                R.string.sync_manage_remove_device_action
                            }
                        )
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissRemoveConfirm) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Double-confirmed Reset & re-key vault flow (Section 2.3 step 3 & 8.2).
    if (rekeyConfirmStep > 0) {
        AlertDialog(
            onDismissRequest = onDismissRekeyConfirm,
            title = {
                Text(
                    stringResource(
                        if (rekeyConfirmStep == 1) {
                            R.string.sync_manage_rekey_step1_title
                        } else {
                            R.string.sync_manage_rekey_step2_title
                        }
                    )
                )
            },
            text = {
                Text(
                    stringResource(
                        if (rekeyConfirmStep == 1) {
                            R.string.sync_manage_rekey_step1_body
                        } else {
                            R.string.sync_manage_rekey_step2_body
                        }
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (rekeyConfirmStep == 1) {
                            onAdvanceRekeyConfirm()
                        } else {
                            onDismissRekeyConfirm()
                            onConfirmRekeyVault()
                        }
                    }
                ) {
                    Text(
                        stringResource(
                            if (rekeyConfirmStep == 1) {
                                R.string.sync_manage_continue_action
                            } else {
                                R.string.sync_manage_rekey_confirm_action
                            }
                        )
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissRekeyConfirm) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Turn off sync confirmation dialog.
    if (showTurnOffDialog) {
        AlertDialog(
            onDismissRequest = onDismissTurnOffDialog,
            title = { Text(stringResource(R.string.sync_manage_turn_off_title)) },
            text = { Text(stringResource(R.string.sync_manage_turn_off_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDismissTurnOffDialog()
                        onConfirmTurnOffSync()
                    }
                ) {
                    Text(stringResource(R.string.sync_manage_turn_off_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissTurnOffDialog) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Double-confirmed Delete remote sync data dialog (Section 8.2).
    if (deleteRemoteConfirmStep > 0) {
        AlertDialog(
            onDismissRequest = onDismissDeleteRemoteConfirm,
            title = {
                Text(
                    stringResource(
                        if (deleteRemoteConfirmStep == 1) {
                            R.string.sync_manage_delete_step1_title
                        } else {
                            R.string.sync_manage_delete_step2_title
                        }
                    )
                )
            },
            text = {
                Text(
                    stringResource(
                        if (deleteRemoteConfirmStep == 1) {
                            R.string.sync_manage_delete_step1_body
                        } else {
                            R.string.sync_manage_delete_step2_body
                        }
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (deleteRemoteConfirmStep == 1) {
                            onAdvanceDeleteRemoteConfirm()
                        } else {
                            onDismissDeleteRemoteConfirm()
                            onConfirmDeleteRemoteData()
                        }
                    }
                ) {
                    Text(
                        stringResource(
                            if (deleteRemoteConfirmStep == 1) {
                                R.string.sync_manage_continue_action
                            } else {
                                R.string.sync_manage_delete_confirm
                            }
                        )
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDeleteRemoteConfirm) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Pending photos before re-key / Re-key succeeded dialogs.
    when (val mgmt = uiState.managementState) {
        is SyncManagementState.RekeyPendingPhotos -> {
            AlertDialog(
                onDismissRequest = onDismissManagementDialog,
                title = { Text(stringResource(R.string.sync_manage_rekey_step1_title)) },
                text = {
                    Text(
                        pluralStringResource(
                            R.plurals.sync_manage_rekey_pending_photos_body,
                            mgmt.pendingCount,
                            mgmt.pendingCount
                        )
                    )
                },
                confirmButton = {
                    TextButton(onClick = onDownloadPendingPhotosThenRekey) {
                        Text(stringResource(R.string.sync_manage_rekey_download_photos_action))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissManagementDialog) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            )
        }

        SyncManagementState.RekeySucceeded -> {
            AlertDialog(
                onDismissRequest = onDismissManagementDialog,
                title = { Text(stringResource(R.string.sync_manage_rekey_success_title)) },
                text = { Text(stringResource(R.string.sync_manage_rekey_success_body)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            onDismissManagementDialog()
                            onOpenRecoveryPhrase()
                        }
                    ) {
                        Text(stringResource(R.string.sync_setup_backup_phrase_action))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissManagementDialog) {
                        Text(stringResource(R.string.sync_setup_done_action))
                    }
                }
            )
        }

        is SyncManagementState.Error -> {
            AlertDialog(
                onDismissRequest = onDismissManagementDialog,
                title = { Text(stringResource(R.string.sync_hub_status_error_title)) },
                text = { Text(mgmt.message) },
                confirmButton = {
                    TextButton(onClick = onDismissManagementDialog) {
                        Text(stringResource(R.string.sync_setup_done_action))
                    }
                }
            )
        }

        SyncManagementState.Idle,
        SyncManagementState.Busy -> Unit
    }

    // Update WebDAV server credentials dialog (Section 8.2).
    if (uiState.webDavDialog.visible) {
        UpdateWebDavDialog(
            state = uiState.webDavDialog,
            onUrlChanged = onWebDavUrlChanged,
            onUsernameChanged = onWebDavUsernameChanged,
            onPasswordChanged = onWebDavPasswordChanged,
            onTogglePasswordVisibility = onToggleWebDavPasswordVisibility,
            onContinueUrl = onContinueWebDavUrl,
            onOpenBrowserAgain = onOpenWebDavBrowserAgain,
            onUsePasswordInstead = onWebDavUsePasswordInstead,
            onSave = onSaveWebDavCredentials,
            onDismiss = onDismissWebDavDialog
        )
    }
}

@Composable
internal fun UpdateWebDavDialog(
    state: WebDavEditDialogState,
    onUrlChanged: (String) -> Unit,
    onUsernameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    onContinueUrl: () -> Unit = onSave,
    onOpenBrowserAgain: () -> Unit = {},
    onUsePasswordInstead: () -> Unit = {}
) {
    AlertDialog(
        onDismissRequest = { if (!state.isTesting) onDismiss() },
        title = { Text(stringResource(R.string.sync_manage_update_server_title)) },
        text = {
            IncognitoTextInput {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = state.baseUrl,
                        onValueChange = onUrlChanged,
                        label = { Text(stringResource(R.string.sync_setup_url_label)) },
                        singleLine = true,
                        enabled = !state.isTesting,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = if (state.authStage == WebDavAuthStage.BASIC_CREDENTIALS) {
                                ImeAction.Next
                            } else {
                                ImeAction.Done
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (state.authStage == WebDavAuthStage.OAUTH_PENDING) {
                        Text(
                            text = stringResource(
                                R.string.sync_setup_oauth_waiting_body,
                                state.connectedHost.orEmpty()
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(
                            onClick = onUsePasswordInstead,
                            enabled = !state.isTesting
                        ) {
                            Text(stringResource(R.string.sync_setup_use_password_instead))
                        }
                    }
                    if (state.authStage == WebDavAuthStage.BASIC_CREDENTIALS) {
                        if (state.showBasicFallbackHint) {
                            Text(
                                text = stringResource(R.string.sync_setup_basic_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedTextField(
                            value = state.username,
                            onValueChange = onUsernameChanged,
                            label = { Text(stringResource(R.string.sync_setup_username_label)) },
                            singleLine = true,
                            enabled = !state.isTesting,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Text,
                                imeAction = ImeAction.Next
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = state.passwordOrToken,
                            onValueChange = onPasswordChanged,
                            label = { Text(stringResource(R.string.sync_setup_password_label)) },
                            singleLine = true,
                            enabled = !state.isTesting,
                            visualTransformation = if (state.passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done
                            ),
                            trailingIcon = {
                                IconButton(onClick = onTogglePasswordVisibility) {
                                    Icon(
                                        painter = painterResource(
                                            if (state.passwordVisible) {
                                                R.drawable.ic_visibility_off
                                            } else {
                                                R.drawable.ic_visibility
                                            }
                                        ),
                                        contentDescription = stringResource(
                                            if (state.passwordVisible) {
                                                R.string.sync_setup_hide_password_cd
                                            } else {
                                                R.string.sync_setup_show_password_cd
                                            }
                                        )
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    val errText = when {
                        state.vaultMismatch -> stringResource(R.string.sync_manage_update_server_vault_mismatch)
                        state.genericFailure -> stringResource(R.string.sync_manage_update_server_failed)
                        state.setupError != null -> stringResource(state.setupError.toStringRes())
                        else -> null
                    }
                    if (errText != null) {
                        Text(
                            text = errText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (state.authStage) {
                WebDavAuthStage.URL_ONLY -> {
                    TextButton(onClick = onContinueUrl, enabled = !state.isTesting) {
                        Text(
                            stringResource(
                                if (state.isTesting) {
                                    R.string.sync_setup_checking_server
                                } else {
                                    R.string.sync_setup_continue
                                }
                            )
                        )
                    }
                }

                WebDavAuthStage.OAUTH_PENDING -> {
                    TextButton(onClick = onOpenBrowserAgain, enabled = !state.isTesting) {
                        Text(
                            stringResource(
                                when {
                                    state.isTesting -> R.string.sync_setup_oauth_completing
                                    state.oauthAwaitingCallback -> R.string.sync_setup_oauth_open_browser_again
                                    else -> R.string.sync_setup_oauth_sign_in_browser
                                }
                            )
                        )
                    }
                }

                WebDavAuthStage.BASIC_CREDENTIALS -> {
                    TextButton(onClick = onSave, enabled = !state.isTesting) {
                        Text(
                            stringResource(
                                if (state.isTesting) {
                                    R.string.sync_setup_testing_connection
                                } else {
                                    R.string.sync_manage_update_server_save
                                }
                            )
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.isTesting) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
internal fun CadencePickerDialog(selected: SyncCadence, onSelect: (SyncCadence) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sync_hub_cadence_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (option in SyncCadence.entries) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(role = Role.RadioButton) { onSelect(option) }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RadioButton(selected = option == selected, onClick = null)
                        Text(
                            text = cadenceLabel(option),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
