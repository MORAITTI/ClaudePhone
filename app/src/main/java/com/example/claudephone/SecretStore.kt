package com.example.claudephone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecretStore(context: Context) {

    private val preferences = context.getSharedPreferences(
        "encrypted_secrets",
        Context.MODE_PRIVATE
    )

    private val alias = "claude_phone_api_key"

    private fun getKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
        keyStore.load(null)

        val existing = keyStore.getKey(alias, null)

        if (existing is SecretKey) {
            return existing
        }

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )

        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or
                    KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                    KeyProperties.ENCRYPTION_PADDING_NONE
                )
                .build()
        )

        return generator.generateKey()
    }

    fun read(): String {
        val encoded = preferences.getString("api_key", null)
            ?: return ""

        val parts = encoded.split(":", limit = 2)
        require(parts.size == 2) {
            "Повреждено зашифрованное значение API-ключа"
        }

        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val encrypted = Base64.decode(parts[1], Base64.NO_WRAP)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            getKey(),
            GCMParameterSpec(128, iv)
        )

        return String(
            cipher.doFinal(encrypted),
            Charsets.UTF_8
        )
    }

    fun write(value: String) {
        if (value.isBlank()) {
            check(
                preferences.edit()
                    .remove("api_key")
                    .commit()
            ) {
                "Не удалось удалить API-ключ"
            }
            return
        }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getKey())

        val encrypted = cipher.doFinal(
            value.toByteArray(Charsets.UTF_8)
        )

        val encoded = Base64.encodeToString(
            cipher.iv,
            Base64.NO_WRAP
        ) + ":" + Base64.encodeToString(
            encrypted,
            Base64.NO_WRAP
        )

        check(
            preferences.edit()
                .putString("api_key", encoded)
                .commit()
        ) {
            "Не удалось сохранить API-ключ"
        }
    }
}
