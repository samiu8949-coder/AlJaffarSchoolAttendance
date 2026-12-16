package com.aljaffar.attendance

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.database.sqlite.SQLiteDatabase
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SchoolCalendarEvent(val id:Long,val day:String,val title:String,val kind:String)
data class AttendanceCorrectionRequest(val id:Long,val studentId:Long,val studentName:String,val grade:String,val day:String,val requestedStatus:String,val reason:String,val requestedBy:String,val createdAt:String)
data class AcademicSession(val id:Long,val name:String,val startDay:String,val endDay:String,val active:Boolean)
data class ParentMessageLog(val id:Long,val studentName:String,val phone:String,val message:String,val createdAt:String,val state:String)

private fun featureNow():String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.US).format(Date())

/** Idempotent schema bootstrap; safe for existing installations and fresh installs. */
fun SchoolDb.ensureSchoolFeatures() {
    val db=writableDatabase
    db.execSQL("CREATE TABLE IF NOT EXISTS school_calendar(id INTEGER PRIMARY KEY AUTOINCREMENT, day TEXT NOT NULL UNIQUE, title TEXT NOT NULL, kind TEXT NOT NULL DEFAULT 'HOLIDAY', created_at TEXT NOT NULL)")
    db.execSQL("CREATE TABLE IF NOT EXISTS school_config(config_key TEXT PRIMARY KEY, config_value TEXT NOT NULL)")
    db.execSQL("INSERT OR IGNORE INTO school_config(config_key,config_value) VALUES('weekly_off_iso_day','7')")
    db.execSQL("CREATE TABLE IF NOT EXISTS academic_sessions(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE, start_day TEXT NOT NULL, end_day TEXT NOT NULL, active INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL)")
    db.execSQL("CREATE TABLE IF NOT EXISTS student_session_history(id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER NOT NULL, session_id INTEGER NOT NULL, class_name TEXT NOT NULL, action TEXT NOT NULL, changed_at TEXT NOT NULL, FOREIGN KEY(student_id) REFERENCES students(id), FOREIGN KEY(session_id) REFERENCES academic_sessions(id))")
    db.execSQL("CREATE TABLE IF NOT EXISTS attendance_correction_requests(id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER NOT NULL, day TEXT NOT NULL, requested_status TEXT NOT NULL, reason TEXT NOT NULL, requested_by TEXT NOT NULL, created_at TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'PENDING', reviewed_by TEXT NOT NULL DEFAULT '', reviewed_at TEXT NOT NULL DEFAULT '', review_note TEXT NOT NULL DEFAULT '', FOREIGN KEY(student_id) REFERENCES students(id))")
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_correction_pending ON attendance_correction_requests(state,created_at)")
    ensureStudentLeaveSchema()
    db.execSQL("CREATE TABLE IF NOT EXISTS parent_message_log(id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER NOT NULL, student_name TEXT NOT NULL, phone TEXT NOT NULL, message TEXT NOT NULL, created_at TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'DRAFTED')")
}

