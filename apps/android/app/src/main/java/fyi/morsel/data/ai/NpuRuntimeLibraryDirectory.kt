package fyi.morsel.data.ai

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.util.Locale

/**
 * Builds a per-vendor symlink directory containing only the target [NpuVendor]'s LiteRT dispatch
 * and compiler plugin shared libraries (plus non-vendor-conflicting `.so` files from
 * `nativeLibraryDir`).
 *
 * When one APK bundles multiple `litert-npu-runtime-*` AARs, all `libLiteRtDispatch_*.so` files
 * live together in `applicationInfo.nativeLibraryDir`, and LiteRT loads the first dispatch `.so`
 * returned by directory scan regardless of the host SoC (see google-ai-edge/LiteRT#11250).
 * Passing a vendor-isolated directory guarantees LiteRT loads only the active device's NPU stack.
 */
object NpuRuntimeLibraryDirectory {
    const val ROOT_DIR_NAME = "ai_npu_libs"
    private const val DISPATCH_PREFIX = "liblitertdispatch_"
    private const val COMPILER_PLUGIN_PREFIX = "liblitertcompilerplugin_"

    fun rootDirectory(context: Context): Lazy<File> {
        val appContext = context.applicationContext
        return lazy { File(appContext.noBackupFilesDir, ROOT_DIR_NAME) }
    }

    fun prepare(vendor: NpuVendor, nativeLibraryDir: String, rootDir: File): File {
        val sourceDir = File(nativeLibraryDir)
        require(sourceDir.isDirectory) { "Native library directory does not exist: $nativeLibraryDir" }

        val targetDir = File(rootDir, vendor.name.lowercase(Locale.ROOT))
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }

        val allowedDispatch = vendor.dispatchLibraryName.lowercase(Locale.ROOT)
        val allowedCompiler = vendor.compilerPluginLibraryName.lowercase(Locale.ROOT)
        val desiredFiles = sourceDir.listFiles()
            .orEmpty()
            .filter { file ->
                file.isFile && shouldExposeForVendor(file.name, allowedDispatch, allowedCompiler)
            }
            .associateBy { it.name }

        // Remove stale or other-vendor links (e.g. after an app update changes nativeLibraryDir).
        targetDir.listFiles().orEmpty().forEach { existing ->
            val desiredTarget = desiredFiles[existing.name]?.toPath()
            val currentTarget = runCatching { Files.readSymbolicLink(existing.toPath()) }.getOrNull()
            if (desiredTarget == null || currentTarget != desiredTarget) {
                existing.delete()
            }
        }

        for ((name, sourceFile) in desiredFiles) {
            val linkPath = File(targetDir, name).toPath()
            if (!Files.exists(linkPath)) {
                Files.createSymbolicLink(linkPath, sourceFile.toPath())
            }
        }

        return targetDir
    }

    private fun shouldExposeForVendor(
        fileName: String,
        allowedDispatchLower: String,
        allowedCompilerLower: String
    ): Boolean {
        val lower = fileName.lowercase(Locale.ROOT)
        if (!lower.endsWith(".so")) return false
        if (lower.startsWith(DISPATCH_PREFIX)) {
            return lower == allowedDispatchLower
        }
        if (lower.startsWith(COMPILER_PLUGIN_PREFIX)) {
            return lower == allowedCompilerLower
        }
        return true
    }
}
