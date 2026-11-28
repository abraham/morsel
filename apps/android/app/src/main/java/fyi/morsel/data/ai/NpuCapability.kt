package fyi.morsel.data.ai

enum class NpuVendor(val dispatchLibraryName: String, val compilerPluginLibraryName: String) {
    GOOGLE_TENSOR(
        dispatchLibraryName = "libLiteRtDispatch_GoogleTensor.so",
        compilerPluginLibraryName = "libLiteRtCompilerPlugin_google_tensor.so"
    ),
    QUALCOMM_HEXAGON(
        dispatchLibraryName = "libLiteRtDispatch_Qualcomm.so",
        compilerPluginLibraryName = "libLiteRtCompilerPlugin_Qualcomm.so"
    ),
    MEDIATEK_NEUROPILOT(
        dispatchLibraryName = "libLiteRtDispatch_MediaTek.so",
        compilerPluginLibraryName = "libLiteRtCompilerPlugin_MediaTek.so"
    )
}

enum class UnsupportedReason {
    UNSUPPORTED_SOC,
    INSUFFICIENT_RAM,
    EMULATOR_OR_ABI_UNSUPPORTED,
    MISSING_NPU_RUNTIME
}

sealed interface NpuCapability {
    data class Supported(val vendor: NpuVendor, val socModel: String, val displayName: String, val artifactId: String) :
        NpuCapability

    data class Unsupported(val socModel: String?, val reason: UnsupportedReason) : NpuCapability
}

data class DeviceHardwareInfo(
    val socManufacturer: String?,
    val socModel: String?,
    val supported64BitAbis: List<String>,
    val totalRamBytes: Long,
    val sdkInt: Int,
    val isEmulator: Boolean,
    val availableNpuRuntimes: Set<NpuVendor>
)
