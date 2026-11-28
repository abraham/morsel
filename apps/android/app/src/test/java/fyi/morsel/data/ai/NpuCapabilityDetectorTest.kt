package fyi.morsel.data.ai

import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NpuCapabilityDetectorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun supportedGoogleTensorQualcommAndMediaTekSocs_resolveWithExpectedVendorAndArtifact() = runTest {
        val tensorG5 = evaluate(
            socManufacturer = "Google",
            socModel = "Tensor G5",
            sdkInt = 36,
            runtimes = setOf(NpuVendor.GOOGLE_TENSOR)
        )
        assertEquals(
            NpuCapability.Supported(
                vendor = NpuVendor.GOOGLE_TENSOR,
                socModel = "Tensor G5",
                displayName = "Google Tensor G5 NPU",
                artifactId = "gemma-4-e2b-it-google-tensor-g5"
            ),
            tensorG5
        )

        // Qualcomm devices report "QTI" or "Qualcomm" and often append SKU suffixes like "-AB".
        val snapdragon8Elite = evaluate(
            socManufacturer = "QTI",
            socModel = "SM8750-AB",
            sdkInt = 35,
            runtimes = setOf(NpuVendor.QUALCOMM_HEXAGON)
        )
        assertEquals(
            NpuCapability.Supported(
                vendor = NpuVendor.QUALCOMM_HEXAGON,
                socModel = "SM8750-AB",
                displayName = "Qualcomm Hexagon NPU (Snapdragon 8 Elite)",
                artifactId = "gemma-4-e2b-it-qualcomm-sm8750"
            ),
            snapdragon8Elite
        )

        val dimensity9400 = evaluate(
            socManufacturer = "Mediatek",
            socModel = "MT6991",
            sdkInt = 35,
            runtimes = setOf(NpuVendor.MEDIATEK_NEUROPILOT)
        )
        assertEquals(
            NpuCapability.Supported(
                vendor = NpuVendor.MEDIATEK_NEUROPILOT,
                socModel = "MT6991",
                displayName = "MediaTek NeuroPilot NPU (Dimensity 9400)",
                artifactId = "gemma-4-e2b-it-mediatek-mt6991"
            ),
            dimensity9400
        )
    }

    @Test
    fun emulatorOrNonArm64Abi_returnsEmulatorOrAbiUnsupported() = runTest {
        assertEquals(
            NpuCapability.Unsupported(socModel = null, reason = UnsupportedReason.EMULATOR_OR_ABI_UNSUPPORTED),
            evaluate(
                socManufacturer = "Google",
                socModel = "UNKNOWN",
                abis = listOf("x86_64"),
                runtimes = NpuVendor.entries.toSet()
            )
        )

        // Apple Silicon arm64 emulators have arm64-v8a ABI but still flag isEmulator = true.
        assertEquals(
            NpuCapability.Unsupported(socModel = "Tensor G5", reason = UnsupportedReason.EMULATOR_OR_ABI_UNSUPPORTED),
            evaluate(
                socManufacturer = "Google",
                socModel = "Tensor G5",
                abis = listOf("arm64-v8a"),
                isEmulator = true,
                sdkInt = 36,
                runtimes = setOf(NpuVendor.GOOGLE_TENSOR)
            )
        )
    }

    @Test
    fun unsupportedSocPrefixBoundaryAndOldSdk_returnUnsupportedSoc() = runTest {
        assertEquals(
            NpuCapability.Unsupported(socModel = "Tensor G4", reason = UnsupportedReason.UNSUPPORTED_SOC),
            evaluate(
                socManufacturer = "Google",
                socModel = "Tensor G4",
                sdkInt = 36,
                runtimes = setOf(NpuVendor.GOOGLE_TENSOR)
            )
        )

        // Must not falsely match a longer numeric model name like "SM86500" against "SM8650".
        assertEquals(
            NpuCapability.Unsupported(socModel = "SM86500", reason = UnsupportedReason.UNSUPPORTED_SOC),
            evaluate(
                socManufacturer = "QTI",
                socModel = "SM86500",
                sdkInt = 35,
                runtimes = setOf(NpuVendor.QUALCOMM_HEXAGON)
            )
        )

        // Tensor G5 requires Android 16 (API 36).
        assertEquals(
            NpuCapability.Unsupported(socModel = "Tensor G5", reason = UnsupportedReason.UNSUPPORTED_SOC),
            evaluate(
                socManufacturer = "Google",
                socModel = "Tensor G5",
                sdkInt = 35,
                runtimes = setOf(NpuVendor.GOOGLE_TENSOR)
            )
        )
    }

    @Test
    fun insufficientRam_returnsInsufficientRamWhileEightGbDevicePasses() = runTest {
        // 6 GB device (~5.6 GB usable totalMem) is rejected.
        assertEquals(
            NpuCapability.Unsupported(socModel = "SM8650", reason = UnsupportedReason.INSUFFICIENT_RAM),
            evaluate(
                socManufacturer = "Qualcomm",
                socModel = "SM8650",
                totalRamBytes = 5_600_000_000L,
                sdkInt = 34,
                runtimes = setOf(NpuVendor.QUALCOMM_HEXAGON)
            )
        )

        // 8 GB flagship device (~7.4 GB usable totalMem after firmware reservation) passes.
        assertEquals(
            NpuCapability.Supported(
                vendor = NpuVendor.QUALCOMM_HEXAGON,
                socModel = "SM8650",
                displayName = "Qualcomm Hexagon NPU (Snapdragon 8 Gen 3)",
                artifactId = "gemma-4-e2b-it-qualcomm-sm8650"
            ),
            evaluate(
                socManufacturer = "Qualcomm",
                socModel = "SM8650",
                totalRamBytes = 7_400_000_000L,
                sdkInt = 34,
                runtimes = setOf(NpuVendor.QUALCOMM_HEXAGON)
            )
        )
    }

    @Test
    fun missingMatchingNpuRuntime_returnsMissingNpuRuntime() = runTest {
        // Only Qualcomm runtime is packaged, so a Tensor G5 device reports MISSING_NPU_RUNTIME.
        assertEquals(
            NpuCapability.Unsupported(socModel = "Tensor G5", reason = UnsupportedReason.MISSING_NPU_RUNTIME),
            evaluate(
                socManufacturer = "Google",
                socModel = "Tensor G5",
                sdkInt = 36,
                runtimes = setOf(NpuVendor.QUALCOMM_HEXAGON)
            )
        )
    }

    @Test
    fun dispatchLibraryDetection_matchesCaseInsensitivelyAndIgnoresMissingDir() {
        assertEquals(emptySet<NpuVendor>(), scanNpuDispatchLibraries(null))
        assertEquals(emptySet<NpuVendor>(), scanNpuDispatchLibraries(File(tempFolder.root, "missing").absolutePath))

        val nativeLibDir = tempFolder.newFolder("lib")
        File(nativeLibDir, "libLiteRtDispatch_Qualcomm.so").writeBytes(byteArrayOf())
        File(nativeLibDir, "liblitertdispatch_mediatek.so").writeBytes(byteArrayOf())
        File(nativeLibDir, "libsqlcipher.so").writeBytes(byteArrayOf())

        assertEquals(
            setOf(NpuVendor.QUALCOMM_HEXAGON, NpuVendor.MEDIATEK_NEUROPILOT),
            scanNpuDispatchLibraries(nativeLibDir.absolutePath)
        )
    }

    private suspend fun evaluate(
        socManufacturer: String?,
        socModel: String?,
        abis: List<String> = listOf("arm64-v8a"),
        totalRamBytes: Long = 12_000_000_000L,
        sdkInt: Int = 36,
        isEmulator: Boolean = false,
        runtimes: Set<NpuVendor> = emptySet()
    ): NpuCapability {
        val detector = DefaultNpuCapabilityDetector(
            hardwareInfoProvider = {
                DeviceHardwareInfo(
                    socManufacturer = socManufacturer,
                    socModel = socModel,
                    supported64BitAbis = abis,
                    totalRamBytes = totalRamBytes,
                    sdkInt = sdkInt,
                    isEmulator = isEmulator,
                    availableNpuRuntimes = runtimes
                )
            }
        )
        return detector.detect()
    }
}
