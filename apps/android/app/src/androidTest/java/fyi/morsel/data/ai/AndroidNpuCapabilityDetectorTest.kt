package fyi.morsel.data.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidNpuCapabilityDetectorTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun detectAvailableNpuRuntimes_scansNativeLibraryDirCaseInsensitively() {
        val tempDir = File(context.cacheDir, "npu_libs_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val provider = AndroidDeviceHardwareInfoProvider(context)
            assertTrue(provider.detectAvailableNpuRuntimes(tempDir.absolutePath).isEmpty())

            File(tempDir, "libLiteRtDispatch_GoogleTensor.so").writeBytes(byteArrayOf())
            File(tempDir, "liblitertdispatch_qualcomm.so").writeBytes(byteArrayOf())
            assertEquals(
                setOf(NpuVendor.GOOGLE_TENSOR, NpuVendor.QUALCOMM_HEXAGON),
                provider.detectAvailableNpuRuntimes(tempDir.absolutePath)
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun hardwareProviderAndDetector_runOffMainThreadAndReportStructuredCapability() = runBlocking {
        val provider = AndroidDeviceHardwareInfoProvider(context)
        val info = provider.load()
        assertTrue(info.totalRamBytes > 0L)
        assertTrue(info.sdkInt >= 34)

        val capability = DefaultNpuCapabilityDetector(provider::load).detect()
        if (info.isEmulator) {
            assertEquals(
                UnsupportedReason.EMULATOR_OR_ABI_UNSUPPORTED,
                (capability as NpuCapability.Unsupported).reason
            )
        }
        // On arm64-v8a installs, all three bundled LiteRT NPU dispatch libraries are extracted into nativeLibraryDir.
        if (DefaultNpuCapabilityDetector.ARM64_ABI in info.supported64BitAbis) {
            assertEquals(NpuVendor.entries.toSet(), info.availableNpuRuntimes)
        }
    }

    @Test
    fun sharedPreferencesAiStore_persistsOffMainThreadAndClears() = runBlocking {
        val prefsName = "test_ai_prefs_${UUID.randomUUID()}"
        try {
            val first = SharedPreferencesAiPreferencesStore(context, prefsName = prefsName)
            assertEquals(AiPreferences(), first.getPreferences())

            first.setWifiOnlyDownload(false)
            first.setAutoDescribePhotos(false)
            first.setInstalledArtifactId("gemma-4-e2b-it-google-tensor-g5")
            first.setPendingDownload(42L, "gemma-4-e2b-it-google-tensor-g5")

            val reloaded = SharedPreferencesAiPreferencesStore(context, prefsName = prefsName)
            assertEquals(
                AiPreferences(
                    wifiOnlyDownload = false,
                    autoDescribePhotos = false,
                    installedArtifactId = "gemma-4-e2b-it-google-tensor-g5",
                    pendingDownloadId = 42L,
                    pendingArtifactId = "gemma-4-e2b-it-google-tensor-g5"
                ),
                reloaded.getPreferences()
            )

            reloaded.clear()
            assertEquals(AiPreferences(), reloaded.getPreferences())
        } finally {
            context.deleteSharedPreferences(prefsName)
        }
    }
}
