package com.aljaffar.attendance

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FaceEnrollmentPage(db: SchoolDb) {
    val context = LocalContext.current
    val students = remember { db.students() }
    val scope = rememberCoroutineScope()
    val model = remember { OpenCvYuNetSFaceEmbeddingModel(context) }
    var selectedId by remember { mutableStateOf(students.firstOrNull()?.id ?: -1L) }
    var expanded by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Select a student with recorded guardian consent, then choose one clear individual photo.") }
    val selected = students.firstOrNull { it.id == selectedId }
    val consent = remember(selectedId, refresh) { db.faceConsent(selectedId)?.get(2) == "CONSENTED" }
    val count = remember(refresh) { db.faceTemplateCount() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && selectedId > 0L) {
            val enrollmentStudentId = selectedId
            busy = true
            status = "Creating encrypted face template on this phone…"
            scope.launch {
                var bitmap: Bitmap? = null
                try {
                    val decoded = withContext(Dispatchers.IO) {
                        loadOrientedPreviewBitmap(context, uri)
                    } ?: error("The selected image could not be decoded.")
                    bitmap = decoded
                    val embedding = model.createEmbedding(decoded)
                        ?: error("YuNet/SFace could not verify exactly one clear face. Choose a sharper individual photo.")
                    val saved = try {
                        withContext(Dispatchers.IO) { db.storeFaceEmbedding(enrollmentStudentId, embedding) }
                    } finally {
                        embedding.fill(0f)
                    }
                    check(saved) { "Template could not be encrypted or saved. Confirm active student and guardian consent." }
                    refresh++
                    status = "Enrollment saved on this phone. Only an encrypted 128-value face template is stored; the original image was not copied into app storage."
                } catch (error: Exception) {
                    status = "Enrollment stopped safely: ${error.localizedMessage ?: error.javaClass.simpleName}"
                } finally {
                    bitmap?.recycle()
                    busy = false
                }
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Offline Face Enrollment", style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
        Text("YuNet detects the face and SFace creates its 128-value identity template locally on this phone. No paid API or photo upload is used.")
        if (students.isEmpty()) Text("No active students found.")
        else {
            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                OutlinedTextField(
                    value = selected?.let { "${it.name} • ${it.grade} • ${it.reg}" } ?: "Select student",
                    onValueChange = {}, readOnly = true, label = { Text("Student") },
                    modifier = Modifier.menuAnchor().fillMaxWidth()
                )
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    students.forEach { student ->
                        DropdownMenuItem(text = { Text("${student.name} • ${student.grade}") }, onClick = {
                            selectedId = student.id
                            expanded = false
                            status = "Student changed. Verify guardian consent before enrollment."
                        })
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (consent) "Guardian consent: RECORDED" else "Guardian consent: NOT RECORDED — enrollment blocked")
                    Text(if (db.encryptedFaceTemplate(selectedId) != null) "This phone already has an encrypted template for this student." else "No template is enrolled for this student on this phone.")
                    Text("Templates on this phone: $count")
                }
            }
            Button(
                onClick = { picker.launch(arrayOf("image/*")) },
                enabled = !busy && consent && selectedId > 0L,
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (busy) "Enrolling…" else "Choose Individual Reference Photo") }
        }
        Text(status)
        Text("Privacy: the chosen photo is read temporarily and discarded. It is not saved to Gallery or uploaded. The encrypted template is stored in this phone's private app database and Android Keystore.")
        Text("Important: this phone's Keystore key is device-bound. Face templates are not copied to other phones; each phone must be securely enrolled separately until a server-managed device-key distribution system is deployed.")
    }
}
