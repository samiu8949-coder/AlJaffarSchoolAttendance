package com.aljaffar.attendance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AttendanceAuditPage(db: SchoolDb) {
    var fromDay by remember { mutableStateOf("") }
    var toDay by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    val records = remember(fromDay,toDay,search,refresh) {
        db.auditHistory(fromDay.trim(),toDay.trim(),search.trim(),1000)
    }
    val presentChanges = records.count { it.newStatus == "Present" }
    val absentChanges = records.count { it.newStatus == "Absent" }
    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Attendance Audit Log",fontSize=22.sp,fontWeight=FontWeight.Bold)
        Text("Admin-only history of attendance changes, including historical corrections and automatic cut-off entries.")
        OutlinedTextField(fromDay,{fromDay=it},modifier=Modifier.fillMaxWidth(),label={Text("From date (YYYY-MM-DD)")},singleLine=true)
        OutlinedTextField(toDay,{toDay=it},modifier=Modifier.fillMaxWidth(),label={Text("To date (YYYY-MM-DD)")},singleLine=true)
        OutlinedTextField(search,{search=it},modifier=Modifier.fillMaxWidth(),label={Text("Search student or actor")},singleLine=true)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Card(Modifier.weight(1f)) { Column(Modifier.padding(12.dp)) { Text("Present changes");Text(presentChanges.toString(),fontWeight=FontWeight.Bold,fontSize=22.sp) } }
            Card(Modifier.weight(1f)) { Column(Modifier.padding(12.dp)) { Text("Absent changes");Text(absentChanges.toString(),fontWeight=FontWeight.Bold,fontSize=22.sp) } }
        }
        Text("Showing ${records.size} records (maximum 1,000). Leave dates blank to include all dates.",color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=12.sp)
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(records) { record ->
                Card {
                    Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Text(record.studentName,fontWeight=FontWeight.Bold)
                        Text("Date: ${record.day}")
                        Text("${record.oldStatus}  →  ${record.newStatus}",fontWeight=FontWeight.SemiBold)
                        Text("Changed by: ${record.actorRole}${if (record.teacherName.isNotBlank()) " — ${record.teacherName}" else ""}")
                        Text("Time: ${record.changedAt}",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if(records.isEmpty()) item { Text("No audit records match these filters.") }
        }
    }
}
