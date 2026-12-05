package com.freeturn.app.domain.proxy

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class VkSessionVault(stateDir: File) {
    private val file = AtomicFile(File(stateDir, "vk_session.gcm"))

    data class Session(val cookies: String, val userAgent: String)

    fun read(): Session? {
        if (!file.baseFile.exists()) return null
        val encrypted = file.readFully()
        require(encrypted.size > IV_BYTES)
        val secret = keyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: return null
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, encrypted.copyOf(IV_BYTES)))
        val json = JSONObject(String(cipher.doFinal(encrypted, IV_BYTES, encrypted.size - IV_BYTES), Charsets.UTF_8))
        return Session(json.getString("cookies"), json.getString("userAgent"))
    }

    fun write(session: Session) {
        val secret = keyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: createKey()
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        check(cipher.iv.size == IV_BYTES)
        val json = JSONObject().put("cookies", session.cookies).put("userAgent", session.userAgent)
        val payload = cipher.iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        val output = file.startWrite()
        try {
            output.write(payload)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    fun clear() {
        keyStore().deleteEntry(KEY_ALIAS)
        file.delete()
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }

    private fun createKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE).run {
        init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        generateKey()
    }

    private companion object {
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val CIPHER = "AES/GCM/NoPadding"
        const val KEY_ALIAS = "freeturn.vk.session"
        const val IV_BYTES = 12
    }
}
