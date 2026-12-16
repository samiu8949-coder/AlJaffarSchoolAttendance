package com.aljaffar.attendance

import android.graphics.Bitmap
import android.net.Uri
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.tasks.await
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
import androidx.compose.material3.OutlinedButton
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
    var status by remember { mutableStateOf("Select a student. Record the guardian signed permission before enrolling any face template.") }
    var guardianName by remember { mutableStateOf("") }
    var consentReference by remember { mutableStateOf("") }
    val selected = students.firstOrNull { it.id == selectedId }
    val consentedStudentIds = remember(refresh, db.branchId) { db.consentedFaceStudentIds() }
    val guardianConsentRecorded = selectedId > 0L && selectedId in consentedStudentIds
    val biometricPrefs = remember { context.getSharedPreferences("school_biometric_settings", android.content.Context.MODE_PRIVATE) }
    val branchBiometricPrefs = remember(db.branchId) { context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE) }
    val schoolPermission = remember(refresh, db.branchId) {
        biometricPrefs.getBoolean("face_recognition_enabled", true) &&
            branchBiometricPrefs.getBoolean("face_recognition_enabled", true)
    }
    val count = remember(refresh) { db.faceTemplateCount() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && selectedId > 0L) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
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
                    check(saved) { "Template could not be encrypted or saved. Confirm active student status, Admin policy and recorded guardian consent." }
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
        if (!schoolPermission) {
            Text("Face Recognition is disabled by School Admin. Enable it from Settings > School Face Recognition Authorization before enrolling students.")
        } else if (students.isEmpty()) Text("No active students found.")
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
                            guardianName = ""
                            consentReference = ""
                            expanded = false
                            status = "Student changed. Check that this student's signed guardian consent is recorded before enrollment."
                        })
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("School Admin permission: ENABLED")
                    Text(
                        when {
                            db.encryptedFaceTemplate(selectedId) != null && guardianConsentRecorded -> "This phone already has an encrypted template for this student."
                            db.encryptedFaceTemplate(selectedId) != null -> "An old encrypted template exists but is blocked until guardian consent is recorded again."
                            else -> "No template is enrolled for this student on this phone."
                        }
                    )
                    Text("Templates on this phone: $count")
                }
            }
            Button(
                onClick = { picker.launch(arrayOf("image/*")) },
                enabled = !busy && schoolPermission && selectedId > 0L && guardianConsentRecorded,
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (busy) "Enrolling…" else "Choose Individual Reference Photo") }
            Text("Guardian permission is required for every student. Record the signed school consent form below; keep the original form in the school records.")
            OutlinedTextField(guardianName, { guardianName = it }, label = { Text("Parent / guardian name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(consentReference, { consentReference = it }, label = { Text("Signed consent form / register reference") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            if (guardianConsentRecorded) {
                Text("Guardian consent: RECORDED. Face enrollment is allowed while School Admin biometric policy is enabled.")
                OutlinedButton(
                    onClick = {
                        val revokedStudent = selected
                        val revoked = db.revokeFaceConsent(selectedId)
                        refresh++
                        status = if (revoked) "Guardian permission revoked locally. Removing any distributed face templates from Firebase…" else "No active consent record was found."
                        if (revoked && revokedStudent != null) {
                            scope.launch {
                                try {
                                    val user = FirebaseAuth.getInstance().currentUser ?: error("Sign in with the School Admin account to revoke distributed templates.")
                                    val claims = user.getIdToken(true).await().claims
                                    val schoolId = (claims["schoolId"] as? String) ?: (claims["school_id"] as? String) ?: error("Trusted schoolId claim is missing.")
                                    require(claims["role"] == "admin" && claims["cloudSyncEnabled"] == true && claims["biometricSyncEnabled"] == true) { "Trusted Admin biometric cloud permission is required to remove distributed templates." }
                                    val removed = CloudSchoolRepository().deleteFaceTemplateEnvelopesForStudent(schoolId, revokedStudent.reg)
                                    status = "Guardian permission revoked. Local template deleted and $removed distributed Firebase template envelope(s) removed. Previously downloaded copies on teacher phones must be refreshed or those devices must be revoked by Admin."
                                } catch (error: Exception) {
                                    status = "Local consent and template were revoked, but distributed template removal failed: ${error.localizedMessage ?: error.javaClass.simpleName}. Admin must remove the student template from authorized devices."
                                }
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Revoke Guardian Consent and Delete Face Template") }
            } else {
                Text("Guardian consent: NOT RECORDED. Face enrollment and automatic recognition are blocked.")
                Button(
                    onClick = {
                        val saved = db.recordFaceConsent(selectedId, guardianName, "PAPER_FORM", consentReference)
                        if (saved) {
                            refresh++
                            status = "Guardian consent recorded. Ensure the signed paper form is retained by the school."
                        } else status = "Could not record consent. Enter the guardian name and signed-form/register reference."
                    },
                    enabled = !busy && selectedId > 0L && guardianName.isNotBlank() && consentReference.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Record Signed Guardian Consent") }
            }
            val studentsWithPhotos = students.filter { it.photoUri.isNotBlank() && it.id in consentedStudentIds }
            OutlinedButton(
                onClick = {
                    busy = true
                    status = "Building offline face templates from existing student profile photos…"
                    scope.launch {
                        var enrolled = 0
                        var skipped = 0
                        studentsWithPhotos.forEach { student ->
                            var photo: Bitmap? = null
                            try {
                                val loadedPhoto = withContext(Dispatchers.IO) {
                                    loadOrientedPreviewBitmap(context, Uri.parse(student.photoUri))
                                }
                                photo = loadedPhoto
                                val embedding = model.createEmbedding(loadedPhoto)
                                if (embedding != null) {
                                    val saved = try {
                                        withContext(Dispatchers.IO) { db.storeFaceEmbedding(student.id, embedding) }
                                    } finally { embedding.fill(0f) }
                                    if (saved) enrolled++ else skipped++
                                } else skipped++
                            } catch (_: Exception) {
                                skipped++
                            } finally {
                                photo?.recycle()
                            }
                        }
                        refresh++
                        status = "Automatic enrollment finished: $enrolled student profile photo(s) enrolled; $skipped skipped. Each source photo must contain one clear face. You can add a better individual reference photo for skipped students."
                        busy = false
                    }
                },
                enabled = !busy && schoolPermission && studentsWithPhotos.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (busy) "Processing student photos…" else "Build Templates from Consented Student Photos (${studentsWithPhotos.size})") }
            Text("This uses existing student profile photos only when guardian consent is recorded. No camera capture or photo upload is required. Photos with no face, multiple faces or poor quality are skipped.")
        }
        Text(status)
        Text("Authorization: School Admin biometric policy and recorded guardian permission are both required. CCTV attendance is automatic after two consecutive confident matches; unknown and ambiguous faces are skipped for Admin review.")
        Text("Privacy: the chosen photo is read temporarily and discarded. It is not saved to Gallery or uploaded. The encrypted template is stored in this phone's private app database and Android Keystore.")
        Text("Important: this phone's Keystore key is device-bound. Face templates are not copied to other phones; each phone must be securely enrolled separately until a server-managed device-key distribution system is deployed.")
    }
}
