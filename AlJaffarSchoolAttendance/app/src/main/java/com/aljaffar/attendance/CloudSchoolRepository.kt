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
 * Root firestore.rules defines tenant/role-based access. Cloud use still requires
 * those rules to be deployed and trusted custom claims to be provisioned server-side.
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

    private fun validateStudent(student: Student) {
        require(student.id > 0L) { "Student identifier must be positive." }
        require(student.name.isNotBlank() && student.grade.isNotBlank()) {
            "Student name and class are required for cloud sync."
        }
        require(student.reg.length <= 100 && student.name.length <= 200 && student.father.length <= 200) {
            "Student details exceed the supported cloud field length."
        }
        require(student.grade.length <= 80 && student.phone.length <= 40 && student.bform.length <= 40) {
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

    suspend fun deleteStudent(schoolId: String, studentId: Long) {
        validateSchoolId(schoolId)
        require(studentId > 0L) { "Student identifier must be positive." }
        requireSignedInUid()
        schoolDocument(schoolId).collection("students")
            .document("student-$studentId")
            .delete().await()
    }

    suspend fun uploadAttendance(schoolId: String, student: Student, day: String, status: String, markedAt: String) {
        validateSchoolId(schoolId)
        validateStudent(student)
        validateMarkedAt(markedAt)
        val uid = requireSignedInUid()
        require(status == "Present" || status == "Absent") { "Attendance status must be Present or Absent." }
        validateDay(day)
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

    fun removeListener(registration: ListenerRegistration?) {
        registration?.remove()
    }
}
