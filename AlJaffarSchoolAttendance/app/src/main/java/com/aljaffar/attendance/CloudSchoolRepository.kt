package com.aljaffar.attendance

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Firestore data-access layer for the school app.
 *
 * IMPORTANT: This repository deliberately does not weaken Firestore security rules.
 * The current repository rules deny all reads/writes. Enable this layer only after
 * deploying verified tenant/role-based rules and custom claims for the school.
 */
class CloudSchoolRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {
    private fun schoolDocument(schoolId: String) =
        firestore.collection("schools").document(schoolId)

    private fun requireSignedInUid(): String =
        auth.currentUser?.uid ?: throw IllegalStateException("Please sign in before cloud sync.")

    private fun validateDay(day: String) {
        require(day.matches(Regex("\\\\d{4}-\\\\d{2}-\\\\d{2}"))) { "Date must use YYYY-MM-DD." }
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

    suspend fun uploadStudent(schoolId: String, student: Student) {
        validateSchoolId(schoolId)
        val uid = requireSignedInUid()
        val data = hashMapOf<String, Any>(
            "localId" to student.id,
            "registrationNumber" to student.reg,
            "name" to student.name,
            "fatherName" to student.father,
            "bForm" to student.bform,
            "className" to student.grade,
            "parentPhone" to student.phone,
            "updatedBy" to uid,
            "schemaVersion" to 1
        )
        schoolDocument(schoolId).collection("students")
            .document("student-${student.id}")
            .set(data, SetOptions.merge()).await()
    }

    suspend fun uploadAttendance(schoolId: String, student: Student, day: String, status: String, markedAt: String) {
        validateSchoolId(schoolId)
        val uid = requireSignedInUid()
        require(status == "Present" || status == "Absent") { "Attendance status must be Present or Absent." }
        require(day.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) { "Date must use YYYY-MM-DD." }
        val recordId = "${student.id}_$day"
        val data = hashMapOf<String, Any>(
            "localStudentId" to student.id,
            "registrationNumber" to student.reg,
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
        require(day.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) { "Date must use YYYY-MM-DD." }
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

    fun removeListener(registration: ListenerRegistration?) {
        registration?.remove()
    }
}
