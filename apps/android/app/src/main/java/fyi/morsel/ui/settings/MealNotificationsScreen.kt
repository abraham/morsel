package fyi.morsel.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import fyi.morsel.R
import fyi.morsel.data.notifications.MealReminderConfig
import fyi.morsel.data.notifications.MealReminderNotifications
import fyi.morsel.data.notifications.MealReminderSchedule
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreviewLightDark
import java.time.LocalTime

@Composable
fun MealNotificationsScreen(
    uiState: MealNotificationsUiState,
    onToggleSlot: (slot: MealReminderSlot, enabled: Boolean, hasRuntimePermission: Boolean) -> Boolean,
    onPermissionResult: (granted: Boolean, notificationsAllowed: Boolean) -> Unit,
    onChangeTime: (slot: MealReminderSlot, time: LocalTime) -> Unit,
    onRefreshSystemState: (notificationsAllowed: Boolean, exactAlarmsAllowed: Boolean) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onDismissActionError: () -> Unit = {},
    canScheduleExactAlarmsProvider: (Context) -> Boolean = { context ->
        context.getSystemService(android.app.AlarmManager::class.java)?.canScheduleExactAlarms() == true
    }
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val is24Hour = DateFormat.is24HourFormat(context)
    val lifecycleOwner = LocalLifecycleOwner.current
    var editingSlotId by rememberSaveable { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        onPermissionResult(granted, MealReminderNotifications.areNotificationsEnabled(context))
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshSystemState(
                    MealReminderNotifications.areNotificationsEnabled(context),
                    canScheduleExactAlarmsProvider(context)
                )
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.meal_notifications_title),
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
        if (uiState.isLoading) {
            MorselDelayedLoadingIndicator(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            if (uiState.actionError) {
                item(key = "action_error") {
                    MorselErrorBanner(
                        message = stringResource(R.string.action_error_generic),
                        actionLabel = stringResource(R.string.action_confirm),
                        onAction = onDismissActionError,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = MaxContentWidth)
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }
            if (uiState.showNotificationsBlockedBanner) {
                item(key = "permission_banner") {
                    NotificationBlockedBanner(
                        onOpenSettings = onOpenNotificationSettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = MaxContentWidth)
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }

            item(key = "daily_header") {
                SectionHeading(
                    text = stringResource(R.string.meal_notifications_section_daily),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                )
            }

            itemsIndexed(
                items = uiState.schedule.reminders,
                key = { _, config -> config.slot.id }
            ) { index, config ->
                MealReminderRow(
                    config = config,
                    formattedTime = DateTimeFormatting.formatLocalTime(config.time, is24Hour, locale),
                    onEditTime = { editingSlotId = config.slot.id },
                    onToggle = { enabled ->
                        val hasRuntimePermission = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) == PackageManager.PERMISSION_GRANTED
                        val shouldRequestPermission = onToggleSlot(config.slot, enabled, hasRuntimePermission)
                        if (shouldRequestPermission) {
                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                )
                if (index < uiState.schedule.reminders.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = MaxContentWidth)
                            .padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }
            }

            item(key = "delivery_header") {
                Spacer(modifier = Modifier.height(16.dp))
                SectionHeading(
                    text = stringResource(R.string.meal_notifications_section_delivery),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                )
            }

            item(key = "exact_timing_row") {
                ExactTimingRow(
                    exactAlarmsAllowed = uiState.exactAlarmsAllowed,
                    onOpenExactAlarmSettings = onOpenExactAlarmSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }

            item(key = "suppression_note") {
                Text(
                    text = stringResource(R.string.meal_notifications_suppression_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                )
            }
        }
    }

    val editingSlot = MealReminderSlot.fromId(editingSlotId)
    if (editingSlot != null) {
        val currentConfig = uiState.schedule.configFor(editingSlot)
        val slotLabel = stringResource(MealReminderNotifications.titleRes(editingSlot))
        val timePickerState = rememberTimePickerState(
            initialHour = currentConfig.time.hour,
            initialMinute = currentConfig.time.minute,
            is24Hour = is24Hour
        )
        AlertDialog(
            onDismissRequest = { editingSlotId = null },
            title = {
                Text(text = stringResource(R.string.meal_notifications_time_picker_title, slotLabel))
            },
            text = { TimePicker(state = timePickerState) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onChangeTime(editingSlot, LocalTime.of(timePickerState.hour, timePickerState.minute))
                        editingSlotId = null
                    }
                ) {
                    Text(text = stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { editingSlotId = null }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun SectionHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { heading() }
    )
}

@Composable
private fun NotificationBlockedBanner(onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.meal_notifications_permission_banner_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                text = stringResource(R.string.meal_notifications_permission_banner_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            TextButton(
                onClick = onOpenSettings,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text(
                    text = stringResource(R.string.capture_open_settings),
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}

@Composable
private fun MealReminderRow(
    config: MealReminderConfig,
    formattedTime: String,
    onEditTime: () -> Unit,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val slotLabel = stringResource(MealReminderNotifications.titleRes(config.slot))
    val timeRowCd = stringResource(R.string.meal_notifications_row_time_cd, slotLabel, formattedTime)
    val switchCd = stringResource(R.string.meal_notifications_switch_cd, slotLabel)

    Row(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 56.dp)
                .clickable(role = Role.Button, onClick = onEditTime)
                .semantics(mergeDescendants = true) { contentDescription = timeRowCd }
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = slotLabel,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = formattedTime,
                style = MaterialTheme.typography.bodyMedium,
                color = if (config.enabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }

        Switch(
            checked = config.enabled,
            onCheckedChange = onToggle,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = switchCd }
        )
    }
}

@Composable
private fun ExactTimingRow(
    exactAlarmsAllowed: Boolean,
    onOpenExactAlarmSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.defaultMinSize(minHeight = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(R.string.meal_notifications_exact_title),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(
                    if (exactAlarmsAllowed) {
                        R.string.meal_notifications_exact_body_on
                    } else {
                        R.string.meal_notifications_exact_body_off
                    }
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        OutlinedButton(
            onClick = onOpenExactAlarmSettings,
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        ) {
            Text(
                text = stringResource(
                    if (exactAlarmsAllowed) {
                        R.string.meal_notifications_exact_manage
                    } else {
                        R.string.meal_notifications_exact_allow
                    }
                )
            )
        }
    }
}

fun openAppNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    context.startActivity(intent)
}

fun openExactAlarmSettings(context: Context) {
    val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
        data = Uri.fromParts("package", context.packageName, null)
    }
    context.startActivity(intent)
}

@MorselPreviewLightDark
@Composable
private fun MealNotificationsScreenPreview() {
    val schedule = MealReminderSchedule(
        reminders = MealReminderSlot.entries.map { slot ->
            MealReminderConfig(
                slot = slot,
                enabled = slot == MealReminderSlot.BREAKFAST || slot == MealReminderSlot.LUNCH,
                time = slot.defaultTime
            )
        }
    )
    MealNotificationsScreen(
        uiState = MealNotificationsUiState(
            schedule = schedule,
            notificationsAllowed = true,
            exactAlarmsAllowed = false
        ),
        onToggleSlot = { _, _, _ -> false },
        onPermissionResult = { _, _ -> },
        onChangeTime = { _, _ -> },
        onRefreshSystemState = { _, _ -> },
        onOpenNotificationSettings = {},
        onOpenExactAlarmSettings = {},
        onNavigateBack = {}
    )
}
