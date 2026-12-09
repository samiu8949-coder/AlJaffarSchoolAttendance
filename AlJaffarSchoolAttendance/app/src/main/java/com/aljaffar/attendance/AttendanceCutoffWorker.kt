package com.aljaffar.attendance

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.util.Calendar

/**
 * Runs periodically and applies the school cutoff rule after 9:00 AM local device time.
 * WorkManager is inexact by design; Android may delay execution due to battery/network policy.
 */
class AttendanceCutoffWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        return try {
            val now = Calendar.getInstance()
            if (now.get(Calendar.HOUR_OF_DAY) >= 9) {
                SchoolDb(applicationContext).markUnmarkedAbsentAfterCutoff(9)
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
