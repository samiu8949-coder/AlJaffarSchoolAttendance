package com.aljaffar.attendance

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object SchoolBackup {
    private val magic = byteArrayOf(0x41,0x4A,0x42,0x41,0x43,0x4B,0x30,0x31)
    private const val ITERATIONS = 250_000
    private const val KEY_BITS = 256

    fun encrypt(plain: ByteArray, password: String): ByteArray {
        require(password.length >= 10) { "Password must be at least 10 characters." }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, derive(password, salt), GCMParameterSpec(128, iv))
        cipher.updateAAD(magic)
        val encrypted = cipher.doFinal(plain)
        return ByteBuffer.allocate(magic.size + 4 + salt.size + iv.size + encrypted.size)
            .put(magic).putInt(ITERATIONS).put(salt).put(iv).put(encrypted).array()
    }

    fun decrypt(data: ByteArray, password: String): ByteArray {
        require(data.size > 56) { "Backup file is incomplete." }
        val buffer = ByteBuffer.wrap(data)
        val header = ByteArray(magic.size).also { buffer.get(it) }
        require(header.contentEquals(magic)) { "Invalid backup format." }
        val rounds = buffer.int
        require(rounds in 100_000..1_000_000) { "Unsupported backup encryption settings." }
        val salt = ByteArray(16).also { buffer.get(it) }
        val iv = ByteArray(12).also { buffer.get(it) }
        val encrypted = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, derive(password, salt, rounds), GCMParameterSpec(128, iv))
        cipher.updateAAD(magic)
        return try { cipher.doFinal(encrypted) } catch (_: Exception) {
            throw IllegalArgumentException("Wrong password or damaged backup file.")
        }
    }

    private fun derive(password: String, salt: ByteArray, rounds: Int = ITERATIONS): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, rounds, KEY_BITS)
        return try {
            val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            SecretKeySpec(key, "AES")
        } finally { spec.clearPassword() }
    }
}
