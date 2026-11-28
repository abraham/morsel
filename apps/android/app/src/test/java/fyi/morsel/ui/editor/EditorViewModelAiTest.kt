package fyi.morsel.ui.editor

import androidx.lifecycle.SavedStateHandle
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.ai.AiPreferences
import fyi.morsel.data.ai.InMemoryAiPreferencesStore
import fyi.morsel.data.ai.ItemTypeConfidence
import fyi.morsel.data.ai.PhotoAnalysisResult
import fyi.morsel.data.ai.PhotoAnalysisSuggestion
import fyi.morsel.data.ai.PhotoAnalyzer
import fyi.morsel.data.signals.AiPrefillOutcome
import fyi.morsel.data.signals.RecordingSignalEventCollector
import fyi.morsel.data.signals.SignalEventType
import fyi.morsel.ui.MainDispatcherRule
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModelAiTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var clock: MutableClock
    private lateinit var repository: EntryRepository

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-21T18:00:00Z"))
        repository = EntryRepository(
            FakeEntryDao(),
            RecordingTransactionRunner(),
            clock
        )
    }

    @Test
    fun createMode_autoPrefillsBlankDescriptionAndSuggestsMismatchedHighConfidenceType() = runTest {
        val analyzer = FakePhotoAnalyzer(
            available = true,
            handler = {
                PhotoAnalysisResult.Success(
                    PhotoAnalysisSuggestion(
                        description = "Iced matcha latte",
                        suggestedItemType = ItemType.DRINK,
                        typeConfidence = ItemTypeConfidence.HIGH
                    )
                )
            }
        )
        val viewModel = EditorViewModel(
            entryId = null,
            initialItemType = ItemType.FOOD,
            entryRepository = repository,
            photoAnalyzer = analyzer,
            aiPreferencesStore = InMemoryAiPreferencesStore(AiPreferences(autoDescribePhotos = true)),
            initialPhotoFileNames = listOf("latte.enc"),
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )

        val state = viewModel.uiState.value
        val item = state.primaryItem
        assertEquals("Iced matcha latte", item.description)
        assertEquals(ItemType.FOOD, item.itemType)
        assertEquals(ItemType.DRINK, item.suggestedItemType)
        assertNull(state.pendingDescriptionUndo)
        assertTrue(item.canAnalyzePhotos)
        assertEquals(1, analyzer.callCount)

        // Accepting the chip switches to DRINK and dismisses the suggestion.
        viewModel.onAcceptSuggestedItemType()
        assertEquals(ItemType.DRINK, viewModel.uiState.value.primaryItem.itemType)
        assertNull(viewModel.uiState.value.primaryItem.suggestedItemType)
    }

    @Test
    fun typingMidAutoAnalysis_cancelsJobAndPreservesUserText() = runTest {
        val gate = CompletableDeferred<PhotoAnalysisResult>()
        val analyzer = FakePhotoAnalyzer(available = true, handler = { gate.await() })
        val viewModel = EditorViewModel(
            entryId = null,
            entryRepository = repository,
            photoAnalyzer = analyzer,
            aiPreferencesStore = InMemoryAiPreferencesStore(AiPreferences(autoDescribePhotos = true)),
            initialPhotoFileNames = listOf("meal.enc"),
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )

        assertTrue(viewModel.uiState.value.primaryItem.isAnalyzingPhotos)

        viewModel.onDescriptionChange("Homemade ramen")
        assertFalse(viewModel.uiState.value.primaryItem.isAnalyzingPhotos)

        // Completing the deferred afterwards must never overwrite what the user typed.
        gate.complete(
            PhotoAnalysisResult.Success(
                PhotoAnalysisSuggestion("Should be ignored", ItemType.FOOD, ItemTypeConfidence.HIGH)
            )
        )
        assertEquals("Homemade ramen", viewModel.uiState.value.primaryItem.description)
    }

    @Test
    fun autoPrefill_skipsWhenDisabledInEditModeOrLowConfidenceMismatch() = runTest {
        val analyzer = FakePhotoAnalyzer(
            available = true,
            handler = {
                PhotoAnalysisResult.Success(
                    PhotoAnalysisSuggestion("Green tea", ItemType.DRINK, ItemTypeConfidence.MEDIUM)
                )
            }
        )

        // Auto-describe disabled -> does not auto-run, but manual button stays available.
        val disabledAutoVm = EditorViewModel(
            entryId = null,
            entryRepository = repository,
            photoAnalyzer = analyzer,
            aiPreferencesStore = InMemoryAiPreferencesStore(AiPreferences(autoDescribePhotos = false)),
            initialPhotoFileNames = listOf("tea.enc"),
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )
        assertEquals(0, analyzer.callCount)
        assertTrue(disabledAutoVm.uiState.value.primaryItem.canAnalyzePhotos)

        // Manual run populates description, and MEDIUM confidence mismatch does NOT show suggestion chip.
        disabledAutoVm.describePhotos()
        assertEquals(1, analyzer.callCount)
        assertEquals("Green tea", disabledAutoVm.uiState.value.primaryItem.description)
        assertNull(disabledAutoVm.uiState.value.primaryItem.suggestedItemType)

        // Edit mode never auto-runs on existing items even when autoDescribePhotos is true.
        val entryId = repository.createEntry(
            items = listOf(NewItemInput(description = "Existing salad", photoFileNames = listOf("salad.enc")))
        )
        val editVm = EditorViewModel(
            entryId = entryId,
            entryRepository = repository,
            photoAnalyzer = analyzer,
            aiPreferencesStore = InMemoryAiPreferencesStore(AiPreferences(autoDescribePhotos = true)),
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )
        assertEquals(1, analyzer.callCount)
        assertEquals("Existing salad", editVm.uiState.value.primaryItem.description)
        assertTrue(editVm.uiState.value.primaryItem.canAnalyzePhotos)
    }

    @Test
    fun manualDescribe_replacesExistingTextWithUndoAndSurfacesErrorsWithoutOverwriting() = runTest {
        var nextResult: PhotoAnalysisResult = PhotoAnalysisResult.Success(
            PhotoAnalysisSuggestion("Caesar salad with croutons", ItemType.FOOD, ItemTypeConfidence.HIGH)
        )
        val analyzer = FakePhotoAnalyzer(available = true, handler = { nextResult })
        val viewModel = EditorViewModel(
            entryId = null,
            entryRepository = repository,
            photoAnalyzer = analyzer,
            aiPreferencesStore = InMemoryAiPreferencesStore(AiPreferences(autoDescribePhotos = false)),
            initialPhotoFileNames = listOf("salad.enc"),
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )

        viewModel.onDescriptionChange("Lunch")
        viewModel.describePhotos()

        assertEquals("Caesar salad with croutons", viewModel.uiState.value.primaryItem.description)
        assertNotNull(viewModel.uiState.value.pendingDescriptionUndo)
        assertEquals("Lunch", viewModel.uiState.value.pendingDescriptionUndo?.previousDescription)

        viewModel.undoDescriptionReplace()
        assertEquals("Lunch", viewModel.uiState.value.primaryItem.description)
        assertNull(viewModel.uiState.value.pendingDescriptionUndo)

        // Manual NoFoodDetected surfaces an inline error without clobbering existing text.
        nextResult = PhotoAnalysisResult.NoFoodDetected
        viewModel.describePhotos()
        assertEquals("Lunch", viewModel.uiState.value.primaryItem.description)
        assertEquals(PhotoAnalysisError.NoFoodDetected, viewModel.uiState.value.primaryItem.photoAnalysisError)

        // Manual failure surfaces Failed error while preserving text.
        nextResult = PhotoAnalysisResult.Failed
        viewModel.describePhotos()
        assertEquals("Lunch", viewModel.uiState.value.primaryItem.description)
        assertEquals(PhotoAnalysisError.Failed, viewModel.uiState.value.primaryItem.photoAnalysisError)
    }

    @Test
    fun aiPhotoAnalysis_recordsGeneratedCancelledOutcomeAndTypeSuggestionSignals() = runTest {
        val signals = RecordingSignalEventCollector()
        val pending = CompletableDeferred<PhotoAnalysisResult>()
        val analyzer = FakePhotoAnalyzer(available = true) { pending.await() }
        val viewModel = EditorViewModel(
            entryId = null,
            initialItemType = ItemType.FOOD,
            entryRepository = repository,
            photoAnalyzer = analyzer,
            aiPreferencesStore = InMemoryAiPreferencesStore(AiPreferences(autoDescribePhotos = true)),
            initialPhotoFileNames = listOf("a.enc"),
            clock = clock,
            savedStateHandle = SavedStateHandle(),
            signalEventCollector = signals
        )

        // Cancel auto-prefill by typing -> AI_PREFILL_CANCELLED with cancelledByTyping = true.
        clock.advance(Duration.ofMillis(750))
        viewModel.onDescriptionChange("Iced matcha")
        val cancelledByTyping = signals.recorded.single()
        assertEquals(SignalEventType.AI_PREFILL_CANCELLED, cancelledByTyping.eventType)
        assertEquals(750L, cancelledByTyping.durationMs)
        assertEquals(true, cancelledByTyping.boolFlag)

        // Manual describe -> AI_PREFILL_GENERATED, accept type chip -> AI_TYPE_SUGGESTION_OUTCOME,
        // edit description and save -> ENTRY_SAVED + AI_PREFILL_OUTCOME(AI_EDITED).
        val generatedAnalyzer = FakePhotoAnalyzer(available = true) {
            clock.advance(Duration.ofMillis(1_200))
            PhotoAnalysisResult.Success(
                PhotoAnalysisSuggestion(
                    description = "Iced matcha latte",
                    suggestedItemType = ItemType.DRINK,
                    typeConfidence = ItemTypeConfidence.HIGH
                )
            )
        }
        val secondSignals = RecordingSignalEventCollector()
        val vm2 = EditorViewModel(
            entryId = null,
            initialItemType = ItemType.FOOD,
            entryRepository = repository,
            photoAnalyzer = generatedAnalyzer,
            aiPreferencesStore = InMemoryAiPreferencesStore(AiPreferences(autoDescribePhotos = false)),
            initialPhotoFileNames = listOf("b.enc", "c.enc"),
            clock = clock,
            savedStateHandle = SavedStateHandle(),
            signalEventCollector = secondSignals
        )
        vm2.describePhotos()
        vm2.onAcceptSuggestedItemType()
        vm2.onDescriptionChange("Iced oat matcha latte")
        vm2.save()

        assertEquals(
            listOf(
                SignalEventType.AI_PREFILL_GENERATED,
                SignalEventType.AI_TYPE_SUGGESTION_OUTCOME,
                SignalEventType.ENTRY_SAVED,
                SignalEventType.AI_PREFILL_OUTCOME
            ),
            secondSignals.recorded.map { it.eventType }
        )
        assertEquals(1_200L, secondSignals.recorded[0].durationMs)
        assertEquals(2, secondSignals.recorded[0].countValue)
        assertEquals(false, secondSignals.recorded[0].boolFlag)
        assertEquals(ItemType.DRINK, secondSignals.recorded[1].itemType)
        assertEquals(true, secondSignals.recorded[1].boolFlag)
        assertEquals(AiPrefillOutcome.AI_EDITED, secondSignals.recorded[3].aiPrefillOutcome)
        assertEquals(false, secondSignals.recorded[3].boolFlag)
    }

    private class FakePhotoAnalyzer(
        private val available: Boolean,
        private val handler: suspend () -> PhotoAnalysisResult
    ) : PhotoAnalyzer {
        var callCount: Int = 0

        override suspend fun isAvailable(): Boolean = available

        override suspend fun analyze(photoFileNames: List<String>, locale: Locale): PhotoAnalysisResult {
            callCount += 1
            return handler()
        }

        override fun unload() = Unit
        override suspend fun unloadAndAwait() = Unit
    }
}
