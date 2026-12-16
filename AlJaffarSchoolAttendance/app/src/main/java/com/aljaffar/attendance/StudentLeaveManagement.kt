@file:OptIn(ExperimentalMaterial3Api::class)

package com.aljaffar.attendance

import android.content.ContentValues
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class StudentLeaveRequest(
    val id: Long,
    val studentId: Long,
    val studentName: String,
    val grade: String,
    val startDay: String,
    val endDay: String,
    val reason: String,
    val requestedBy: String,
    val requesterRole: String,
    val state: String,
    val createdAt: String,
    val reviewedBy: String
)

private fun leaveTimestamp(): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

private fun validLeaveSchoolDay(value: String): Boolean = try {
    val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
    val parsed = formatter.parse(value)
    parsed != null && formatter.format(parsed) == value
} catch (_: Exception) {
    false
}

/** Branch-local leave register. Approved leave is excluded from automatic absent marking. */
fun SchoolDb.ensureStudentLeaveSchema() {
    writableDatabase.execSQL(
        """
        CREATE TABLE IF NOT EXISTS student_leave_requests(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            student_id INTEGER NOT NULL,
            start_day TEXT NOT NULL,
            end_day TEXT NOT NULL,
            reason TEXT NOT NULL,
            requested_by TEXT NOT NULL,
            requester_role TEXT NOT NULL,
            state TEXT NOT NULL DEFAULT 'PENDING',
            created_at TEXT NOT NULL,
            reviewed_by TEXT NOT NULL DEFAULT '',
            reviewed_at TEXT NOT NULL DEFAULT '',
            review_note TEXT NOT NULL DEFAULT '',
            FOREIGN KEY(student_id) REFERENCES students(id)
        )
        """.trimIndent()
    )
    writableDatabase.execSQL(
        "CREATE INDEX IF NOT EXISTS idx_student_leave_dates ON student_leave_requests(state,start_day,end_day)"
    )
}

fun SchoolDb.submitStudentLeave(
    studentId: Long,
    startDay: String,
    endDay: String,
    reason: String,
    requestedBy: String,
    requesterRole: String
): Boolean {
    if (studentId <= 0L || !validLeaveSchoolDay(startDay) || !validLeaveSchoolDay(endDay) ||
        startDay > endDay || reason.isBlank() || requestedBy.isBlank() ||
        requesterRole !in setOf("Admin", "Teacher")) return false

    val active = readableDatabase.rawQuery(
        "SELECT 1 FROM students WHERE id=? AND active=1",
        arrayOf(studentId.toString())
    ).use { it.moveToFirst() }
    if (!active) return false

    val overlap = readableDatabase.rawQuery(
        """
        SELECT 1 FROM student_leave_requests
        WHERE student_id=? AND state IN ('PENDING','APPROVED')
          AND start_day<=? AND end_day>=?
        LIMIT 1
        """.trimIndent(),
        arrayOf(studentId.toString(), endDay, startDay)
    ).use { it.moveToFirst() }
    if (overlap) return false

    val values = ContentValues().apply {
        put("student_id", studentId)
        put("start_day", startDay)
        put("end_day", endDay)
        put("reason", reason.trim())
        put("requested_by", requestedBy.trim())
        put("requester_role", requesterRole)
        put("state", "PENDING")
        put("created_at", leaveTimestamp())
    }
    return writableDatabase.insert("student_leave_requests", null, values) != -1L
}

fun SchoolDb.studentLeaveRequests(limit: Int = 300): List<StudentLeaveRequest> {
    val out = mutableListOf<StudentLeaveRequest>()
    readableDatabase.rawQuery(
        """
        SELECT r.id,r.student_id,COALESCE(s.name,''),COALESCE(s.grade,''),
               r.start_day,r.end_day,r.reason,r.requested_by,r.requester_role,
               r.state,r.created_at,r.reviewed_by
        FROM student_leave_requests r
        LEFT JOIN students s ON s.id=r.student_id
        ORDER BY CASE r.state WHEN 'PENDING' THEN 0 ELSE 1 END, r.start_day DESC, r.id DESC
        LIMIT ?
        """.trimIndent(),
        arrayOf(limit.coerceIn(1, 1000).toString())
    ).use {
        while (it.moveToNext()) out.add(
            StudentLeaveRequest(
                it.getLong(0), it.getLong(1), it.getString(2), it.getString(3),
                it.getString(4), it.getString(5), it.getString(6), it.getString(7),
                it.getString(8), it.getString(9), it.getString(10), it.getString(11)
            )
        )
    }
    return out
}

fun SchoolDb.reviewStudentLeave(
    requestId: Long,
    approve: Boolean,
    reviewer: String,
    note: String = ""
): Boolean {
    if (requestId <= 0L || reviewer.isBlank()) return false
    val values = ContentValues().apply {
        put("state", if (approve) "APPROVED" else "REJECTED")
        put("reviewed_by", reviewer.trim())
        put("reviewed_at", leaveTimestamp())
        put("review_note", note.trim())
    }
    return writableDatabase.update(
        "student_leave_requests",
        values,
        "id=? AND state='PENDING'",
        arrayOf(requestId.toString())
    ) == 1
}

