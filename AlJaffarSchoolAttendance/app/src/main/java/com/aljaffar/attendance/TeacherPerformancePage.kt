package com.aljaffar.attendance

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
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun TeacherPerformancePage(db: SchoolDb) {
    val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    val monthStart = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(
        Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1) }.time
    )
    var fromDay by remember { mutableStateOf(monthStart) }
    var toDay by remember { mutableStateOf(today) }
    var refresh by remember { mutableIntStateOf(0) }
    val valid = remember(fromDay, toDay) {
        runCatching {
            val f = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
            (f.parse(fromDay)?.time ?: error("date")) <= (f.parse(toDay)?.time ?: error("date"))
        }.getOrDefault(false)
    }
    val summaries = remember(fromDay, toDay, refresh, valid) {
        if (valid) db.teacherAttendanceSummary(fromDay, toDay) else emptyList()
    }
    val totalChanges = summaries.sumOf { it.changes }
    val totalPresent = summaries.sumOf { it.present }
    val totalAbsent = summaries.sumOf { it.absent }
    val totalLate = summaries.sumOf { it.late }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Teacher Attendance Performance", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text("Select a date range to review attendance entries attributed to each teacher.")
        OutlinedTextField(fromDay, { fromDay = it }, label = { Text("From (YYYY-MM-DD)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(toDay, { toDay = it }, label = { Text("To (YYYY-MM-DD)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        if (!valid) Text("Enter valid dates and ensure From date is not after To date.", color = MaterialTheme.colorScheme.error)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val cal = Calendar.getInstance()
                toDay = today
                cal.set(Calendar.DAY_OF_MONTH, 1)
                fromDay = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
                refresh++
            }) { Text("This Month") }
            OutlinedButton(onClick = { fromDay = today; toDay = today; refresh++ }) { Text("Today") }
        }
        if (valid) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("School-wide logged activity", fontWeight = FontWeight.Bold)
                    Text("Changes: $totalChanges")
                    Text("Present changes: $totalPresent")
                    Text("Late changes: $totalLate")
                    Text("Absent changes: $totalAbsent")
                }
            }
            Text("Teacher-wise details", fontWeight = FontWeight.Bold)
            if (summaries.isEmpty()) Text("No teacher accounts found.")
            else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(summaries, key = { it.teacherId }) { item ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(item.teacherName, fontWeight = FontWeight.Bold)
                            Text("Attendance changes recorded: ${item.changes}")
                            Text("Present: ${item.present}   •   Late: ${item.late}   •   Absent: ${item.absent}")
                        }
                    }
                }
            }
        }
        HorizontalDivider()
        Text(
            "Reporting note: these figures count attendance status changes saved by a logged-in teacher during the selected dates. Admin entries and automatic cutoff absences are not attributed to a teacher. This is an activity summary, not a measure of teaching quality or a complete student attendance total.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
