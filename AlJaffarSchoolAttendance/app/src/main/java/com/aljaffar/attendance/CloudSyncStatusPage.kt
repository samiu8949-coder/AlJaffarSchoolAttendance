package com.aljaffar.attendance

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CloudSyncStatusPage(db: SchoolDb) {
    var refresh by remember { mutableIntStateOf(0) }
    val pending = remember(refresh) { db.pendingSyncCount() }
    val failed = remember(refresh) { db.failedSyncCount() }
    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Offline & Cloud Sync", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Card {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Local attendance: ACTIVE", color = Color(0xFF16834A), fontWeight = FontWeight.Bold)
                Text("Pending sync records: $pending")
                Text("Failed sync records: $failed")
                Text("Cloud sync: NOT ENABLED", color = Color(0xFFB45309), fontWeight = FontWeight.Bold)
            }
        }
        Text("Offline protection", fontWeight = FontWeight.Bold)
        Text("Attendance continues to save in the phone's local SQLite database. Each attendance change is also added to a local sync queue, so it can be considered for later upload when secure cloud access is configured.")
        Text("Cloud security is not ready", fontWeight = FontWeight.Bold)
        Text("Cloud sync remains gated until trusted school-specific roles, schoolId custom claims, and the root role-based Firestore rules are deployed and tested. The background worker leaves the local queue untouched when no Firebase account or valid cloud claims are available.")
        Text("Not included in this queue: student photos, teacher photos, guardian consent records, biometric templates or face images.")
        Text("Next setup required", fontWeight = FontWeight.Bold)
        listOf(
            "Create trusted server-side Admin and Teacher custom claims",
            "Assign each account to the correct schoolId and teacher class permissions",
            "Deploy tenant-isolated Firestore rules and test denied cross-school access",
            "Add retry-safe background sync and conflict-resolution policy",
            "Test offline edits, reconnect, duplicate prevention and restore"
        ).forEach { Text("• $it", fontSize = 13.sp) }
        OutlinedButton(onClick = { refresh++ }, modifier = Modifier.fillMaxWidth()) { Text("Refresh Queue Status") }
    }
}
