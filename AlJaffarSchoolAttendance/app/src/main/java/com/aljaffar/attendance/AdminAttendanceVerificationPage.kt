package com.aljaffar.attendance

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@Composable
fun AdminAttendanceVerificationPage(db: SchoolDb, refreshKey: Int, onChanged: () -> Unit) {
    val today = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("Asia/Karachi") }.format(Date()) }
    var refresh by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var selectedStudent by remember { mutableStateOf<Student?>(null) }
    var chosenStatus by remember { mutableStateOf("Present") }
    var message by remember { mutableStateOf("") }
    val cutoff = attendanceStopMinute(androidx.compose.ui.platform.LocalContext.current)
    val now = java.util.Calendar.getInstance(TimeZone.getTimeZone("Asia/Karachi"))
    val afterCutoff = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE) >= cutoff
    val students = remember(refreshKey, refresh) { db.students().filter {
        it.name.contains(query, true) || it.grade.contains(query, true) || it.reg.contains(query, true)
    } }
    val counts = remember(refreshKey, refresh, students) {
        students.groupingBy { db.attendanceStatusForDate(it.id, today) }.eachCount()
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Admin Attendance Verification", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Date: $today • Cutoff: %02d:%02d".format(cutoff / 60, cutoff % 60), color = Color.Gray)
        Text("Present: ${counts["Present"] ?: 0}  •  Absent: ${counts["Absent"] ?: 0}  •  Late: ${counts["Late"] ?: 0}  •  Not marked: ${counts["Not marked"] ?: 0}")
        if (!afterCutoff) Text("Verification opens after the configured absentee cutoff.", color = Color(0xFFB26A00))
        else Text("Cutoff has passed. Review each student's status and correct mistakes below.", color = Color(0xFF167A43))
        OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Search student / class / registration") }, singleLine = true)
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(students, key = { it.id }) { student ->
                val status = db.attendanceStatusForDate(student.id, today)
                Card {
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(student.name, fontWeight = FontWeight.SemiBold)
                            Text("Class ${student.grade} • Reg ${student.reg}", style = MaterialTheme.typography.bodySmall)
                            Text("Current status: $status", color = when(status) {
                                "Present" -> Color(0xFF167A43)
                                "Absent" -> Color(0xFFB26A00)
                                "Late" -> Color(0xFF1769AA)
                                else -> Color.Gray
                            })
                        }
                        TextButton(onClick = {
                            selectedStudent = student
                            chosenStatus = if (status in setOf("Present", "Absent", "Late")) status else "Present"
                        }, enabled = afterCutoff) { Text("Verify / Correct") }
                    }
                }
            }
        }
        OutlinedButton(onClick = { refresh++; message = "Attendance list refreshed." }, modifier = Modifier.fillMaxWidth()) { Text("Refresh") }
    }
    selectedStudent?.let { student ->
        AlertDialog(
            onDismissRequest = { selectedStudent = null },
            title = { Text("Verify ${student.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Choose the correct attendance status for $today. This change will be saved in the Admin audit history.")
                    listOf("Present", "Absent", "Late").forEach { option ->
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected = chosenStatus == option, onClick = { chosenStatus = option })
                            Text(option)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val ok = db.correctAttendanceForDate(student.id, today, chosenStatus, "Admin")
                    message = if (ok) "${student.name}: corrected to $chosenStatus." else "Could not save correction. Refresh and try again."
                    selectedStudent = null
                    if (ok) { refresh++; onChanged() }
                }) { Text("Save correction") }
            },
            dismissButton = { TextButton(onClick = { selectedStudent = null }) { Text("Cancel") } }
        )
    }
}
