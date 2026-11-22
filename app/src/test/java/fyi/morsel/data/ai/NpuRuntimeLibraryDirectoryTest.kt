package fyi.morsel.data.ai

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NpuRuntimeLibraryDirectoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun prepare_isolatesOnlyMatchingVendorDispatchAndCompilerPluginAndRefreshesStaleLinks() {
        val nativeLibDirV1 = tempFolder.newFolder("native_v1")
        listOf(
            "libLiteRtDispatch_GoogleTensor.so",
            "libLiteRtCompilerPlugin_google_tensor.so",
            "libLiteRtDispatch_Qualcomm.so",
            "libLiteRtCompilerPlugin_Qualcomm.so",
            "libLiteRtDispatch_MediaTek.so",
            "libLiteRtCompilerPlugin_MediaTek.so",
            "liblitertlm_jni.so",
            "not_a_library.txt"
        ).forEach { File(nativeLibDirV1, it).writeBytes(byteArrayOf(1)) }

        val isolationRoot = tempFolder.newFolder("ai_npu_libs")
        val tensorDir = NpuRuntimeLibraryDirectory.prepare(
            vendor = NpuVendor.GOOGLE_TENSOR,
            nativeLibraryDir = nativeLibDirV1.absolutePath,
            rootDir = isolationRoot
        )

        assertEquals(
            setOf(
                "libLiteRtDispatch_GoogleTensor.so",
                "libLiteRtCompilerPlugin_google_tensor.so",
                "liblitertlm_jni.so"
            ),
            tensorDir.list().orEmpty().toSet()
        )
        assertTrue(Files.isSymbolicLink(File(tensorDir, "libLiteRtDispatch_GoogleTensor.so").toPath()))

        // Simulate an app update relocating nativeLibraryDir: symlinks must repoint to the new path.
        val nativeLibDirV2 = tempFolder.newFolder("native_v2")
        File(nativeLibDirV2, "libLiteRtDispatch_GoogleTensor.so").writeBytes(byteArrayOf(2))
        File(nativeLibDirV2, "libLiteRtCompilerPlugin_google_tensor.so").writeBytes(byteArrayOf(2))

        val refreshed = NpuRuntimeLibraryDirectory.prepare(
            vendor = NpuVendor.GOOGLE_TENSOR,
            nativeLibraryDir = nativeLibDirV2.absolutePath,
            rootDir = isolationRoot
        )
        assertEquals(
            setOf("libLiteRtDispatch_GoogleTensor.so", "libLiteRtCompilerPlugin_google_tensor.so"),
            refreshed.list().orEmpty().toSet()
        )
        assertEquals(
            File(nativeLibDirV2, "libLiteRtDispatch_GoogleTensor.so").toPath(),
            Files.readSymbolicLink(File(refreshed, "libLiteRtDispatch_GoogleTensor.so").toPath())
        )
    }
}
