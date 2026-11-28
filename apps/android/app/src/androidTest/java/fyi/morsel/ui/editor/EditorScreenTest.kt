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
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.Preparation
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
                        callbacks = EditorCallbacks(
                            onSlotChange = { uiState = uiState.copy(slot = it) },
                            onItemTypeChange = { idx, type ->
                                uiState = uiState.copy(
                                    items = uiState.items.mapIndexed { i, it ->
                                        if (i == idx) it.copy(itemType = type) else it
                                    }
                                )
                            },
                            onPreparationChange = { idx, preparation ->
                                uiState = uiState.copy(
                                    items = uiState.items.mapIndexed { i, it ->
                                        if (i == idx) it.copy(preparation = preparation) else it
                                    }
                                )
                            },
                            onDescriptionChange = { idx, text ->
                                uiState = uiState.copy(
                                    items = uiState.items.mapIndexed { i, it ->
                                        if (i == idx) it.copy(description = text) else it
                                    }
                                )
                            }
                        )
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
                items = listOf(EditorItemUiState(localId = 0, itemType = ItemType.FOOD, description = "Matcha")),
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
                    callbacks = EditorCallbacks(
                        onItemTypeChange = { idx, type ->
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == idx) it.copy(itemType = type) else it
                                }
                            )
                        },
                        onDescriptionChange = { idx, text ->
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == idx) it.copy(description = text) else it
                                }
                            )
                        }
                    )
                )
            }
        }

        composeRule.onNodeWithText("Food").assertIsOn()
        composeRule.onNodeWithText("Drink").assertIsOff()
        composeRule.onNodeWithText("What did you eat?").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Change eaten time:", substring = true)
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithText("Drink").performScrollTo().performClick()
        composeRule.onNodeWithText("Food").assertIsOff()
        composeRule.onNodeWithText("Drink").assertIsOn()
        composeRule.onNodeWithText("What did you drink?").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Change drink time:", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Matcha").performScrollTo().assertIsDisplayed()
        assertEquals(ItemType.DRINK, uiState.primaryItem.itemType)
    }

    @Test
    fun compactMealSlotChip_selectsAndClearsSlotWithAccessibilityChecks() {
        val now = Instant.parse("2026-11-21T12:00:00Z")
        var uiState by mutableStateOf(
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                items = listOf(EditorItemUiState(localId = 0, itemType = ItemType.FOOD, description = "Salad")),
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
                    callbacks = EditorCallbacks(
                        onSlotChange = { uiState = uiState.copy(slot = it) }
                    )
                )
            }
        }

        composeRule.onNodeWithText("Entry slot").performScrollTo().performClick()
        composeRule.onNodeWithText("Lunch").performClick()
        assertEquals(fyi.morsel.data.EntrySlot.LUNCH, uiState.slot)

        composeRule.onNodeWithText("Lunch").performScrollTo().performClick()
        composeRule.onNodeWithText("No entry slot").performClick()
        assertEquals(null, uiState.slot)
    }

    @Test
    fun aiControls_describePhotoTypeSuggestionAndUndoMeetAccessibilityChecks() {
        val now = Instant.parse("2026-11-21T12:00:00Z")
        var uiState by mutableStateOf(
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                items = listOf(
                    EditorItemUiState(
                        localId = 0,
                        itemType = ItemType.FOOD,
                        description = "My snack",
                        photoFileNames = listOf("drink.enc"),
                        canAnalyzePhotos = true
                    )
                ),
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
                    callbacks = EditorCallbacks(
                        onItemTypeChange = { idx, type ->
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == idx) it.copy(itemType = type, suggestedItemType = null) else it
                                }
                            )
                        },
                        onDescriptionChange = { idx, text ->
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == idx) it.copy(description = text) else it
                                }
                            )
                        },
                        onDescribePhotos = { idx ->
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == idx) {
                                        it.copy(description = "Iced matcha latte", suggestedItemType = ItemType.DRINK)
                                    } else {
                                        it
                                    }
                                },
                                pendingDescriptionUndo = DescriptionUndoEvent(1L, idx, "My snack")
                            )
                        },
                        onAcceptSuggestedItemType = { idx ->
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == idx) it.copy(itemType = ItemType.DRINK, suggestedItemType = null) else it
                                }
                            )
                        },
                        onDismissSuggestedItemType = { idx ->
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == idx) it.copy(suggestedItemType = null) else it
                                }
                            )
                        },
                        onUndoDescriptionReplace = {
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == 0) it.copy(description = "My snack") else it
                                },
                                pendingDescriptionUndo = null
                            )
                        },
                        onDismissDescriptionUndo = {
                            uiState = uiState.copy(pendingDescriptionUndo = null)
                        }
                    )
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
        uiState = uiState.copy(
            items = uiState.items.mapIndexed { i, it ->
                if (i == 0) it.copy(suggestedItemType = ItemType.FOOD) else it
            }
        )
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
            val repository = EntryRepository(database.entryDao(), RoomTransactionRunner(database), clock)
            val gate = CompletableDeferred<PhotoAnalysisResult>()
            val analyzer = object : PhotoAnalyzer {
                override suspend fun isAvailable(): Boolean = true
                override suspend fun analyze(photoFileNames: List<String>, locale: Locale): PhotoAnalysisResult =
                    gate.await()
                override fun unload() = Unit
                override suspend fun unloadAndAwait() = Unit
            }
            val viewModel = EditorViewModel(
                entryId = null,
                initialItemType = ItemType.FOOD,
                entryRepository = repository,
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
                        callbacks = EditorCallbacks(
                            onSlotChange = viewModel::onSlotChange,
                            onItemTypeChange = { idx, type -> viewModel.onItemTypeChange(type, idx) },
                            onPreparationChange = { idx, preparation ->
                                viewModel.onPreparationChange(preparation, idx)
                            },
                            onDescriptionChange = { idx, text -> viewModel.onDescriptionChange(text, idx) },
                            onConsumedAtChange = viewModel::onConsumedAtChange,
                            onRemovePhoto = { idx, file -> viewModel.onRemovePhoto(file, idx) },
                            onAddItem = { viewModel.onAddItem() },
                            onRemoveItem = viewModel::onRemoveItem,
                            onSave = viewModel::save,
                            onDelete = viewModel::delete,
                            onDescribePhotos = viewModel::describePhotos,
                            onCancelPhotoAnalysis = viewModel::cancelPhotoAnalysis,
                            onAcceptSuggestedItemType = viewModel::onAcceptSuggestedItemType,
                            onDismissSuggestedItemType = viewModel::onDismissSuggestedItemType,
                            onUndoDescriptionReplace = viewModel::undoDescriptionReplace,
                            onDismissDescriptionUndo = viewModel::dismissDescriptionUndo
                        )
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

    @Test
    fun bottomActionBar_placesChipsLeftAndSaveRightAndOpensBottomSheets() {
        val now = Instant.parse("2026-11-21T12:00:00Z")
        var locationClicks = 0
        var saveClicks = 0
        var confirmedInstant: Instant? = null
        var uiState by mutableStateOf(
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                items = listOf(
                    EditorItemUiState(localId = 0, itemType = ItemType.FOOD, description = "Lentil soup")
                ),
                consumedAt = now,
                location = EntryLocation(label = "Home", source = LocationSource.MANUAL)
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
                    callbacks = EditorCallbacks(
                        onPreparationChange = { idx, prep ->
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == idx) it.copy(preparation = prep) else it
                                }
                            )
                        },
                        onSlotChange = { uiState = uiState.copy(slot = it) },
                        onConsumedAtChange = {
                            confirmedInstant = it
                            uiState = uiState.copy(consumedAt = it)
                        },
                        onEditLocation = { locationClicks += 1 },
                        onSave = { saveClicks += 1 }
                    )
                )
            }
        }

        val slotBounds = composeRule.onNodeWithText("Entry slot").getUnclippedBoundsInRoot()
        val saveBounds = composeRule.onNodeWithText("Save").getUnclippedBoundsInRoot()
        assertEquals(true, saveBounds.left >= slotBounds.right)

        // Item-level Preparation chip sits next to the photo buttons and opens the bottom sheet.
        composeRule.onNodeWithText("Preparation").performScrollTo().performClick()
        composeRule.onNodeWithText("Homemade").performClick()
        assertEquals(Preparation.HOMEMADE, uiState.primaryItem.preparation)
        composeRule.onNodeWithText("Homemade").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Homemade").performScrollTo().performClick()
        composeRule.onNodeWithText("No preparation").performClick()
        assertEquals(null, uiState.primaryItem.preparation)

        // Time chip opens Date & time bottom sheet with Time/Date tabs and confirms.
        composeRule.onNodeWithContentDescription("Change eaten time:", substring = true)
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText("Date & time").assertIsDisplayed()
        composeRule.onNodeWithText("Date").performClick()
        composeRule.onNodeWithText("Time").performClick()
        composeRule.onNodeWithText("OK").performClick()
        assertEquals(now, confirmedInstant)

        // Location chip shows current location and invokes location sheet callback.
        composeRule.onNodeWithText("Home").performScrollTo().performClick()
        assertEquals(1, locationClicks)

        // Save button on the bottom row triggers save.
        composeRule.onNodeWithText("Save").performClick()
        assertEquals(1, saveClicks)
    }

    @Test
    fun addingItem_collapsesPreviousItemToDisplayCardAndSwitchesOnTap() {
        val now = Instant.parse("2026-11-21T12:00:00Z")
        var nextLocalId = 1
        var uiState by mutableStateOf(
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                items = listOf(
                    EditorItemUiState(
                        localId = 0,
                        itemType = ItemType.FOOD,
                        preparation = Preparation.HOMEMADE,
                        description = "Oats"
                    )
                ),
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
                    callbacks = EditorCallbacks(
                        onItemTypeChange = { idx, type ->
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == idx) it.copy(itemType = type) else it
                                }
                            )
                        },
                        onDescriptionChange = { idx, text ->
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == idx) it.copy(description = text) else it
                                }
                            )
                        },
                        onPreparationChange = { idx, prep ->
                            uiState = uiState.copy(
                                items = uiState.items.mapIndexed { i, it ->
                                    if (i == idx) it.copy(preparation = prep) else it
                                }
                            )
                        },
                        onAddItem = {
                            uiState = uiState.copy(
                                items = uiState.items + EditorItemUiState(localId = nextLocalId++)
                            )
                        }
                    )
                )
            }
        }

        // Initially editing item 1; Preparation chip reflects item 1 ("Homemade").
        composeRule.onNodeWithText("Homemade").assertIsDisplayed()

        // Add item 2: item 1 collapses to display-only card, item 2 becomes active editor.
        composeRule.onNodeWithText("Add another item").performScrollTo().performClick()
        composeRule.onNodeWithText("Item 2").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Item 1").assertDoesNotExist()
        composeRule.onNodeWithText("Oats").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Preparation").assertIsDisplayed()

        // Edit item 2 and set its preparation via the item-level chip next to the photo buttons.
        composeRule.onNodeWithText("Drink").performScrollTo().performClick()
        composeRule.onNodeWithText("What did you drink?").performScrollTo().performTextInput("Latte")
        composeRule.onNodeWithText("Preparation").performScrollTo().performClick()
        composeRule.onNodeWithText("Takeout").performClick()
        assertEquals(listOf(Preparation.HOMEMADE, Preparation.TAKEOUT), uiState.items.map { it.preparation })

        // Tap collapsed item 1 to switch back to editing it; item 2 collapses to display-only card.
        composeRule.onNodeWithText("Oats").performScrollTo().performClick()
        composeRule.onNodeWithText("Item 1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Item 2").assertDoesNotExist()
        composeRule.onNodeWithText("Latte").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Select preparation: Homemade").performScrollTo().assertIsDisplayed()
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