fun SchoolDb.hasApprovedStudentLeave(studentId: Long, day: String): Boolean {
    if (studentId <= 0L || !validLeaveSchoolDay(day)) return false
    return readableDatabase.rawQuery(
        """
        SELECT 1 FROM student_leave_requests
        WHERE student_id=? AND state='APPROVED' AND start_day<=? AND end_day>=?
        LIMIT 1
        """.trimIndent(),
        arrayOf(studentId.toString(), day, day)
    ).use { it.moveToFirst() }
}

@Composable
fun StudentLeaveManagementPage(
    db: SchoolDb,
    role: String,
    teacherId: Long,
    username: String,
    onChange: () -> Unit
) {
    var refresh by remember { mutableIntStateOf(0) }
    var selectedStudentId by remember { mutableLongStateOf(-1L) }
    var startDay by remember { mutableStateOf(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())) }
    var endDay by remember { mutableStateOf(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())) }
    var reason by remember { mutableStateOf("") }
    var reviewNote by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    val students = remember(refresh, role, teacherId) {
        if (role == "Teacher") db.studentsForTeacher(teacherId) else db.students()
    }
    val selectedStudent = students.firstOrNull { it.id == selectedStudentId }
    val requests = remember(refresh) { db.studentLeaveRequests() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Student Leave Management", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text("Submit leave requests and track approval. Approved leave is excluded from the automatic absent cutoff; it does not overwrite attendance already recorded.")
        var expanded by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
            OutlinedTextField(
                value = selectedStudent?.let { "${it.name} • ${it.grade} • ${it.reg}" } ?: "",
                onValueChange = {},
                readOnly = true,
                label = { Text("Select student") },
                placeholder = { Text("Choose a student") },
                modifier = Modifier.menuAnchor().fillMaxWidth()
            )
            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                students.forEach { student ->
                    DropdownMenuItem(
                        text = { Text("${student.name} • ${student.grade} • ${student.reg}") },
                        onClick = { selectedStudentId = student.id; expanded = false }
                    )
                }
            }
        }
        OutlinedTextField(startDay, { startDay = it }, label = { Text("Leave from (YYYY-MM-DD)") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(endDay, { endDay = it }, label = { Text("Leave to (YYYY-MM-DD)") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(reason, { reason = it }, label = { Text("Reason for leave") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
        Button(
            onClick = {
                val ok = db.submitStudentLeave(
                    selectedStudentId, startDay, endDay, reason, username.ifBlank { role }, role
                )
                feedback = if (ok) {
                    reason = ""
                    refresh++
                    onChange()
                    "Leave request submitted for Admin approval."
                } else {
                    "Could not submit. Check student, dates, reason, or an overlapping pending/approved leave."
                }
            },
            enabled = selectedStudentId > 0L && reason.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Submit Leave Request") }

        if (feedback.isNotBlank()) Text(feedback, color = MaterialTheme.colorScheme.primary)
        HorizontalDivider()
        Text(if (role == "Admin") "Leave requests • Admin review" else "Leave requests • Your assigned class", fontWeight = FontWeight.Bold)
        OutlinedTextField(reviewNote, { reviewNote = it }, label = { Text("Optional Admin review note") }, modifier = Modifier.fillMaxWidth())
        val visibleRequests = if (role == "Admin") requests else requests.filter { request ->
            request.requesterRole == "Teacher" && request.requestedBy == username
        }
        if (visibleRequests.isEmpty()) Text("No leave requests found.")
        LazyColumn(
            modifier = Modifier.weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(visibleRequests, key = { it.id }) { request ->
                Card {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(request.studentName, fontWeight = FontWeight.Bold)
                        Text("${request.grade} • ${request.startDay} to ${request.endDay}")
                        Text("Reason: ${request.reason}")
                        Text("Requested by: ${request.requestedBy} • ${request.state}")
                        if (request.state != "PENDING" && request.reviewedBy.isNotBlank()) {
                            Text("Reviewed by: ${request.reviewedBy}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (role == "Admin" && request.state == "PENDING") {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        if (db.reviewStudentLeave(request.id, true, username.ifBlank { "Admin" }, reviewNote)) {
                                            reviewNote = ""; feedback = "Leave approved."; refresh++; onChange()
                                        } else feedback = "This request was already reviewed."
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Approve") }
                                OutlinedButton(
                                    onClick = {
                                        if (db.reviewStudentLeave(request.id, false, username.ifBlank { "Admin" }, reviewNote)) {
                                            reviewNote = ""; feedback = "Leave rejected."; refresh++; onChange()
                                        } else feedback = "This request was already reviewed."
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Reject") }
                            }
                        }
                    }
                }
            }
        }
    }
}
