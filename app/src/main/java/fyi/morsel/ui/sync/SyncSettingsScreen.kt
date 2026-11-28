package fyi.morsel.ui.sync

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.data.sync.SyncPauseReason
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@Composable
fun SyncSettingsScreen(
    uiState: SyncSettingsUiState,
    today: LocalDate,
    zoneId: ZoneId,
    onSetUpWebDav: () -> Unit,
    onJoinExistingVault: () -> Unit,
    onSyncNow: () -> Unit,
    onPairAnotherDevice: () -> Unit,
    onCadenceSelected: (SyncCadence) -> Unit,
    onWifiOnlyPhotosChanged: (Boolean) -> Unit,
    onOpenWebDavServer: () -> Unit,
    onOpenRecoveryPhrase: () -> Unit,
    onRekeyVault: () -> Unit,
    onTurnOffSync: () -> Unit,
    onDeleteRemoteData: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRemoveDevice: (String) -> Unit = {},
    onWebDavUrlChanged: (String) -> Unit = {},
    onWebDavUsernameChanged: (String) -> Unit = {},
    onWebDavPasswordChanged: (String) -> Unit = {},
    onToggleWebDavPasswordVisibility: () -> Unit = {},
    onSaveWebDavCredentials: () -> Unit = {},
    onDismissWebDavDialog: () -> Unit = {},
    onDownloadPendingPhotosThenRekey: () -> Unit = {},
    onDismissManagementDialog: () -> Unit = {}
) {
    var showCadenceDialog by rememberSaveable { mutableStateOf(false) }
    var removeDeviceCandidate by remember { mutableStateOf<SyncPairedDeviceItem?>(null) }
    var removeConfirmStep by rememberSaveable { mutableIntStateOf(0) }
    var rekeyConfirmStep by rememberSaveable { mutableIntStateOf(0) }
    var showTurnOffDialog by rememberSaveable { mutableStateOf(false) }
    var deleteRemoteConfirmStep by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_sync_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = MaxContentWidth),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (!uiState.enabled) {
                    SyncOffContent(
                        onSetUpWebDav = onSetUpWebDav,
                        onJoinExistingVault = onJoinExistingVault
                    )
                } else {
                    SyncStatusCard(
                        uiState = uiState,
                        today = today,
                        zoneId = zoneId,
                        onSyncNow = onSyncNow,
                        onPairAnotherDevice = onPairAnotherDevice,
                        onJoinExistingVault = onJoinExistingVault
                    )

                    if (uiState.checkDeviceClockWarning) {
                        ClockWarningCard(
                            title = stringResource(R.string.sync_hub_clock_warning_device_title),
                            body = stringResource(R.string.sync_hub_clock_warning_device_body)
                        )
                    }
                    if (uiState.peerClockAheadWarning) {
                        ClockWarningCard(
                            title = stringResource(R.string.sync_hub_clock_warning_peer_title),
                            body = stringResource(R.string.sync_hub_clock_warning_peer_body)
                        )
                    }

                    PairedDevicesSection(
                        devices = uiState.pairedDevices,
                        today = today,
                        zoneId = zoneId,
                        onRequestRemoveDevice = { device ->
                            removeDeviceCandidate = device
                            removeConfirmStep = 1
                        }
                    )

                    SyncOptionsSection(
                        cadence = uiState.cadence,
                        wifiOnlyPhotos = uiState.wifiOnlyPhotos,
                        webDavHost = uiState.webDavHost,
                        onOpenCadencePicker = { showCadenceDialog = true },
                        onWifiOnlyPhotosChanged = onWifiOnlyPhotosChanged,
                        onOpenWebDavServer = onOpenWebDavServer
                    )

                    RecoveryAndSafetySection(
                        recoveryPhraseBackedUp = uiState.recoveryPhraseBackedUp,
                        onOpenRecoveryPhrase = onOpenRecoveryPhrase,
                        onRekeyVault = { rekeyConfirmStep = 1 },
                        onTurnOffSync = { showTurnOffDialog = true },
                        onDeleteRemoteData = { deleteRemoteConfirmStep = 1 }
                    )
                }
            }
        }
    }

    if (showCadenceDialog) {
        CadencePickerDialog(
            selected = uiState.cadence,
            onSelect = { cadence ->
                showCadenceDialog = false
                onCadenceSelected(cadence)
            },
            onDismiss = { showCadenceDialog = false }
        )
    }

    // Double-confirmed Remove Device flow (Section 2.3 & 8.2).
    val candidate = removeDeviceCandidate
    if (candidate != null && removeConfirmStep > 0) {
        AlertDialog(
            onDismissRequest = {
                removeDeviceCandidate = null
                removeConfirmStep = 0
            },
            title = {
                Text(
                    stringResource(
                        if (removeConfirmStep == 1) {
                            R.string.sync_manage_remove_step1_title
                        } else {
                            R.string.sync_manage_remove_step2_title
                        },
                        candidate.displayName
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
                        candidate.displayName
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (removeConfirmStep == 1) {
                            removeConfirmStep = 2
                        } else {
                            val id = candidate.deviceId
                            removeDeviceCandidate = null
                            removeConfirmStep = 0
                            onRemoveDevice(id)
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
                TextButton(
                    onClick = {
                        removeDeviceCandidate = null
                        removeConfirmStep = 0
                    }
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Double-confirmed Reset & re-key vault flow (Section 2.3 step 3 & 8.2).
    if (rekeyConfirmStep > 0) {
        AlertDialog(
            onDismissRequest = { rekeyConfirmStep = 0 },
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
                            rekeyConfirmStep = 2
                        } else {
                            rekeyConfirmStep = 0
                            onRekeyVault()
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
                TextButton(onClick = { rekeyConfirmStep = 0 }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Turn off sync confirmation dialog.
    if (showTurnOffDialog) {
        AlertDialog(
            onDismissRequest = { showTurnOffDialog = false },
            title = { Text(stringResource(R.string.sync_manage_turn_off_title)) },
            text = { Text(stringResource(R.string.sync_manage_turn_off_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showTurnOffDialog = false
                        onTurnOffSync()
                    }
                ) {
                    Text(stringResource(R.string.sync_manage_turn_off_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showTurnOffDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Double-confirmed Delete remote sync data dialog (Section 8.2).
    if (deleteRemoteConfirmStep > 0) {
        AlertDialog(
            onDismissRequest = { deleteRemoteConfirmStep = 0 },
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
                            deleteRemoteConfirmStep = 2
                        } else {
                            deleteRemoteConfirmStep = 0
                            onDeleteRemoteData()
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
                TextButton(onClick = { deleteRemoteConfirmStep = 0 }) {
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
            onSave = onSaveWebDavCredentials,
            onDismiss = onDismissWebDavDialog
        )
    }
}

@Composable
private fun SyncOffContent(onSetUpWebDav: () -> Unit, onJoinExistingVault: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Text(
            text = stringResource(R.string.sync_hub_off_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp)
        )
    }

    Button(
        onClick = onSetUpWebDav,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_hub_setup_webdav_action))
    }

    OutlinedButton(
        onClick = onJoinExistingVault,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_hub_join_vault_action))
    }
}

@Composable
private fun SyncStatusCard(
    uiState: SyncSettingsUiState,
    today: LocalDate,
    zoneId: ZoneId,
    onSyncNow: () -> Unit,
    onPairAnotherDevice: () -> Unit,
    onJoinExistingVault: () -> Unit
) {
    val isError = uiState.hubStatus is SyncHubStatus.Error ||
        uiState.hubStatus is SyncHubStatus.Paused ||
        uiState.hubStatus is SyncHubStatus.UpdateRequired

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val headline = when (val status = uiState.hubStatus) {
                SyncHubStatus.Off -> stringResource(R.string.settings_sync_summary_off)

                SyncHubStatus.Syncing -> stringResource(R.string.sync_hub_status_syncing)

                is SyncHubStatus.Synced -> {
                    val epochMs = status.syncedAtEpochMs
                    if (epochMs != null) {
                        stringResource(
                            R.string.sync_hub_status_synced_at,
                            formatTimestamp(epochMs, today, zoneId)
                        )
                    } else {
                        stringResource(R.string.sync_hub_status_synced)
                    }
                }

                SyncHubStatus.UpdateRequired -> stringResource(R.string.sync_hub_status_update_required_title)

                is SyncHubStatus.Error -> stringResource(R.string.sync_hub_status_error_title)

                is SyncHubStatus.Paused -> when (status.reason) {
                    SyncPauseReason.VAULT_REKEYED -> stringResource(R.string.sync_hub_status_rekeyed_title)
                    SyncPauseReason.DEVICE_REMOVED -> stringResource(R.string.sync_hub_status_removed_title)
                }
            }

            Text(
                text = headline,
                style = MaterialTheme.typography.titleMedium,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )

            if (uiState.hubStatus is SyncHubStatus.UpdateRequired) {
                Text(
                    text = stringResource(R.string.sync_hub_status_update_required_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (uiState.hubStatus is SyncHubStatus.Error && !uiState.hubStatus.detail.isNullOrBlank()) {
                Text(
                    text = uiState.hubStatus.detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (uiState.pendingPhotoCount > 0 && uiState.hubStatus is SyncHubStatus.Synced) {
                Text(
                    text = pluralStringResource(
                        R.plurals.settings_sync_photos_pending,
                        uiState.pendingPhotoCount,
                        uiState.pendingPhotoCount
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            uiState.webDavHost?.let { host ->
                Text(
                    text = stringResource(R.string.sync_hub_webdav_host, host),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (uiState.hubStatus is SyncHubStatus.Paused) {
                Button(
                    onClick = onJoinExistingVault,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.sync_hub_join_vault_action))
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = onSyncNow,
                        enabled = uiState.hubStatus !is SyncHubStatus.Syncing,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(text = stringResource(R.string.sync_hub_sync_now_action))
                    }
                    OutlinedButton(
                        onClick = onPairAnotherDevice,
                        enabled = uiState.hubStatus !is SyncHubStatus.UpdateRequired,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(text = stringResource(R.string.sync_setup_pair_device_action))
                    }
                }
            }
        }
    }
}

@Composable
private fun ClockWarningCard(title: String, body: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PairedDevicesSection(
    devices: List<SyncPairedDeviceItem>,
    today: LocalDate,
    zoneId: ZoneId,
    onRequestRemoveDevice: (SyncPairedDeviceItem) -> Unit
) {
    SectionHeading(text = stringResource(R.string.sync_hub_section_paired_devices, devices.size))
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            devices.forEachIndexed { index, device ->
                if (index > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .padding(
                            start = 16.dp,
                            end = if (device.isThisDevice) 16.dp else 4.dp,
                            top = 8.dp,
                            bottom = 8.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val label = if (device.isThisDevice) {
                        stringResource(R.string.sync_hub_this_device_label, device.displayName)
                    } else {
                        device.displayName
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    val timeLabel = device.lastSyncedAtEpochMs?.let { formatTimestamp(it, today, zoneId) }
                        ?: stringResource(R.string.sync_hub_device_synced_now)
                    Text(
                        text = timeLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!device.isThisDevice) {
                        var menuExpanded by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { menuExpanded = true }) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = stringResource(
                                        R.string.sync_manage_device_options_cd,
                                        device.displayName
                                    )
                                )
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.sync_manage_remove_device_action)) },
                                    onClick = {
                                        menuExpanded = false
                                        onRequestRemoveDevice(device)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateWebDavDialog(
    state: WebDavEditDialogState,
    onUrlChanged: (String) -> Unit,
    onUsernameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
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
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = state.username,
                        onValueChange = onUsernameChanged,
                        label = { Text(stringResource(R.string.sync_setup_username_label)) },
                        singleLine = true,
                        enabled = !state.isTesting,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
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
                    val errText = when {
                        state.vaultMismatch -> stringResource(R.string.sync_manage_update_server_vault_mismatch)

                        state.genericFailure -> stringResource(R.string.sync_manage_update_server_failed)

                        state.setupError != null -> stringResource(
                            when (state.setupError) {
                                SyncSetupError.HTTPS_REQUIRED -> R.string.sync_setup_error_https_required
                                SyncSetupError.INVALID_URL -> R.string.sync_setup_error_invalid_url
                                SyncSetupError.EMBEDDED_CREDENTIALS -> R.string.sync_setup_error_embedded_credentials
                                SyncSetupError.CERTIFICATE_ERROR -> R.string.sync_setup_error_certificate
                                SyncSetupError.AUTH_FAILED -> R.string.sync_setup_error_auth
                                SyncSetupError.NOT_FOUND -> R.string.sync_setup_error_not_found
                                SyncSetupError.READ_ONLY -> R.string.sync_setup_error_read_only
                                SyncSetupError.REDIRECT_REJECTED -> R.string.sync_setup_error_redirect
                                SyncSetupError.NETWORK_ERROR -> R.string.sync_setup_error_network
                                SyncSetupError.SERVER_ERROR -> R.string.sync_setup_error_server
                                SyncSetupError.CREATE_FAILED -> R.string.sync_setup_error_create_failed
                            }
                        )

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
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.isTesting) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun SyncOptionsSection(
    cadence: SyncCadence,
    wifiOnlyPhotos: Boolean,
    webDavHost: String?,
    onOpenCadencePicker: () -> Unit,
    onWifiOnlyPhotosChanged: (Boolean) -> Unit,
    onOpenWebDavServer: () -> Unit
) {
    SectionHeading(text = stringResource(R.string.sync_hub_section_options))
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HubNavigationRow(
                title = stringResource(R.string.sync_hub_cadence_title),
                trailingText = cadenceLabel(cadence),
                onClick = onOpenCadencePicker
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 56.dp)
                    .clickable(
                        role = Role.Switch,
                        onClick = { onWifiOnlyPhotosChanged(!wifiOnlyPhotos) }
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.sync_hub_wifi_only_title),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.sync_hub_wifi_only_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = wifiOnlyPhotos,
                    onCheckedChange = null
                )
            }
            if (webDavHost != null) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                HubNavigationRow(
                    title = stringResource(R.string.sync_hub_server_title),
                    trailingText = webDavHost,
                    onClick = onOpenWebDavServer
                )
            }
        }
    }
}

@Composable
private fun RecoveryAndSafetySection(
    recoveryPhraseBackedUp: Boolean,
    onOpenRecoveryPhrase: () -> Unit,
    onRekeyVault: () -> Unit,
    onTurnOffSync: () -> Unit,
    onDeleteRemoteData: () -> Unit
) {
    SectionHeading(text = stringResource(R.string.sync_hub_section_recovery))
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HubNavigationRow(
                title = stringResource(R.string.sync_hub_recovery_phrase_title),
                trailingText = stringResource(
                    if (recoveryPhraseBackedUp) {
                        R.string.sync_hub_recovery_phrase_backed_up
                    } else {
                        R.string.sync_hub_recovery_phrase_not_backed_up
                    }
                ),
                onClick = onOpenRecoveryPhrase
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            HubActionRow(
                title = stringResource(R.string.sync_hub_rekey_title),
                isDestructive = false,
                onClick = onRekeyVault
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            HubActionRow(
                title = stringResource(R.string.sync_hub_turn_off_title),
                isDestructive = false,
                onClick = onTurnOffSync
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            HubActionRow(
                title = stringResource(R.string.sync_hub_delete_remote_title),
                isDestructive = true,
                onClick = onDeleteRemoteData
            )
        }
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .semantics { heading() }
    )
}

@Composable
private fun HubNavigationRow(title: String, trailingText: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = trailingText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun HubActionRow(title: String, isDestructive: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = if (isDestructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun CadencePickerDialog(selected: SyncCadence, onSelect: (SyncCadence) -> Unit, onDismiss: () -> Unit) {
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

@Composable
private fun cadenceLabel(cadence: SyncCadence): String = stringResource(
    when (cadence) {
        SyncCadence.HOURLY -> R.string.sync_hub_cadence_hourly
        SyncCadence.EVERY_6_HOURS -> R.string.sync_hub_cadence_6_hours
        SyncCadence.DAILY -> R.string.sync_hub_cadence_daily
        SyncCadence.FOREGROUND_ONLY -> R.string.sync_hub_cadence_foreground_only
    }
)

@Composable
private fun formatTimestamp(epochMs: Long, today: LocalDate, zoneId: ZoneId): String {
    val instant = Instant.ofEpochMilli(epochMs)
    val date = instant.atZone(zoneId).toLocalDate()
    val timeText = DateTimeFormatting.formatShortTime(instant, zoneId)
    return when (val header = DateTimeFormatting.dayHeader(date, today)) {
        DayHeaderLabel.Today -> stringResource(R.string.sync_hub_status_synced_today, timeText)

        DayHeaderLabel.Yesterday -> stringResource(R.string.sync_hub_status_synced_yesterday, timeText)

        is DayHeaderLabel.Date -> stringResource(
            R.string.sync_hub_status_synced_date,
            DateTimeFormatting.formatMonthDay(header.date, header.includeYear),
            timeText
        )
    }
}
