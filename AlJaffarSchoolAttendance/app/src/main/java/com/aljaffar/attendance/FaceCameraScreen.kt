package com.aljaffar.attendance

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Live camera and still-image face DETECTION. Identity recognition is not enabled yet. */
@Composable
fun FaceCameraScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var faceCount by remember { mutableIntStateOf(0) }
    var photoFaceCount by remember { mutableIntStateOf(0) }
    var photoStatus by remember { mutableStateOf("No photo selected.") }
    var cameraError by remember { mutableStateOf("") }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
        if (!it) cameraError = "Camera permission is required to start the live preview."
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            photoStatus = "Analyzing selected image..."
            try {
                val image = InputImage.fromFilePath(context, uri)
                val detector = FaceDetection.getClient(
                    FaceDetectorOptions.Builder()
                        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                        .build()
                )
                detector.process(image)
                    .addOnSuccessListener { faces ->
                        photoFaceCount = faces.size
                        photoStatus = "Photo analysis complete. Faces detected: ${faces.size}. Identity matching is not active."
                        detector.close()
                    }
                    .addOnFailureListener { error ->
                        photoStatus = error.localizedMessage ?: "Could not analyze this photo."
                        detector.close()
                    }
            } catch (error: Exception) {
                photoStatus = error.localizedMessage ?: "Could not open selected photo."
            }
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Student Face Scan", style = MaterialTheme.typography.titleLarge)
        Text("Live video and photo face detection. This screen does not identify students or mark attendance.")
        Button(onClick = { photoPicker.launch("image/*") }, modifier = Modifier.fillMaxWidth()) {
            Text("Select Single / Group Photo")
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text(photoStatus)
                Text("Faces detected in selected photo: $photoFaceCount")
            }
        }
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
                    Text("Student identity matching and attendance are not enabled.")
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
