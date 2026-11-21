package fyi.morsel.data.photo

import android.content.Context
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import java.io.InputStream
import java.io.OutputStream

interface PhotoCipher {
    fun newEncryptingStream(output: OutputStream, associatedData: ByteArray): OutputStream
    fun newDecryptingStream(input: InputStream, associatedData: ByteArray): InputStream
}

class TinkStreamingPhotoCipher(private val streamingAeadProvider: () -> StreamingAead) : PhotoCipher {
    private val streamingAead: StreamingAead by lazy { streamingAeadProvider() }

    override fun newEncryptingStream(output: OutputStream, associatedData: ByteArray): OutputStream =
        streamingAead.newEncryptingStream(output, associatedData)

    override fun newDecryptingStream(input: InputStream, associatedData: ByteArray): InputStream =
        streamingAead.newDecryptingStream(input, associatedData)

    companion object {
        const val KEY_TEMPLATE_NAME = "AES256_GCM_HKDF_4KB"
        private const val KEYSET_NAME = "morsel_photo_keyset"
        private const val PREF_FILE_NAME = "morsel_photo_keyset_prefs"
        private const val MASTER_KEY_URI = "android-keystore://fyi.morsel.photo.master_key"

        fun createAndroid(
            context: Context,
            keysetName: String = KEYSET_NAME,
            prefFileName: String = PREF_FILE_NAME,
            masterKeyUri: String = MASTER_KEY_URI
        ): TinkStreamingPhotoCipher {
            val appContext = context.applicationContext
            return TinkStreamingPhotoCipher {
                StreamingAeadConfig.register()
                val keysetHandle = AndroidKeysetManager.Builder()
                    .withSharedPref(appContext, keysetName, prefFileName)
                    .withKeyTemplate(KeyTemplates.get(KEY_TEMPLATE_NAME))
                    .withMasterKeyUri(masterKeyUri)
                    .build()
                    .keysetHandle
                keysetHandle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
            }
        }
    }
}
