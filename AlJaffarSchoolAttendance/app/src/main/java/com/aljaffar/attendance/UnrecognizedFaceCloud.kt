package com.aljaffar.attendance

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.storage.FirebaseStorage
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val FACE_SNAPSHOT_RETENTION_MS = 24L * 60L * 60L * 1000L

private suspend fun currentFaceSchoolId(): String {
    val user = FirebaseAuth.getInstance().currentUser ?: error("Sign in to upload unrecognized faces.")
    val token = user.getIdToken(false).await()
    require(token.claims["biometricSyncEnabled"] == true) { "School biometric sync is not authorized for this account." }
    val role = token.claims["role"] as? String
    require(role == "teacher" || role == "admin") { "Only authorized school accounts can upload face review images." }
    return token.claims["schoolId"] as? String ?: error("School ID claim is missing.")
}

/** Uploads only a cropped, unresolved face. It is not an identity template. */
suspend fun uploadUnrecognizedFaceSnapshot(
    bitmap: Bitmap,
    branchId: String,
    deviceLabel: String = android.os.Build.MODEL ?: "Android"
): Boolean {
    val user = FirebaseAuth.getInstance().currentUser ?: return false
    val schoolId = currentFaceSchoolId()
    val id = UUID.randomUUID().toString().replace("-", "")
    val now = System.currentTimeMillis()
    val storagePath = "schools/$schoolId/unrecognizedFaceSnapshots/$id.jpg"
    val bytes = ByteArrayOutputStream().use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
        out.toByteArray()
    }
    require(bytes.isNotEmpty() && bytes.size <= 4 * 1024 * 1024) { "Unrecognized face image is too large." }
    val metadata = com.google.firebase.storage.StorageMetadata.Builder()
        .setContentType("image/jpeg")
        .setCustomMetadata("uploadedBy", user.uid)
        .setCustomMetadata("branchId", branchId.take(80))
        .build()
    FirebaseStorage.getInstance().reference.child(storagePath).putBytes(bytes, metadata).await()
    try {
        FirebaseFirestore.getInstance()
            .collection("schools").document(schoolId)
            .collection("unrecognizedFaceSnapshots").document(id)
            .set(mapOf(
                "storagePath" to storagePath,
                "uploadedBy" to user.uid,
                "branchId" to branchId.take(80),
                "deviceLabel" to deviceLabel.take(80),
                "capturedAt" to com.google.firebase.Timestamp(Date(now)),
                "expiresAt" to com.google.firebase.Timestamp(Date(now + FACE_SNAPSHOT_RETENTION_MS)),
                "state" to "PENDING",
                "schemaVersion" to 1
            )).await()
    } catch (error: Exception) {
        runCatching { FirebaseStorage.getInstance().reference.child(storagePath).delete().await() }
        throw error
    } finally {
        bytes.fill(0)
    }
    return true
}

private data class UnrecognizedFaceItem(
    val id: String,
    val storagePath: String,
    val branchId: String,
    val capturedAt: Long,
    val expiresAt: Long
)

