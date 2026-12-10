package com.higa.resultados

import android.content.Context
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

class CredentialVault(context: Context) {
    private val preferences = context.getSharedPreferences(
        "higa_credenciales",
        Context.MODE_PRIVATE
    )

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "higa_credential_key"
        private const val PAYLOAD_KEY = "credentials_payload"
        private const val REMEMBER_KEY = "remember_credentials"
        private const val IV_SIZE_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
    }

    fun save(usuario: String, password: String) {
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)

        val plaintext = JSONObject()
            .put("usuario", usuario)
            .put("password", password)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        val ciphertext = cipher.doFinal(plaintext)
        val payload = ByteArray(cipher.iv.size + ciphertext.size)
        System.arraycopy(cipher.iv, 0, payload, 0, cipher.iv.size)
        System.arraycopy(ciphertext, 0, payload, cipher.iv.size, ciphertext.size)

        preferences.edit()
            .putString(PAYLOAD_KEY, Base64.encodeToString(payload, Base64.NO_WRAP))
            .putBoolean(REMEMBER_KEY, true)
            .apply()
    }

    fun load(): Pair<String, String>? {
        if (!preferences.getBoolean(REMEMBER_KEY, false)) return null

        val encoded = preferences.getString(PAYLOAD_KEY, null) ?: return null
        val payload = try {
            Base64.decode(encoded, Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return null
        }

        if (payload.size <= IV_SIZE_BYTES) return null

        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val entry = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
                ?: return null
            val key = entry.secretKey
            val iv = payload.copyOfRange(0, IV_SIZE_BYTES)
            val ciphertext = payload.copyOfRange(IV_SIZE_BYTES, payload.size)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            )

            val plaintext = cipher.doFinal(ciphertext)
                .toString(StandardCharsets.UTF_8)
            val json = JSONObject(plaintext)
            val usuario = json.optString("usuario")
            val password = json.optString("password")

            if (usuario.isEmpty() || password.isEmpty()) null
            else usuario to password
        } catch (_: Exception) {
            null
        }
    }

    fun clear() {
        preferences.edit()
            .remove(PAYLOAD_KEY)
            .remove(REMEMBER_KEY)
            .apply()

        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            keyStore.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance("AES", ANDROID_KEYSTORE)
        generator.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                    android.security.keystore.KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}