fun SchoolDb.weeklyOffDay():Int {
    return readableDatabase.rawQuery("SELECT config_value FROM school_config WHERE config_key='weekly_off_iso_day'",null).use {
        if(it.moveToFirst()) it.getString(0).toIntOrNull()?.coerceIn(1,7) ?: 7 else 7
    }
}
fun SchoolDb.setWeeklyOffDay(day:Int) {
    if(day !in 1..7) return
    val v=ContentValues().apply { put("config_key","weekly_off_iso_day");put("config_value",day.toString()) }
    writableDatabase.insertWithOnConflict("school_config",null,v,SQLiteDatabase.CONFLICT_REPLACE)
}
fun SchoolDb.schoolCalendarEvents(from:String="",to:String=""):List<SchoolCalendarEvent> {
    val out=mutableListOf<SchoolCalendarEvent>()
    val sql=if(from.isBlank() || to.isBlank()) "SELECT id,day,title,kind FROM school_calendar ORDER BY day DESC"
        else "SELECT id,day,title,kind FROM school_calendar WHERE day>=? AND day<=? ORDER BY day"
    readableDatabase.rawQuery(sql,if(from.isBlank() || to.isBlank()) null else arrayOf(from,to)).use {
        while(it.moveToNext()) out.add(SchoolCalendarEvent(it.getLong(0),it.getString(1),it.getString(2),it.getString(3)))
    }
    return out
}
fun SchoolDb.saveSchoolCalendarEvent(day:String,title:String,kind:String):Boolean {
    if(!validSchoolDay(day) || title.isBlank() || kind !in setOf("HOLIDAY","VACATION","SPECIAL_CLOSED","WORKING_DAY")) return false
    val v=ContentValues().apply { put("day",day);put("title",title.trim());put("kind",kind);put("created_at",featureNow()) }
    return writableDatabase.insertWithOnConflict("school_calendar",null,v,SQLiteDatabase.CONFLICT_REPLACE)!=-1L
}
fun SchoolDb.deleteSchoolCalendarEvent(id:Long):Boolean = writableDatabase.delete("school_calendar","id=?",arrayOf(id.toString()))>0
fun validSchoolDay(day:String):Boolean = runCatching {
    val f=SimpleDateFormat("yyyy-MM-dd",Locale.US).apply { isLenient=false }
    f.parse(day)?.let { f.format(it)==day }==true
}.getOrDefault(false)
fun SchoolDb.isSchoolClosed(day:String):Boolean {
    if(!validSchoolDay(day)) return false
    val special=readableDatabase.rawQuery("SELECT kind FROM school_calendar WHERE day=?",arrayOf(day)).use {
        if(it.moveToFirst()) it.getString(0) else null
    }
    if(special=="WORKING_DAY") return false
    if(special!=null) return true
    val date=SimpleDateFormat("yyyy-MM-dd",Locale.US).apply { isLenient=false }.parse(day) ?: return false
    val iso=java.util.Calendar.getInstance().apply { time=date }.get(java.util.Calendar.DAY_OF_WEEK).let { if(it==java.util.Calendar.SUNDAY) 7 else it-1 }
    return iso==weeklyOffDay()
}

fun SchoolDb.academicSessions():List<AcademicSession> {
    val out=mutableListOf<AcademicSession>()
    readableDatabase.rawQuery("SELECT id,name,start_day,end_day,active FROM academic_sessions ORDER BY start_day DESC",null).use {
        while(it.moveToNext()) out.add(AcademicSession(it.getLong(0),it.getString(1),it.getString(2),it.getString(3),it.getInt(4)==1))
    }
    return out
}
fun SchoolDb.createAcademicSession(name:String,start:String,end:String):Boolean {
    if(name.isBlank() || !validSchoolDay(start) || !validSchoolDay(end) || start>end) return false
    val v=ContentValues().apply { put("name",name.trim());put("start_day",start);put("end_day",end);put("active",0);put("created_at",featureNow()) }
    return writableDatabase.insertWithOnConflict("academic_sessions",null,v,SQLiteDatabase.CONFLICT_IGNORE)!=-1L
}
fun SchoolDb.activateAcademicSession(id:Long):Boolean {
    val db=writableDatabase
    db.beginTransaction()
    return try {
        db.execSQL("UPDATE academic_sessions SET active=0")
        val changed=db.update("academic_sessions",ContentValues().apply { put("active",1) },"id=?",arrayOf(id.toString()))
        if(changed>0) db.setTransactionSuccessful()
        changed>0
    } finally { db.endTransaction() }
}
/** Promotion is audited per student and never changes historical attendance rows. */
fun SchoolDb.promoteStudents(sessionId:Long,studentIds:List<Long>,newClass:String):Int {
    if(sessionId<=0 || studentIds.isEmpty() || newClass.isBlank()) return 0
    val db=writableDatabase
    var count=0
    db.beginTransaction()
    try {
        studentIds.distinct().forEach { id ->
            val old=db.rawQuery("SELECT grade FROM students WHERE id=? AND active=1",arrayOf(id.toString())).use { if(it.moveToFirst()) it.getString(0) else null } ?: return@forEach
            val history=ContentValues().apply { put("student_id",id);put("session_id",sessionId);put("class_name",old);put("action","PROMOTED_TO:$newClass");put("changed_at",featureNow()) }
            if(db.insert("student_session_history",null,history)==-1L) return@forEach
            if(db.update("students",ContentValues().apply { put("grade",newClass.trim()) },"id=? AND active=1",arrayOf(id.toString()))>0) count++
        }
        db.setTransactionSuccessful()
    } finally { db.endTransaction() }
    return count
}
fun SchoolDb.studentClassHistory(studentId:Long):List<String> {
    val out=mutableListOf<String>()
    readableDatabase.rawQuery("SELECT h.class_name,h.action,h.changed_at,s.name FROM student_session_history h JOIN academic_sessions s ON s.id=h.session_id WHERE h.student_id=? ORDER BY h.changed_at DESC",arrayOf(studentId.toString())).use {
        while(it.moveToNext()) out.add("${it.getString(3)} • ${it.getString(0)} • ${it.getString(1)} • ${it.getString(2)}")
    }
    return out
}

