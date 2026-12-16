package com.aljaffar.attendance

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Firestore data-access layer for the school app.
 *
 * IMPORTANT: This repository deliberately does not weaken Firestore security rules.
 * Root firestore.rules defines tenant/role-based access. Cloud use still requires
 * those rules to be deployed and trusted custom claims to be provisioned server-side.
 */
internal fun hasTrustedSchoolTenant(claims: Map<String, Any>, schoolId: String): Boolean {
    val role = claims["role"] as? String ?: return false
    val branchTenants = (claims["schoolIds"] as? List<*>)?.filterIsInstance<String>()
    return when (role) {
        // Admins retain access to their base tenant and any explicitly granted branches.
        "admin" -> (claims["schoolId"] as? String) == schoolId ||
            branchTenants?.contains(schoolId) == true
        // A teacher with an explicit schoolIds allow-list must be restricted to that
        // list. Only legacy teachers without a valid list may use the base schoolId.
        "teacher" -> if (branchTenants != null) {
            branchTenants.contains(schoolId)
        } else {
            (claims["schoolId"] as? String) == schoolId
        }
        else -> false
    }
}

class CloudSchoolRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {
    private fun schoolDocument(schoolId: String) =
        firestore.collection("schools").document(schoolId)

    private fun requireSignedInUid(): String =
        auth.currentUser?.uid ?: throw IllegalStateException("Please sign in before cloud sync.")

