package com.aljaffar.attendance

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

@Composable
fun StudentMonthlyCalendar(db: SchoolDb, student: StudentAttendanceSummary, onClose: () -> Unit) {
    var year by remember { mutableIntStateOf(Calendar.getInstance().get(Calendar.YEAR)) }
    var month by remember { mutableIntStateOf(Calendar.getInstance().get(Calendar.MONTH) + 1) }
    val entries = remember(student.studentId, year, month) { db.studentMonthAttendance(student.studentId, year, month).associate { it.day to it.status } }
    val cal = Calendar.getInstance().apply { set(year, month - 1, 1) }
    val offset = cal.get(Calendar.DAY_OF_WEEK) - 1
    val days = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
    val raw = List(offset) { 0 } + (1..days).toList()
    val cells = raw + List((7 - raw.size % 7) % 7) { 0 }
    val title = SimpleDateFormat("MMMM yyyy", Locale.US).format(cal.time)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Monthly Attendance Calendar", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text("${student.studentName} • Class ${student.grade}")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { if (month == 1) { month = 12; year-- } else month-- }) { Text("Previous") }
                Text(title, fontWeight = FontWeight.Bold)
                TextButton(onClick = { if (month == 12) { month = 1; year++ } else month++ }) { Text("Next") }
            }
            Row(Modifier.fillMaxWidth()) {
                listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat").forEach { Text(it, modifier = Modifier.weight(1f), fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            }
            cells.chunked(7).forEach { week ->
                Row(Modifier.fillMaxWidth()) {
                    week.forEach { day ->
                        val status = entries[day]
                        val bg = when(status) { "Present" -> Color(0xFFDDF4E5); "Absent" -> Color(0xFFFFE1E1); else -> MaterialTheme.colorScheme.surfaceVariant }
                        Card(Modifier.weight(1f).padding(2.dp), colors = CardDefaults.cardColors(containerColor = bg)) {
                            Column(Modifier.fillMaxWidth().padding(vertical = 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(if(day == 0) " " else day.toString(), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                Text(when(status) { "Present" -> "P"; "Absent" -> "A"; else -> "—" }, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
            Text("P = Present • A = Absent • — = No saved attendance entry", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onClose) { Text("Close Calendar") }
        }
    }
}
