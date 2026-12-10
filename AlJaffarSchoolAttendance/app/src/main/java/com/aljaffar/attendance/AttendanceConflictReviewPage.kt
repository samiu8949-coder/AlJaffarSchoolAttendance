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

@Composable
fun AttendanceConflictReviewPage(db: SchoolDb, role: String, teacherId: Long) {
    var refresh by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    val allowedGrade = if (role == "Teacher") db.teacherAssignedGrade(teacherId) else null
    val conflicts = remember(refresh, role, teacherId) {
        if (role == "Teacher" && allowedGrade.isNullOrBlank()) emptyList()
        else db.pendingAttendanceConflicts(allowedGrade)
    }
    val canReview = role == "Admin" || (role == "Teacher" && db.permission(teacherId, "attendance"))

    Column(
        Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Attendance Conflict Review", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text(
            if (role == "Admin") "Admin can review conflicts from this device."
            else "Only conflicts for your assigned class are shown. You can review them because you have attendance permission.",
            fontSize = 13.sp,
            color = Color.Gray
        )
        if (message.isNotBlank()) Text(message, color = Color(0xFF0754C8))
        Text("Pending conflicts: ${conflicts.size}", fontWeight = FontWeight.SemiBold)
        if (conflicts.isEmpty()) {
            Text("No attendance conflicts need review.")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(conflicts, key = { it.id }) { conflict ->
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
                                "Choose one version. Keeping local queues it for cloud upload; accepting cloud updates this device and records an audit entry.",
                                fontSize = 12.sp
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        val ok = canReview && db.resolveAttendanceConflict(
                                            conflict.id, true, role, if (role == "Teacher") teacherId else null
                                        )
                                        message = if (ok) {
                                            "Kept ${conflict.localStatus}; the local version is queued for cloud upload."
                                        } else {
                                            "Could not resolve this conflict. It may have changed or a newer local edit is pending."
                                        }
                                        refresh++
                                    },
                                    enabled = canReview,
                                    modifier = Modifier.weight(1f)
                                ) { Text("Keep local") }
                                Button(
                                    onClick = {
                                        val ok = canReview && db.resolveAttendanceConflict(
                                            conflict.id, false, role, if (role == "Teacher") teacherId else null
                                        )
                                        message = if (ok) {
                                            "Accepted cloud ${conflict.cloudStatus}; the change was added to the local audit."
                                        } else {
                                            "Could not resolve this conflict. It may have changed or a newer local edit is pending."
                                        }
                                        refresh++
                                    },
                                    enabled = canReview,
                                    modifier = Modifier.weight(1f)
                                ) { Text("Accept cloud") }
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
