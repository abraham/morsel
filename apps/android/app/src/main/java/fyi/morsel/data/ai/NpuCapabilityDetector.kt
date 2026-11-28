package fyi.morsel.data.ai

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SupportedNpuProfile(
    val vendor: NpuVendor,
    val socModelPrefix: String,
    val displayName: String,
    val artifactId: String,
    val minSdkInt: Int,
    val minTotalRamBytes: Long = DEFAULT_MIN_TOTAL_RAM_BYTES
) {
    companion object {
        // 8 GB flagship phones report ~7.2-7.8 GB in ActivityManager.MemoryInfo.totalMem after
        // kernel/modem reservations, while 6 GB devices report <= 5.8 GB.
        const val DEFAULT_MIN_TOTAL_RAM_BYTES = 7_000_000_000L
    }
}

interface NpuCapabilityDetector {
    suspend fun detect(): NpuCapability
}

class DefaultNpuCapabilityDetector(
    private val hardwareInfoProvider: suspend () -> DeviceHardwareInfo,
    private val profiles: List<SupportedNpuProfile> = SUPPORTED_PROFILES
) : NpuCapabilityDetector {
    override suspend fun detect(): NpuCapability = evaluate(hardwareInfoProvider())

    fun evaluate(info: DeviceHardwareInfo): NpuCapability {
        val cleanedSoc = info.socModel?.trim()?.takeIf { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }

        if (info.isEmulator || info.supported64BitAbis.none { it == ARM64_ABI }) {
            return NpuCapability.Unsupported(
                socModel = cleanedSoc,
                reason = UnsupportedReason.EMULATOR_OR_ABI_UNSUPPORTED
            )
        }

        val profile = matchProfile(info.socManufacturer, cleanedSoc)
        if (profile == null || info.sdkInt < profile.minSdkInt) {
            return NpuCapability.Unsupported(
                socModel = cleanedSoc,
                reason = UnsupportedReason.UNSUPPORTED_SOC
            )
        }

        if (info.totalRamBytes < profile.minTotalRamBytes) {
            return NpuCapability.Unsupported(
                socModel = cleanedSoc,
                reason = UnsupportedReason.INSUFFICIENT_RAM
            )
        }

        if (profile.vendor !in info.availableNpuRuntimes) {
            return NpuCapability.Unsupported(
                socModel = cleanedSoc,
                reason = UnsupportedReason.MISSING_NPU_RUNTIME
            )
        }

        return NpuCapability.Supported(
            vendor = profile.vendor,
            socModel = cleanedSoc ?: profile.socModelPrefix,
            displayName = profile.displayName,
            artifactId = profile.artifactId
        )
    }

    private fun matchProfile(manufacturer: String?, socModel: String?): SupportedNpuProfile? {
        if (socModel == null) return null
        val vendor = normalizeVendor(manufacturer)
        val normalizedSoc = socModel.uppercase(Locale.ROOT)
        return profiles.firstOrNull { profile ->
            val vendorMatches = vendor == null || vendor == profile.vendor
            vendorMatches && matchesSocModel(normalizedSoc, profile.socModelPrefix.uppercase(Locale.ROOT))
        }
    }

    private fun normalizeVendor(manufacturer: String?): NpuVendor? {
        val cleaned = manufacturer?.trim()?.lowercase(Locale.ROOT) ?: return null
        return when {
            cleaned.isEmpty() || cleaned == "unknown" -> null
            cleaned == "google" -> NpuVendor.GOOGLE_TENSOR
            cleaned == "qti" || cleaned.contains("qualcomm") -> NpuVendor.QUALCOMM_HEXAGON
            cleaned == "mtk" || cleaned.contains("mediatek") -> NpuVendor.MEDIATEK_NEUROPILOT
            else -> null
        }
    }

    private fun matchesSocModel(normalizedSoc: String, normalizedPrefix: String): Boolean {
        if (normalizedSoc == normalizedPrefix) return true
        if (!normalizedSoc.startsWith(normalizedPrefix)) return false
        val nextChar = normalizedSoc[normalizedPrefix.length]
        // Accept SKU/binning suffixes like "SM8750-AB", "SM8750-AC", or "MT6991_A", but not "SM86500".
        return nextChar == '-' || nextChar == '_' || nextChar == ' '
    }

    companion object {
        const val ARM64_ABI = "arm64-v8a"
        private const val API_ANDROID_14 = 34
        private const val API_ANDROID_15 = 35
        private const val API_ANDROID_16 = 36

        val SUPPORTED_PROFILES: List<SupportedNpuProfile> = listOf(
            SupportedNpuProfile(
                vendor = NpuVendor.GOOGLE_TENSOR,
                socModelPrefix = "Tensor G5",
                displayName = "Google Tensor G5 NPU",
                artifactId = "gemma-4-e2b-it-google-tensor-g5",
                minSdkInt = API_ANDROID_16
            ),
            SupportedNpuProfile(
                vendor = NpuVendor.GOOGLE_TENSOR,
                socModelPrefix = "Tensor G6",
                displayName = "Google Tensor G6 NPU",
                artifactId = "gemma-4-e2b-it-google-tensor-g6",
                minSdkInt = API_ANDROID_16
            ),
            SupportedNpuProfile(
                vendor = NpuVendor.QUALCOMM_HEXAGON,
                socModelPrefix = "SM8650",
                displayName = "Qualcomm Hexagon NPU (Snapdragon 8 Gen 3)",
                artifactId = "gemma-4-e2b-it-qualcomm-sm8650",
                minSdkInt = API_ANDROID_14
            ),
            SupportedNpuProfile(
                vendor = NpuVendor.QUALCOMM_HEXAGON,
                socModelPrefix = "SM8750",
                displayName = "Qualcomm Hexagon NPU (Snapdragon 8 Elite)",
                artifactId = "gemma-4-e2b-it-qualcomm-sm8750",
                minSdkInt = API_ANDROID_14
            ),
            SupportedNpuProfile(
                vendor = NpuVendor.QUALCOMM_HEXAGON,
                socModelPrefix = "SM8850",
                displayName = "Qualcomm Hexagon NPU (Snapdragon 8 Elite Gen 5)",
                artifactId = "gemma-4-e2b-it-qualcomm-sm8850",
                minSdkInt = API_ANDROID_14
            ),
            SupportedNpuProfile(
                vendor = NpuVendor.MEDIATEK_NEUROPILOT,
                socModelPrefix = "MT6991",
                displayName = "MediaTek NeuroPilot NPU (Dimensity 9400)",
                artifactId = "gemma-4-e2b-it-mediatek-mt6991",
                minSdkInt = API_ANDROID_15
            ),
            SupportedNpuProfile(
                vendor = NpuVendor.MEDIATEK_NEUROPILOT,
                socModelPrefix = "MT6993",
                displayName = "MediaTek NeuroPilot NPU (Dimensity 9500)",
                artifactId = "gemma-4-e2b-it-mediatek-mt6993",
                minSdkInt = API_ANDROID_16
            )
        )
    }
}

