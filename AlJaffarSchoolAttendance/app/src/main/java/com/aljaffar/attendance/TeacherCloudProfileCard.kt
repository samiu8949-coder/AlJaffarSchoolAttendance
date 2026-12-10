package com.aljaffar.attendance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.tasks.await

@Composable
fun TeacherCloudProfileCard(db: SchoolDb, teacherId: Long) {
    var status by remember(teacherId) { mutableStateOf("Checking cloud profile…") }
    var cloudName by remember(teacherId) { mutableStateOf("") }
    var qualification by remember(teacherId) { mutableStateOf("") }
    var className by remember(teacherId) { mutableStateOf("") }

    LaunchedEffect(teacherId) {
        cloudName = ""
        qualification = ""
        className = ""
        try {
            val user = FirebaseAuth.getInstance().currentUser
            if (user == null) {
                status = "Offline/local login: cloud profile will appear after Teacher Cloud Login."
                return@LaunchedEffect
            }
            val linkedTeacher = db.teacherByFirebaseUid(user.uid)
            if (linkedTeacher?.id != teacherId) {
                status = "This Firebase account is not linked to the current local teacher."
                return@LaunchedEffect
            }
            val claims = user.getIdToken(true).await().claims
            val schoolId = claims["schoolId"] as? String ?: ""
            val classes = (claims["classIds"] as? List<*>)?.filterIsInstance<String>()
                ?.map { it.trim() }?.toSet() ?: emptySet()
            val localGrade = db.teacherAssignedGrade(teacherId)
            if (claims["role"] != "teacher" || claims["cloudSyncEnabled"] != true ||
                !schoolId.matches(Regex("[A-Za-z0-9_-]{3,64}")) ||
                localGrade.isBlank() || localGrade !in classes) {
                status = "Cloud profile access is not authorized for this teacher/class."
                return@LaunchedEffect
            }
            val profile = CloudSchoolRepository().fetchTeacherProfile(schoolId, user.uid)
            if (profile == null) {
                status = "Profile not uploaded yet. Admin device must complete its next cloud sync."
                return@LaunchedEffect
            }
            val profileUid = profile["teacherUid"] as? String ?: ""
            val syncedClass = profile["className"] as? String ?: ""
            val name = profile["name"] as? String ?: ""
            val qual = profile["qualification"] as? String ?: ""
            if (profileUid != user.uid || syncedClass != localGrade ||
                name.isBlank() || name.length > 200 || qual.length > 160) {
                status = "Cloud profile does not match this linked teacher record. Ask Admin to review the link/class."
                return@LaunchedEffect
            }
            cloudName = name
            qualification = qual
            className = syncedClass
            status = "Cloud profile is synchronized."
        } catch (error: Exception) {
            status = "Cloud profile unavailable: ${error.localizedMessage ?: "connection or permission error"}"
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFEAF2FF))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Cloud-synced teacher profile")
            Text(status)
            if (cloudName.isNotBlank()) {
                Text("Name: $cloudName")
                Text("Qualification: ${qualification.ifBlank { "Not provided" }}")
                Text("Assigned class: $className")
            }
        }
    }
}
