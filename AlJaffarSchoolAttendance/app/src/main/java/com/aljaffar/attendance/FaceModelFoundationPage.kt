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
                Text("Face identity recognition is DISABLED", color = Color(0xFFB45309), fontWeight = FontWeight.Bold)
                Text("Selected offline model pair: OpenCV Zoo YuNet + SFace")
                Text("Detector: ${FaceRecognitionModelStatus.DETECTOR_MODEL_FILE} (MIT)")
                Text("Recognizer: ${FaceRecognitionModelStatus.RECOGNIZER_MODEL_FILE} (Apache-2.0)")
                Text("SFace embedding dimension: ${FaceRecognitionModelStatus.RECOGNIZER_EMBEDDING_DIMENSION}")
                Text("Build setup: both model files are downloaded from a pinned upstream revision, SHA-256 verified, and packaged into APK assets.")
                Text("Runtime: OpenCV DNN runs locally; no paid API or runtime internet request is used for inference.")
                Text("Embedding adapter: implemented; model execution has not been build/device verified.")
                Text("Automatic enrollment, identity matching and face attendance are not connected or enabled.")
            }
        }
        Text("Required validation before activation", fontWeight = FontWeight.Bold)
        listOf(
            "Verify model download, checksums, APK asset packaging and OpenCV native initialization",
            "Validate YuNet five-landmark detection and SFace 128-value feature output on target phones",
            "Measure speed, memory, heat and battery usage",
            "Evaluate false matches and false non-matches on a representative, guardian-consented child dataset",
            "Assess spoof / presentation-attack resistance; similarity alone is not liveness",
            "Enforce Admin-only enable/disable and guardian consent at every enrollment and recognition action",
            "Require teacher review and confirmation before attendance is written"
        ).forEach { item ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = Color(0xFF64748B))
                Text(item, modifier = Modifier.weight(1f), fontSize = 13.sp)
            }
        }
        HorizontalDivider()
        Text("Child biometric privacy", fontWeight = FontWeight.Bold)
        Text("Guardian consent and withdrawal remain mandatory. Admin permission does not replace guardian consent. No face enrollment or identity matching is permitted without recorded guardian consent.")
        Text("Current safe operation", fontWeight = FontWeight.Bold)
        Text("Face detection and photo quality screening remain available. The YuNet/SFace embedding adapter is present but is not connected to student enrollment, matching, or attendance. Manual attendance continues to work.")
    }
}
