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
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentFeeManagementPage(db: SchoolDb) {
    val students = remember { db.students() }
    val currentMonth = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
    var month by remember { mutableStateOf(currentMonth) }
    var selectedStudentId by remember { mutableStateOf(students.firstOrNull()?.id ?: -1L) }
    var feeText by remember { mutableStateOf("") }
    var paidText by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var feedback by remember { mutableStateOf("") }
    var receipt by remember { mutableStateOf<StudentFeeRecord?>(null) }
    val records = remember(month, refresh) { db.studentFees(month) }
    val totalFee = records.sumOf { it.feeAmount }
    val totalPaid = records.sumOf { it.paidAmount }
    val totalDue = records.sumOf { it.due }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("Student Fee Management", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text("Record monthly fee charges and payments in Pakistani Rupees (PKR).")
        OutlinedTextField(month, { month = it; receipt = null }, label = { Text("Fee month (YYYY-MM)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
            val selectedName = students.firstOrNull { it.id == selectedStudentId }?.let { "${it.name} — ${it.grade}" } ?: "Select student"
            OutlinedTextField(selectedName, {}, readOnly = true, label = { Text("Student") }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) }, modifier = Modifier.menuAnchor().fillMaxWidth())
            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                students.forEach { student ->
                    DropdownMenuItem(text = { Text("${student.name} — ${student.grade}") }, onClick = { selectedStudentId = student.id; expanded = false })
                }
            }
        }
        OutlinedTextField(feeText, { feeText = it }, label = { Text("Monthly fee amount (PKR)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(paidText, { paidText = it }, label = { Text("Amount received (PKR)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(note, { note = it }, label = { Text("Payment note (optional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(
            onClick = {
                val fee = feeText.toDoubleOrNull()
                val paid = paidText.toDoubleOrNull()
                val monthValid = Regex("^\\d{4}-(0[1-9]|1[0-2])$").matches(month)
                if (!monthValid) feedback = "Month must use YYYY-MM format."
                else if (selectedStudentId <= 0) feedback = "Please select a student."
                else if (fee == null || paid == null || fee < 0 || paid < 0 || paid > fee) feedback = "Enter valid amounts. Received amount cannot exceed the fee."
                else if (db.saveStudentFee(selectedStudentId, month, fee, paid, note)) {
                    feedback = "Fee record saved. Existing record for this student and month was updated."
                    refresh++
                    receipt = db.studentFees(month).firstOrNull { it.studentId == selectedStudentId }
                } else feedback = "Fee record could not be saved."
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Save / Update Fee Record") }
        if (feedback.isNotBlank()) Text(feedback, color = MaterialTheme.colorScheme.primary)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Monthly Collection Summary", fontWeight = FontWeight.Bold)
                Text("Recorded fee total: PKR ${"%.2f".format(Locale.US, totalFee)}")
                Text("Received: PKR ${"%.2f".format(Locale.US, totalPaid)}")
                Text("Outstanding dues: PKR ${"%.2f".format(Locale.US, totalDue)}")
                Text("Students with fee records: ${records.size}")
            }
        }
        receipt?.let { item ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("AL JAFFAR PUBLIC SCHOOL — PAYMENT RECEIPT", fontWeight = FontWeight.Bold)
                    Text("Student: ${item.studentName}")
                    Text("Father: ${item.fatherName}  •  Class: ${item.grade}")
                    Text("Month: ${item.month}")
                    Text("Fee: PKR ${"%.2f".format(Locale.US, item.feeAmount)}")
                    Text("Received: PKR ${"%.2f".format(Locale.US, item.paidAmount)}")
                    Text("Remaining: PKR ${"%.2f".format(Locale.US, item.due)}")
                    Text(if (item.due == 0.0) "Status: PAID" else if (item.paidAmount > 0) "Status: PARTIAL" else "Status: UNPAID")
                    Text("Recorded: ${item.paidAt.ifBlank { "Not paid yet" }}", fontSize = 12.sp)
                    Text("Receipt preview only — no printer/PDF export is connected yet.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Text("Fee records for $month", fontWeight = FontWeight.Bold)
        if (records.isEmpty()) Text("No fee records saved for this month.")
        else LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            items(records, key = { it.id }) { item ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(item.studentName, fontWeight = FontWeight.Bold)
                        Text("Class: ${item.grade}  •  Father: ${item.fatherName}")
                        Text("Fee: PKR ${"%.2f".format(Locale.US, item.feeAmount)}  •  Paid: PKR ${"%.2f".format(Locale.US, item.paidAmount)}")
                        Text("Due: PKR ${"%.2f".format(Locale.US, item.due)}")
                        Text(if (item.due == 0.0) "PAID" else if (item.paidAmount > 0) "PARTIAL" else "UNPAID", color = if (item.due == 0.0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                        TextButton(onClick = {
                            selectedStudentId = item.studentId
                            feeText = item.feeAmount.toString()
                            paidText = item.paidAmount.toString()
                            note = item.note
                            receipt = item
                        }) { Text("Edit / View Receipt") }
                    }
                }
            }
        }
        HorizontalDivider()
        Text("Note: This module stores fee records locally on this device. It does not yet connect to online payments, SMS reminders, accounting ledgers, or printable receipt export.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
