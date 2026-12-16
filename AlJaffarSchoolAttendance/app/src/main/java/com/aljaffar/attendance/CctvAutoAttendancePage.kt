package com.aljaffar.attendance

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.graphics.Rect
import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray

private data class CctvAttendanceCamera(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val path: String
)

private fun readCctvAttendanceCameras(raw: String?): List<CctvAttendanceCamera> = runCatching {
    val array = JSONArray(raw ?: "[]")
    (0 until array.length()).mapNotNull { index ->
        val item = array.getJSONObject(index)
        if (item.optString("protocol") != "RTSP") null else CctvAttendanceCamera(
            item.getString("id"), item.getString("name"), item.getString("host"),
            item.getInt("port"), item.optString("path")
        )
    }
}.getOrDefault(emptyList())

/**
 * Foreground, on-device CCTV attendance monitor.
 * The screen must remain open and the Android device must stay awake/on the camera LAN.
 * A dedicated always-on NVR/edge computer is required for unattended 24/7 operation.
 */
@Composable
fun CctvAutoAttendancePage(
    db: SchoolDb,
    refreshKey: Int,
    onAttendanceMarked: () -> Unit
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val cameras = remember { readCctvAttendanceCameras(context.getSharedPreferences("camera_setup", android.content.Context.MODE_PRIVATE).getString("cameras", null)) }
    val students = remember(refreshKey, db.branchId) { db.students() }
    var selectedCameraId by remember { mutableStateOf(cameras.firstOrNull()?.id.orEmpty()) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var textureView by remember { mutableStateOf<TextureView?>(null) }
    var monitoring by remember { mutableStateOf(false) }
    var processing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Select a saved RTSP camera, enter its view-only credentials, then start monitoring.") }
    var lastRecognized by remember { mutableStateOf("None yet") }
    var recognizedToday by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var recognizedCount by remember { mutableIntStateOf(0) }
    var unknownCount by remember { mutableIntStateOf(0) }
    val faceEnabled = remember(refreshKey, db.branchId) {
        context.getSharedPreferences("school_biometric_settings", android.content.Context.MODE_PRIVATE)
            .getBoolean("face_recognition_enabled", true) &&
        context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE)
            .getBoolean("face_recognition_enabled", true)
    }

    DisposableEffect(monitoring) {
        hostView.keepScreenOn = monitoring
        onDispose { hostView.keepScreenOn = false }
    }

    DisposableEffect(player) {
        val active = player
        onDispose { active?.release() }
    }

    fun startStream() {
        val camera = cameras.firstOrNull { it.id == selectedCameraId }
        if (camera == null) {
            status = "No saved RTSP camera found. Open Settings > Camera Configuration and add an RTSP camera first."
            return
        }
        if (username.isBlank() != password.isBlank()) {
            status = "Enter both camera username and password, or leave both empty if the camera has no login."
            return
        }
        val rawPath = camera.path.substringBefore('?').trim().trim('/')
        val rawQuery = camera.path.substringAfter('?', "")
        val validPath = rawPath.isEmpty() || rawPath.split('/').all { it.matches(Regex("[A-Za-z0-9._~-]{1,120}")) }
        val validQuery = rawQuery.isEmpty() || Regex("[A-Za-z0-9._~!\\$&'()*+,;=:@%/?-]{1,512}").matches(rawQuery)
        if (!validPath || !validQuery) {
            status = "Saved RTSP path contains unsupported characters. Correct it in Camera Configuration."
            return
        }
        try {
            val encodedPath = rawPath.split('/').filter { it.isNotEmpty() }.joinToString("/") { Uri.encode(it) }
            val auth = if (username.isBlank()) "" else "${Uri.encode(username)}:${Uri.encode(password)}@"
            val uri = Uri.Builder().scheme("rtsp")
                .encodedAuthority("$auth${camera.host}:${camera.port}")
                .encodedPath(if (encodedPath.isBlank()) "/" else "/$encodedPath")
                .apply { if (rawQuery.isNotBlank()) encodedQuery(rawQuery) }
                .build()
            val next = ExoPlayer.Builder(context).build()
            next.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_BUFFERING -> status = "Connecting to ${camera.name}…"
                        Player.STATE_READY -> {
                            // Begin recognition automatically as soon as the RTSP stream is ready.
                            monitoring = true
                            status = "CCTV connected. Automatic face recognition is starting."
                        }
                        Player.STATE_ENDED -> {
                            monitoring = false
                            status = "CCTV stream ended."
                        }
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    status = "RTSP connection failed. Verify stream path, username/password, camera RTSP setting and same LAN."
                    monitoring = false
                }
            })
            next.setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true)
                .createMediaSource(MediaItem.fromUri(uri)))
            next.prepare()
            next.playWhenReady = true
            player = next
            status = "Connecting to ${camera.name}…"
        } catch (error: Exception) {
            status = "Could not start RTSP: ${error.localizedMessage ?: error.javaClass.simpleName}"
        }
    }

    LaunchedEffect(player, monitoring, textureView, refreshKey) {
        if (player == null || !monitoring || textureView == null) return@LaunchedEffect
        if (!faceEnabled) {
            monitoring = false
            status = "Face recognition is disabled by School Admin."
            return@LaunchedEffect
        }
        status = "Loading this phone's encrypted student face templates…"
        val templates = withContext(Dispatchers.IO) {
            val consentedIds = db.consentedFaceStudentIds()
            students.mapNotNull { student ->
                if (student.id !in consentedIds) null
                else db.loadFaceEmbedding(student.id)?.let { FaceTemplate(student.id, it, true) }
            }
        }
        if (templates.isEmpty()) {
            status = "No guardian-consented face templates are enrolled on this phone. Open Settings > Face Enroll, record each signed guardian consent, then build templates from consented student profile photos."
            monitoring = false
            return@LaunchedEffect
        }
        val texture = textureView
        if (texture == null) {
            templates.forEach { it.embedding.fill(0f) }
            status = "Video texture is not ready. Stop and reconnect the RTSP stream."
            monitoring = false
            return@LaunchedEffect
        }
        val detector: FaceDetector = FaceDetection.getClient(
            FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE).build()
        )
        val model = OpenCvYuNetSFaceEmbeddingModel(context)
        val matcher = FaceEmbeddingMatcher()
        val consecutiveMatchHits = mutableMapOf<Long, Int>()
        status = "Monitoring CCTV. One frame is checked about every 2 seconds; confident unique matches are marked Present automatically."
        try {
            while (monitoring && player != null) {
                if (player?.playbackState != Player.STATE_READY) {
                    delay(1000)
                    continue
                }
                delay(2000)
                if (processing || !texture.isAvailable) continue
                processing = true
                var frame: Bitmap? = null
                try {
                    frame = withContext(Dispatchers.Main) { texture.bitmap?.copy(Bitmap.Config.ARGB_8888, false) }
                    if (frame == null) {
                        status = "CCTV frame is not available yet; waiting for the next video frame."
                        continue
                    }
                    val faces = detector.process(InputImage.fromBitmap(frame, 0)).await()
                    val rectangles = faces.map { Rect(it.boundingBox) }
                    val matched = linkedSetOf<Long>()
                    var invalidCrops = 0
                    var ambiguousFaces = 0
                    var unknownFaces = 0
                    for (faceRect in rectangles) {
                        val px = (faceRect.width() * 0.20f).toInt().coerceAtLeast(8)
                        val py = (faceRect.height() * 0.25f).toInt().coerceAtLeast(8)
                        val cropRect = Rect(faceRect.left - px, faceRect.top - py, faceRect.right + px, faceRect.bottom + py)
                        if (!cropRect.intersect(0, 0, frame.width, frame.height) || cropRect.width() < 40 || cropRect.height() < 40) continue
                        val crop = Bitmap.createBitmap(frame, cropRect.left, cropRect.top, cropRect.width(), cropRect.height())
                        val embedding = try { model.createEmbedding(crop) } finally { crop.recycle() }
                        if (embedding != null) {
                            try {
                                val result = matcher.match(embedding, templates)
                                when (result.status) {
                                    MatchStatus.MATCHED -> result.studentId?.let { matched.add(it) }
                                    MatchStatus.AMBIGUOUS -> ambiguousFaces++
                                    MatchStatus.UNKNOWN -> unknownFaces++
                                    MatchStatus.INVALID_EMBEDDING, MatchStatus.NO_CONSENT -> invalidCrops++
                                }
                            } finally { embedding.fill(0f) }
                        } else {
                            invalidCrops++
                        }
                    }
                    // Require the same identity in two consecutive sampled frames before writing attendance.
                    consecutiveMatchHits.keys.toList().filterNot { it in matched }.forEach { consecutiveMatchHits.remove(it) }
                    matched.forEach { id -> consecutiveMatchHits[id] = (consecutiveMatchHits[id] ?: 0) + 1 }
                    val confirmedIds = matched.filter { (consecutiveMatchHits[it] ?: 0) >= 2 }
                    val uniqueNewIds = confirmedIds.filterNot { it in recognizedToday }
                    unknownCount = (rectangles.size - matched.size).coerceAtLeast(0)
                    if (uniqueNewIds.isNotEmpty()) {
                        val saved = withContext(Dispatchers.IO) {
                            db.markGroupPhotoAttendance(uniqueNewIds, "Admin", null)
                        }
                        recognizedToday = recognizedToday + uniqueNewIds
                        recognizedCount = recognizedToday.size
                        lastRecognized = students.filter { it.id in uniqueNewIds }.joinToString(", ") { it.name }.ifBlank { "Recognized student" }
                        if (saved > 0) {
                            db.recordRecognizedSchoolEntries(uniqueNewIds, "CCTV_RTSP")
                            requestSchoolCloudSync(context)
                            onAttendanceMarked()
                        }
                        status = "CCTV active: $saved new attendance record(s) saved. Uncertain faces are skipped."
                    } else {
                        if (rectangles.isNotEmpty()) {
                            status = "CCTV active: ${rectangles.size} face(s) detected; ${matched.size} possible identity match(es), ${ambiguousFaces} ambiguous, ${unknownFaces} unknown, ${invalidCrops} crop/model issue(s). Two consecutive frames are required. ${if (invalidCrops > 0) model.lastDiagnostic else "No new confident identity match."}"
                        }
                    }
                } catch (error: Exception) {
                    status = "Frame analysis issue: ${error.localizedMessage ?: error.javaClass.simpleName}"
                } finally {
                    frame?.recycle()
                    processing = false
                }
            }
        } finally {
            detector.close()
            templates.forEach { it.embedding.fill(0f) }
        }
        if (monitoring && player == null) {
            monitoring = false
            status = "CCTV disconnected; automatic monitoring stopped."
        }
    }

    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("CCTV Automatic Attendance", style = MaterialTheme.typography.titleLarge)
        Text("The phone reads the saved RTSP video stream and performs face detection and identity matching locally. No cloud face-recognition API is used.")
        if (!faceEnabled) Text("School Admin has disabled face recognition.", color = MaterialTheme.colorScheme.error)
        if (cameras.isEmpty()) {
            Text("No RTSP camera is saved. Add your gate camera in Settings > Camera Configuration first.")
        } else {
            cameras.forEach { camera ->
                OutlinedButton(onClick = { selectedCameraId = camera.id }, modifier = Modifier.fillMaxWidth(), enabled = player == null) {
                    Text(if (selectedCameraId == camera.id) "Selected: ${camera.name}" else "Use ${camera.name} (${camera.host})")
                }
            }
            OutlinedTextField(username, { username = it }, label = { Text("CCTV username (view-only)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(password, { password = it }, label = { Text("CCTV password") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { startStream() }, enabled = player == null, modifier = Modifier.weight(1f)) { Text("Connect CCTV") }
                OutlinedButton(onClick = { monitoring = false; player = null; textureView = null; status = "CCTV disconnected."; password = "" }, enabled = player != null, modifier = Modifier.weight(1f)) { Text("Disconnect") }
            }
            if (player != null) {
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(230.dp),
                    factory = { viewContext ->
                        TextureView(viewContext).apply {
                            textureView = this
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                                    player?.setVideoTextureView(this@apply)
                                }
                                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
                                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                                    player?.clearVideoTextureView(this@apply)
                                    return true
                                }
                            }
                            if (isAvailable) player?.setVideoTextureView(this)
                        }
                    },
                    update = { view ->
                        textureView = view
                        if (view.isAvailable) player?.setVideoTextureView(view)
                    }
                )
                Button(
                    onClick = { monitoring = true },
                    enabled = !monitoring && faceEnabled && player?.playbackState == Player.STATE_READY,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (monitoring) "Automatic Monitoring Running" else "Start Automatic Attendance") }
                OutlinedButton(
                    onClick = { monitoring = false; status = "Automatic monitoring paused. CCTV preview remains connected." },
                    enabled = monitoring,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Pause Recognition") }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(status)
                Text("Unique students recognized this session: $recognizedCount")
                Text("Last recognized: $lastRecognized")
                Text("Faces in latest frame with no new match: $unknownCount")
            }
        }
        Text("Important: this first version works only while this page stays open, the phone remains awake and connected to the same LAN as the camera. It is not a background 24/7 service. Use a dedicated powered device at the gate; keep the camera angle, lighting and face size suitable for recognition.")
        Text("Privacy: use a view-only camera account, do not expose RTSP to the public internet, and place cameras only in authorized school entry areas. Unknown or uncertain faces are never automatically marked.")
    }
}
