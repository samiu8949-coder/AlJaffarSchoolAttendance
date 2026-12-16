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
import kotlinx.coroutines.launch

@Composable
fun CloudSyncStatusPage(db: SchoolDb, role: String = "Admin", teacherId: Long = -1L) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val biometricMetadata = remember(db.branchId) { context.getSharedPreferences("school_sync_metadata_${db.branchId}", android.content.Context.MODE_PRIVATE) }
    var adminPolicyEnabled by remember(db.branchId) { mutableStateOf(biometricMetadata.getBoolean("biometric_policy_enabled", false)) }
    var policySaving by remember { mutableStateOf(false) }
    val branchName = remember(db.branchId) { SchoolBranchRegistry.all(context).firstOrNull { it.id == db.branchId }?.name ?: db.branchId }
    val allowedGrade = remember(role, teacherId) { if (role == "Teacher") db.teacherAssignedGrade(teacherId) else null }
    var refresh by remember { mutableIntStateOf(0) }
    var authEmail by remember { mutableStateOf("Checking Firebase account…") }
    var claimStatus by remember { mutableStateOf("Checking trusted school permissions…") }
    var claimsReady by remember { mutableStateOf(false) }
    var biometricAdminAuthorized by remember { mutableStateOf(false) }
    var studentSyncEnabled by remember { mutableStateOf(false) }
    var trustedSchoolId by remember { mutableStateOf("") }
    var cloudStudentCount by remember { mutableIntStateOf(0) }
    var cloudAttendanceCount by remember { mutableIntStateOf(0) }
    var cloudPresentCount by remember { mutableIntStateOf(0) }
    var cloudAbsentCount by remember { mutableIntStateOf(0) }
    var cloudLateCount by remember { mutableIntStateOf(0) }
    var liveSnapshotStatus by remember { mutableStateOf("Waiting for verified branch cloud access.") }
    var actionMessage by remember { mutableStateOf("") }
    val pending = remember(refresh, allowedGrade) { db.pendingSyncCount(allowedGrade) }
    val failed = remember(refresh, allowedGrade) { db.failedSyncCount(allowedGrade) }
    val lastRosterSync = remember(refresh) {
        context.getSharedPreferences("school_sync_metadata_${db.branchId}", android.content.Context.MODE_PRIVATE)
            .getLong("roster_last_success_epoch_ms", 0L)
    }
    val lastRosterSyncText = remember(lastRosterSync) {
        if (lastRosterSync <= 0L) "Not downloaded on this device yet"
        else java.text.SimpleDateFormat("dd MMM yyyy, hh:mm a", java.util.Locale.getDefault())
            .format(java.util.Date(lastRosterSync))
    }
    val biometricSyncState = remember(refresh, adminPolicyEnabled) {
        val prefs = context.getSharedPreferences("school_sync_metadata_${db.branchId}", android.content.Context.MODE_PRIVATE)
        val policyEnabled = prefs.getBoolean("biometric_policy_enabled", false)
        val policyAt = prefs.getLong("biometric_policy_last_success_epoch_ms", 0L)
        val policyDate = if (policyAt > 0L) java.text.SimpleDateFormat("dd MMM yyyy, hh:mm a", java.util.Locale.getDefault())
            .format(java.util.Date(policyAt)) else "Never"
        val templateAt = prefs.getLong("face_template_last_success_epoch_ms", 0L)
        val templateDate = if (templateAt > 0L) java.text.SimpleDateFormat("dd MMM yyyy, hh:mm a", java.util.Locale.getDefault())
            .format(java.util.Date(templateAt)) else "Never"
        listOf(policyEnabled.toString(), policyDate, templateDate)
    }


    val linkedTeacherProfiles = remember(refresh) { if (role == "Admin") db.teachers().count { it.firebaseUid.isNotBlank() } else 0 }

    LaunchedEffect(refresh, role, teacherId, db.branchId) {
        claimsReady = false
        biometricAdminAuthorized = false
        studentSyncEnabled = false
        trustedSchoolId = ""
        liveSnapshotStatus = "Waiting for verified Admin cloud access."
        val user = FirebaseAuth.getInstance().currentUser
        authEmail = user?.email ?: "No Firebase account signed in"
        if (user == null) {
            claimStatus = "Sign in with the school Firebase account to check cloud permissions."
        } else {
            user.getIdToken(true).addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    val claims = task.result?.claims.orEmpty()
                    val resolvedTenantId = resolveCloudSchoolId(claims, db.branchId)
                    val claimRole = claims["role"] as? String
                    val enabled = claims["cloudSyncEnabled"] as? Boolean == true
                    biometricAdminAuthorized = claims["biometricSyncEnabled"] as? Boolean == true
                    val classes = (claims["classIds"] as? List<*>)?.filterIsInstance<String>()?.map { it.trim() }?.toSet() ?: emptySet()
                    studentSyncEnabled = role == "Admin" && claims["studentCloudSyncEnabled"] as? Boolean == true && claimRole == "admin"
                    val validSchool = resolvedTenantId?.matches(Regex("[A-Za-z0-9_-]{3,64}")) == true
                    val linkedTeacher = if (role == "Teacher" && user != null) db.teacherByFirebaseUid(user.uid) else null
                    val roleMatches = if (role == "Admin") claimRole == "admin"
                        else claimRole == "teacher" && !allowedGrade.isNullOrBlank() &&
                            allowedGrade in classes && linkedTeacher?.id == teacherId &&
                            db.permission(teacherId, "attendance")
                    claimsReady = enabled && validSchool && roleMatches
                    trustedSchoolId = if (claimsReady) resolvedTenantId.orEmpty() else ""
                    claimStatus = if (claimsReady) {
                        "Trusted claims detected: $claimRole • branch $branchName • tenant $resolvedTenantId. cloudSyncEnabled=$enabled; biometricSyncEnabled=$biometricAdminAuthorized. Student mirror: ${if (studentSyncEnabled) "enabled" else "off"}. Linked teacher profiles: $linkedTeacherProfiles."
                    } else {
                        "Authorization check failed for branch $branchName (branchId=${db.branchId}): role=$claimRole (expected ${if (role == "Admin") "admin" else "teacher"}), cloudSyncEnabled=$enabled, biometricSyncEnabled=${claims["biometricSyncEnabled"]}, resolvedTenant=${resolvedTenantId ?: "NONE"}, validTenant=$validSchool. Firebase Admin must correct the missing/mismatched claim or tenant."
                    }
                } else {
                    claimStatus = "Could not verify Firebase claims: ${task.exception?.localizedMessage ?: "unknown error"}"
                }
            }
        }
    }

    LaunchedEffect(claimsReady, trustedSchoolId, role, db.branchId) {
        if (claimsReady && role == "Admin" && biometricAdminAuthorized && trustedSchoolId.isNotBlank()) {
            runCatching { CloudSchoolRepository().fetchBiometricPolicyForAdmin(trustedSchoolId) }
                .onSuccess { enabled ->
                    if (enabled != null) {
                        adminPolicyEnabled = enabled
                        biometricMetadata.edit()
                            .putBoolean("biometric_policy_enabled", enabled)
                            .putLong("biometric_policy_last_success_epoch_ms", System.currentTimeMillis())
                            .apply()
                        context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE)
                            .edit().putBoolean("face_recognition_enabled", enabled).apply()
                        context.getSharedPreferences("school_biometric_settings", android.content.Context.MODE_PRIVATE)
                            .edit().putBoolean("face_recognition_enabled", enabled).apply()
                    } else {
                        adminPolicyEnabled = false
                        biometricMetadata.edit().putBoolean("biometric_policy_enabled", false).apply()
                        actionMessage = "No School Admin policy has been published for $trustedSchoolId yet. Use Enable below to publish the first policy."
                    }
                }
                .onFailure { error ->
                    actionMessage = "Could not read the published School Admin policy: ${error.localizedMessage ?: "Firestore access or network error"}"
                }
        }
    }

    DisposableEffect(claimsReady, trustedSchoolId, role, db.branchId) {
        var studentListener: com.google.firebase.firestore.ListenerRegistration? = null
        var attendanceListener: com.google.firebase.firestore.ListenerRegistration? = null
        if (claimsReady && role == "Admin" && trustedSchoolId.isNotBlank()) {
            val repository = CloudSchoolRepository()
            val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            liveSnapshotStatus = "Connecting to live $branchName snapshots…"
            runCatching {
                studentListener = repository.observeStudents(
                    trustedSchoolId,
                    onData = { records ->
                        cloudStudentCount = records.size
                        liveSnapshotStatus = "Live cloud snapshots connected. Counts update automatically."
                    },
                    onError = { error ->
                        liveSnapshotStatus = "Student snapshot unavailable: ${error.localizedMessage ?: "permission or network error"}"
                    }
                )
                attendanceListener = repository.observeAttendance(
                    trustedSchoolId,
                    today,
                    onData = { records ->
                        cloudAttendanceCount = records.size
                        cloudPresentCount = records.count { it["status"] == "Present" }
                        cloudAbsentCount = records.count { it["status"] == "Absent" }
                        cloudLateCount = records.count { it["status"] == "Late" }
                        liveSnapshotStatus = "Live cloud snapshots connected. Today's attendance is updating automatically."
                    },
                    onError = { error ->
                        liveSnapshotStatus = "Attendance snapshot unavailable: ${error.localizedMessage ?: "permission or network error"}"
                    }
                )
            }.onFailure { error ->
                liveSnapshotStatus = "Could not start live cloud monitoring: ${error.localizedMessage ?: "unknown error"}"
            }
        }
        onDispose {
            studentListener?.remove()
            attendanceListener?.remove()
        }
    }

    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Offline & Cloud Sync", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Card {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Local attendance: ACTIVE", color = Color(0xFF16834A), fontWeight = FontWeight.Bold)
                Text("Pending sync records: $pending")
                Text("Failed sync records: $failed")
                Text("Last student roster download: $lastRosterSyncText")
                Text("Biometric authorization source: School Admin policy")
                Text("School Admin face-recognition policy: ${if(biometricSyncState[0] == "true") "ENABLED" else "DISABLED / NOT RECEIVED"}")
                Text("Last Admin policy sync: ${biometricSyncState[1]}")
                Text("Last face-template sync: ${biometricSyncState[2]}")
                Text("Teacher recognition requires a fresh trusted School Admin policy sync within 30 minutes. Encrypted templates are sent separately to each authorized phone.")
                Text("Firebase account: $authEmail")
                Text(claimStatus, color = if (claimsReady) Color(0xFF16834A) else Color(0xFFB45309))
                Text(
                    if (claimsReady) "Cloud upload can be requested. This screen does not prove that Firestore rules are deployed or that a live upload succeeds."
                    else "Cloud upload is safely gated until valid trusted claims are available.",
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        if (role == "Admin") {
            Card {
                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("School Face Recognition Policy", fontWeight = FontWeight.Bold)
                        Text("This is the central school-wide switch. Teachers can recognize faces only while this Admin policy is enabled and freshly synchronized.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(if (claimsReady && biometricAdminAuthorized && trustedSchoolId.isNotBlank()) "Admin and biometric authorization verified for $trustedSchoolId." else if (claimsReady && !biometricAdminAuthorized) "School tenant verified, but biometricSyncEnabled claim is missing or false." else "Activation locked: trusted Admin role, cloudSyncEnabled claim, and school tenant must be verified.", fontSize = 12.sp, color = if (claimsReady && biometricAdminAuthorized && trustedSchoolId.isNotBlank()) Color(0xFF16834A) else Color(0xFFB45309))
                        Text(if (adminPolicyEnabled) "School policy: ENABLED" else "School policy: DISABLED / NOT PUBLISHED", fontWeight = FontWeight.SemiBold, color = if (adminPolicyEnabled) Color(0xFF16834A) else Color(0xFFB45309))
                    }
                    Switch(
                        checked = adminPolicyEnabled,
                        enabled = !policySaving && claimsReady && biometricAdminAuthorized,
                        onCheckedChange = { enabled ->
                            val previous = adminPolicyEnabled
                            adminPolicyEnabled = enabled
                            policySaving = true
                            actionMessage = "Publishing School Admin policy to Firebase…"
                            scope.launch {
                                runCatching { CloudSchoolRepository().syncBiometricPolicy(trustedSchoolId, enabled) }
                                    .onSuccess {
                                        val now = System.currentTimeMillis()
                                        biometricMetadata.edit()
                                            .putBoolean("biometric_policy_enabled", enabled)
                                            .putLong("biometric_policy_last_success_epoch_ms", now)
                                            .apply()
                                        context.getSharedPreferences("school_biometric_settings", android.content.Context.MODE_PRIVATE)
                                            .edit().putBoolean("face_recognition_enabled", enabled).apply()
                                        context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE)
                                            .edit().putBoolean("face_recognition_enabled", enabled).apply()
                                        actionMessage = "School-wide face-recognition policy successfully published to Firebase."
                                        refresh++
                                    }
                                    .onFailure { error ->
                                        adminPolicyEnabled = previous
                                        actionMessage = "Policy was not changed: ${error.localizedMessage ?: "Firebase write failed"}"
                                    }
                                policySaving = false
                            }
                        }
                    )
                }
                if (!adminPolicyEnabled && claimsReady && biometricAdminAuthorized) {
                    Button(
                        onClick = {
                            if (!policySaving) {
                                policySaving = true
                                actionMessage = "Publishing ENABLED School Admin policy to Firebase…"
                                scope.launch {
                                    runCatching { CloudSchoolRepository().syncBiometricPolicy(trustedSchoolId, true) }
                                        .onSuccess {
                                            adminPolicyEnabled = true
                                            val now = System.currentTimeMillis()
                                            biometricMetadata.edit()
                                                .putBoolean("biometric_policy_enabled", true)
                                                .putLong("biometric_policy_last_success_epoch_ms", now)
                                                .apply()
                                            context.getSharedPreferences("school_biometric_settings", android.content.Context.MODE_PRIVATE)
                                                .edit().putBoolean("face_recognition_enabled", true).apply()
                                            context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE)
                                                .edit().putBoolean("face_recognition_enabled", true).apply()
                                            actionMessage = "School-wide face-recognition policy successfully enabled and published to Firebase."
                                            refresh++
                                        }
                                        .onFailure { error ->
                                            actionMessage = "Could not enable policy: ${error.localizedMessage ?: "Firebase write failed"}"
                                        }
                                    policySaving = false
                                }
                            }
                        },
                        enabled = !policySaving
                    ) { Text("Enable School Face Recognition") }
                } else if (role == "Admin" && !biometricAdminAuthorized) {
                    Text("Enable is locked: Firebase custom claim biometricSyncEnabled=true is required for this Admin account.", color = Color(0xFFB45309), fontSize = 12.sp)
                }
            }
        }
        if (role == "Admin" && claimsReady && trustedSchoolId.isNotBlank()) {
            Card {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Live $branchName Cloud Snapshot", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(liveSnapshotStatus, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("Cloud students", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(cloudStudentCount.toString(), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Today's attendance", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(cloudAttendanceCount.toString(), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Present: $cloudPresentCount", color = Color(0xFF16834A), fontWeight = FontWeight.SemiBold)
                        Text("Late: $cloudLateCount", color = Color(0xFFB45309), fontWeight = FontWeight.SemiBold)
                        Text("Absent: $cloudAbsentCount", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                    }
                    Text("Read-only monitoring for today. This does not change local records or upload student data.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (actionMessage.isNotBlank()) Text(actionMessage, color = Color(0xFF0754C8))
        Button(
            onClick = {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val request = OneTimeWorkRequestBuilder<CloudAttendanceSyncWorker>()
                    .setInputData(androidx.work.workDataOf("branch_id" to db.branchId))
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(
                    "aljaffar_cloud_attendance_sync_manual_" + db.branchId,
                    ExistingWorkPolicy.APPEND_OR_REPLACE,
                    request
                )
                actionMessage = "Cloud sync work queued. Refresh after the worker has run."
            },
            enabled = claimsReady,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Run Cloud Sync Now") }

        OutlinedButton(
            onClick = {
                val retried = db.retryFailedSyncRecords(allowedGrade)
                if (retried > 0) {
                    val constraints = Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                    val request = OneTimeWorkRequestBuilder<CloudAttendanceSyncWorker>()
                        .setInputData(androidx.work.workDataOf("branch_id" to db.branchId))
                        .setConstraints(constraints)
                        .build()
                    WorkManager.getInstance(context).enqueueUniqueWork(
                        "aljaffar_cloud_attendance_sync_retry_failed_" + db.branchId,
                        ExistingWorkPolicy.APPEND_OR_REPLACE,
                        request
                    )
                    actionMessage = "$retried failed attendance upload(s) re-queued. Refresh after the worker has run."
                    refresh++
                } else {
                    actionMessage = "There are no failed attendance uploads to retry."
                }
            },
            enabled = claimsReady && failed > 0,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Retry Failed Uploads ($failed)") }
        OutlinedButton(
            onClick = { actionMessage = ""; refresh++ },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Refresh Account & Queue Status") }

        Text("Offline protection", fontWeight = FontWeight.Bold)
        Text("Attendance continues to save in the phone's local SQLite database. Each attendance change is added to a local outbox. The background worker uploads queued attendance when a signed-in Firebase user has valid trusted claims.")
        Text("Current cloud scope: $branchName (${db.branchId}) → $trustedSchoolId", fontWeight = FontWeight.Bold)
        Text("Attendance documents use the student registration number and date as their cloud key, so separate devices can target the same record when registration numbers match. Registration numbers must be unique and use only letters, digits, underscore or hyphen. If two devices have different statuses for the same student and date, the incoming version is held as a pending conflict instead of silently overwriting the local record. Admin and the assigned class teacher can review the two versions on the device where the conflict was detected. Keeping local queues it for upload; accepting cloud is audited locally.")
        if (role == "Admin") Text("The Admin worker mirrors linked teacher profiles to Firestore and skips unchanged profiles. Teachers can read only their own cloud profile; teacher profile fields are limited to name, qualification and assigned class. CNIC, father name, credentials, photos and permission flags are not uploaded. Student name/registration/class mirroring remains Admin-only and requires the separate studentCloudSyncEnabled claim; it is off by default.")
        else Text("This screen shows and retries only this teacher's assigned-class attendance queue. The teacher cannot upload another class or change Admin-only student-directory settings.")
        Text("Every registered branch has its own SQLite database and isolated Firestore tenant. Admin and Teacher sync jobs are branch-scoped; teachers receive only their trusted assigned classes. Admin reports can download the selected branch history, while Teacher reports fetch assigned-class history (up to 366 days per request). Attendance conflicts stay inside the same branch tenant. PDF/Excel reports use only the selected branch database and never combine other branches. Firebase deployment and physical multi-device verification are still required.")
        Text("Privacy boundary", fontWeight = FontWeight.Bold)
        Text("Student photos, teacher photos, biometric templates and face images are not included in this attendance sync queue. The School Admin policy is the only authorization source for face recognition.")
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
