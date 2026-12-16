package com.aljaffar.attendance

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun FaceModelFoundationPage() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Face Recognition Model", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Card {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Offline face recognition engine: ENABLED", color = Color(0xFF16834A), fontWeight = FontWeight.Bold)
                Text("Selected offline model pair: OpenCV Zoo YuNet + SFace")
                Text("Detector: ${FaceRecognitionModelStatus.DETECTOR_MODEL_FILE} (MIT)")
                Text("Recognizer: ${FaceRecognitionModelStatus.RECOGNIZER_MODEL_FILE} (Apache-2.0)")
                Text("SFace embedding dimension: ${FaceRecognitionModelStatus.RECOGNIZER_EMBEDDING_DIMENSION}")
                Text("Build setup: pinned model files are checksum-verified and packaged into APK assets.")
                Text("Runtime: OpenCV DNN performs inference on this phone; no paid recognition API or runtime internet request is used.")
                Text("Authorization: School Admin's biometric policy is the app-level gate for enrollment, recognition and device distribution. A recorded guardian-consent entry is required before a student template can be enrolled or matched.")
                Text("Storage: face embeddings are encrypted locally. Cross-device copies use a separate encrypted envelope for each authorized teacher phone.")
            }
        }
        Text("Validation still required before production use", fontWeight = FontWeight.Bold)
        listOf(
            "Verify model initialization and APK assets on each supported phone model",
            "Measure recognition speed, memory, heat and battery usage on target phones",
            "Evaluate false matches and missed matches on a representative school dataset",
            "Assess spoof / presentation-attack resistance; similarity matching alone is not liveness detection",
            "Verify Admin policy changes reach teacher phones and revoke cached templates when disabled",
            "Verify class-scoped teacher access and encrypted per-device key handling",
            "Review uncertain or unknown faces before adding them to the student register"
        ).forEach { item ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = Color(0xFF64748B))
                Text(item, modifier = Modifier.weight(1f), fontSize = 13.sp)
            }
        }
        HorizontalDivider()
        Text("School authorization and privacy", fontWeight = FontWeight.Bold)
        Text("Only the School Admin can enable or disable the school biometric feature in Settings. Teachers do not grant themselves biometric permission. The school remains responsible for its records, notices, applicable permissions and lawful use of student biometric data.")
        Text("Current technical limitation", fontWeight = FontWeight.Bold)
        Text("Recognition runs locally on selected group photos and on connected RTSP CCTV streams. CCTV mode samples video frames automatically and requires the monitoring page to remain open with the phone awake and connected to the camera network. It does not require a person to press Capture for each student. Two consecutive identity matches are required before automatic attendance; unknown and ambiguous faces are skipped. Model accuracy, liveness protection and multi-device behavior still require real-phone validation.")
    }
}
