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
                Text("Recognition is currently DISABLED", color = Color(0xFFB45309), fontWeight = FontWeight.Bold)
                Text("Selected model: OpenCV Zoo YuNet + SFace")
                Text("YuNet detector: ${FaceRecognitionModelStatus.DETECTOR_MODEL_FILE} (MIT)")
                Text("SFace recognizer: ${FaceRecognitionModelStatus.RECOGNIZER_MODEL_FILE} (Apache-2.0)")
                Text("SFace embedding: ${FaceRecognitionModelStatus.RECOGNIZER_EMBEDDING_DIMENSION} dimensions")
                Text("Model assets bundled: ${if (FaceRecognitionModelStatus.MODEL_ASSETS_BUNDLED) "Yes" else "No"}")
                Text("Model status: Selected; Android integration and validation pending")
                Text("No student identity is inferred and no attendance is marked by face matching.")
            }
        }
        Text("Integration checklist", fontWeight = FontWeight.Bold)
        listOf(
            "Bundle the exact ONNX files and preserve each model's own licence and notices",
            "Add a verified Android-compatible OpenCV DNN runtime",
            "Implement YuNet five-landmark alignment and SFace embedding extraction",
            "Verify model checksums, input preprocessing and 128-value output",
            "Validate speed, memory and battery on the school's target Android phones",
            "Measure false matches on an appropriately consented, representative validation set",
            "Review presentation-attack / spoof resistance; face matching alone is not liveness",
            "Require a teacher confirmation step before any attendance write"
        ).forEach { item ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = Color(0xFF64748B))
                Text(item, modifier = Modifier.weight(1f), fontSize = 13.sp)
            }
        }
        HorizontalDivider()
        Text("Child biometric privacy", fontWeight = FontWeight.Bold)
        Text("Guardian consent and withdrawal remain mandatory. No enrollment or recognition is allowed without recorded guardian consent. Admin permission does not replace guardian consent.")
        Text("Current safe operation", fontWeight = FontWeight.Bold)
        Text("Face detection and photo quality screening remain available. Identity recognition, automatic face enrollment and face-based attendance remain off until the real model files and runtime are integrated and validated. Manual attendance continues to work.")
    }
}
