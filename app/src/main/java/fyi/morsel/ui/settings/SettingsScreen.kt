package fyi.morsel.ui.settings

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
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.balance.PersonalPhraseOverride
import fyi.morsel.ui.balance.PersonalPlateRulesSheet
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.LegalDocument
import fyi.morsel.ui.common.LegalDocumentSheet
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreviewLightDark
import java.time.Instant
import java.time.ZoneId

sealed interface SettingsSyncStatus {
    data object Disabled : SettingsSyncStatus
    data object Syncing : SettingsSyncStatus
    data class Synced(val syncedAtEpochMs: Long, val deviceCount: Int, val nowEpochMs: Long) : SettingsSyncStatus

    data class PhotosPending(val pendingCount: Int) : SettingsSyncStatus
    data object ErrorConnection : SettingsSyncStatus
    data object ErrorRekeyed : SettingsSyncStatus
    data object ErrorDeviceRemoved : SettingsSyncStatus
    data object ErrorUpdateRequired : SettingsSyncStatus
}

sealed interface SettingsAiStatus {
    data object Checking : SettingsAiStatus
    data object NotDownloaded : SettingsAiStatus
    data class Downloading(val percent: Int) : SettingsAiStatus
    data object Verifying : SettingsAiStatus
    data object ReadyAuto : SettingsAiStatus
    data object ReadyManual : SettingsAiStatus
    data object Unavailable : SettingsAiStatus
}