/**
 * Inspects Android device SoC, RAM, ABI, emulator traits, and packaged LiteRT NPU dispatch libraries
 * off the main thread so StrictMode never sees main-thread disk I/O.
 */
class AndroidDeviceHardwareInfoProvider(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val appContext = context.applicationContext

    suspend fun load(): DeviceHardwareInfo = withContext(ioDispatcher) {
        val activityManager = appContext.getSystemService(ActivityManager::class.java)
        val memoryInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memoryInfo)

        DeviceHardwareInfo(
            socManufacturer = Build.SOC_MANUFACTURER,
            socModel = Build.SOC_MODEL,
            supported64BitAbis = Build.SUPPORTED_64_BIT_ABIS.toList(),
            totalRamBytes = memoryInfo.totalMem,
            sdkInt = Build.VERSION.SDK_INT,
            isEmulator = isRunningOnEmulator(),
            availableNpuRuntimes = detectAvailableNpuRuntimes(appContext.applicationInfo.nativeLibraryDir)
        )
    }

    internal fun detectAvailableNpuRuntimes(nativeLibraryDir: String?): Set<NpuVendor> =
        scanNpuDispatchLibraries(nativeLibraryDir)

    private fun isRunningOnEmulator(): Boolean {
        val fingerprint = Build.FINGERPRINT.lowercase(Locale.ROOT)
        val hardware = Build.HARDWARE.lowercase(Locale.ROOT)
        val product = Build.PRODUCT.lowercase(Locale.ROOT)
        val model = Build.MODEL.lowercase(Locale.ROOT)
        return fingerprint.startsWith("generic") ||
            fingerprint.startsWith("unknown") ||
            hardware.contains("goldfish") ||
            hardware.contains("ranchu") ||
            product.contains("sdk_gphone") ||
            product.contains("emulator") ||
            model.contains("emulator") ||
            model.contains("android sdk built for")
    }
}

internal fun scanNpuDispatchLibraries(nativeLibraryDir: String?): Set<NpuVendor> {
    if (nativeLibraryDir.isNullOrBlank()) return emptySet()
    val files = File(nativeLibraryDir).list() ?: return emptySet()
    val lowerNames = files.mapTo(HashSet(files.size)) { it.lowercase(Locale.ROOT) }
    return NpuVendor.entries.filterTo(LinkedHashSet()) { vendor ->
        vendor.dispatchLibraryName.lowercase(Locale.ROOT) in lowerNames
    }
}
