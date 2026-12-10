package com.aljaffar.attendance

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
fun ClassAttendanceSummaryPage(db: SchoolDb, role:String, teacherId:Long, refreshKey:Int) {
    val context=LocalContext.current
    val today=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date())
    var fromDay by remember { mutableStateOf(today) }
    var toDay by remember { mutableStateOf(today) }
    val valid=remember(fromDay,toDay) {
        runCatching {
            val f=SimpleDateFormat("yyyy-MM-dd",Locale.US).apply { isLenient=false }
            val a=f.parse(fromDay) ?: error("from")
            val b=f.parse(toDay) ?: error("to")
            f.format(a)==fromDay && f.format(b)==toDay && a.time<=b.time
        }.getOrDefault(false)
    }
    val assignedGrade=if(role=="Teacher") db.teacherAssignedGrade(teacherId) else ""
    var cloudRefresh by remember { mutableIntStateOf(0) }
    var cloudStatus by remember { mutableStateOf("") }
    LaunchedEffect(fromDay,toDay,role,teacherId,valid) {
        if(role!="Teacher" || !valid || assignedGrade.isBlank()) return@LaunchedEffect
        val rangeDays=runCatching {
            val f=SimpleDateFormat("yyyy-MM-dd",Locale.US).apply { isLenient=false }
            ((f.parse(toDay)!!.time-f.parse(fromDay)!!.time)/86400000L)+1L
        }.getOrDefault(0L)
        if(rangeDays>366L) {
            cloudStatus="Cloud history download is limited to 366 days per request. Local records remain available."
            return@LaunchedEffect
        }
        try {
            val result=syncTeacherAttendanceRange(db,teacherId,assignedGrade,fromDay,toDay)
            if(result!=null) {
                cloudRefresh++
                cloudStatus="Cloud history checked: ${result.first} row(s) received; ${result.second} local row(s) merged."
            }
        } catch(issue:Exception) {
            cloudStatus="Cloud history unavailable: ${issue.localizedMessage ?: "connection or permissions error"}"
        }
    }
    val summaries=remember(fromDay,toDay,valid,role,teacherId,refreshKey,cloudRefresh) {
        if(!valid || (role=="Teacher" && assignedGrade.isBlank())) emptyList()
        else {
            val all=db.classAttendanceSummary(fromDay,toDay)
            if(role=="Teacher") all.filter { it.grade.equals(assignedGrade,true) } else all
        }
    }
    val exportLauncher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) { uri ->
        if(uri!=null) runCatching {
            val stream=context.contentResolver.openOutputStream(uri) ?: error("Cannot open selected file.")
            stream.use { ClassAttendanceXlsx.write(summaries,fromDay,toDay,it) }
        }.onSuccess { Toast.makeText(context,"Class attendance Excel exported.",Toast.LENGTH_LONG).show() }
         .onFailure { Toast.makeText(context,"Export failed: " + it.localizedMessage,Toast.LENGTH_LONG).show() }
    }
    val totalStudents=summaries.sumOf { it.totalStudents }
    val marked=summaries.sumOf { it.markedStudents }
    val present=summaries.sumOf { it.present }
    val absent=summaries.sumOf { it.absent }
    val late=summaries.sumOf { it.late }
    val totalMarkedRecords=present+late+absent
    val rate=if(totalMarkedRecords==0) 0.0 else (present+late)*100.0/totalMarkedRecords
    fun quickRange(type:String) {
        val cal=Calendar.getInstance()
        when(type) {
            "Week" -> cal.add(Calendar.DAY_OF_YEAR,-6)
            "Month" -> cal.set(Calendar.DAY_OF_MONTH,1)
            "Year" -> { cal.set(Calendar.MONTH,Calendar.JANUARY);cal.set(Calendar.DAY_OF_MONTH,1) }
        }
        fromDay=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(cal.time)
        toDay=today
    }
    Column(Modifier.fillMaxWidth().padding(8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Class-wise Attendance Summary",fontSize=22.sp,fontWeight=FontWeight.Bold)
        if(cloudStatus.isNotBlank()) Text(cloudStatus,fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            listOf("Today","Week","Month","Year").forEach { item ->
                FilterChip(selected=false,onClick={
                    if(item=="Today"){fromDay=today;toDay=today}else quickRange(item)
                },label={Text(item)})
            }
        }
        OutlinedTextField(fromDay,{fromDay=it},modifier=Modifier.fillMaxWidth(),label={Text("From date (YYYY-MM-DD)")},singleLine=true)
        OutlinedTextField(toDay,{toDay=it},modifier=Modifier.fillMaxWidth(),label={Text("To date (YYYY-MM-DD)")},singleLine=true)
        if(!valid) Text("Enter valid dates and ensure the start date is not after the end date.",color=MaterialTheme.colorScheme.error)
        else {
            androidx.compose.material3.OutlinedButton(onClick={exportLauncher.launch("Class_Attendance_" + fromDay + "_to_" + toDay + ".xlsx")},modifier=Modifier.fillMaxWidth()) { Text("Export Class Summary to Excel") }
            Card { Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Text(if(role=="Teacher") "Assigned class overview" else "School overview",fontWeight=FontWeight.Bold)
                Text("Active students: $totalStudents")
                Text("Students with attendance marked: $marked")
                Text("Present records: $present  •  Late records: $late  •  Absent records: $absent")
                Text("Attendance rate: ${"%.1f".format(Locale.US,rate)}%",fontSize=20.sp,fontWeight=FontWeight.Bold)
                Text("Rate = (Present + Late) records ÷ all marked records. Unmarked days are excluded.",fontSize=11.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            } }
            LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                items(summaries,key={it.grade}) { item ->
                    Card { Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Text("Class ${item.grade}",fontWeight=FontWeight.Bold,fontSize=18.sp)
                        Text("Students: ${item.totalStudents} • Marked: ${item.markedStudents}")
                        Text("Present: ${item.present} • Late: ${item.late} • Absent: ${item.absent}")
                        Text("Attendance: ${"%.1f".format(Locale.US,item.rate)}%",fontWeight=FontWeight.SemiBold)
                    } }
                }
                if(summaries.isEmpty()) item { Text("No active students found for this period.") }
            }
        }
    }
}
