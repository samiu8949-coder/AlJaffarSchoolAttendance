package com.aljaffar.attendance

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** PBKDF2 password storage for locally cached teacher credentials. */
object TeacherPassword {
    private const val ITERATIONS = 210_000
    private const val KEY_LENGTH = 256
    private const val PREFIX = "pbkdf2"
    private val random = SecureRandom()

    fun hash(password: String): String {
        require(password.length >= 8) { "Password must be at least 8 characters." }
        val salt = ByteArray(16).also(random::nextBytes)
        val derived = derive(password, salt)
        return listOf(
            PREFIX,
            ITERATIONS.toString(),
            Base64.encodeToString(salt, Base64.NO_WRAP),
            Base64.encodeToString(derived, Base64.NO_WRAP)
        ).joinToString("\\$")
    }

    fun isHashed(value: String): Boolean = value.startsWith("${PREFIX}\\$")

    fun verify(password: String, stored: String): Boolean {
        if (!isHashed(stored)) return password == stored
        val parts = stored.split("$")
        if (parts.size != 4) return false
        return runCatching {
            val iterations = parts[1].toInt()
            if (iterations !in 100_000..1_000_000) return false
            val salt = Base64.decode(parts[2], Base64.NO_WRAP)
            val expected = Base64.decode(parts[3], Base64.NO_WRAP)
            val actual = derive(password, salt, iterations)
            java.security.MessageDigest.isEqual(expected, actual)
        }.getOrDefault(false)
    }

    private fun derive(password: String, salt: ByteArray, iterations: Int = ITERATIONS): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_LENGTH)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
