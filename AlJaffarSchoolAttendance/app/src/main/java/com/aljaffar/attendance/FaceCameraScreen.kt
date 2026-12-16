package com.aljaffar.attendance

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Build
import android.graphics.ImageDecoder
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.sp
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

internal fun loadOrientedPreviewBitmap(context: android.content.Context, uri: android.net.Uri): Bitmap {
    // Content providers may return HEIC/WebP or cloud-backed document streams even when
    // the picker label says JPG. Prefer the platform decoder, then fall back to EXIF-aware JPEG/PNG.
    if (Build.VERSION.SDK_INT >= 28) {
        runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                val maxSide = maxOf(width, height)
                if (maxSide > 2560) {
                    val scale = 2560f / maxSide
                    decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = true
            }
        }
    }

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        ?: error("Selected image could not be opened by Android. Copy it to this phone and select it again.")
    require(bounds.outWidth > 0 && bounds.outHeight > 0) {
        "The selected file is not a supported image. Choose a JPG or PNG photo."
    }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2560) sample *= 2
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoded = context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, options)
    } ?: error("Android could not decode this image. Try exporting it as a standard JPG.")
    val orientation = runCatching {
        context.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
    }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> { matrix.setRotate(180f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
    }
    return if (matrix.isIdentity) decoded else Bitmap.createBitmap(
        decoded, 0, 0, decoded.width, decoded.height, matrix, true
    ).also { if (it !== decoded) decoded.recycle() }
}

