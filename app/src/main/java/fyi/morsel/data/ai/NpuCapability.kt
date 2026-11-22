package fyi.morsel.data.ai

enum class NpuVendor(val dispatchLibraryName: String) {
    GOOGLE_TENSOR("libLiteRtDispatch_GoogleTensor.so"),
    QUALCOMM_HEXAGON("libLiteRtDispatch_Qualcomm.so"),
    MEDIATEK_NEUROPILOT("libLiteRtDispatch_Mediatek.so")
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
