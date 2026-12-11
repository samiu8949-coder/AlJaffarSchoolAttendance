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
    private const val DELIMITER = "\$"
    private val random = SecureRandom()

    /** Returns a user-facing reason when a newly chosen password is too weak. */
    fun validateNewPassword(password: String): String? {
        if (password.length < 10) return "Password must contain at least 10 characters."
        if (password.none { it.isUpperCase() }) return "Password must include at least one uppercase letter."
        if (password.none { it.isLowerCase() }) return "Password must include at least one lowercase letter."
        if (password.none { it.isDigit() }) return "Password must include at least one number."
        if (password.none { !it.isLetterOrDigit() }) return "Password must include at least one special character."
        return null
    }

    fun hash(password: String): String {
        val salt = ByteArray(16).also(random::nextBytes)
        val derived = derive(password, salt)
        return listOf(
            PREFIX,
            ITERATIONS.toString(),
            Base64.encodeToString(salt, Base64.NO_WRAP),
            Base64.encodeToString(derived, Base64.NO_WRAP)
        ).joinToString(DELIMITER)
    }

    fun isHashed(value: String): Boolean = value.startsWith(PREFIX + DELIMITER)

    fun verify(password: String, stored: String): Boolean {
        if (!isHashed(stored)) return password == stored
        val parts = stored.split(DELIMITER)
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
