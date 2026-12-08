package com.example.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
private const val KEY_ALIAS = "myai_local_aes256_key"
private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
private const val ENCRYPTED_PREFIX = "ENCv1:"
private const val GCM_TAG_LENGTH_BITS = 128
private const val GCM_IV_LENGTH_BYTES = 12

/**
 * Provides AES-256-GCM encryption/decryption backed by Android Keystore on real devices
 * with an app-private 0600 fallback key for environments where AndroidKeyStore is unavailable (e.g., JVM/Robolectric tests).
 */
class LocalEncryptionManager(context: Context? = null, overrideSecretKey: SecretKey? = null) {

    private val appContext = context?.applicationContext
    private val secureRandom = SecureRandom()

    @Volatile
    private var cachedKey: SecretKey? = overrideSecretKey

    fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return plainText
        if (plainText.startsWith(ENCRYPTED_PREFIX)) return plainText
        return runCatching {
            val key = getOrCreateKey()
            val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val dataB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
            "$ENCRYPTED_PREFIX$ivB64:$dataB64"
        }.getOrElse { plainText }
    }

    fun decrypt(storedText: String): String {
        if (!storedText.startsWith(ENCRYPTED_PREFIX)) return storedText
        return runCatching {
            val body = storedText.removePrefix(ENCRYPTED_PREFIX)
            val parts = body.split(":", limit = 2)
            if (parts.size != 2) return storedText
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val encrypted = Base64.decode(parts[1], Base64.NO_WRAP)
            val key = getOrCreateKey()
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        }.getOrElse { storedText }
    }

    fun isEncrypted(text: String): Boolean = text.startsWith(ENCRYPTED_PREFIX)

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        synchronized(this) {
            cachedKey?.let { return it }

            // 1. Try AndroidKeyStore
            val keystoreKey = runCatching {
                val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
                if (ks.containsAlias(KEY_ALIAS)) {
                    ks.getKey(KEY_ALIAS, null) as? SecretKey
                } else {
                    val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
                    val spec = KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                    keyGen.init(spec)
                    keyGen.generateKey()
                }
            }.getOrNull()

            if (keystoreKey != null) {
                cachedKey = keystoreKey
                return keystoreKey
            }

            // 2. Fallback to app-private key file (or in-memory key if no context)
            val keyFile = appContext?.let { File(it.filesDir, ".myai_local_aes.key") }
            if (keyFile != null && keyFile.exists() && keyFile.length() == 32L) {
                val raw = keyFile.readBytes()
                val loaded = SecretKeySpec(raw, "AES")
                cachedKey = loaded
                return loaded
            }

            val raw = ByteArray(32).also { secureRandom.nextBytes(it) }
            if (keyFile != null) {
                runCatching {
                    keyFile.writeBytes(raw)
                    keyFile.setReadable(false, false)
                    keyFile.setReadable(true, true)
                    keyFile.setWritable(false, false)
                    keyFile.setWritable(true, true)
                }
            }
            val generated = SecretKeySpec(raw, "AES")
            cachedKey = generated
            return generated
        }
    }

    companion object {
        fun generateEphemeralTestKey(): SecretKey {
            val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
            return SecretKeySpec(raw, "AES")
        }
    }
}
