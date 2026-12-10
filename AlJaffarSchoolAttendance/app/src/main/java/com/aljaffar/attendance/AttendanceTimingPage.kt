package com.aljaffar.attendance

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private const val TIMING_PREFS = "school_notification_settings"

fun attendanceStartMinute(context: Context): Int {
    val p=context.getSharedPreferences(TIMING_PREFS,Context.MODE_PRIVATE)
    val h=p.getInt("attendance_start_hour_12",8).coerceIn(1,12)
    val m=p.getInt("attendance_start_minute",0).coerceIn(0,59)
    val ap=p.getString("attendance_start_ampm","AM") ?: "AM"
    return ((h % 12) + if(ap=="PM") 12 else 0)*60+m
}
fun attendanceStopMinute(context: Context): Int {
    val p=context.getSharedPreferences(TIMING_PREFS,Context.MODE_PRIVATE)
    val h=p.getInt("attendance_stop_hour_12",9).coerceIn(1,12)
    val m=p.getInt("attendance_stop_minute",0).coerceIn(0,59)
    val ap=p.getString("attendance_stop_ampm","AM") ?: "AM"
    return ((h % 12) + if(ap=="PM") 12 else 0)*60+m
}
fun isAttendanceWindowOpen(context: Context): Boolean {
    val c=java.util.Calendar.getInstance()
    val current=c.get(java.util.Calendar.HOUR_OF_DAY)*60+c.get(java.util.Calendar.MINUTE)
    return current >= attendanceStartMinute(context) && current < attendanceStopMinute(context)
}

@Composable
fun AttendanceTimingPage() {
    val context= androidx.compose.ui.platform.LocalContext.current
    val prefs=context.getSharedPreferences(TIMING_PREFS,Context.MODE_PRIVATE)
    var startHour by remember { mutableStateOf(prefs.getInt("attendance_start_hour_12",8).toString()) }
    var startMinute by remember { mutableStateOf(prefs.getInt("attendance_start_minute",0).toString().padStart(2,'0')) }
    var startAmPm by remember { mutableStateOf(prefs.getString("attendance_start_ampm","AM") ?: "AM") }
    var stopHour by remember { mutableStateOf(prefs.getInt("attendance_stop_hour_12",9).toString()) }
    var stopMinute by remember { mutableStateOf(prefs.getInt("attendance_stop_minute",0).toString().padStart(2,'0')) }
    var stopAmPm by remember { mutableStateOf(prefs.getString("attendance_stop_ampm","AM") ?: "AM") }
    var message by remember { mutableStateOf("") }
    fun validTime(h:String,m:String)= (h.toIntOrNull() ?: 0) in 1..12 && (m.toIntOrNull() ?: -1) in 0..59
    fun minuteValue(h:String,m:String,ap:String)=((h.toInt()%12)+if(ap=="PM")12 else 0)*60+m.toInt()
    LaunchedEffect(startHour,startMinute,startAmPm,stopHour,stopMinute,stopAmPm) {
        delay(400)
        val autoSave=context.getSharedPreferences("camera_setup",Context.MODE_PRIVATE)
            .getBoolean("auto_text_save_enabled",true)
        if(autoSave && validTime(startHour,startMinute) && validTime(stopHour,stopMinute) &&
            minuteValue(startHour,startMinute,startAmPm)<minuteValue(stopHour,stopMinute,stopAmPm)) {
            prefs.edit()
                .putInt("attendance_start_hour_12",startHour.toInt())
                .putInt("attendance_start_minute",startMinute.toInt())
                .putString("attendance_start_ampm",startAmPm)
                .putInt("attendance_stop_hour_12",stopHour.toInt())
                .putInt("attendance_stop_minute",stopMinute.toInt())
                .putString("attendance_stop_ampm",stopAmPm)
                .putInt("attendance_cutoff_hour",((stopHour.toInt()%12)+if(stopAmPm=="PM")12 else 0))
                .putInt("attendance_cutoff_minute",stopMinute.toInt())
                .apply()
        }
    }
    Text("Attendance Timing",style=MaterialTheme.typography.headlineSmall)
    Text("Admin yahan daily attendance ka opening aur closing time set kare. Time 12-hour AM/PM format mein hai.")
    Spacer(Modifier.height(12.dp))
    Card { Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Attendance Start Time",style=MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(startHour,{startHour=it.filter(Char::isDigit).take(2)},label={Text("Hour")},modifier=Modifier.weight(1f),singleLine=true)
            OutlinedTextField(startMinute,{startMinute=it.filter(Char::isDigit).take(2)},label={Text("Minute")},modifier=Modifier.weight(1f),singleLine=true)
            Column { listOf("AM","PM").forEach { FilterChip(selected=startAmPm==it,onClick={startAmPm=it},label={Text(it)}) } }
        }
        Divider()
        Text("Attendance Stop Time / Auto Absent",style=MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(stopHour,{stopHour=it.filter(Char::isDigit).take(2)},label={Text("Hour")},modifier=Modifier.weight(1f),singleLine=true)
            OutlinedTextField(stopMinute,{stopMinute=it.filter(Char::isDigit).take(2)},label={Text("Minute")},modifier=Modifier.weight(1f),singleLine=true)
            Column { listOf("AM","PM").forEach { FilterChip(selected=stopAmPm==it,onClick={stopAmPm=it},label={Text(it)}) } }
        }
        Text("Stop time ke baad jin students ki attendance mark nahi hui hogi, woh automatically Absent ho jayenge.",style=MaterialTheme.typography.bodySmall)
        Button(onClick={
            if(!validTime(startHour,startMinute) || !validTime(stopHour,stopMinute)) message="Hour 1–12 aur minute 00–59 enter karein."
            else if(minuteValue(startHour,startMinute,startAmPm)>=minuteValue(stopHour,stopMinute,stopAmPm)) message="Stop time, start time ke baad hona chahiye."
            else {
                prefs.edit()
                    .putInt("attendance_start_hour_12",startHour.toInt())
                    .putInt("attendance_start_minute",startMinute.toInt())
                    .putString("attendance_start_ampm",startAmPm)
                    .putInt("attendance_stop_hour_12",stopHour.toInt())
                    .putInt("attendance_stop_minute",stopMinute.toInt())
                    .putString("attendance_stop_ampm",stopAmPm)
                    .putInt("attendance_cutoff_hour",((stopHour.toInt()%12)+if(stopAmPm=="PM")12 else 0))
                    .putInt("attendance_cutoff_minute",stopMinute.toInt())
                    .apply()
                message="Attendance timings save ho gayi hain."
            }
        },modifier=Modifier.fillMaxWidth()) { Text("Save Attendance Timing") }
        if(message.isNotBlank()) Text(message,color=MaterialTheme.colorScheme.primary)
    } }
}
