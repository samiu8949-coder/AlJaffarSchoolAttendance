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
                Text("Selected model: None")
                Text("Model status: Licence and technical validation required")
                Text("No student identity is inferred and no attendance is marked by face matching.")
            }
        }
        Text("Integration foundation", fontWeight = FontWeight.Bold)
        Text("A model adapter contract has been added. A future approved model must produce a real identity embedding from an aligned face crop. ML Kit face boxes, landmarks and tracking IDs cannot be used as identity embeddings.")
        Text("Model selection checklist", fontWeight = FontWeight.Bold)
        listOf(
            "Written permission for the exact pretrained weights and intended school use",
            "Android-compatible runtime and documented input preprocessing",
            "Verified output dimension and model/version identifier",
            "On-device speed, memory and battery measurements on target phones",
            "Accuracy and false-match testing across lighting, pose and student groups",
            "Liveness / spoofing review and teacher confirmation workflow"
        ).forEach { item ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = Color(0xFF64748B))
                Text(item, modifier = Modifier.weight(1f), fontSize = 13.sp)
            }
        }
        HorizontalDivider()
        Text("Current safe operation", fontWeight = FontWeight.Bold)
        Text("Face detection and photo quality screening remain available. Identity recognition, automatic face enrollment and face-based attendance remain off until a licensed model is integrated and validated. Manual attendance continues to work.")
    }
}
