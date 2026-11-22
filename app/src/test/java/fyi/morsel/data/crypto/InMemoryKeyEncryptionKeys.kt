package fyi.morsel.data.crypto

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-256-GCM KEKs held in memory, standing in for Android Keystore in JVM unit tests. */
class InMemoryKeyEncryptionKeys : KeyEncryptionKeys {
    val keys = HashMap<Int, SecretKey>()

    override fun wrap(version: Int, plaintext: ByteArray, associatedData: ByteArray): WrappedSecret {
        val key = keys.getOrPut(version) {
            KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(associatedData)
        return WrappedSecret(iv = cipher.iv, ciphertext = cipher.doFinal(plaintext))
    }

    override fun unwrap(version: Int, wrapped: WrappedSecret, associatedData: ByteArray): ByteArray {
        val key = keys[version] ?: throw UnrecoverableKeyException("KEK v$version is missing")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, wrapped.iv))
        cipher.updateAAD(associatedData)
        return try {
            cipher.doFinal(wrapped.ciphertext)
        } catch (e: AEADBadTagException) {
            throw UnrecoverableKeyException("Wrapped key failed authentication", e)
        }
    }

    override fun delete(version: Int) {
        keys.remove(version)
    }

    override fun deleteAll() {
        keys.clear()
    }
}
