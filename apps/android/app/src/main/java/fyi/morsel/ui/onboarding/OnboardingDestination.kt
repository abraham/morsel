package fyi.morsel.ui.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.R
import fyi.morsel.data.notifications.MealReminderNotifications
import fyi.morsel.navigation.OnboardingRoute

@Composable
internal fun OnboardingDestination(
    route: OnboardingRoute,
    dependencies: AppDependencies,
    onFinishToLog: () -> Unit,
    onFinishToFirstMeal: () -> Unit,
    onFinishToPlanMeal: () -> Unit,
    onCloseReplay: () -> Unit
) {
    val context = LocalContext.current
    val sampleDescription = stringResource(R.string.onboarding_balance_sample_meal)
    LaunchedEffect(context) {
        MealReminderNotifications.ensureChannelOffMain(context)
    }

    val viewModel: OnboardingViewModel = viewModel(
        factory = OnboardingViewModel.factory(
            isReplay = route.isReplay,
            onboardingPreferencesStore = dependencies.onboardingPreferencesStore,
            onboardingGateResolver = dependencies.onboardingGateResolver,
            mealBalanceEngine = dependencies.mealBalanceEngine,
            mealBalancePreferencesStore = dependencies.mealBalancePreferencesStore,
            mealReminderStore = dependencies.mealReminderStore,
            mealReminderScheduler = dependencies.mealReminderScheduler,
            npuCapabilityDetector = dependencies.npuCapabilityDetector,
            canCapturePhotos = dependencies.photoStore != null && dependencies.hasCamera,
            sampleMealDescription = sampleDescription,
            clock = dependencies.clock
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    OnboardingScreen(
        uiState = uiState,
        callbacks = OnboardingCallbacks(
            onToggleMealBalanceHighlights = viewModel::onToggleMealBalanceHighlights,
            onToggleReminderSlot = viewModel::onToggleReminderSlot,
            onNotificationPermissionResult = viewModel::onNotificationPermissionResult,
            onSetReminderTime = viewModel::onSetReminderTime,
            onSkip = {
                if (route.isReplay) {
                    onCloseReplay()
                } else {
                    viewModel.completeOnboarding(onFinishToLog)
                }
            },
            onFinishToLog = {
                if (route.isReplay) {
                    onCloseReplay()
                } else {
                    viewModel.completeOnboarding(onFinishToLog)
                }
            },
            onFinishToFirstMeal = {
                viewModel.completeOnboarding(onFinishToFirstMeal)
            },
            onFinishToPlanMeal = {
                viewModel.completeOnboarding(onFinishToPlanMeal)
            }
        )
    )
}
