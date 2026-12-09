package com.aljaffar.attendance

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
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

    private const val ARCHIVE_MARKER = "ALJAFFAR_ARCHIVE_V1"

    fun createArchive(database: ByteArray, photoDirectory: File): ByteArray {
        val output=ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.txt")); zip.write(ARCHIVE_MARKER.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            zip.putNextEntry(ZipEntry("school.db")); zip.write(database); zip.closeEntry()
            if(photoDirectory.exists()) photoDirectory.walkTopDown().filter { it.isFile }.forEach { file ->
                val relative=file.relativeTo(photoDirectory).invariantSeparatorsPath
                require(relative.isNotBlank() && !relative.startsWith("/") && !relative.split("/").any { it==".." })
                zip.putNextEntry(ZipEntry("photos/$relative")); file.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    fun restoreArchive(payload: ByteArray, databaseFile: File, photoDirectory: File): Boolean {
        val stagedDb=File(databaseFile.parentFile,"restore_stage.db")
        val stagedPhotos=File(databaseFile.parentFile,"restore_photos_stage")
        stagedDb.delete(); stagedPhotos.deleteRecursively()
        var total=0L; var entries=0; var hasManifest=false; var hasDb=false; val manifestBytes=ByteArrayOutputStream()
        try {
            ZipInputStream(ByteArrayInputStream(payload)).use { zip ->
                while(true) {
                    val entry=zip.nextEntry ?: break
                    entries++; require(entries<=5000) { "Backup has too many files." }
                    val name=entry.name
                    require(!name.startsWith("/") && !name.split("/").any { it==".." } && !name.contains("\\"))
                    if(!entry.isDirectory) {
                        val out=when {
                            name=="manifest.txt" -> manifestBytes
                            name=="school.db" -> stagedDb.outputStream()
                            name.startsWith("photos/") && name.length>7 -> {
                                val target=File(stagedPhotos,name.removePrefix("photos/"))
                                require(target.canonicalPath.startsWith(stagedPhotos.canonicalPath+File.separator))
                                target.parentFile?.mkdirs(); target.outputStream()
                            }
                            else -> error("Unknown backup entry.")
                        }
                        out.use { stream ->
                            val buffer=ByteArray(8192)
                            while(true) {
                                val count=zip.read(buffer); if(count<0) break
                                total+=count; require(total<=100L*1024*1024) { "Backup exceeds 100 MB." }
                                stream.write(buffer,0,count)
                            }
                            if(name=="manifest.txt") hasManifest=manifestBytes.toByteArray().toString(Charsets.UTF_8)==ARCHIVE_MARKER
                        }
                        if(name=="school.db") hasDb=true
                    }
                    zip.closeEntry()
                }
            }
            require(hasManifest && hasDb) { "Invalid school backup archive." }
            val oldDb=File(databaseFile.parentFile,"restore_old.db")
            if(databaseFile.exists()) databaseFile.copyTo(oldDb,overwrite=true)
            val oldPhotos=File(databaseFile.parentFile,"restore_old_photos")
            oldPhotos.deleteRecursively()
            if(photoDirectory.exists()) photoDirectory.copyRecursively(oldPhotos,overwrite=true)
            try {
                stagedDb.copyTo(databaseFile,overwrite=true)
                photoDirectory.deleteRecursively()
                if(stagedPhotos.exists()) stagedPhotos.copyRecursively(photoDirectory,overwrite=true)
                oldDb.delete(); oldPhotos.deleteRecursively()
            } catch(e:Exception) {
                if(oldDb.exists()) oldDb.copyTo(databaseFile,overwrite=true)
                photoDirectory.deleteRecursively()
                if(oldPhotos.exists()) oldPhotos.copyRecursively(photoDirectory,overwrite=true)
                throw e
            }
            return true
        } finally { stagedDb.delete(); stagedPhotos.deleteRecursively() }
    }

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
