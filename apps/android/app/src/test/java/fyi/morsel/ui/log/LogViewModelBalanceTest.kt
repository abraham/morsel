package fyi.morsel.ui.log

import androidx.lifecycle.SavedStateHandle
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.ai.MealBalanceAiParser
import fyi.morsel.data.ai.MealBalanceAiResult
import fyi.morsel.data.balance.DayBalanceTier
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalanceOverrides
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.PlateSection
import fyi.morsel.data.balance.SlotBalanceStatus
import fyi.morsel.ui.MainDispatcherRule
import fyi.morsel.ui.editor.EditorViewModel
import fyi.morsel.ui.plan.PlanMealViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LogViewModelBalanceTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun logViewModel_populatesDayAndSlotBalancesAndHonorsHighlightsPreferenceToggle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = MutableClock(Instant.parse("2026-11-23T12:30:00Z"), ZoneOffset.UTC)
        val today = LocalDate.of(2026, 11, 23)
        val entryDao = FakeEntryDao()
        val plannedDao = FakePlannedEntryDao(entryDao)
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(entryDao, txRunner, clock)
        val plannedRepo = PlannedEntryRepository(plannedDao, entryRepo, txRunner, clock)
        val prefsStore = InMemoryMealBalancePreferencesStore()
        val engine = MealBalanceEngine(computationDispatcher = dispatcher)

        val breakfastId = entryRepo.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = Instant.parse("2026-11-23T08:00:00Z"),
            items = listOf(
                NewItemInput(ItemType.FOOD, description = "Oatmeal, blueberries, strawberries, and walnuts"),
                NewItemInput(ItemType.DRINK, description = "Black coffee")
            )
        )
        val planId = plannedRepo.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.DINNER,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Salmon and broccoli"))
        ).plannedEntryIds.single()

        val vm = LogViewModel(
            entryRepository = entryRepo,
            plannedEntryRepository = plannedRepo,
            mealBalanceEngine = engine,
            mealBalancePreferencesStore = prefsStore,
            clock = clock,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US,
            computationDispatcher = dispatcher
        )
        val collectJob = backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()

        val todaySection = vm.uiState.value.daySections.single { it.date == today }
        assertEquals(DayBalanceTier.BALANCED, todaySection.dayBalance?.tier)
        assertEquals(SlotBalanceStatus.BALANCED, todaySection.entryBalances[breakfastId]?.status)
        assertEquals(SlotBalanceStatus.PARTIAL, todaySection.plannedBalances[planId]?.status)
        assertEquals(setOf(PlateSection.WHOLE_GRAINS), todaySection.plannedBalances[planId]?.missingSections)

        // Filtering to Drinks preserves full-day balance while showing drink highlights.
        vm.onFilterChange(ItemType.DRINK)
        advanceUntilIdle()
        val filteredToday = vm.uiState.value.daySections.single { it.date == today }
        assertEquals(DayBalanceTier.BALANCED, filteredToday.dayBalance?.tier)

        // Turning off Meal balance highlights clears balance overlays cleanly.
        prefsStore.setHighlightsEnabled(false)
        advanceUntilIdle()
        val disabledToday = vm.uiState.value.daySections.single { it.date == today }
        assertNull(disabledToday.dayBalance)
        assertTrue(disabledToday.entryBalances.isEmpty())
        assertTrue(disabledToday.plannedBalances.isEmpty())

        collectJob.cancel()
    }

    @Test
    fun editorAndPlanMealViewModels_emitDebouncedLiveBalancePreviewAndRespectToggle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = MutableClock(Instant.parse("2026-11-23T12:00:00Z"), ZoneOffset.UTC)
        val entryDao = FakeEntryDao()
        val plannedDao = FakePlannedEntryDao(entryDao)
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(entryDao, txRunner, clock)
        val plannedRepo = PlannedEntryRepository(plannedDao, entryRepo, txRunner, clock)
        val prefsStore = InMemoryMealBalancePreferencesStore()
        val engine = MealBalanceEngine(computationDispatcher = dispatcher)

        val editorVm = EditorViewModel(
            entryId = null,
            initialSlot = EntrySlot.LUNCH,
            entryRepository = entryRepo,
            clock = clock,
            savedStateHandle = SavedStateHandle(),
            mealBalanceEngine = engine,
            mealBalancePreferencesStore = prefsStore,
            computationDispatcher = dispatcher
        )
        editorVm.onDescriptionChange("Salmon, quinoa, and spinach")
        advanceTimeBy(150L)
        advanceUntilIdle()
        assertNotNull(editorVm.uiState.value.liveBalanceSummary)
        assertEquals(SlotBalanceStatus.BALANCED, editorVm.uiState.value.liveBalanceSummary?.status)

        val planVm = PlanMealViewModel(
            plannedEntryId = null,
            initialDate = LocalDate.of(2026, 11, 23),
            initialSlot = EntrySlot.DINNER,
            plannedEntryRepository = plannedRepo,
            mealBalanceEngine = engine,
            mealBalancePreferencesStore = prefsStore,
            clock = clock,
            zoneId = ZoneOffset.UTC,
            computationDispatcher = dispatcher
        )
        planVm.onItemDescriptionChange(0, "Chicken and broccoli")
        advanceTimeBy(150L)
        advanceUntilIdle()
        assertEquals(SlotBalanceStatus.PARTIAL, planVm.uiState.value.liveBalanceSummary?.status)
        assertEquals(setOf(PlateSection.WHOLE_GRAINS), planVm.uiState.value.liveBalanceSummary?.missingSections)

        // Disabling highlights clears both live previews.
        prefsStore.setHighlightsEnabled(false)
        advanceUntilIdle()
        assertNull(editorVm.uiState.value.liveBalanceSummary)
        assertNull(planVm.uiState.value.liveBalanceSummary)
    }

    @Test
    fun logViewModel_appliesManualPhraseOverridesResetsAndRunsGemmaAnalysis() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = MutableClock(Instant.parse("2026-11-23T12:30:00Z"), ZoneOffset.UTC)
        val today = LocalDate.of(2026, 11, 23)
        val entryDao = FakeEntryDao()
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(entryDao, txRunner, clock)
        val overrideRepo = MealBalanceOverrideRepository(FakeMealBalanceDao(), txRunner, clock)
        val engine = MealBalanceEngine(computationDispatcher = dispatcher)
        val fakeAi = object : MealBalanceAiParser {
            override suspend fun isAvailable(): Boolean = true
            override suspend fun parse(description: String, itemType: ItemType): MealBalanceAiResult =
                MealBalanceAiResult.Success(
                    listOf(
                        ParsedFoodSpan(
                            startIndex = 0,
                            endIndex = description.length,
                            text = description,
                            normalizedPhrase = description.lowercase(),
                            categories = listOf(PlateCategory.VEGETABLES, PlateCategory.HEALTHY_PROTEIN),
                            source = ParseSource.ON_DEVICE_AI
                        )
                    )
                )
        }

        val lunchId = entryRepo.createEntry(
            slot = EntrySlot.LUNCH,
            consumedAt = Instant.parse("2026-11-23T12:00:00Z"),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Toast, spinach, and chicken"))
        )
        val dinnerId = entryRepo.createEntry(
            slot = EntrySlot.DINNER,
            consumedAt = Instant.parse("2026-11-23T18:00:00Z"),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Grandma's mystery stew"))
        )

        val vm = LogViewModel(
            entryRepository = entryRepo,
            mealBalanceEngine = engine,
            mealBalanceOverrideRepository = overrideRepo,
            mealBalanceAiParser = fakeAi,
            clock = clock,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US,
            computationDispatcher = dispatcher
        )
        val collectJob = backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()

        assertTrue(vm.uiState.value.canAnalyzeBalanceWithGemma)
        val initialLunch = vm.uiState.value.daySections.single().entryBalances.getValue(lunchId)
        assertEquals(SlotBalanceStatus.PARTIAL, initialLunch.status)

        // Personal phrase override turns "Toast" into WHOLE_GRAINS -> Lunch becomes BALANCED.
        val lunchItem = initialLunch.parsedItems.single()
        val toastSpan = lunchItem.spans.first { it.text == "Toast" }
        vm.applyBalanceSpanOverride(
            isPlanned = false,
            item = lunchItem,
            startIndex = toastSpan.startIndex,
            endIndex = toastSpan.endIndex,
            phrase = toastSpan.text,
            categories = listOf(PlateCategory.WHOLE_GRAINS),
            rememberForPhrase = true
        )
        advanceUntilIdle()
        val updatedLunch = vm.uiState.value.daySections.single().entryBalances.getValue(lunchId)
        assertEquals(SlotBalanceStatus.BALANCED, updatedLunch.status)

        // Running Gemma analysis classifies the mystery stew and persists ON_DEVICE_AI override.
        val initialDinner = vm.uiState.value.daySections.single().entryBalances.getValue(dinnerId)
        assertEquals(SlotBalanceStatus.UNCLASSIFIED, initialDinner.status)
        vm.analyzeSlotBalanceWithGemma(isPlanned = false, items = initialDinner.parsedItems)
        advanceUntilIdle()
        val analyzedDinner = vm.uiState.value.daySections.single().entryBalances.getValue(dinnerId)
        assertEquals(SlotBalanceStatus.PARTIAL, analyzedDinner.status)
        assertEquals(
            setOf(PlateSection.VEGETABLES_AND_FRUITS, PlateSection.HEALTHY_PROTEIN),
            analyzedDinner.coveredSections
        )

        collectJob.cancel()
    }

    @Test
    fun zoomUndoAndAiStatusChanges_reuseProjectedSectionsAndNewEntriesParseOnlyNewItems() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = MutableClock(Instant.parse("2026-11-23T12:30:00Z"), ZoneOffset.UTC)
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(FakeEntryDao(), txRunner, clock)
        val parsedDescriptions = ArrayList<String>()
        val recordingParser = object : MealBalanceParser() {
            override fun parseItem(
                description: String,
                itemType: ItemType,
                itemId: Long?,
                overrides: MealBalanceOverrides
            ): ParsedItemBalance {
                parsedDescriptions += description
                return super.parseItem(description, itemType, itemId, overrides)
            }
        }
        val vm = LogViewModel(
            entryRepository = entryRepo,
            mealBalanceEngine = MealBalanceEngine(
                computationDispatcher = dispatcher,
                initialParser = recordingParser
            ),
            mealBalanceOverrideRepository = MealBalanceOverrideRepository(FakeMealBalanceDao(), txRunner, clock),
            mealBalanceAiParser = object : MealBalanceAiParser {
                override suspend fun isAvailable(): Boolean = true
                override suspend fun parse(description: String, itemType: ItemType) = MealBalanceAiResult.Failed
            },
            clock = clock,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US,
            computationDispatcher = dispatcher
        )
        entryRepo.createEntry(items = listOf(NewItemInput(ItemType.FOOD, description = "Salmon and broccoli")))
        val collectJob = backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()
        val before = vm.uiState.value
        assertEquals(listOf("Salmon and broccoli"), parsedDescriptions)

        vm.onZoomLevelChange(CalendarZoomLevel.WEEK)
        vm.onPlanBatchCreated(batchId = "batch", count = 1)
        vm.analyzeSlotBalanceWithGemma(
            isPlanned = false,
            items = before.daySections.single().entryBalances.values.single().parsedItems
        )
        advanceUntilIdle()

        val after = vm.uiState.value
        assertEquals(CalendarZoomLevel.WEEK, after.zoomLevel)
        assertNotNull(after.pendingPlanUndo)
        assertTrue(after.gemmaBalanceError)
        assertSame(before.daySections, after.daySections)
        assertSame(before.weekSections, after.weekSections)
        assertSame(before.monthSections, after.monthSections)

        entryRepo.createEntry(items = listOf(NewItemInput(ItemType.FOOD, description = "Oatmeal")))
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.daySections.single().entryBalances.size)
        assertEquals(listOf("Salmon and broccoli", "Oatmeal"), parsedDescriptions)

        collectJob.cancel()
    }
}