@Composable
fun SettingsScreen(
    enabledReminderCount: Int,
    notificationsBlocked: Boolean,
    aiStatus: SettingsAiStatus,
    onOpenMealNotifications: () -> Unit,
    onOpenAiSettings: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    signalsActionCollectionEnabled: Boolean = true,
    activeGoalCount: Int = 0,
    savedPlaceCount: Int = 0,
    locationsOfflineOnly: Boolean = false,
    bundledFoodSuggestionsEnabled: Boolean = true,
    onBundledFoodSuggestionsChange: ((Boolean) -> Unit)? = null,
    mealBalanceHighlightsEnabled: Boolean = true,
    onMealBalanceHighlightsChange: ((Boolean) -> Unit)? = null,
    personalPlateRules: List<PersonalPhraseOverride> = emptyList(),
    onDeletePersonalPlateRule: (PersonalPhraseOverride) -> Unit = {},
    onOpenGoals: (() -> Unit)? = null,
    onOpenSignals: () -> Unit = {},
    onOpenLocations: (() -> Unit)? = null,
    syncStatus: SettingsSyncStatus = SettingsSyncStatus.Disabled,
    onOpenDeviceSync: (() -> Unit)? = null,
    onOpenWelcomeGuide: (() -> Unit)? = null
) {
    val goalsSummaryText = if (activeGoalCount == 0) {
        stringResource(R.string.settings_goals_summary_empty)
    } else {
        pluralStringResource(R.plurals.settings_goals_active_count, activeGoalCount, activeGoalCount)
    }
    var showPersonalPlateRulesSheet by rememberSaveable { mutableStateOf(false) }
    var activeLegalDocumentName by rememberSaveable { mutableStateOf<String?>(null) }
    val locationsSummaryText = when {
        savedPlaceCount == 0 && locationsOfflineOnly ->
            stringResource(R.string.settings_locations_summary_empty_offline)

        savedPlaceCount == 0 ->
            stringResource(R.string.settings_locations_summary_empty)

        locationsOfflineOnly -> {
            val countText = pluralStringResource(
                R.plurals.settings_locations_saved_count,
                savedPlaceCount,
                savedPlaceCount
            )
            stringResource(R.string.settings_locations_saved_count_offline, countText)
        }

        else -> pluralStringResource(
            R.plurals.settings_locations_saved_count,
            savedPlaceCount,
            savedPlaceCount
        )
    }
    val signalsSummaryText = if (signalsActionCollectionEnabled) {
        stringResource(R.string.settings_signals_summary)
    } else {
        stringResource(R.string.settings_signals_summary_paused)
    }
    val summaryText = when {
        enabledReminderCount == 0 -> stringResource(R.string.settings_meal_notifications_off)

        notificationsBlocked -> stringResource(R.string.settings_meal_notifications_blocked)

        else -> pluralStringResource(
            R.plurals.settings_meal_notifications_enabled_count,
            enabledReminderCount,
            enabledReminderCount
        )
    }
    val aiSummaryText = when (aiStatus) {
        SettingsAiStatus.Checking -> stringResource(R.string.settings_ai_checking)
        SettingsAiStatus.NotDownloaded -> stringResource(R.string.settings_ai_not_downloaded)
        is SettingsAiStatus.Downloading -> stringResource(R.string.settings_ai_downloading, aiStatus.percent)
        SettingsAiStatus.Verifying -> stringResource(R.string.settings_ai_verifying)
        SettingsAiStatus.ReadyAuto -> stringResource(R.string.settings_ai_ready_auto)
        SettingsAiStatus.ReadyManual -> stringResource(R.string.settings_ai_ready_manual)
        SettingsAiStatus.Unavailable -> stringResource(R.string.settings_ai_unavailable)
    }
    val (syncSummaryText, syncIsError) = when (syncStatus) {
        SettingsSyncStatus.Disabled ->
            stringResource(R.string.settings_sync_summary_off) to false

        SettingsSyncStatus.Syncing ->
            stringResource(R.string.settings_sync_summary_syncing) to false

        is SettingsSyncStatus.Synced -> {
            val devicesText = pluralStringResource(
                R.plurals.settings_sync_device_count,
                syncStatus.deviceCount.coerceAtLeast(1),
                syncStatus.deviceCount.coerceAtLeast(1)
            )
            val elapsedMinutes = ((syncStatus.nowEpochMs - syncStatus.syncedAtEpochMs) / 60_000L)
            val text = when {
                elapsedMinutes in 0L..0L ->
                    stringResource(R.string.settings_sync_summary_synced_just_now, devicesText)

                elapsedMinutes in 1L..59L ->
                    stringResource(R.string.settings_sync_summary_synced_minutes, elapsedMinutes.toInt(), devicesText)

                else -> {
                    val formattedTime = DateTimeFormatting.formatShortTime(
                        Instant.ofEpochMilli(syncStatus.syncedAtEpochMs),
                        ZoneId.systemDefault()
                    )
                    stringResource(R.string.settings_sync_summary_synced_time, formattedTime, devicesText)
                }
            }
            text to false
        }

        is SettingsSyncStatus.PhotosPending ->
            pluralStringResource(
                R.plurals.settings_sync_photos_pending,
                syncStatus.pendingCount,
                syncStatus.pendingCount
            ) to false

        SettingsSyncStatus.ErrorConnection ->
            stringResource(R.string.settings_sync_error_connection) to true

        SettingsSyncStatus.ErrorRekeyed ->
            stringResource(R.string.settings_sync_error_rekeyed) to true

        SettingsSyncStatus.ErrorDeviceRemoved ->
            stringResource(R.string.settings_sync_error_removed) to true

        SettingsSyncStatus.ErrorUpdateRequired ->
            stringResource(R.string.settings_sync_error_update_required) to true
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_title),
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
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (onOpenGoals != null) {
                SettingsRow(
                    title = stringResource(R.string.settings_goals_title),
                    summary = goalsSummaryText,
                    isErrorSummary = false,
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_target),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    onClick = onOpenGoals
                )
                HorizontalDivider(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                        .padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
            }
            SettingsRow(
                title = stringResource(R.string.settings_signals_title),
                summary = signalsSummaryText,
                isErrorSummary = false,
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_signals),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                onClick = onOpenSignals
            )
            if (onOpenLocations != null) {
                HorizontalDivider(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                        .padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsRow(
                    title = stringResource(R.string.settings_locations_title),
                    summary = locationsSummaryText,
                    isErrorSummary = false,
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.Place,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    onClick = onOpenLocations
                )
            }
            HorizontalDivider(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = MaxContentWidth)
                    .padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            SettingsRow(
                title = stringResource(R.string.settings_meal_notifications_title),
                summary = summaryText,
                isErrorSummary = notificationsBlocked && enabledReminderCount > 0,
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Notifications,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                onClick = onOpenMealNotifications
            )
            HorizontalDivider(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = MaxContentWidth)
                    .padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            SettingsRow(
                title = stringResource(R.string.settings_ai_title),
                summary = aiSummaryText,
                isErrorSummary = false,
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_sparkle),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                onClick = onOpenAiSettings
            )
            if (onOpenDeviceSync != null) {
                HorizontalDivider(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                        .padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsRow(
                    title = stringResource(R.string.settings_sync_title),
                    summary = syncSummaryText,
                    isErrorSummary = syncIsError,
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_sync),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    onClick = onOpenDeviceSync
                )
            }
            if (onBundledFoodSuggestionsChange != null) {
                HorizontalDivider(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                        .padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsToggleRow(
                    title = stringResource(R.string.settings_autocomplete_title),
                    summary = stringResource(
                        if (bundledFoodSuggestionsEnabled) {
                            R.string.settings_autocomplete_summary_on
                        } else {
                            R.string.settings_autocomplete_summary_off
                        }
                    ),
                    checked = bundledFoodSuggestionsEnabled,
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_food),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    onCheckedChange = onBundledFoodSuggestionsChange
                )
            }
            if (onMealBalanceHighlightsChange != null) {
                HorizontalDivider(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                        .padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsToggleRow(
                    title = stringResource(R.string.settings_meal_balance_title),
                    summary = stringResource(
                        if (mealBalanceHighlightsEnabled) {
                            R.string.settings_meal_balance_summary_on
                        } else {
                            R.string.settings_meal_balance_summary_off
                        }
                    ),
                    checked = mealBalanceHighlightsEnabled,
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_food),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    onCheckedChange = onMealBalanceHighlightsChange
                )
            }
            if (personalPlateRules.isNotEmpty()) {
                HorizontalDivider(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                        .padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsRow(
                    title = stringResource(R.string.settings_meal_balance_rules_title),
                    summary = pluralStringResource(
                        R.plurals.settings_meal_balance_rules_count,
                        personalPlateRules.size,
                        personalPlateRules.size
                    ),
                    isErrorSummary = false,
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_food),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    onClick = { showPersonalPlateRulesSheet = true }
                )
            }
            if (onOpenWelcomeGuide != null) {
                HorizontalDivider(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = MaxContentWidth)
                        .padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsRow(
                    title = stringResource(R.string.settings_welcome_guide_title),
                    summary = stringResource(R.string.settings_welcome_guide_summary),
                    isErrorSummary = false,
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    onClick = onOpenWelcomeGuide
                )
            }
            HorizontalDivider(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = MaxContentWidth)
                    .padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            SettingsRow(
                title = stringResource(R.string.legal_privacy_policy_title),
                summary = stringResource(R.string.legal_privacy_policy_summary),
                isErrorSummary = false,
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                onClick = { activeLegalDocumentName = LegalDocument.PRIVACY_POLICY.name }
            )
            HorizontalDivider(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = MaxContentWidth)
                    .padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            SettingsRow(
                title = stringResource(R.string.legal_terms_of_service_title),
                summary = stringResource(R.string.legal_terms_of_service_summary),
                isErrorSummary = false,
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                onClick = { activeLegalDocumentName = LegalDocument.TERMS_OF_SERVICE.name }
            )
        }
    }

    if (showPersonalPlateRulesSheet) {
        PersonalPlateRulesSheet(
            rules = personalPlateRules,
            onDeleteRule = onDeletePersonalPlateRule,
            onDismiss = { showPersonalPlateRulesSheet = false }
        )
    }

    val activeLegalDocument = activeLegalDocumentName?.let { name ->
        LegalDocument.entries.firstOrNull { it.name == name }
    }
    if (activeLegalDocument != null) {
        LegalDocumentSheet(
            document = activeLegalDocument,
            onDismiss = { activeLegalDocumentName = null }
        )
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    summary: String,
    checked: Boolean,
    icon: @Composable () -> Unit,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = MaxContentWidth)
            .defaultMinSize(minHeight = 64.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        icon()
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = title }
        )
    }
}

@Composable
private fun SettingsRow(
    title: String,
    summary: String,
    isErrorSummary: Boolean,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = MaxContentWidth)
            .defaultMinSize(minHeight = 64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        icon()
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isErrorSummary) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@MorselPreviewLightDark
@Composable
private fun SettingsScreenPreview() {
    SettingsScreen(
        enabledReminderCount = 2,
        notificationsBlocked = false,
        aiStatus = SettingsAiStatus.ReadyAuto,
        onOpenMealNotifications = {},
        onOpenAiSettings = {},
        onNavigateBack = {}
    )
}
