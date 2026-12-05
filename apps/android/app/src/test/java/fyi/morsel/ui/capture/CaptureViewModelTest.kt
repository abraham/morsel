package fyi.morsel.ui.capture

import androidx.lifecycle.SavedStateHandle
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.photo.PassthroughPhotoProcessor
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.PlaintextPhotoCipher
import fyi.morsel.ui.MainDispatcherRule
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class CaptureViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun capturedPhotos_surviveProcessDeathAndRemovalIsPersisted() = runTest {
        val photosDir = tempFolder.newFolder("photos")
        val photoStore = createPhotoStore(photosDir)
        val savedStateHandle = SavedStateHandle()

        val original = CaptureViewModel(photoStore, maxPhotos = 3, savedStateHandle = savedStateHandle)
        original.importCapturedJpeg(byteArrayOf(1, 2, 3), rotationDegrees = 0)
        advanceUntilIdle()
        val captured = original.uiState.value.photoFileNames.single()

        // A new process recreates the ViewModel later with the same saved state.
        val restored = CaptureViewModel(photoStore, maxPhotos = 3, savedStateHandle = savedStateHandle)
        assertEquals(listOf(captured), restored.uiState.value.photoFileNames)
        assertEquals(2, restored.uiState.value.remainingSlots)

        restored.removePhoto(captured)
        advanceUntilIdle()
        assertFalse(File(photosDir, captured).exists())

        val restoredAgain = CaptureViewModel(photoStore, maxPhotos = 3, savedStateHandle = savedStateHandle)
        assertTrue(restoredAgain.uiState.value.photoFileNames.isEmpty())
    }

    @Test
    fun shutter_rejectsRepeatTapsUntilCaptureFinishes() = runTest {
        val viewModel = CaptureViewModel(createPhotoStore(), maxPhotos = 3, savedStateHandle = SavedStateHandle())

        assertTrue(viewModel.onCaptureStarted())
        assertFalse(viewModel.uiState.value.canAddMore)
        assertFalse(viewModel.onCaptureStarted())

        viewModel.importCapturedJpeg(byteArrayOf(1, 2, 3), rotationDegrees = 0)
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.photoFileNames.size)
        assertTrue(viewModel.onCaptureStarted())
    }

    @Test
    fun captureFailure_showsErrorAndReenablesShutter() = runTest {
        val viewModel = CaptureViewModel(createPhotoStore(), maxPhotos = 3, savedStateHandle = SavedStateHandle())

        assertTrue(viewModel.onCaptureStarted())
        viewModel.onCaptureFailed()

        val state = viewModel.uiState.value
        assertTrue(state.hasError)
        assertFalse(state.isProcessing)
        assertTrue(state.canAddMore)
        assertTrue(state.photoFileNames.isEmpty())
    }

    @Test
    fun discardCapturedPhotos_deletesEveryCapturedFile() = runTest {
        val photosDir = tempFolder.newFolder()
        val viewModel =
            CaptureViewModel(createPhotoStore(photosDir), maxPhotos = 3, savedStateHandle = SavedStateHandle())
        repeat(2) {
            viewModel.importCapturedJpeg(byteArrayOf(1, 2, 3), rotationDegrees = 0)
            advanceUntilIdle()
        }
        assertEquals(2, viewModel.uiState.value.photoFileNames.size)

        viewModel.discardCapturedPhotos()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.photoFileNames.isEmpty())
        assertTrue("Full-size and thumbnail files must all be gone", photosDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun capturedPhotoBeyondLimit_isDeletedInsteadOfAdded() = runTest {
        val photosDir = tempFolder.newFolder()
        val viewModel =
            CaptureViewModel(createPhotoStore(photosDir), maxPhotos = 1, savedStateHandle = SavedStateHandle())
        viewModel.importCapturedJpeg(byteArrayOf(1), rotationDegrees = 0)
        advanceUntilIdle()
        val kept = viewModel.uiState.value.photoFileNames.single()

        // e.g. a picker import filled the last slot while this capture was in flight.
        viewModel.importCapturedJpeg(byteArrayOf(2), rotationDegrees = 0)
        advanceUntilIdle()

        assertEquals(listOf(kept), viewModel.uiState.value.photoFileNames)
        assertEquals(
            setOf(kept, PhotoStore.thumbnailFileName(kept)),
            photosDir.listFiles().orEmpty().map { it.name }.toSet()
        )
    }

    @Test
    fun maxPhotos_isClampedToSupportedRange() = runTest {
        val store = createPhotoStore()
        assertEquals(
            1,
            CaptureViewModel(store, maxPhotos = 0, savedStateHandle = SavedStateHandle()).uiState.value.maxPhotos
        )
        assertEquals(
            5,
            CaptureViewModel(store, maxPhotos = 99, savedStateHandle = SavedStateHandle()).uiState.value.maxPhotos
        )
    }

    @Test
    fun plannedEntryBanner_loadsForActivePlanAndIsOmittedWhenReturningToEditorOrSkipped() = runTest {
        val (plannedRepo, _) = createRepositories()
        val planId = plannedRepo.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22)),
            slot = EntrySlot.BREAKFAST,
            items = listOf(
                PlannedItemInput(ItemType.FOOD, "Oatmeal"),
                PlannedItemInput(ItemType.DRINK, "Coffee")
            )
        ).plannedEntryIds.single()

        val activeVm = CaptureViewModel(
            photoStore = createPhotoStore(),
            savedStateHandle = SavedStateHandle(),
            plannedEntryId = planId,
            returnToEditor = false,
            plannedEntryRepository = plannedRepo,
            zoneId = ZoneOffset.UTC
        )
        advanceUntilIdle()
        val banner = activeVm.uiState.value.plannedBanner
        assertNotNull(banner)
        assertEquals(planId, banner!!.plannedEntryId)
        assertEquals(EntrySlot.BREAKFAST, banner.slot)
        assertEquals(listOf("Oatmeal", "Coffee"), banner.itemSummaries)

        val returnToEditorVm = CaptureViewModel(
            photoStore = createPhotoStore(),
            savedStateHandle = SavedStateHandle(),
            plannedEntryId = planId,
            returnToEditor = true,
            plannedEntryRepository = plannedRepo,
            zoneId = ZoneOffset.UTC
        )
        advanceUntilIdle()
        assertNull(returnToEditorVm.uiState.value.plannedBanner)

        plannedRepo.skipPlannedEntry(planId)
        val skippedVm = CaptureViewModel(
            photoStore = createPhotoStore(),
            savedStateHandle = SavedStateHandle(),
            plannedEntryId = planId,
            returnToEditor = false,
            plannedEntryRepository = plannedRepo,
            zoneId = ZoneOffset.UTC
        )
        advanceUntilIdle()
        assertNull(skippedVm.uiState.value.plannedBanner)
    }

    @Test
    fun logPlannedEntryNow_discardsCapturedPhotosLogsEntryAndEmitsEvent() = runTest {
        val photosDir = tempFolder.newFolder("planned_photos")
        val (plannedRepo, entryRepo) = createRepositories()
        val planId = plannedRepo.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22)),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Avocado toast"))
        ).plannedEntryIds.single()

        val viewModel = CaptureViewModel(
            photoStore = createPhotoStore(photosDir),
            savedStateHandle = SavedStateHandle(),
            plannedEntryId = planId,
            returnToEditor = false,
            plannedEntryRepository = plannedRepo,
            zoneId = ZoneOffset.UTC
        )
        advanceUntilIdle()
        viewModel.importCapturedJpeg(byteArrayOf(1, 2, 3), rotationDegrees = 0)
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.photoFileNames.size)

        viewModel.logPlannedEntryNow()
        advanceUntilIdle()

        val event = viewModel.events.first() as CaptureEvent.PlannedEntryLogged
        assertEquals(planId, event.plannedEntryId)
        assertTrue(viewModel.uiState.value.photoFileNames.isEmpty())
        assertTrue("Captured photos should be discarded", photosDir.listFiles().orEmpty().isEmpty())
        assertEquals(PlannedEntryStatus.LOGGED, plannedRepo.getPlannedEntry(planId)?.status)
        assertEquals(1, entryRepo.observeEntries().first().size)
    }

    @Test
    fun logPlannedEntryNow_preservesCapturedPhotosAndSetsErrorWhenLoggingFails() = runTest {
        val photosDir = tempFolder.newFolder("planned_fail_photos")
        val (plannedRepo, _) = createRepositories()
        val planId = plannedRepo.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22)),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Avocado toast"))
        ).plannedEntryIds.single()

        val viewModel = CaptureViewModel(
            photoStore = createPhotoStore(photosDir),
            savedStateHandle = SavedStateHandle(),
            plannedEntryId = planId,
            returnToEditor = false,
            plannedEntryRepository = plannedRepo,
            zoneId = ZoneOffset.UTC,
            logError = { _, _ -> }
        )
        advanceUntilIdle()
        viewModel.importCapturedJpeg(byteArrayOf(1, 2, 3), rotationDegrees = 0)
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.photoFileNames.size)

        // Delete the plan concurrently so logPlannedEntry throws NoSuchElementException.
        plannedRepo.deletePlannedEntry(planId)
        viewModel.logPlannedEntryNow()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoggingPlannedNow)
        assertTrue(viewModel.uiState.value.hasError)
        assertEquals(1, viewModel.uiState.value.photoFileNames.size)
        assertTrue("Captured photos should remain on disk", photosDir.listFiles().orEmpty().isNotEmpty())
    }

    private fun createRepositories(): Pair<PlannedEntryRepository, EntryRepository> {
        val clock = MutableClock(Instant.parse("2026-11-22T08:15:00Z"), ZoneOffset.UTC)
        lateinit var plannedDaoRef: FakePlannedEntryDao
        val entryDao = FakeEntryDao(onEntryDeleted = { plannedDaoRef.onLoggedEntryDeleted(it) })
        val plannedDao = FakePlannedEntryDao(entryDao).also { plannedDaoRef = it }
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(entryDao, txRunner, clock)
        val plannedRepo = PlannedEntryRepository(plannedDao, entryRepo, txRunner, clock)
        return plannedRepo to entryRepo
    }

    private fun TestScope.createPhotoStore(photosDir: File = tempFolder.newFolder()) = PhotoStore(
        photosDirectory = lazyOf(photosDir),
        photoCipher = PlaintextPhotoCipher,
        photoProcessor = PassthroughPhotoProcessor,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        externalScope = this
    )
}
