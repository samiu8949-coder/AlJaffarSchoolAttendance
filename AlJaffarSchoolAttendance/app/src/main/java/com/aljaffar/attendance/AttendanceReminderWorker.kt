package com.aljaffar.attendance

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class AttendanceReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            val sent = SchoolNotifications.show(
                applicationContext,
                "AL JAFFAR PUBLIC SCHOOL",
                "Attendance reminder: please review today's class attendance in the school app.",
                2001
            )
            if (sent) Result.success() else Result.success()
        } catch (_: Exception) { Result.retry() }
    }
}
