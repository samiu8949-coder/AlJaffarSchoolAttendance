package com.aljaffar.attendance

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec
import java.security.SecureRandom

/**
 * Per-phone hybrid envelope for biometric templates.
 *
 * The Admin decrypts its own local AES-GCM template, then wraps the embedding with a
 * random AES key and encrypts that key to this phone's non-exportable Android Keystore
 * RSA public key. Only the target phone can unwrap the AES key. The Admin never exports
 * or copies its own Android Keystore private key.
 */
object DeviceFaceTemplateEnvelopeCrypto {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "aljaffar_face_device_rsa_v1"
    private const val EMBEDDING_SIZE = 128
    private val random = SecureRandom()

    data class Envelope(
        val iv: String,
        val wrappedKey: String,
        val ciphertext: String
    )

    fun publicKeyBase64(): String {
        val pair = getOrCreateKeyPair()
        return Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP)
    }

    fun fingerprintPublicKey(publicKeyBase64: String): String {
        val encoded = Base64.decode(publicKeyBase64, Base64.NO_WRAP)
        return sha256(encoded)
    }

    fun fingerprintLocalCiphertext(
        iv: ByteArray,
        ciphertext: ByteArray,
        targetUid: String,
        targetKeyFingerprint: String
    ): String = sha256(
        iv + ciphertext + targetUid.toByteArray(Charsets.UTF_8) +
            targetKeyFingerprint.toByteArray(Charsets.UTF_8)
    )

    private fun sha256(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun encryptForDevice(
        publicKeyBase64: String,
        registrationNumber: String,
        className: String,
        policyAuthorizedAt: String,
        targetUid: String,
        embedding: FloatArray
    ): Envelope {
        require(registrationNumber.matches(Regex("[A-Za-z0-9_-]{1,100}")))
        require(className.isNotBlank() && className.length <= 80)
        require(policyAuthorizedAt.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")))
        require(targetUid.isNotBlank() && targetUid.length <= 128)
        require(embedding.size == EMBEDDING_SIZE && embedding.all { it.isFinite() }) {
            "Only a valid 128-value SFace embedding can be shared."
        }
        val encodedPublicKey = Base64.decode(publicKeyBase64, Base64.NO_WRAP)
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(encodedPublicKey))
        require(publicKey is java.security.interfaces.RSAPublicKey &&
            publicKey.modulus.bitLength() in 3072..4096) {
            "Teacher device RSA public key is not strong enough for biometric data."
        }
        val aesKey = ByteArray(32).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val plain = ByteBuffer.allocate(4 + embedding.size * 4).putInt(embedding.size).apply {
            embedding.forEach { putFloat(it) }
        }.array()
        val aes = Cipher.getInstance("AES/GCM/NoPadding")
        aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        aes.updateAAD(aad(registrationNumber, className, policyAuthorizedAt, targetUid))
        val ciphertext = aes.doFinal(plain)
        val rsa = Cipher.getInstance("RSA/ECB/OAEPPadding")
        rsa.init(Cipher.ENCRYPT_MODE, publicKey, oaepSpec())
        val wrapped = rsa.doFinal(aesKey)
        aesKey.fill(0)
        plain.fill(0)
        return Envelope(
            Base64.encodeToString(iv, Base64.NO_WRAP),
            Base64.encodeToString(wrapped, Base64.NO_WRAP),
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        )
    }

    fun decryptForThisDevice(
        registrationNumber: String,
        className: String,
        policyAuthorizedAt: String,
        targetUid: String,
        envelope: Envelope
    ): FloatArray {
        val iv = Base64.decode(envelope.iv, Base64.NO_WRAP)
        val wrapped = Base64.decode(envelope.wrappedKey, Base64.NO_WRAP)
        val ciphertext = Base64.decode(envelope.ciphertext, Base64.NO_WRAP)
        require(iv.size == 12 && wrapped.size in 256..1024 && ciphertext.size in 20..4096) {
            "Invalid encrypted face-template envelope."
        }
        val privateKey = getOrCreateKeyPair().private
        val rsa = Cipher.getInstance("RSA/ECB/OAEPPadding")
        rsa.init(Cipher.DECRYPT_MODE, privateKey, oaepSpec())
        val aesKey = rsa.doFinal(wrapped)
        require(aesKey.size == 32) { "Invalid wrapped template key." }
        val aes = Cipher.getInstance("AES/GCM/NoPadding")
        aes.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        aes.updateAAD(aad(registrationNumber, className, policyAuthorizedAt, targetUid))
        val plain = aes.doFinal(ciphertext)
        aesKey.fill(0)
        val buffer = ByteBuffer.wrap(plain)
        val count = buffer.int
        require(count == EMBEDDING_SIZE && buffer.remaining() == count * 4) {
            "The shared SFace template has an unsupported format."
        }
        val embedding = FloatArray(count) { buffer.float }
        plain.fill(0)
        require(embedding.all { it.isFinite() }) { "The shared face template is invalid." }
        return embedding
    }

    fun deleteThisDeviceKey() {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        if (store.containsAlias(KEY_ALIAS)) store.deleteEntry(KEY_ALIAS)
    }

    private fun getOrCreateKeyPair(): java.security.KeyPair {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val existing = store.getCertificate(KEY_ALIAS)
        if (existing != null) {
            val privateKey = store.getKey(KEY_ALIAS, null) as? java.security.PrivateKey
                ?: error("This phone's biometric private key is unavailable.")
            return java.security.KeyPair(existing.publicKey, privateKey)
        }
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, KEYSTORE)
        generator.initialize(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(3072)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKeyPair()
    }

    private fun oaepSpec() = OAEPParameterSpec(
        "SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT
    )

    private fun aad(registration: String, className: String, policyAt: String, uid: String) =
        listOf("ALJAFFAR_FACE_ENVELOPE_V1", registration.trim().uppercase(), className.trim(), policyAt, uid)
            .joinToString("|").toByteArray(Charsets.UTF_8)
}
