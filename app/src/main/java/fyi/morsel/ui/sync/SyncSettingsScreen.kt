package fyi.morsel.ui.sync

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.data.sync.SyncPauseReason
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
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
    modifier: Modifier = Modifier
) {
    var showCadenceDialog by rememberSaveable { mutableStateOf(false) }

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
                        zoneId = zoneId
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
                        onRekeyVault = onRekeyVault,
                        onTurnOffSync = onTurnOffSync,
                        onDeleteRemoteData = onDeleteRemoteData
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
private fun PairedDevicesSection(devices: List<SyncPairedDeviceItem>, today: LocalDate, zoneId: ZoneId) {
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
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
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
                }
            }
        }
    }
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
