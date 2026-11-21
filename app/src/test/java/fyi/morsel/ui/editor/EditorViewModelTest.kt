package fyi.morsel.ui.editor

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import fyi.morsel.data.FakeMealDao
import fyi.morsel.data.MealRepository
import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.photo.PhotoCipher
import fyi.morsel.data.photo.PhotoProcessor
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.ProcessedPhoto
import fyi.morsel.ui.MainDispatcherRule
import fyi.morsel.ui.common.DateTimeFormatting
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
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
    private lateinit var repository: MealRepository

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-21T18:00:00Z"))
        repository = MealRepository(FakeMealDao(), RecordingTransactionRunner(), clock)
    }

    @Test
    fun createMode_requiresNonBlankDescriptionAndSavesTrimmedMeal() = runTest {
        val viewModel = EditorViewModel(mealId = null, mealRepository = repository, clock = clock)

        assertFalse(viewModel.uiState.value.isEditMode)
        assertFalse(viewModel.uiState.value.canSave)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
        assertEquals(clock.instant(), viewModel.uiState.value.eatenAt)

        viewModel.onDescriptionChange("   ")
        assertFalse(viewModel.uiState.value.canSave)

        val customEatenAt = Instant.parse("2026-11-21T16:30:00Z")
        viewModel.onDescriptionChange("  Tacos al pastor  ")
        viewModel.onEatenAtChange(customEatenAt)
        assertTrue(viewModel.uiState.value.canSave)
        assertTrue(viewModel.uiState.value.hasUnsavedChanges)

        viewModel.save()
        assertEquals(EditorEvent.Saved, viewModel.events.first())

        val meals = repository.observeMeals().first()
        assertEquals(1, meals.size)
        assertEquals("Tacos al pastor", meals.first().description)
        assertEquals(customEatenAt, meals.first().eatenAt)
    }

    @Test
    fun editMode_loadsMealUpdatesAndPreservesExistingPhotos() = runTest {
        val mealId = repository.createMeal(
            description = "Original salad",
            photoFileNames = listOf("photo1.enc")
        )
        val createdAt = clock.instant()
        clock.advance(Duration.ofMinutes(20))

        val viewModel = EditorViewModel(mealId = mealId, mealRepository = repository, clock = clock)
        assertTrue(viewModel.uiState.value.isEditMode)
        assertFalse(viewModel.uiState.value.isLoading)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
        assertEquals("Original salad", viewModel.uiState.value.description)
        assertEquals(createdAt, viewModel.uiState.value.createdAt)

        viewModel.onDescriptionChange("Caesar salad")
        assertTrue(viewModel.uiState.value.hasUnsavedChanges)

        viewModel.save()
        assertEquals(EditorEvent.Saved, viewModel.events.first())

        val updated = repository.getMeal(mealId)!!
        assertEquals("Caesar salad", updated.description)
        assertEquals(createdAt, updated.createdAt)
        assertEquals(clock.instant(), updated.updatedAt)
        assertEquals(listOf("photo1.enc"), updated.photos.map { it.fileName })
    }

    @Test
    fun editMode_deleteRemovesMealAndEmitsDeletedEvent() = runTest {
        val mealId = repository.createMeal("Berry smoothie")
        val viewModel = EditorViewModel(mealId = mealId, mealRepository = repository, clock = clock)

        viewModel.delete()
        val event = viewModel.events.first()
        assertTrue(event is EditorEvent.Deleted)
        assertEquals("Berry smoothie", (event as EditorEvent.Deleted).meal.description)
        assertNull(repository.getMeal(mealId))
    }

    @Test
    fun editMode_missingMealEmitsNotFound() = runTest {
        val viewModel = EditorViewModel(mealId = 404L, mealRepository = repository, clock = clock)
        assertEquals(EditorEvent.NotFound, viewModel.events.first())
    }

    @Test
    fun save_failureShowsErrorAndAllowsRetryWithoutNavigating() = runTest {
        val failingRepository = MealRepository(FakeMealDao(), FailingTransactionRunner, clock)
        val viewModel = EditorViewModel(mealId = null, mealRepository = failingRepository, clock = clock)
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
        val dao = FakeMealDao()
        val mealId = MealRepository(dao, RecordingTransactionRunner(), clock).createMeal("Pho")
        val failingRepository = MealRepository(dao, FailingTransactionRunner, clock)
        val viewModel = EditorViewModel(mealId = mealId, mealRepository = failingRepository, clock = clock)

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
    fun discardUnsavedPhotos_deletesFilesEvenWhenViewModelIsClearedImmediately() = runTest {
        val photosDir = tempFolder.newFolder("photos")
        val draftFile = File(photosDir, "draft.enc").apply { writeBytes(byteArrayOf(1)) }
        val draftThumb = File(photosDir, PhotoStore.thumbnailFileName("draft.enc")).apply { writeBytes(byteArrayOf(1)) }
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val photoStore = PhotoStore(
            photosDir = photosDir,
            photoCipher = UnusedPhotoCipher,
            photoProcessor = UnusedPhotoProcessor,
            ioDispatcher = ioDispatcher,
            externalScope = this
        )
        val viewModelStore = ViewModelStore()
        val viewModel = ViewModelProvider.create(
            viewModelStore,
            EditorViewModel.factory(
                mealId = null,
                mealRepository = repository,
                photoStore = photoStore,
                initialPhotoFileNames = listOf("draft.enc"),
                clock = clock
            )
        )[EditorViewModel::class]

        // Mirrors MorselApp: discard, then popBackStack() clears the ViewModel before cleanup runs.
        viewModel.discardUnsavedPhotos()
        viewModelStore.clear()
        advanceUntilIdle()

        assertFalse(draftFile.exists())
        assertFalse(draftThumb.exists())
    }

    @Test
    fun editorPhotos_capsAtFiveAndUpdatesUnsavedChanges() = runTest {
        val viewModel = EditorViewModel(
            mealId = null,
            mealRepository = repository,
            initialPhotoFileNames = listOf("p1.enc", "p2.enc"),
            clock = clock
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
}

private object UnusedPhotoCipher : PhotoCipher {
    override fun newEncryptingStream(output: OutputStream, associatedData: ByteArray): OutputStream =
        throw UnsupportedOperationException()

    override fun newDecryptingStream(input: InputStream, associatedData: ByteArray): InputStream =
        throw UnsupportedOperationException()
}

private object UnusedPhotoProcessor : PhotoProcessor {
    override fun process(openStream: () -> InputStream?, extraRotationDegrees: Int): ProcessedPhoto =
        throw UnsupportedOperationException()
}

private object FailingTransactionRunner : TransactionRunner {
    override suspend fun <T> runInTransaction(block: suspend () -> T): T = throw IOException("disk full")
}
