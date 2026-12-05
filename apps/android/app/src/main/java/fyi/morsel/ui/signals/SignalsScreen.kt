package fyi.morsel.ui.signals

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.PlaceKey
import fyi.morsel.data.Preparation
import fyi.morsel.data.goals.GoalsSummarySnapshot
import fyi.morsel.data.signals.AiAssistSummary
import fyi.morsel.data.signals.CaptureFlowMix
import fyi.morsel.data.signals.ConsistencyBand
import fyi.morsel.data.signals.DailyEatingWindowSignal
import fyi.morsel.data.signals.DrinkTimeOfDayDistribution
import fyi.morsel.data.signals.FoodDrinkCadenceSignal
import fyi.morsel.data.signals.LogTimelinessSummary
import fyi.morsel.data.signals.LoggingHabitsSignal
import fyi.morsel.data.signals.LoggingRhythmSignal
import fyi.morsel.data.signals.MealSlotTimingSignal
import fyi.morsel.data.signals.MealTimingConsistencySignal
import fyi.morsel.data.signals.PlaceHabitSummary
import fyi.morsel.data.signals.PlacesHabitsSignal
import fyi.morsel.data.signals.PreparationShare
import fyi.morsel.data.signals.PrimaryPlaceSplit
import fyi.morsel.data.signals.ReminderResponsivenessSummary
import fyi.morsel.data.signals.SignalsPreferences
import fyi.morsel.data.signals.SignalsSnapshot
import fyi.morsel.data.signals.WeekdayWeekendDrift
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselCard
import fyi.morsel.ui.common.MorselEmptyState
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.MorselSpacing
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreviewLightDark
import fyi.morsel.ui.theme.tabularNumbers
import java.time.LocalDate

@Immutable
data class SignalsCallbacks(
    val onSelectWindowDays: (Int) -> Unit = {},
    val onActionCollectionChange: (Boolean) -> Unit = {},
    val onLateNightHourChange: (Int) -> Unit = {},
    val onClearRecordedActions: () -> Unit = {},
    val onDismissActionError: () -> Unit = {},
    val onRetryLoad: () -> Unit = {},
    val onOpenGoals: (() -> Unit)? = null,
    val onNavigateBack: () -> Unit = {}
)

