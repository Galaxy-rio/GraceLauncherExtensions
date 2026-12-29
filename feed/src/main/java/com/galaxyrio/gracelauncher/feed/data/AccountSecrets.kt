package com.galaxyrio.gracelauncher.feed.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keep API passwords in encrypted rows. Bind each ciphertext to its original server and user. */
internal object AccountSecrets {
    private const val STORE = "AndroidKeyStore"
    private const val ALIAS = "grace.feed.accounts"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        return store.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, STORE
        ).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    fun encrypt(url: String, user: String, password: String): ByteArray =
        Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.ENCRYPT_MODE, key())
            updateAAD("$url\n$user".toByteArray())
            iv + doFinal(password.toByteArray())
        }

    fun decrypt(url: String, user: String, secret: ByteArray): String =
        Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, secret, 0, 12))
            updateAAD("$url\n$user".toByteArray())
            doFinal(secret, 12, secret.size - 12).decodeToString()
        }
}