fun SchoolDb.requestAttendanceCorrection(studentId:Long,day:String,status:String,reason:String,requestedBy:String):Boolean {
    if(studentId<=0 || !validSchoolDay(day) || status !in setOf("Present","Absent","Late") || reason.isBlank() || requestedBy.isBlank()) return false
    val exists=readableDatabase.rawQuery("SELECT 1 FROM attendance_correction_requests WHERE student_id=? AND day=? AND state='PENDING'",arrayOf(studentId.toString(),day)).use { it.moveToFirst() }
    if(exists) return false
    val v=ContentValues().apply { put("student_id",studentId);put("day",day);put("requested_status",status);put("reason",reason.trim());put("requested_by",requestedBy.trim());put("created_at",featureNow());put("state","PENDING") }
    return writableDatabase.insert("attendance_correction_requests",null,v)!=-1L
}
fun SchoolDb.pendingCorrectionRequests():List<AttendanceCorrectionRequest> {
    val out=mutableListOf<AttendanceCorrectionRequest>()
    readableDatabase.rawQuery("SELECT r.id,r.student_id,COALESCE(s.name,''),COALESCE(s.grade,''),r.day,r.requested_status,r.reason,r.requested_by,r.created_at FROM attendance_correction_requests r JOIN students s ON s.id=r.student_id WHERE r.state='PENDING' ORDER BY r.created_at",null).use {
        while(it.moveToNext()) out.add(AttendanceCorrectionRequest(it.getLong(0),it.getLong(1),it.getString(2),it.getString(3),it.getString(4),it.getString(5),it.getString(6),it.getString(7),it.getString(8)))
    }
    return out
}
fun SchoolDb.reviewCorrectionRequest(id:Long,approve:Boolean,reviewer:String,note:String=""):Boolean {
    if(id<=0 || reviewer.isBlank()) return false
    val db=writableDatabase
    val req=db.rawQuery("SELECT student_id,day,requested_status FROM attendance_correction_requests WHERE id=? AND state='PENDING'",arrayOf(id.toString())).use {
        if(it.moveToFirst()) Triple(it.getLong(0),it.getString(1),it.getString(2)) else null
    } ?: return false
    if(approve && !correctAttendanceForDate(req.first,req.second,req.third,"Admin")) return false
    val v=ContentValues().apply { put("state",if(approve) "APPROVED" else "REJECTED");put("reviewed_by",reviewer);put("reviewed_at",featureNow());put("review_note",note) }
    return db.update("attendance_correction_requests",v,"id=? AND state='PENDING'",arrayOf(id.toString()))>0
}
fun SchoolDb.logParentMessage(student:Student,message:String):Boolean {
    if(student.id<=0 || student.phone.isBlank() || message.isBlank()) return false
    val v=ContentValues().apply { put("student_id",student.id);put("student_name",student.name);put("phone",student.phone);put("message",message);put("created_at",featureNow());put("state","DRAFTED") }
    return writableDatabase.insert("parent_message_log",null,v)!=-1L
}
fun SchoolDb.parentMessageHistory(limit:Int=100):List<ParentMessageLog> {
    val out=mutableListOf<ParentMessageLog>()
    readableDatabase.rawQuery("SELECT id,student_name,phone,message,created_at,state FROM parent_message_log ORDER BY id DESC LIMIT ?",arrayOf(limit.coerceIn(1,500).toString())).use {
        while(it.moveToNext()) out.add(ParentMessageLog(it.getLong(0),it.getString(1),it.getString(2),it.getString(3),it.getString(4),it.getString(5)))
    }
    return out
}
/** Records a staff-confirmed send only after the staff member has sent the SMS externally. */
fun SchoolDb.confirmParentMessageSent(messageId:Long):Boolean {
    if(messageId<=0L) return false
    val values=ContentValues().apply { put("state","SENT_CONFIRMED") }
    return writableDatabase.update("parent_message_log",values,"id=? AND state='DRAFTED'",arrayOf(messageId.toString()))==1
}

