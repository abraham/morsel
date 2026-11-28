package fyi.morsel.data.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.InvalidAlgorithmParameterException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted data exists but can never be decrypted on this device: its key is missing, malformed, or fails
 * authentication. The app must fail closed and let the user decide what to do; it must not regenerate keys.
 */
class UnrecoverableKeyException(message: String, cause: Throwable? = null) : IOException(message, cause)

class WrappedSecret(val iv: ByteArray, val ciphertext: ByteArray)

/** Versioned key-encryption keys (KEKs) that wrap smaller secrets with AES-256-GCM. */
interface KeyEncryptionKeys {
    /** Encrypts [plaintext] under KEK [version], generating that KEK first if it doesn't exist. */
    fun wrap(version: Int, plaintext: ByteArray, associatedData: ByteArray): WrappedSecret

    /** Throws [UnrecoverableKeyException] if KEK [version] is gone or [wrapped] fails authentication. */
    fun unwrap(version: Int, wrapped: WrappedSecret, associatedData: ByteArray): ByteArray

    fun delete(version: Int)

    fun deleteAll()
}

/**
 * Non-exportable AES-256-GCM KEKs in Android Keystore, named `<aliasPrefix>.v<version>`. Keys are backed by
 * StrongBox when available and only usable while the device is unlocked; no app-level authentication is
 * required, so logging stays frictionless whenever the device itself is unlocked.
 */
class AndroidKeystoreKeyEncryptionKeys(private val aliasPrefix: String) : KeyEncryptionKeys {
    override fun wrap(version: Int, plaintext: ByteArray, associatedData: ByteArray): WrappedSecret {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // No IV is supplied: Keystore enforces a fresh random IV for every encryption.
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(version))
        cipher.updateAAD(associatedData)
        val ciphertext = cipher.doFinal(plaintext)
        return WrappedSecret(iv = cipher.iv, ciphertext = ciphertext)
    }

    override fun unwrap(version: Int, wrapped: WrappedSecret, associatedData: ByteArray): ByteArray {
        val key = getExistingKey(version)
            ?: throw UnrecoverableKeyException("Keystore key '${alias(version)}' is missing")
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, wrapped.iv))
            cipher.updateAAD(associatedData)
            cipher.doFinal(wrapped.ciphertext)
        } catch (e: AEADBadTagException) {
            throw UnrecoverableKeyException("Wrapped key failed authentication", e)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw UnrecoverableKeyException("Keystore key '${alias(version)}' was invalidated", e)
        } catch (e: InvalidAlgorithmParameterException) {
            // Keystore only accepts 12-byte GCM IVs, so this means a corrupted envelope, not a transient error.
            throw UnrecoverableKeyException("Wrapped key has an invalid IV", e)
        }
    }

    override fun delete(version: Int) {
        val keyStore = loadKeyStore()
        val alias = alias(version)
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    override fun deleteAll() {
        val keyStore = loadKeyStore()
        keyStore.aliases().toList()
            .filter { it.startsWith("$aliasPrefix.v") }
            .forEach(keyStore::deleteEntry)
    }

    private fun alias(version: Int) = "$aliasPrefix.v$version"

    private fun getOrCreateKey(version: Int): SecretKey = getExistingKey(version) ?: try {
        generateKey(version, strongBoxBacked = true)
    } catch (_: ProviderException) {
        // Most devices have no StrongBox (StrongBoxUnavailableException) or it can't create this key
        // type; fall back to the TEE-backed Keystore.
        generateKey(version, strongBoxBacked = false)
    }

    private fun generateKey(version: Int, strongBoxBacked: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            alias(version),
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(KEY_SIZE_BITS)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUnlockedDeviceRequired(true)
            .setIsStrongBoxBacked(strongBoxBacked)
            .build()
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun getExistingKey(version: Int): SecretKey? = loadKeyStore().getKey(alias(version), null) as? SecretKey

    private fun loadKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    companion object {
        const val DATABASE_ALIAS_PREFIX = "fyi.morsel.db.kek"
        const val PHOTO_ALIAS_PREFIX = "fyi.morsel.photo.kek"
        const val SYNC_ALIAS_PREFIX = "fyi.morsel.sync.kek"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SIZE_BITS = 256
        private const val GCM_TAG_BITS = 128
    }
}
