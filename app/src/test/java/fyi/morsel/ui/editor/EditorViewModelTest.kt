package fyi.morsel.ui.editor

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.FakeItemDao
import fyi.morsel.data.ItemLocation
import fyi.morsel.data.ItemRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.photo.PassthroughPhotoProcessor
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.PlaintextPhotoCipher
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
import kotlinx.coroutines.test.advanceUntilIdle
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
    private lateinit var dao: FakeItemDao
    private lateinit var repository: ItemRepository

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-21T18:00:00Z"))
        dao = FakeItemDao()
        repository = ItemRepository(
            dao,
            RecordingTransactionRunner(),
            clock,
            externalScope = CoroutineScope(SupervisorJob() + mainDispatcherRule.dispatcher)
        )
    }

    @Test
    fun createMode_requiresNonBlankDescriptionAndSavesTrimmedItem() = runTest {
        val viewModel =
            EditorViewModel(
                itemId = null,
                itemRepository = repository,
                clock = clock,
                savedStateHandle = SavedStateHandle()
            )

        assertFalse(viewModel.uiState.value.isEditMode)
        assertFalse(viewModel.uiState.value.canSave)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
        assertEquals(ItemType.FOOD, viewModel.uiState.value.itemType)
        assertEquals(clock.instant(), viewModel.uiState.value.consumedAt)

        viewModel.onDescriptionChange("   ")
        assertFalse(viewModel.uiState.value.canSave)

        val customConsumedAt = Instant.parse("2026-11-21T16:30:00Z")
        viewModel.onDescriptionChange("  Tacos al pastor  ")
        viewModel.onConsumedAtChange(customConsumedAt)
        assertTrue(viewModel.uiState.value.canSave)
        assertTrue(viewModel.uiState.value.hasUnsavedChanges)

        viewModel.save()
        assertEquals(EditorEvent.Saved, viewModel.events.first())

        val items = repository.observeItems().first()
        assertEquals(1, items.size)
        assertEquals(ItemType.FOOD, items.first().type)
        assertEquals("Tacos al pastor", items.first().description)
        assertEquals(customConsumedAt, items.first().consumedAt)
    }

    @Test
    fun editMode_loadsItemUpdatesAndPreservesExistingPhotosTypeAndLocation() = runTest {
        val location = ItemLocation(label = "Corner Cafe", source = LocationSource.MANUAL)
        val itemId = repository.createItem(
            type = ItemType.DRINK,
            description = "Original matcha",
            location = location,
            photoFileNames = listOf("photo1.enc")
        )
        val createdAt = clock.instant()
        clock.advance(Duration.ofMinutes(20))

        val viewModel =
            EditorViewModel(
                itemId = itemId,
                itemRepository = repository,
                clock = clock,
                savedStateHandle = SavedStateHandle()
            )
        assertTrue(viewModel.uiState.value.isEditMode)
        assertFalse(viewModel.uiState.value.isLoading)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
        assertEquals(ItemType.DRINK, viewModel.uiState.value.itemType)
        assertEquals(location, viewModel.uiState.value.location)
        assertEquals("Original matcha", viewModel.uiState.value.description)
        assertEquals(createdAt, viewModel.uiState.value.createdAt)

        viewModel.onDescriptionChange("Iced matcha")
        assertTrue(viewModel.uiState.value.hasUnsavedChanges)

        viewModel.save()
        assertEquals(EditorEvent.Saved, viewModel.events.first())

        val updated = repository.getItem(itemId)!!
        assertEquals(ItemType.DRINK, updated.type)
        assertEquals(location, updated.location)
        assertEquals("Iced matcha", updated.description)
        assertEquals(createdAt, updated.createdAt)
        assertEquals(clock.instant(), updated.updatedAt)
        assertEquals(listOf("photo1.enc"), updated.photos.map { it.fileName })
    }

    @Test
    fun editMode_deleteRemovesItemAndEmitsDeletedEvent() = runTest {
        val itemId = repository.createItem(description = "Berry smoothie")
        val viewModel =
            EditorViewModel(
                itemId = itemId,
                itemRepository = repository,
                clock = clock,
                savedStateHandle = SavedStateHandle()
            )

        viewModel.delete()
        val event = viewModel.events.first()
        assertTrue(event is EditorEvent.Deleted)
        assertEquals("Berry smoothie", (event as EditorEvent.Deleted).item.description)
        assertNull(repository.getItem(itemId))
    }

    @Test
    fun editMode_missingItemEmitsNotFound() = runTest {
        val viewModel =
            EditorViewModel(
                itemId = 404L,
                itemRepository = repository,
                clock = clock,
                savedStateHandle = SavedStateHandle()
            )
        assertEquals(EditorEvent.NotFound, viewModel.events.first())
    }

    @Test
    fun save_failureShowsErrorAndAllowsRetryWithoutNavigating() = runTest {
        val failingRepository = ItemRepository(FakeItemDao(), FailingTransactionRunner, clock)
        val viewModel =
            EditorViewModel(
                itemId = null,
                itemRepository = failingRepository,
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
        val dao = FakeItemDao()
        val itemId = ItemRepository(dao, RecordingTransactionRunner(), clock).createItem(description = "Pho")
        val failingRepository = ItemRepository(dao, FailingTransactionRunner, clock)
        val viewModel =
            EditorViewModel(
                itemId = itemId,
                itemRepository = failingRepository,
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
        val repository = ItemRepository(dao, RecordingTransactionRunner(), clock, externalScope = this)
        val viewModelStore = ViewModelStore()
        val factory = viewModelFactory {
            initializer {
                EditorViewModel(
                    itemId = null,
                    itemRepository = repository,
                    photoStore = photoStore,
                    initialPhotoFileNames = listOf("draft.enc"),
                    clock = clock,
                    savedStateHandle = SavedStateHandle()
                )
            }
        }
        val viewModel = ViewModelProvider.create(viewModelStore, factory)[EditorViewModel::class]

        viewModel.onDescriptionChange("Secret snack")
        assertEquals(1, dao.drafts.size)

        // Mirrors MorselApp: discard, then popBackStack() clears the ViewModel before cleanup runs.
        viewModel.discardDraft()
        viewModelStore.clear()
        advanceUntilIdle()

        assertFalse(draftFile.exists())
        assertFalse(draftThumb.exists())
        assertTrue(dao.drafts.isEmpty())
    }

    @Test
    fun createMode_restoresDraftTypeLocationAndUncommittedPhotosAfterProcessDeath() = runTest {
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
        val repository = ItemRepository(dao, RecordingTransactionRunner(), clock, externalScope = this)
        val savedStateHandle = SavedStateHandle()
        val consumedAt = Instant.parse("2026-11-21T17:15:00Z")
        val location = ItemLocation(label = "Secret Cafe", source = LocationSource.MANUAL)
        val original = EditorViewModel(
            itemId = null,
            itemRepository = repository,
            photoStore = photoStore,
            initialPhotoFileNames = listOf("picked.enc"),
            clock = clock,
            savedStateHandle = savedStateHandle
        )
        original.onItemTypeChange(ItemType.DRINK)
        original.onDescriptionChange("Ramen broth")
        original.onConsumedAtChange(consumedAt)
        original.onLocationChange(location)
        original.onPhotosAdded(listOf("camera.enc"))

        // A new process recreates the ViewModel later with the same route args and saved state.
        clock.advance(Duration.ofHours(1))
        val restored = EditorViewModel(
            itemId = null,
            itemRepository = repository,
            photoStore = photoStore,
            initialPhotoFileNames = listOf("picked.enc"),
            clock = clock,
            savedStateHandle = savedStateHandle
        )

        val state = restored.uiState.value
        assertEquals(ItemType.DRINK, state.itemType)
        assertEquals("Ramen broth", state.description)
        assertEquals(consumedAt, state.consumedAt)
        assertEquals(location, state.location)
        assertEquals(listOf("picked.enc", "camera.enc"), state.photoFileNames)
        assertTrue(state.hasUnsavedChanges)

        // Saved state crosses process boundaries unencrypted, so it must not hold the item itself.
        val savedValues = savedStateHandle.keys().map { savedStateHandle.get<Any>(it).toString() }
        assertTrue(
            savedValues.none {
                "Ramen" in it || "Secret Cafe" in it || consumedAt.toEpochMilli().toString() in it
            }
        )

        restored.discardDraft()
        advanceUntilIdle()
        assertTrue(dao.drafts.isEmpty())
        photoFiles.forEach { assertFalse(it.exists()) }
    }

    @Test
    fun editMode_restoresDraftOnTopOfSavedItemAfterProcessDeath() = runTest {
        val itemId = repository.createItem(description = "Salad", photoFileNames = listOf("saved.enc"))
        val createdAt = clock.instant()
        val savedStateHandle = SavedStateHandle()
        val original = EditorViewModel(
            itemId = itemId,
            itemRepository = repository,
            clock = clock,
            savedStateHandle = savedStateHandle
        )
        original.onDescriptionChange("Caesar salad")
        original.onPhotosAdded(listOf("new.enc"))

        val restored = EditorViewModel(
            itemId = itemId,
            itemRepository = repository,
            clock = clock,
            savedStateHandle = savedStateHandle
        )

        val state = restored.uiState.value
        assertFalse(state.isLoading)
        assertEquals("Caesar salad", state.description)
        assertEquals(listOf("saved.enc", "new.enc"), state.photoFileNames)
        assertEquals(createdAt, state.createdAt)
        assertTrue(state.hasUnsavedChanges)

        // The unsaved-changes baseline still comes from the stored item.
        restored.onDescriptionChange("Salad")
        restored.onRemovePhoto("new.enc")
        assertFalse(restored.uiState.value.hasUnsavedChanges)
    }

    @Test
    fun save_deletesDraftInSameTransaction() = runTest {
        val viewModel = EditorViewModel(
            itemId = null,
            itemRepository = repository,
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )
        viewModel.onDescriptionChange("Dumplings")
        assertEquals("Dumplings", dao.drafts.values.single().description)

        viewModel.save()
        assertEquals(EditorEvent.Saved, viewModel.events.first())

        assertTrue(dao.drafts.isEmpty())
    }

    @Test
    fun editorPhotos_capsAtFiveAndUpdatesUnsavedChanges() = runTest {
        val viewModel = EditorViewModel(
            itemId = null,
            itemRepository = repository,
            initialPhotoFileNames = listOf("p1.enc", "p2.enc"),
            clock = clock,
            savedStateHandle = SavedStateHandle()
        )

        assertTrue(viewModel.uiState.value.hasUnsavedChanges)
        assertEquals(3, viewModel.uiState.value.remainingPhotoSlots)

        viewModel.onPhotosAdded(listOf("p3.enc", "p4.enc", "p5.enc", "p6.enc"))
        assertEquals(
            listOf("p1.enc", "p2.enc", "p3.enc", "p4.enc", "p5.enc"),
            viewModel.uiState.value.photoFileNames
        )
        assertEquals(0, viewModel.uiState.value.remainingPhotoSlots)
        assertFalse(viewModel.uiState.value.canAddPhoto)

        viewModel.onRemovePhoto("p2.enc")
        assertEquals(
            listOf("p1.enc", "p3.enc", "p4.enc", "p5.enc"),
            viewModel.uiState.value.photoFileNames
        )
        assertTrue(viewModel.uiState.value.canAddPhoto)
    }

    @Test
    fun editMode_unsavedPhotoIsDeletedOnRemovalButSavedPhotoOnlyAfterSave() = runTest {
        val photosDir = tempFolder.newFolder("photos")
        val saved = File(photosDir, "saved.enc").apply { writeBytes(byteArrayOf(1)) }
        val added = File(photosDir, "added.enc").apply { writeBytes(byteArrayOf(1)) }
        val itemId = repository.createItem(description = "Curry", photoFileNames = listOf("saved.enc"))
        val viewModel = EditorViewModel(
            itemId = itemId,
            itemRepository = repository,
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
        assertTrue(repository.getItem(itemId)!!.photos.isEmpty())
    }

    @Test
    fun editMode_deleteRemovesUnsavedPhotosButKeepsSavedOnesForUndo() = runTest {
        val photosDir = tempFolder.newFolder("photos")
        val saved = File(photosDir, "saved.enc").apply { writeBytes(byteArrayOf(1)) }
        val added = File(photosDir, "added.enc").apply { writeBytes(byteArrayOf(1)) }
        val itemId = repository.createItem(description = "Curry", photoFileNames = listOf("saved.enc"))
        val viewModel = EditorViewModel(
            itemId = itemId,
            itemRepository = repository,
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
