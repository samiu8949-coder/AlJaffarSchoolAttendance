package com.aljaffar.attendance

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
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FaceEnrollmentPage(db: SchoolDb) {
    val context = LocalContext.current
    val students = remember { db.students() }
    var selectedId by remember { mutableStateOf(students.firstOrNull()?.id ?: -1L) }
    var expanded by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Select a student with recorded guardian consent.") }
    val scope = rememberCoroutineScope()
    val selected = students.firstOrNull { it.id == selectedId }
    val consent = remember(selectedId) { db.faceConsent(selectedId)?.get(2) == "CONSENTED" }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            busy = true
            results = emptyList()
            scope.launch {
                val detector = FaceDetection.getClient(
                    FaceDetectorOptions.Builder()
                        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                        .build()
                )
                val checked = mutableListOf<String>()
                try {
                    uris.take(10).forEachIndexed { index, uri ->
                        val result = runCatching {
                            val image = InputImage.fromFilePath(context, uri)
                            val faces = detector.process(image).await()
                            when (faces.size) {
                                1 -> "Photo ${index + 1}: PASS — one face detected."
                                0 -> "Photo ${index + 1}: RETAKE — no face detected."
                                else -> "Photo ${index + 1}: REJECT — ${faces.size} faces detected; use an individual photo."
                            }
                        }.getOrElse { "Photo ${index + 1}: ERROR — ${it.localizedMessage ?: "could not analyze"}" }
                        checked.add(result)
                    }
                    results = checked
                    val passed = checked.count { it.contains("PASS") }
                    status = "Screening complete: $passed of ${checked.size} photos contain exactly one detectable face. This is quality screening only."
                } finally {
                    detector.close()
                    busy = false
                }
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Face Enrollment — Photo Quality Screening", style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
        Text("Admin-only preparation. Select up to 10 individual reference photos. Photos are analyzed temporarily and are not saved by this screen.")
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
                            selectedId = student.id; expanded = false; results = emptyList()
                            status = "Student changed. Select reference photos."
                        })
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(if (consent) "Guardian consent: RECORDED" else "Guardian consent: NOT RECORDED — enrollment blocked")
                    Text("Only students with active guardian consent can proceed.")
                }
            }
            Button(
                onClick = { picker.launch(arrayOf("image/*")) },
                enabled = !busy && consent,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Select Multiple Reference Photos") }
        }
        if (busy) Text("Analyzing photos…")
        Text(status)
        results.forEach { Card(Modifier.fillMaxWidth()) { Text(it, Modifier.padding(10.dp)) } }
        Text("Important: ML Kit face detection is not identity recognition and does not generate biometric embeddings. No face templates are enrolled or attendance marked. A licensed embedding model and secure enrollment review are still required.")
    }
}
