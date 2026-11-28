package fyi.morsel.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.data.notifications.MealReminderNotifications

@Composable
internal fun SettingsDestination(
    dependencies: AppDependencies,
    onOpenGoals: () -> Unit,
    onOpenSignals: () -> Unit,
    onOpenLocations: () -> Unit,
    onOpenMealNotifications: () -> Unit,
    onOpenAiSettings: () -> Unit,
    onOpenDeviceSync: () -> Unit,
    onOpenWelcomeGuide: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(
            mealReminderStore = dependencies.mealReminderStore,
            aiPreferencesStore = dependencies.aiPreferencesStore,
            npuCapabilityDetector = dependencies.npuCapabilityDetector,
            downloader = dependencies.gemmaModelDownloader,
            initialNotificationsAllowed = MealReminderNotifications.areNotificationsEnabled(context),
            signalsPreferencesStore = dependencies.signalsPreferencesStore,
            goalRepository = dependencies.goalRepository,
            autocompletePreferencesStore = dependencies.autocompletePreferencesStore,
            mealBalancePreferencesStore = dependencies.mealBalancePreferencesStore,
            mealBalanceOverrideRepository = dependencies.mealBalanceOverrideRepository,
            savedPlaceRepository = dependencies.savedPlaceRepository,
            locationPreferencesStore = dependencies.locationPreferencesStore,
            syncPreferencesStore = dependencies.syncPreferencesStore,
            syncEngine = dependencies.syncEngine,
            clock = dependencies.clock
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onNotificationsAllowedChanged(
            MealReminderNotifications.areNotificationsEnabled(context)
        )
    }

    SettingsScreen(
        enabledReminderCount = uiState.enabledReminderCount,
        notificationsBlocked = uiState.notificationsBlocked,
        aiStatus = uiState.aiStatus,
        signalsActionCollectionEnabled = uiState.signalsActionCollectionEnabled,
        activeGoalCount = uiState.activeGoalCount,
        savedPlaceCount = uiState.savedPlaceCount,
        locationsOfflineOnly = uiState.locationsOfflineOnly,
        bundledFoodSuggestionsEnabled = uiState.bundledFoodSuggestionsEnabled,
        onBundledFoodSuggestionsChange = if (dependencies.foodAutocompleteRepository != null) {
            viewModel::onBundledFoodSuggestionsChanged
        } else {
            null
        },
        mealBalanceHighlightsEnabled = uiState.mealBalanceHighlightsEnabled,
        onMealBalanceHighlightsChange = if (dependencies.mealBalanceEngine != null) {
            viewModel::onMealBalanceHighlightsChanged
        } else {
            null
        },
        personalPlateRules = uiState.personalPlateRules,
        onDeletePersonalPlateRule = viewModel::onDeletePersonalPlateRule,
        onOpenGoals = if (dependencies.goalRepository != null) onOpenGoals else null,
        onOpenSignals = onOpenSignals,
        onOpenLocations = if (dependencies.savedPlaceRepository != null) onOpenLocations else null,
        onOpenMealNotifications = onOpenMealNotifications,
        onOpenAiSettings = onOpenAiSettings,
        syncStatus = uiState.syncStatus,
        onOpenDeviceSync = if (dependencies.showDeviceSync) onOpenDeviceSync else null,
        onOpenWelcomeGuide = onOpenWelcomeGuide,
        onNavigateBack = onNavigateBack
    )
}
