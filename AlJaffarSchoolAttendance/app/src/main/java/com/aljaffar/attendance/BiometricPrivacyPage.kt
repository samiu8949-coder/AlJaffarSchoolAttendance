package com.aljaffar.attendance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BiometricPrivacyPage(db: SchoolDb) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val students = remember { db.students() }
    val policyMetadata = remember(db.branchId) {
        context.getSharedPreferences("school_sync_metadata_${db.branchId}", android.content.Context.MODE_PRIVATE)
    }
    var selectedId by remember { mutableStateOf(students.firstOrNull()?.id ?: -1L) }
    var expanded by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    var policyEnabled by remember(db.branchId) { mutableStateOf(false) }
    var policyKnown by remember(db.branchId) { mutableStateOf(false) }
    var policySaving by remember { mutableStateOf(false) }
    var claimsChecking by remember { mutableStateOf(true) }
    var adminAuthorized by remember { mutableStateOf(false) }
    var biometricAuthorized by remember { mutableStateOf(false) }
    var claimDiagnostics by remember { mutableStateOf("Checking Firebase Admin authorization…") }
    var trustedSchoolId by remember { mutableStateOf("") }
    val selected = students.firstOrNull { it.id == selectedId }
    val count = remember(refresh) { db.faceTemplateCount() }
    val hasTemplate = remember(selectedId, refresh) { db.encryptedFaceTemplate(selectedId) != null }

    LaunchedEffect(db.branchId, refresh) {
        claimsChecking = true
        adminAuthorized = false
        biometricAuthorized = false
        trustedSchoolId = ""
        policyKnown = false
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            claimDiagnostics = "No Firebase account is signed in. Sign in with the School Admin account."
            claimsChecking = false
        } else {
            user.getIdToken(true).addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    val claims = task.result?.claims.orEmpty()
                    val role = claims["role"] as? String
                    val cloudEnabled = claims["cloudSyncEnabled"] as? Boolean == true
                    biometricAuthorized = claims["biometricSyncEnabled"] as? Boolean == true
                    val tenant = resolveCloudSchoolId(claims, db.branchId)
                    val validTenant = tenant?.matches(Regex("[A-Za-z0-9_-]{3,64}")) == true
                    adminAuthorized = role == "admin" && cloudEnabled && validTenant
                    trustedSchoolId = if (adminAuthorized) tenant.orEmpty() else ""
                    claimDiagnostics = "Firebase account: ${user.email ?: "unknown"}\nrole=${role ?: "MISSING"}; cloudSyncEnabled=$cloudEnabled; biometricSyncEnabled=${claims["biometricSyncEnabled"]}; schoolId=${claims["schoolId"] ?: claims["school_id"] ?: "MISSING"}; resolvedTenant=${tenant ?: "NONE"}; validTenant=$validTenant."
                    if (adminAuthorized && biometricAuthorized && trustedSchoolId.isNotBlank()) {
                        scope.launch {
                            runCatching { CloudSchoolRepository().fetchBiometricPolicyForAdmin(trustedSchoolId) }
                                .onSuccess { enabled ->
                                    if (enabled != null) {
                                        policyEnabled = enabled
                                        policyKnown = true
                                        policyMetadata.edit()
                                            .putBoolean("biometric_policy_enabled", enabled)
                                            .putLong("biometric_policy_last_success_epoch_ms", System.currentTimeMillis())
                                            .apply()
                                        context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE)
                                            .edit().putBoolean("face_recognition_enabled", enabled).apply()
                                        context.getSharedPreferences("school_biometric_settings", android.content.Context.MODE_PRIVATE)
                                            .edit().putBoolean("face_recognition_enabled", enabled).apply()
                                    } else {
                                        policyEnabled = false
                                        policyKnown = true
                                        claimDiagnostics += "\nNo central School Admin policy has been published yet."
                                    }
                                }
                                .onFailure { error ->
                                    claimDiagnostics += "\nPolicy read failed: ${error.localizedMessage ?: "Firebase read error"}"
                                }
                        }
                    } else if (adminAuthorized) {
                        claimDiagnostics += "\nAdmin cloud access is valid, but biometricSyncEnabled=true is required to manage this policy."
                    }
                } else {
                    claimDiagnostics = "Could not verify Firebase claims: ${task.exception?.localizedMessage ?: "unknown Firebase error"}"
                }
                claimsChecking = false
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Biometric Data Privacy & Deletion", style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
        Text("Admin-only controls for managing school-wide face recognition and deleting encrypted face templates.")

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("School Face Recognition Policy", fontWeight = FontWeight.Bold)
                Text(
                    when {
                        claimsChecking -> "Verifying trusted School Admin access…"
                        !adminAuthorized -> "Activation locked: trusted Admin role, cloudSyncEnabled and a valid school tenant are required."
                        !biometricAuthorized -> "Activation locked: Firebase biometricSyncEnabled=true claim is missing or false."
                        !policyKnown -> "Admin authorized. Waiting for the current school policy from Firebase."
                        policyEnabled -> "School-wide face recognition is ENABLED."
                        else -> "School-wide face recognition is DISABLED."
                    },
                    color = if (policyEnabled && policyKnown) Color(0xFF16834A) else Color(0xFFB45309)
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Enable face recognition", fontWeight = FontWeight.SemiBold)
                        Text("Applies to authorized school devices after policy sync.", fontSize = 12.sp)
                    }
                    Switch(
                        checked = policyEnabled,
                        enabled = !claimsChecking && !policySaving && adminAuthorized && biometricAuthorized && policyKnown,
                        onCheckedChange = { enabled ->
                            policySaving = true
                            message = "Publishing School Admin policy to Firebase…"
                            scope.launch {
                                runCatching { CloudSchoolRepository().syncBiometricPolicy(trustedSchoolId, enabled) }
                                    .onSuccess {
                                        policyEnabled = enabled
                                        policyKnown = true
                                        val now = System.currentTimeMillis()
                                        policyMetadata.edit()
                                            .putBoolean("biometric_policy_enabled", enabled)
                                            .putLong("biometric_policy_last_success_epoch_ms", now)
                                            .apply()
                                        context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE)
                                            .edit().putBoolean("face_recognition_enabled", enabled).apply()
                                        context.getSharedPreferences("school_biometric_settings", android.content.Context.MODE_PRIVATE)
                                            .edit().putBoolean("face_recognition_enabled", enabled).apply()
                                        requestSchoolCloudSync(context)
                                        message = "School-wide face-recognition policy successfully published to Firebase."
                                    }
                                    .onFailure { error ->
                                        message = "Policy was not changed: ${error.localizedMessage ?: "Firebase write failed"}"
                                    }
                                policySaving = false
                            }
                        }
                    )
                }
                if (claimsChecking) Text("Please wait while Firebase claims are checked.", fontSize = 12.sp)
                Text(claimDiagnostics, fontSize = 12.sp, color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(
                    onClick = { refresh++ },
                    enabled = !policySaving,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Recheck Admin Authorization & Policy") }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("Stored encrypted templates: $count")
                Text("Raw reference photos are not stored by the enrollment screening page.")
            }
        }
        if (students.isNotEmpty()) {
            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                OutlinedTextField(
                    value = selected?.let { "${it.name} • ${it.grade} • ${it.reg}" } ?: "Select student",
                    onValueChange = {}, readOnly = true, label = { Text("Student") },
                    modifier = Modifier.menuAnchor().fillMaxWidth()
                )
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    students.forEach { student ->
                        DropdownMenuItem(text = { Text("${student.name} • ${student.grade}") }, onClick = {
                            selectedId = student.id; expanded = false; message = ""
                        })
                    }
                }
            }
            Text(if (hasTemplate) "Encrypted template exists for selected student." else "No encrypted template found for selected student.")
            Text("Deleting one local template removes it from this phone only. If a template was separately distributed to another authorized device, that device must sync its revocation or be managed by the School Admin.",fontSize=12.sp,color=Color.Gray)
            OutlinedButton(
                onClick = {
                    db.deleteFaceTemplate(selectedId)
                    refresh++
                    message = "Selected student's encrypted template deleted."
                },
                enabled = hasTemplate,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Delete Selected Student Template") }
        } else Text("No active students.")
        Button(
            onClick = {
                val removed = db.deleteAllFaceTemplates()
                SecureFaceTemplateCrypto.deleteKey()
                DeviceFaceTemplateEnvelopeCrypto.deleteThisDeviceKey()
                context.getSharedPreferences("school_biometric_settings_${db.branchId}", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("face_recognition_enabled", false).apply()
                requestSchoolCloudSync(context)
                refresh++
                message = "Deleted $removed biometric template record(s), removed local encryption keys, and disabled recognition on this device. The central school policy must be changed separately."
            },
            enabled = count > 0,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Delete All Biometric Templates") }
        if (message.isNotBlank()) Text(message)
        Text("Warning: Deletion is permanent. Removing all templates also removes the device encryption key. New biometric enrollment would require a new key and fresh enrollment. This page does not delete student profile photos or any separate administrative records.")
    }
}