@Composable
fun SignalsScreen(uiState: SignalsUiState, callbacks: SignalsCallbacks, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val is24Hour = DateFormat.is24HourFormat(context)
    val snackbarHostState = remember { SnackbarHostState() }
    val actionErrorMessage = stringResource(R.string.action_error_generic)

    LaunchedEffect(uiState.actionError) {
        if (!uiState.actionError) return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = actionErrorMessage,
            duration = SnackbarDuration.Short
        )
        callbacks.onDismissActionError()
    }

    var activeInfoTopicName by rememberSaveable { mutableStateOf<String?>(null) }
    var showSettingsSheet by rememberSaveable { mutableStateOf(false) }
    var showClearConfirmDialog by rememberSaveable { mutableStateOf(false) }

    val activeInfoTopic = activeInfoTopicName?.let { name ->
        SignalCardTopic.entries.firstOrNull { it.name == name }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.signals_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = callbacks.onNavigateBack,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showSettingsSheet = true },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_tune),
                            contentDescription = stringResource(R.string.signals_settings_cd)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        val snapshot = uiState.snapshot
        when {
            uiState.loadError -> {
                MorselLoadErrorState(
                    onRetry = callbacks.onRetryLoad,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                )
            }

            uiState.isLoading || snapshot == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }

            !snapshot.hasAnyLoggedEntries && !snapshot.hasActionEventsInWindow && uiState.goalsSummary == null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    WindowRangeSelector(
                        selectedWindowDays = uiState.preferences.selectedWindowDays,
                        onSelectWindowDays = callbacks.onSelectWindowDays,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = MaxContentWidth)
                    )
                    EmptySignalsState(
                        hasAnyEntriesEver = uiState.hasAnyEntriesEver,
                        windowDays = uiState.preferences.selectedWindowDays,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .widthIn(max = MaxContentWidth)
                    )
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item(key = "window_selector") {
                        WindowRangeSelector(
                            selectedWindowDays = uiState.preferences.selectedWindowDays,
                            onSelectWindowDays = callbacks.onSelectWindowDays,
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = MaxContentWidth)
                        )
                    }
                    uiState.goalsSummary?.let { goalsSummary ->
                        item(key = "goals_summary") {
                            SignalsGoalsSummaryCard(
                                summary = goalsSummary,
                                onOpenGoals = callbacks.onOpenGoals,
                                modifier = Modifier.widthIn(max = MaxContentWidth)
                            )
                        }
                    }
                    item(key = "meal_balance") {
                        MealBalanceCard(
                            signal = snapshot.mealBalance,
                            locale = locale,
                            onInfoClick = { activeInfoTopicName = SignalCardTopic.MEAL_BALANCE.name },
                            modifier = Modifier.widthIn(max = MaxContentWidth)
                        )
                    }
                    item(key = "meal_timing") {
                        MealTimingConsistencyCard(
                            signal = snapshot.mealTimingConsistency,
                            is24Hour = is24Hour,
                            locale = locale,
                            onInfoClick = { activeInfoTopicName = SignalCardTopic.MEAL_TIMING.name },
                            modifier = Modifier.widthIn(max = MaxContentWidth)
                        )
                    }
                    item(key = "eating_window") {
                        DailyEatingWindowCard(
                            signal = snapshot.dailyEatingWindow,
                            is24Hour = is24Hour,
                            locale = locale,
                            onInfoClick = { activeInfoTopicName = SignalCardTopic.EATING_WINDOW.name },
                            modifier = Modifier.widthIn(max = MaxContentWidth)
                        )
                    }
                    item(key = "logging_rhythm") {
                        LoggingRhythmCard(
                            signal = snapshot.loggingRhythm,
                            locale = locale,
                            onInfoClick = { activeInfoTopicName = SignalCardTopic.LOGGING_RHYTHM.name },
                            modifier = Modifier.widthIn(max = MaxContentWidth)
                        )
                    }
                    item(key = "food_drink_cadence") {
                        FoodDrinkCadenceCard(
                            signal = snapshot.foodDrinkCadence,
                            locale = locale,
                            onInfoClick = { activeInfoTopicName = SignalCardTopic.FOOD_DRINK_CADENCE.name },
                            modifier = Modifier.widthIn(max = MaxContentWidth)
                        )
                    }
                    item(key = "places_habits") {
                        PlacesHabitsCard(
                            signal = snapshot.placesHabits,
                            onInfoClick = { activeInfoTopicName = SignalCardTopic.PLACES_HABITS.name },
                            modifier = Modifier.widthIn(max = MaxContentWidth)
                        )
                    }
                    item(key = "logging_habits") {
                        LoggingHabitsCard(
                            signal = snapshot.loggingHabits,
                            actionCollectionEnabled = snapshot.actionCollectionEnabled,
                            hasActionEventsInWindow = snapshot.hasActionEventsInWindow,
                            locale = locale,
                            onOpenSignalSettings = { showSettingsSheet = true },
                            onInfoClick = { activeInfoTopicName = SignalCardTopic.LOGGING_HABITS.name },
                            modifier = Modifier.widthIn(max = MaxContentWidth)
                        )
                    }
                }
            }
        }
    }

    if (activeInfoTopic != null) {
        SignalInfoBottomSheet(
            topic = activeInfoTopic,
            onDismiss = { activeInfoTopicName = null }
        )
    }

    if (showSettingsSheet) {
        SignalsSettingsBottomSheet(
            preferences = uiState.preferences,
            isClearingActions = uiState.isClearingActions,
            is24Hour = is24Hour,
            locale = locale,
            onActionCollectionChange = callbacks.onActionCollectionChange,
            onLateNightHourChange = callbacks.onLateNightHourChange,
            onRequestClearActions = { showClearConfirmDialog = true },
            onDismiss = { showSettingsSheet = false }
        )
    }

    if (showClearConfirmDialog) {
        ClearRecordedActionsDialog(
            onConfirm = {
                showClearConfirmDialog = false
                callbacks.onClearRecordedActions()
            },
            onDismiss = { showClearConfirmDialog = false }
        )
    }
}

