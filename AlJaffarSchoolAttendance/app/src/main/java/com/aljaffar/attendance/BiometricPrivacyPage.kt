package com.aljaffar.attendance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BiometricPrivacyPage(db: SchoolDb) {
    val context = LocalContext.current
    val students = remember { db.students() }
    var selectedId by remember { mutableStateOf(students.firstOrNull()?.id ?: -1L) }
    var expanded by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    val selected = students.firstOrNull { it.id == selectedId }
    val count = remember(refresh) { db.faceTemplateCount() }
    val hasTemplate = remember(selectedId, refresh) { db.encryptedFaceTemplate(selectedId) != null }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Biometric Data Privacy & Deletion", style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
        Text("Admin-only controls for deleting encrypted face templates. School Admin authorization in Settings controls whether enrollment and recognition are allowed.")
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("Stored encrypted templates: $count")
                Text("Raw reference photos are not stored by the enrollment screening page.")
            }
        }
        if (students.isNotEmpty()) {
            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                OutlinedTextField(
                    value = selected?.let { "${it.name} • ${it.grade} • ${it.reg}" } ?: "Select student",
                    onValueChange = {}, readOnly = true, label = { Text("Student") },
                    modifier = Modifier.menuAnchor().fillMaxWidth()
                )
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    students.forEach { student ->
                        DropdownMenuItem(text = { Text("${student.name} • ${student.grade}") }, onClick = {
                            selectedId = student.id; expanded = false; message = ""
                        })
                    }
                }
            }
            Text(if (hasTemplate) "Encrypted template exists for selected student." else "No encrypted template found for selected student.")
            Text("Deleting one local template removes it from this phone only. If a template was separately distributed to another authorized device, that device must sync its revocation or be managed by the School Admin.",fontSize=12.sp,color=androidx.compose.ui.graphics.Color.Gray)
            OutlinedButton(
                onClick = {
                    db.deleteFaceTemplate(selectedId)
                    refresh++
                    message = "Selected student's encrypted template deleted."
                },
                enabled = hasTemplate,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Delete Selected Student Template") }
        } else Text("No active students.")
        Button(
            onClick = {
                val removed = db.deleteAllFaceTemplates()
                SecureFaceTemplateCrypto.deleteKey()
                DeviceFaceTemplateEnvelopeCrypto.deleteThisDeviceKey()
                context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("face_recognition_enabled", false).apply()
                requestSchoolCloudSync(context)
                refresh++
                message = "Deleted $removed biometric template record(s), removed local encryption keys, and disabled central face recognition. Cloud envelopes and teacher-phone caches will be purged as devices sync."
            },
            enabled = count > 0,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Delete All Biometric Templates") }
        if (message.isNotBlank()) Text(message)
        Text("Warning: Deletion is permanent. Removing all templates also removes the device encryption key. New biometric enrollment would require a new key and fresh enrollment. This page does not delete student profile photos or any separate administrative records.")
    }
}