@Composable
fun SchoolCalendarPage(db:SchoolDb,onChange:()->Unit) {
    var day by remember { mutableStateOf(SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date())) }
    var title by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("HOLIDAY") }
    var offDay by remember { mutableIntStateOf(db.weeklyOffDay()) }
    var note by remember { mutableStateOf("") }
    val events=remember { mutableStateListOf<SchoolCalendarEvent>().also { it.addAll(db.schoolCalendarEvents()) } }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("School Calendar & Holidays",fontSize=21.sp,fontWeight=FontWeight.Bold)
        Text("Closed days are excluded from automatic absent marking. Sunday is the default weekly off day; Admin can change it.")
        Text("Weekly off day")
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            listOf("Mon","Tue","Wed","Thu","Fri","Sat","Sun").forEachIndexed { i,label ->
                FilterChip(selected=offDay==i+1,onClick={offDay=i+1;db.setWeeklyOffDay(offDay);note="Weekly off day updated."},label={Text(label)})
            }
        }
        OutlinedTextField(day,{day=it},label={Text("Date (YYYY-MM-DD)")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(title,{title=it},label={Text("Holiday / event name")},modifier=Modifier.fillMaxWidth())
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            listOf("HOLIDAY","VACATION","SPECIAL_CLOSED","WORKING_DAY").forEach { value ->
                FilterChip(selected=kind==value,onClick={kind=value},label={Text(value.replace("_"," "))})
            }
        }
        Button(onClick={
            if(db.saveSchoolCalendarEvent(day,title,kind)) {
                events.clear();events.addAll(db.schoolCalendarEvents());title="";note="Calendar event saved.";onChange()
            } else note="Invalid date/title or this date already has a calendar entry."
        },modifier=Modifier.fillMaxWidth()) { Text("Save Calendar Event") }
        if(note.isNotBlank()) Text(note,color=MaterialTheme.colorScheme.primary)
        Text("Saved dates",fontWeight=FontWeight.Bold)
        LazyColumn(verticalArrangement=Arrangement.spacedBy(6.dp),modifier=Modifier.weight(1f,false)) {
            items(events,key={it.id}) { event ->
                Card { Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(event.day,fontWeight=FontWeight.Bold);Text(event.title);Text(event.kind,fontSize=11.sp) }
                    IconButton(onClick={db.deleteSchoolCalendarEvent(event.id);events.remove(event);onChange()}) { Icon(Icons.Default.Delete,"Delete event") }
                } }
            }
        }
    }
}

@Composable
fun AttendanceCorrectionApprovalPage(db:SchoolDb,onChange:()->Unit) {
    var note by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    val requests=remember(refresh) { db.pendingCorrectionRequests() }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Attendance Correction Approvals",fontSize=21.sp,fontWeight=FontWeight.Bold)
        Text("Only Admin can approve or reject teacher correction requests. Approved changes are added to the attendance audit.")
        OutlinedTextField(note,{note=it},label={Text("Optional review note")},modifier=Modifier.fillMaxWidth())
        if(requests.isEmpty()) Text("No pending correction requests.")
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(requests,key={it.id}) { request ->
                Card { Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(request.studentName,fontWeight=FontWeight.Bold)
                    Text("${request.grade} • ${request.day} • ${request.requestedStatus}")
                    Text("Requested by: ${request.requestedBy}")
                    Text("Reason: ${request.reason}")
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Button(onClick={
                            if(db.reviewCorrectionRequest(request.id,true,"Admin",note)) { note="";refresh++;onChange() }
                        },modifier=Modifier.weight(1f)) { Text("Approve") }
                        OutlinedButton(onClick={
                            if(db.reviewCorrectionRequest(request.id,false,"Admin",note)) { note="";refresh++;onChange() }
                        },modifier=Modifier.weight(1f)) { Text("Reject") }
                    }
                } }
            }
        }
    }
}

