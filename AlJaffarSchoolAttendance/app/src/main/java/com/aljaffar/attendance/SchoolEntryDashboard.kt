package com.aljaffar.attendance

import android.content.ContentValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await

data class SchoolEntryStudent(val studentId: Long, val name: String, val registration: String, val grade: String, val firstSeen: String)

private fun entryDayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    .apply { timeZone = TimeZone.getTimeZone("Asia/Karachi") }.format(Date())

private fun entryTimestamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    .apply { timeZone = TimeZone.getTimeZone("Asia/Karachi") }.format(Date())

/** Records a confident, one-to-one biometric match once per student per Pakistan calendar day. */
fun SchoolDb.recordRecognizedSchoolEntries(studentIds: List<Long>, source: String): Int {
    val database = writableDatabase
    database.execSQL(
        "CREATE TABLE IF NOT EXISTS school_entry_events(" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER NOT NULL, entry_day TEXT NOT NULL, " +
            "first_seen TEXT NOT NULL, source TEXT NOT NULL DEFAULT 'FACE_SCAN', UNIQUE(student_id,entry_day))"
    )
    var inserted = 0
    database.beginTransaction()
    try {
        val day = entryDayKey()
        studentIds.distinct().forEach { studentId ->
            if (studentId > 0L) {
                val values = ContentValues().apply {
                    put("student_id", studentId)
                    put("entry_day", day)
                    put("first_seen", entryTimestamp())
                    put("source", source.take(40))
                }
                if (database.insertWithOnConflict("school_entry_events", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE) != -1L) {
                    inserted++
                }
            }
        }
        database.setTransactionSuccessful()
    } finally {
        database.endTransaction()
    }
    return inserted
}

fun SchoolDb.schoolEntryStudentsForToday(): List<SchoolEntryStudent> {
    val database = writableDatabase
    database.execSQL(
        "CREATE TABLE IF NOT EXISTS school_entry_events(" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER NOT NULL, entry_day TEXT NOT NULL, " +
            "first_seen TEXT NOT NULL, source TEXT NOT NULL DEFAULT 'FACE_SCAN', UNIQUE(student_id,entry_day))"
    )
    val result = mutableListOf<SchoolEntryStudent>()
    database.rawQuery(
        "SELECT e.student_id, COALESCE(s.name,''), COALESCE(s.reg,''), COALESCE(s.grade,''), e.first_seen " +
            "FROM school_entry_events e LEFT JOIN students s ON s.id=e.student_id " +
            "WHERE e.entry_day=? ORDER BY e.first_seen",
        arrayOf(entryDayKey())
    ).use { cursor ->
        while (cursor.moveToNext()) {
            result.add(SchoolEntryStudent(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getString(4)))
        }
    }
    return result
}

@Composable
fun SchoolEntryDashboardPage(db: SchoolDb, onReviewUnknown: () -> Unit) {
    val today = remember { entryDayKey() }
    val entries = remember(today) { db.schoolEntryStudentsForToday() }
    val classes = remember(entries) { entries.map { it.grade }.filter { it.isNotBlank() }.distinct().size }
    var pendingUnknown by remember { mutableIntStateOf(-1) }
    var pendingStatus by remember { mutableStateOf("Checking pending Admin reviews…") }
    LaunchedEffect(today, db.branchId) {
        try {
            val user = FirebaseAuth.getInstance().currentUser ?: error("Admin sign-in required")
            val token = user.getIdToken(false).await()
            val schoolId = token.claims["schoolId"] as? String ?: error("School account is not configured")
            val snapshot = FirebaseFirestore.getInstance().collection("schools").document(schoolId)
                .collection("unrecognizedFaceSnapshots").whereEqualTo("state", "PENDING").get().await()
            pendingUnknown = snapshot.documents.count { document ->
                document.getString("branchId") == db.branchId &&
                    (document.getTimestamp("expiresAt")?.toDate()?.time ?: 0L) > System.currentTimeMillis()
            }
            pendingStatus = "Pending unknown-face images awaiting Admin review"
        } catch (error: Exception) {
            pendingUnknown = -1
            pendingStatus = error.localizedMessage ?: "Pending review count is unavailable while offline"
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("School Entry Dashboard", style = MaterialTheme.typography.headlineSmall)
        Text("Date: $today (Pakistan time)")
        Text("Daily count includes only confident face matches recorded by Face Scan on this device.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Card(Modifier.weight(1f)) {
                Column(Modifier.padding(14.dp)) {
                    Text("Unique recognized")
                    Text(entries.size.toString(), style = MaterialTheme.typography.headlineMedium)
                }
            }
            Card(Modifier.weight(1f)) {
                Column(Modifier.padding(14.dp)) {
                    Text("Classes represented")
                    Text(classes.toString(), style = MaterialTheme.typography.headlineMedium)
                }
            }
            Card(Modifier.weight(1f)) {
                Column(Modifier.padding(14.dp)) {
                    Text("Unknown images pending")
                    Text(if (pendingUnknown >= 0) pendingUnknown.toString() else "—", style = MaterialTheme.typography.headlineMedium)
                }
            }
        }
        Text(pendingStatus, style = MaterialTheme.typography.bodySmall)
        Text("Recognized students", style = MaterialTheme.typography.titleMedium)
        if (entries.isEmpty()) {
            Text("No recognized entry has been recorded today. Start Face Scan at the school entrance to begin recording.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f, fill = false)) {
                items(entries, key = { it.studentId }) { item ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(item.name.ifBlank { "Student #${item.studentId}" }, style = MaterialTheme.typography.titleSmall)
                            Text("Class: ${item.grade.ifBlank { "Not set" }} • Reg: ${item.registration.ifBlank { "—" }}")
                            Text("First recognized: ${item.firstSeen}")
                        }
                    }
                }
            }
        }
        OutlinedButton(onClick = onReviewUnknown, modifier = Modifier.fillMaxWidth()) {
            Text("Admin: Review unknown faces")
        }
        Text(
            "Coverage note: this count is not a school-wide gate counter unless this device remains active at the entrance during arrivals. Repeat recognition of the same student on the same Pakistan date is counted once.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}
