package fyi.morsel.ui.editor

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.ItemRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.ai.AiPreferences
import fyi.morsel.data.ai.InMemoryAiPreferencesStore
import fyi.morsel.data.ai.ItemTypeConfidence
import fyi.morsel.data.ai.PhotoAnalysisResult
import fyi.morsel.data.ai.PhotoAnalysisSuggestion
import fyi.morsel.data.ai.PhotoAnalyzer
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun enableAccessibilityChecks() {
        // Runs Google's Accessibility Test Framework on every interaction (labels, touch targets, contrast).
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun typing_doesNotReRegisterPhotoPickerLauncher() {
        val registry = RecordingActivityResultRegistry()
        val now = Instant.parse("2026-11-21T12:00:00Z")
        var uiState by mutableStateOf(EditorUiState(isEditMode = false, isLoading = false, consumedAt = now))

        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides object : ActivityResultRegistryOwner {
                    override val activityResultRegistry: ActivityResultRegistry = registry
                }
            ) {
                MorselTheme(dynamicColor = false) {
                    EditorScreen(
                        uiState = uiState,
                        clock = Clock.fixed(now, ZoneOffset.UTC),
                        zoneId = ZoneOffset.UTC,
                        imageLoader = null,
                        canAddFromCamera = false,
                        onItemTypeChange = { uiState = uiState.copy(itemType = it) },
                        onDescriptionChange = { uiState = uiState.copy(description = it) },
                        onConsumedAtChange = {},
                        onAddFromCamera = {},
                        onAddFromGallery = {},
                        onRemovePhoto = {},
                        onEditLocation = {},
                        onRemoveLocation = {},
                        onSave = {},
                        onDelete = {},
                        onDiscardAndNavigateBack = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Choose photo").performClick()
        // Each keystroke recomposes EditorScreen with new state.
        composeRule.onNodeWithText("What did you eat?").performTextInput("Pad thai")
        composeRule.onNodeWithText("Choose photo").performClick()

        // A launcher re-registered during recomposition launches with a different contract instance.
        assertEquals(2, registry.launchedContracts.size)
        assertSame(registry.launchedContracts[0], registry.launchedContracts[1])
    }

    @Test
    fun connectedTypeButtons_switchBetweenFoodAndDrinkWhilePreservingText() {
        val now = Instant.parse("2026-11-21T12:00:00Z")
        var uiState by mutableStateOf(
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                itemType = ItemType.FOOD,
                description = "Matcha",
                consumedAt = now
            )
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                EditorScreen(
                    uiState = uiState,
                    clock = Clock.fixed(now, ZoneOffset.UTC),
                    zoneId = ZoneOffset.UTC,
                    imageLoader = null,
                    canAddFromCamera = false,
                    onItemTypeChange = { uiState = uiState.copy(itemType = it) },
                    onDescriptionChange = { uiState = uiState.copy(description = it) },
                    onConsumedAtChange = {},
                    onAddFromCamera = {},
                    onAddFromGallery = {},
                    onRemovePhoto = {},
                    onEditLocation = {},
                    onRemoveLocation = {},
                    onSave = {},
                    onDelete = {},
                    onDiscardAndNavigateBack = {}
                )
            }
        }

        composeRule.onNodeWithText("Food").assertIsOn()
        composeRule.onNodeWithText("Drink").assertIsOff()
        composeRule.onNodeWithText("What did you eat?").assertIsDisplayed()
        composeRule.onNodeWithText("Eaten at").assertIsDisplayed()

        composeRule.onNodeWithText("Drink").performClick()
        composeRule.onNodeWithText("Food").assertIsOff()
        composeRule.onNodeWithText("Drink").assertIsOn()
        composeRule.onNodeWithText("What did you drink?").assertIsDisplayed()
        composeRule.onNodeWithText("Drunk at").assertIsDisplayed()
        composeRule.onNodeWithText("Matcha").assertIsDisplayed()
        assertEquals(ItemType.DRINK, uiState.itemType)
    }

    @Test
    fun aiControls_describePhotoTypeSuggestionAndUndoMeetAccessibilityChecks() {
        val now = Instant.parse("2026-11-21T12:00:00Z")
        var uiState by mutableStateOf(
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                itemType = ItemType.FOOD,
                description = "My snack",
                consumedAt = now,
                photoFileNames = listOf("drink.enc"),
                canAnalyzePhotos = true
            )
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                EditorScreen(
                    uiState = uiState,
                    clock = Clock.fixed(now, ZoneOffset.UTC),
                    zoneId = ZoneOffset.UTC,
                    imageLoader = null,
                    canAddFromCamera = false,
                    onItemTypeChange = { uiState = uiState.copy(itemType = it, suggestedItemType = null) },
                    onDescriptionChange = { uiState = uiState.copy(description = it) },
                    onConsumedAtChange = {},
                    onAddFromCamera = {},
                    onAddFromGallery = {},
                    onRemovePhoto = {},
                    onEditLocation = {},
                    onRemoveLocation = {},
                    onSave = {},
                    onDelete = {},
                    onDiscardAndNavigateBack = {},
                    onDescribePhotos = {
                        uiState = uiState.copy(
                            description = "Iced matcha latte",
                            suggestedItemType = ItemType.DRINK,
                            pendingDescriptionUndo = DescriptionUndoEvent(1L, "My snack")
                        )
                    },
                    onAcceptSuggestedItemType = {
                        uiState = uiState.copy(itemType = ItemType.DRINK, suggestedItemType = null)
                    },
                    onDismissSuggestedItemType = {
                        uiState = uiState.copy(suggestedItemType = null)
                    },
                    onUndoDescriptionReplace = {
                        uiState = uiState.copy(description = "My snack", pendingDescriptionUndo = null)
                    },
                    onDismissDescriptionUndo = {
                        uiState = uiState.copy(pendingDescriptionUndo = null)
                    }
                )
            }
        }

        // Manual "Describe photo" updates text, shows type suggestion chip and Undo snackbar.
        composeRule.onNodeWithText("Describe photo").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Iced matcha latte").assertIsDisplayed()
        composeRule.onNodeWithText("Looks like a drink · Switch to Drink").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Drink").assertIsOn()
        composeRule.onNodeWithText("Looks like a drink · Switch to Drink").assertDoesNotExist()

        // Undo snackbar restores previous description.
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("My snack").assertIsDisplayed()

        // Dismissing a type suggestion hides it without changing itemType.
        uiState = uiState.copy(suggestedItemType = ItemType.FOOD)
        composeRule.onNodeWithContentDescription("Dismiss suggestion").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Drink").assertIsOn()
        composeRule.onNodeWithText("Looks like food · Switch to Food").assertDoesNotExist()
    }

    @Test
    fun editorViewModelWithFakeAnalyzer_autoPrefillsAndCancelsOnUserTyping() {
        val now = Instant.parse("2026-11-21T12:00:00Z")
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MorselDatabase::class.java
        ).build()
        try {
            val repository = ItemRepository(database.itemDao(), RoomTransactionRunner(database), clock)
            val gate = CompletableDeferred<PhotoAnalysisResult>()
            val analyzer = object : PhotoAnalyzer {
                override suspend fun isAvailable(): Boolean = true
                override suspend fun analyze(photoFileNames: List<String>, locale: Locale): PhotoAnalysisResult =
                    gate.await()
                override fun unload() = Unit
                override suspend fun unloadAndAwait() = Unit
            }
            val viewModel = EditorViewModel(
                itemId = null,
                initialItemType = ItemType.FOOD,
                itemRepository = repository,
                photoAnalyzer = analyzer,
                aiPreferencesStore = InMemoryAiPreferencesStore(AiPreferences(autoDescribePhotos = true)),
                initialPhotoFileNames = listOf("capture.enc"),
                clock = clock,
                savedStateHandle = SavedStateHandle()
            )

            composeRule.setContent {
                MorselTheme(dynamicColor = false) {
                    val state by viewModel.uiState.collectAsStateWithLifecycle()
                    EditorScreen(
                        uiState = state,
                        clock = clock,
                        zoneId = ZoneOffset.UTC,
                        imageLoader = null,
                        canAddFromCamera = false,
                        onItemTypeChange = viewModel::onItemTypeChange,
                        onDescriptionChange = viewModel::onDescriptionChange,
                        onConsumedAtChange = viewModel::onConsumedAtChange,
                        onAddFromCamera = {},
                        onAddFromGallery = {},
                        onRemovePhoto = viewModel::onRemovePhoto,
                        onEditLocation = {},
                        onRemoveLocation = {},
                        onSave = viewModel::save,
                        onDelete = viewModel::delete,
                        onDiscardAndNavigateBack = {},
                        onDescribePhotos = viewModel::describePhotos,
                        onCancelPhotoAnalysis = viewModel::cancelPhotoAnalysis,
                        onAcceptSuggestedItemType = viewModel::onAcceptSuggestedItemType,
                        onDismissSuggestedItemType = viewModel::onDismissSuggestedItemType,
                        onUndoDescriptionReplace = viewModel::undoDescriptionReplace,
                        onDismissDescriptionUndo = viewModel::dismissDescriptionUndo
                    )
                }
            }

            composeRule.onNodeWithText("Analyzing photo…").assertIsDisplayed()

            // Typing immediately cancels in-flight auto-prefill so user text is preserved.
            composeRule.onNodeWithText("What did you eat?").performTextInput("Avocado toast")
            composeRule.onNodeWithText("Analyzing photo…").assertDoesNotExist()
            gate.complete(
                PhotoAnalysisResult.Success(
                    PhotoAnalysisSuggestion("Ignored AI output", ItemType.DRINK, ItemTypeConfidence.HIGH)
                )
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Avocado toast").assertIsDisplayed()
            composeRule.onNodeWithText("Looks like a drink · Switch to Drink").assertDoesNotExist()
        } finally {
            database.close()
        }
    }
}

private class RecordingActivityResultRegistry : ActivityResultRegistry() {
    val launchedContracts = mutableListOf<ActivityResultContract<*, *>>()

    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?
    ) {
        launchedContracts += contract
    }
}