@Composable
fun AcademicSessionPage(db:SchoolDb,onChange:()->Unit) {
    var name by remember { mutableStateOf("") }
    var start by remember { mutableStateOf(SimpleDateFormat("yyyy",Locale.US).format(Date())+"-04-01") }
    var end by remember { mutableStateOf((SimpleDateFormat("yyyy",Locale.US).format(Date()).toIntOrNull()?.plus(1) ?: 2027).toString()+"-03-31") }
    var selectedSession by remember { mutableLongStateOf(-1L) }
    var selectedClass by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    val sessions=remember(refresh) { db.academicSessions() }
    val students=remember(query,refresh) { db.students().filter { query.isBlank() || it.name.contains(query,true) || it.reg.contains(query,true) } }
    val selectedIds=remember { mutableStateListOf<Long>() }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Academic Sessions & Class Promotion",fontSize=21.sp,fontWeight=FontWeight.Bold)
        OutlinedTextField(name,{name=it},label={Text("Session name (e.g. 2027)")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(start,{start=it},label={Text("Start date YYYY-MM-DD")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(end,{end=it},label={Text("End date YYYY-MM-DD")},modifier=Modifier.fillMaxWidth())
        Button(onClick={if(db.createAcademicSession(name,start,end)){name="";feedback="Academic session created.";refresh++}else feedback="Check session name and dates."},modifier=Modifier.fillMaxWidth()) { Text("Create Session") }
        sessions.forEach { session ->
            Card { Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(session.name,fontWeight=FontWeight.Bold);Text("${session.startDay} to ${session.endDay}"+if(session.active) " • ACTIVE" else "") }
                TextButton(onClick={if(db.activateAcademicSession(session.id)){selectedSession=session.id;feedback="Active session updated.";refresh++}}) { Text(if(session.active) "Active" else "Set Active") }
            } }
        }
        Divider()
        Text("Promote selected students",fontWeight=FontWeight.Bold)
        Text("Promotion changes the current class only. Previous attendance and class-history entries are retained.")
        OutlinedTextField(query,{query=it},label={Text("Search student")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(selectedClass,{selectedClass=it},label={Text("New class / grade")},modifier=Modifier.fillMaxWidth())
        Text("${selectedIds.size} student(s) selected")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            TextButton(onClick={selectedIds.clear();selectedIds.addAll(students.map{it.id})}) { Text("Select shown") }
            TextButton(onClick={selectedIds.clear()}) { Text("Clear") }
        }
        LazyColumn(modifier=Modifier.heightIn(max=260.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            items(students,key={it.id}) { student ->
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(checked=selectedIds.contains(student.id),onCheckedChange={checked->if(checked) selectedIds.add(student.id) else selectedIds.remove(student.id)})
                    Text("${student.name} • ${student.grade}",modifier=Modifier.weight(1f))
                }
            }
        }
        Button(onClick={
            val count=db.promoteStudents(selectedSession,selectedIds.toList(),selectedClass)
            feedback=if(count>0) "$count student(s) promoted. Previous attendance retained." else "Select an academic session, students and a new class."
            if(count>0){selectedIds.clear();refresh++;onChange()}
        },modifier=Modifier.fillMaxWidth()) { Text("Promote Selected Students") }
        if(feedback.isNotBlank()) Text(feedback,color=MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun AttendanceAnalyticsPage(db:SchoolDb) {
    var from by remember { mutableStateOf(SimpleDateFormat("yyyy-MM-01",Locale.US).format(Date())) }
    var to by remember { mutableStateOf(SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date())) }
    var refresh by remember { mutableIntStateOf(0) }
    val classes=remember(from,to,refresh) { db.classAttendanceSummary(from,to) }
    val students=remember(from,to,refresh) { db.studentAttendanceSummary(from,to).sortedBy { it.percentage }.take(15) }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Attendance Analytics Dashboard",fontSize=21.sp,fontWeight=FontWeight.Bold)
        OutlinedTextField(from,{from=it;refresh++},label={Text("From YYYY-MM-DD")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(to,{to=it;refresh++},label={Text("To YYYY-MM-DD")},modifier=Modifier.fillMaxWidth())
        val totalPresent=classes.sumOf{it.present};val totalLate=classes.sumOf{it.late};val totalAbsent=classes.sumOf{it.absent}
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            AssistChip(onClick={},label={Text("Present $totalPresent")})
            AssistChip(onClick={},label={Text("Late $totalLate")})
            AssistChip(onClick={},label={Text("Absent $totalAbsent")})
        }
        Text("Class comparison",fontWeight=FontWeight.Bold)
        LazyColumn(modifier=Modifier.weight(1f,false),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(classes,key={it.grade}) { item ->
                Card { Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Row { Text(item.grade,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f));Text(String.format(Locale.US,"%.1f%%",item.rate)) }
                    LinearProgressIndicator(progress={ (item.rate/100.0).toFloat().coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                    Text("${item.totalStudents} students • P ${item.present} • L ${item.late} • A ${item.absent}",fontSize=12.sp)
                } }
            }
            item { Text("Students needing attention (lowest attendance)",fontWeight=FontWeight.Bold) }
            items(students,key={it.studentId}) { item ->
                ListItem(headlineContent={Text(item.studentName)},supportingContent={Text("${item.grade} • ${item.present} present • ${item.absent} absent • ${item.late} late")},trailingContent={Text(String.format(Locale.US,"%.0f%%",item.percentage),color=if(item.percentage<75) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)})
            }
        }
    }
}

@Composable
fun StudentProfilesPage(db:SchoolDb) {
    var query by remember { mutableStateOf("") }
    var selectedId by remember { mutableLongStateOf(-1L) }
    var refresh by remember { mutableIntStateOf(0) }
    val students=remember(query,refresh) { db.students().filter { query.isBlank() || it.name.contains(query,true) || it.reg.contains(query,true) || it.grade.contains(query,true) } }
    val selected=students.firstOrNull{it.id==selectedId}
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Student Profiles & History",fontSize=21.sp,fontWeight=FontWeight.Bold)
        OutlinedTextField(query,{query=it},label={Text("Search name, registration or class")},modifier=Modifier.fillMaxWidth())
        if(selected==null) {
            LazyColumn(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                items(students,key={it.id}) { student ->
                    Card(onClick={selectedId=student.id}) { ListItem(headlineContent={Text(student.name)},supportingContent={Text("${student.grade} • ${student.reg}")},trailingContent={Icon(Icons.Default.ChevronRight,null)}) }
                }
            }
        } else {
            TextButton(onClick={selectedId=-1L}) { Icon(Icons.Default.ArrowBack,null);Text("Back to students") }
            Text(selected.name,fontSize=20.sp,fontWeight=FontWeight.Bold)
            Text("Registration: ${selected.reg}")
            Text("Father / Guardian: ${selected.father}")
            Text("Class: ${selected.grade}")
            Text("Parent contact: ${selected.phone}")
            val summary=remember(selectedId,refresh) { db.studentAttendanceSummary("2000-01-01","2100-12-31").firstOrNull{it.studentId==selectedId} }
            if(summary!=null) {
                Text("Attendance: ${summary.percentage.toInt()}% • Present ${summary.present} • Late ${summary.late} • Absent ${summary.absent}")
                LinearProgressIndicator(progress={ (summary.percentage/100.0).toFloat().coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
            }
            Text("Class promotion history",fontWeight=FontWeight.Bold)
            val history=remember(selectedId,refresh) { db.studentClassHistory(selectedId) }
            if(history.isEmpty()) Text("No class-promotion history recorded yet.")
            history.forEach { Text(it,fontSize=12.sp) }
        }
    }
}

@Composable
fun ParentNotificationCenterPage(db:SchoolDb) {
    val context=LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var feedback by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var selectedToConfirm by remember { mutableLongStateOf(-1L) }
    val history=remember(refresh) { db.parentMessageHistory(300) }
    val filtered=remember(history,query) {
        history.filter { query.isBlank() || it.studentName.contains(query,true) || it.phone.contains(query,true) || it.state.contains(query,true) }
    }
    val absent=remember(refresh) { db.students().filter { it.phone.isNotBlank() && db.status(it.id)=="Absent" } }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Parent SMS Communication History",fontSize=21.sp,fontWeight=FontWeight.Bold)
        Text("Each parent message is saved separately. Open the phone SMS app, review and send it yourself. Delivery is not automatically verified.")
        Button(onClick={
            var saved=0
            absent.forEach { student ->
                val msg="AL JAFFAR PUBLIC SCHOOL: ${student.name} is marked ABSENT today. Please contact the school if this is unexpected."
                if(db.logParentMessage(student,msg)) saved++
            }
            feedback="$saved individual absent-parent SMS draft(s) saved. Open each draft below to review and send."
            refresh++
        },enabled=absent.isNotEmpty(),modifier=Modifier.fillMaxWidth()) {
            Text("Create absent-parent drafts (${absent.size})")
        }
        OutlinedTextField(query,{query=it},label={Text("Search parent, phone or status")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        if(feedback.isNotBlank()) Text(feedback,color=MaterialTheme.colorScheme.primary,fontSize=12.sp)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("Message history",fontWeight=FontWeight.Bold)
            Text("${filtered.size} records",fontSize=11.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if(filtered.isEmpty()) Text("No matching parent messages.")
        LazyColumn(verticalArrangement=Arrangement.spacedBy(6.dp),modifier=Modifier.weight(1f,false)) {
            items(filtered,key={it.id}) { item ->
                Card { Column(Modifier.fillMaxWidth().padding(10.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.studentName,fontWeight=FontWeight.Bold)
                            Text(item.phone,fontSize=12.sp)
                        }
                        AssistChip(onClick={},label={Text(if(item.state=="SENT_CONFIRMED") "Staff confirmed sent" else "Draft")})
                    }
                    Text(item.message,fontSize=12.sp)
                    Text(item.createdAt,fontSize=10.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    if(item.state=="DRAFTED") {
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick={
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_SENDTO,Uri.parse("smsto:"+item.phone.trim())).putExtra("sms_body",item.message))
                                }.onFailure { Toast.makeText(context,"Could not open the SMS app.",Toast.LENGTH_SHORT).show() }
                            },modifier=Modifier.weight(1f)) { Icon(Icons.Default.Message,null);Text("Open SMS") }
                            Button(onClick={selectedToConfirm=item.id},modifier=Modifier.weight(1f)) { Text("Mark sent") }
                        }
                    } else {
                        Text("Marked sent by staff • delivery receipt not available",fontSize=11.sp,color=MaterialTheme.colorScheme.primary)
                    }
                } }
            }
        }
    }
    if(selectedToConfirm>0L) {
        AlertDialog(
            onDismissRequest={selectedToConfirm=-1L},
            title={Text("Confirm SMS was sent?")},
            text={Text("Only confirm if you already pressed Send in your messaging app. This records a staff confirmation; it does not verify delivery by the mobile network.")},
            confirmButton={
                TextButton(onClick={
                    if(db.confirmParentMessageSent(selectedToConfirm)) {
                        feedback="Message marked as sent by staff."
                        refresh++
                    } else feedback="This draft could not be updated. Refresh and try again."
                    selectedToConfirm=-1L
                }) { Text("Yes, sent") }
            },
            dismissButton={TextButton(onClick={selectedToConfirm=-1L}) { Text("Cancel")}}
        )
    }
}

@Composable
fun TeacherCorrectionRequestPage(db:SchoolDb,teacherId:Long) {
    var search by remember { mutableStateOf("") }
    var selectedId by remember { mutableLongStateOf(-1L) }
    var day by remember { mutableStateOf(SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date())) }
    var status by remember { mutableStateOf("Present") }
    var reason by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    val students=remember(search,teacherId,refresh) { db.studentsForTeacher(teacherId).filter { search.isBlank() || it.name.contains(search,true) || it.reg.contains(search,true) } }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Request Attendance Correction",fontSize=21.sp,fontWeight=FontWeight.Bold)
        Text("Teacher requests are limited to your assigned class. Admin must approve before the attendance record changes.")
        OutlinedTextField(search,{search=it;selectedId=-1L},label={Text("Find student")},modifier=Modifier.fillMaxWidth())
        students.take(8).forEach { student ->
            TextButton(onClick={selectedId=student.id;search=student.name},modifier=Modifier.fillMaxWidth()) { Text("${student.name} • ${student.grade} • ${student.reg}") }
        }
        OutlinedTextField(day,{day=it},label={Text("Attendance date YYYY-MM-DD")},modifier=Modifier.fillMaxWidth())
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            listOf("Present","Absent","Late").forEach { value -> FilterChip(selected=status==value,onClick={status=value},label={Text(value)}) }
        }
        OutlinedTextField(reason,{reason=it},label={Text("Reason for correction")},modifier=Modifier.fillMaxWidth(),minLines=2)
        Button(onClick={
            val ok=db.requestAttendanceCorrection(selectedId,day,status,reason,"Teacher #$teacherId")
            feedback=if(ok) "Correction request sent to Admin for approval." else "Select a student, enter a valid date and reason. A pending request may already exist."
            if(ok){reason="";refresh++}
        },enabled=selectedId>0 && reason.isNotBlank(),modifier=Modifier.fillMaxWidth()) { Text("Submit for Admin Approval") }
        if(feedback.isNotBlank()) Text(feedback,color=MaterialTheme.colorScheme.primary)
    }
}
