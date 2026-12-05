package fyi.morsel.ui.onboarding

import fyi.morsel.data.ai.NpuCapability
import fyi.morsel.data.ai.NpuCapabilityDetector
import fyi.morsel.data.ai.NpuVendor
import fyi.morsel.data.ai.UnsupportedReason
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.PlateSection
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.notifications.MealAlarmClient
import fyi.morsel.data.notifications.MealReminderScheduler
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.onboarding.InMemoryOnboardingPreferencesStore
import fyi.morsel.data.onboarding.OnboardingGateResolver
import fyi.morsel.data.onboarding.OnboardingGateState
import fyi.morsel.data.onboarding.OnboardingPreferences
import fyi.morsel.data.onboarding.OnboardingPreferencesStore
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val fixedInstant = Instant.parse("2026-11-23T23:30:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun init_parsesSampleMealAndDetectsSupportedNpu() = runTest(testDispatcher) {
        val supportedDetector = object : NpuCapabilityDetector {
            override suspend fun detect(): NpuCapability = NpuCapability.Supported(
                vendor = NpuVendor.GOOGLE_TENSOR,
                socModel = "Tensor G5",
                displayName = "Tensor G5",
                artifactId = "gemma-4-e2b"
            )
        }
        val viewModel = OnboardingViewModel(
            isReplay = false,
            npuCapabilityDetector = supportedDetector,
            clock = fixedClock,
            computationDispatcher = testDispatcher
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.supportsOnDeviceAi)
        assertNotNull(state.sampleSlotSummary)
        assertEquals(PlateSection.entries.toSet(), state.sampleSlotSummary!!.coveredSections)
        collector.cancel()
    }

    @Test
    fun unsupportedNpu_leavesSupportsOnDeviceAiFalse() = runTest(testDispatcher) {
        val unsupportedDetector = object : NpuCapabilityDetector {
            override suspend fun detect(): NpuCapability =
                NpuCapability.Unsupported(socModel = null, reason = UnsupportedReason.UNSUPPORTED_SOC)
        }
        val viewModel = OnboardingViewModel(
            isReplay = false,
            npuCapabilityDetector = unsupportedDetector,
            clock = fixedClock,
            computationDispatcher = testDispatcher
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.supportsOnDeviceAi)
        collector.cancel()
    }

    @Test
    fun togglingMealBalanceHighlights_persistsAndUpdatesUiState() = runTest(testDispatcher) {
        val balancePrefs = InMemoryMealBalancePreferencesStore()
        val viewModel = OnboardingViewModel(
            isReplay = false,
            mealBalancePreferencesStore = balancePrefs,
            clock = fixedClock,
            computationDispatcher = testDispatcher
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.mealBalanceHighlightsEnabled)

        viewModel.onToggleMealBalanceHighlights(false)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.mealBalanceHighlightsEnabled)
        assertFalse(balancePrefs.getPreferences().highlightsEnabled)

        viewModel.onToggleMealBalanceHighlights(true)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.mealBalanceHighlightsEnabled)
        collector.cancel()
    }

    @Test
    fun reminderPermissionAndTimeUpdates_persistAndRescheduleSafely() = runTest(testDispatcher) {
        val reminderStore = InMemoryMealReminderStore()
        val scheduledSlots = mutableListOf<MealReminderSlot>()
        val alarmClient = object : MealAlarmClient {
            override fun canScheduleExactAlarms(): Boolean = false
            override fun scheduleInexact(slot: MealReminderSlot, triggerAtMillis: Long) {
                scheduledSlots += slot
            }
            override fun scheduleExact(slot: MealReminderSlot, triggerAtMillis: Long) {
                scheduledSlots += slot
            }
            override fun cancelAlarm(slot: MealReminderSlot) = Unit
            override fun cancelNotification(slot: MealReminderSlot) = Unit
        }
        val scheduler = MealReminderScheduler(
            store = reminderStore,
            alarmClient = alarmClient,
            hasFoodConsumedBetween = { _, _ -> false },
            clock = fixedClock
        )
        val viewModel = OnboardingViewModel(
            isReplay = false,
            mealReminderStore = reminderStore,
            mealReminderScheduler = scheduler,
            clock = fixedClock,
            computationDispatcher = testDispatcher
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        advanceUntilIdle()

        // Without runtime permission, enabling asks for permission without enabling yet.
        assertTrue(
            viewModel.onToggleReminderSlot(MealReminderSlot.BREAKFAST, enabled = true, hasRuntimePermission = false)
        )
        assertFalse(reminderStore.getSchedule().configFor(MealReminderSlot.BREAKFAST).enabled)

        // Declining keeps slot disabled and surfaces polite permission note.
        viewModel.onNotificationPermissionResult(granted = false)
        advanceUntilIdle()
        assertFalse(reminderStore.getSchedule().configFor(MealReminderSlot.BREAKFAST).enabled)
        assertTrue(viewModel.uiState.value.notificationPermissionDenied)

        // Retrying and granting enables slot, clears warning, and schedules alarm.
        assertTrue(viewModel.onToggleReminderSlot(MealReminderSlot.LUNCH, enabled = true, hasRuntimePermission = false))
        viewModel.onNotificationPermissionResult(granted = true)
        advanceUntilIdle()
        assertTrue(reminderStore.getSchedule().configFor(MealReminderSlot.LUNCH).enabled)
        assertFalse(viewModel.uiState.value.notificationPermissionDenied)
        assertTrue(MealReminderSlot.LUNCH in scheduledSlots)

        // Customizing time persists and reschedules enabled slot.
        val updatedTime = LocalTime.of(12, 45)
        viewModel.onSetReminderTime(MealReminderSlot.LUNCH, updatedTime)
        advanceUntilIdle()
        assertEquals(updatedTime, reminderStore.getSchedule().configFor(MealReminderSlot.LUNCH).time)
        collector.cancel()
    }

    @Test
    fun completeOnboarding_persistsFirstRunAndDoesNotOverwriteInReplayMode() = runTest(testDispatcher) {
        val prefsStore = InMemoryOnboardingPreferencesStore()
        val resolver = OnboardingGateResolver(
            preferencesStore = prefsStore,
            hasExistingUserData = { false },
            clock = fixedClock,
            ioDispatcher = testDispatcher
        )
        resolver.resolve()
        assertEquals(OnboardingGateState.SHOW_ONBOARDING, resolver.state.value)

        val firstRunEvents = mutableListOf<OnboardingEvent>()
        val firstRunVm = OnboardingViewModel(
            isReplay = false,
            onboardingPreferencesStore = prefsStore,
            onboardingGateResolver = resolver,
            clock = fixedClock,
            computationDispatcher = testDispatcher
        )
        val firstRunCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            firstRunVm.events.collect { firstRunEvents += it }
        }
        val firstRunStateCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            firstRunVm.uiState.collect {}
        }
        firstRunVm.completeOnboarding(OnboardingFinishAction.LOG_FIRST_MEAL)
        // Duplicate taps while completing must not emit a second event.
        firstRunVm.completeOnboarding(OnboardingFinishAction.PLAN_MEAL)
        advanceUntilIdle()

        assertEquals(listOf(OnboardingEvent.Completed(OnboardingFinishAction.LOG_FIRST_MEAL)), firstRunEvents)
        assertTrue(firstRunVm.uiState.value.isCompleting)
        assertEquals(OnboardingGateState.COMPLETED, resolver.state.value)
        assertEquals(fixedInstant.toEpochMilli(), prefsStore.getPreferences().completedAtEpochMillis)
        firstRunCollector.cancel()
        firstRunStateCollector.cancel()

        // Replay mode emits event without overwriting persisted completion timestamp.
        val laterClock = Clock.fixed(fixedInstant.plusSeconds(3600), ZoneOffset.UTC)
        val replayEvents = mutableListOf<OnboardingEvent>()
        val replayVm = OnboardingViewModel(
            isReplay = true,
            onboardingPreferencesStore = prefsStore,
            onboardingGateResolver = resolver,
            clock = laterClock,
            computationDispatcher = testDispatcher
        )
        val replayCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            replayVm.events.collect { replayEvents += it }
        }
        replayVm.completeOnboarding(OnboardingFinishAction.OPEN_LOG)
        advanceUntilIdle()

        assertEquals(listOf(OnboardingEvent.Completed(OnboardingFinishAction.OPEN_LOG)), replayEvents)
        assertEquals(fixedInstant.toEpochMilli(), prefsStore.getPreferences().completedAtEpochMillis)
        replayCollector.cancel()
    }

    @Test
    fun completeOnboarding_stillEmitsEventWhenPreferenceWriteFails() = runTest(testDispatcher) {
        val failingStore = object : OnboardingPreferencesStore {
            override val preferences: StateFlow<OnboardingPreferences> = MutableStateFlow(OnboardingPreferences())
            override suspend fun getPreferences(): OnboardingPreferences = OnboardingPreferences()
            override suspend fun markCompleted(version: Int, completedAtEpochMillis: Long): OnboardingPreferences =
                throw IOException("disk full")

            override suspend fun clear(): OnboardingPreferences = OnboardingPreferences()
        }
        val events = mutableListOf<OnboardingEvent>()
        val viewModel = OnboardingViewModel(
            isReplay = false,
            onboardingPreferencesStore = failingStore,
            clock = fixedClock,
            computationDispatcher = testDispatcher
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }

        viewModel.completeOnboarding(OnboardingFinishAction.OPEN_LOG)
        advanceUntilIdle()

        assertEquals(listOf(OnboardingEvent.Completed(OnboardingFinishAction.OPEN_LOG)), events)
        collector.cancel()
    }
}