@Composable
fun AdminUnrecognizedFacesReview(db: SchoolDb, refreshKey: Int, onStudentAdded: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<UnrecognizedFaceItem>>(emptyList()) }
    var images by remember { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<UnrecognizedFaceItem?>(null) }
    var reg by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var father by remember { mutableStateOf("") }
    var bform by remember { mutableStateOf("") }
    var grade by remember { mutableStateOf("Nursery") }
    var phone by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }

    fun reload() {
        scope.launch {
            loading = true
            try {
                val schoolId = currentFaceSchoolId()
                val now = System.currentTimeMillis()
                val query = FirebaseFirestore.getInstance().collection("schools").document(schoolId)
                    .collection("unrecognizedFaceSnapshots")
                    .whereEqualTo("state", "PENDING")
                    .get().await()
                val active = query.documents.mapNotNull { doc ->
                    val expiry = doc.getTimestamp("expiresAt")?.toDate()?.time ?: 0L
                    val path = doc.getString("storagePath") ?: return@mapNotNull null
                    if (expiry <= now) {
                        scope.launch {
                            runCatching { FirebaseStorage.getInstance().reference.child(path).delete().await() }
                            runCatching { doc.reference.delete().await() }
                        }
                        null
                    } else UnrecognizedFaceItem(
                        doc.id, path, doc.getString("branchId") ?: "",
                        doc.getTimestamp("capturedAt")?.toDate()?.time ?: 0L, expiry
                    )
                }.sortedByDescending { it.capturedAt }
                val loaded = linkedMapOf<String, Bitmap>()
                active.forEach { item ->
                    runCatching {
                        val bytes = FirebaseStorage.getInstance().reference.child(item.storagePath).getBytes(4L * 1024L * 1024L).await()
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { loaded[item.id] = it }
                    }
                }
                images.values.forEach { it.recycle() }
                images = loaded
                items = active
                message = if(active.isEmpty()) "No unrecognized faces are waiting for review." else "Review the images and add a student if identified."
            } catch (error: Exception) {
                message = error.localizedMessage ?: "Could not load unrecognized face images."
            } finally { loading = false }
        }
    }

    LaunchedEffect(refreshKey) { reload() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Unrecognized Faces — Admin Review")
        Text(message)
        OutlinedButton(onClick = { reload() }, enabled = !loading) { Text(if(loading) "Loading…" else "Refresh review list") }
        items.forEach { item ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    images[item.id]?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().height(170.dp)) }
                    Text("Branch: ${item.branchId.ifBlank { "Not specified" }}")
                    Text("Captured: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(item.capturedAt))}")
                    Text("Temporary image expires: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(item.expiresAt))}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            selected = item
                            reg = ""; name = ""; father = ""; bform = ""; grade = "Nursery"; phone = ""
                        }, enabled = images[item.id] != null) { Text("Add as Student") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                runCatching { FirebaseStorage.getInstance().reference.child(item.storagePath).delete().await() }
                                runCatching { FirebaseFirestore.getInstance().collection("schools").document(currentFaceSchoolId()).collection("unrecognizedFaceSnapshots").document(item.id).delete().await() }
                                reload()
                            }
                        }) { Text("Delete now") }
                    }
                }
            }
        }
    }

    selected?.let { item ->
        AlertDialog(
            onDismissRequest = { if(!saving) selected = null },
            title = { Text("Add Student from Face Image") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(reg, { reg=it }, label={Text("Registration number")})
                    OutlinedTextField(name, { name=it }, label={Text("Student name")})
                    OutlinedTextField(father, { father=it }, label={Text("Father name")})
                    OutlinedTextField(bform, { bform=it }, label={Text("B-Form (optional)")})
                    OutlinedTextField(grade, { grade=it }, label={Text("Class")})
                    OutlinedTextField(phone, { phone=it }, label={Text("Phone (optional)")})
                }
            },
            confirmButton = {
                Button(enabled = !saving && reg.isNotBlank() && name.isNotBlank() && father.isNotBlank(), onClick = {
                    scope.launch {
                        saving = true
                        try {
                            val bitmap = images[item.id] ?: error("Face image is unavailable.")
                            val folder = File(context.filesDir, db.photoDirectoryName).apply { mkdirs() }
                            val photo = File(folder, "student_face_${UUID.randomUUID()}.jpg")
                            photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                            val uri = Uri.fromFile(photo).toString()
                            if(!db.addStudent(reg, name, father, bform, grade, phone, uri)) {
                                photo.delete()
                                error(db.studentNumberExists(reg, bform) ?: "Student could not be added.")
                            }
                            val schoolId = currentFaceSchoolId()
                            FirebaseStorage.getInstance().reference.child(item.storagePath).delete().await()
                            FirebaseFirestore.getInstance().collection("schools").document(schoolId)
                                .collection("unrecognizedFaceSnapshots").document(item.id).delete().await()
                            requestSchoolCloudSync(context)
                            message = "Student added successfully."
                            selected = null
                            onStudentAdded()
                            reload()
                        } catch(error: Exception) {
                            message = error.localizedMessage ?: "Student could not be added."
                        } finally { saving = false }
                    }
                }) { Text(if(saving) "Saving…" else "Save Student") }
            },
            dismissButton = { OutlinedButton(onClick={selected=null}, enabled=!saving) { Text("Cancel") } }
        )
    }
}
