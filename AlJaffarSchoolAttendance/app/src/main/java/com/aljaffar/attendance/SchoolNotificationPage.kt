package com.aljaffar.attendance

import android.Manifest
import android.content.Context
import android.app.NotificationManager
import androidx.core.app.NotificationManagerCompat
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

@Composable
fun SchoolNotificationPage() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("school_notification_settings", Context.MODE_PRIVATE) }
    var enabled by remember { mutableStateOf(prefs.getBoolean("attendance_reminder_enabled", false)) }
    var message by remember { mutableStateOf("") }
    var permissionRefresh by remember { mutableIntStateOf(0) }
    val notificationsAllowed = remember(permissionRefresh) {
        val appEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val channelEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.getNotificationChannel(SchoolNotifications.CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        } else true
        val runtimeGranted = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        appEnabled && channelEnabled && runtimeGranted
    }
    var cutoffHour by remember { mutableStateOf(prefs.getInt("attendance_cutoff_hour",9).toString().padStart(2,'0')) }
    var cutoffMinute by remember { mutableStateOf(prefs.getInt("attendance_cutoff_minute",0).toString().padStart(2,'0')) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        message = if (granted) "Notification permission granted." else "Permission denied. Android notifications remain unavailable."
        permissionRefresh++
    }

    fun scheduleReminder(turnOn: Boolean) {
        val work = WorkManager.getInstance(context)
        try {
            if (turnOn) {
                // Periodic WorkManager execution is inexact and Android controls its run time.
                val request = PeriodicWorkRequestBuilder<AttendanceReminderWorker>(24, TimeUnit.HOURS).build()
                work.enqueueUniquePeriodicWork("aljaffar_attendance_reminder", ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                work.cancelUniqueWork("aljaffar_attendance_reminder")
            }
            prefs.edit().putBoolean("attendance_reminder_enabled", turnOn).apply()
            enabled = turnOn
            message = if (turnOn && !notificationsAllowed) "Reminder scheduled, but Android notifications are blocked."
                else if (turnOn) "Daily reminder scheduled. Android may delay delivery."
                else "Daily reminder cancelled."
        } catch (error: Exception) {
            message = "Could not update reminder schedule: " + (error.localizedMessage ?: "try again")
        }
    }

    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("School Notifications", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Local device reminders • No SMS or cloud messaging")
        Card {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Notification availability", fontWeight = FontWeight.Bold)
                Text(if (notificationsAllowed) "Notifications are allowed by Android." else "Notifications are blocked by Android, app permission, or the reminder channel.", color = if (notificationsAllowed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { permissionRefresh++ }, modifier = Modifier.fillMaxWidth()) { Text("Refresh Notification Status") }
            }
        }
        Card {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Automatic absent cut-off", fontWeight = FontWeight.Bold)
                Text("Students without a saved attendance entry are marked Absent after this local school time. Default: 09:00 AM.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(cutoffHour,{cutoffHour=it.filter(Char::isDigit).take(2)},label={Text("Hour (00–23)")},modifier=Modifier.weight(1f),singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
                    OutlinedTextField(cutoffMinute,{cutoffMinute=it.filter(Char::isDigit).take(2)},label={Text("Minute (00–59)")},modifier=Modifier.weight(1f),singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
                }
                Button(onClick={
                    val h=cutoffHour.toIntOrNull(); val m=cutoffMinute.toIntOrNull()
                    if(h==null || m==null || h !in 0..23 || m !in 0..59) message="Enter a valid 24-hour time."
                    else {
                        prefs.edit().putInt("attendance_cutoff_hour",h).putInt("attendance_cutoff_minute",m).apply()
                        cutoffHour=h.toString().padStart(2,'0');cutoffMinute=m.toString().padStart(2,'0')
                        message="Attendance cut-off saved: " + cutoffHour + ":" + cutoffMinute + ". It applies when the worker next runs."
                    }
                },modifier=Modifier.fillMaxWidth()) { Text("Save Cut-off Time") }
                HorizontalDivider()
                Text("Daily attendance reminder", fontWeight = FontWeight.Bold)
                Text(if (enabled) "Scheduled (Android may delay delivery)" else "Disabled")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { scheduleReminder(!enabled) }) { Text(if (enabled) "Turn Off" else "Turn On") }
                    OutlinedButton(onClick = {
                        if (Build.VERSION.SDK_INT >= 33) permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else message = "Notification permission is not required on this Android version."
                        permissionRefresh++
                    }) { Text("Notification Permission") }
                }
            }
        }
        OutlinedButton(onClick = {
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                message = "Allow notifications, then tap Test Notification again."
            } else {
                val ok = SchoolNotifications.show(context, "AL JAFFAR PUBLIC SCHOOL", "This is a test notification from the school attendance app.", 3001)
                message = if (ok) "Test notification sent to this device." else "Notification could not be displayed."
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Test Notification") }
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
        HorizontalDivider()
        Text("Important limitations", fontWeight = FontWeight.Bold)
        Text("The reminder is a periodic WorkManager task, not an exact clock alarm. Android battery controls may delay it. The status above checks app permission and the reminder channel; it does not guarantee delivery. It does not send messages to parents or teachers and does not access contacts.")
        Text("Parent SMS remains a separate user-confirmed action. Cloud push notifications are not enabled.")
    }
}
