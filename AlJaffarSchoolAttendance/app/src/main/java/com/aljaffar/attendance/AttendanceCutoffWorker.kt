package com.aljaffar.attendance

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.util.Calendar

/**
 * Runs periodically and applies the Admin-configured local school cutoff time.
 * WorkManager is inexact by design; Android may delay execution due to battery/network policy.
 */
class AttendanceCutoffWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val lease = try { SchoolDatabaseLock.acquire(applicationContext) } catch (_: Exception) { return Result.retry() }
        return try {
            performCutoff()
        } finally {
            lease.close()
        }
    }

    private suspend fun performCutoff(): Result {
        return try {
            val stopMinute = attendanceStopMinute(applicationContext)
            val now = Calendar.getInstance()
            val currentMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
            if (currentMinutes >= stopMinute) {
                var totalMarkedAbsent=0
                SchoolBranchRegistry.all(applicationContext).forEach { branch ->
                    val db=SchoolDb(applicationContext,branch.id,branch.databaseName)
                    try {
                        db.ensureSchoolFeatures()
                        totalMarkedAbsent+=db.markUnmarkedAbsentAfterCutoff(stopMinute/60,stopMinute%60)
                    } finally { db.close() }
                }
                if(totalMarkedAbsent>0) {
                    SchoolNotifications.show(
                        applicationContext,
                        "Attendance cutoff completed",
                        "$totalMarkedAbsent unmarked student(s) across school branches were automatically marked Absent.",
                        9101
                    )
                }
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
