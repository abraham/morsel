package fyi.morsel.ui.editor

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntryDraftRepository
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakeEntryDraftDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.Preparation
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.autocomplete.EmptyPersonalFoodHistorySource
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodCatalogItem
import fyi.morsel.data.autocomplete.FoodCatalogSource
import fyi.morsel.data.photo.PassthroughPhotoProcessor
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.PlaintextPhotoCipher
import fyi.morsel.data.shopping.ShoppingCategory
import fyi.morsel.data.signals.RecordingSignalEventCollector
import fyi.morsel.data.signals.SignalEntrySource
import fyi.morsel.data.signals.SignalEventType
import fyi.morsel.ui.MainDispatcherRule
import fyi.morsel.ui.common.DateTimeFormatting
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var clock: MutableClock
    private lateinit var dao: FakeEntryDao
    private lateinit var draftDao: FakeEntryDraftDao
    private lateinit var repository: EntryRepository
    private lateinit var draftRepository: EntryDraftRepository

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-21T18:00:00Z"))
        dao = FakeEntryDao()
        draftDao = FakeEntryDraftDao()
        val txRunner = RecordingTransactionRunner()
        repository = EntryRepository(
            entryDao = dao,
            transactionRunner = txRunner,
            clock = clock,
            entryDraftDao = draftDao
        )
        draftRepository = EntryDraftRepository(
            entryDraftDao = draftDao,
            transactionRunner = txRunner,
            clock = clock,
            externalScope = CoroutineScope(SupervisorJob() + mainDispatcherRule.dispatcher)
        )
    }

    @Test
    fun createMode_requiresNonBlankDescriptionsAndSavesMultiItemSlottedEntryWithMixedOrigins() = runTest {
        val viewModel = EditorViewModel(
            entryId = null,
            entryRepository = repository,
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )

        assertFalse(viewModel.uiState.value.isEditMode)
        assertFalse(viewModel.uiState.value.canSave)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
        assertEquals(ItemType.FOOD, viewModel.uiState.value.primaryItem.itemType)
        assertEquals(clock.instant(), viewModel.uiState.value.consumedAt)

        viewModel.onDescriptionChange("   ")
        assertFalse(viewModel.uiState.value.canSave)

        val customConsumedAt = Instant.parse("2026-11-21T16:30:00Z")
        viewModel.onSlotChange(EntrySlot.LUNCH)
        viewModel.onPreparationChange(Preparation.HOMEMADE, itemIndex = 0)
        viewModel.onDescriptionChange("  Tacos al pastor  ", itemIndex = 0)
        viewModel.onConsumedAtChange(customConsumedAt)
        assertTrue(viewModel.uiState.value.canSave)

        // Adding a second blank item disables Save until filled.
        viewModel.onAddItem(ItemType.DRINK)
        assertFalse(viewModel.uiState.value.canSave)
        viewModel.onPreparationChange(Preparation.TAKEOUT, itemIndex = 1)
        viewModel.onDescriptionChange("Horchata", itemIndex = 1)
        assertTrue(viewModel.uiState.value.canSave)

        viewModel.save()
        assertEquals(EditorEvent.Saved, viewModel.events.first())

        val entries = repository.observeEntries().first()
        assertEquals(1, entries.size)
        val saved = entries.single()
        assertEquals(EntrySlot.LUNCH, saved.slot)
        assertEquals(customConsumedAt, saved.consumedAt)
        assertEquals(listOf("Tacos al pastor", "Horchata"), saved.items.map { it.description })
        assertEquals(listOf(Preparation.HOMEMADE, Preparation.TAKEOUT), saved.items.map { it.preparation })
    }

    @Test
    fun editMode_loadsEntryUpdatesAndPreservesExistingPhotosSlotOriginAndLocation() = runTest {
        val location = EntryLocation(label = "Corner Cafe", source = LocationSource.MANUAL)
        val entryId = repository.createEntry(
            slot = EntrySlot.MORNING_SNACK,
            location = location,
            items = listOf(
                NewItemInput(
                    type = ItemType.DRINK,
                    preparation = Preparation.DINING_OUT,
                    description = "Original matcha",
                    photoFileNames = listOf("photo1.enc")
                )
            )
        )
        val createdAt = clock.instant()
        clock.advance(Duration.ofMinutes(20))

        val viewModel = EditorViewModel(
            entryId = entryId,
            entryRepository = repository,
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )
        assertTrue(viewModel.uiState.value.isEditMode)
        assertFalse(viewModel.uiState.value.isLoading)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
        assertEquals(EntrySlot.MORNING_SNACK, viewModel.uiState.value.slot)
        assertEquals(ItemType.DRINK, viewModel.uiState.value.primaryItem.itemType)
        assertEquals(Preparation.DINING_OUT, viewModel.uiState.value.primaryItem.preparation)
        assertEquals(location, viewModel.uiState.value.location)
        assertEquals("Original matcha", viewModel.uiState.value.primaryItem.description)
        assertEquals(createdAt, viewModel.uiState.value.createdAt)

        viewModel.onDescriptionChange("Iced matcha")
        assertTrue(viewModel.uiState.value.hasUnsavedChanges)

        viewModel.save()
        assertEquals(EditorEvent.Saved, viewModel.events.first())

        val updated = repository.getEntry(entryId)!!
        assertEquals(EntrySlot.MORNING_SNACK, updated.slot)
        assertEquals(location, updated.location)
        assertEquals(ItemType.DRINK, updated.items.single().type)
        assertEquals(Preparation.DINING_OUT, updated.items.single().preparation)
        assertEquals("Iced matcha", updated.items.single().description)
        assertEquals(createdAt, updated.createdAt)
        assertEquals(clock.instant(), updated.updatedAt)
        assertEquals(listOf("photo1.enc"), updated.items.single().photos.map { it.fileName })
    }

    @Test
    fun editMode_startWithNewItemAppendsBlankItemToExistingEntry() = runTest {
        val entryId = repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            items = listOf(NewItemInput(description = "Granola"))
        )
        val viewModel = EditorViewModel(
            entryId = entryId,
            startWithNewItem = true,
            entryRepository = repository,
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )

        val state = viewModel.uiState.value
        assertEquals(2, state.items.size)
        assertEquals("Granola", state.items[0].description)
        assertEquals("", state.items[1].description)
        assertTrue(state.hasUnsavedChanges)

        viewModel.onDescriptionChange("Coffee", itemIndex = 1)
        viewModel.onItemTypeChange(ItemType.DRINK, itemIndex = 1)
        viewModel.save()
        assertEquals(EditorEvent.Saved, viewModel.events.first())

        assertEquals(listOf("Granola", "Coffee"), repository.getEntry(entryId)!!.items.map { it.description })
    }

    @Test
    fun editMode_deleteRemovesEntryAndEmitsDeletedEvent() = runTest {
        val entryId = repository.createEntry(items = listOf(NewItemInput(description = "Berry smoothie")))
        val viewModel = EditorViewModel(
            entryId = entryId,
            entryRepository = repository,
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )

        viewModel.delete()
        val event = viewModel.events.first()
        assertTrue(event is EditorEvent.Deleted)
        assertEquals("Berry smoothie", (event as EditorEvent.Deleted).entry.items.single().description)
        assertNull(repository.getEntry(entryId))
    }

    @Test
    fun editMode_missingEntryEmitsNotFound() = runTest {
        val viewModel = EditorViewModel(
            entryId = 404L,
            entryRepository = repository,
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )
        assertEquals(EditorEvent.NotFound, viewModel.events.first())
    }

    @Test
    fun save_failureShowsErrorAndAllowsRetryWithoutNavigating() = runTest {
        val failingRepository = EntryRepository(FakeEntryDao(), FailingTransactionRunner, clock)
        val viewModel = EditorViewModel(
            entryId = null,
            entryRepository = failingRepository,
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )
        viewModel.onDescriptionChange("Lentil soup")

        viewModel.save()

        val state = viewModel.uiState.value
        assertEquals(EditorActionError.SaveFailed, state.actionError)
        assertFalse(state.isSaving)
        assertTrue(state.canSave)
        assertNull(withTimeoutOrNull(1) { viewModel.events.first() })
    }

    @Test
    fun delete_failureShowsErrorWithoutNavigating() = runTest {
        val dao = FakeEntryDao()
        val entryId = EntryRepository(dao, RecordingTransactionRunner(), clock)
            .createEntry(items = listOf(NewItemInput(description = "Pho")))
        val failingRepository = EntryRepository(dao, FailingTransactionRunner, clock)
        val viewModel = EditorViewModel(
            entryId = entryId,
            entryRepository = failingRepository,
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )

        viewModel.delete()

        val state = viewModel.uiState.value
        assertEquals(EditorActionError.DeleteFailed, state.actionError)
        assertFalse(state.isSaving)
        assertNull(withTimeoutOrNull(1) { viewModel.events.first() })
    }

    @Test
    fun datePickerRoundTrip_preservesLocalDateAcrossUtcMidnightBoundary() {
        val chicago = ZoneId.of("America/Chicago")
        // 2026-11-21 22:15 local == 2026-11-22 04:15 UTC
        val lateEvening = ZonedDateTime.of(2026, 11, 21, 22, 15, 0, 0, chicago).toInstant()

        val utcPickerMillis = DateTimeFormatting.toDatePickerUtcMillis(lateEvening, chicago)
        val combined = DateTimeFormatting.combinePickedDateAndTime(
            utcDateMillis = utcPickerMillis,
            hour = 22,
            minute = 15,
            zoneId = chicago
        )

        assertEquals(lateEvening, combined)
    }

    @Test
    fun discardDraft_deletesDraftAndPhotosEvenWhenViewModelIsClearedImmediately() = runTest {
        val photosDir = tempFolder.newFolder("photos")
        val draftFile = File(photosDir, "draft.enc").apply { writeBytes(byteArrayOf(1)) }
        val draftThumb = File(photosDir, PhotoStore.thumbnailFileName("draft.enc")).apply { writeBytes(byteArrayOf(1)) }
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val photoStore = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = PlaintextPhotoCipher,
            photoProcessor = PassthroughPhotoProcessor,
            ioDispatcher = ioDispatcher,
            externalScope = this
        )
        val txRunner = RecordingTransactionRunner()
        val repository = EntryRepository(dao, txRunner, clock, entryDraftDao = draftDao)
        val draftRepository = EntryDraftRepository(draftDao, txRunner, clock, externalScope = this)
        val viewModelStore = ViewModelStore()
        val factory = viewModelFactory {
            initializer {
                EditorViewModel(
                    entryId = null,
                    entryRepository = repository,
                    entryDraftRepository = draftRepository,
                    photoStore = photoStore,
                    initialPhotoFileNames = listOf("draft.enc"),
                    clock = clock,
                    savedStateHandle = SavedStateHandle()
                )
            }
        }
        val viewModel = ViewModelProvider.create(viewModelStore, factory)[EditorViewModel::class]

        viewModel.onDescriptionChange("Secret snack")
        assertEquals(1, draftDao.drafts.size)

        // Mirrors MorselApp: discard, then popBackStack() clears the ViewModel before cleanup runs.
        viewModel.discardDraft()
        viewModelStore.clear()
        advanceUntilIdle()

        assertFalse(draftFile.exists())
        assertFalse(draftThumb.exists())
        assertTrue(draftDao.drafts.isEmpty())
    }

    @Test
    fun createMode_restoresMultiItemDraftSlotOriginLocationAndUncommittedPhotosAfterProcessDeath() = runTest {
        val photosDir = tempFolder.newFolder("photos")
        val photoFiles = listOf("picked.enc", "camera.enc").map { name ->
            File(photosDir, name).apply { writeBytes(byteArrayOf(1)) }
        }
        val photoStore = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = PlaintextPhotoCipher,
            photoProcessor = PassthroughPhotoProcessor,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            externalScope = this
        )
        val txRunner = RecordingTransactionRunner()
        val repository = EntryRepository(dao, txRunner, clock, entryDraftDao = draftDao)
        val draftRepository = EntryDraftRepository(draftDao, txRunner, clock, externalScope = this)
        val savedStateHandle = SavedStateHandle()
        val consumedAt = Instant.parse("2026-11-21T17:15:00Z")
        val location = EntryLocation(label = "Secret Cafe", source = LocationSource.MANUAL)
        val original = EditorViewModel(
            entryId = null,
            entryRepository = repository,
            entryDraftRepository = draftRepository,
            photoStore = photoStore,
            initialPhotoFileNames = listOf("picked.enc"),
            clock = clock,
            savedStateHandle = savedStateHandle
        )
        original.onSlotChange(EntrySlot.DINNER)
        original.onItemTypeChange(ItemType.DRINK, itemIndex = 0)
        original.onPreparationChange(Preparation.TAKEOUT, itemIndex = 0)
        original.onDescriptionChange("Ramen broth", itemIndex = 0)
        original.onConsumedAtChange(consumedAt)
        original.onLocationChange(location)
        original.onPhotosAdded(listOf("camera.enc"), itemIndex = 0)
        original.onAddItem(ItemType.FOOD)
        original.onDescriptionChange("Gyoza", itemIndex = 1)

        // A new process recreates the ViewModel later with the same route args and saved state.
        clock.advance(Duration.ofHours(1))
        val restored = EditorViewModel(
            entryId = null,
            entryRepository = repository,
            entryDraftRepository = draftRepository,
            photoStore = photoStore,
            initialPhotoFileNames = listOf("picked.enc"),
            clock = clock,
            savedStateHandle = savedStateHandle
        )

        val state = restored.uiState.value
        assertEquals(EntrySlot.DINNER, state.slot)
        assertEquals(consumedAt, state.consumedAt)
        assertEquals(location, state.location)
        assertEquals(2, state.items.size)
        assertEquals(ItemType.DRINK, state.items[0].itemType)
        assertEquals(Preparation.TAKEOUT, state.items[0].preparation)
        assertEquals("Ramen broth", state.items[0].description)
        assertEquals(listOf("picked.enc", "camera.enc"), state.items[0].photoFileNames)
        assertEquals("Gyoza", state.items[1].description)
        assertTrue(state.hasUnsavedChanges)

        // Saved state crosses process boundaries unencrypted, so it must not hold plaintext entry fields.
        val savedValues = savedStateHandle.keys().map { savedStateHandle.get<Any>(it).toString() }
        assertTrue(
            savedValues.none {
                "Ramen" in it || "Gyoza" in it || "Secret Cafe" in it || "DINNER" in it ||
                    "TAKEOUT" in it || consumedAt.toEpochMilli().toString() in it
            }
        )

        restored.discardDraft()
        advanceUntilIdle()
        assertTrue(draftDao.drafts.isEmpty())
        photoFiles.forEach { assertFalse(it.exists()) }
    }

    @Test
    fun editMode_restoresDraftOnTopOfSavedEntryAfterProcessDeath() = runTest {
        val entryId = repository.createEntry(
            items = listOf(NewItemInput(description = "Salad", photoFileNames = listOf("saved.enc")))
        )
        val createdAt = clock.instant()
        val savedStateHandle = SavedStateHandle()
        val original = EditorViewModel(
            entryId = entryId,
            entryRepository = repository,
            entryDraftRepository = draftRepository,
            clock = clock,
            savedStateHandle = savedStateHandle
        )
        original.onDescriptionChange("Caesar salad")
        original.onPhotosAdded(listOf("new.enc"))

        val restored = EditorViewModel(
            entryId = entryId,
            entryRepository = repository,
            entryDraftRepository = draftRepository,
            clock = clock,
            savedStateHandle = savedStateHandle
        )

        val state = restored.uiState.value
        assertFalse(state.isLoading)
        assertEquals("Caesar salad", state.primaryItem.description)
        assertEquals(listOf("saved.enc", "new.enc"), state.primaryItem.photoFileNames)
        assertEquals(createdAt, state.createdAt)
        assertTrue(state.hasUnsavedChanges)

        // The unsaved-changes baseline still comes from the stored entry.
        restored.onDescriptionChange("Salad")
        restored.onRemovePhoto("new.enc")
        assertFalse(restored.uiState.value.hasUnsavedChanges)
    }

    @Test
    fun save_deletesDraftInSameTransaction() = runTest {
        val viewModel = EditorViewModel(
            entryId = null,
            entryRepository = repository,
            entryDraftRepository = draftRepository,
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )
        viewModel.onDescriptionChange("Dumplings")
        assertEquals("Dumplings", draftDao.draftItems.single().description)

        viewModel.save()
        assertEquals(EditorEvent.Saved, viewModel.events.first())

        assertTrue(draftDao.drafts.isEmpty())
        assertTrue(draftDao.draftItems.isEmpty())
    }

    @Test
    fun editorPhotos_capsAtFivePerItemAndUpdatesUnsavedChanges() = runTest {
        val viewModel = EditorViewModel(
            entryId = null,
            entryRepository = repository,
            initialPhotoFileNames = listOf("p1.enc", "p2.enc"),
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )

        assertTrue(viewModel.uiState.value.hasUnsavedChanges)
        assertEquals(3, viewModel.uiState.value.primaryItem.remainingPhotoSlots)

        viewModel.onPhotosAdded(listOf("p3.enc", "p4.enc", "p5.enc", "p6.enc"))
        assertEquals(
            listOf("p1.enc", "p2.enc", "p3.enc", "p4.enc", "p5.enc"),
            viewModel.uiState.value.primaryItem.photoFileNames
        )
        assertEquals(0, viewModel.uiState.value.primaryItem.remainingPhotoSlots)
        assertFalse(viewModel.uiState.value.canAddPhotoFor(0))

        viewModel.onRemovePhoto("p2.enc")
        assertEquals(
            listOf("p1.enc", "p3.enc", "p4.enc", "p5.enc"),
            viewModel.uiState.value.primaryItem.photoFileNames
        )
        assertTrue(viewModel.uiState.value.canAddPhotoFor(0))
    }

    @Test
    fun editMode_unsavedPhotoIsDeletedOnRemovalButSavedPhotoOnlyAfterSave() = runTest {
        val photosDir = tempFolder.newFolder("photos")
        val saved = File(photosDir, "saved.enc").apply { writeBytes(byteArrayOf(1)) }
        val added = File(photosDir, "added.enc").apply { writeBytes(byteArrayOf(1)) }
        val entryId = repository.createEntry(
            items = listOf(NewItemInput(description = "Curry", photoFileNames = listOf("saved.enc")))
        )
        val viewModel = EditorViewModel(
            entryId = entryId,
            entryRepository = repository,
            photoStore = createPhotoStore(photosDir),
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )
        viewModel.onPhotosAdded(listOf("added.enc"))

        viewModel.onRemovePhoto("added.enc")
        viewModel.onRemovePhoto("saved.enc")
        advanceUntilIdle()
        assertFalse("Unsaved photo has no other owner", added.exists())
        assertTrue("Saved photo must survive until the edit is saved (it could be discarded)", saved.exists())

        viewModel.save()
        assertEquals(EditorEvent.Saved, viewModel.events.first())
        advanceUntilIdle()
        assertFalse(saved.exists())
        assertTrue(repository.getEntry(entryId)!!.allPhotoFileNames.isEmpty())
    }

    @Test
    fun editMode_deleteRemovesUnsavedPhotosButKeepsSavedOnesForUndo() = runTest {
        val photosDir = tempFolder.newFolder("photos")
        val saved = File(photosDir, "saved.enc").apply { writeBytes(byteArrayOf(1)) }
        val added = File(photosDir, "added.enc").apply { writeBytes(byteArrayOf(1)) }
        val entryId = repository.createEntry(
            items = listOf(NewItemInput(description = "Curry", photoFileNames = listOf("saved.enc")))
        )
        val viewModel = EditorViewModel(
            entryId = entryId,
            entryRepository = repository,
            photoStore = createPhotoStore(photosDir),
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )
        viewModel.onPhotosAdded(listOf("added.enc"))

        viewModel.delete()
        assertTrue(viewModel.events.first() is EditorEvent.Deleted)
        advanceUntilIdle()

        assertFalse(added.exists())
        // The log screen offers Undo and only deletes saved photos once that window closes.
        assertTrue(saved.exists())
    }

    @Test
    fun saveEditAndDelete_recordEntryLifecycleSignals() = runTest {
        val signals = RecordingSignalEventCollector()
        val createVm = EditorViewModel(
            entryId = null,
            initialItemType = ItemType.FOOD,
            initialSlot = EntrySlot.BREAKFAST,
            entryRepository = repository,
            clock = clock,
            savedStateHandle = SavedStateHandle(),
            entrySource = SignalEntrySource.CAMERA_FIRST,
            signalEventCollector = signals
        )
        createVm.onDescriptionChange("Oatmeal")
        createVm.onConsumedAtChange(clock.instant().minusSeconds(600))
        createVm.onLocationChange(EntryLocation(label = "Home", source = LocationSource.MANUAL))
        createVm.save()
        assertEquals(EditorEvent.Saved, createVm.events.first())

        val savedSignal = signals.recorded.single()
        assertEquals(SignalEventType.ENTRY_SAVED, savedSignal.eventType)
        assertEquals(ItemType.FOOD, savedSignal.itemType)
        assertEquals(SignalEntrySource.CAMERA_FIRST, savedSignal.entrySource)
        assertEquals(EntrySlot.BREAKFAST, savedSignal.slot)
        assertEquals(600_000L, savedSignal.durationMs)
        assertEquals(1, savedSignal.countValue)
        assertEquals(true, savedSignal.boolFlag)

        val createdId = repository.observeEntries().first().single().id
        val editVm = EditorViewModel(
            entryId = createdId,
            entryRepository = repository,
            clock = clock,
            savedStateHandle = SavedStateHandle(),
            signalEventCollector = signals
        )
        editVm.onDescriptionChange("Oatmeal with berries")
        editVm.onConsumedAtChange(clock.instant().minusSeconds(300))
        editVm.save()
        assertEquals(EditorEvent.Saved, editVm.events.first())

        val editedSignal = signals.recorded[1]
        assertEquals(SignalEventType.ENTRY_EDITED, editedSignal.eventType)
        assertEquals(true, editedSignal.boolFlag)

        editVm.delete()
        assertTrue(editVm.events.first() is EditorEvent.Deleted)
        assertEquals(SignalEventType.ENTRY_DELETED, signals.recorded[2].eventType)
    }

    @Test
    fun autocomplete_suggestsFillsWithoutAutoSavingAndNeverMutatesOrigin() = runTest {
        val repository = EntryRepository(FakeEntryDao(), RecordingTransactionRunner(), clock)
        val autocompleteRepo = FoodAutocompleteRepository(
            personalHistorySource = EmptyPersonalFoodHistorySource,
            catalogSource = object : FoodCatalogSource {
                override suspend fun loadCatalog(): List<FoodCatalogItem> = listOf(
                    FoodCatalogItem(
                        id = "greek_yogurt",
                        name = "Greek yogurt",
                        type = ItemType.FOOD,
                        shoppingCategory = ShoppingCategory.DAIRY_AND_EGGS,
                        popularityTier = 3
                    )
                )
            },
            clock = clock,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler),
            debounceMillis = 0L
        )

        val vm = EditorViewModel(
            entryId = null,
            entryRepository = repository,
            clock = clock,
            savedStateHandle = SavedStateHandle(),
            foodAutocompleteRepository = autocompleteRepo
        )
        vm.onPreparationChange(Preparation.HOMEMADE, itemIndex = 0)
        vm.onItemFocusChanged(0, focused = true)
        vm.onDescriptionChange("gr yog", itemIndex = 0)
        advanceUntilIdle()

        val suggestion = vm.uiState.value.autocompleteSuggestions.single()
        assertEquals("Greek yogurt", suggestion.displayText)

        vm.onSelectAutocompleteSuggestion(0, suggestion)
        advanceUntilIdle()

        assertEquals("Greek yogurt", vm.uiState.value.primaryItem.description)
        assertEquals(Preparation.HOMEMADE, vm.uiState.value.primaryItem.preparation)
        assertTrue(vm.uiState.value.autocompleteSuggestions.isEmpty())
        assertTrue(repository.observeEntries().first().isEmpty())
    }

    @Test
    fun autocomplete_debouncesRapidTypingAndClearsImmediatelyOnBlur() = runTest {
        val repository = EntryRepository(FakeEntryDao(), RecordingTransactionRunner(), clock)
        val autocompleteRepo = FoodAutocompleteRepository(
            personalHistorySource = EmptyPersonalFoodHistorySource,
            catalogSource = object : FoodCatalogSource {
                override suspend fun loadCatalog(): List<FoodCatalogItem> = listOf(
                    FoodCatalogItem(
                        id = "granola",
                        name = "Granola",
                        type = ItemType.FOOD,
                        shoppingCategory = ShoppingCategory.BAKERY_AND_GRAINS,
                        popularityTier = 3
                    ),
                    FoodCatalogItem(
                        id = "greek_yogurt",
                        name = "Greek yogurt",
                        type = ItemType.FOOD,
                        shoppingCategory = ShoppingCategory.DAIRY_AND_EGGS,
                        popularityTier = 3
                    )
                )
            },
            clock = clock,
            computationDispatcher = StandardTestDispatcher(testScheduler),
            debounceMillis = 75L
        )

        val vm = EditorViewModel(
            entryId = null,
            entryRepository = repository,
            clock = clock,
            savedStateHandle = SavedStateHandle(),
            foodAutocompleteRepository = autocompleteRepo
        )
        vm.onItemFocusChanged(0, focused = true)
        vm.onDescriptionChange("g", itemIndex = 0)
        advanceTimeBy(30L)
        runCurrent()
        // Within the 75 ms debounce window, no suggestions should have been emitted yet.
        assertTrue(vm.uiState.value.autocompleteSuggestions.isEmpty())

        vm.onDescriptionChange("gr", itemIndex = 0)
        advanceTimeBy(80L)
        runCurrent()
        assertEquals(
            listOf("Granola", "Greek yogurt"),
            vm.uiState.value.autocompleteSuggestions.map { it.displayText }
        )

        // Losing focus clears suggestions immediately without waiting for debounce.
        vm.onItemFocusChanged(0, focused = false)
        runCurrent()
        assertTrue(vm.uiState.value.autocompleteSuggestions.isEmpty())
    }

    private fun TestScope.createPhotoStore(photosDir: File) = PhotoStore(
        photosDirectory = lazyOf(photosDir),
        photoCipher = PlaintextPhotoCipher,
        photoProcessor = PassthroughPhotoProcessor,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        externalScope = this
    )
}

private object FailingTransactionRunner : TransactionRunner {
    override suspend fun <T> runInTransaction(block: suspend () -> T): T = throw IOException("disk full")
}
