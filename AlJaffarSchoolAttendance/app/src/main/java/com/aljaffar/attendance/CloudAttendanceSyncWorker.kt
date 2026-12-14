package com.aljaffar.attendance

import android.content.Context
import android.content.ContentValues
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.tasks.await

/**
 * Fail-closed attendance outbox uploader.
 * It intentionally requires trusted Firebase custom claims; a local app login is not cloud identity.
 */
class CloudAttendanceSyncWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val lease = try { SchoolDatabaseLock.acquire(applicationContext) } catch (_: Exception) { return Result.retry() }
        return try { performSync() } finally { lease.close() }
    }

    private suspend fun performSync(): Result {
        val auth = FirebaseAuth.getInstance()
        val user = auth.currentUser ?: return Result.success()
        val claims = try {
            user.getIdToken(true).await().claims
        } catch (_: Exception) {
            return Result.retry()
        }

        val branchId = inputData.getString("branch_id") ?: "main"
        val branch = SchoolBranchRegistry.all(applicationContext).firstOrNull { it.id==branchId } ?: return Result.success()
        val schoolId = resolveCloudSchoolId(claims, branchId) ?: return Result.success()
        val role = claims["role"] as? String ?: return Result.success()
        val enabled = claims["cloudSyncEnabled"] as? Boolean ?: false
        val studentSyncEnabled = claims["studentCloudSyncEnabled"] as? Boolean ?: false
        if (!enabled || role !in setOf("admin", "teacher") ||
            !schoolId.matches(Regex("[A-Za-z0-9_-]{3,64}"))) return Result.success()

        applicationContext.getSharedPreferences(
            "school_sync_metadata_${branchId}", Context.MODE_PRIVATE
        ).edit().putBoolean("biometric_sync_enabled", claims["biometricSyncEnabled"] == true && (role == "admin" || studentSyncEnabled)).apply()

        val assignedClasses = (claims["classIds"] as? List<*>)?.filterIsInstance<String>()
            ?.map { it.trim() }?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
        if (role == "teacher" && (assignedClasses.isEmpty() || assignedClasses.size > 30)) {
            return Result.success()
        }
        val db = SchoolDb(applicationContext, branch.id, branch.databaseName)
        try {
        val biometricAuthorized = claims["biometricSyncEnabled"] == true && (role == "admin" || studentSyncEnabled)
        if (role == "teacher" && !biometricAuthorized) {
            db.deleteAllFaceTemplates()
            SecureFaceTemplateCrypto.deleteKey()
            DeviceFaceTemplateEnvelopeCrypto.deleteThisDeviceKey()
            applicationContext.getSharedPreferences(
                "school_biometric_template_versions_${db.branchId}", Context.MODE_PRIVATE
            ).edit().clear().apply()
        }
        if (role == "teacher" && biometricAuthorized) {
            db.deleteFaceTemplatesOutsideClasses(assignedClasses)
        }
        var linkedTeacher = if (role == "teacher") db.teacherByFirebaseUid(user.uid) else null
        val repository = CloudSchoolRepository()

        // On a new teacher phone, create only a minimized local profile after the
        // server explicitly grants attendance access and the class matches its claims.
        // No local password, CNIC, father name, photo or elevated permissions are copied.
        if (role == "teacher") {
            try {
                val profile = repository.fetchTeacherProfile(schoolId, user.uid)
                    ?: return Result.retry()
                val name = profile["name"] as? String ?: return Result.success()
                val qualification = profile["qualification"] as? String ?: ""
                val className = profile["className"] as? String ?: return Result.success()
                if (className !in assignedClasses) return Result.success()
                if (linkedTeacher == null) {
                    if (claims["attendanceEnabled"] != true) return Result.success()
                    linkedTeacher = db.bootstrapTeacherFromCloud(user.uid, name, qualification, className)
                        ?: return Result.retry()
                } else if (!db.updateTeacherCloudProfile(user.uid, name, qualification, className)) {
                    return Result.retry()
                }
                val activeTeacher = linkedTeacher ?: return Result.retry()
                val cloudPermissions = repository.fetchTeacherPermissions(schoolId, user.uid)
                    ?: return Result.retry()
                if (!db.applyCloudTeacherPermissions(activeTeacher.id, cloudPermissions)) return Result.retry()
                if (!db.permission(activeTeacher.id, "attendance")) return Result.success()
            } catch (_: Exception) {
                return Result.retry()
            }
        }
        val activeTeacher = linkedTeacher
        val students = db.students().associateBy { it.id }

        // Admin publishes the minimized teacher directory mirror. The repository
        // compares fields before writing, so unchanged profiles do not create writes.
        if (role == "admin") {
            try {
                // An empty/new Admin device must never erase the existing cloud teacher directory.
                val localTeacherProfiles = db.teachers()
                if (localTeacherProfiles.any { it.firebaseUid.isNotBlank() }) {
                    repository.syncTeacherProfiles(schoolId, localTeacherProfiles)
                    val permissionRecords=localTeacherProfiles.filter { it.firebaseUid.isNotBlank() }.map { teacher ->
                        mapOf<String,Any>(
                            "teacherUid" to teacher.firebaseUid.trim(),
                            "attendance" to db.permission(teacher.id,"attendance"),
                            "students" to db.permission(teacher.id,"students"),
                            "reports" to db.permission(teacher.id,"reports"),
                            "sms" to db.permission(teacher.id,"sms"),
                            "teacherManage" to db.permission(teacher.id,"teacher_manage")
                        )
                    }
                    repository.syncTeacherPermissions(schoolId,permissionRecords)
                }
            } catch (_: Exception) {
                return Result.retry()
            }
        }


        // Publish locally detected attendance conflicts to the shared school queue.
        // Teachers can publish only their own assigned class and only with attendance permission.
        try {
            val conflictsToPublish = if (role == "admin") {
                db.unpublishedAttendanceConflicts()
            } else {
                val assigned = assignedClasses
                if (activeTeacher != null && activeTeacher.grade.trim() in assigned) {
                    db.unpublishedAttendanceConflicts(activeTeacher.grade)
                } else emptyList()
            }.take(100)
            if (conflictsToPublish.isNotEmpty()) {
                repository.publishAttendanceConflicts(schoolId, conflictsToPublish)
                db.markAttendanceConflictsCloudPublished(conflictsToPublish.map { it.id })
            }
        } catch (_: Exception) {
            return Result.retry()
        }


        // Propagate newer local edits that superseded previously published conflicts.
        try {
            val supersededToPublish = if (role == "admin") {
                db.unpublishedSupersededAttendanceConflicts()
            } else {
                val assigned = assignedClasses
                if (linkedTeacher != null && linkedTeacher.grade.trim() in assigned) {
                    db.unpublishedSupersededAttendanceConflicts(linkedTeacher.grade)
                } else emptyList()
            }.take(100)
            if (supersededToPublish.isNotEmpty()) {
                for (conflict in supersededToPublish) {
                    repository.supersedeCloudAttendanceConflict(schoolId, conflict)
                }
                db.markAttendanceConflictsCloudPublished(supersededToPublish.map { it.id })
            }
        } catch (_: Exception) {
            return Result.retry()
        }

        // Admin maintains an idempotent cloud mirror of active student records.
        // Fingerprints avoid rewriting unchanged student documents every 15 minutes.
        // Archived students are removed from the cloud mirror; only Admin can do this.
        if (role == "admin") {
            try {
                // Migrate any old-case attendance document IDs before normalizing the roster key.
                for (student in students.values) {
                    val previousRegistration = db.cloudStudentRegistrationNumber(student.id)
                    if (!previousRegistration.isNullOrBlank() &&
                        previousRegistration != student.reg &&
                        previousRegistration.equals(student.reg, ignoreCase = true) &&
                        previousRegistration.matches(Regex("[A-Za-z0-9_-]{1,100}")) &&
                        student.reg.matches(Regex("[A-Za-z0-9_-]{1,100}"))) {
                        repository.migrateLegacyAttendanceDocuments(schoolId,previousRegistration,student)
                    }
                }
                if (studentSyncEnabled) {
                    for (student in students.values) {
                        // Registration number is the stable cross-device identity for cloud documents.
                        val previousRegistration = db.cloudStudentRegistrationNumber(student.id)
                        if (!student.reg.matches(Regex("[A-Za-z0-9_-]{1,100}"))) {
                            if (!previousRegistration.isNullOrBlank()) {
                                if (previousRegistration != previousRegistration.uppercase()) {
                                    repository.deleteLegacyStudentDocument(schoolId, previousRegistration)
                                }
                                repository.deleteStudent(schoolId, previousRegistration)
                            }
                            db.clearCloudStudentSync(student.id)
                            continue
                        }
                        val fingerprint = studentFingerprint(student)
                        if (!previousRegistration.isNullOrBlank() && previousRegistration != student.reg) {
                            if (previousRegistration != previousRegistration.uppercase()) {
                                repository.deleteLegacyStudentDocument(schoolId, previousRegistration)
                            }
                            repository.deleteStudent(schoolId, previousRegistration)
                        }
                        if (db.cloudStudentFingerprint(student.id) != fingerprint ||
                            previousRegistration != student.reg) {
                            repository.uploadStudent(schoolId, student)
                            db.markCloudStudentSynced(student.id, fingerprint, student.reg)
                        }
                    }
                    val activeIds = students.keys
                    for (syncedId in db.cloudSyncedStudentIds()) {
                        if (syncedId !in activeIds) {
                            val registration = db.cloudStudentRegistrationNumber(syncedId)
                            if (!registration.isNullOrBlank()) {
                                if (registration != registration.uppercase()) {
                                    repository.deleteLegacyStudentDocument(schoolId, registration)
                                }
                                repository.deleteStudent(schoolId, registration)
                            }
                            db.clearCloudStudentSync(syncedId)
                        }
                    }
                } else {
                    // Revoking the opt-in claim also purges previously mirrored student records.
                    for (syncedId in db.cloudSyncedStudentIds()) {
                        val registration = db.cloudStudentRegistrationNumber(syncedId)
                        if (!registration.isNullOrBlank()) {
                            // Remove both canonical and pre-normalization document IDs.
                            // Otherwise an old lowercase-key student mirror could survive
                            // after the Admin revokes the student-directory opt-in.
                            if (registration != registration.uppercase()) {
                                repository.deleteLegacyStudentDocument(schoolId, registration)
                            }
                            repository.deleteStudent(schoolId, registration)
                        }
                        db.clearCloudStudentSync(syncedId)
                    }
                }
            } catch (_: Exception) {
                return Result.retry()
            }
        }

        // Download the current directory to every authorized phone. Admin gets the
        // full roster only when the explicit student-directory opt-in claim is enabled;
        // teachers receive only their trusted classIds from Firestore rules and query.
        try {
            val roster = if (role == "admin") {
                if (studentSyncEnabled) repository.fetchStudentsForAdmin(schoolId) else emptyList()
            } else {
                if (studentSyncEnabled) repository.fetchStudentsForTeacher(schoolId, assignedClasses.toList())
                else emptyList()
            }
            if (role == "admin" && roster.isNotEmpty()) {
                val allowed = roster.mapNotNull { it["className"] as? String }.toSet()
                db.mergeCloudStudents(roster, allowed)
            } else if (role == "teacher" && studentSyncEnabled) {
                db.mergeCloudStudents(roster, assignedClasses, reconcileMissing = roster.isNotEmpty())
            }
            if (studentSyncEnabled) {
                applicationContext.getSharedPreferences(
                    "school_sync_metadata_${db.branchId}", Context.MODE_PRIVATE
                ).edit()
                    .putLong("roster_last_success_epoch_ms", System.currentTimeMillis())
                    .putInt("roster_last_download_count", roster.size)
                    .putString("roster_last_result", "SUCCESS")
                    .apply()
            }
        } catch (error: Exception) {
            applicationContext.getSharedPreferences(
                "school_sync_metadata_${db.branchId}", Context.MODE_PRIVATE
            ).edit()
                .putString("roster_last_result", "FAILED")
                .putString("roster_last_error", error.localizedMessage.orEmpty().take(300))
                .apply()
            return Result.retry()
        }

        // Guardian consent is the gate for face matching on every phone.
        // Admin is the sole publisher; teachers only download their assigned classes.
        if (claims["biometricSyncEnabled"] == true && (role == "admin" || studentSyncEnabled)) {
            try {
                if (role == "admin") {
                    val consentRecords = db.faceConsentSyncRecords()
                    if (consentRecords.isNotEmpty()) {
                        repository.syncFaceConsents(schoolId, consentRecords)
                    }
                } else {
                    val consentRecords = repository.fetchFaceConsentsForTeacher(
                        schoolId, assignedClasses.toList()
                    )
                    for (record in consentRecords) {
                        val registration = record["registrationNumber"] as? String ?: continue
                        val guardian = record["guardianName"] as? String ?: continue
                        val relationship = record["relationship"] as? String ?: continue
                        val status = record["consentStatus"] as? String ?: continue
                        val recordedAt = record["recordedAt"] as? String ?: continue
                        if (status !in setOf("CONSENTED", "WITHDRAWN")) continue
                        if (!db.applyCloudFaceConsent(
                            registration, guardian, relationship, status, recordedAt
                        )) {
                            // A withdrawn consent for an absent/inactive local student
                            // is harmless; malformed records fail closed and retry.
                            if (status == "CONSENTED") return Result.retry()
                        }
                    }
                }
                val facePolicyEnabled = if (role == "admin") {
                    val enabledOnAdmin = applicationContext.getSharedPreferences(
                        "school_biometric_settings_${db.branchId}", Context.MODE_PRIVATE
                    ).getBoolean("face_recognition_enabled", true)
                    repository.syncBiometricPolicy(schoolId, enabledOnAdmin)
                    if (!enabledOnAdmin) repository.deleteAllFaceTemplateEnvelopes(schoolId)
                    enabledOnAdmin
                } else {
                    val enabledByAdmin = repository.fetchBiometricPolicyForTeacher(schoolId) ?: false
                    applicationContext.getSharedPreferences(
                        "school_biometric_settings_${db.branchId}", Context.MODE_PRIVATE
                    ).edit().putBoolean("face_recognition_enabled", enabledByAdmin).apply()
                    enabledByAdmin
                }
                applicationContext.getSharedPreferences(
                    "school_sync_metadata_${db.branchId}", Context.MODE_PRIVATE
                ).edit()
                    .putBoolean("biometric_policy_enabled", facePolicyEnabled)
                    .putLong("biometric_policy_last_success_epoch_ms", System.currentTimeMillis())
                    .apply()

                // Hybrid-encrypted biometric template distribution. The Admin unwraps
                // only its own local template, then encrypts a fresh AES envelope to each
                // authorized teacher phone's public key. No phone's private key is exported.
                val devicePrefs = applicationContext.getSharedPreferences(
                    "school_biometric_device", Context.MODE_PRIVATE
                )
                val deviceIdKey = "device_id_${user.uid}"
                val deviceId = devicePrefs.getString(deviceIdKey, null)
                    ?: java.util.UUID.randomUUID().toString().also {
                        devicePrefs.edit().putString(deviceIdKey, it).apply()
                    }
                if (role == "teacher" && facePolicyEnabled) {
                    val devicePublicKey = DeviceFaceTemplateEnvelopeCrypto.publicKeyBase64()
                    val localKeyFingerprint = DeviceFaceTemplateEnvelopeCrypto.fingerprintPublicKey(devicePublicKey)
                    repository.registerBiometricDevice(
                        schoolId,
                        deviceId,
                        devicePublicKey,
                        assignedClasses.toList()
                    )
                    val envelopes = repository.fetchFaceTemplateEnvelopesForDevice(schoolId, deviceId)
                    val localStudents = db.students().associateBy { it.reg.trim().uppercase() }
                    val versionPrefs = applicationContext.getSharedPreferences(
                        "school_biometric_template_versions_${db.branchId}", Context.MODE_PRIVATE
                    )
                    for (record in envelopes) {
                        val registration = (record["registrationNumber"] as? String)?.uppercase() ?: continue
                        val className = record["className"] as? String ?: continue
                        val consentAt = record["consentRecordedAt"] as? String ?: continue
                        if (record["targetKeyFingerprint"] != localKeyFingerprint) continue
                        val student = localStudents[registration] ?: continue
                        if (className !in assignedClasses || student.grade.trim() != className) continue
                        val consent = db.faceConsent(student.id) ?: continue
                        if (consent[2] != "CONSENTED" || consent[3] != consentAt) continue
                        val templateVersion = record["templateVersion"] as? String ?: continue
                        if (versionPrefs.getString("version_$registration", "") == templateVersion &&
                            db.loadFaceEmbedding(student.id) != null) continue
                        val envelope = DeviceFaceTemplateEnvelopeCrypto.Envelope(
                            record["iv"] as? String ?: continue,
                            record["wrappedKey"] as? String ?: continue,
                            record["ciphertext"] as? String ?: continue
                        )
                        val embedding = DeviceFaceTemplateEnvelopeCrypto.decryptForThisDevice(
                            registration, className, consentAt, user.uid, envelope
                        )
                        if (!db.storeFaceEmbedding(student.id, embedding)) {
                            embedding.fill(0f)
                            throw IllegalStateException("Could not store the encrypted template on this phone.")
                        }
                        embedding.fill(0f)
                        versionPrefs.edit().putString("version_$registration", templateVersion).apply()
                    }
                } else if (role == "admin" && facePolicyEnabled) {
                    val allDevices = repository.fetchBiometricDevicesForAdmin(schoolId)
                        .filter { it["active"] == true }
                        .sortedBy { "${it["uid"]}:${it["deviceId"]}" }
                    val now = System.currentTimeMillis()
                    val activeDevices = allDevices.filter { device ->
                        val updated = device["updatedAt"] as? com.google.firebase.Timestamp
                        updated != null && now - updated.toDate().time <= 7L * 24L * 60L * 60L * 1000L
                    }
                    for (device in allDevices) {
                        val updated = device["updatedAt"] as? com.google.firebase.Timestamp
                        if (updated == null || now - updated.toDate().time > 7L * 24L * 60L * 60L * 1000L) {
                            val uid = device["uid"] as? String ?: continue
                            val staleDeviceId = device["deviceId"] as? String ?: continue
                            repository.deleteFaceTemplateEnvelopesForDevice(schoolId, uid, staleDeviceId)
                        }
                    }
                    val devices = activeDevices
                    val localStudents = db.students().sortedBy { it.reg.trim().uppercase() }
                    val candidates = mutableListOf<Pair<Map<String, Any>, Student>>()
                    for (device in devices) {
                        val deviceClasses = (device["classIds"] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
                        if (deviceClasses.isEmpty()) continue
                        for (student in localStudents) {
                            if (student.grade.trim() in deviceClasses) {
                                val consent = db.faceConsent(student.id)
                                if (consent != null && consent[2] == "CONSENTED" && consent[3].isNotBlank() &&
                                    db.encryptedFaceTemplate(student.id) != null) {
                                    candidates += device to student
                                }
                            }
                        }
                    }
                    val cursorKey = "face_envelope_sync_cursor"
                    val start = if (candidates.isEmpty()) 0 else
                        devicePrefs.getInt(cursorKey, 0).coerceIn(0, candidates.lastIndex)
                    val batch = if (candidates.isEmpty()) emptyList() else
                        (0 until minOf(500, candidates.size)).map { candidates[(start + it) % candidates.size] }
                    val outgoing = mutableListOf<Map<String, Any>>()
                    for ((device, student) in batch) {
                        val uid = device["uid"] as? String ?: continue
                        val targetDeviceId = device["deviceId"] as? String ?: continue
                        val publicKey = device["publicKey"] as? String ?: continue
                        val consent = db.faceConsent(student.id) ?: continue
                        val localEncryptedTemplate = db.encryptedFaceTemplate(student.id) ?: continue
                        val targetKeyFingerprint = DeviceFaceTemplateEnvelopeCrypto.fingerprintPublicKey(publicKey)
                        val templateVersion = DeviceFaceTemplateEnvelopeCrypto.fingerprintLocalCiphertext(
                            localEncryptedTemplate.first, localEncryptedTemplate.second, uid, targetKeyFingerprint
                        )
                        val embedding = db.loadFaceEmbedding(student.id) ?: continue
                        try {
                            val envelope = DeviceFaceTemplateEnvelopeCrypto.encryptForDevice(
                                publicKey, student.reg, student.grade, consent[3], uid, embedding
                            )
                            outgoing += mapOf(
                                "targetUid" to uid,
                                "deviceId" to targetDeviceId,
                                "registrationNumber" to student.reg,
                                "className" to student.grade,
                                "consentRecordedAt" to consent[3],
                                "iv" to envelope.iv,
                                "wrappedKey" to envelope.wrappedKey,
                                "ciphertext" to envelope.ciphertext,
                                "targetKeyFingerprint" to targetKeyFingerprint,
                                "templateVersion" to templateVersion
                            )
                        } finally {
                            embedding.fill(0f)
                        }
                    }
                    if (outgoing.isNotEmpty()) {
                        repository.uploadFaceTemplateEnvelopes(schoolId, outgoing)
                    }
                    if (candidates.isNotEmpty()) {
                        devicePrefs.edit().putInt(cursorKey, (start + batch.size) % candidates.size).apply()
                    }
                    // Retain a withdrawal tombstone in Firestore and purge every
                    // envelope for that registration so future phones cannot fetch it.
                    for (record in db.faceConsentSyncRecords()) {
                        if (record["consentStatus"] == "WITHDRAWN") {
                            val registration = record["registrationNumber"] as? String ?: continue
                            repository.deleteFaceTemplateEnvelopesForStudent(schoolId, registration)
                        }
                    }
                }
                if (role == "teacher" && !facePolicyEnabled) {
                    db.deleteAllFaceTemplates()
                    SecureFaceTemplateCrypto.deleteKey()
                    applicationContext.getSharedPreferences(
                        "school_biometric_template_versions_${db.branchId}", Context.MODE_PRIVATE
                    ).edit().clear().apply()
                }
                if (facePolicyEnabled) {
                    applicationContext.getSharedPreferences(
                        "school_sync_metadata_${db.branchId}", Context.MODE_PRIVATE
                    ).edit()
                        .putLong("face_template_last_success_epoch_ms", System.currentTimeMillis())
                        .putString("face_template_last_result", "SUCCESS")
                        .apply()
                }

                applicationContext.getSharedPreferences(
                    "school_sync_metadata_${db.branchId}", Context.MODE_PRIVATE
                ).edit()
                    .putLong("consent_last_success_epoch_ms", System.currentTimeMillis())
                    .putString("consent_last_result", "SUCCESS")
                    .apply()
            } catch (error: Exception) {
                applicationContext.getSharedPreferences(
                    "school_sync_metadata_${db.branchId}", Context.MODE_PRIVATE
                ).edit()
                    .putString("consent_last_result", "FAILED")
                    .putString("consent_last_error", error.localizedMessage.orEmpty().take(300))
                    .apply()
                return Result.retry()
            }
        }

        val database = db.writableDatabase
        val queue = mutableListOf<QueueItem>()
        val queueSql: String
        val queueArgs: Array<String>?
        if (role == "teacher") {
            val classes = assignedClasses.toList()
            val placeholders = classes.joinToString(",") { "?" }
            queueSql = "SELECT o.id,o.student_id,o.day,o.status,o.marked_at,o.attempts FROM sync_outbox o INNER JOIN students s ON s.id=o.student_id WHERE o.state='PENDING' AND trim(s.grade) IN ($placeholders) ORDER BY o.id LIMIT 50"
            queueArgs = classes.toTypedArray()
        } else {
            queueSql = "SELECT id,student_id,day,status,marked_at,attempts FROM sync_outbox WHERE state='PENDING' ORDER BY id LIMIT 50"
            queueArgs = null
        }
        database.rawQuery(queueSql, queueArgs).use { cursor ->
            while (cursor.moveToNext()) queue += QueueItem(
                cursor.getLong(0), cursor.getLong(1), cursor.getString(2),
                cursor.getString(3), cursor.getString(4), cursor.getInt(5)
            )
        }

        for (item in queue) {
            val student = students[item.studentId]
            if (student == null) {
                updateQueue(database, item.id, "FAILED", item.attempts + 1, "Student is missing or inactive.")
                continue
            }
            if (!student.reg.matches(Regex("[A-Za-z0-9_-]{1,100}"))) {
                updateQueue(database, item.id, "FAILED", item.attempts + 1,
                    "Cloud sync requires a registration number using letters, digits, underscore or hyphen.")
                continue
            }
            try {
                repository.uploadAttendance(schoolId, student, item.day, item.status, item.markedAt)
                database.delete("sync_outbox", "id=?", arrayOf(item.id.toString()))
            } catch (e: Exception) {
                val attempts = item.attempts + 1
                val state = if (attempts >= MAX_ATTEMPTS) "FAILED" else "PENDING"
                updateQueue(database, item.id, state, attempts, e.message.orEmpty().take(500))
                if (state == "PENDING") return Result.retry()
            }
        }
        return Result.success()
        } finally {
            db.close()
        }
    }

    private fun studentFingerprint(student: Student): String {
        val canonical = listOf(
            student.id.toString(), student.reg, student.name, student.grade
        ).joinToString("\u001F")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    private fun updateQueue(db: android.database.sqlite.SQLiteDatabase, id: Long,
                            state: String, attempts: Int, error: String) {
        val values = ContentValues().apply {
            put("state", state)
            put("attempts", attempts)
            put("last_error", error)
        }
        db.update("sync_outbox", values, "id=?", arrayOf(id.toString()))
    }

    private data class QueueItem(
        val id: Long, val studentId: Long, val day: String,
        val status: String, val markedAt: String, val attempts: Int
    )

    companion object { private const val MAX_ATTEMPTS = 8 }
}
