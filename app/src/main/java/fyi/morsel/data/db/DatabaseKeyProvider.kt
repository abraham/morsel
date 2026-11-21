package fyi.morsel.data.db

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import fyi.morsel.data.writeFileAtomically
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface KeyWrapper {
    fun encrypt(plaintext: ByteArray): WrappedSecret
    fun decrypt(wrapped: WrappedSecret): ByteArray
}

class WrappedSecret(val iv: ByteArray, val ciphertext: ByteArray)

/**
 * Wraps and unwraps secrets using a non-exportable AES-256-GCM key in Android Keystore, backed by
 * StrongBox when the device has it.
 */
class AndroidKeystoreKeyWrapper(private val keyAlias: String = DEFAULT_KEY_ALIAS) : KeyWrapper {
    override fun encrypt(plaintext: ByteArray): WrappedSecret {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val ciphertext = cipher.doFinal(plaintext)
        return WrappedSecret(iv = cipher.iv, ciphertext = ciphertext)
    }

    override fun decrypt(wrapped: WrappedSecret): ByteArray {
        val secretKey = getExistingSecretKey()
            ?: throw IllegalStateException("Keystore key '$keyAlias' is missing")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, wrapped.iv))
        return cipher.doFinal(wrapped.ciphertext)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        getExistingSecretKey()?.let { return it }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return generateSecretKey(strongBoxBacked = true)
            } catch (_: ProviderException) {
                // Most devices have no StrongBox (StrongBoxUnavailableException) or it can't create
                // this key type; fall back to the TEE-backed Keystore below.
            }
        }
        return generateSecretKey(strongBoxBacked = false)
    }

    private fun generateSecretKey(strongBoxBacked: Boolean): SecretKey {
        val specBuilder = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(KEY_SIZE_BITS)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
        if (strongBoxBacked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            specBuilder.setIsStrongBoxBacked(true)
        }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        keyGenerator.init(specBuilder.build())
        return keyGenerator.generateKey()
    }

    private fun getExistingSecretKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(keyAlias, null) as? SecretKey
    }

    companion object {
        const val DEFAULT_KEY_ALIAS = "fyi.morsel.db.master_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SIZE_BITS = 256
        private const val GCM_TAG_BITS = 128
    }
}

/**
 * Provides a persistent 32-byte SQLCipher passphrase encrypted at rest in [noBackupFilesDir].
 * Callers are responsible for zeroing the returned [ByteArray] once handed off to SQLCipher.
 */
class DatabaseKeyProvider(
    private val keyFile: File,
    private val keyWrapper: KeyWrapper,
    private val secureRandom: SecureRandom = SecureRandom()
) {
    private val lock = Any()

    fun getOrCreatePassphrase(): ByteArray = synchronized(lock) {
        if (keyFile.exists()) {
            return@synchronized loadPassphrase()
        }

        val passphrase = ByteArray(PASSPHRASE_BYTES)
        secureRandom.nextBytes(passphrase)
        try {
            val wrapped = keyWrapper.encrypt(passphrase)
            writeAtomically(encode(wrapped))
            return@synchronized passphrase.copyOf()
        } finally {
            passphrase.fill(0)
        }
    }

    private fun loadPassphrase(): ByteArray {
        val encoded = keyFile.readBytes()
        val wrapped = decode(encoded)
        val passphrase = keyWrapper.decrypt(wrapped)
        if (passphrase.size != PASSPHRASE_BYTES) {
            passphrase.fill(0)
            throw IOException("Unexpected database passphrase length: ${passphrase.size}")
        }
        return passphrase
    }

    private fun writeAtomically(bytes: ByteArray) {
        val parent = keyFile.absoluteFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create key directory: $parent")
        }
        // Losing this file after the database is created would make the database unreadable, so the
        // write must be durable, not just atomic.
        writeFileAtomically(keyFile) { it.write(bytes) }
    }

    private fun encode(wrapped: WrappedSecret): ByteArray {
        require(wrapped.iv.isNotEmpty() && wrapped.iv.size <= MAX_IV_LENGTH) {
            "Invalid IV length: ${wrapped.iv.size}"
        }
        require(wrapped.ciphertext.isNotEmpty()) { "Ciphertext must not be empty" }

        val output = ByteArray(HEADER_BYTES + wrapped.iv.size + wrapped.ciphertext.size)
        output[0] = FORMAT_VERSION
        output[1] = wrapped.iv.size.toByte()
        wrapped.iv.copyInto(output, destinationOffset = HEADER_BYTES)
        wrapped.ciphertext.copyInto(output, destinationOffset = HEADER_BYTES + wrapped.iv.size)
        return output
    }

    private fun decode(bytes: ByteArray): WrappedSecret {
        if (bytes.size <= HEADER_BYTES) {
            throw IOException("Wrapped key file is truncated")
        }
        val version = bytes[0]
        if (version != FORMAT_VERSION) {
            throw IOException("Unsupported wrapped key format version: $version")
        }
        val ivLength = bytes[1].toInt() and 0xFF
        if (ivLength == 0 || bytes.size <= HEADER_BYTES + ivLength) {
            throw IOException("Invalid IV length in wrapped key file: $ivLength")
        }
        val iv = bytes.copyOfRange(HEADER_BYTES, HEADER_BYTES + ivLength)
        val ciphertext = bytes.copyOfRange(HEADER_BYTES + ivLength, bytes.size)
        return WrappedSecret(iv = iv, ciphertext = ciphertext)
    }

    companion object {
        const val KEY_FILE_NAME = "morsel_db.key"
        const val PASSPHRASE_BYTES = 32
        private const val FORMAT_VERSION: Byte = 1
        private const val HEADER_BYTES = 2
        private const val MAX_IV_LENGTH = 255

        fun create(context: Context): DatabaseKeyProvider {
            val keyFile = File(context.applicationContext.noBackupFilesDir, KEY_FILE_NAME)
            return DatabaseKeyProvider(
                keyFile = keyFile,
                keyWrapper = AndroidKeystoreKeyWrapper()
            )
        }
    }
}