    private fun validateDay(day: String) {
        require(day.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) { "Date must use YYYY-MM-DD." }
        val parsed = runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }.parse(day)
        }.getOrNull()
        require(parsed != null && SimpleDateFormat("yyyy-MM-dd", Locale.US).format(parsed) == day) {
            "Attendance date is not a valid calendar date."
        }
    }

    private fun validateSchoolId(schoolId: String) {
        require(schoolId.matches(Regex("[A-Za-z0-9_-]{3,64}"))) { "Invalid school identifier." }
    }


    private fun attendanceConflictDocumentId(conflict: AttendanceConflict): String {
        val registration = conflict.registrationNumber.trim().uppercase(Locale.US)
        val versions = listOf(
            conflict.localStatus to conflict.localMarkedAt,
            conflict.cloudStatus to conflict.cloudMarkedAt
        ).sortedWith(compareBy<Pair<String, String>>({ it.first }, { it.second }))
        val canonical = listOf(
            registration, conflict.day,
            versions[0].first, versions[0].second,
            versions[1].first, versions[1].second
        ).joinToString("|")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "conflict_$digest"
    }

    private fun validateStudent(student: Student) {
        require(student.id > 0L) { "Student identifier must be positive." }
        require(student.name.isNotBlank() && student.grade.isNotBlank()) {
            "Student name and class are required for cloud sync."
        }
        require(student.reg.matches(Regex("[A-Za-z0-9_-]{1,100}")) && student.name.length <= 200 && student.grade.length <= 80) {
            "Student details exceed the supported cloud field length."
        }
    }

    private fun validateMarkedAt(markedAt: String) {
        require(markedAt.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"))) {
            "Attendance timestamp must use YYYY-MM-DD HH:mm:ss."
        }
        val parsed = runCatching {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { isLenient = false }.parse(markedAt)
        }.getOrNull()
        require(parsed != null && SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(parsed) == markedAt) {
            "Attendance timestamp is not a valid date and time."
        }
    }

    suspend fun uploadStudent(schoolId: String, student: Student) {
        validateSchoolId(schoolId)
        validateStudent(student)
        val uid = requireSignedInUid()
        val data = hashMapOf<String, Any>(
            "localId" to student.id,
            "registrationNumber" to student.reg.trim().uppercase(Locale.US),
            "name" to student.name,
            "className" to student.grade,
            "updatedBy" to uid,
            "schemaVersion" to 1
        )
        schoolDocument(schoolId).collection("students")
            .document("student-${student.reg.trim().uppercase(Locale.US)}")
            .set(data, SetOptions.merge()).await()
    }

    /** Remove a pre-normalization document ID during the uppercase-key migration. */
    /**
     * Migrate legacy lowercase attendance document IDs before the app normalizes
     * registration numbers. Upload the canonical document first, then delete old.
     */
    suspend fun migrateLegacyAttendanceDocuments(
        schoolId: String,
        originalRegistrationNumber: String,
        student: Student
    ): Int {
        validateSchoolId(schoolId)
        requireSignedInUid()
        require(originalRegistrationNumber.matches(Regex("[A-Za-z0-9_-]{1,100}"))) {
            "Invalid legacy registration number."
        }
        val collection = schoolDocument(schoolId).collection("attendance")
        var query = collection.whereEqualTo("registrationNumber", originalRegistrationNumber).limit(300)
        var migrated = 0
        while (true) {
            val snapshot = query.get().await()
            val documents = snapshot.documents
            for (document in documents) {
                val data = document.data ?: continue
                val day = data["day"] as? String ?: throw IllegalStateException("Legacy attendance has no date.")
                val status = data["status"] as? String ?: throw IllegalStateException("Legacy attendance has no status.")
                val markedAt = data["markedAt"] as? String ?: throw IllegalStateException("Legacy attendance has no timestamp.")
                uploadAttendance(schoolId, student, day, status, markedAt)
                document.reference.delete().await()
                migrated++
            }
            if (documents.size < 300) break
            query = collection.whereEqualTo("registrationNumber", originalRegistrationNumber)
                .startAfter(documents.last()).limit(300)
            if (migrated > 20000) throw IllegalStateException("Too many legacy attendance rows to migrate in one run.")
        }
        return migrated
    }

    suspend fun deleteLegacyStudentDocument(schoolId: String, originalRegistrationNumber: String) {
        validateSchoolId(schoolId)
        require(originalRegistrationNumber.matches(Regex("[A-Za-z0-9_-]{1,100}"))) {
            "Invalid legacy student registration number."
        }
        requireSignedInUid()
        schoolDocument(schoolId).collection("students")
            .document("student-$originalRegistrationNumber")
            .delete().await()
    }

    suspend fun deleteStudent(schoolId: String, registrationNumber: String) {
        validateSchoolId(schoolId)
        require(registrationNumber.matches(Regex("[A-Za-z0-9_-]{1,100}"))) { "Invalid student registration number." }
        requireSignedInUid()
        schoolDocument(schoolId).collection("students")
            .document("student-${registrationNumber.trim().uppercase(Locale.US)}")
            .delete().await()
    }

    suspend fun uploadAttendance(schoolId: String, student: Student, day: String, status: String, markedAt: String) {
        validateSchoolId(schoolId)
        validateStudent(student)
        validateMarkedAt(markedAt)
        val uid = requireSignedInUid()
        require(status in setOf("Present", "Absent", "Late")) { "Attendance status must be Present, Absent or Late." }
        validateDay(day)
        val canonicalRegistration = student.reg.trim().uppercase(Locale.US)
        val recordId = "${canonicalRegistration}_$day"
        val data = hashMapOf<String, Any>(
            "localStudentId" to student.id,
            "registrationNumber" to canonicalRegistration,
            "studentName" to student.name,
            "className" to student.grade,
            "day" to day,
            "status" to status,
            "markedAt" to markedAt,
            "updatedBy" to uid,
            "schemaVersion" to 1
        )
        schoolDocument(schoolId).collection("attendance")
            .document(recordId).set(data, SetOptions.merge()).await()
    }

    fun observeStudents(
        schoolId: String,
        onData: (List<Map<String, Any>>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        validateSchoolId(schoolId)
        requireSignedInUid()
        return schoolDocument(schoolId).collection("students")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }
                onData(snapshot?.documents?.mapNotNull { it.data } ?: emptyList())
            }
    }

    fun observeAttendance(
        schoolId: String,
        day: String,
        onData: (List<Map<String, Any>>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        validateSchoolId(schoolId)
        requireSignedInUid()
        validateDay(day)
        return schoolDocument(schoolId).collection("attendance")
            .whereEqualTo("day", day)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }
                onData(snapshot?.documents?.mapNotNull { it.data } ?: emptyList())
            }
    }

    /**
     * Class-scoped listeners for Firebase-authenticated teachers.
     *
     * Firestore rules are authorization checks, not filters. These queries include
     * the teacher's trusted classIds so Firestore can prove every returned document
     * belongs to an assigned class. Never call the broad Admin listeners for a teacher.
     */
    fun observeStudentsForTeacher(
        schoolId: String,
        assignedClassIds: List<String>,
        onData: (List<Map<String, Any>>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        validateSchoolId(schoolId)
        requireSignedInUid()
        val classes = assignedClassIds.map(String::trim).filter(String::isNotEmpty).distinct()
        require(classes.isNotEmpty()) { "No classes are assigned to this teacher." }
        require(classes.size <= 30) { "A teacher can subscribe to at most 30 classes at once." }
        require(classes.all { it.length <= 80 }) { "An assigned class name is too long." }

        val registration = schoolDocument(schoolId).collection("students")
            .whereIn("className", classes)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }
                onData(snapshot?.documents?.mapNotNull { it.data } ?: emptyList())
            }
        return registration
    }

    /** Full roster download is restricted to the trusted Admin and explicit student mirror opt-in. */
    suspend fun fetchStudentsForAdmin(schoolId: String): List<Map<String, Any>> {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before downloading the school roster.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "admin" &&
            claims["cloudSyncEnabled"] == true &&
            claims["studentCloudSyncEnabled"] == true &&
            hasTrustedSchoolTenant(claims, schoolId)) {
            "Only the opted-in trusted school Admin can download the full student directory."
        }
        val collection = schoolDocument(schoolId).collection("students")
        var query = collection.orderBy("registrationNumber").limit(300)
        val output = mutableListOf<Map<String, Any>>()
        while (true) {
            val snapshot = query.get().await()
            val documents = snapshot.documents
            output.addAll(documents.mapNotNull { it.data })
            require(output.size <= 20000) { "The student roster exceeds the 20,000-record safety limit." }
            if (documents.size < 300) break
            query = collection.orderBy("registrationNumber").startAfter(documents.last()).limit(300)
        }
        return output
    }

    /**
     * Guardian consent mirror. Admin is the only writer; teachers may read only
     * consent documents for their trusted assigned classes. Biometric templates
     * are deliberately not included in this collection.
     */
    suspend fun syncFaceConsents(schoolId: String, records: List<Map<String, Any>>): Int {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before biometric template sync.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "admin" && claims["cloudSyncEnabled"] == true &&
            claims["biometricSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId)) {
            "Only an opted-in trusted Admin can publish guardian consent status."
        }
        var written = 0
        for (record in records.take(20000)) {
            val registration = record["registrationNumber"] as? String ?: continue
            val className = record["className"] as? String ?: continue
            val guardian = record["guardianName"] as? String ?: continue
            val relationship = record["relationship"] as? String ?: continue
            val status = record["consentStatus"] as? String ?: continue
            val recordedAt = record["recordedAt"] as? String ?: continue
            require(registration.matches(Regex("[A-Za-z0-9_-]{1,100}")) &&
                className.isNotBlank() && className.length <= 80 &&
                guardian.isNotBlank() && guardian.length <= 200 &&
                relationship.isNotBlank() && relationship.length <= 80 &&
                status in setOf("CONSENTED", "WITHDRAWN") &&
                recordedAt.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"))) {
                "A guardian consent record contains invalid fields."
            }
            val documentId = "consent-${registration.trim().uppercase(Locale.US)}"
            val data = hashMapOf<String, Any>(
                "registrationNumber" to registration.trim().uppercase(Locale.US),
                "className" to className.trim(),
                "guardianName" to guardian.trim(),
                "relationship" to relationship.trim(),
                "consentStatus" to status,
                "recordedAt" to recordedAt,
                "updatedBy" to user.uid,
                "schemaVersion" to 1
            )
            val reference = schoolDocument(schoolId).collection("faceConsents").document(documentId)
            val existing = reference.get().await().data
            val unchanged = existing != null &&
                existing["registrationNumber"] == data["registrationNumber"] &&
                existing["className"] == data["className"] &&
                existing["guardianName"] == data["guardianName"] &&
                existing["relationship"] == data["relationship"] &&
                existing["consentStatus"] == data["consentStatus"] &&
                existing["recordedAt"] == data["recordedAt"] &&
                existing["schemaVersion"] == 1
            if (!unchanged) {
                reference.set(data, SetOptions.merge()).await()
                written++
            }
        }
        return written
    }

    /** Admin publishes the school-wide face-recognition master switch. */
    suspend fun syncBiometricPolicy(schoolId: String, enabled: Boolean) {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before policy sync.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "admin" && claims["cloudSyncEnabled"] == true &&
            claims["biometricSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId)) {
            "Only the trusted opted-in Admin can change school biometric policy."
        }
        schoolDocument(schoolId).collection("biometricPolicy").document("current").set(
            hashMapOf(
                "faceRecognitionEnabled" to enabled,
                "updatedBy" to user.uid,
                "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                "schemaVersion" to 1
            ), SetOptions.merge()
        ).await()
    }

    /** Teacher devices read the centrally managed Admin switch. */
    suspend fun fetchBiometricPolicyForTeacher(schoolId: String): Boolean? {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before policy download.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "teacher" && claims["cloudSyncEnabled"] == true &&
            claims["biometricSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId)) {
            "This teacher account is not authorized to read school biometric policy."
        }
        val data = schoolDocument(schoolId).collection("biometricPolicy")
            .document("current").get().await().data ?: return null
        return data["faceRecognitionEnabled"] as? Boolean
    }

    /** Register the signed-in teacher phone's public key. Private keys never leave Android Keystore. */
    suspend fun registerBiometricDevice(
        schoolId: String,
        deviceId: String,
        publicKey: String,
        assignedClasses: List<String>
    ) {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before device registration.")
        val claims = user.getIdToken(true).await().claims
        val classes = assignedClasses.map(String::trim).filter(String::isNotEmpty).distinct()
        val trustedClasses = (claims["classIds"] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
        require(claims["role"] == "teacher" && claims["cloudSyncEnabled"] == true &&
            claims["biometricSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId) &&
            classes.isNotEmpty() && classes.size <= 30 && classes.all { it.length <= 80 } &&
            deviceId.matches(Regex("[A-Za-z0-9_-]{16,80}")) && publicKey.length in 300..3000 &&
            trustedClasses.toSet() == classes.toSet() && trustedClasses.size == classes.size) {
            "This phone is not authorized to register for face-template synchronization."
        }
        val data = hashMapOf<String, Any>(
            "uid" to user.uid,
            "deviceId" to deviceId,
            "publicKey" to publicKey,
            "classIds" to trustedClasses,
            "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
            "active" to true,
            "schemaVersion" to 1
        )
        schoolDocument(schoolId).collection("biometricDevices")
            .document("${user.uid}_$deviceId").set(data, SetOptions.merge()).await()
    }

    /** Admin reads the public keys of currently active teacher devices. */
    suspend fun fetchBiometricDevicesForAdmin(schoolId: String): List<Map<String, Any>> {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before device sync.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "admin" && claims["cloudSyncEnabled"] == true &&
            claims["biometricSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId)) {
            "Only the opted-in trusted Admin can distribute face templates."
        }
        return schoolDocument(schoolId).collection("biometricDevices")
            .orderBy("updatedAt", com.google.firebase.firestore.Query.Direction.DESCENDING)
            .limit(200).get().await().documents.mapNotNull { it.data }
    }

    /** Admin writes a separate hybrid-encrypted envelope for each authorized phone. */
    suspend fun uploadFaceTemplateEnvelopes(
        schoolId: String,
        envelopes: List<Map<String, Any>>
    ): Int {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before template sync.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "admin" && claims["cloudSyncEnabled"] == true &&
            claims["biometricSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId)) {
            "Only the opted-in trusted Admin can distribute face templates."
        }
        var written = 0
        for (item in envelopes.take(500)) {
            val uid = item["targetUid"] as? String ?: continue
            val deviceId = item["deviceId"] as? String ?: continue
            val registration = item["registrationNumber"] as? String ?: continue
            val className = item["className"] as? String ?: continue
            val policyAt = item["policyAuthorizedAt"] as? String ?: continue
            val iv = item["iv"] as? String ?: continue
            val wrappedKey = item["wrappedKey"] as? String ?: continue
            val ciphertext = item["ciphertext"] as? String ?: continue
            val targetKeyFingerprint = item["targetKeyFingerprint"] as? String ?: continue
            val templateVersion = item["templateVersion"] as? String ?: continue
            require(uid.isNotBlank() && uid.length <= 128 &&
                deviceId.matches(Regex("[A-Za-z0-9_-]{16,80}")) &&
                registration.matches(Regex("[A-Za-z0-9_-]{1,100}")) &&
                className.isNotBlank() && className.length <= 80 &&
                policyAt.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")) &&
                iv.length <= 64 && wrappedKey.length <= 2048 && ciphertext.length <= 8192 &&
                targetKeyFingerprint.matches(Regex("[a-f0-9]{64}")) &&
                templateVersion.matches(Regex("[a-f0-9]{64}"))) {
                "A face-template envelope contains invalid fields."
            }
            val canonical = listOf(uid, deviceId, registration.uppercase(Locale.US)).joinToString("|")
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val data = hashMapOf<String, Any>(
                "targetUid" to uid,
                "deviceId" to deviceId,
                "registrationNumber" to registration.uppercase(Locale.US),
                "className" to className,
                "policyAuthorizedAt" to policyAt,
                "iv" to iv,
                "wrappedKey" to wrappedKey,
                "ciphertext" to ciphertext,
                "targetKeyFingerprint" to targetKeyFingerprint,
                "templateVersion" to templateVersion,
                "updatedBy" to user.uid,
                "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                "schemaVersion" to 1
            )
            val reference = schoolDocument(schoolId).collection("faceTemplateEnvelopes")
                .document("envelope_$digest")
            val existing = reference.get().await().data
            val unchanged = existing != null &&
                existing["targetUid"] == uid &&
                existing["deviceId"] == deviceId &&
                existing["registrationNumber"] == registration.uppercase(Locale.US) &&
                existing["className"] == className &&
                existing["policyAuthorizedAt"] == policyAt &&
                existing["targetKeyFingerprint"] == targetKeyFingerprint &&
                existing["templateVersion"] == templateVersion &&
                existing["schemaVersion"] == 1
            if (!unchanged) {
                reference.set(data, SetOptions.merge()).await()
                written++
            }
        }
        return written
    }

    /** Teacher can fetch only envelopes addressed to the signed-in UID. */
    suspend fun fetchFaceTemplateEnvelopesForDevice(
        schoolId: String,
        deviceId: String
    ): List<Map<String, Any>> {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before template download.")
        val claims = user.getIdToken(true).await().claims
        val classes = (claims["classIds"] as? List<*>)?.filterIsInstance<String>()
            ?.map(String::trim)?.filter(String::isNotEmpty)?.distinct() ?: emptyList()
        require(claims["role"] == "teacher" && claims["cloudSyncEnabled"] == true &&
            claims["studentCloudSyncEnabled"] == true && claims["biometricSyncEnabled"] == true &&
            hasTrustedSchoolTenant(claims, schoolId) && classes.isNotEmpty() && classes.size <= 30 &&
            deviceId.matches(Regex("[A-Za-z0-9_-]{16,80}"))) {
            "This teacher device is not authorized to download face templates."
        }
        val collection = schoolDocument(schoolId).collection("faceTemplateEnvelopes")
        var query = collection.whereEqualTo("targetUid", user.uid)
            .whereIn("className", classes).limit(400)
        val output = mutableListOf<Map<String, Any>>()
        while (true) {
            val snapshot = query.get().await()
            val documents = snapshot.documents
            output.addAll(documents.mapNotNull { it.data }.filter { it["deviceId"] == deviceId })
            require(output.size <= 20000) { "Too many face-template envelopes for this teacher account." }
            if (documents.size < 400) break
            query = collection.whereEqualTo("targetUid", user.uid)
                .whereIn("className", classes).startAfter(documents.last()).limit(400)
        }
        return output
    }

    suspend fun fetchFaceConsentsForTeacher(
        schoolId: String,
        assignedClassIds: List<String>
    ): List<Map<String, Any>> {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before biometric template sync.")
        val claims = user.getIdToken(true).await().claims
        val classes = assignedClassIds.map(String::trim).filter(String::isNotEmpty).distinct()
        require(claims["role"] == "teacher" && claims["cloudSyncEnabled"] == true &&
            claims["biometricSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId) &&
            classes.isNotEmpty() && classes.size <= 30) {
            "This teacher account is not authorized for guardian-biometric template synchronization."
        }
        val snapshot = schoolDocument(schoolId).collection("faceConsents")
            .whereIn("className", classes).get().await()
        return snapshot.documents.mapNotNull { it.data }
    }

    suspend fun fetchStudentsForTeacher(
        schoolId: String,
        assignedClassIds: List<String>
    ): List<Map<String, Any>> {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before downloading students.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "teacher" && claims["cloudSyncEnabled"] == true &&
            claims["studentCloudSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId)) {
            "This teacher account is not authorized for student-directory synchronization."
        }
        val classes = assignedClassIds.map(String::trim).filter(String::isNotEmpty).distinct()
        val trustedClasses = (claims["classIds"] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
        require(classes.isNotEmpty() && classes.size <= 30 && classes.all { it.length <= 80 } &&
            classes.toSet() == trustedClasses) {
            "The assigned class list is invalid for a Firestore query."
        }
        val snapshot = schoolDocument(schoolId).collection("students")
            .whereIn("className", classes)
            .get().await()
        return snapshot.documents.mapNotNull { it.data }
    }

    /** Admin-only historical attendance fetch for the currently authorized branch tenant. */
    suspend fun fetchAttendanceForAdmin(
        schoolId: String,
        fromDay: String,
        toDay: String
    ): List<Map<String, Any>> {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before downloading attendance history.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "admin" && claims["cloudSyncEnabled"] == true &&
            hasTrustedSchoolTenant(claims, schoolId)) {
            "Only the trusted Admin for this branch can download its attendance history."
        }
        validateDay(fromDay)
        validateDay(toDay)
        require(fromDay <= toDay) { "Report start date must not be after the end date." }
        val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
        val from = dateFormat.parse(fromDay) ?: throw IllegalArgumentException("Invalid report start date.")
        val to = dateFormat.parse(toDay) ?: throw IllegalArgumentException("Invalid report end date.")
        require((to.time - from.time) / 86400000L + 1L <= 366L) {
            "Cloud history download is limited to 366 days per request."
        }
        val collection = schoolDocument(schoolId).collection("attendance")
        var query = collection.whereGreaterThanOrEqualTo("day", fromDay)
            .whereLessThanOrEqualTo("day", toDay).orderBy("day").limit(300)
        val output = mutableListOf<Map<String, Any>>()
        while (true) {
            val snapshot = query.get().await()
            val documents = snapshot.documents
            output.addAll(documents.mapNotNull { it.data })
            require(output.size <= 20000) {
                "This branch report contains more than 20,000 cloud rows. Narrow the date range."
            }
            if (documents.size < 300) break
            query = query.startAfter(documents.last())
        }
        return output
    }

    /**
     * Fetch historical attendance for a teacher's trusted class list.
     * The range is bounded by the caller's report dates and remains query-compatible
     * with the assignedTeacher Firestore rules.
     */
    suspend fun fetchAttendanceForTeacher(
        schoolId: String,
        fromDay: String,
        toDay: String,
        assignedClassIds: List<String>
    ): List<Map<String, Any>> {
        validateSchoolId(schoolId)
        requireSignedInUid()
        validateDay(fromDay)
        validateDay(toDay)
        require(fromDay <= toDay) { "Report start date must not be after the end date." }
        val classes = assignedClassIds.map(String::trim).filter(String::isNotEmpty).distinct()
        require(classes.isNotEmpty()) { "No classes are assigned to this teacher." }
        require(classes.size <= 30 && classes.all { it.length <= 80 }) {
            "The assigned class list exceeds Firestore query limits."
        }
        val collection = schoolDocument(schoolId).collection("attendance")
        var query = collection
            .whereGreaterThanOrEqualTo("day", fromDay)
            .whereLessThanOrEqualTo("day", toDay)
            .whereIn("className", classes)
            .orderBy("day")
            .limit(300)
        val output = mutableListOf<Map<String, Any>>()
        while (true) {
            val snapshot = query.get().await()
            val documents = snapshot.documents
            output.addAll(documents.mapNotNull { it.data })
            if (output.size > 20000) {
                throw IllegalStateException("This report contains more than 20,000 cloud rows. Narrow the date range.")
            }
            if (documents.size < 300) break
            query = query.startAfter(documents.last())
        }
        return output
    }

    fun observeAttendanceForTeacher(
        schoolId: String,
        day: String,
        assignedClassIds: List<String>,
        onData: (List<Map<String, Any>>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        validateSchoolId(schoolId)
        requireSignedInUid()
        validateDay(day)
        val classes = assignedClassIds.map(String::trim).filter(String::isNotEmpty).distinct()
        require(classes.isNotEmpty()) { "No classes are assigned to this teacher." }
        require(classes.size <= 30) { "A teacher can subscribe to at most 30 classes at once." }
        require(classes.all { it.length <= 80 }) { "An assigned class name is too long." }

        val registration = schoolDocument(schoolId).collection("attendance")
            .whereEqualTo("day", day)
            .whereIn("className", classes)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }
                onData(snapshot?.documents?.mapNotNull { it.data } ?: emptyList())
            }
        return registration
    }


    /**
     * Admin-only, minimized teacher profile mirror.
     * Never uploads CNIC, father name, login username, password, photo, or permissions.
     */
    suspend fun syncTeacherProfiles(schoolId: String, teachers: List<Teacher>): Pair<Int, Int> {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before teacher profile sync.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "admin" &&
            claims["cloudSyncEnabled"] == true &&
            hasTrustedSchoolTenant(claims, schoolId)) {
            "Only the trusted school Admin can sync teacher profiles."
        }
        val linked = teachers.filter { it.firebaseUid.isNotBlank() }
        require(linked.map { it.firebaseUid.trim() }.distinct().size == linked.size) {
            "A Firebase account is linked to more than one local teacher."
        }
        var uploaded = 0
        var unchanged = 0
        val collection = schoolDocument(schoolId).collection("teacherProfiles")
        val linkedUids = linked.map { it.firebaseUid.trim() }.toSet()
        for (teacher in linked) {
            val uid = teacher.firebaseUid.trim()
            require(uid.length in 1..128 &&
                teacher.name.isNotBlank() && teacher.name.length <= 200 &&
                teacher.qualification.length <= 160 &&
                teacher.grade.isNotBlank() && teacher.grade.length <= 80) {
                "A linked teacher profile contains invalid fields."
            }
            val reference = collection.document(uid)
            val existing = reference.get().await().data
            val same = existing != null && existing["teacherUid"] == uid &&
                existing["name"] == teacher.name.trim() &&
                existing["qualification"] == teacher.qualification.trim() &&
                existing["className"] == teacher.grade.trim() &&
                (existing["schemaVersion"] as? Number)?.toInt() == 1
            if (same) {
                unchanged++
                continue
            }
            val data = hashMapOf<String, Any>(
                "teacherUid" to uid,
                "name" to teacher.name.trim(),
                "qualification" to teacher.qualification.trim(),
                "className" to teacher.grade.trim(),
                "updatedBy" to user.uid,
                "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                "schemaVersion" to 1
            )
            reference.set(data).await()
            uploaded++
        }

        // Remove stale cloud profiles after successful upserts. This prevents a
        // deleted/unlinked teacher account from retaining access to an old profile.
        val existingProfiles = collection.get().await()
        existingProfiles.documents
            .filter { it.id !in linkedUids }
            .forEach { it.reference.delete().await() }
        return uploaded to unchanged
    }

    /** Admin mirrors branch-local teacher permission flags into this branch tenant. */
    suspend fun syncTeacherPermissions(schoolId: String, records: List<Map<String, Any>>): Pair<Int,Int> {
        validateSchoolId(schoolId)
        val user=auth.currentUser ?: throw IllegalStateException("Please sign in before permission sync.")
        val claims=user.getIdToken(true).await().claims
        require(claims["role"]=="admin" && claims["cloudSyncEnabled"]==true && hasTrustedSchoolTenant(claims,schoolId)) {
            "Only the trusted Admin can sync branch teacher permissions."
        }
        val collection=schoolDocument(schoolId).collection("teacherPermissions")
        val linked=records.take(500)
        val linkedUids=linked.mapNotNull { it["teacherUid"] as? String }.toSet()
        require(linkedUids.size==linked.size && linkedUids.all { it.isNotBlank() && it.length<=128 }) {
            "Teacher permission records contain duplicate or invalid UIDs."
        }
        val fields=listOf("attendance","students","reports","sms","teacherManage")
        var uploaded=0
        var unchanged=0
        for(record in linked) {
            val uid=record["teacherUid"] as String
            require(fields.all { record[it] is Boolean }) { "A teacher permission flag is missing or invalid." }
            val data=hashMapOf<String,Any>(
                "teacherUid" to uid,
                "attendance" to (record["attendance"] as Boolean),
                "students" to (record["students"] as Boolean),
                "reports" to (record["reports"] as Boolean),
                "sms" to (record["sms"] as Boolean),
                "teacherManage" to (record["teacherManage"] as Boolean),
                "updatedBy" to user.uid,
                "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                "schemaVersion" to 1
            )
            val ref=collection.document(uid)
            val old=ref.get().await().data
            val same=old!=null && fields.all { old[it]==data[it] } && old["teacherUid"]==uid
            if(same) unchanged++ else { ref.set(data).await();uploaded++ }
        }
        val existing=collection.get().await()
        existing.documents.filter { it.id !in linkedUids }.forEach { it.reference.delete().await() }
        return uploaded to unchanged
    }

    /** Teachers may download only their own branch-specific permission flags. */
    suspend fun fetchTeacherPermissions(schoolId: String, teacherUid: String): Map<String,Boolean>? {
        validateSchoolId(schoolId)
        val user=auth.currentUser ?: throw IllegalStateException("Please sign in with the teacher cloud account.")
        require(user.uid==teacherUid) { "A teacher may only fetch their own permission record." }
        val claims=user.getIdToken(true).await().claims
        require(claims["role"]=="teacher" && claims["cloudSyncEnabled"]==true && hasTrustedSchoolTenant(claims,schoolId)) {
            "This teacher account is not authorized for this branch permission record."
        }
        val data=schoolDocument(schoolId).collection("teacherPermissions").document(teacherUid).get().await().data ?: return null
        return mapOf(
            "attendance" to (data["attendance"] as? Boolean ?: return null),
            "students" to (data["students"] as? Boolean ?: return null),
            "reports" to (data["reports"] as? Boolean ?: return null),
            "sms" to (data["sms"] as? Boolean ?: return null),
            "teacher_manage" to (data["teacherManage"] as? Boolean ?: return null)
        )
    }

    /** A teacher can fetch only their own profile document; Firestore rules enforce this too. */
    suspend fun deleteFaceTemplateEnvelopesForDevice(
        schoolId: String,
        targetUid: String,
        deviceId: String
    ): Int {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before device revocation.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "admin" && claims["cloudSyncEnabled"] == true &&
            claims["biometricSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId)) {
            "Only the trusted Admin can revoke device template envelopes."
        }
        require(targetUid.isNotBlank() && targetUid.length <= 128 &&
            deviceId.matches(Regex("[A-Za-z0-9_-]{16,80}")))
        val snapshot = schoolDocument(schoolId).collection("faceTemplateEnvelopes")
            .whereEqualTo("targetUid", targetUid).get().await()
        val matching = snapshot.documents.filter { it.getString("deviceId") == deviceId }
        matching.forEach { it.reference.delete().await() }
        return matching.size
    }

    suspend fun deleteAllFaceTemplateEnvelopes(schoolId: String): Int {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before template deletion.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "admin" && claims["cloudSyncEnabled"] == true &&
            claims["biometricSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId)) {
            "Only the trusted Admin can revoke distributed face templates."
        }
        val collection = schoolDocument(schoolId).collection("faceTemplateEnvelopes")
        var query = collection.limit(400)
        var deleted = 0
        while (true) {
            val snapshot = query.get().await()
            val documents = snapshot.documents
            if (documents.isEmpty()) break
            for (document in documents) {
                document.reference.delete().await()
                deleted++
            }
            if (documents.size < 400) break
            query = collection.limit(400)
        }
        return deleted
    }

    suspend fun deleteFaceTemplateEnvelopesForStudent(
        schoolId: String,
        registrationNumber: String
    ): Int {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before template deletion.")
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "admin" && claims["cloudSyncEnabled"] == true &&
            claims["biometricSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId)) {
            "Only the trusted Admin can revoke distributed face templates."
        }
        require(registrationNumber.matches(Regex("[A-Za-z0-9_-]{1,100}")))
        val snapshot = schoolDocument(schoolId).collection("faceTemplateEnvelopes")
            .whereEqualTo("registrationNumber", registrationNumber.uppercase(Locale.US))
            .get().await()
        snapshot.documents.forEach { it.reference.delete().await() }
        return snapshot.size()
    }

    suspend fun fetchTeacherProfile(schoolId: String, teacherUid: String): Map<String, Any>? {
        validateSchoolId(schoolId)
        require(teacherUid.isNotBlank() && teacherUid.length <= 128) {
            "Invalid teacher account identifier."
        }
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in with the teacher cloud account.")
        require(user.uid == teacherUid) { "A teacher may only fetch their own cloud profile." }
        val claims = user.getIdToken(true).await().claims
        require(claims["role"] == "teacher" &&
            claims["cloudSyncEnabled"] == true &&
            hasTrustedSchoolTenant(claims, schoolId)) {
            "This Firebase account is not authorized to read a teacher profile."
        }
        return schoolDocument(schoolId).collection("teacherProfiles")
            .document(teacherUid).get().await().data
    }


    /**
     * Publish locally detected attendance conflicts to the shared school queue.
     * Conflict IDs are deterministic and version pairs are canonicalized, so two
     * devices observing the same disagreement create one shared review item.
     */
    suspend fun publishAttendanceConflicts(
        schoolId: String,
        conflicts: List<AttendanceConflict>
    ): Int {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in before conflict sync.")
        val claims = user.getIdToken(true).await().claims
        val role = claims["role"] as? String ?: ""
        val classIds = (claims["classIds"] as? List<*>)?.filterIsInstance<String>()
            ?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
        require(claims["cloudSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId) &&
            role in setOf("admin", "teacher")) {
            "This Firebase account is not authorized for school conflict sync."
        }
        var processed = 0
        for (conflict in conflicts) {
            val registration = conflict.registrationNumber.trim().uppercase(Locale.US)
            require(registration.matches(Regex("[A-Za-z0-9_-]{1,100}")) &&
                conflict.studentName.isNotBlank() && conflict.studentName.length <= 200 &&
                conflict.grade.isNotBlank() && conflict.grade.length <= 80) {
                "A conflict contains invalid student details."
            }
            validateDay(conflict.day)
            validateMarkedAt(conflict.localMarkedAt)
            validateMarkedAt(conflict.cloudMarkedAt)
            validateMarkedAt(conflict.detectedAt)
            require(conflict.localStatus in setOf("Present", "Absent", "Late") &&
                conflict.cloudStatus in setOf("Present", "Absent", "Late") &&
                conflict.localStatus != conflict.cloudStatus) {
                "A conflict must contain two different valid attendance statuses."
            }
            if (role == "teacher") {
                require(conflict.grade in classIds) {
                    "A teacher may publish conflicts only for assigned classes."
                }
            }
            val versions = listOf(
                conflict.localStatus to conflict.localMarkedAt,
                conflict.cloudStatus to conflict.cloudMarkedAt
            ).sortedWith(compareBy<Pair<String, String>>({ it.first }, { it.second }))
            val documentId = attendanceConflictDocumentId(conflict)
            val reference = schoolDocument(schoolId).collection("attendanceConflicts").document(documentId)
            val data = hashMapOf<String, Any>(
                "registrationNumber" to registration,
                "studentName" to conflict.studentName.trim(),
                "className" to conflict.grade.trim(),
                "day" to conflict.day,
                "versionOneStatus" to versions[0].first,
                "versionOneMarkedAt" to versions[0].second,
                "versionTwoStatus" to versions[1].first,
                "versionTwoMarkedAt" to versions[1].second,
                "cloudUpdatedBy" to conflict.cloudUpdatedBy.take(128),
                "detectedAt" to conflict.detectedAt,
                "detectedBy" to user.uid,
                "state" to "PENDING",
                "resolution" to "",
                "resolvedAt" to "",
                "resolvedBy" to "",
                "schemaVersion" to 1
            )
            firestore.runTransaction { transaction ->
                val snapshot = transaction.get(reference)
                if (snapshot.exists()) false else {
                    transaction.set(reference, data)
                    true
                }
            }.await()
            // Existing deterministic documents count as published too; they must not loop forever.
            processed++
        }
        return processed
    }


    /** Mark a shared queue item superseded when a newer local edit replaces its snapshots. */
    suspend fun supersedeCloudAttendanceConflict(
        schoolId: String,
        conflict: AttendanceConflict
    ): Boolean {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in to sync conflict updates.")
        val claims = user.getIdToken(true).await().claims
        val role = claims["role"] as? String ?: ""
        require(claims["cloudSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId) &&
            role in setOf("admin", "teacher")) {
            "This Firebase account is not authorized to update school conflicts."
        }
        val classes = (claims["classIds"] as? List<*>)?.filterIsInstance<String>()
            ?.map { it.trim() }?.toSet() ?: emptySet()
        if (role == "teacher") {
            require(conflict.grade in classes) {
                "A teacher may update conflicts only for assigned classes."
            }
        }
        val reference = schoolDocument(schoolId).collection("attendanceConflicts")
            .document(attendanceConflictDocumentId(conflict))
        val current = reference.get().await()
        if (!current.exists() || current.getString("state") != "PENDING") return false
        if (current.getString("className") != conflict.grade.trim()) return false
        reference.update(
            mapOf(
                "state" to "SUPERSEDED",
                "resolution" to "NEW_LOCAL_EDIT",
                "resolvedBy" to user.uid,
                "resolvedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
            )
        ).await()
        return true
    }

    /** Fetch the shared pending queue, scoped by trusted role and teacher class claims. */
    suspend fun fetchOpenAttendanceConflicts(schoolId: String): List<CloudAttendanceConflict> {
        validateSchoolId(schoolId)
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in to view cloud conflicts.")
        val claims = user.getIdToken(true).await().claims
        val role = claims["role"] as? String ?: ""
        require(claims["cloudSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId) &&
            role in setOf("admin", "teacher")) {
            "This Firebase account is not authorized to view school conflicts."
        }
        val classes = (claims["classIds"] as? List<*>)?.filterIsInstance<String>()
            ?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct() ?: emptyList()
        if (role == "teacher" && classes.isEmpty()) return emptyList()
        val collection = schoolDocument(schoolId).collection("attendanceConflicts")
        val query = if (role == "admin") {
            collection.whereEqualTo("state", "PENDING")
                .orderBy("detectedAt", com.google.firebase.firestore.Query.Direction.DESCENDING)
        } else {
            collection.whereEqualTo("state", "PENDING")
                .whereIn("className", classes.take(30))
                .orderBy("detectedAt", com.google.firebase.firestore.Query.Direction.DESCENDING)
        }
        return query.limit(200).get().await().documents.mapNotNull { document ->
            val data = document.data ?: return@mapNotNull null
            val conflict = CloudAttendanceConflict(
                id = document.id,
                registrationNumber = data["registrationNumber"] as? String ?: "",
                studentName = data["studentName"] as? String ?: "",
                grade = data["className"] as? String ?: "",
                day = data["day"] as? String ?: "",
                versionOneStatus = data["versionOneStatus"] as? String ?: "",
                versionOneMarkedAt = data["versionOneMarkedAt"] as? String ?: "",
                versionTwoStatus = data["versionTwoStatus"] as? String ?: "",
                versionTwoMarkedAt = data["versionTwoMarkedAt"] as? String ?: "",
                cloudUpdatedBy = data["cloudUpdatedBy"] as? String ?: "",
                detectedAt = data["detectedAt"] as? String ?: "",
                detectedBy = data["detectedBy"] as? String ?: ""
            )
            if (conflict.registrationNumber.matches(Regex("[A-Za-z0-9_-]{1,100}")) &&
                conflict.grade.isNotBlank() && conflict.day.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) &&
                conflict.versionOneStatus in setOf("Present", "Absent", "Late") &&
                conflict.versionTwoStatus in setOf("Present", "Absent", "Late") &&
                conflict.versionOneStatus != conflict.versionTwoStatus) conflict else null
        }
    }

    /** Resolve a shared conflict once; Firestore rules enforce Admin/assigned-teacher scope. */
    /** Resolve a shared conflict atomically so only one device can choose the winning version. */
    suspend fun resolveCloudAttendanceConflict(
        schoolId: String,
        conflictId: String,
        chooseVersionOne: Boolean
    ): Boolean {
        validateSchoolId(schoolId)
        require(conflictId.matches(Regex("conflict_[a-f0-9]{64}"))) { "Invalid conflict identifier." }
        val user = auth.currentUser ?: throw IllegalStateException("Please sign in to resolve cloud conflicts.")
        val claims = user.getIdToken(true).await().claims
        val role = claims["role"] as? String ?: ""
        require(claims["cloudSyncEnabled"] == true && hasTrustedSchoolTenant(claims, schoolId) &&
            role in setOf("admin", "teacher")) {
            "This Firebase account is not authorized to resolve school conflicts."
        }
        val classes = (claims["classIds"] as? List<*>)?.filterIsInstance<String>()
            ?.map { it.trim() }?.toSet() ?: emptySet()
        val reference = schoolDocument(schoolId).collection("attendanceConflicts").document(conflictId)
        return firestore.runTransaction { transaction ->
            val current = transaction.get(reference)
            if (!current.exists() || current.getString("state") != "PENDING") {
                false
            } else {
                val grade = current.getString("className") ?: ""
                require(role != "teacher" || grade in classes) {
                    "A teacher may resolve conflicts only for assigned classes."
                }
                transaction.update(
                    reference,
                    mapOf(
                        "state" to "RESOLVED",
                        "resolution" to if (chooseVersionOne) "VERSION_1" else "VERSION_2",
                        "resolvedBy" to user.uid,
                        "resolvedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
                    )
                )
                true
            }
        }.await()
    }

    fun removeListener(registration: ListenerRegistration?) {
        registration?.remove()
    }
}

/**
 * Reusable, fail-closed historical attendance download for a Firebase-authenticated
 * local Teacher. Returns null for an offline/local-only teacher session.
 */
suspend fun syncTeacherAttendanceRange(
    db: SchoolDb,
    teacherId: Long,
    assignedGrade: String,
    fromDay: String,
    toDay: String
): Pair<Int, Int>? {
    require(teacherId > 0L && assignedGrade.isNotBlank()) { "A valid teacher and assigned class are required." }
    val format = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
    val from = format.parse(fromDay) ?: throw IllegalArgumentException("Invalid report start date.")
    val to = format.parse(toDay) ?: throw IllegalArgumentException("Invalid report end date.")
    require(from.time <= to.time) { "Report start date must not be after the end date." }
    require(((to.time - from.time) / 86400000L) + 1L <= 366L) {
        "Cloud history download is limited to 366 days per request."
    }
    val user = FirebaseAuth.getInstance().currentUser ?: return null
    val claims = user.getIdToken(true).await().claims
    val schoolId = resolveCloudSchoolId(claims, db.branchId) ?: return null
    val classIds = (claims["classIds"] as? List<*>)?.filterIsInstance<String>()?.map { it.trim() } ?: emptyList()
    require(
        claims["role"] == "teacher" &&
            claims["cloudSyncEnabled"] == true &&
            schoolId.matches(Regex("[A-Za-z0-9_-]{3,64}")) &&
            assignedGrade in classIds
    ) { "Cloud report access is not authorized for this teacher/class." }
    val repository = CloudSchoolRepository()
    val roster = repository.fetchStudentsForTeacher(schoolId,listOf(assignedGrade))
    val rows = repository.fetchAttendanceForTeacher(
        schoolId, fromDay, toDay, listOf(assignedGrade)
    )
    val merged = withContext(Dispatchers.IO) {
        db.mergeCloudStudents(roster,setOf(assignedGrade))
        db.mergeCloudAttendance(rows, teacherId, setOf(assignedGrade))
    }
    return rows.size to merged
}


/**
 * Admin-only report reconciliation for the selected branch. The tenant is resolved
 * from the refreshed Firebase claims; no caller-supplied branch tenant is trusted.
 * Student directory download remains behind the explicit studentCloudSyncEnabled opt-in.
 */
suspend fun syncAdminAttendanceRange(
    db: SchoolDb,
    fromDay: String,
    toDay: String
): Pair<Int, Int>? {
    val format = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
    val from = format.parse(fromDay) ?: throw IllegalArgumentException("Invalid report start date.")
    val to = format.parse(toDay) ?: throw IllegalArgumentException("Invalid report end date.")
    require(from.time <= to.time) { "Report start date must not be after the end date." }
    require((to.time - from.time) / 86400000L + 1L <= 366L) {
        "Cloud history download is limited to 366 days per request."
    }
    val user = FirebaseAuth.getInstance().currentUser ?: return null
    val claims = user.getIdToken(true).await().claims
    val schoolId = resolveCloudSchoolId(claims, db.branchId) ?: return null
    require(claims["role"] == "admin" && claims["cloudSyncEnabled"] == true &&
        schoolId.matches(Regex("[A-Za-z0-9_-]{3,64}"))) {
        "Cloud report access is not authorized for this branch Admin."
    }
    val repository = CloudSchoolRepository()
    val roster = if (claims["studentCloudSyncEnabled"] == true) {
        repository.fetchStudentsForAdmin(schoolId)
    } else emptyList()
    val rows = repository.fetchAttendanceForAdmin(schoolId, fromDay, toDay)
    val merged = withContext(Dispatchers.IO) {
        if (roster.isNotEmpty()) {
            val rosterClasses = roster.mapNotNull { it["className"] as? String }.toSet()
            db.mergeCloudStudents(roster, rosterClasses)
        }
        val localClasses = db.students().map { it.grade.trim() }.filter { it.isNotBlank() }.toSet()
        db.mergeCloudAttendance(rows, 0L, localClasses, "Admin cloud sync")
    }
    return rows.size to merged
}
