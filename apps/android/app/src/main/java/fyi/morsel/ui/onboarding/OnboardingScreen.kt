package fyi.morsel.ui.onboarding

import android.Manifest
import android.content.pm.PackageManager
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.ui.balance.HealthyEatingPlateAboutSheet
import fyi.morsel.ui.common.LegalDocument
import fyi.morsel.ui.common.LegalDocumentSheet
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.log.isReducedMotionEnabled
import fyi.morsel.ui.theme.MorselPreviewLightDark
import java.time.LocalTime
import kotlinx.coroutines.launch

private const val STEP_COUNT = 4
private const val LAST_STEP_INDEX = STEP_COUNT - 1

@Immutable
data class OnboardingCallbacks(
    val onToggleMealBalanceHighlights: (Boolean) -> Unit = {},
    val onToggleReminderSlot: (MealReminderSlot, Boolean, Boolean) -> Boolean = { _, _, _ -> false },
    val onNotificationPermissionResult: (Boolean) -> Unit = {},
    val onSetReminderTime: (MealReminderSlot, LocalTime) -> Unit = { _, _ -> },
    val onSkip: () -> Unit = {},
    val onFinishToLog: () -> Unit = {},
    val onFinishToFirstMeal: () -> Unit = {},
    val onFinishToPlanMeal: () -> Unit = {}
)

@Composable
fun OnboardingScreen(
    uiState: OnboardingUiState,
    callbacks: OnboardingCallbacks,
    modifier: Modifier = Modifier,
    initialPage: Int = 0
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val is24Hour = DateFormat.is24HourFormat(context)
    val coroutineScope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = initialPage.coerceIn(0, LAST_STEP_INDEX)) { STEP_COUNT }

    var showHealthyPlateAbout by rememberSaveable { mutableStateOf(false) }
    var editingSlotId by rememberSaveable { mutableStateOf<String?>(null) }
    var activeLegalDocumentName by rememberSaveable { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        callbacks.onNotificationPermissionResult(granted)
    }

    val navigateToPage: (Int) -> Unit = { target ->
        val clamped = target.coerceIn(0, LAST_STEP_INDEX)
        coroutineScope.launch {
            if (context.isReducedMotionEnabled()) {
                pagerState.scrollToPage(clamped)
            } else {
                pagerState.animateScrollToPage(clamped)
            }
        }
    }

    BackHandler(enabled = pagerState.currentPage > 0) {
        navigateToPage(pagerState.currentPage - 1)
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            OnboardingTopBar(
                currentStepIndex = pagerState.currentPage,
                isReplay = uiState.isReplay,
                isCompleting = uiState.isCompleting,
                onSkipOrClose = callbacks.onSkip
            )
        },
        bottomBar = {
            OnboardingBottomBar(
                currentStepIndex = pagerState.currentPage,
                isReplay = uiState.isReplay,
                isCompleting = uiState.isCompleting,
                onBack = { navigateToPage(pagerState.currentPage - 1) },
                onNext = { navigateToPage(pagerState.currentPage + 1) },
                onFinish = callbacks.onFinishToLog
            )
        }
    ) { innerPadding ->
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) { page ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = MaxContentWidth)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    when (page) {
                        0 -> WelcomePrivacyStep(
                            onOpenLegalDocument = { doc -> activeLegalDocumentName = doc.name }
                        )

                        1 -> MealBalanceStep(
                            highlightsEnabled = uiState.mealBalanceHighlightsEnabled,
                            sampleDescription = uiState.sampleMealDescription,
                            sampleSummary = uiState.sampleSlotSummary,
                            is24Hour = is24Hour,
                            locale = locale,
                            onToggleHighlights = callbacks.onToggleMealBalanceHighlights,
                            onOpenAbout = { showHealthyPlateAbout = true }
                        )

                        2 -> MealRemindersStep(
                            schedule = uiState.reminderSchedule,
                            permissionDenied = uiState.notificationPermissionDenied,
                            is24Hour = is24Hour,
                            locale = locale,
                            onToggleSlot = { slot, enabled ->
                                val hasPermission = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.POST_NOTIFICATIONS
                                ) == PackageManager.PERMISSION_GRANTED
                                val needsPrompt = callbacks.onToggleReminderSlot(slot, enabled, hasPermission)
                                if (needsPrompt) {
                                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            onEditTime = { slot -> editingSlotId = slot.id }
                        )

                        else -> ReadyToBeginStep(
                            isReplay = uiState.isReplay,
                            isCompleting = uiState.isCompleting,
                            canCapturePhotos = uiState.canCapturePhotos,
                            supportsOnDeviceAi = uiState.supportsOnDeviceAi,
                            onLogFirstMeal = callbacks.onFinishToFirstMeal,
                            onPlanMeals = callbacks.onFinishToPlanMeal
                        )
                    }
                }
            }
        }
    }

    if (showHealthyPlateAbout) {
        HealthyEatingPlateAboutSheet(onDismiss = { showHealthyPlateAbout = false })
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

    val editingSlot = MealReminderSlot.fromId(editingSlotId)
    if (editingSlot != null) {
        val currentTime = uiState.reminderSchedule.configFor(editingSlot).time
        val timePickerState = rememberTimePickerState(
            initialHour = currentTime.hour,
            initialMinute = currentTime.minute,
            is24Hour = is24Hour
        )
        AlertDialog(
            onDismissRequest = { editingSlotId = null },
            title = {
                Text(
                    text = stringResource(
                        R.string.meal_notifications_time_picker_title,
                        stringResource(editingSlot.toEntrySlot().labelRes())
                    )
                )
            },
            text = { TimePicker(state = timePickerState) },
            confirmButton = {
                TextButton(
                    onClick = {
                        callbacks.onSetReminderTime(
                            editingSlot,
                            LocalTime.of(timePickerState.hour, timePickerState.minute)
                        )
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
private fun OnboardingTopBar(
    currentStepIndex: Int,
    isReplay: Boolean,
    isCompleting: Boolean,
    onSkipOrClose: () -> Unit
) {
    val progressCd = stringResource(R.string.onboarding_step_progress_cd, currentStepIndex + 1, STEP_COUNT)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = MaxContentWidth)
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) {
                    contentDescription = progressCd
                }
            ) {
                repeat(STEP_COUNT) { index ->
                    val isCurrent = index == currentStepIndex
                    val isVisited = index < currentStepIndex
                    val width by animateDpAsState(
                        targetValue = if (isCurrent) 24.dp else 8.dp,
                        label = "step_dot_width"
                    )
                    val color by animateColorAsState(
                        targetValue = when {
                            isCurrent -> MaterialTheme.colorScheme.primary
                            isVisited -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                            else -> MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        label = "step_dot_color"
                    )
                    Box(
                        modifier = Modifier
                            .size(width = width, height = 8.dp)
                            .clip(CircleShape)
                            .background(color)
                    )
                }
            }

            if (isReplay) {
                IconButton(onClick = onSkipOrClose, enabled = !isCompleting) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.onboarding_action_close)
                    )
                }
            } else if (currentStepIndex < LAST_STEP_INDEX) {
                TextButton(
                    onClick = onSkipOrClose,
                    enabled = !isCompleting,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.onboarding_action_skip))
                }
            } else {
                Spacer(modifier = Modifier.size(48.dp))
            }
        }
    }
}

