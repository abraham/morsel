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

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is OnboardingEvent.Completed -> when (event.action) {
                    OnboardingFinishAction.OPEN_LOG -> {
                        if (route.isReplay) onCloseReplay() else onFinishToLog()
                    }

                    OnboardingFinishAction.LOG_FIRST_MEAL -> onFinishToFirstMeal()

                    OnboardingFinishAction.PLAN_MEAL -> onFinishToPlanMeal()
                }
            }
        }
    }

    OnboardingScreen(
        uiState = uiState,
        callbacks = OnboardingCallbacks(
            onToggleMealBalanceHighlights = viewModel::onToggleMealBalanceHighlights,
            onToggleReminderSlot = viewModel::onToggleReminderSlot,
            onNotificationPermissionResult = viewModel::onNotificationPermissionResult,
            onSetReminderTime = viewModel::onSetReminderTime,
            onSkip = { viewModel.completeOnboarding(OnboardingFinishAction.OPEN_LOG) },
            onFinishToLog = { viewModel.completeOnboarding(OnboardingFinishAction.OPEN_LOG) },
            onFinishToFirstMeal = { viewModel.completeOnboarding(OnboardingFinishAction.LOG_FIRST_MEAL) },
            onFinishToPlanMeal = { viewModel.completeOnboarding(OnboardingFinishAction.PLAN_MEAL) }
        )
    )
}
