package com.aljaffar.attendance

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.matchParentSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private fun loadOrientedPreviewBitmap(context: android.content.Context, uri: android.net.Uri): Bitmap {
    val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,bounds) }
        ?: error("Selected image could not be opened.")
    var sample=1
    while(maxOf(bounds.outWidth,bounds.outHeight)/sample>1600) sample*=2
    val options=BitmapFactory.Options().apply { inSampleSize=sample; inPreferredConfig=Bitmap.Config.ARGB_8888 }
    val decoded=context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,options) }
        ?: error("Selected image could not be decoded.")
    val orientation=runCatching {
        context.contentResolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL) }
    }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
    val matrix=Matrix()
    when(orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f,1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> { matrix.setRotate(180f); matrix.postScale(-1f,1f) }
        ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f,1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f,1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
    }
    return if(matrix.isIdentity) decoded else Bitmap.createBitmap(decoded,0,0,decoded.width,decoded.height,matrix,true).also {
        if(it!==decoded) decoded.recycle()
    }
}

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
    refreshKey: Int,
    onAttendanceMarked: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val students = remember(role, teacherId, refreshKey) {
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
    var photoBitmap by remember { mutableStateOf<Bitmap?>(null) }
    val photoAssignments = remember { mutableStateMapOf<Int, Long>() }
    var expandedFace by remember { mutableStateOf<Int?>(null) }
    var photoBusy by remember { mutableStateOf(false) }
    var marking by remember { mutableStateOf(false) }
    var consentConfirmed by remember { mutableStateOf(false) }
    var photoRequestId by remember { mutableIntStateOf(0) }
    val consentedStudents = remember(students,refreshKey) { students.filter { db.faceConsent(it.id)?.get(2)=="CONSENTED" } }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
        if (!it) cameraError = "Camera permission is required to start the live preview."
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            photoRequestId++
            val requestId=photoRequestId
            photoBusy = true
            photoFaces = emptyList()
            photoBitmap = null
            photoAssignments.clear()
            photoStatus = "Analyzing group photo. No student identities are inferred."
            scope.launch {
                val detector = FaceDetection.getClient(
                    FaceDetectorOptions.Builder()
                        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                        .build()
                )
                try {
                    val bitmap = withContext(Dispatchers.IO) { loadOrientedPreviewBitmap(context,uri) }
                    val faces = detector.process(InputImage.fromBitmap(bitmap,0)).await()
                    if(requestId!=photoRequestId) {
                        bitmap.recycle()
                        return@launch
                    }
                    photoBitmap = bitmap
                    photoFaces = faces.map { Rect(it.boundingBox) }
                        .sortedWith(compareBy<Rect> { it.top }.thenBy { it.left })
                    photoStatus = if (faces.isEmpty()) {
                        "No faces detected. Try a clearer, well-lit group photo."
                    } else {
                        "${faces.size} face(s) detected. Match the numbered boxes to students manually; unknown people can be left unassigned."
                    }
                } catch (error: Exception) {
                    if(requestId==photoRequestId) {
                        photoStatus = error.localizedMessage ?: "Could not analyze this photo."
                    }
                } finally {
                    detector.close()
                    if(requestId==photoRequestId) photoBusy = false
                }
            }
        }
    }

    val assignedIds = photoAssignments.values.toList()
    val hasDuplicates = assignedIds.size != assignedIds.distinct().size
    val canMark = consentConfirmed && photoFaces.isNotEmpty() && assignedIds.isNotEmpty() && !hasDuplicates &&
        assignedIds.all { id -> consentedStudents.any { it.id == id } } && !marking && !photoBusy

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Student Face Scan", style = MaterialTheme.typography.titleLarge)
        Text("Live camera detects faces only. It does not identify students or automatically mark attendance.")
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                Checkbox(
                    checked=consentConfirmed,
                    onCheckedChange={ confirmed ->
                        consentConfirmed=confirmed
                        if(!confirmed) {
                            photoRequestId++
                            photoBusy=false
                            photoBitmap=null
                            photoFaces=emptyList()
                            photoAssignments.clear()
                            photoStatus="Photo review cleared because consent confirmation was turned off."
                        }
                    }
                )
                Column(Modifier.weight(1f)) {
                    Text("Guardian consent confirmation",style=MaterialTheme.typography.titleSmall)
                    Text("I confirm that every student I may identify in this photo or live camera view has active guardian consent recorded. I will leave unknown and non-consented faces unassigned.",style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text("Only students with active guardian consent can be selected. Face detection is temporary; no photo or face template is saved.")
        Button(
            onClick = { photoPicker.launch("image/*") },
            enabled = consentConfirmed && consentedStudents.isNotEmpty() && !photoBusy && !marking,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Select Group Photo for Manual Review") }
        if(consentConfirmed && consentedStudents.isEmpty()) {
            Text("No students have active guardian consent recorded. Group-photo matching is unavailable.",color=MaterialTheme.colorScheme.error)
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(photoStatus)
                Text("Detected faces: ${photoFaces.size}")
                Text("Photos are analyzed temporarily. They are not saved, uploaded, or used to create biometric templates.")
            }
        }
        if (photoBusy) Text("Analyzing photo…")
        photoBitmap?.let { bitmap ->
            Box(Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat()/bitmap.height.toFloat())) {
                Image(
                    bitmap=bitmap.asImageBitmap(),
                    contentDescription="Selected group photo with detected face boxes",
                    modifier=Modifier.matchParentSize(),
                    contentScale=ContentScale.Fit
                )
                Canvas(Modifier.matchParentSize()) {
                    val scale=minOf(size.width/bitmap.width,size.height/bitmap.height)
                    val offsetX=(size.width-bitmap.width*scale)/2f
                    val offsetY=(size.height-bitmap.height*scale)/2f
                    photoFaces.forEachIndexed { index, rect ->
                        val left=offsetX+rect.left*scale
                        val top=offsetY+rect.top*scale
                        val width=rect.width()*scale
                        val height=rect.height()*scale
                        drawRect(
                            color=Color(0xFF00C853),
                            topLeft=Offset(left,top),
                            size=Size(width,height),
                            style=Stroke(width=3.dp.toPx())
                        )
                        drawIntoCanvas { canvas ->
                            val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                color=android.graphics.Color.WHITE
                                textSize=18.dp.toPx()
                                typeface=android.graphics.Typeface.DEFAULT_BOLD
                            }
                            canvas.nativeCanvas.drawText("#${index+1}",left,(top-6.dp.toPx()).coerceAtLeast(18.dp.toPx()),paint)
                        }
                    }
                }
            }
            OutlinedButton(onClick={
                photoRequestId++
                photoBusy=false
                photoBitmap=null
                photoFaces=emptyList()
                photoAssignments.clear()
                photoStatus="Photo review cleared."
            },modifier=Modifier.fillMaxWidth()) { Text("Clear Selected Photo") }
        }
        photoFaces.forEachIndexed { index, bounds ->
            val selected = consentedStudents.firstOrNull { it.id == photoAssignments[index] }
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
                            consentedStudents.forEach { student ->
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
                    val selectedIds=photoAssignments.toSortedMap().values.toList()
                    val count=db.markGroupPhotoAttendance(
                        selectedIds,role,if(role=="Teacher") teacherId else null
                    )
                    check(count==selectedIds.size) {
                        "Attendance was not saved. Check that selected students are active and within the teacher's assigned class."
                    }
                    photoFaces = emptyList()
                    photoBitmap = null
                    photoAssignments.clear()
                    photoStatus = "Confirmed: $count manually identified student(s) marked Present for today. Unassigned faces were skipped; the photo preview was cleared."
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
        if (!consentConfirmed) {
            Text("Live face detection is disabled until guardian-consent confirmation is provided.")
        } else if (!hasPermission) {
            Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) { Text("Allow Camera") }
        } else {
            AndroidView(
                modifier = Modifier.fillMaxWidth().height(260.dp),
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

    DisposableEffect(hasPermission, consentConfirmed, previewView, lifecycleOwner) {
        var executor: ExecutorService? = null
        var detector: FaceDetector? = null
        var provider: ProcessCameraProvider? = null
        var disposed = false
        if (hasPermission && consentConfirmed && consentedStudents.isNotEmpty() && previewView != null) {
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                if(disposed) return@addListener
                try {
                    val cameraProvider = future.get()
                    if(disposed) return@addListener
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
            disposed = true
            provider?.unbindAll()
            detector?.close()
            executor?.shutdown()
        }
    }
}
