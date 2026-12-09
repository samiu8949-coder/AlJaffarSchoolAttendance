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
        return try {
            val now = Calendar.getInstance()
            val prefs = applicationContext.getSharedPreferences("school_notification_settings", Context.MODE_PRIVATE)
            val stopMinute = attendanceStopMinute(applicationContext)
            val hour = stopMinute / 60
            val minute = stopMinute % 60
            val currentMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
            if (currentMinutes >= stopMinute) {
                SchoolDb(applicationContext).markUnmarkedAbsentAfterCutoff(hour, minute)
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
