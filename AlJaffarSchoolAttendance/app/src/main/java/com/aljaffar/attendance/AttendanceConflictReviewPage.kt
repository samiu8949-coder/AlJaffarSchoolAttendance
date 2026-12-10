package com.aljaffar.attendance

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

@Composable
fun AttendanceConflictReviewPage(db: SchoolDb, role: String, teacherId: Long) {
    var refresh by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    var cloudStatus by remember { mutableStateOf("Checking shared cloud queue…") }
    var cloudConflicts by remember { mutableStateOf<List<CloudAttendanceConflict>>(emptyList()) }
    val allowedGrade = if (role == "Teacher") db.teacherAssignedGrade(teacherId) else null
    val conflicts = remember(refresh, role, teacherId) {
        if (role == "Teacher" && allowedGrade.isNullOrBlank()) emptyList()
        else db.pendingAttendanceConflicts(allowedGrade)
    }
    val canReview = role == "Admin" || (role == "Teacher" && db.permission(teacherId, "attendance"))
    val scope = rememberCoroutineScope()

    LaunchedEffect(refresh, role, teacherId) {
        cloudConflicts = emptyList()
        if (!canReview) {
            cloudStatus = "Your account does not have attendance conflict review permission."
        } else {
            try {
                val user = FirebaseAuth.getInstance().currentUser
                if (user == null) {
                    cloudStatus = "Cloud queue is unavailable in local/offline login."
                } else {
                    cloudConflicts = CloudSchoolRepository().fetchOpenAttendanceConflicts(
                        user.getIdToken(true).await().claims["schoolId"] as? String ?: ""
                    )
                    cloudStatus = "Shared cloud queue refreshed."
                }
            } catch (error: Exception) {
                cloudStatus = "Shared cloud queue unavailable: ${error.localizedMessage ?: "check connection and Firebase rules"}"
            }
        }
    }

    // A conflict detected on this device appears in both places after upload.
    // Hide its cloud duplicate here; keep cloud-only items visible for other devices.
    val remoteOnly = cloudConflicts.filter { remote ->
        conflicts.none { local ->
            local.registrationNumber.equals(remote.registrationNumber, ignoreCase = true) &&
                local.day == remote.day &&
                setOf(
                    local.localStatus to local.localMarkedAt,
                    local.cloudStatus to local.cloudMarkedAt
                ) == setOf(
                    remote.versionOneStatus to remote.versionOneMarkedAt,
                    remote.versionTwoStatus to remote.versionTwoMarkedAt
                )
        }
    }

    Column(
        Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Attendance Conflict Review", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text(
            if (role == "Admin") "Review conflicts detected on this device and conflicts shared by other school devices."
            else "Only conflicts for your assigned class are shown. You can review them because you have attendance permission.",
            fontSize = 13.sp,
            color = Color.Gray
        )
        if (message.isNotBlank()) Text(message, color = Color(0xFF0754C8))
        Text("This device: ${conflicts.size} pending", fontWeight = FontWeight.SemiBold)
        Text("Shared cloud queue: ${cloudConflicts.size} pending • ${remoteOnly.size} from other devices", fontSize = 13.sp)
        Text(cloudStatus, fontSize = 12.sp, color = Color.Gray)

        if (conflicts.isEmpty() && remoteOnly.isEmpty()) {
            Text("No attendance conflicts need review.")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (conflicts.isNotEmpty()) {
                    item { Text("Conflicts on this device", fontWeight = FontWeight.Bold) }
                    items(conflicts, key = { "local-${it.id}" }) { conflict ->
                        Card {
                            Column(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(conflict.studentName, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                Text("Registration: ${conflict.registrationNumber} • Class: ${conflict.grade}")
                                Text("Date: ${conflict.day}")
                                Text("This device: ${conflict.localStatus} (${conflict.localMarkedAt})")
                                Text("Cloud version: ${conflict.cloudStatus} (${conflict.cloudMarkedAt})")
                                if (conflict.cloudUpdatedBy.isNotBlank()) {
                                    Text("Cloud updated by: ${conflict.cloudUpdatedBy}", fontSize = 11.sp, color = Color.Gray)
                                }
                                Text(
                                    "Keeping local queues it for cloud upload; accepting cloud updates this device and records an audit entry.",
                                    fontSize = 12.sp
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                val ok = canReview && db.resolveAttendanceConflict(
                                                    conflict.id, true, role, if (role == "Teacher") teacherId else null
                                                )
                                                if (ok) {
                                                    val shared = cloudConflicts.firstOrNull {
                                                        it.registrationNumber.equals(conflict.registrationNumber, true) &&
                                                            it.day == conflict.day &&
                                                            setOf(
                                                                it.versionOneStatus to it.versionOneMarkedAt,
                                                                it.versionTwoStatus to it.versionTwoMarkedAt
                                                            ) == setOf(
                                                                conflict.localStatus to conflict.localMarkedAt,
                                                                conflict.cloudStatus to conflict.cloudMarkedAt
                                                            )
                                                    }
                                                    val sharedResolved = if (shared != null) runCatching {
                                                        val chooseOne = shared.versionOneStatus == conflict.localStatus &&
                                                            shared.versionOneMarkedAt == conflict.localMarkedAt
                                                        val schoolId = FirebaseAuth.getInstance().currentUser
                                                            ?.getIdToken(true)?.await()?.claims?.get("schoolId") as? String ?: ""
                                                        CloudSchoolRepository().resolveCloudAttendanceConflict(schoolId, shared.id, chooseOne)
                                                        true
                                                    }.getOrDefault(false) else false
                                                    message = if (shared == null) {
                                                        "Kept ${conflict.localStatus}; local version queued. Shared queue will be updated after sync."
                                                    } else if (sharedResolved) {
                                                        "Kept ${conflict.localStatus}; local version queued and shared conflict resolved."
                                                    } else {
                                                        "Local version saved and queued, but shared conflict is still pending. Refresh and retry cloud resolution."
                                                    }
                                                } else {
                                                    message = "Could not resolve this conflict. It may have changed or a newer local edit is pending."
                                                }
                                                refresh++
                                            }
                                        },
                                        enabled = canReview,
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Keep local") }
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                val ok = canReview && db.resolveAttendanceConflict(
                                                    conflict.id, false, role, if (role == "Teacher") teacherId else null
                                                )
                                                if (ok) {
                                                    val shared = cloudConflicts.firstOrNull {
                                                        it.registrationNumber.equals(conflict.registrationNumber, true) &&
                                                            it.day == conflict.day &&
                                                            setOf(
                                                                it.versionOneStatus to it.versionOneMarkedAt,
                                                                it.versionTwoStatus to it.versionTwoMarkedAt
                                                            ) == setOf(
                                                                conflict.localStatus to conflict.localMarkedAt,
                                                                conflict.cloudStatus to conflict.cloudMarkedAt
                                                            )
                                                    }
                                                    val sharedResolved = if (shared != null) runCatching {
                                                        val chooseOne = shared.versionOneStatus == conflict.cloudStatus &&
                                                            shared.versionOneMarkedAt == conflict.cloudMarkedAt
                                                        val schoolId = FirebaseAuth.getInstance().currentUser
                                                            ?.getIdToken(true)?.await()?.claims?.get("schoolId") as? String ?: ""
                                                        CloudSchoolRepository().resolveCloudAttendanceConflict(schoolId, shared.id, chooseOne)
                                                        true
                                                    }.getOrDefault(false) else false
                                                    message = if (shared == null) {
                                                        "Accepted cloud ${conflict.cloudStatus}; local audit saved. Shared queue will update after sync."
                                                    } else if (sharedResolved) {
                                                        "Accepted cloud ${conflict.cloudStatus}; local audit saved and shared conflict resolved."
                                                    } else {
                                                        "Local decision saved, but shared conflict is still pending. Refresh and retry cloud resolution."
                                                    }
                                                } else {
                                                    message = "Could not resolve this conflict. It may have changed or a newer local edit is pending."
                                                }
                                                refresh++
                                            }
                                        },
                                        enabled = canReview,
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Accept cloud") }
                                }
                            }
                        }
                    }
                }
                if (remoteOnly.isNotEmpty()) {
                    item { Text("Conflicts shared by other devices", fontWeight = FontWeight.Bold) }
                    items(remoteOnly, key = { "cloud-${it.id}" }) { conflict ->
                        Card {
                            Column(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(conflict.studentName, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                Text("Registration: ${conflict.registrationNumber} • Class: ${conflict.grade}")
                                Text("Date: ${conflict.day}")
                                Text("Version 1: ${conflict.versionOneStatus} (${conflict.versionOneMarkedAt})")
                                Text("Version 2: ${conflict.versionTwoStatus} (${conflict.versionTwoMarkedAt})")
                                Text("Detected: ${conflict.detectedAt}", fontSize = 11.sp, color = Color.Gray)
                                Text(
                                    "Choose the authoritative version. The choice is saved to the shared queue, applied locally, audited and queued for attendance sync.",
                                    fontSize = 12.sp
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        enabled = canReview,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            scope.launch {
                                                try {
                                                    val localApplied = db.applyCentralAttendanceConflict(
                                                        conflict, true, role, if (role == "Teacher") teacherId else null
                                                    )
                                                    if (!localApplied) {
                                                        message = "Version 1 was not applied: student is missing, outside your class, or has a newer local edit."
                                                    } else {
                                                        val cloudResolved = runCatching {
                                                            val schoolId = FirebaseAuth.getInstance().currentUser
                                                                ?.getIdToken(true)?.await()?.claims?.get("schoolId") as? String ?: ""
                                                            CloudSchoolRepository().resolveCloudAttendanceConflict(schoolId, conflict.id, true)
                                                            true
                                                        }.getOrDefault(false)
                                                        message = if (cloudResolved) {
                                                            "Version 1 accepted. Local audit saved and attendance queued for cloud sync."
                                                        } else {
                                                            "Version 1 applied locally and queued, but the shared item is still pending. Refresh and retry cloud resolution."
                                                        }
                                                    }
                                                } catch (error: Exception) {
                                                    message = "Could not complete cloud conflict decision: ${error.localizedMessage ?: "connection or permission error"}"
                                                }
                                                refresh++
                                            }
                                        }
                                    ) { Text("Use version 1") }
                                    Button(
                                        enabled = canReview,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            scope.launch {
                                                try {
                                                    val localApplied = db.applyCentralAttendanceConflict(
                                                        conflict, false, role, if (role == "Teacher") teacherId else null
                                                    )
                                                    if (!localApplied) {
                                                        message = "Version 2 was not applied: student is missing, outside your class, or has a newer local edit."
                                                    } else {
                                                        val cloudResolved = runCatching {
                                                            val schoolId = FirebaseAuth.getInstance().currentUser
                                                                ?.getIdToken(true)?.await()?.claims?.get("schoolId") as? String ?: ""
                                                            CloudSchoolRepository().resolveCloudAttendanceConflict(schoolId, conflict.id, false)
                                                            true
                                                        }.getOrDefault(false)
                                                        message = if (cloudResolved) {
                                                            "Version 2 accepted. Local audit saved and attendance queued for cloud sync."
                                                        } else {
                                                            "Version 2 applied locally and queued, but the shared item is still pending. Refresh and retry cloud resolution."
                                                        }
                                                    }
                                                } catch (error: Exception) {
                                                    message = "Could not complete cloud conflict decision: ${error.localizedMessage ?: "connection or permission error"}"
                                                }
                                                refresh++
                                            }
                                        }
                                    ) { Text("Use version 2") }
                                }
                            }
                        }
                    }
                }
            }
        }
        OutlinedButton(onClick = { message = ""; refresh++ }, modifier = Modifier.fillMaxWidth()) {
            Text("Refresh conflicts")
        }
    }
}
