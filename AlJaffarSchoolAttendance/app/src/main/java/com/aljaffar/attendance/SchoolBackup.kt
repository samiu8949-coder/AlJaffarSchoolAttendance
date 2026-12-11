package com.aljaffar.attendance

import android.database.sqlite.SQLiteDatabase
import android.content.ContentValues
import android.net.Uri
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

    /**
     * Verify the portable SQLite image before it is archived or installed.
     * This catches malformed/truncated databases before replacing live school data.
     */
    private fun requireDatabaseIntegrity(database: ByteArray) {
        require(database.isNotEmpty() && database.size <= 100 * 1024 * 1024) {
            "School database is empty or exceeds the 100 MB validation limit."
        }
        val staged = File.createTempFile("aljaffar_integrity_", ".db")
        try {
            staged.writeBytes(database)
            val sql = SQLiteDatabase.openDatabase(staged.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            try {
                val result = sql.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else "no result"
                }
                require(result.equals("ok", ignoreCase = true)) {
                    "Backup database integrity check failed: $result"
                }
            } finally { sql.close() }
        } catch (error: Throwable) {
            if (error is IllegalArgumentException) throw error
            throw IllegalArgumentException("Backup database is damaged or unreadable.", error)
        } finally { staged.delete() }
    }

    /**
     * Keystore face-template keys are device-bound and cannot be restored on another
     * phone. Exclude encrypted templates from portable backups rather than shipping
     * unusable biometric records.
     */
    private fun databaseWithoutFaceTemplates(database: ByteArray): ByteArray {
        val staged = File.createTempFile("aljaffar_backup_", ".db")
        try {
            staged.writeBytes(database)
            val sql = SQLiteDatabase.openDatabase(staged.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
            try {
                sql.execSQL("PRAGMA secure_delete=ON")
                val exists = sql.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='face_templates' LIMIT 1",
                    null
                ).use { it.moveToFirst() }
                if (exists) {
                    sql.beginTransaction()
                    try {
                        sql.delete("face_templates", null, null)
                        sql.setTransactionSuccessful()
                    } finally { sql.endTransaction() }
                    // Rebuild the portable copy so deleted device-bound biometric blobs
                    // cannot remain in unused SQLite pages inside the exported archive.
                    sql.execSQL("VACUUM")
                }
            } finally { sql.close() }
            return staged.readBytes()
        } finally { staged.delete() }
    }

    fun createArchive(database: ByteArray, photoDirectory: File, branchId:String="main"): ByteArray {
        require(database.isNotEmpty() && database.size <= 100 * 1024 * 1024) {
            "School database exceeds the 100 MB backup limit."
        }
        requireDatabaseIntegrity(database)
        val portableDatabase=databaseWithoutFaceTemplates(database)
        requireDatabaseIntegrity(portableDatabase)
        require(branchId.matches(Regex("[a-z0-9_-]{2,24}"))) { "Invalid backup branch identity." }
        val marker="$ARCHIVE_MARKER:$branchId".toByteArray(Charsets.UTF_8)
        var totalBytes=marker.size.toLong()+portableDatabase.size.toLong()
        require(totalBytes <= 100L*1024*1024) { "Backup exceeds 100 MB." }
        var entryCount=2
        val output=ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.txt")); zip.write(marker); zip.closeEntry()
            zip.putNextEntry(ZipEntry("school.db")); zip.write(portableDatabase); zip.closeEntry()
            if(photoDirectory.exists()) {
                val root=photoDirectory.canonicalFile
                photoDirectory.walkTopDown().filter { it.isFile }.forEach { file ->
                    entryCount++
                    require(entryCount <= 5000) { "Backup has too many photo files." }
                    val canonical=file.canonicalFile
                    require(canonical.path.startsWith(root.path+File.separator)) { "Photo archive contains an unsafe file path." }
                    val relative=file.relativeTo(photoDirectory).invariantSeparatorsPath
                    require(relative.isNotBlank() && !relative.startsWith("/") && !relative.split("/").any { it==".." })
                    zip.putNextEntry(ZipEntry("photos/$relative"))
                    file.inputStream().use { input ->
                        val buffer=ByteArray(8192)
                        while(true) {
                            val count=input.read(buffer)
                            if(count<0) break
                            totalBytes+=count
                            require(totalBytes<=100L*1024*1024) { "Backup exceeds 100 MB." }
                            zip.write(buffer,0,count)
                        }
                    }
                    zip.closeEntry()
                }
            }
        }
        return output.toByteArray()
    }

    /**
     * Rebase private file:// photo URIs after moving a portable school database.
     * Archive photos are staged under stagedPhotos; new URIs point at destinationPhotos.
     * Missing or non-school-private paths are cleared instead of retaining stale device paths.
     */
    fun rebasePhotoUris(databaseFile: File, stagedPhotos: File, destinationPhotos: File, photoDirectoryName:String="school_photos") {
        if(!databaseFile.isFile) return
        val sql=SQLiteDatabase.openDatabase(databaseFile.absolutePath,null,SQLiteDatabase.OPEN_READWRITE)
        try {
            listOf("students","teachers").forEach { table ->
                val columns=mutableSetOf<String>()
                sql.rawQuery("PRAGMA table_info($table)",null).use { cursor ->
                    while(cursor.moveToNext()) columns.add(cursor.getString(1))
                }
                if("photo_uri" !in columns) return@forEach
                val rows=mutableListOf<Pair<Long,String>>()
                sql.rawQuery("SELECT id,photo_uri FROM $table WHERE photo_uri LIKE 'file:%'",null).use { cursor ->
                    while(cursor.moveToNext()) rows.add(cursor.getLong(0) to (cursor.getString(1) ?: ""))
                }
                rows.forEach { (id,rawUri) ->
                    val oldPath=runCatching { Uri.parse(rawUri).path }.getOrNull().orEmpty()
                    val marker="/$photoDirectoryName/"
                    val relative=oldPath.substringAfter(marker,"")
                    val safe=relative.isNotBlank() && !relative.startsWith("/") &&
                        !relative.split("/").any { it==".." || it.isBlank() }
                    val staged=if(safe) File(stagedPhotos,relative) else null
                    val destination=if(safe) File(destinationPhotos,relative) else null
                    val valid=if(staged!=null && destination!=null) {
                        runCatching {
                            staged.canonicalPath.startsWith(stagedPhotos.canonicalPath+File.separator) &&
                                staged.isFile &&
                                destination.canonicalPath.startsWith(destinationPhotos.canonicalPath+File.separator)
                        }.getOrDefault(false)
                    } else false
                    val newUri=if(valid) Uri.fromFile(destination!!).toString() else ""
                    val values=ContentValues().apply { put("photo_uri",newUri) }
                    sql.update(table,values,"id=?",arrayOf(id.toString()))
                }
            }
        } finally { sql.close() }
    }

    fun restoreArchive(payload: ByteArray, databaseFile: File, photoDirectory: File, photoDirectoryName:String="school_photos", expectedBranchId:String="main"): Boolean {
        val parent = databaseFile.parentFile ?: error("Backup destination folder is invalid.")
        require(parent.exists() || parent.mkdirs()) { "Backup destination folder could not be created." }
        val stagedDb = File(parent, "restore_stage.db")
        val stagedPhotos = File(parent, "restore_photos_stage")
        val oldDb = File(parent, "restore_old.db")
        val oldPhotos = File(parent, "restore_old_photos")
        stagedDb.delete()
        stagedPhotos.deleteRecursively()
        oldDb.delete()
        oldPhotos.deleteRecursively()

        var total = 0L
        var entries = 0
        // Keep the pre-restore copies if rollback itself fails. Deleting these
        // files in finally would turn a recoverable failure into data loss.
        var preserveRecoveryCopies = false
        var hasManifest = false
        var hasDb = false
        val seenEntries = mutableSetOf<String>()
        val manifestBytes = ByteArrayOutputStream()
        try {
            ZipInputStream(ByteArrayInputStream(payload)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    require(entries <= 5000) { "Backup has too many files." }
                    val name = entry.name
                    require(name.isNotBlank() && !name.startsWith("/") &&
                        !name.split("/").any { it == ".." } && !name.contains("\\") &&
                        seenEntries.add(name)) { "Backup contains an unsafe or duplicate entry." }

                    if (!entry.isDirectory) {
                        val out = when {
                            name == "manifest.txt" -> {
                                require(!hasManifest) { "Backup manifest is duplicated." }
                                manifestBytes
                            }
                            name == "school.db" -> {
                                require(!hasDb) { "Backup database is duplicated." }
                                stagedDb.outputStream()
                            }
                            name.startsWith("photos/") && name.length > 7 -> {
                                val target = File(stagedPhotos, name.removePrefix("photos/"))
                                require(target.canonicalPath.startsWith(stagedPhotos.canonicalPath + File.separator)) {
                                    "Backup contains an unsafe photo path."
                                }
                                require(!target.exists()) { "Backup contains a duplicate photo." }
                                target.parentFile?.let { require(it.exists() || it.mkdirs()) }
                                target.outputStream()
                            }
                            else -> error("Unknown backup entry.")
                        }
                        out.use { stream ->
                            val buffer = ByteArray(8192)
                            var entryBytes=0L
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                entryBytes+=count
                                total += count
                                require(total <= 100L * 1024 * 1024) { "Backup exceeds 100 MB." }
                                if(name=="manifest.txt") require(entryBytes<=64L) { "Backup manifest is invalid or too large." }
                                stream.write(buffer, 0, count)
                            }
                        }
                        if (name == "manifest.txt") {
                            val manifest=manifestBytes.toByteArray().toString(Charsets.UTF_8)
                            hasManifest = manifest=="$ARCHIVE_MARKER:$expectedBranchId" || (expectedBranchId=="main" && manifest==ARCHIVE_MARKER)
                        }
                        if (name == "school.db") hasDb = true
                    }
                    zip.closeEntry()
                }
            }
            require(hasManifest && hasDb) { "Invalid school backup archive." }
            // Also sanitize older archive files that may contain device-bound templates.
            databaseWithoutFaceTemplates(stagedDb.readBytes()).let { stagedDb.writeBytes(it) }
            requireDatabaseIntegrity(stagedDb.readBytes())
            rebasePhotoUris(stagedDb,stagedPhotos,photoDirectory,photoDirectoryName)

            val hadOriginalDb = databaseFile.exists()
            if (hadOriginalDb) databaseFile.copyTo(oldDb, overwrite = true)
            val hadOriginalPhotos = photoDirectory.exists()
            if (hadOriginalPhotos) photoDirectory.copyRecursively(oldPhotos, overwrite = true)

            try {
                require(stagedDb.copyTo(databaseFile, overwrite = true).let { it.length() > 0L }) {
                    "Restored database could not be installed."
                }
                photoDirectory.deleteRecursively()
                if (stagedPhotos.exists()) {
                    stagedPhotos.copyRecursively(photoDirectory, overwrite = true)
                    require(photoDirectory.exists()) { "Restored photos could not be installed." }
                }
            } catch (error: Throwable) {
                var rollbackError: Throwable? = null
                fun attemptRollback(action: () -> Unit) {
                    try {
                        action()
                    } catch (failure: Throwable) {
                        if (rollbackError == null) rollbackError = failure
                        else rollbackError?.addSuppressed(failure)
                    }
                }

                attemptRollback {
                    if (hadOriginalDb && oldDb.isFile) {
                        oldDb.copyTo(databaseFile, overwrite = true)
                        require(databaseFile.isFile && databaseFile.length() == oldDb.length()) {
                            "Original database rollback could not be verified."
                        }
                    } else {
                        require(databaseFile.delete() || !databaseFile.exists()) {
                            "Failed to remove the incomplete restored database."
                        }
                    }
                }
                attemptRollback {
                    require(photoDirectory.deleteRecursively() || !photoDirectory.exists()) {
                        "Failed to clear the incomplete restored photo directory."
                    }
                    if (hadOriginalPhotos) {
                        require(oldPhotos.isDirectory) { "Original photo recovery copy is missing." }
                        oldPhotos.copyRecursively(photoDirectory, overwrite = true)
                        require(photoDirectory.isDirectory) { "Original photo rollback could not be verified." }
                    }
                }

                if (rollbackError != null) {
                    preserveRecoveryCopies = true
                    throw IllegalStateException(
                        "Restore failed and automatic rollback was incomplete. Recovery copies were retained in app-private storage.",
                        error
                    ).also { it.addSuppressed(rollbackError!!) }
                }
                throw error
            }
            return true
        } finally {
            stagedDb.delete()
            stagedPhotos.deleteRecursively()
            if (!preserveRecoveryCopies) {
                oldDb.delete()
                oldPhotos.deleteRecursively()
            }
        }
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
        require(data.size <= 102 * 1024 * 1024) { "Encrypted backup exceeds the supported file size." }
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
