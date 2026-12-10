package com.aljaffar.attendance

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.google.firebase.auth.FirebaseAuth

@Composable
fun CloudSyncStatusPage(db: SchoolDb) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var authEmail by remember { mutableStateOf("Checking Firebase account…") }
    var claimStatus by remember { mutableStateOf("Checking trusted school permissions…") }
    var claimsReady by remember { mutableStateOf(false) }
    var studentSyncEnabled by remember { mutableStateOf(false) }
    var actionMessage by remember { mutableStateOf("") }
    val pending = remember(refresh) { db.pendingSyncCount() }
    val failed = remember(refresh) { db.failedSyncCount() }
    val conflicts = remember(refresh) { db.pendingAttendanceConflicts() }

    LaunchedEffect(refresh) {
        claimsReady = false
        studentSyncEnabled = false
        val user = FirebaseAuth.getInstance().currentUser
        authEmail = user?.email ?: "No Firebase account signed in"
        if (user == null) {
            claimStatus = "Sign in with the school Firebase Admin account to check cloud permissions."
        } else {
            user.getIdToken(true).addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    val claims = task.result?.claims.orEmpty()
                    val schoolId = claims["schoolId"] as? String
                    val role = claims["role"] as? String
                    val enabled = claims["cloudSyncEnabled"] as? Boolean == true
                    studentSyncEnabled = claims["studentCloudSyncEnabled"] as? Boolean == true && role == "admin"
                    val validSchool = schoolId?.matches(Regex("[A-Za-z0-9_-]{3,64}")) == true
                    claimsReady = enabled && validSchool && (role == "admin" || role == "teacher")
                    claimStatus = if (claimsReady) {
                        "Trusted claims detected: $role • school $schoolId. Student mirror: ${if (studentSyncEnabled) "enabled" else "off"}. Deployment and end-to-end access still need verification."
                    } else {
                        "Required trusted claims are missing or invalid. Ask the Firebase project administrator to provision schoolId, role and cloudSyncEnabled on the server."
                    }
                } else {
                    claimStatus = "Could not verify Firebase claims: ${task.exception?.localizedMessage ?: "unknown error"}"
                }
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Offline & Cloud Sync", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Card {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Local attendance: ACTIVE", color = Color(0xFF16834A), fontWeight = FontWeight.Bold)
                Text("Pending sync records: $pending")
                Text("Failed sync records: $failed")
                Text("Firebase account: $authEmail")
                Text(claimStatus, color = if (claimsReady) Color(0xFF16834A) else Color(0xFFB45309))
                Text(
                    if (claimsReady) "Cloud upload can be requested. This screen does not prove that Firestore rules are deployed or that a live upload succeeds."
                    else "Cloud upload is safely gated until valid trusted claims are available.",
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        if (actionMessage.isNotBlank()) Text(actionMessage, color = Color(0xFF0754C8))
        Card {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Attendance conflicts awaiting review: ${conflicts.size}", fontWeight = FontWeight.Bold)
                Text("If another device has a different attendance status for the same student and date, both versions are kept until Admin chooses one.")
                if (conflicts.isEmpty()) {
                    Text("No pending attendance conflicts.")
                } else {
                    conflicts.forEach { conflict ->
                        HorizontalDivider()
                        Text("${conflict.studentName} • ${conflict.registrationNumber}", fontWeight = FontWeight.SemiBold)
                        Text("Class: ${conflict.grade} • Date: ${conflict.day}")
                        Text("This device: ${conflict.localStatus} (${conflict.localMarkedAt})")
                        Text("Cloud: ${conflict.cloudStatus} (${conflict.cloudMarkedAt})")
                        if (conflict.cloudUpdatedBy.isNotBlank()) Text("Cloud updated by: ${conflict.cloudUpdatedBy}", fontSize = 12.sp, color = Color.Gray)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    if (db.resolveAttendanceConflict(conflict.id, true, "Admin")) {
                                        actionMessage = "Kept this device's ${conflict.localStatus} record. It has been queued for cloud upload."
                                        refresh++
                                    } else {
                                        actionMessage = "This conflict changed or has a pending local edit. Refresh and review the latest record."
                                        refresh++
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("Keep local") }
                            Button(
                                onClick = {
                                    if (db.resolveAttendanceConflict(conflict.id, false, "Admin")) {
                                        actionMessage = "Accepted cloud ${conflict.cloudStatus} record and added an audit entry."
                                        refresh++
                                    } else {
                                        actionMessage = "This conflict changed or has a pending local edit. Refresh and review the latest record."
                                        refresh++
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("Accept cloud") }
                        }
                    }
                }
            }
        }
        Button(
            onClick = {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val request = OneTimeWorkRequestBuilder<CloudAttendanceSyncWorker>()
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(
                    "aljaffar_cloud_attendance_sync_manual",
                    ExistingWorkPolicy.REPLACE,
                    request
                )
                actionMessage = "Cloud sync work queued. Refresh after the worker has run."
            },
            enabled = claimsReady && (pending > 0 || studentSyncEnabled),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Run Cloud Sync Now") }
        OutlinedButton(
            onClick = { actionMessage = ""; refresh++ },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Refresh Account & Queue Status") }

        Text("Offline protection", fontWeight = FontWeight.Bold)
        Text("Attendance continues to save in the phone's local SQLite database. Each attendance change is added to a local outbox. The background worker uploads queued attendance when a signed-in Firebase user has valid trusted claims.")
        Text("Current cloud scope", fontWeight = FontWeight.Bold)
        Text("Attendance documents use the student registration number and date as their cloud key, so separate devices can target the same record when registration numbers match. Registration numbers must be unique and use only letters, digits, underscore or hyphen. If two devices have different statuses for the same student and date, the incoming version is held as a pending conflict instead of silently overwriting the local record. Admin can keep the local version (queued for upload) or accept the cloud version (audited locally).")
        Text("The worker can also mirror changed student name/registration/class records for Admin only when the separate studentCloudSyncEnabled claim is explicitly enabled. Student cloud mirroring is off by default. Firebase-authenticated teachers receive class-scoped live student and current-day attendance updates; their report screens also fetch assigned-class historical attendance for up to 366 days per request. Teacher profile sync remains incomplete. Versioned attendance conflict detection and Admin review are now available locally; Firestore security and multi-device behavior still require emulator/device verification.")
        Text("Privacy boundary", fontWeight = FontWeight.Bold)
        Text("Student photos, teacher photos, guardian consent records, biometric templates and face images are not included in this sync queue.")
        Text("Production setup still required", fontWeight = FontWeight.Bold)
        listOf(
            "Add the real google-services.json locally; do not commit it to GitHub",
            "Provision schoolId, role, cloudSyncEnabled and teacher classIds using a trusted server-side Firebase Admin process",
            "Only after privacy approval, explicitly set studentCloudSyncEnabled for an Admin account if student directory mirroring is required",
            "Deploy and emulator-test the restrictive Firestore and Storage rules",
            "Test admin and teacher access, including cross-school and unassigned-class denial",
            "Verify offline upload, reconnect, retries, duplicate safety and backup/restore on real devices"
        ).forEach { Text("• $it", fontSize = 13.sp) }
    }
}
