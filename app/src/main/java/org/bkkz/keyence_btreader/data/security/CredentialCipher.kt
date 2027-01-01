package org.bkkz.keyence_btreader.data.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class CredentialCipher(
    private val key: () -> SecretKey = ::androidKey,
) {
    fun encrypt(
        field: String,
        value: String,
    ): ByteArray =
        crypt {
            init(Cipher.ENCRYPT_MODE, key())
            updateAAD(field.encodeToByteArray())
            iv + doFinal(value.encodeToByteArray())
        }

    fun decrypt(
        field: String,
        bytes: ByteArray,
    ): String =
        crypt {
            if (bytes.size < IV_BYTES + 16) throw IOException("Invalid credential")
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            updateAAD(field.encodeToByteArray())
            doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
        }

    private fun <T> crypt(block: Cipher.() -> T): T =
        try {
            Cipher.getInstance("AES/GCM/NoPadding").block()
        } catch (error: GeneralSecurityException) {
            throw IOException("Credential protection failed", error)
        } catch (error: ProviderException) {
            throw IOException("Credential provider unavailable", error)
        }

    private companion object {
        const val IV_BYTES = 12
        const val ALIAS = "keyence.mqtt.v1"
        const val PROVIDER = "AndroidKeyStore"

        @Synchronized
        fun androidKey(): SecretKey {
            val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
            (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            val spec =
                KeyGenParameterSpec
                    .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
        }
    }
}
