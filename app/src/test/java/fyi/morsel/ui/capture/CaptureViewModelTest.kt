package fyi.morsel.ui.capture

import androidx.lifecycle.SavedStateHandle
import fyi.morsel.data.photo.PassthroughPhotoProcessor
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.PlaintextPhotoCipher
import fyi.morsel.ui.MainDispatcherRule
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun TestScope.createPhotoStore(photosDir: File = tempFolder.newFolder()) = PhotoStore(
        photosDirectory = lazyOf(photosDir),
        photoCipher = PlaintextPhotoCipher,
        photoProcessor = PassthroughPhotoProcessor,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        externalScope = this
    )
}