@Composable
private fun OnboardingBottomBar(
    currentStepIndex: Int,
    isReplay: Boolean,
    isCompleting: Boolean,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onFinish: () -> Unit
) {
    val isLastStep = currentStepIndex == LAST_STEP_INDEX
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = MaxContentWidth)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (currentStepIndex > 0) {
                TextButton(
                    onClick = onBack,
                    enabled = !isCompleting,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.onboarding_action_back))
                }
            } else {
                Spacer(modifier = Modifier.width(1.dp))
            }

            Button(
                onClick = if (isLastStep) onFinish else onNext,
                enabled = !isCompleting,
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(
                        when {
                            !isLastStep -> R.string.action_next
                            isReplay -> R.string.onboarding_action_done
                            else -> R.string.onboarding_action_go_to_log
                        }
                    )
                )
            }
        }
    }
}

@MorselPreviewLightDark
@Composable
private fun OnboardingWelcomePreview() {
    OnboardingScreen(
        uiState = OnboardingUiState(),
        callbacks = OnboardingCallbacks(),
        initialPage = 0
    )
}

@MorselPreviewLightDark
@Composable
private fun OnboardingBalancePreview() {
    val sample = OnboardingUiState.DEFAULT_SAMPLE_MEAL_DESCRIPTION
    val parsed = MealBalanceParser().parseItem(sample, ItemType.FOOD)
    val summary = MealBalanceCalculator.evaluateSlot(EntrySlot.LUNCH, listOf(parsed))
    OnboardingScreen(
        uiState = OnboardingUiState(
            mealBalanceHighlightsEnabled = true,
            sampleMealDescription = sample,
            sampleSlotSummary = summary
        ),
        callbacks = OnboardingCallbacks(),
        initialPage = 1
    )
}

@MorselPreviewLightDark
@Composable
private fun OnboardingReadyPreview() {
    OnboardingScreen(
        uiState = OnboardingUiState(
            canCapturePhotos = true,
            supportsOnDeviceAi = true
        ),
        callbacks = OnboardingCallbacks(),
        initialPage = 3
    )
}
