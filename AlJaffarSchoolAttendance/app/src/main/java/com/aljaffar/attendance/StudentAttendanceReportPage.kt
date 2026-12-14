@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.aljaffar.attendance

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material3.ExperimentalMaterial3Api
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
fun StudentAttendanceReportPage(db: SchoolDb, role:String, teacherId:Long, refreshKey:Int) {
    val context = LocalContext.current
    val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    val startOfMonth = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(
        Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1) }.time
    )
    val previousMonth = Calendar.getInstance().apply { add(Calendar.MONTH, -1); set(Calendar.DAY_OF_MONTH, 1) }
    val previousMonthStart = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(previousMonth.time)
    val previousMonthEnd = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(
        Calendar.getInstance().apply { time=previousMonth.time; set(Calendar.DAY_OF_MONTH,getActualMaximum(Calendar.DAY_OF_MONTH)) }.time
    )
    val assignedGrade=if(role=="Teacher") db.teacherAssignedGrade(teacherId) else ""
    val branchName=SchoolBranchRegistry.all(context).firstOrNull { it.id==db.branchId }?.name ?: db.branchId
    val grades = remember(role,teacherId,refreshKey) { if(role=="Teacher") listOf(assignedGrade).filter { it.isNotBlank() } else db.students().map { it.grade }.filter { it.isNotBlank() }.distinct().sorted() }
    var fromDay by remember { mutableStateOf(startOfMonth) }
    var toDay by remember { mutableStateOf(today) }
    var selectedGrade by remember(role,teacherId) { mutableStateOf(if(role=="Teacher") assignedGrade else "All Classes") }
    var search by remember { mutableStateOf("") }
    var onlyLowAttendance by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var calendarStudent by remember { mutableStateOf<StudentAttendanceSummary?>(null) }
    val valid = remember(fromDay, toDay) {
        runCatching {
            val f = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
            (f.parse(fromDay)?.time ?: error("date")) <= (f.parse(toDay)?.time ?: error("date"))
        }.getOrDefault(false)
    }
    var cloudStatus by remember { mutableStateOf("") }
    LaunchedEffect(fromDay,toDay,role,teacherId,valid,db.branchId) {
        if(!valid || (role=="Teacher" && assignedGrade.isBlank())) return@LaunchedEffect
        val rangeDays=runCatching {
            val f=SimpleDateFormat("yyyy-MM-dd",Locale.US).apply { isLenient=false }
            ((f.parse(toDay)!!.time-f.parse(fromDay)!!.time)/86400000L)+1L
        }.getOrDefault(0L)
        if(rangeDays>366L) {
            cloudStatus="Cloud history download is limited to 366 days per request. Local records remain available."
            return@LaunchedEffect
        }
        if(role!="Admin" && role!="Teacher") return@LaunchedEffect
        try {
            val result=if(role=="Admin") {
                syncAdminAttendanceRange(db,fromDay,toDay)
            } else {
                syncTeacherAttendanceRange(db,teacherId,assignedGrade,fromDay,toDay)
            }
            if(result!=null) {
                refresh++
                cloudStatus="${branchName} cloud history checked: ${result.first} row(s) received; ${result.second} local row(s) merged."
            }
        } catch(issue:Exception) {
            cloudStatus="Cloud history unavailable: ${issue.localizedMessage ?: "connection or permissions error"}"
        }
    }
    val rows = remember(fromDay, toDay, selectedGrade, refresh, valid, role, teacherId, refreshKey) {
        val classFilter=if(role=="Teacher") assignedGrade else if(selectedGrade=="All Classes") "" else selectedGrade
        if (valid && (role!="Teacher" || assignedGrade.isNotBlank())) db.studentAttendanceSummary(fromDay, toDay, classFilter) else emptyList()
    }
    val visible = remember(rows, search) {
        rows.filter { item ->
            (item.studentName.contains(search, true) || item.fatherName.contains(search, true)) &&
                (!onlyLowAttendance || (item.markedDays > 0 && item.percentage < 75.0))
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) { uri ->
        if (uri != null) runCatching {
            val output = context.contentResolver.openOutputStream(uri) ?: error("Could not open selected file.")
            output.use { AttendanceXlsx.write(visible, fromDay, toDay, it,"AL JAFFAR PUBLIC SCHOOL - $branchName") }
        }.onSuccess { Toast.makeText(context, "Attendance Excel report exported.", Toast.LENGTH_LONG).show() }
         .onFailure { Toast.makeText(context, "Export failed: ${it.localizedMessage}", Toast.LENGTH_LONG).show() }
    }
    val pdfExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if(uri!=null) runCatching {
            val output=context.contentResolver.openOutputStream(uri) ?: error("Could not open selected PDF destination.")
            output.use { AttendancePdf.write(visible,fromDay,toDay,"AL JAFFAR PUBLIC SCHOOL - $branchName",if(selectedGrade=="All Classes") "" else selectedGrade,it) }
        }.onSuccess { Toast.makeText(context,"Monthly PDF attendance report exported.",Toast.LENGTH_LONG).show() }
         .onFailure { Toast.makeText(context,"PDF export failed: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
    }
    val totalPresent = visible.sumOf { it.present }
    val totalAbsent = visible.sumOf { it.absent }
    val totalLate = visible.sumOf { it.late }
    val totalMarked = visible.sumOf { it.markedDays }
    val overallRate = if (totalMarked == 0) 0.0 else (totalPresent+totalLate) * 100.0 / totalMarked

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("Student Attendance Report", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        if(cloudStatus.isNotBlank()) Text(cloudStatus,fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Review each active student's attendance for the selected period.")
        OutlinedTextField(fromDay, { fromDay = it }, label = { Text("From (YYYY-MM-DD)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(toDay, { toDay = it }, label = { Text("To (YYYY-MM-DD)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                fromDay = startOfMonth
                toDay = today
                refresh++
            }) { Text("This Month") }
            OutlinedButton(onClick = {
                fromDay = today
                toDay = today
                refresh++
            }) { Text("Today") }
            OutlinedButton(onClick = {
                fromDay = previousMonthStart
                toDay = previousMonthEnd
                onlyLowAttendance = false
                refresh++
            }) { Text("Previous Month") }
        }
        if (!valid) Text("Enter valid dates in YYYY-MM-DD format. From date must not be after To date.", color = MaterialTheme.colorScheme.error)
        var gradeExpanded by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(expanded = gradeExpanded, onExpandedChange = { gradeExpanded = it }) {
            OutlinedTextField(
                value = selectedGrade,
                onValueChange = {},
                readOnly = true,
                label = { Text("Class") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = gradeExpanded) },
                modifier = Modifier.menuAnchor().fillMaxWidth()
            )
            ExposedDropdownMenu(expanded = gradeExpanded, onDismissRequest = { gradeExpanded = false }) {
                (if(role=="Teacher") grades else listOf("All Classes") + grades).forEach { grade ->
                    DropdownMenuItem(text = { Text(grade) }, onClick = { selectedGrade = grade; gradeExpanded = false })
                }
            }
        }
        OutlinedTextField(search, { search = it }, label = { Text("Search student or father") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Low attendance alert", fontWeight = FontWeight.SemiBold)
                Text("Show students below 75% attendance", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = onlyLowAttendance, onCheckedChange = { onlyLowAttendance = it })
        }
        if (valid) {
            OutlinedButton(onClick = { exportLauncher.launch("Student_Attendance_${fromDay}_to_${toDay}.xlsx") }, modifier = Modifier.fillMaxWidth()) { Text("Export Attendance Report to Excel") }
            OutlinedButton(onClick = { pdfExportLauncher.launch("Monthly_Attendance_${fromDay}_to_${toDay}.pdf") }, modifier = Modifier.fillMaxWidth()) { Text("Export Attendance Report to PDF") }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Period Summary", fontWeight = FontWeight.Bold)
                    Text("Students in current view: ${visible.size}")
                    Text("Below 75% attendance: ${rows.count { it.markedDays > 0 && it.percentage < 75.0 }}")
                    Text("Marked attendance entries: $totalMarked")
                    Text("Present: $totalPresent   •   Late: $totalLate   •   Absent: $totalAbsent")
                    Text("Attendance rate (Present + Late): ${"%.1f".format(Locale.US, overallRate)}%")
                }
            }
            Text(if (onlyLowAttendance) "Students below 75% attendance" else "Individual student details", fontWeight = FontWeight.Bold)
            if (visible.isEmpty()) Text("No active students or attendance records found for this filter.")
            else LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(visible, key = { it.studentId }) { item ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(item.studentName, fontWeight = FontWeight.Bold)
                            Text("Father: ${item.fatherName}  •  Class: ${item.grade}")
                            Text("Present: ${item.present}  •  Late: ${item.late}  •  Absent: ${item.absent}  •  Marked: ${item.markedDays}")
                            Text(
                                if (item.markedDays == 0) "Attendance rate: No records" else "Attendance rate (Present + Late): ${"%.1f".format(Locale.US, item.percentage)}%",
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            TextButton(onClick = { calendarStudent = item }) { Text("View Monthly Calendar") }
                        }
                    }
                }
            }
        }
        calendarStudent?.let { StudentMonthlyCalendar(db, it) { calendarStudent = null } }
        HorizontalDivider()
        Text(
            "Calculation note: percentage = (Present + Late) ÷ (Present + Late + Absent) × 100. Only dates with a saved attendance entry are included. Unmarked days, holidays and school closure days are not counted, so this is not a percentage of all calendar or school days.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
