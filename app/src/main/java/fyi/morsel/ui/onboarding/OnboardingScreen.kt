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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.data.notifications.MealReminderSchedule
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.ui.balance.HealthyEatingPlateAboutSheet
import fyi.morsel.ui.balance.HighlightedFoodText
import fyi.morsel.ui.balance.MiniPlateIndicator
import fyi.morsel.ui.balance.SlotBalanceHintRow
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.LegalDocument
import fyi.morsel.ui.common.LegalDocumentSheet
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselCard
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.log.isReducedMotionEnabled
import fyi.morsel.ui.theme.MorselTheme
import fyi.morsel.ui.theme.tabularNumbers
import java.time.LocalTime
import java.util.Locale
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

@OptIn(ExperimentalMaterial3Api::class)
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
                onSkipOrClose = callbacks.onSkip
            )
        },
        bottomBar = {
            OnboardingBottomBar(
                currentStepIndex = pagerState.currentPage,
                isReplay = uiState.isReplay,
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
private fun OnboardingTopBar(currentStepIndex: Int, isReplay: Boolean, onSkipOrClose: () -> Unit) {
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
                IconButton(onClick = onSkipOrClose) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.onboarding_action_close)
                    )
                }
            } else if (currentStepIndex < LAST_STEP_INDEX) {
                TextButton(
                    onClick = onSkipOrClose,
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
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.onboarding_action_back))
                }
            } else {
                Spacer(modifier = Modifier.width(1.dp))
            }

            Button(
                onClick = if (isLastStep) onFinish else onNext,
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

@Composable
private fun WelcomePrivacyStep(onOpenLegalDocument: (LegalDocument) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(modifier = Modifier.height(8.dp))

        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(88.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_launcher_monochrome),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(64.dp)
                )
            }
        }

        Text(
            text = stringResource(R.string.onboarding_welcome_title),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() }
        )

        Text(
            text = stringResource(R.string.onboarding_welcome_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(4.dp))

        MorselCard(verticalSpacing = 14.dp) {
            PrivacyHighlightRow(
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                },
                title = stringResource(R.string.onboarding_privacy_encrypted_title),
                summary = stringResource(R.string.onboarding_privacy_encrypted_summary)
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            PrivacyHighlightRow(
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_food),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                },
                title = stringResource(R.string.onboarding_privacy_offline_title),
                summary = stringResource(R.string.onboarding_privacy_offline_summary)
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            TextButton(
                onClick = { onOpenLegalDocument(LegalDocument.PRIVACY_POLICY) },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.legal_privacy_policy_title))
            }
            Text(
                text = "·",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(
                onClick = { onOpenLegalDocument(LegalDocument.TERMS_OF_SERVICE) },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.legal_terms_of_service_title))
            }
        }
    }
}

@Composable
private fun PrivacyHighlightRow(icon: @Composable () -> Unit, title: String, summary: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(modifier = Modifier.padding(top = 2.dp)) { icon() }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MealBalanceStep(
    highlightsEnabled: Boolean,
    sampleDescription: String,
    sampleSummary: SlotBalanceSummary?,
    is24Hour: Boolean,
    locale: Locale,
    onToggleHighlights: (Boolean) -> Unit,
    onOpenAbout: () -> Unit
) {
    val sampleTime = DateTimeFormatting.formatLocalTime(
        time = LocalTime.of(12, 30),
        is24Hour = is24Hour,
        locale = locale
    )
    val parsedItem = if (highlightsEnabled) sampleSummary?.parsedItems?.firstOrNull() else null

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = stringResource(R.string.onboarding_balance_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() }
        )

        Text(
            text = stringResource(R.string.onboarding_balance_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        // Interactive live preview using Morsel's real Meal Balance components.
        MorselCard(verticalSpacing = 10.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_food),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(EntrySlot.LUNCH.labelRes()),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (highlightsEnabled && sampleSummary != null) {
                    MiniPlateIndicator(
                        coveredSections = sampleSummary.coveredSections,
                        hasVegetables = PlateCategory.VEGETABLES in sampleSummary.coveredCategories,
                        hasFruits = PlateCategory.FRUITS in sampleSummary.coveredCategories,
                        size = 18.dp
                    )
                }
                Text(
                    text = sampleTime,
                    style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HighlightedFoodText(
                description = sampleDescription,
                parsedItem = parsedItem,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (highlightsEnabled && sampleSummary != null) {
                SlotBalanceHintRow(summary = sampleSummary, onClick = null)
            }
        }

        MorselCard(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalSpacing = 0.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 56.dp)
                    .clickable(
                        role = Role.Switch,
                        onClick = { onToggleHighlights(!highlightsEnabled) }
                    ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_meal_balance_title),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.onboarding_balance_toggle_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = highlightsEnabled,
                    onCheckedChange = null
                )
            }
        }

        TextButton(
            onClick = onOpenAbout,
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = stringResource(R.string.onboarding_balance_about_action))
        }
    }
}

