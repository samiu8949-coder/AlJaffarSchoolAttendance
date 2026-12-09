package com.aljaffar.attendance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FaceConsentPage(db: SchoolDb) {
    val students = remember { db.students() }
    var selectedId by remember { mutableStateOf(students.firstOrNull()?.id ?: -1L) }
    var expanded by remember { mutableStateOf(false) }
    var guardian by remember(selectedId) { mutableStateOf(db.faceConsent(selectedId)?.get(0) ?: "") }
    var relationship by remember(selectedId) { mutableStateOf(db.faceConsent(selectedId)?.get(1) ?: "") }
    var revision by remember { mutableStateOf(0) }
    var message by remember { mutableStateOf("") }
    val selected = students.firstOrNull { it.id == selectedId }
    val record = remember(selectedId, revision) { db.faceConsent(selectedId) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Guardian Consent Management", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text("Student face recognition se pehle guardian ki permission record karein. Consent withdraw karne par student biometric matching ke liye eligible nahi rahega.", fontSize = 13.sp)
        if (students.isEmpty()) {
            Text("No active students found.", color = Color.Gray)
        } else {
            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                OutlinedTextField(
                    value = selected?.let { "${it.name} • ${it.grade} • ${it.reg}" } ?: "Select student",
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Select student") },
                    modifier = Modifier.menuAnchor().fillMaxWidth()
                )
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    students.forEach { student ->
                        DropdownMenuItem(
                            text = { Text("${student.name} • ${student.grade} • ${student.reg}") },
                            onClick = { selectedId = student.id; expanded = false; message = "" }
                        )
                    }
                }
            }
            OutlinedTextField(guardian, { guardian = it }, label = { Text("Parent / Guardian full name") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(relationship, { relationship = it }, label = { Text("Relationship (Father / Mother / Guardian)") }, modifier = Modifier.fillMaxWidth())
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Consent status", fontWeight = FontWeight.Bold)
                    Text(when(record?.get(2)) {
                        "CONSENTED" -> "CONSENT RECORDED"
                        "WITHDRAWN" -> "CONSENT WITHDRAWN"
                        else -> "NO CONSENT ON RECORD"
                    }, color = when(record?.get(2)) {
                        "CONSENTED" -> Color(0xFF16834A)
                        "WITHDRAWN" -> Color(0xFFC62828)
                        else -> Color.Gray
                    })
                    if (record != null) Text("Recorded: ${record[3]} • ${record[0]} (${record[1]})", fontSize = 11.sp, color = Color.Gray)
                }
            }
            Button(
                onClick = {
                    message = if (guardian.isBlank() || relationship.isBlank()) {
                        "Guardian name aur relationship enter karein."
                    } else if (db.saveFaceConsent(selectedId, guardian, relationship, true)) {
                        revision++
                        "Guardian consent recorded. Keep the signed consent form in school records."
                    } else "Consent could not be saved."
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Record Guardian Consent") }
            OutlinedButton(
                onClick = {
                    message = if (guardian.isBlank() || relationship.isBlank()) {
                        "Withdrawal ke liye guardian name aur relationship enter karein."
                    } else if (db.saveFaceConsent(selectedId, guardian, relationship, false)) {
                        revision++
                        "Consent withdrawn. Do not use this student's face data."
                    } else "Consent withdrawal could not be saved."
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Withdraw Consent") }
            if (message.isNotBlank()) Text(message, fontSize = 12.sp, color = if (message.contains("recorded") || message.contains("withdrawn")) Color(0xFF16834A) else Color.Red)
        }
        Text("Important: This screen records consent status only. It does not capture, store, recognize faces, or mark attendance. Obtain and retain the guardian's signed permission separately.", fontSize = 12.sp, color = Color.Gray)
    }
}
