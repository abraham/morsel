package fyi.morsel.ui.capture

import androidx.lifecycle.SavedStateHandle
import fyi.morsel.data.photo.PassthroughPhotoProcessor
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.PlaintextPhotoCipher
import fyi.morsel.ui.MainDispatcherRule
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
        val photoStore = PhotoStore(
            photosDir = photosDir,
            photoCipher = PlaintextPhotoCipher,
            photoProcessor = PassthroughPhotoProcessor,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            externalScope = this
        )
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
}
