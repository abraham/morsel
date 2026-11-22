package fyi.morsel.data.photo

import android.content.Context
import android.net.Uri
import fyi.morsel.data.writeFileAtomically
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.time.Clock
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Encrypts and stores meal photos and thumbnails in app-private storage (`filesDir/photos/`).
 * Plaintext image bytes are processed strictly in memory and never written to disk.
 */
class PhotoStore(
    // Resolved on first use, which is always on ioDispatcher: Context.getFilesDir() touches the disk.
    photosDirectory: Lazy<File>,
    private val photoCipher: PhotoCipher,
    private val photoProcessor: PhotoProcessor,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val fileNameGenerator: () -> String = { "${UUID.randomUUID()}$PHOTO_EXTENSION" },
    private val clock: Clock = Clock.systemUTC(),
    private val externalScope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
    private val openUri: (Uri) -> InputStream? = { throw IllegalStateException("No URI opener configured") }
) {
    private val photosDir: File by photosDirectory

    /** Imports a captured JPEG. [jpegBytes] is zeroed afterwards because it may contain EXIF/GPS metadata. */
    suspend fun importJpeg(jpegBytes: ByteArray, rotationDegrees: Int = 0): String = try {
        importStream(
            openStream = { ByteArrayInputStream(jpegBytes) },
            extraRotationDegrees = rotationDegrees
        )
    } finally {
        jpegBytes.fill(0)
    }

    suspend fun importUri(uri: Uri): String = importStream(openStream = { openUri(uri) })

    /** Imports picker [uris] in order; see [importStreams]. */
    suspend fun importUris(uris: List<Uri>): PhotoImportResult = importStreams(uris.map { uri -> { openUri(uri) } })

    /**
     * Imports each source in order, continuing past individual failures, which are returned rather
     * than thrown. If cancelled, photos this call already imported are deleted before cancellation
     * propagates, because the caller never received their file names.
     */
    suspend fun importStreams(sources: List<() -> InputStream?>): PhotoImportResult {
        val imported = ArrayList<String>(sources.size)
        val failures = ArrayList<Exception>()
        var completed = false
        try {
            for (openStream in sources) {
                try {
                    imported += importStream(openStream)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures += e
                }
            }
            completed = true
        } finally {
            if (!completed) deletePhotos(imported)
        }
        return PhotoImportResult(fileNames = imported, failures = failures)
    }

    suspend fun importStream(openStream: () -> InputStream?, extraRotationDegrees: Int = 0): String =
        withContext(ioDispatcher) {
            val processed = photoProcessor.process(openStream, extraRotationDegrees)
            val fileName = validateFileName(fileNameGenerator())
            val thumbName = thumbnailFileName(fileName)

            ensurePhotosDir()
            var written = false
            try {
                writeEncryptedAtomically(
                    targetFile = File(photosDir, fileName),
                    plaintext = processed.fullJpeg,
                    associatedData = fullAssociatedData(fileName)
                )
                writeEncryptedAtomically(
                    targetFile = File(photosDir, thumbName),
                    plaintext = processed.thumbnailJpeg,
                    associatedData = thumbAssociatedData(fileName)
                )
                written = true
                fileName
            } finally {
                if (!written) {
                    File(photosDir, fileName).delete()
                    File(photosDir, thumbName).delete()
                }
                // Don't leave decoded plaintext images lingering on the heap once they're encrypted.
                processed.fullJpeg.fill(0)
                processed.thumbnailJpeg.fill(0)
            }
        }

    fun openDecryptedStream(fileName: String, thumbnail: Boolean = false): InputStream {
        val safeName = validateFileName(fileName)
        val diskFile = if (thumbnail) {
            val thumbFile = File(photosDir, thumbnailFileName(safeName))
            if (thumbFile.exists()) thumbFile else File(photosDir, safeName)
        } else {
            File(photosDir, safeName)
        }
        val aad = if (diskFile.name == thumbnailFileName(safeName)) {
            thumbAssociatedData(safeName)
        } else {
            fullAssociatedData(safeName)
        }
        val rawInput = FileInputStream(diskFile)
        var decrypting: InputStream? = null
        try {
            decrypting = photoCipher.newDecryptingStream(rawInput, aad)
            return decrypting
        } finally {
            if (decrypting == null) rawInput.close()
        }
    }

    /**
     * Deletes photos on [externalScope] so cleanup completes even when the caller's scope (e.g. a
     * `viewModelScope` cleared by navigating away) is cancelled. Join the returned [Job] to wait.
     */
    fun deletePhotos(fileNames: Collection<String>): Job {
        val toDelete = fileNames.toList()
        return externalScope.launch(ioDispatcher) {
            for (fileName in toDelete) {
                if (!isSafeFileName(fileName)) continue
                File(photosDir, fileName).delete()
                File(photosDir, thumbnailFileName(fileName)).delete()
            }
        }
    }

    /**
     * Deletes files not in [referencedFileNames] that were last modified more than [minAge] ago.
     * Recent files are kept because they may belong to an unsaved draft (e.g. an editor restored
     * after process death) or to an import that finished after [referencedFileNames] was read.
     */
    suspend fun sweepOrphans(referencedFileNames: Set<String>, minAge: Duration = ORPHAN_MIN_AGE): Int =
        withContext(ioDispatcher) {
            val entries = photosDir.listFiles() ?: return@withContext 0
            val cutoffMillis = clock.millis() - minAge.toMillis()
            val keepNames = HashSet<String>(referencedFileNames.size * 2)
            for (name in referencedFileNames) {
                if (isSafeFileName(name)) {
                    keepNames.add(name)
                    keepNames.add(thumbnailFileName(name))
                }
            }
            var deletedCount = 0
            for (file in entries) {
                if (file.isFile && file.name !in keepNames && file.lastModified() <= cutoffMillis) {
                    if (file.delete()) {
                        deletedCount += 1
                    }
                }
            }
            deletedCount
        }

    private fun writeEncryptedAtomically(targetFile: File, plaintext: ByteArray, associatedData: ByteArray) {
        writeFileAtomically(targetFile) { out ->
            photoCipher.newEncryptingStream(out, associatedData).use { encOut ->
                encOut.write(plaintext)
            }
        }
    }

    private fun ensurePhotosDir() {
        if (!photosDir.exists() && !photosDir.mkdirs()) {
            throw IOException("Failed to create photos directory: $photosDir")
        }
    }

    private fun fullAssociatedData(fileName: String): ByteArray = fileName.toByteArray(Charsets.UTF_8)

    private fun thumbAssociatedData(fileName: String): ByteArray = "$fileName:thumb".toByteArray(Charsets.UTF_8)

    private fun validateFileName(fileName: String): String {
        require(isSafeFileName(fileName)) { "Unsafe photo file name: $fileName" }
        return fileName
    }

    private fun isSafeFileName(fileName: String): Boolean =
        fileName.length <= MAX_FILE_NAME_LENGTH && SAFE_FILE_NAME.matches(fileName) && !fileName.contains("..")

    companion object {
        const val PHOTOS_DIR_NAME = "photos"
        const val PHOTO_EXTENSION = ".enc"
        const val THUMB_SUFFIX = ".thumb.enc"
        val ORPHAN_MIN_AGE: Duration = Duration.ofHours(24)

        // Generated names are "<uuid>.enc"; anything else (separators, control chars, hidden files) is rejected.
        private val SAFE_FILE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")
        private const val MAX_FILE_NAME_LENGTH = 200

        fun thumbnailFileName(fileName: String): String = if (fileName.endsWith(PHOTO_EXTENSION)) {
            fileName.removeSuffix(PHOTO_EXTENSION) + THUMB_SUFFIX
        } else {
            "$fileName$THUMB_SUFFIX"
        }

        fun create(context: Context, externalScope: CoroutineScope): PhotoStore {
            val appContext = context.applicationContext
            // Picker URI grants apply to the app's UID, so the application ContentResolver can read them.
            val contentResolver = appContext.contentResolver
            return PhotoStore(
                photosDirectory = lazy { File(appContext.filesDir, PHOTOS_DIR_NAME) },
                photoCipher = TinkStreamingPhotoCipher.createAndroid(appContext),
                photoProcessor = AndroidPhotoProcessor(),
                externalScope = externalScope,
                openUri = contentResolver::openInputStream
            )
        }
    }
}

class PhotoImportResult(val fileNames: List<String>, val failures: List<Exception>)

/** The [incoming] photos that fit after [current] within [maxPhotos], and the [overflow] that doesn't. */
class PhotoFit(val accepted: List<String>, val overflow: List<String>)

fun fitPhotos(current: List<String>, incoming: List<String>, maxPhotos: Int): PhotoFit {
    val available = (maxPhotos - current.size).coerceAtLeast(0)
    return PhotoFit(accepted = incoming.take(available), overflow = incoming.drop(available))
}
