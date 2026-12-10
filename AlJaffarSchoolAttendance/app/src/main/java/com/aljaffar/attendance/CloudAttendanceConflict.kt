package com.aljaffar.attendance

data class CloudAttendanceConflict(
    val id: String,
    val registrationNumber: String,
    val studentName: String,
    val grade: String,
    val day: String,
    val versionOneStatus: String,
    val versionOneMarkedAt: String,
    val versionTwoStatus: String,
    val versionTwoMarkedAt: String,
    val cloudUpdatedBy: String,
    val detectedAt: String,
    val detectedBy: String
)