/**
 * Live detection plus offline YuNet/SFace identity suggestions for combined photos.
 * School-admin-authorized, locally enrolled active students can be suggested. A teacher
 * reviews and confirms every assignment before attendance is written. Group photos are temporary.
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
    DisposableEffect(context) { scheduleUnrecognizedFaceSnapshotCleanup(context); onDispose { } }
    val scope = rememberCoroutineScope()
    val students = remember(role, teacherId, refreshKey) {
        if (role == "Teacher") db.studentsForTeacher(teacherId) else db.students()
    }
    // Both School Admin biometric policy and recorded guardian consent gate local matching.
    val consentedFaceStudentIds = remember(refreshKey, db.branchId) { db.consentedFaceStudentIds() }
    val enrollmentStudents = students.filter { it.id in consentedFaceStudentIds }
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var faceCount by remember { mutableIntStateOf(0) }
    var recognizedCount by remember { mutableIntStateOf(0) }
    var unrecognizedCount by remember { mutableIntStateOf(0) }
    val sessionRecognizedStudentIds = remember { mutableStateMapOf<Long, Boolean>() }
    var useFrontCamera by remember { mutableStateOf(false) }
    var photoStatus by remember { mutableStateOf("No photo selected.") }
    var cameraError by remember { mutableStateOf("") }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var photoFaces by remember { mutableStateOf<List<Rect>>(emptyList()) }
    var photoBitmap by remember { mutableStateOf<Bitmap?>(null) }
    val photoAssignments = remember { mutableStateMapOf<Int, Long>() }
    var expandedFace by remember { mutableStateOf<Int?>(null) }
    var photoBusy by remember { mutableStateOf(false) }
    var marking by remember { mutableStateOf(false) }
    var reviewedAssignments by remember { mutableStateOf(false) }
    var recognitionStatus by remember { mutableStateOf("") }
    val faceEnabled = remember(refreshKey,db.branchId) {
        context.getSharedPreferences("school_biometric_settings", android.content.Context.MODE_PRIVATE)
            .getBoolean("face_recognition_enabled",true) &&
            context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE)
                .getBoolean("face_recognition_enabled",true)
    }
    var photoRequestId by remember { mutableIntStateOf(0) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
        if (!it) cameraError = "Camera permission is required to start the live preview."
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            photoRequestId++
            val requestId=photoRequestId
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            photoBusy = true
            photoFaces = emptyList()
            photoBitmap?.recycle()
            photoBitmap = null
            photoAssignments.clear()
            reviewedAssignments = false
            recognitionStatus=""
            photoStatus = "Opening selected photo…"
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
                    val detectedRects = faces.map { Rect(it.boundingBox) }
                        .sortedWith(compareBy<Rect> { it.top }.thenBy { it.left })
                    photoFaces = detectedRects
                    photoAssignments.clear()
                    if (detectedRects.isEmpty()) {
                        recognitionStatus = "No faces available for recognition."
                        photoStatus = "No faces detected. Try a clearer, well-lit group photo."
                    } else {
                        photoStatus = "${detectedRects.size} face(s) detected. Running offline YuNet + SFace matching on this phone."
                        val policySyncPrefs = context.getSharedPreferences(
                            "school_sync_metadata_${db.branchId}", android.content.Context.MODE_PRIVATE
                        )
                        val policyAt = policySyncPrefs.getLong("biometric_policy_last_success_epoch_ms", 0L)
                        val policyFresh = policyAt > 0L &&
                            System.currentTimeMillis() - policyAt <= 30L * 60L * 1000L
                        val centralPolicyEnabled = policySyncPrefs.getBoolean("biometric_policy_enabled", false) &&
                            context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE)
                                .getBoolean("face_recognition_enabled", false)
                        val teacherRecognitionAllowed = role != "Teacher" || (policyFresh && centralPolicyEnabled)
                        if (!teacherRecognitionAllowed) {
                            photoAssignments.clear()
                            recognitionStatus = "Recognition paused: School Admin's biometric permission is not current or is disabled. Connect and sync the school policy."
                            photoStatus = "Faces detected, but identity matching is blocked until the School Admin policy is synchronized."
                        } else {
                        val enrolledTemplates = withContext(Dispatchers.IO) { enrollmentStudents.mapNotNull { student ->
                            db.loadFaceEmbedding(student.id)?.let { FaceTemplate(student.id, it, true) }
                        } }
                        val matcher = FaceEmbeddingMatcher()
                        val model = OpenCvYuNetSFaceEmbeddingModel(context)
                        val matches = detectedRects.mapIndexedNotNull { faceIndex, faceRect ->
                            val padX = (faceRect.width() * 0.20f).toInt().coerceAtLeast(8)
                            val padY = (faceRect.height() * 0.25f).toInt().coerceAtLeast(8)
                            val cropRect = Rect(
                                faceRect.left - padX, faceRect.top - padY,
                                faceRect.right + padX, faceRect.bottom + padY
                            )
                            if (!cropRect.intersect(0, 0, bitmap.width, bitmap.height) ||
                                cropRect.width() < 40 || cropRect.height() < 40) {
                                return@mapIndexedNotNull (faceIndex to FaceMatchResult(null, 0f, MatchStatus.INVALID_EMBEDDING))
                            }
                            val crop = Bitmap.createBitmap(bitmap, cropRect.left, cropRect.top, cropRect.width(), cropRect.height())
                            val embedding = try { model.createEmbedding(crop) } finally { crop.recycle() }
                            val result = if (embedding == null) FaceMatchResult(null, 0f, MatchStatus.INVALID_EMBEDDING)
                                else try { matcher.match(embedding, enrolledTemplates) } finally { embedding.fill(0f) }
                            faceIndex to result
                        }
                        val matchedIds = matches.mapNotNull { (_, result) ->
                            if (result.status == MatchStatus.MATCHED) result.studentId else null
                        }
                        val uniqueMatches = matchedIds.groupingBy { it }.eachCount().filterValues { it == 1 }.keys
                        matches.forEach { (faceIndex, result) ->
                            if (result.status == MatchStatus.MATCHED && result.studentId != null && result.studentId in uniqueMatches) {
                                photoAssignments[faceIndex] = result.studentId!!
                            }
                        }
                        enrolledTemplates.forEach { it.embedding.fill(0f) }
                        reviewedAssignments = false
                        val recognized = photoAssignments.size
                        if (recognized > 0) db.recordRecognizedSchoolEntries(photoAssignments.values.toList(), "GROUP_PHOTO")
                        val unresolved = detectedRects.size - recognized
                        recognizedCount = recognized
                        unrecognizedCount = unresolved
                        var uploadedSnapshots = 0
                        runCatching { flushPendingUnrecognizedFaceSnapshots(context, db.branchId) }
                        val unknownIndexes = detectedRects.indices.filterNot { photoAssignments.containsKey(it) }
                        unknownIndexes.forEach { unknownIndex ->
                            val faceRect = detectedRects[unknownIndex]
                            val padX = (faceRect.width() * 0.20f).toInt().coerceAtLeast(8)
                            val padY = (faceRect.height() * 0.25f).toInt().coerceAtLeast(8)
                            val cropRect = Rect(faceRect.left-padX, faceRect.top-padY, faceRect.right+padX, faceRect.bottom+padY)
                            if (cropRect.intersect(0,0,bitmap.width,bitmap.height) && cropRect.width() >= 40 && cropRect.height() >= 40) {
                                val crop = Bitmap.createBitmap(bitmap,cropRect.left,cropRect.top,cropRect.width(),cropRect.height())
                                try {
                                    if (uploadUnrecognizedFaceSnapshot(crop, db.branchId)) uploadedSnapshots++
                                } catch (_: Exception) {
                                    runCatching { queueUnrecognizedFaceSnapshot(context, crop, db.branchId) }
                                } finally { crop.recycle() }
                            }
                        }
                        val autoMarked = if (recognized > 0) {
                            withContext(Dispatchers.IO) {
                                db.markGroupPhotoAttendance(
                                    photoAssignments.values.toList(),
                                    role,
                                    if (role == "Teacher") teacherId else null
                                )
                            }
                        } else 0
                        if (autoMarked > 0) {
                            requestSchoolCloudSync(context)
                            onAttendanceMarked()
                        }
                        val failedEmbeddings = matches.count { it.second.status == MatchStatus.INVALID_EMBEDDING }
                        recognitionStatus = buildString {
                            append("Automatic attendance: $autoMarked student(s) marked Present. $unresolved unknown/ambiguous face(s); $uploadedSnapshots snapshot(s) sent for Admin review.")
                            if (failedEmbeddings > 0) append(" $failedEmbeddings face crop(s) could not be processed. Model diagnostic: ${model.lastDiagnostic}")
                            append(" School Admin can verify and correct attendance after cutoff.")
                        }
                        photoStatus = "Recognition finished on this phone. Unknown or uncertain faces were left unassigned."
                        }
                    }
                } catch (error: Exception) {
                    if(requestId==photoRequestId) {
                        photoFaces=emptyList()
                        photoAssignments.clear()
                        reviewedAssignments=false
                        recognitionStatus=""
                        val detail=error.localizedMessage ?: error.javaClass.simpleName
                        photoStatus=when {
                            detail.contains("could not be opened",true) -> "Image file could not be opened. Choose a valid JPG or PNG from Gallery or Files."
                            detail.contains("could not be decoded",true) -> "This image format is not supported or the file is damaged. Choose a JPG or PNG image."
                            else -> "Photo analysis failed: $detail"
                        }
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
    val canMark = faceEnabled && reviewedAssignments && photoFaces.isNotEmpty() && assignedIds.isNotEmpty() && !hasDuplicates &&
        assignedIds.all { id -> students.any { it.id == id } } && !marking && !photoBusy

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Student Face Scan", style = MaterialTheme.typography.titleLarge)
        if(!faceEnabled) {
            Text("Face Recognition is disabled by School Admin. Admin can enable it from Settings > Biometric Privacy.",color=MaterialTheme.colorScheme.error)
            return@Column
        }
        Text("Live camera detects faces. Offline YuNet + SFace matching automatically marks unique confident matches Present. Teacher attendance permission is optional; School Admin verifies and corrects records after the cutoff.")
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick={useFrontCamera=false},modifier=Modifier.weight(1f),enabled=useFrontCamera) { Text("Back Camera") }
            OutlinedButton(onClick={useFrontCamera=true},modifier=Modifier.weight(1f),enabled=!useFrontCamera) { Text("Front Camera") }
        }
        Text("School Admin-authorized students with locally enrolled encrypted templates can be suggested. The selected group photo is temporary; it is not uploaded or saved as a biometric template.")
        Text("${enrollmentStudents.size} active student(s) are eligible under the School Admin biometric setting. Guardian consent must be recorded before recognition.",fontSize=12.sp,color=Color.Gray)
        Text("This phone currently has ${students.size} active roster student(s) and ${db.faceTemplateCount()} locally stored face template(s). If the template count is zero, use Settings > Face Enroll on this phone.",fontSize=12.sp,color=Color.Gray)
        Button(
            onClick = { photoPicker.launch(arrayOf("image/*")) },
            enabled = !photoBusy && !marking,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Select Group Photo for Automatic Recognition") }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(photoStatus)
                if(photoBitmap!=null || photoBusy) Text("Detected faces: ${photoFaces.size}")
                if(recognitionStatus.isNotBlank()) Text(recognitionStatus)
                Text("Photos are analyzed temporarily on this phone. Only pre-enrolled encrypted templates are used; no group photo is uploaded or retained.")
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
                photoBitmap?.recycle()
                photoBitmap=null
                photoFaces=emptyList()
                photoAssignments.clear()
                recognizedCount=0
                unrecognizedCount=0
                photoStatus="Photo review cleared."
            },modifier=Modifier.fillMaxWidth()) { Text("Clear Selected Photo") }
        }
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
                                onClick = { photoAssignments.remove(index); reviewedAssignments = false; expandedFace = null }
                            )
                            enrollmentStudents.forEach { student ->
                                DropdownMenuItem(
                                    text = { Text("${student.name} • ${student.grade} • ${student.reg}") },
                                    onClick = { photoAssignments[index] = student.id; reviewedAssignments = false; expandedFace = null }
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
        if (assignedIds.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = reviewedAssignments, onCheckedChange = { reviewedAssignments = it })
                Text("I have reviewed every suggested name and face assignment before marking attendance.")
            }
        }
        Button(
            onClick = {
                if (!canMark) return@Button
                marking = true
                try {
                    val adminSwitch = context.getSharedPreferences(
                        "school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE
                    ).getBoolean("face_recognition_enabled", true)
                    check(adminSwitch) { "School Admin has disabled face recognition on this device." }
                    val selectedIds=photoAssignments.toSortedMap().values.toList()
                    if (role == "Teacher") {
                        val consentPrefs = context.getSharedPreferences(
                            "school_sync_metadata_${db.branchId}", android.content.Context.MODE_PRIVATE
                        )
                        val policyAt = consentPrefs.getLong("biometric_policy_last_success_epoch_ms", 0L)
                        check(policyAt > 0L && System.currentTimeMillis() - policyAt <= 30L * 60L * 1000L &&
                            consentPrefs.getBoolean("biometric_policy_enabled", false) &&
                            context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE)
                                .getBoolean("face_recognition_enabled", false)) {
                            "School Admin's biometric permission is disabled or stale. Sync the school policy before confirming attendance."
                        }
                    }
                    check(selectedIds.isNotEmpty() && selectedIds.distinct().size == selectedIds.size) {
                        "No unique student identity suggestions are selected."
                    }
                                        val count=db.markGroupPhotoAttendance(
                        selectedIds,role,if(role=="Teacher") teacherId else null
                    )
                    check(count==selectedIds.size) {
                        "Attendance was not saved. Check that selected students are active and within the teacher's assigned class."
                    }
                    photoFaces = emptyList()
                    photoBitmap?.recycle()
                    photoBitmap = null
                    photoAssignments.clear()
                    reviewedAssignments = false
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
        if (!hasPermission) {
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
                    Text("Live camera count", style = MaterialTheme.typography.titleMedium)
                    Text("Currently detected faces: $faceCount")
                    Text("Recognized in latest analyzed frame: $recognizedCount")
                    Text("Unique students recognized this session: ${sessionRecognizedStudentIds.size}")
                    Text("Unrecognized / uncertain in latest analyzed frame: $unrecognizedCount")
                    Text("Total active students in this class/roster: ${students.size}")
                    Text("Unique recognized count is accumulated across analyzed captures in this screen session. Unrecognized count is for the latest analyzed frame; preview detection alone does not identify people.",fontSize=12.sp,color=Color.Gray)
                    Text("Capture a frame to run offline YuNet + SFace identity matching. Attendance is only saved after review and confirmation.")
                }
            }
            Button(
                onClick = {
                    val view = previewView
                    val frame = runCatching { view?.bitmap?.copy(Bitmap.Config.ARGB_8888,false) }.getOrNull()
                    if(frame==null) {
                        cameraError = "Camera frame is not ready. Keep the camera preview open and try again."
                    } else {
                        photoRequestId++
                        val requestId=photoRequestId
                        photoBusy=true
                        photoFaces=emptyList()
                        photoBitmap?.recycle()
                        photoBitmap=null
                        photoAssignments.clear()
                        recognizedCount=0
                        unrecognizedCount=0
                        reviewedAssignments=false
                        recognitionStatus=""
                        cameraError=""
                        photoStatus="Capturing live camera frame and analyzing faces…"
                        scope.launch {
                            val detector=FaceDetection.getClient(
                                FaceDetectorOptions.Builder()
                                    .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                                    .build()
                            )
                            try {
                                val faces=detector.process(InputImage.fromBitmap(frame,0)).await()
                                if(requestId!=photoRequestId) {
                                    frame.recycle()
                                    return@launch
                                }
                                photoBitmap=frame
                                val rects=faces.map { Rect(it.boundingBox) }
                                    .sortedWith(compareBy<Rect> { it.top }.thenBy { it.left })
                                photoFaces=rects
                                if(rects.isEmpty()) {
                                    photoStatus="No face detected in the captured camera frame. Move closer, face the camera and improve lighting."
                                    recognitionStatus="Identity matching was not run because no face was detected."
                                } else {
                                    val prefs=context.getSharedPreferences("school_sync_metadata_${db.branchId}",android.content.Context.MODE_PRIVATE)
                                    val policyAt=prefs.getLong("biometric_policy_last_success_epoch_ms",0L)
                                    val fresh=role!="Teacher" || (
                                        policyAt>0L && System.currentTimeMillis()-policyAt<=30L*60L*1000L &&
                                        prefs.getBoolean("biometric_policy_enabled",false) &&
                                        context.getSharedPreferences("school_biometric_settings_${db.branchId}",android.content.Context.MODE_PRIVATE)
                                            .getBoolean("face_recognition_enabled",false)
                                    )
                                    check(fresh) { "Teacher identity matching is paused because School Admin's biometric permission is missing, disabled or expired. Sync this phone's school policy first." }
                                    val templates=withContext(Dispatchers.IO) {
                                        enrollmentStudents.mapNotNull { student ->
                                            db.loadFaceEmbedding(student.id)?.let { FaceTemplate(student.id,it,true) }
                                        }
                                    }
                                    if(templates.isEmpty()) {
                                        photoStatus="Faces detected, but no locally enrolled face templates are available on this phone."
                                        recognitionStatus="Enrollment required: use Settings > Face Enroll to create encrypted student templates on this phone."
                                    } else {
                                        val model=OpenCvYuNetSFaceEmbeddingModel(context)
                                        val matcher=FaceEmbeddingMatcher()
                                        val results=rects.mapIndexed { index, rect ->
                                            val px=(rect.width()*0.20f).toInt().coerceAtLeast(8)
                                            val py=(rect.height()*0.25f).toInt().coerceAtLeast(8)
                                            val cropRect=Rect(rect.left-px,rect.top-py,rect.right+px,rect.bottom+py)
                                            if(!cropRect.intersect(0,0,frame.width,frame.height) || cropRect.width()<40 || cropRect.height()<40) {
                                                index to FaceMatchResult(null,0f,MatchStatus.INVALID_EMBEDDING)
                                            } else {
                                                val crop=Bitmap.createBitmap(frame,cropRect.left,cropRect.top,cropRect.width(),cropRect.height())
                                                val embedding=try { model.createEmbedding(crop) } finally { crop.recycle() }
                                                val match=if(embedding==null) FaceMatchResult(null,0f,MatchStatus.INVALID_EMBEDDING)
                                                    else try { matcher.match(embedding,templates) } finally { embedding.fill(0f) }
                                                index to match
                                            }
                                        }
                                        val matchedIds=results.mapNotNull { (_,m) -> if(m.status==MatchStatus.MATCHED) m.studentId else null }
                                        val uniqueIds=matchedIds.groupingBy { it }.eachCount().filterValues { it==1 }.keys
                                        results.forEach { (index,m) ->
                                            if(m.status==MatchStatus.MATCHED && m.studentId!=null && m.studentId in uniqueIds) photoAssignments[index]=m.studentId!!
                                        }
                                        templates.forEach { it.embedding.fill(0f) }
                                        val recognised=photoAssignments.size
                                        if (recognised > 0) db.recordRecognizedSchoolEntries(photoAssignments.values.toList(), "LIVE_CAMERA")
                                        photoAssignments.values.forEach { sessionRecognizedStudentIds[it] = true }
                                        val unresolved=rects.size-recognised
                                        var uploadedSnapshots=0
                                        runCatching { flushPendingUnrecognizedFaceSnapshots(context,db.branchId) }
                                        rects.indices.filterNot { photoAssignments.containsKey(it) }.forEach { unknownIndex ->
                                            val unknownRect=rects[unknownIndex]
                                            val padX=(unknownRect.width()*0.20f).toInt().coerceAtLeast(8)
                                            val padY=(unknownRect.height()*0.25f).toInt().coerceAtLeast(8)
                                            val unknownCropRect=Rect(unknownRect.left-padX,unknownRect.top-padY,unknownRect.right+padX,unknownRect.bottom+padY)
                                            if(unknownCropRect.intersect(0,0,frame.width,frame.height) && unknownCropRect.width()>=40 && unknownCropRect.height()>=40) {
                                                val unknownCrop=Bitmap.createBitmap(frame,unknownCropRect.left,unknownCropRect.top,unknownCropRect.width(),unknownCropRect.height())
                                                try {
                                                    if(uploadUnrecognizedFaceSnapshot(unknownCrop,db.branchId)) uploadedSnapshots++
                                                } catch(_:Exception) {
                                                    runCatching { queueUnrecognizedFaceSnapshot(context,unknownCrop,db.branchId) }
                                                } finally { unknownCrop.recycle() }
                                            }
                                        }
                                        val autoMarked=if(recognised>0) withContext(Dispatchers.IO) {
                                            db.markGroupPhotoAttendance(photoAssignments.values.toList(),role,if(role=="Teacher") teacherId else null)
                                        } else 0
                                        if(autoMarked>0) {
                                            requestSchoolCloudSync(context)
                                            onAttendanceMarked()
                                        }
                                        photoAssignments.clear()
                                        reviewedAssignments=false
                                        photoStatus="Camera analysis completed. $autoMarked recognized student(s) automatically marked Present."
                                        recognitionStatus="Automatic attendance: $autoMarked student(s) marked Present. $unresolved unknown/ambiguous face(s) were not marked; $uploadedSnapshots temporary face snapshot(s) sent to Admin review. Admin can verify and correct after the absentee cutoff."
                                    }
                                }
                            } catch(error:Exception) {
                                if(requestId==photoRequestId) {
                                    photoStatus="Live camera recognition failed: ${error.localizedMessage ?: error.javaClass.simpleName}"
                                    recognitionStatus="No attendance was marked. Correct the issue and try again."
                                    photoFaces=emptyList()
                                    photoAssignments.clear()
                                } else frame.recycle()
                            } finally {
                                detector.close()
                                if(requestId==photoRequestId) photoBusy=false
                            }
                        }
                    }
                },
                enabled=!photoBusy && !marking && hasPermission,
                modifier=Modifier.fillMaxWidth()
            ) { Text(if(photoBusy) "Analyzing camera frame…" else "Capture & Recognize Face") }
        }
        if (cameraError.isNotBlank()) Text(cameraError, color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(4.dp))
    }

    DisposableEffect(faceEnabled, hasPermission, previewView, lifecycleOwner, useFrontCamera) {
        var executor: ExecutorService? = null
        var detector: FaceDetector? = null
        var provider: ProcessCameraProvider? = null
        var disposed = false
        if (faceEnabled && hasPermission && previewView != null) {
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
                    cameraProvider.bindToLifecycle(lifecycleOwner, if(useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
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
        if (role == "Admin") {
            AdminUnrecognizedFacesReview(db, refreshKey, onAttendanceMarked)
        }

}
