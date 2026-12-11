package com.aljaffar.attendance

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts model-generated face embeddings using a non-exportable Android Keystore AES key.
 * SFace creates the embedding; this class encrypts it with a device-bound Android Keystore key.
 * Ciphertext cannot be copied to another phone because each device has its own key.
 */
object SecureFaceTemplateCrypto {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "aljaffar_face_template_aes_v1"

    data class EncryptedTemplate(val iv: ByteArray, val ciphertext: ByteArray)

    fun encrypt(studentId: Long, embedding: FloatArray): EncryptedTemplate {
        require(studentId > 0) { "Invalid student ID." }
        require(embedding.isNotEmpty() && embedding.size <= 4096 && embedding.all { it.isFinite() }) {
            "Invalid face embedding."
        }
        val bytes = ByteBuffer.allocate(4 + embedding.size * 4).putInt(embedding.size).apply {
            embedding.forEach { putFloat(it) }
        }.array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(aad(studentId))
        return EncryptedTemplate(cipher.iv, cipher.doFinal(bytes))
    }

    fun decrypt(studentId: Long, iv: ByteArray, ciphertext: ByteArray): FloatArray {
        require(studentId > 0 && iv.size == 12 && ciphertext.size >= 20) { "Invalid encrypted template." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad(studentId))
        val plain = cipher.doFinal(ciphertext)
        val buffer = ByteBuffer.wrap(plain)
        val count = buffer.int
        require(count in 1..4096 && buffer.remaining() == count * 4) { "Corrupt face template." }
        val embedding = FloatArray(count) { buffer.float }
        require(embedding.all { it.isFinite() }) { "Corrupt face template values." }
        return embedding
    }

    fun deleteKey() {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (store.containsAlias(KEY_ALIAS)) store.deleteEntry(KEY_ALIAS)
    }

    private fun aad(studentId: Long): ByteArray =
        ByteBuffer.allocate(24).put("ALJAFFAR_FACE_V1".toByteArray(Charsets.UTF_8)).putLong(studentId).array()

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
