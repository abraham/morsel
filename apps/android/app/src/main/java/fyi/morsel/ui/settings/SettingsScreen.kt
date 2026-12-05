package fyi.morsel.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.LegalDocument
import fyi.morsel.ui.common.LegalDocumentSheet
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.MorselLoadErrorState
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
    isLoading: Boolean = false,
    loadError: Boolean = false,
    onRetryLoad: () -> Unit = {},
    signalsActionCollectionEnabled: Boolean = true,
    activeGoalCount: Int = 0,
    savedPlaceCount: Int = 0,
    locationsOfflineOnly: Boolean = false,
    bundledFoodSuggestionsEnabled: Boolean = true,
    mealBalanceHighlightsEnabled: Boolean = true,
    personalPlateRuleCount: Int = 0,
    onOpenGoals: (() -> Unit)? = null,
    onOpenSignals: () -> Unit = {},
    onOpenLocations: (() -> Unit)? = null,
    onOpenFoodSuggestions: (() -> Unit)? = null,
    onOpenMealBalance: (() -> Unit)? = null,
    syncStatus: SettingsSyncStatus = SettingsSyncStatus.Disabled,
    onOpenDeviceSync: (() -> Unit)? = null,
    onOpenWelcomeGuide: (() -> Unit)? = null
) {
    val goalsSummaryText = if (activeGoalCount == 0) {
        stringResource(R.string.settings_goals_summary_empty)
    } else {
        pluralStringResource(R.plurals.settings_goals_active_count, activeGoalCount, activeGoalCount)
    }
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
    val foodSuggestionsSummaryText = stringResource(
        if (bundledFoodSuggestionsEnabled) {
            R.string.settings_food_suggestions_summary_on
        } else {
            R.string.settings_food_suggestions_summary_off
        }
    )
    val mealBalanceBaseSummary = stringResource(
        if (mealBalanceHighlightsEnabled) {
            R.string.settings_meal_balance_row_summary_on
        } else {
            R.string.settings_meal_balance_row_summary_off
        }
    )
    val mealBalanceSummaryText = if (personalPlateRuleCount > 0) {
        val rulesText = pluralStringResource(
            R.plurals.settings_meal_balance_rules_count,
            personalPlateRuleCount,
            personalPlateRuleCount
        )
        stringResource(
            R.string.settings_meal_balance_row_summary_with_rules,
            mealBalanceBaseSummary,
            rulesText
        )
    } else {
        mealBalanceBaseSummary
    }
    val signalsSummaryText = if (signalsActionCollectionEnabled) {
        stringResource(R.string.settings_signals_summary)
    } else {
        stringResource(R.string.settings_signals_summary_paused)
    }
    val reminderSummaryText = when {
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

    val hasLoggingAndBalanceItems = onOpenFoodSuggestions != null ||
        onOpenMealBalance != null ||
        onOpenLocations != null

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { innerPadding ->
        if (isLoading) {
            MorselDelayedLoadingIndicator(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
            return@Scaffold
        }
        if (loadError) {
            MorselLoadErrorState(
                onRetry = onRetryLoad,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
            return@Scaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(top = 8.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            SettingsSectionGroup(
                title = stringResource(R.string.settings_section_habits_reminders)
            ) {
                if (onOpenGoals != null) {
                    SettingsNavigationRow(
                        title = stringResource(R.string.settings_goals_title),
                        summary = goalsSummaryText,
                        isErrorSummary = false,
                        icon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_target),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        },
                        onClick = onOpenGoals
                    )
                }
                SettingsNavigationRow(
                    title = stringResource(R.string.settings_signals_title),
                    summary = signalsSummaryText,
                    isErrorSummary = false,
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_signals),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    },
                    onClick = onOpenSignals
                )
                SettingsNavigationRow(
                    title = stringResource(R.string.settings_meal_notifications_title),
                    summary = reminderSummaryText,
                    isErrorSummary = notificationsBlocked && enabledReminderCount > 0,
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Notifications,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    },
                    onClick = onOpenMealNotifications
                )
            }

            if (hasLoggingAndBalanceItems) {
                SettingsSectionGroup(
                    title = stringResource(R.string.settings_section_logging_balance)
                ) {
                    if (onOpenFoodSuggestions != null) {
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_food_suggestions_title),
                            summary = foodSuggestionsSummaryText,
                            isErrorSummary = false,
                            icon = {
                                Icon(
                                    imageVector = Icons.Outlined.Search,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            },
                            onClick = onOpenFoodSuggestions
                        )
                    }
                    if (onOpenMealBalance != null) {
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_meal_balance_row_title),
                            summary = mealBalanceSummaryText,
                            isErrorSummary = false,
                            icon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_food),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            },
                            onClick = onOpenMealBalance
                        )
                    }
                    if (onOpenLocations != null) {
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_locations_title),
                            summary = locationsSummaryText,
                            isErrorSummary = false,
                            icon = {
                                Icon(
                                    imageVector = Icons.Outlined.Place,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            },
                            onClick = onOpenLocations
                        )
                    }
                }
            }

            SettingsSectionGroup(
                title = stringResource(R.string.settings_section_ai_sync)
            ) {
                SettingsNavigationRow(
                    title = stringResource(R.string.settings_ai_title),
                    summary = aiSummaryText,
                    isErrorSummary = false,
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_sparkle),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    },
                    onClick = onOpenAiSettings
                )
                if (onOpenDeviceSync != null) {
                    SettingsNavigationRow(
                        title = stringResource(R.string.settings_sync_title),
                        summary = syncSummaryText,
                        isErrorSummary = syncIsError,
                        icon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_sync),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        },
                        onClick = onOpenDeviceSync
                    )
                }
            }

            if (onOpenWelcomeGuide != null) {
                SettingsSectionGroup(
                    title = stringResource(R.string.settings_section_more_info)
                ) {
                    SettingsNavigationRow(
                        title = stringResource(R.string.settings_welcome_guide_title),
                        summary = stringResource(R.string.settings_welcome_guide_summary),
                        isErrorSummary = false,
                        icon = {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        },
                        onClick = onOpenWelcomeGuide
                    )
                }
            }

            SettingsLegalFooter(
                onOpenPrivacyPolicy = { activeLegalDocumentName = LegalDocument.PRIVACY_POLICY.name },
                onOpenTermsOfService = { activeLegalDocumentName = LegalDocument.TERMS_OF_SERVICE.name }
            )
        }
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

@MorselPreviewLightDark
@Composable
private fun SettingsScreenPreview() {
    SettingsScreen(
        enabledReminderCount = 2,
        notificationsBlocked = false,
        aiStatus = SettingsAiStatus.ReadyAuto,
        activeGoalCount = 2,
        savedPlaceCount = 3,
        personalPlateRuleCount = 1,
        onOpenGoals = {},
        onOpenSignals = {},
        onOpenLocations = {},
        onOpenFoodSuggestions = {},
        onOpenMealBalance = {},
        onOpenMealNotifications = {},
        onOpenAiSettings = {},
        onOpenDeviceSync = {},
        onOpenWelcomeGuide = {},
        onNavigateBack = {}
    )
}