@Composable
private fun MealRemindersStep(
    schedule: MealReminderSchedule,
    permissionDenied: Boolean,
    is24Hour: Boolean,
    locale: Locale,
    onToggleSlot: (MealReminderSlot, Boolean) -> Unit,
    onEditTime: (MealReminderSlot) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = stringResource(R.string.onboarding_reminders_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() }
        )

        Text(
            text = stringResource(R.string.onboarding_reminders_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        MorselCard(
            contentPadding = PaddingValues(vertical = 4.dp),
            verticalSpacing = 0.dp
        ) {
            OnboardingViewModel.ONBOARDING_REMINDER_SLOTS.forEachIndexed { index, slot ->
                if (index > 0) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
                val config = schedule.configFor(slot)
                val slotLabel = stringResource(slot.toEntrySlot().labelRes())
                val formattedTime = DateTimeFormatting.formatLocalTime(
                    time = config.time,
                    is24Hour = is24Hour,
                    locale = locale
                )
                val timeCd = stringResource(R.string.meal_notifications_row_time_cd, slotLabel, formattedTime)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 64.dp)
                        .padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(onClick = { onEditTime(slot) })
                            .semantics(mergeDescendants = true) { contentDescription = timeCd },
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = slotLabel,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = formattedTime,
                            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = config.enabled,
                        onCheckedChange = { checked -> onToggleSlot(slot, checked) },
                        modifier = Modifier.semantics {
                            contentDescription = slotLabel
                        }
                    )
                }
            }
        }

        if (permissionDenied) {
            Text(
                text = stringResource(R.string.onboarding_reminders_permission_denied),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }

        Text(
            text = stringResource(R.string.onboarding_reminders_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ReadyToBeginStep(
    isReplay: Boolean,
    canCapturePhotos: Boolean,
    supportsOnDeviceAi: Boolean,
    onLogFirstMeal: () -> Unit,
    onPlanMeals: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.onboarding_ready_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() }
        )

        Text(
            text = stringResource(
                if (isReplay) {
                    R.string.onboarding_ready_subtitle_replay
                } else {
                    R.string.onboarding_ready_subtitle
                }
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        if (!isReplay) {
            QuickStartActionCard(
                icon = {
                    Icon(
                        painter = painterResource(
                            if (canCapturePhotos) R.drawable.ic_camera else R.drawable.ic_food
                        ),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                },
                title = stringResource(R.string.onboarding_quick_log_title),
                subtitle = stringResource(
                    if (canCapturePhotos) {
                        R.string.onboarding_quick_log_subtitle_camera
                    } else {
                        R.string.onboarding_quick_log_subtitle_text
                    }
                ),
                onClick = onLogFirstMeal
            )

            QuickStartActionCard(
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_calendar_plan),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                },
                title = stringResource(R.string.onboarding_quick_plan_title),
                subtitle = stringResource(R.string.onboarding_quick_plan_subtitle),
                onClick = onPlanMeals
            )
        }

        if (supportsOnDeviceAi) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_sparkle),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.onboarding_ai_available_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickStartActionCard(icon: @Composable () -> Unit, title: String, subtitle: String, onClick: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 68.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            icon()
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun OnboardingWelcomePreview() {
    MorselTheme(dynamicColor = false) {
        OnboardingScreen(
            uiState = OnboardingUiState(),
            callbacks = OnboardingCallbacks(),
            initialPage = 0
        )
    }
}

@PreviewLightDark
@Composable
private fun OnboardingBalancePreview() {
    val sample = OnboardingUiState.DEFAULT_SAMPLE_MEAL_DESCRIPTION
    val parsed = MealBalanceParser().parseItem(sample, ItemType.FOOD)
    val summary = MealBalanceCalculator.evaluateSlot(EntrySlot.LUNCH, listOf(parsed))
    MorselTheme(dynamicColor = false) {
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
}

@PreviewLightDark
@Composable
private fun OnboardingReadyPreview() {
    MorselTheme(dynamicColor = false) {
        OnboardingScreen(
            uiState = OnboardingUiState(
                canCapturePhotos = true,
                supportsOnDeviceAi = true
            ),
            callbacks = OnboardingCallbacks(),
            initialPage = 3
        )
    }
}
