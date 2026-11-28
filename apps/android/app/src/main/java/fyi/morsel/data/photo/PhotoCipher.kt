package fyi.morsel.data.photo

import android.content.Context
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import fyi.morsel.data.crypto.AndroidKeystoreKeyEncryptionKeys
import fyi.morsel.data.crypto.KeyEncryptionKeys
import fyi.morsel.data.crypto.UnrecoverableKeyException
import fyi.morsel.data.crypto.WrappedKeyFile
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException

interface PhotoCipher {
    fun newEncryptingStream(output: OutputStream, associatedData: ByteArray): OutputStream
    fun newDecryptingStream(input: InputStream, associatedData: ByteArray): InputStream
}

/** Loads and rotates the Tink keyset used for photo encryption. */
interface PhotoKeysetSource {
    fun load(): KeysetHandle

    /** Adds a new primary key, keeping older keys so existing photos still decrypt. */
    fun rotate(): KeysetHandle
}

/**
 * Persists the photo keyset in a [WrappedKeyFile] (authenticated envelope, atomic durable writes). A missing
 * keyset is only generated when there are no encrypted photos it could have protected.
 */
class WrappedPhotoKeysetSource(private val keyFile: WrappedKeyFile, private val hasEncryptedPhotos: () -> Boolean) :
    PhotoKeysetSource {
    @Synchronized
    override fun load(): KeysetHandle {
        StreamingAeadConfig.register()
        if (keyFile.exists()) {
            val serialized = keyFile.read()
            return try {
                TinkProtoKeysetFormat.parseKeyset(serialized, InsecureSecretKeyAccess.get())
            } catch (e: GeneralSecurityException) {
                throw UnrecoverableKeyException("Photo keyset is malformed", e)
            } finally {
                serialized.fill(0)
            }
        }
        if (hasEncryptedPhotos()) {
            throw UnrecoverableKeyException("Encrypted photos exist but their keyset is missing")
        }
        val keyset = KeysetHandle.newBuilder()
            .addEntry(newPrimaryEntry())
            .build()
        store(keyset)
        return keyset
    }

    @Synchronized
    override fun rotate(): KeysetHandle {
        val rotated = KeysetHandle.newBuilder(load())
            .addEntry(newPrimaryEntry())
            .build()
        store(rotated)
        return rotated
    }

    @Synchronized
    fun rotateKek(): Int = keyFile.rotateKek()

    /** Deletes the keyset and its KEKs. Only for an explicit, user-confirmed reset. */
    @Synchronized
    fun destroy() = keyFile.destroy()

    private fun newPrimaryEntry() = KeysetHandle
        .generateEntryFromParameters(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB)
        .withRandomId()
        .makePrimary()

    private fun store(keyset: KeysetHandle) {
        val serialized = TinkProtoKeysetFormat.serializeKeyset(keyset, InsecureSecretKeyAccess.get())
        try {
            keyFile.write(serialized)
        } finally {
            serialized.fill(0)
        }
    }

    companion object {
        const val KEYSET_FILE_NAME = "morsel_photo.keyset"
        internal const val KEY_DOMAIN = "photo-keyset"

        fun create(
            context: Context,
            photosDirectory: Lazy<File>,
            keks: KeyEncryptionKeys =
                AndroidKeystoreKeyEncryptionKeys(AndroidKeystoreKeyEncryptionKeys.PHOTO_ALIAS_PREFIX),
            keysetFileName: String = KEYSET_FILE_NAME
        ): WrappedPhotoKeysetSource {
            val appContext = context.applicationContext
            return WrappedPhotoKeysetSource(
                keyFile = WrappedKeyFile(
                    lazy { File(appContext.noBackupFilesDir, keysetFileName) },
                    KEY_DOMAIN,
                    keks
                ),
                hasEncryptedPhotos = {
                    photosDirectory.value.listFiles()?.any { it.name.endsWith(PhotoStore.PHOTO_EXTENSION) } == true
                }
            )
        }
    }
}

/** Tink Streaming AEAD (`AES256_GCM_HKDF_4KB`); the keyset is loaded on first use, off the main thread. */
class TinkStreamingPhotoCipher(private val keysets: PhotoKeysetSource) : PhotoCipher {
    @Volatile
    private var streamingAead: StreamingAead? = null

    override fun newEncryptingStream(output: OutputStream, associatedData: ByteArray): OutputStream =
        streamingAead().newEncryptingStream(output, associatedData)

    override fun newDecryptingStream(input: InputStream, associatedData: ByteArray): InputStream =
        streamingAead().newDecryptingStream(input, associatedData)

    /** Loads the keyset now so failures surface at startup rather than on the first photo. */
    fun warmUp() {
        streamingAead()
    }

    /** Encrypts new photos under a fresh primary key; existing photos keep decrypting with older keys. */
    @Synchronized
    fun rotateKey() {
        streamingAead = keysets.rotate().toStreamingAead()
    }

    /** Drops the cached keyset so the next use reloads it (e.g. after a storage reset). */
    @Synchronized
    fun reset() {
        streamingAead = null
    }

    private fun streamingAead(): StreamingAead = streamingAead ?: synchronized(this) {
        streamingAead ?: keysets.load().toStreamingAead().also { streamingAead = it }
    }

    private fun KeysetHandle.toStreamingAead(): StreamingAead =
        getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
}