@Composable
private fun WindowRangeSelector(
    selectedWindowDays: Int,
    onSelectWindowDays: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
    ) {
        ToggleButton(
            checked = selectedWindowDays == 7,
            onCheckedChange = { if (it) onSelectWindowDays(7) },
            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.signals_window_7d))
        }
        ToggleButton(
            checked = selectedWindowDays == 30,
            onCheckedChange = { if (it) onSelectWindowDays(30) },
            shapes = ButtonGroupDefaults.connectedMiddleButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.signals_window_30d))
        }
        ToggleButton(
            checked = selectedWindowDays == 90,
            onCheckedChange = { if (it) onSelectWindowDays(90) },
            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.signals_window_90d))
        }
    }
}

@Composable
private fun SignalsGoalsSummaryCard(
    summary: GoalsSummarySnapshot,
    onOpenGoals: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    MorselCard(
        modifier = modifier,
        verticalSpacing = MorselSpacing.Small
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.goals_signals_card_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (onOpenGoals != null) {
                TextButton(
                    onClick = onOpenGoals,
                    modifier = Modifier.defaultMinSize(minHeight = MorselSpacing.TouchTargetMin)
                ) {
                    Text(text = stringResource(R.string.goals_signals_card_open_cta))
                }
            }
        }
        val activeLabel = pluralStringResource(
            R.plurals.settings_goals_active_count,
            summary.activeGoalCount,
            summary.activeGoalCount
        )
        Text(
            text = stringResource(
                R.string.goals_signals_card_summary,
                summary.onTrackOrMetCount,
                activeLabel
            ),
            style = MaterialTheme.typography.headlineSmall.tabularNumbers(),
            color = MaterialTheme.colorScheme.onSurface
        )
        summary.hitRatePercent?.let { hitRate ->
            Text(
                text = stringResource(R.string.goals_signals_card_hit_rate, hitRate),
                style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        summary.goals.take(3).forEach { eval ->
            Text(
                text = "${eval.goal.title} · ${eval.currentPeriod.actualCount}/${eval.currentPeriod.targetCount}",
                style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EmptySignalsState(hasAnyEntriesEver: Boolean, windowDays: Int, modifier: Modifier = Modifier) {
    val title = if (hasAnyEntriesEver) {
        stringResource(
            R.string.signals_empty_window_title,
            pluralStringResource(R.plurals.signals_days_count, windowDays, windowDays)
        )
    } else {
        stringResource(R.string.signals_empty_title)
    }
    val body = if (hasAnyEntriesEver) {
        stringResource(R.string.signals_empty_window_body)
    } else {
        stringResource(R.string.signals_empty_body)
    }

    MorselEmptyState(
        title = title,
        body = body,
        modifier = modifier,
        icon = {
            Icon(
                painter = painterResource(R.drawable.ic_signals),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = MorselSpacing.ExtraSmall)
            )
        }
    )
}

@MorselPreviewLightDark
@Composable
private fun SignalsScreenPopulatedPreview() {
    val sampleSnapshot = SignalsSnapshot(
        windowDays = 30,
        windowStartDate = LocalDate.of(2026, 10, 24),
        windowEndDate = LocalDate.of(2026, 11, 22),
        hasAnyLoggedEntries = true,
        actionCollectionEnabled = true,
        hasActionEventsInWindow = true,
        mealTimingConsistency = MealTimingConsistencySignal(
            overallScore = 78,
            band = ConsistencyBand.CONSISTENT,
            slots = listOf(
                MealSlotTimingSignal(EntrySlot.BREAKFAST, 20, 495, 18, 480, 515, 93),
                MealSlotTimingSignal(EntrySlot.LUNCH, 22, 750, 25, 725, 780, 86),
                MealSlotTimingSignal(EntrySlot.DINNER, 21, 1125, 32, 1090, 1165, 80)
            ),
            weekdayWeekendDrift = WeekdayWeekendDrift(driftMinutes = 40, isSignificant = true)
        ),
        dailyEatingWindow = DailyEatingWindowSignal(
            qualifyingDays = 24,
            foodActiveDays = 24,
            medianFirstFoodMinute = 495,
            medianLastFoodMinute = 1125,
            medianWindowMinutes = 630,
            medianOvernightGapMinutes = 810,
            lateNightFoodDays = 2,
            lateNightHour = 21
        ),
        loggingRhythm = LoggingRhythmSignal(
            activeDays = 24,
            windowDays = 30,
            activeDayPercent = 80,
            currentRunDays = 6,
            longestRunInWindowDays = 11,
            longestGapDays = 2,
            totalEntries = 74,
            totalItems = 122,
            avgEntriesPerActiveDay = 3.1f,
            avgItemsPerActiveDay = 5.1f,
            photoRatePercent = 72
        ),
        foodDrinkCadence = FoodDrinkCadenceSignal(
            foodCount = 74,
            drinkCount = 48,
            daysWithDrinks = 24,
            avgDrinksPerActiveDay = 2.0f,
            medianDrinkSpacingMinutes = 220,
            drinkTimeOfDay = DrinkTimeOfDayDistribution(45, 35, 20)
        ),
        placesHabits = PlacesHabitsSignal(
            totalEntries = 74,
            taggedEntryCount = 47,
            taggedPercent = 64,
            topPlaces = listOf(
                PlaceHabitSummary(PlaceKey.Labeled("home", null, null), "Home", 23, 49),
                PlaceHabitSummary(PlaceKey.Labeled("blue bottle", null, null), "Blue Bottle Coffee", 12, 26),
                PlaceHabitSummary(PlaceKey.Labeled("work cafeteria", null, null), "Work Cafeteria", 10, 21)
            ),
            primaryPlaceSplit = PrimaryPlaceSplit("Home", true, 23, 24, 49, 51),
            preparationMix = listOf(
                PreparationShare(Preparation.HOMEMADE, 30, 60),
                PreparationShare(Preparation.DINING_OUT, 20, 40)
            )
        ),
        loggingHabits = LoggingHabitsSignal(
            timeliness = LogTimelinessSummary(40, 4, 84, 16, fromActionEvents = true),
            captureFlowMix = CaptureFlowMix(40, 71, 21, 8),
            editUndo = null,
            reminderResponsiveness = ReminderResponsivenessSummary(23, 14, 11, 9),
            aiAssist = AiAssistSummary(16, 9, 5, 2, 1, 88, 1_900L, 3, 1),
            hasEnabledReminders = true
        )
    )
    SignalsScreen(
        uiState = SignalsUiState(
            isLoading = false,
            preferences = SignalsPreferences(),
            snapshot = sampleSnapshot
        ),
        callbacks = SignalsCallbacks()
    )
}

@MorselPreviewLightDark
@Composable
private fun SignalsScreenEmptyPreview() {
    SignalsScreen(
        uiState = SignalsUiState(
            isLoading = false,
            preferences = SignalsPreferences(),
            snapshot = SignalsSnapshot(
                windowDays = 30,
                windowStartDate = LocalDate.of(2026, 10, 24),
                windowEndDate = LocalDate.of(2026, 11, 22),
                hasAnyLoggedEntries = false,
                actionCollectionEnabled = true,
                hasActionEventsInWindow = false,
                mealTimingConsistency = null,
                dailyEatingWindow = null,
                loggingRhythm = null,
                foodDrinkCadence = null,
                placesHabits = null,
                loggingHabits = null
            )
        ),
        callbacks = SignalsCallbacks()
    )
}
