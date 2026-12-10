package com.aljaffar.attendance

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Rect
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Live face detection plus teacher/admin-reviewed group-photo attendance.
 * Face detection never identifies a student. Every photo-to-student assignment is
 * selected manually by an authorized staff member before attendance is written.
 * Selected images and face crops are not persisted and no biometric template is made.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FaceCameraScreen(
    db: SchoolDb,
    role: String,
    teacherId: Long,
    onAttendanceMarked: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val students = remember(role, teacherId) {
        if (role == "Teacher") db.studentsForTeacher(teacherId) else db.students()
    }
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var faceCount by remember { mutableIntStateOf(0) }
    var photoStatus by remember { mutableStateOf("No photo selected.") }
    var cameraError by remember { mutableStateOf("") }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var photoFaces by remember { mutableStateOf<List<Rect>>(emptyList()) }
    val photoAssignments = remember { mutableStateMapOf<Int, Long>() }
    var expandedFace by remember { mutableStateOf<Int?>(null) }
    var photoBusy by remember { mutableStateOf(false) }
    var marking by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
        if (!it) cameraError = "Camera permission is required to start the live preview."
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            photoBusy = true
            photoFaces = emptyList()
            photoAssignments.clear()
            photoStatus = "Analyzing group photo. No student identities are inferred."
            scope.launch {
                val detector = FaceDetection.getClient(
                    FaceDetectorOptions.Builder()
                        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                        .build()
                )
                try {
                    val image = InputImage.fromFilePath(context, uri)
                    val faces = detector.process(image).await()
                    photoFaces = faces.map { Rect(it.boundingBox) }
                    photoStatus = if (faces.isEmpty()) {
                        "No faces detected. Try a clearer, well-lit group photo."
                    } else {
                        "${faces.size} face(s) detected. Assign each known student manually below; unknown people can be left unassigned."
                    }
                } catch (error: Exception) {
                    photoStatus = error.localizedMessage ?: "Could not analyze this photo."
                } finally {
                    detector.close()
                    photoBusy = false
                }
            }
        }
    }

    val assignedIds = photoAssignments.values.toList()
    val hasDuplicates = assignedIds.size != assignedIds.distinct().size
    val canMark = photoFaces.isNotEmpty() && assignedIds.isNotEmpty() && !hasDuplicates &&
        assignedIds.all { id -> students.any { it.id == id } } && !marking && !photoBusy

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Student Face Scan", style = MaterialTheme.typography.titleLarge)
        Text("Live camera detects faces only. It does not identify students or automatically mark attendance.")
        Button(
            onClick = { photoPicker.launch("image/*") },
            enabled = !photoBusy && !marking,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Select Group Photo for Manual Review") }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(photoStatus)
                Text("Detected faces: ${photoFaces.size}")
                Text("Photos are analyzed temporarily. They are not saved, uploaded, or used to create biometric templates.")
            }
        }
        if (photoBusy) Text("Analyzing photo…")
        photoFaces.forEachIndexed { index, bounds ->
            val selected = students.firstOrNull { it.id == photoAssignments[index] }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Detected face #${index + 1}", style = MaterialTheme.typography.titleMedium)
                    Text("Image bounds: left ${bounds.left}, top ${bounds.top}, width ${bounds.width()}, height ${bounds.height()}")
                    ExposedDropdownMenuBox(
                        expanded = expandedFace == index,
                        onExpandedChange = { expandedFace = if (expandedFace == index) null else index }
                    ) {
                        OutlinedTextField(
                            value = selected?.let { "${it.name} • ${it.grade} • ${it.reg}" } ?: "Leave unknown / choose student",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Staff: identify this face manually") },
                            modifier = Modifier.menuAnchor().fillMaxWidth()
                        )
                        ExposedDropdownMenu(
                            expanded = expandedFace == index,
                            onDismissRequest = { expandedFace = null }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Leave unassigned / unknown") },
                                onClick = { photoAssignments.remove(index); expandedFace = null }
                            )
                            students.forEach { student ->
                                DropdownMenuItem(
                                    text = { Text("${student.name} • ${student.grade} • ${student.reg}") },
                                    onClick = { photoAssignments[index] = student.id; expandedFace = null }
                                )
                            }
                        }
                    }
                }
            }
        }
        if (hasDuplicates) {
            Text("A student is assigned to more than one detected face. Please correct the assignments.", color = MaterialTheme.colorScheme.error)
        }
        Button(
            onClick = {
                if (!canMark) return@Button
                marking = true
                try {
                    photoAssignments.toSortedMap().forEach { (_, studentId) ->
                        db.mark(studentId, "Present", role, if (role == "Teacher") teacherId else null)
                    }
                    val count = photoAssignments.size
                    photoFaces = emptyList()
                    photoAssignments.clear()
                    photoStatus = "Confirmed: $count manually identified student(s) marked Present for today. Unassigned faces were skipped."
                    onAttendanceMarked()
                } catch (error: Exception) {
                    photoStatus = "Attendance could not be completed: ${error.localizedMessage ?: "unknown error"}"
                } finally {
                    marking = false
                }
            },
            enabled = canMark,
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (marking) "Saving attendance…" else "Confirm Selected Students as Present") }
        if (!hasPermission) {
            Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) { Text("Allow Camera") }
        } else {
            AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f),
                factory = { viewContext ->
                    PreviewView(viewContext).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        previewView = this
                    }
                }
            )
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text("Faces currently detected in live video: $faceCount", style = MaterialTheme.typography.titleMedium)
                    Text("Live detection does not identify students. Use manual photo review or the regular attendance screen.")
                }
            }
        }
        if (cameraError.isNotBlank()) Text(cameraError, color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(4.dp))
    }

    DisposableEffect(hasPermission, previewView, lifecycleOwner) {
        var executor: ExecutorService? = null
        var detector: FaceDetector? = null
        var provider: ProcessCameraProvider? = null
        if (hasPermission && previewView != null) {
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                try {
                    val cameraProvider = future.get()
                    provider = cameraProvider
                    executor = Executors.newSingleThreadExecutor()
                    detector = FaceDetection.getClient(
                        FaceDetectorOptions.Builder()
                            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                            .build()
                    )
                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView!!.surfaceProvider)
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(executor!!) { proxy ->
                        val mediaImage = proxy.image
                        if (mediaImage == null) {
                            proxy.close()
                        } else {
                            detector!!.process(InputImage.fromMediaImage(mediaImage, proxy.imageInfo.rotationDegrees))
                                .addOnSuccessListener { faces -> faceCount = faces.size }
                                .addOnFailureListener { cameraError = it.localizedMessage ?: "Face detection failed." }
                                .addOnCompleteListener { proxy.close() }
                        }
                    }
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
                } catch (error: Exception) {
                    cameraError = error.localizedMessage ?: "Unable to start camera."
                }
            }, ContextCompat.getMainExecutor(context))
        }
        onDispose {
            provider?.unbindAll()
            detector?.close()
            executor?.shutdown()
        }
    }
}
