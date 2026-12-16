@file:OptIn(ExperimentalMaterial3Api::class)

package com.aljaffar.attendance

import android.graphics.BitmapFactory
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Calendar
import java.util.Locale
import com.google.firebase.auth.FirebaseAuth
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.BackoffPolicy
import androidx.work.WorkManager
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

private val Blue = Color(0xFF0754C8)
private val LightBlue = Color(0xFFEAF2FF)
private val Green = Color(0xFF20A96B)
private val Orange = Color(0xFFFF9F1C)
private val Purple = Color(0xFF7954E8)

/**
 * Request an immediate, network-constrained cloud reconciliation after a local
 * school-data change. The worker re-checks Firebase claims and branch policy;
 * this request never bypasses cloud opt-in or tenant authorization.
 */
internal fun requestSchoolCloudSync(context: Context) {
    val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    val manager=WorkManager.getInstance(context.applicationContext)
    SchoolBranchRegistry.all(context.applicationContext).forEach { branch ->
        val periodic=PeriodicWorkRequestBuilder<CloudAttendanceSyncWorker>(15,TimeUnit.MINUTES)
            .setInputData(androidx.work.workDataOf("branch_id" to branch.id))
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
        manager.enqueueUniquePeriodicWork(
            "aljaffar_cloud_attendance_sync_"+branch.id,
            ExistingPeriodicWorkPolicy.KEEP,
            periodic
        )
        val request=OneTimeWorkRequestBuilder<CloudAttendanceSyncWorker>()
            .setInputData(androidx.work.workDataOf("branch_id" to branch.id))
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
        manager.enqueueUniqueWork("aljaffar_cloud_attendance_sync_now_"+branch.id,androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE,request)
    }
}

private fun recoverInterruptedSchoolRestore(context: android.content.Context, databaseName:String="aljaffar_school.db", photoDirectoryName:String="school_photos", recoveryFolder:String="restore_recovery") {
    val cache=context.cacheDir
    val recoveryDir=java.io.File(context.filesDir,recoveryFolder)
    val marker=java.io.File(recoveryDir,"restore_in_progress.flag")
    val markerTemp=java.io.File(recoveryDir,"restore_in_progress.tmp")
    val previous=java.io.File(recoveryDir,"before_restore.db")
    val previousPhotos=java.io.File(recoveryDir,"before_restore_photos")
    if(marker.exists()) {
        val flags=marker.readLines().mapNotNull { line ->
            val split=line.split("=",limit=2)
            if(split.size==2) split[0] to split[1] else null
        }.toMap()
        val live=context.getDatabasePath(databaseName)
        val livePhotos=java.io.File(context.filesDir,photoDirectoryName)
        val databaseFlag=flags["databaseExists"]
        val photosFlag=flags["photosExist"]
        require((databaseFlag=="true" || databaseFlag=="false") &&
            (photosFlag=="true" || photosFlag=="false")) {
            "Interrupted restore marker is incomplete. Preserve app data and contact support."
        }
        val hadDatabase=flags["databaseExists"]=="true"
        val hadPhotos=flags["photosExist"]=="true"
        if(hadDatabase) require(previous.isFile && previous.length()>0L) {
            "Interrupted restore detected, but the previous database recovery copy is missing. Preserve app cache and contact support."
        }
        if(hadPhotos) require(previousPhotos.exists()) {
            "Interrupted restore detected, but the previous photo recovery copy is missing. Preserve app cache and contact support."
        }
        // Discard any partial WAL/SHM sidecars from the interrupted restore before
        // putting the known-good database snapshot back in place.
        java.io.File(live.path+"-wal").delete()
        java.io.File(live.path+"-shm").delete()
        if(hadDatabase) previous.copyTo(live,overwrite=true) else live.delete()
        if(hadPhotos) {
            livePhotos.deleteRecursively()
            previousPhotos.copyRecursively(livePhotos,overwrite=true)
        } else livePhotos.deleteRecursively()
        require(!marker.exists() || marker.delete()) { "Could not clear the interrupted restore recovery marker." }
    }
    // Remove stale staging data only after any interrupted restore has been rolled back.
    markerTemp.delete()
    previous.delete()
    previousPhotos.deleteRecursively()
    java.io.File(cache,"restore_check.db").delete()
    java.io.File(cache,"restore_validation").deleteRecursively()
    java.io.File(cache,"restore_apply").deleteRecursively()
    if(recoveryDir.exists() && recoveryDir.list()?.isEmpty()==true) recoveryDir.delete()
}

private fun pakistanDateTime(pattern:String, locale:Locale=Locale.US):String {
    // Android 13+ exposes the system network-synchronized clock. If it is
    // unavailable/offline, fall back to the device clock, always in Pakistan time.
    val instant=if(android.os.Build.VERSION.SDK_INT>=33) {
        runCatching { java.time.Instant.now(android.os.SystemClock.currentNetworkTimeClock()) }
            .getOrElse { java.time.Instant.now() }
    } else java.time.Instant.now()
    return SimpleDateFormat(pattern,locale).apply {
        timeZone=java.util.TimeZone.getTimeZone("Asia/Karachi")
    }.format(Date.from(instant))
}

class MainActivity : ComponentActivity() {
    private val sessionPrefs by lazy { getSharedPreferences("school_session_security", MODE_PRIVATE) }
    override fun onStop() {
        if(sessionPrefs.getBoolean("session_active",false)) {
            sessionPrefs.edit().putLong("backgrounded_at",System.currentTimeMillis()).apply()
        }
        super.onStop()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            val notificationPrefs = getSharedPreferences("school_notification_settings", MODE_PRIVATE)
            if (!notificationPrefs.getBoolean("notification_permission_requested", false)) {
                notificationPrefs.edit().putBoolean("notification_permission_requested", true).apply()
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 701)
            }
        }
        val recoveryError=runCatching { SchoolBranchRegistry.all(this).forEach { branch -> recoverInterruptedSchoolRestore(this,branch.databaseName,if(branch.id=="main") "school_photos" else "school_photos_${branch.id}",if(branch.id=="main") "restore_recovery" else "restore_recovery_${branch.id}") } }.exceptionOrNull()
        if(recoveryError!=null) {
            setContent {
                MaterialTheme {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().padding(24.dp),verticalArrangement=Arrangement.Center) {
                            Text("School data recovery needs attention",fontSize=22.sp,fontWeight=FontWeight.Bold,color=Color.Red)
                            Spacer(Modifier.height(12.dp))
                            Text(recoveryError.localizedMessage ?: "Recovery files were preserved. Do not clear app storage or reinstall the app.")
                            Text("Please contact the project administrator and preserve this device's app data.",modifier=Modifier.padding(top=12.dp))
                        }
                    }
                }
            }
            return
        }
        val db = SchoolDb(this)
        db.ensureSchoolFeatures()
        val cutoffWork = PeriodicWorkRequestBuilder<AttendanceCutoffWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "aljaffar_daily_attendance_cutoff",
            ExistingPeriodicWorkPolicy.KEEP,
            cutoffWork
        )
        val cloudConstraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        SchoolBranchRegistry.all(this).forEach { branch ->
            val cloudPeriodic=PeriodicWorkRequestBuilder<CloudAttendanceSyncWorker>(15,TimeUnit.MINUTES)
                .setInputData(androidx.work.workDataOf("branch_id" to branch.id))
                .setConstraints(cloudConstraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
            WorkManager.getInstance(this).enqueueUniquePeriodicWork("aljaffar_cloud_attendance_sync_"+branch.id,ExistingPeriodicWorkPolicy.KEEP,cloudPeriodic)
            val cloudNow=OneTimeWorkRequestBuilder<CloudAttendanceSyncWorker>()
                .setInputData(androidx.work.workDataOf("branch_id" to branch.id))
                .setConstraints(cloudConstraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
            WorkManager.getInstance(this).enqueueUniqueWork("aljaffar_cloud_attendance_sync_now_"+branch.id,androidx.work.ExistingWorkPolicy.KEEP,cloudNow)
        }
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                SchoolDatabaseLock.acquire(this@MainActivity).use {
                    db.legacyPhotoUris().forEach { (table, id, rawUri) ->
                        runCatching {
                            val copied = copyPhotoToAppStorage(this@MainActivity, Uri.parse(rawUri))
                            db.updatePhotoUri(table, id, copied)
                        }
                    }
                    db.cleanupOrphanedPhotoFiles()
                }
            }
        }
        setContent { MaterialTheme { SchoolApp(db) } }
    }
}

data class Student(val id: Long, val reg: String, val name: String, val father: String, val bform: String, val grade: String, val phone: String, val photoUri:String="")
data class Teacher(val id: Long, val name: String, val father: String, val cnic: String, val qualification: String, val grade: String, val photoUri:String="", val firebaseUid:String="", val loginUsername:String="")
private fun copyPhotoToAppStorage(context: android.content.Context, source: Uri, branchId:String="main"): String {
    val folder=if(branchId=="main") "school_photos" else "school_photos_$branchId"
    val directory=java.io.File(context.filesDir,folder).apply {
        if (!exists() && !mkdirs()) error("Photo storage folder nahi ban saka.")
    }
    val mime=runCatching { context.contentResolver.getType(source) }.getOrNull().orEmpty()
    val extensionFromName=runCatching {
        val name=android.provider.OpenableColumns.DISPLAY_NAME
        context.contentResolver.query(source,arrayOf(name),null,null,null)?.use { cursor ->
            if(cursor.moveToFirst()) cursor.getString(0)?.substringAfterLast('.', "")?.lowercase().orEmpty() else ""
        }
    }.getOrDefault("")
    val subtype=mime.substringAfter("/", "").lowercase()
    val safeExtension: String = (if(subtype.matches(Regex("[a-z0-9]{1,8}"))) subtype else extensionFromName).orEmpty()
    val extension=if(safeExtension.matches(Regex("[a-z0-9]{1,8}"))) ".$safeExtension" else ".img"
    val id=java.util.UUID.randomUUID().toString()
    val temporary=java.io.File(directory,".$id.tmp")
    val target=java.io.File(directory,"photo_$id$extension")
    try {
        val input=context.contentResolver.openInputStream(source) ?: error("Photo file read nahi ho saki.")
        input.use { stream ->
            temporary.outputStream().use { output ->
                val buffer=ByteArray(8192)
                var total=0L
                while(true) {
                    val count=stream.read(buffer)
                    if(count<0) break
                    total+=count
                    require(total<=10L*1024*1024) { "Photo 10 MB se chhoti honi chahiye." }
                    output.write(buffer,0,count)
                }
            }
        }
        if(temporary.length()<=0L) error("Photo file khali hai.")
        // Reject non-image or corrupt files before saving a URI into the student/teacher row.
        val imageBounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(temporary.absolutePath,imageBounds)
        if(imageBounds.outWidth<=0 || imageBounds.outHeight<=0) error("Selected file valid image nahi hai. JPG ya PNG photo select karein.")
        if(imageBounds.outWidth>12000 || imageBounds.outHeight>12000) error("Photo dimensions bohat bari hain. Chhoti image select karein.")
        if(!temporary.renameTo(target)) error("Photo storage mein save nahi ho saki.")
        val savedUri=Uri.fromFile(target).toString()
        // Read-after-write check prevents storing a broken photo reference.
        val savedFile=java.io.File(target.absolutePath)
        if(!savedFile.isFile || savedFile.length()<=0L) error("Saved photo verify nahi ho saki.")
        return savedUri
    } catch(error:Exception) {
        temporary.delete()
        target.delete()
        throw error
    }
}

data class AttendanceRecord(val studentName:String, val fatherName:String, val grade:String, val day:String, val status:String, val markedAt:String)
data class AttendanceAuditRecord(val studentName:String,val day:String,val oldStatus:String,val newStatus:String,val changedAt:String,val actorRole:String,val teacherName:String)
data class AttendanceConflict(val id:Long,val studentId:Long,val registrationNumber:String,val studentName:String,val grade:String,val day:String,val localStatus:String,val localMarkedAt:String,val cloudStatus:String,val cloudMarkedAt:String,val cloudUpdatedBy:String,val detectedAt:String)
data class TeacherAttendanceSummary(val teacherId:Long,val teacherName:String,val changes:Int,val present:Int,val absent:Int,val late:Int)
data class ClassAttendanceSummary(val grade:String,val totalStudents:Int,val markedStudents:Int,val present:Int,val absent:Int,val late:Int) { val rate:Double get()=if(present+absent+late==0) 0.0 else (present+late)*100.0/(present+absent+late) }
data class StudentDayAttendance(val day:Int,val status:String)
data class StudentAttendanceSummary(val studentId:Long,val studentName:String,val fatherName:String,val grade:String,val markedDays:Int,val present:Int,val absent:Int,val late:Int) { val percentage:Double get() = if(markedDays==0) 0.0 else (present+late)*100.0/markedDays }

class SchoolDb(ctx: Context, val branchId:String="main", val dbFileName:String=if(branchId=="main") "aljaffar_school.db" else "aljaffar_branch_$branchId.db") : SQLiteOpenHelper(ctx.applicationContext, dbFileName, null, 22) {
    private val context: Context = ctx.applicationContext
    val photoDirectoryName:String = if(branchId=="main") "school_photos" else "school_photos_$branchId"
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        // PRAGMA secure_delete may return a result row on Android SQLite builds.
        // Read it through rawQuery rather than execSQL to avoid a startup crash.
        db.rawQuery("PRAGMA secure_delete=ON", null).use { cursor ->
            while (cursor.moveToNext()) {
                // Consume any returned status row.
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE students(id INTEGER PRIMARY KEY AUTOINCREMENT, reg TEXT, name TEXT, father TEXT, bform TEXT, grade TEXT, phone TEXT, active INTEGER NOT NULL DEFAULT 1, photo_uri TEXT)")
        db.execSQL("CREATE TABLE teachers(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, father TEXT, cnic TEXT UNIQUE, qualification TEXT, grade TEXT, username TEXT, password TEXT, password_change_required INTEGER NOT NULL DEFAULT 0, firebase_uid TEXT UNIQUE, photo_uri TEXT)")
        db.execSQL("CREATE TABLE attendance(id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER, day TEXT, status TEXT, marked_at TEXT, UNIQUE(student_id,day))")
        db.execSQL("CREATE TABLE teacher_permissions(teacher_id INTEGER PRIMARY KEY, attendance INTEGER NOT NULL DEFAULT 1, students INTEGER NOT NULL DEFAULT 0, reports INTEGER NOT NULL DEFAULT 0, sms INTEGER NOT NULL DEFAULT 0, teacher_manage INTEGER NOT NULL DEFAULT 0, FOREIGN KEY(teacher_id) REFERENCES teachers(id) ON DELETE CASCADE)")
        db.execSQL("CREATE TABLE attendance_audit(id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER, student_name TEXT, day TEXT, old_status TEXT, new_status TEXT, changed_at TEXT, actor_role TEXT, teacher_id INTEGER)")
        db.execSQL("CREATE TABLE admin_action_audit(id INTEGER PRIMARY KEY AUTOINCREMENT, action TEXT NOT NULL, target_type TEXT NOT NULL, target_id TEXT NOT NULL, detail TEXT NOT NULL DEFAULT '', actor_role TEXT NOT NULL DEFAULT 'Admin', changed_at TEXT NOT NULL)")
        db.execSQL("CREATE TABLE session_activity(id INTEGER PRIMARY KEY AUTOINCREMENT, event TEXT NOT NULL, actor_role TEXT NOT NULL, username TEXT NOT NULL DEFAULT '', detail TEXT NOT NULL DEFAULT '', changed_at TEXT NOT NULL)")
        db.execSQL("CREATE TABLE face_templates(student_id INTEGER PRIMARY KEY, iv BLOB NOT NULL, encrypted_embedding BLOB NOT NULL, created_at TEXT NOT NULL, FOREIGN KEY(student_id) REFERENCES students(id))")
        db.execSQL("CREATE TABLE face_consent(student_id INTEGER PRIMARY KEY, guardian_name TEXT NOT NULL, consent_method TEXT NOT NULL, consent_reference TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'GRANTED', consented_at TEXT NOT NULL, updated_at TEXT NOT NULL, FOREIGN KEY(student_id) REFERENCES students(id))")
        db.execSQL("CREATE TABLE sync_outbox(id INTEGER PRIMARY KEY AUTOINCREMENT, entity_type TEXT NOT NULL, entity_key TEXT NOT NULL UNIQUE, student_id INTEGER NOT NULL, day TEXT NOT NULL, status TEXT NOT NULL, marked_at TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'PENDING', attempts INTEGER NOT NULL DEFAULT 0, last_error TEXT NOT NULL DEFAULT '', created_at TEXT NOT NULL)")
        db.execSQL("CREATE TABLE cloud_student_sync(student_id INTEGER PRIMARY KEY, fingerprint TEXT NOT NULL, registration_number TEXT NOT NULL, synced_at TEXT NOT NULL)")
        db.execSQL("CREATE TABLE attendance_conflicts(id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER NOT NULL, day TEXT NOT NULL, local_status TEXT NOT NULL, local_marked_at TEXT NOT NULL, cloud_status TEXT NOT NULL, cloud_marked_at TEXT NOT NULL, cloud_updated_by TEXT NOT NULL DEFAULT '', detected_at TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'PENDING', resolution TEXT NOT NULL DEFAULT '', resolved_at TEXT NOT NULL DEFAULT '', resolved_by TEXT NOT NULL DEFAULT '', cloud_published INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_attendance_conflict_pending ON attendance_conflicts(student_id,day) WHERE state='PENDING'")
        db.execSQL("CREATE TABLE IF NOT EXISTS session_activity(id INTEGER PRIMARY KEY AUTOINCREMENT, event TEXT NOT NULL, actor_role TEXT NOT NULL, username TEXT NOT NULL DEFAULT '', detail TEXT NOT NULL DEFAULT '', changed_at TEXT NOT NULL)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_teachers_firebase_uid ON teachers(firebase_uid) WHERE firebase_uid IS NOT NULL AND trim(firebase_uid)<>''")
        createSchoolPerformanceIndexes(db)
    }
    private fun createSchoolPerformanceIndexes(db: SQLiteDatabase) {
        // Active roster and class-filtered directory ordering.
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_students_active_name ON students(active,name COLLATE NOCASE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_students_active_grade_name ON students(active,grade COLLATE NOCASE,name COLLATE NOCASE)")
        // Date/status dashboard counts and date-range audit/report queries.
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_attendance_day_status ON attendance(day,status)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_attendance_audit_day_changed ON attendance_audit(day,changed_at)")
        // Background sync and conflict review queues.
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sync_outbox_state_day ON sync_outbox(state,day)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_attendance_conflicts_state_published_day ON attendance_conflicts(state,cloud_published,day)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("CREATE TABLE IF NOT EXISTS teacher_permissions(teacher_id INTEGER PRIMARY KEY, attendance INTEGER NOT NULL DEFAULT 1, students INTEGER NOT NULL DEFAULT 0, reports INTEGER NOT NULL DEFAULT 0, sms INTEGER NOT NULL DEFAULT 0, teacher_manage INTEGER NOT NULL DEFAULT 0, FOREIGN KEY(teacher_id) REFERENCES teachers(id) ON DELETE CASCADE)")
            db.execSQL("INSERT OR IGNORE INTO teacher_permissions(teacher_id) SELECT id FROM teachers")
        }
        if (oldVersion < 3) db.execSQL("ALTER TABLE students ADD COLUMN active INTEGER NOT NULL DEFAULT 1")
        if (oldVersion < 4) db.execSQL("ALTER TABLE students ADD COLUMN photo_uri TEXT")
        if (oldVersion < 5) db.execSQL("ALTER TABLE teachers ADD COLUMN photo_uri TEXT")
        if (oldVersion < 6) db.execSQL("CREATE TABLE attendance_audit(id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER, student_name TEXT, day TEXT, old_status TEXT, new_status TEXT, changed_at TEXT, actor_role TEXT)")
        if (oldVersion < 8) db.execSQL("CREATE TABLE face_templates(student_id INTEGER PRIMARY KEY, iv BLOB NOT NULL, encrypted_embedding BLOB NOT NULL, created_at TEXT NOT NULL, FOREIGN KEY(student_id) REFERENCES students(id))")
        if (oldVersion < 10) db.execSQL("ALTER TABLE attendance_audit ADD COLUMN teacher_id INTEGER")
        if (oldVersion < 11) db.execSQL("ALTER TABLE teachers ADD COLUMN password_change_required INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 9) db.execSQL("CREATE TABLE sync_outbox(id INTEGER PRIMARY KEY AUTOINCREMENT, entity_type TEXT NOT NULL, entity_key TEXT NOT NULL UNIQUE, student_id INTEGER NOT NULL, day TEXT NOT NULL, status TEXT NOT NULL, marked_at TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'PENDING', attempts INTEGER NOT NULL DEFAULT 0, last_error TEXT NOT NULL DEFAULT '', created_at TEXT NOT NULL)")
        if (oldVersion < 12) db.execSQL("CREATE TABLE IF NOT EXISTS cloud_student_sync(student_id INTEGER PRIMARY KEY, fingerprint TEXT NOT NULL, synced_at TEXT NOT NULL)")
        if (oldVersion < 13) db.execSQL("ALTER TABLE teachers ADD COLUMN firebase_uid TEXT")
        if (oldVersion < 14) db.execSQL("ALTER TABLE cloud_student_sync ADD COLUMN registration_number TEXT NOT NULL DEFAULT ''")
        if (oldVersion < 15) db.execSQL("UPDATE students SET reg=upper(trim(reg)) WHERE reg IS NOT NULL AND trim(reg)<>''")
        if (oldVersion < 16) {
            db.execSQL("CREATE TABLE IF NOT EXISTS attendance_conflicts(id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER NOT NULL, day TEXT NOT NULL, local_status TEXT NOT NULL, local_marked_at TEXT NOT NULL, cloud_status TEXT NOT NULL, cloud_marked_at TEXT NOT NULL, cloud_updated_by TEXT NOT NULL DEFAULT '', detected_at TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'PENDING', resolution TEXT NOT NULL DEFAULT '', resolved_at TEXT NOT NULL DEFAULT '', resolved_by TEXT NOT NULL DEFAULT '')")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_attendance_conflict_pending ON attendance_conflicts(student_id,day) WHERE state='PENDING'")
        }
        if (oldVersion < 17) db.execSQL("ALTER TABLE attendance_conflicts ADD COLUMN cloud_published INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 19) db.execSQL("CREATE TABLE IF NOT EXISTS admin_action_audit(id INTEGER PRIMARY KEY AUTOINCREMENT, action TEXT NOT NULL, target_type TEXT NOT NULL, target_id TEXT NOT NULL, detail TEXT NOT NULL DEFAULT '', actor_role TEXT NOT NULL DEFAULT 'Admin', changed_at TEXT NOT NULL)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_teachers_firebase_uid ON teachers(firebase_uid) WHERE firebase_uid IS NOT NULL AND trim(firebase_uid)<>''")
        if (oldVersion < 21) db.execSQL("DROP TABLE IF EXISTS face_consent")
        if (oldVersion < 22) db.execSQL("CREATE TABLE IF NOT EXISTS face_consent(student_id INTEGER PRIMARY KEY, guardian_name TEXT NOT NULL, consent_method TEXT NOT NULL, consent_reference TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'GRANTED', consented_at TEXT NOT NULL, updated_at TEXT NOT NULL, FOREIGN KEY(student_id) REFERENCES students(id))")
        createSchoolPerformanceIndexes(db)
    }

    fun recordSessionActivity(event:String,actorRole:String,username:String="",detail:String=""):Boolean {
        if(event.isBlank() || actorRole.isBlank()) return false
        val values=ContentValues().apply {
            put("event",event.take(80));put("actor_role",actorRole.take(30));put("username",username.take(120));put("detail",detail.take(300))
            put("changed_at",pakistanDateTime("yyyy-MM-dd HH:mm:ss"))
        }
        return writableDatabase.insert("session_activity",null,values)!=-1L
    }
    fun recentSessionActivity(limit:Int=500):List<String> {
        val out=mutableListOf<String>()
        readableDatabase.rawQuery("SELECT changed_at,event,actor_role,username,detail FROM session_activity ORDER BY id DESC LIMIT ?",arrayOf(limit.coerceIn(1,500).toString())).use {
            while(it.moveToNext()) out.add((0..4).map { index -> it.getString(index) ?: "" }.joinToString(" • "))
        }
        return out
    }
    fun recordAdminAction(action:String,targetType:String,targetId:String,detail:String=""):Boolean {
        if(action.isBlank() || targetType.isBlank() || targetId.isBlank()) return false
        val values=ContentValues().apply {
            put("action",action.take(80));put("target_type",targetType.take(40));put("target_id",targetId.take(120))
            put("detail",detail.take(500));put("actor_role","Admin")
            put("changed_at",pakistanDateTime("yyyy-MM-dd HH:mm:ss"))
        }
        return writableDatabase.insert("admin_action_audit",null,values)!=-1L
    }
    fun recentAdminActions(limit:Int=100):List<String> {
        val out=mutableListOf<String>()
        readableDatabase.rawQuery("SELECT changed_at,action,target_type,target_id,detail FROM admin_action_audit ORDER BY id DESC LIMIT ?",arrayOf(limit.coerceIn(1,500).toString())).use {
            while(it.moveToNext()) out.add(listOf(it.getString(0),it.getString(1),it.getString(2),it.getString(3),it.getString(4)).joinToString(" • "))
        }
        return out
    }
    /** Guardian permission must be recorded before any student face template is enrolled or matched. */
    fun hasFaceConsent(studentId:Long):Boolean {
        return readableDatabase.rawQuery("SELECT 1 FROM face_consent WHERE student_id=? AND status='GRANTED'",arrayOf(studentId.toString())).use { it.moveToFirst() }
    }
    fun consentedFaceStudentIds():Set<Long> {
        val ids=linkedSetOf<Long>()
        readableDatabase.rawQuery("SELECT student_id FROM face_consent WHERE status='GRANTED'",null).use {
            while(it.moveToNext()) ids.add(it.getLong(0))
        }
        return ids
    }

    fun recordFaceConsent(studentId:Long, guardianName:String, method:String, reference:String):Boolean {
        val guardian=guardianName.trim()
        val consentMethod=method.trim().uppercase()
        val evidence=reference.trim()
        if(studentId<=0L || guardian.isBlank() || evidence.isBlank() || consentMethod !in setOf("PAPER_FORM","SCHOOL_REGISTER","DIGITAL_FORM")) return false
        val active=readableDatabase.rawQuery("SELECT 1 FROM students WHERE id=? AND active=1",arrayOf(studentId.toString())).use { it.moveToFirst() }
        if(!active) return false
        val now=pakistanDateTime("yyyy-MM-dd HH:mm:ss")
        val values=ContentValues().apply {
            put("student_id",studentId);put("guardian_name",guardian.take(120));put("consent_method",consentMethod)
            put("consent_reference",evidence.take(120));put("status","GRANTED");put("consented_at",now);put("updated_at",now)
        }
        return writableDatabase.insertWithOnConflict("face_consent",null,values,SQLiteDatabase.CONFLICT_REPLACE)!=-1L
    }

    fun revokeFaceConsent(studentId:Long):Boolean {
        if(studentId<=0L) return false
        val database=writableDatabase
        database.beginTransaction()
        try {
            val now=pakistanDateTime("yyyy-MM-dd HH:mm:ss")
            val values=ContentValues().apply { put("status","REVOKED");put("updated_at",now) }
            val changed=database.update("face_consent",values,"student_id=?",arrayOf(studentId.toString()))>0
            database.delete("face_templates","student_id=?",arrayOf(studentId.toString()))
            database.setTransactionSuccessful()
            return changed
        } finally { database.endTransaction() }
    }

    fun saveEncryptedFaceTemplate(studentId:Long, iv:ByteArray, encrypted:ByteArray):Boolean {
        // Both School Admin biometric policy and recorded guardian permission are required.
        val active=readableDatabase.rawQuery("SELECT 1 FROM students WHERE id=? AND active=1",arrayOf(studentId.toString())).use { it.moveToFirst() }
        if(!active || !hasFaceConsent(studentId) || iv.size!=12 || encrypted.size<16) return false
        val values=ContentValues().apply {
            put("student_id",studentId);put("iv",iv);put("encrypted_embedding",encrypted)
            put("created_at",pakistanDateTime("yyyy-MM-dd HH:mm:ss"))
        }
        return writableDatabase.insertWithOnConflict("face_templates",null,values,SQLiteDatabase.CONFLICT_REPLACE) != -1L
    }
    fun encryptedFaceTemplate(studentId:Long):Pair<ByteArray,ByteArray>? {
        readableDatabase.rawQuery("SELECT iv,encrypted_embedding FROM face_templates WHERE student_id=?",arrayOf(studentId.toString())).use {
            return if(it.moveToFirst()) (it.getBlob(0) to it.getBlob(1)) else null
        }
    }
    fun deleteFaceTemplate(studentId:Long) {
        writableDatabase.delete("face_templates","student_id=?",arrayOf(studentId.toString()))
    }

    fun storeFaceEmbedding(studentId:Long, embedding:FloatArray):Boolean {
        return try {
            val encrypted=SecureFaceTemplateCrypto.encrypt(studentId,embedding)
            saveEncryptedFaceTemplate(studentId,encrypted.iv,encrypted.ciphertext)
        } catch (_:Exception) { false }
    }
    fun loadFaceEmbedding(studentId:Long):FloatArray? {
        val record=encryptedFaceTemplate(studentId) ?: return null
        return try { SecureFaceTemplateCrypto.decrypt(studentId,record.first,record.second) } catch (_:Exception) { null }
    }
    fun deleteAllFaceTemplates():Int = writableDatabase.delete("face_templates",null,null)
    /** Remove local biometric vectors that are outside a teacher's current trusted class assignment. */
    fun deleteFaceTemplatesOutsideClasses(allowedClasses:Set<String>):Int {
        if(allowedClasses.isEmpty()) return deleteAllFaceTemplates()
        val placeholders=allowedClasses.joinToString(",") { "?" }
        return writableDatabase.delete(
            "face_templates",
            "student_id NOT IN (SELECT id FROM students WHERE active=1 AND trim(grade) IN ($placeholders))",
            allowedClasses.toTypedArray()
        )
    }
    fun faceTemplateCount():Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM face_templates",null).use { it.moveToFirst(); return it.getInt(0) }
    }

    fun pendingSyncCount(allowedGrade:String?=null):Int {
        if(allowedGrade!=null && allowedGrade.isBlank()) return 0
        val sql=if(allowedGrade==null)
            "SELECT COUNT(*) FROM sync_outbox WHERE state='PENDING'"
        else
            "SELECT COUNT(*) FROM sync_outbox o INNER JOIN students s ON s.id=o.student_id WHERE o.state='PENDING' AND lower(trim(s.grade))=lower(trim(?))"
        readableDatabase.rawQuery(sql,if(allowedGrade==null) null else arrayOf(allowedGrade)).use { it.moveToFirst(); return it.getInt(0) }
    }
    fun failedSyncCount(allowedGrade:String?=null):Int {
        if(allowedGrade!=null && allowedGrade.isBlank()) return 0
        val sql=if(allowedGrade==null)
            "SELECT COUNT(*) FROM sync_outbox WHERE state='FAILED'"
        else
            "SELECT COUNT(*) FROM sync_outbox o INNER JOIN students s ON s.id=o.student_id WHERE o.state='FAILED' AND lower(trim(s.grade))=lower(trim(?))"
        readableDatabase.rawQuery(sql,if(allowedGrade==null) null else arrayOf(allowedGrade)).use { it.moveToFirst(); return it.getInt(0) }
    }

    /** Re-queue failed attendance uploads; Teachers are restricted to their assigned class. */
    fun retryFailedSyncRecords(allowedGrade:String?=null):Int {
        val values=ContentValues().apply {
            put("state","PENDING")
            put("attempts",0)
            put("last_error","")
        }
        if(allowedGrade!=null && allowedGrade.isBlank()) return 0
        val where=if(allowedGrade==null) "state='FAILED'"
            else "state='FAILED' AND student_id IN (SELECT id FROM students WHERE lower(trim(grade))=lower(trim(?)))"
        return writableDatabase.update("sync_outbox",values,where,if(allowedGrade==null) null else arrayOf(allowedGrade))
    }

    fun pendingAttendanceConflicts(allowedGrade:String?=null):List<AttendanceConflict> {
        val output=mutableListOf<AttendanceConflict>()
        val sql=if(allowedGrade.isNullOrBlank())
            "SELECT c.id,c.student_id,COALESCE(s.reg,''),COALESCE(s.name,''),COALESCE(s.grade,''),c.day,c.local_status,c.local_marked_at,c.cloud_status,c.cloud_marked_at,c.cloud_updated_by,c.detected_at FROM attendance_conflicts c INNER JOIN students s ON s.id=c.student_id WHERE c.state='PENDING' ORDER BY c.day DESC,s.grade,s.name"
        else
            "SELECT c.id,c.student_id,COALESCE(s.reg,''),COALESCE(s.name,''),COALESCE(s.grade,''),c.day,c.local_status,c.local_marked_at,c.cloud_status,c.cloud_marked_at,c.cloud_updated_by,c.detected_at FROM attendance_conflicts c INNER JOIN students s ON s.id=c.student_id WHERE c.state='PENDING' AND lower(trim(s.grade))=lower(trim(?)) ORDER BY c.day DESC,s.grade,s.name"
        readableDatabase.rawQuery(sql,if(allowedGrade.isNullOrBlank()) null else arrayOf(allowedGrade)).use { cursor ->
            while(cursor.moveToNext()) output.add(
                AttendanceConflict(
                    cursor.getLong(0),cursor.getLong(1),cursor.getString(2) ?: "",
                    cursor.getString(3) ?: "",cursor.getString(4) ?: "",cursor.getString(5) ?: "",
                    cursor.getString(6) ?: "",cursor.getString(7) ?: "",cursor.getString(8) ?: "",
                    cursor.getString(9) ?: "",cursor.getString(10) ?: "",cursor.getString(11) ?: ""
                )
            )
        }
        return output
    }


    /**
     * Apply a decision made from the shared cloud queue to this device.
     * Refuses to overwrite a newer local edit that is not one of the two reviewed versions.
     */
    fun applyCentralAttendanceConflict(
        conflict: CloudAttendanceConflict,
        chooseVersionOne: Boolean,
        actorRole: String,
        teacherId: Long? = null
    ): Boolean {
        if (actorRole != "Admin" && actorRole != "Teacher") return false
        if (actorRole == "Teacher" && (teacherId == null || !permission(teacherId, "attendance"))) return false
        val chosenStatus = if (chooseVersionOne) conflict.versionOneStatus else conflict.versionTwoStatus
        val chosenMarkedAt = if (chooseVersionOne) conflict.versionOneMarkedAt else conflict.versionTwoMarkedAt
        val alternatives = setOf(
            conflict.versionOneStatus to conflict.versionOneMarkedAt,
            conflict.versionTwoStatus to conflict.versionTwoMarkedAt
        )
        if (!conflict.registrationNumber.matches(Regex("[A-Za-z0-9_-]{1,100}")) ||
            conflict.grade.isBlank() || conflict.grade.length > 80 ||
            !Regex("\\d{4}-\\d{2}-\\d{2}").matches(conflict.day) ||
            chosenStatus !in setOf("Present", "Absent", "Late") ||
            !Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}").matches(chosenMarkedAt)) return false
        val database = writableDatabase
        database.beginTransaction()
        try {
            val student = database.rawQuery(
                "SELECT id,name,grade FROM students WHERE active=1 AND lower(trim(reg))=lower(trim(?)) AND lower(trim(grade))=lower(trim(?)) LIMIT 2",
                arrayOf(conflict.registrationNumber, conflict.grade)
            ).use { cursor ->
                if (!cursor.moveToFirst()) null
                else {
                    val row = Triple(cursor.getLong(0), cursor.getString(1) ?: "", cursor.getString(2) ?: "")
                    if (cursor.moveToNext()) null else row
                }
            } ?: return false
            val studentId = student.first
            if (actorRole == "Teacher" &&
                !student.third.trim().equals(teacherAssignedGrade(teacherId!!).trim(), true)) return false

            val current = database.rawQuery(
                "SELECT status,marked_at FROM attendance WHERE student_id=? AND day=?",
                arrayOf(studentId.toString(), conflict.day)
            ).use { if (it.moveToFirst()) (it.getString(0) ?: "") to (it.getString(1) ?: "") else null }
            if (current != null && current !in alternatives) return false

            val pending = database.rawQuery(
                "SELECT status,marked_at FROM sync_outbox WHERE student_id=? AND day=? AND state IN ('PENDING','FAILED') LIMIT 1",
                arrayOf(studentId.toString(), conflict.day)
            ).use { if (it.moveToFirst()) (it.getString(0) ?: "") to (it.getString(1) ?: "") else null }
            if (pending != null && pending != (chosenStatus to chosenMarkedAt)) return false

            val now = pakistanDateTime("yyyy-MM-dd HH:mm:ss")
            val attendance = ContentValues().apply {
                put("student_id", studentId); put("day", conflict.day)
                put("status", chosenStatus); put("marked_at", chosenMarkedAt)
            }
            if (database.insertWithOnConflict("attendance", null, attendance, SQLiteDatabase.CONFLICT_REPLACE) == -1L) {
                return false
            }
            val outbox = ContentValues().apply {
                put("entity_type", "attendance"); put("entity_key", "attendance_${studentId}_${conflict.day}")
                put("student_id", studentId); put("day", conflict.day)
                put("status", chosenStatus); put("marked_at", chosenMarkedAt)
                put("state", "PENDING"); put("attempts", 0); put("last_error", "")
                put("created_at", now)
            }
            if (database.insertWithOnConflict("sync_outbox", null, outbox, SQLiteDatabase.CONFLICT_REPLACE) == -1L) {
                return false
            }
            val localConflicts = ContentValues().apply {
                put("state", "RESOLVED")
                put("resolution", if (chooseVersionOne) "CENTRAL_VERSION_1" else "CENTRAL_VERSION_2")
                put("resolved_at", now)
                put("resolved_by", "$actorRole (central cloud queue)")
            }
            database.update(
                "attendance_conflicts", localConflicts,
                "student_id=? AND day=? AND state='PENDING'",
                arrayOf(studentId.toString(), conflict.day)
            )
            val oldStatus = current?.first ?: "Not marked"
            val audit = ContentValues().apply {
                put("student_id", studentId); put("student_name", student.second)
                put("day", conflict.day); put("old_status", oldStatus)
                put("new_status", chosenStatus); put("changed_at", now)
                put("actor_role", "$actorRole (central cloud conflict decision)")
                if (teacherId != null) put("teacher_id", teacherId)
            }
            if (database.insert("attendance_audit", null, audit) == -1L) return false
            database.setTransactionSuccessful()
            return true
        } finally {
            database.endTransaction()
        }
    }


    fun unpublishedAttendanceConflicts(allowedGrade: String? = null): List<AttendanceConflict> {
        val output = mutableListOf<AttendanceConflict>()
        val sql = if (allowedGrade.isNullOrBlank())
            "SELECT c.id,c.student_id,COALESCE(s.reg,''),COALESCE(s.name,''),COALESCE(s.grade,''),c.day,c.local_status,c.local_marked_at,c.cloud_status,c.cloud_marked_at,c.cloud_updated_by,c.detected_at FROM attendance_conflicts c INNER JOIN students s ON s.id=c.student_id WHERE c.state='PENDING' AND c.cloud_published=0 ORDER BY c.day DESC,s.grade,s.name"
        else
            "SELECT c.id,c.student_id,COALESCE(s.reg,''),COALESCE(s.name,''),COALESCE(s.grade,''),c.day,c.local_status,c.local_marked_at,c.cloud_status,c.cloud_marked_at,c.cloud_updated_by,c.detected_at FROM attendance_conflicts c INNER JOIN students s ON s.id=c.student_id WHERE c.state='PENDING' AND c.cloud_published=0 AND lower(trim(s.grade))=lower(trim(?)) ORDER BY c.day DESC,s.grade,s.name"
        readableDatabase.rawQuery(sql, if (allowedGrade.isNullOrBlank()) null else arrayOf(allowedGrade)).use { cursor ->
            while (cursor.moveToNext()) output.add(
                AttendanceConflict(
                    cursor.getLong(0), cursor.getLong(1), cursor.getString(2) ?: "",
                    cursor.getString(3) ?: "", cursor.getString(4) ?: "", cursor.getString(5) ?: "",
                    cursor.getString(6) ?: "", cursor.getString(7) ?: "", cursor.getString(8) ?: "",
                    cursor.getString(9) ?: "", cursor.getString(10) ?: "", cursor.getString(11) ?: ""
                )
            )
        }
        return output
    }


    fun unpublishedSupersededAttendanceConflicts(allowedGrade: String? = null): List<AttendanceConflict> {
        val output = mutableListOf<AttendanceConflict>()
        val sql = if (allowedGrade.isNullOrBlank())
            "SELECT c.id,c.student_id,COALESCE(s.reg,''),COALESCE(s.name,''),COALESCE(s.grade,''),c.day,c.local_status,c.local_marked_at,c.cloud_status,c.cloud_marked_at,c.cloud_updated_by,c.detected_at FROM attendance_conflicts c INNER JOIN students s ON s.id=c.student_id WHERE c.state='SUPERSEDED' AND c.cloud_published=0 ORDER BY c.day DESC,s.grade,s.name"
        else
            "SELECT c.id,c.student_id,COALESCE(s.reg,''),COALESCE(s.name,''),COALESCE(s.grade,''),c.day,c.local_status,c.local_marked_at,c.cloud_status,c.cloud_marked_at,c.cloud_updated_by,c.detected_at FROM attendance_conflicts c INNER JOIN students s ON s.id=c.student_id WHERE c.state='SUPERSEDED' AND c.cloud_published=0 AND lower(trim(s.grade))=lower(trim(?)) ORDER BY c.day DESC,s.grade,s.name"
        readableDatabase.rawQuery(sql, if (allowedGrade.isNullOrBlank()) null else arrayOf(allowedGrade)).use { cursor ->
            while (cursor.moveToNext()) output.add(
                AttendanceConflict(
                    cursor.getLong(0), cursor.getLong(1), cursor.getString(2) ?: "",
                    cursor.getString(3) ?: "", cursor.getString(4) ?: "", cursor.getString(5) ?: "",
                    cursor.getString(6) ?: "", cursor.getString(7) ?: "", cursor.getString(8) ?: "",
                    cursor.getString(9) ?: "", cursor.getString(10) ?: "", cursor.getString(11) ?: ""
                )
            )
        }
        return output
    }

    fun markAttendanceConflictsCloudPublished(conflictIds: List<Long>): Int {
        if (conflictIds.isEmpty()) return 0
        val database = writableDatabase
        database.beginTransaction()
        try {
            val values = ContentValues().apply { put("cloud_published", 1) }
            var changed = 0
            conflictIds.distinct().forEach { id ->
                changed += database.update(
                    "attendance_conflicts", values,
                    "id=? AND state IN ('PENDING','SUPERSEDED')",
                    arrayOf(id.toString())
                )
            }
            database.setTransactionSuccessful()
            return changed
        } finally {
            database.endTransaction()
        }
    }

    private fun supersedePendingAttendanceConflict(database:SQLiteDatabase,studentId:Long,day:String,now:String,actor:String) {
        val values=ContentValues().apply {
            put("state","SUPERSEDED");put("resolution","NEW_LOCAL_EDIT")
            put("resolved_at",now);put("resolved_by",actor);put("cloud_published",0)
        }
        database.update(
            "attendance_conflicts",values,
            "student_id=? AND day=? AND state='PENDING'",
            arrayOf(studentId.toString(),day)
        )
    }

    /** Admin or the assigned class teacher chooses which version becomes authoritative after review. */
    fun resolveAttendanceConflict(conflictId:Long, keepLocal:Boolean, actorRole:String, teacherId:Long?=null):Boolean {
        if(conflictId<=0L || (actorRole!="Admin" && actorRole!="Teacher")) return false
        if(actorRole=="Teacher" && (teacherId==null || !permission(teacherId,"attendance"))) return false
        val database=writableDatabase
        database.beginTransaction()
        try {
            val conflict=database.rawQuery(
                "SELECT student_id,day,local_status,local_marked_at,cloud_status,cloud_marked_at FROM attendance_conflicts WHERE id=? AND state='PENDING'",
                arrayOf(conflictId.toString())
            ).use { cursor ->
                if(cursor.moveToFirst()) arrayOf(
                    cursor.getLong(0).toString(),cursor.getString(1) ?: "",
                    cursor.getString(2) ?: "",cursor.getString(3) ?: "",
                    cursor.getString(4) ?: "",cursor.getString(5) ?: ""
                ) else null
            } ?: return false
            val studentId=conflict[0].toLong()
            val day=conflict[1]
            if(actorRole=="Teacher") {
                val grade=database.rawQuery("SELECT grade FROM students WHERE id=? AND active=1",arrayOf(studentId.toString())).use {
                    if(it.moveToFirst()) it.getString(0)?.trim() ?: "" else ""
                }
                if(grade.isBlank() || !grade.equals(teacherAssignedGrade(teacherId!!),true)) return false
            }
            val current=database.rawQuery(
                "SELECT status,marked_at FROM attendance WHERE student_id=? AND day=?",
                arrayOf(studentId.toString(),day)
            ).use { if(it.moveToFirst()) (it.getString(0) ?: "") to (it.getString(1) ?: "") else null } ?: return false
            // A newer local edit must be reviewed separately; never resolve against a stale snapshot.
            if(current.first!=conflict[2] || current.second!=conflict[3]) return false
            val pendingLocal=database.rawQuery(
                "SELECT 1 FROM sync_outbox WHERE student_id=? AND day=? AND state IN ('PENDING','FAILED') LIMIT 1",
                arrayOf(studentId.toString(),day)
            ).use { it.moveToFirst() }
            if(pendingLocal) return false
            val now=pakistanDateTime("yyyy-MM-dd HH:mm:ss")
            if(keepLocal) {
                val outbox=ContentValues().apply {
                    put("entity_type","attendance");put("entity_key","attendance_${studentId}_$day")
                    put("student_id",studentId);put("day",day);put("status",conflict[2])
                    put("marked_at",conflict[3]);put("state","PENDING");put("attempts",0)
                    put("last_error","");put("created_at",now)
                }
                database.insertWithOnConflict("sync_outbox",null,outbox,SQLiteDatabase.CONFLICT_REPLACE)
                val name=database.rawQuery("SELECT name FROM students WHERE id=?",arrayOf(studentId.toString())).use {
                    if(it.moveToFirst()) it.getString(0) ?: "" else ""
                }
                val audit=ContentValues().apply {
                    put("student_id",studentId);put("student_name",name);put("day",day)
                    put("old_status",conflict[2]);put("new_status",conflict[2])
                    put("changed_at",now);put("actor_role","$actorRole (kept local cloud conflict)")
                    if(teacherId!=null) put("teacher_id",teacherId)
                }
                database.insert("attendance_audit",null,audit)
            } else {
                val values=ContentValues().apply {
                    put("status",conflict[4]);put("marked_at",conflict[5])
                }
                database.update("attendance",values,"student_id=? AND day=?",arrayOf(studentId.toString(),day))
                val name=database.rawQuery("SELECT name FROM students WHERE id=?",arrayOf(studentId.toString())).use {
                    if(it.moveToFirst()) it.getString(0) ?: "" else ""
                }
                val audit=ContentValues().apply {
                    put("student_id",studentId);put("student_name",name);put("day",day)
                    put("old_status",conflict[2]);put("new_status",conflict[4])
                    put("changed_at",now);put("actor_role","$actorRole (accepted cloud conflict)")
                    if(teacherId!=null) put("teacher_id",teacherId)
                }
                database.insert("attendance_audit",null,audit)
            }
            val resolved=ContentValues().apply {
                put("state","RESOLVED");put("resolution",if(keepLocal) "KEEP_LOCAL" else "ACCEPT_CLOUD")
                put("resolved_at",now);put("resolved_by",if(actorRole=="Teacher") "Teacher:$teacherId" else actorRole)
            }
            database.update("attendance_conflicts",resolved,"id=? AND state='PENDING'",arrayOf(conflictId.toString()))
            database.setTransactionSuccessful()
            return true
        } finally { database.endTransaction() }
    }

    fun cloudStudentFingerprint(studentId:Long):String? {
        readableDatabase.rawQuery("SELECT fingerprint FROM cloud_student_sync WHERE student_id=?",arrayOf(studentId.toString())).use {
            return if(it.moveToFirst()) it.getString(0) else null
        }
    }
    fun cloudStudentRegistrationNumber(studentId:Long):String? {
        readableDatabase.rawQuery("SELECT registration_number FROM cloud_student_sync WHERE student_id=?",arrayOf(studentId.toString())).use {
            return if(it.moveToFirst()) it.getString(0) else null
        }
    }
    fun markCloudStudentSynced(studentId:Long,fingerprint:String,registrationNumber:String) {
        val now=pakistanDateTime("yyyy-MM-dd HH:mm:ss")
        val values=ContentValues().apply {
            put("student_id",studentId);put("fingerprint",fingerprint)
            put("registration_number",registrationNumber);put("synced_at",now)
        }
        writableDatabase.insertWithOnConflict("cloud_student_sync",null,values,SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun cloudSyncedStudentIds():List<Long> {
        val out=mutableListOf<Long>()
        readableDatabase.rawQuery("SELECT student_id FROM cloud_student_sync",null).use { while(it.moveToNext()) out.add(it.getLong(0)) }
        return out
    }
    fun clearCloudStudentSync(studentId:Long) {
        writableDatabase.delete("cloud_student_sync","student_id=?",arrayOf(studentId.toString()))
    }

    fun teacherAssignedGrade(teacherId:Long):String {
        readableDatabase.rawQuery("SELECT trim(grade) FROM teachers WHERE id=?",arrayOf(teacherId.toString())).use {
            return if(it.moveToFirst()) it.getString(0)?.trim() ?: "" else ""
        }
    }
    fun studentsForTeacher(teacherId:Long):List<Student> {
        val assigned=teacherAssignedGrade(teacherId)
        if(assigned.isBlank()) return emptyList()
        return students().filter { it.grade.trim().equals(assigned,true) }
    }

    /** Merge only trusted class-scoped student documents into this device's local IDs. */
    fun mergeCloudStudents(records:List<Map<String,Any>>, allowedClasses:Set<String>, reconcileMissing:Boolean=false):Int {
        if(allowedClasses.isEmpty()) return 0
        val database=writableDatabase
        var changed=0
        database.beginTransaction()
        try {
            records.forEach { record ->
                val reg=record["registrationNumber"] as? String ?: return@forEach
                val name=record["name"] as? String ?: return@forEach
                val grade=record["className"] as? String ?: return@forEach
                if(!reg.matches(Regex("[A-Za-z0-9_-]{1,100}")) || name.isBlank() ||
                    name.length>200 || grade !in allowedClasses || grade.length>80) return@forEach
                val matchingIds=mutableListOf<Long>()
                database.rawQuery(
                    "SELECT id FROM students WHERE active=1 AND lower(trim(reg))=lower(trim(?))",
                    arrayOf(reg)
                ).use { while(it.moveToNext()) matchingIds.add(it.getLong(0)) }
                // Do not guess which local student a duplicated legacy registration belongs to.
                if(matchingIds.size>1) return@forEach
                val existingId=matchingIds.firstOrNull()
                val values=ContentValues().apply {
                    put("reg",reg.trim().uppercase(Locale.US));put("name",name.trim());put("grade",grade.trim());put("active",1)
                }
                if(existingId==null) {
                    values.put("father","");values.put("bform","");values.put("phone","")
                    if(database.insert("students",null,values)!=-1L) changed++
                } else {
                    if(database.update("students",values,"id=?",arrayOf(existingId.toString()))>0) changed++
                }
            }
            // A successful non-empty teacher roster is authoritative for its assigned
            // classes. Archive stale local copies (e.g. students removed by Admin) and
            // remove their local biometric templates so old identities cannot linger.
            if(reconcileMissing && records.isNotEmpty()) {
                val cloudRegistrations=records.mapNotNull {
                    (it["registrationNumber"] as? String)?.trim()?.uppercase(Locale.US)
                }.toSet()
                val stale=mutableListOf<Long>()
                database.rawQuery(
                    "SELECT id,reg FROM students WHERE active=1 AND trim(grade) IN (${allowedClasses.joinToString(",") { "?" }})",
                    allowedClasses.toTypedArray()
                ).use { cursor ->
                    while(cursor.moveToNext()) {
                        val registration=(cursor.getString(1) ?: "").trim().uppercase(Locale.US)
                        if(registration !in cloudRegistrations) stale += cursor.getLong(0)
                    }
                }
                stale.forEach { id ->
                    val values=ContentValues().apply { put("active",0) }
                    if(database.update("students",values,"id=?",arrayOf(id.toString()))>0) changed++
                    database.delete("face_templates","student_id=?",arrayOf(id.toString()))
                }
            }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        return changed
    }

    /** Apply cloud attendance without echoing it back into the local upload outbox. */
    fun mergeCloudAttendance(records:List<Map<String,Any>>, teacherId:Long, allowedClasses:Set<String>, actorRole:String="Cloud sync"):Int {
        if((teacherId<=0L && actorRole!="Admin cloud sync") || allowedClasses.isEmpty()) return 0
        val database=writableDatabase
        var changed=0
        database.beginTransaction()
        try {
            records.forEach { record ->
                val reg=record["registrationNumber"] as? String ?: return@forEach
                val grade=record["className"] as? String ?: return@forEach
                val day=record["day"] as? String ?: return@forEach
                val status=record["status"] as? String ?: return@forEach
                val markedAt=record["markedAt"] as? String ?: return@forEach
                if(!reg.matches(Regex("[A-Za-z0-9_-]{1,100}")) || grade !in allowedClasses ||
                    status !in setOf("Present","Absent","Late") ||
                    !day.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) ||
                    !markedAt.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"))) return@forEach
                val parsed=runCatching { SimpleDateFormat("yyyy-MM-dd",Locale.US).apply { isLenient=false }.parse(day) }.getOrNull()
                if(parsed==null || SimpleDateFormat("yyyy-MM-dd",Locale.US).format(parsed)!=day) return@forEach
                val studentId=database.rawQuery(
                    "SELECT id FROM students WHERE active=1 AND lower(trim(reg))=lower(trim(?)) AND lower(trim(grade))=lower(trim(?)) LIMIT 1",
                    arrayOf(reg,grade)
                ).use { if(it.moveToFirst()) it.getLong(0) else null } ?: return@forEach
                val hasLocalChange=database.rawQuery(
                    "SELECT 1 FROM sync_outbox WHERE student_id=? AND day=? AND state IN ('PENDING','FAILED') LIMIT 1",
                    arrayOf(studentId.toString(),day)
                ).use { it.moveToFirst() }
                if(hasLocalChange) return@forEach
                val localRecord=database.rawQuery(
                    "SELECT status,marked_at FROM attendance WHERE student_id=? AND day=?",
                    arrayOf(studentId.toString(),day)
                ).use { if(it.moveToFirst()) (it.getString(0) ?: "Not marked") to (it.getString(1) ?: "") else null }
                val oldStatus=localRecord?.first ?: "Not marked"
                if(oldStatus!="Not marked" && oldStatus!=status) {
                    val conflict=ContentValues().apply {
                        put("student_id",studentId);put("day",day)
                        put("local_status",oldStatus);put("local_marked_at",localRecord?.second ?: "")
                        put("cloud_status",status);put("cloud_marked_at",markedAt)
                        put("cloud_updated_by",record["updatedBy"] as? String ?: "")
                        put("detected_at",pakistanDateTime("yyyy-MM-dd HH:mm:ss"))
                        put("state","PENDING")
                    }
                    database.insertWithOnConflict("attendance_conflicts",null,conflict,SQLiteDatabase.CONFLICT_IGNORE)
                    // Keep the existing local row intact until an Admin reviews this conflict.
                    return@forEach
                }
                val values=ContentValues().apply {
                    put("student_id",studentId);put("day",day);put("status",status);put("marked_at",markedAt)
                }
                val saved=database.insertWithOnConflict("attendance",null,values,SQLiteDatabase.CONFLICT_REPLACE)
                if(saved==-1L) return@forEach
                if(oldStatus!=status) {
                    val studentName=database.rawQuery("SELECT name FROM students WHERE id=?",arrayOf(studentId.toString())).use {
                        if(it.moveToFirst()) it.getString(0) ?: "" else ""
                    }
                    val audit=ContentValues().apply {
                        put("student_id",studentId);put("student_name",studentName);put("day",day)
                        put("old_status",oldStatus);put("new_status",status);put("changed_at",markedAt)
                        put("actor_role",actorRole)
                        if(teacherId>0L) put("teacher_id",teacherId) else putNull("teacher_id")
                    }
                    database.insert("attendance_audit",null,audit)
                }
                changed++
            }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        return changed
    }
    fun students(): List<Student> {
        val out = mutableListOf<Student>()
        readableDatabase.rawQuery("SELECT id,reg,name,father,bform,grade,phone,photo_uri FROM students WHERE active=1 ORDER BY name", null).use {
            while (it.moveToNext()) out.add(Student(it.getLong(0),it.getString(1) ?: "",it.getString(2) ?: "",it.getString(3) ?: "",it.getString(4) ?: "",it.getString(5) ?: "",it.getString(6) ?: "",it.getString(7) ?: ""))
        }; return out
    }
    fun legacyPhotoUris():List<Triple<String,Long,String>> {
        val out=mutableListOf<Triple<String,Long,String>>()
        readableDatabase.rawQuery("SELECT id,photo_uri FROM students WHERE photo_uri LIKE 'content://%'",null).use {
            while(it.moveToNext()) out.add(Triple("students",it.getLong(0),it.getString(1) ?: ""))
        }
        readableDatabase.rawQuery("SELECT id,photo_uri FROM teachers WHERE photo_uri LIKE 'content://%'",null).use {
            while(it.moveToNext()) out.add(Triple("teachers",it.getLong(0),it.getString(1) ?: ""))
        }
        return out
    }
    private fun cleanupPhotoIfUnreferenced(rawUri:String) {
        if(!rawUri.startsWith("file:",ignoreCase=true)) return
        val path=runCatching { Uri.parse(rawUri).path }.getOrNull() ?: return
        val file=runCatching { java.io.File(path).canonicalFile }.getOrNull() ?: return
        val root=runCatching { java.io.File(context.filesDir,photoDirectoryName).canonicalFile }.getOrNull() ?: return
        if(!file.path.startsWith(root.path+java.io.File.separator)) return
        val references=readableDatabase.rawQuery(
            "SELECT (SELECT COUNT(*) FROM students WHERE photo_uri=?)+(SELECT COUNT(*) FROM teachers WHERE photo_uri=?)",
            arrayOf(rawUri,rawUri)
        ).use { if(it.moveToFirst()) it.getInt(0) else 1 }
        if(references==0) file.delete()
    }

    fun cleanupOrphanedPhotoFiles() {
        val directory=java.io.File(context.filesDir,photoDirectoryName)
        if(!directory.exists()) return
        val referenced=mutableSetOf<String>()
        listOf("students","teachers").forEach { table ->
            readableDatabase.rawQuery("SELECT photo_uri FROM $table WHERE photo_uri IS NOT NULL AND photo_uri<>''",null).use {
                while(it.moveToNext()) referenced.add(it.getString(0) ?: "")
            }
        }
        directory.walkTopDown().filter { it.isFile }.forEach { file ->
            val uri=runCatching { Uri.fromFile(file).toString() }.getOrNull()
            if(uri==null || uri !in referenced) file.delete()
        }
        directory.walkBottomUp().filter { it.isDirectory && it!=directory && it.list()?.isEmpty()==true }.forEach { it.delete() }
    }

    fun updatePhotoUri(table:String,id:Long,uri:String):Boolean {
        if(table!="students" && table!="teachers") return false
        val old=readableDatabase.rawQuery("SELECT photo_uri FROM $table WHERE id=?",arrayOf(id.toString())).use {
            if(it.moveToFirst()) it.getString(0) ?: "" else ""
        }
        val values=ContentValues().apply { put("photo_uri",uri) }
        val updated=writableDatabase.update(table,values,"id=?",arrayOf(id.toString())) > 0
        if(updated && old.isNotBlank() && old!=uri) cleanupPhotoIfUnreferenced(old)
        if(!updated) cleanupPhotoIfUnreferenced(uri)
        return updated
    }

    fun existingStudentImportKeys():Pair<Set<String>,Set<String>> {
        val registrations=mutableSetOf<String>()
        val bforms=mutableSetOf<String>()
        readableDatabase.rawQuery("SELECT reg,bform FROM students WHERE active=1",null).use {
            while(it.moveToNext()) {
                val reg=(it.getString(0) ?: "").trim().lowercase()
                val bform=(it.getString(1) ?: "").trim().lowercase()
                if(reg.isNotBlank()) registrations.add(reg)
                if(bform.isNotBlank()) bforms.add(bform)
            }
        }
        return registrations to bforms
    }
    private fun studentValidationError(reg:String,name:String,father:String,bform:String,grade:String,phone:String):String? {
        if(name.isBlank()) return "Student name is required."
        if(name.trim().length>200 || father.trim().length>200) return "Student and father names must be 200 characters or fewer."
        if(grade.isBlank()) return "Class/grade is required."
        if(grade.trim().length>80) return "Class/grade must be 80 characters or fewer."
        if(reg.trim().length>40) return "Registration number must be 40 characters or fewer."
        if(bform.trim().length>32) return "B-Form number must be 32 characters or fewer."
        if(phone.trim().length>30) return "Phone number must be 30 characters or fewer."
        if(reg.isBlank() && bform.isBlank()) return "Enter a registration number or B-Form number."
        return null
    }
    fun studentNumberExists(reg:String,bform:String,excludeId:Long=-1L):String? {
        val db=readableDatabase
        if(reg.isNotBlank()) db.rawQuery("SELECT 1 FROM students WHERE active=1 AND lower(trim(reg))=lower(trim(?)) AND id<>? LIMIT 1",arrayOf(reg,excludeId.toString())).use { if(it.moveToFirst()) return "Registration number already exists." }
        if(bform.isNotBlank()) db.rawQuery("SELECT 1 FROM students WHERE active=1 AND lower(trim(bform))=lower(trim(?)) AND id<>? LIMIT 1",arrayOf(bform,excludeId.toString())).use { if(it.moveToFirst()) return "B-Form number already exists." }
        return null
    }
    fun addStudent(reg:String,name:String,father:String,bform:String,grade:String,phone:String,photoUri:String):Boolean {
        if(studentValidationError(reg,name,father,bform,grade,phone)!=null || studentNumberExists(reg,bform)!=null) { cleanupPhotoIfUnreferenced(photoUri); return false }
        val v=ContentValues().apply { put("reg",reg.trim().uppercase(Locale.US));put("name",name.trim());put("father",father.trim());put("bform",bform.trim());put("grade",grade);put("phone",phone.trim());put("photo_uri",photoUri) }
        val inserted=writableDatabase.insert("students",null,v) != -1L
        if(!inserted) cleanupPhotoIfUnreferenced(photoUri)
        return inserted
    }
    fun updateStudent(id:Long,reg:String,name:String,father:String,bform:String,grade:String,phone:String,photoUri:String):String? {
        studentValidationError(reg,name,father,bform,grade,phone)?.let { cleanupPhotoIfUnreferenced(photoUri); return it }
        studentNumberExists(reg,bform,id)?.let { cleanupPhotoIfUnreferenced(photoUri); return it }
        val old=readableDatabase.rawQuery("SELECT photo_uri FROM students WHERE id=?",arrayOf(id.toString())).use {
            if(it.moveToFirst()) it.getString(0) ?: "" else ""
        }
        val v=ContentValues().apply { put("reg",reg.trim().uppercase(Locale.US));put("name",name.trim());put("father",father.trim());put("bform",bform.trim());put("grade",grade);put("phone",phone.trim());put("photo_uri",photoUri) }
        val updated=writableDatabase.update("students",v,"id=? AND active=1",arrayOf(id.toString()))>0
        if(updated && old.isNotBlank() && old!=photoUri) cleanupPhotoIfUnreferenced(old)
        if(!updated) cleanupPhotoIfUnreferenced(photoUri)
        return if(updated) null else "Student could not be updated."
    }
    fun archiveStudent(id:Long):Boolean {
        val v=ContentValues().apply { put("active",0) }
        val changed=writableDatabase.update("students",v,"id=?",arrayOf(id.toString()))>0
        if(changed) {
            writableDatabase.delete("face_templates","student_id=?",arrayOf(id.toString()))
            recordAdminAction("ARCHIVE_STUDENT","STUDENT",id.toString(),"face_template=removed; attendance_history=retained")
        }
        return changed
    }
    fun previousStudents():List<Student> {
        val out=mutableListOf<Student>()
        readableDatabase.rawQuery("SELECT id,reg,name,father,bform,grade,phone,photo_uri FROM students WHERE active=0 ORDER BY name",null).use {
            while(it.moveToNext()) out.add(Student(it.getLong(0),it.getString(1) ?: "",it.getString(2) ?: "",it.getString(3) ?: "",it.getString(4) ?: "",it.getString(5) ?: "",it.getString(6) ?: "",it.getString(7) ?: ""))
        }
        return out
    }
    private fun nextStudentGrade(grade:String):String? = when(grade.trim()) {
        "Nursery" -> "Prep"
        "Prep" -> "1"
        "1" -> "2"
        "2" -> "3"
        "3" -> "4"
        "4" -> "5"
        "5" -> "6"
        "6" -> "7"
        "7" -> "8"
        "8" -> "Graduated"
        else -> null
    }
    fun promoteStudentToNextGrade(id:Long):String? {
        val current=writableDatabase.rawQuery("SELECT grade FROM students WHERE id=? AND active=1",arrayOf(id.toString())).use {
            if(it.moveToFirst()) it.getString(0) ?: "" else return null
        }
        val target=nextStudentGrade(current) ?: return null
        val values=ContentValues()
        if(target=="Graduated") values.put("active",0) else values.put("grade",target)
        val changed=writableDatabase.update("students",values,"id=? AND active=1",arrayOf(id.toString()))>0
        if(changed) {
            if(target=="Graduated") writableDatabase.delete("face_templates","student_id=?",arrayOf(id.toString()))
            recordAdminAction(if(target=="Graduated") "GRADUATE_STUDENT" else "PROMOTE_STUDENT","STUDENT",id.toString(),"from=$current; to=$target; history=retained")
        }
        return if(changed) target else null
    }
    fun promoteClassToNextGrade(sourceGrade:String):Pair<Int,String> {
        val target=nextStudentGrade(sourceGrade) ?: return 0 to ""
        val values=ContentValues()
        if(target=="Graduated") values.put("active",0) else values.put("grade",target)
        val changed=writableDatabase.update("students",values,"active=1 AND lower(trim(grade))=lower(trim(?))",arrayOf(sourceGrade))
        if(changed>0) {
            if(target=="Graduated") writableDatabase.delete("face_templates","student_id IN (SELECT id FROM students WHERE active=0 AND lower(trim(grade))=lower(trim(?)))",arrayOf(sourceGrade))
            recordAdminAction(if(target=="Graduated") "GRADUATE_CLASS" else "PROMOTE_CLASS","STUDENT_CLASS",sourceGrade,"to=$target; students=$changed; history=retained")
        }
        return changed to target
    }
    private fun previousStudentGrade(grade:String):String? = when(grade.trim()) {
        "Prep" -> "Nursery"
        "1" -> "Prep"
        "2" -> "1"
        "3" -> "2"
        "4" -> "3"
        "5" -> "4"
        "6" -> "5"
        "7" -> "6"
        "8" -> "7"
        else -> null
    }
    fun demoteStudentToPreviousGrade(id:Long):String? {
        val current=writableDatabase.rawQuery("SELECT grade FROM students WHERE id=? AND active=1",arrayOf(id.toString())).use {
            if(it.moveToFirst()) it.getString(0) ?: "" else return null
        }
        val target=previousStudentGrade(current) ?: return null
        val changed=writableDatabase.update("students",ContentValues().apply { put("grade",target) },"id=? AND active=1",arrayOf(id.toString()))>0
        if(changed) recordAdminAction("DEMOTE_STUDENT","STUDENT",id.toString(),"from=$current; to=$target; attendance_history=retained")
        return if(changed) target else null
    }
    fun demoteClassToPreviousGrade(sourceGrade:String):Pair<Int,String> {
        val target=previousStudentGrade(sourceGrade) ?: return 0 to ""
        val changed=writableDatabase.update("students",ContentValues().apply { put("grade",target) },
            "active=1 AND lower(trim(grade))=lower(trim(?))",arrayOf(sourceGrade))
        if(changed>0) recordAdminAction("DEMOTE_CLASS","STUDENT_CLASS",sourceGrade,"to=$target; students=$changed; attendance_history=retained")
        return changed to target
    }
    fun archiveAllActiveStudents():Int {
        val changed=writableDatabase.update("students",ContentValues().apply { put("active",0) },"active=1",null)
        if(changed>0) {
            writableDatabase.delete("face_templates","student_id IN (SELECT id FROM students WHERE active=0)",null)
            recordAdminAction("ARCHIVE_ALL_ACTIVE_STUDENTS","STUDENT","ALL","count=$changed; face_templates=removed; attendance_history=retained")
        }
        return changed
    }
    fun importStudents(rows:List<List<String>>):Int {
        var imported=0
        val database=writableDatabase
        database.beginTransaction()
        try {
            val registrations=mutableSetOf<String>()
            val bforms=mutableSetOf<String>()
            database.rawQuery("SELECT reg,bform FROM students WHERE active=1",null).use {
                while(it.moveToNext()) {
                    registrations.add((it.getString(0) ?: "").trim().lowercase())
                    bforms.add((it.getString(1) ?: "").trim().lowercase())
                }
            }
            rows.forEach { row ->
                if(row.size>=6) {
                    val regValue=row[0].trim().uppercase(Locale.US)
                    val nameValue=row[1].trim()
                    val fatherValue=row[2].trim()
                    val bformValue=row[3].trim()
                    val gradeValue=row[4].trim()
                    val phoneValue=row[5].trim()
                    val regKey=regValue.lowercase(Locale.ROOT)
                    val bformKey=bformValue.lowercase(Locale.ROOT)
                    val valid=studentValidationError(regValue,nameValue,fatherValue,bformValue,gradeValue,phoneValue)==null
                    val registrationAvailable=regKey.isBlank() || regKey !in registrations
                    val bformAvailable=bformKey.isBlank() || bformKey !in bforms
                    if(valid && registrationAvailable && bformAvailable) {
                        val values=ContentValues().apply {
                            put("reg",regValue);put("name",nameValue);put("father",fatherValue)
                            put("bform",bformValue);put("grade",gradeValue);put("phone",phoneValue)
                        }
                        if(database.insert("students",null,values)!=-1L) {
                            imported++
                            if(regKey.isNotBlank()) registrations.add(regKey)
                            if(bformKey.isNotBlank()) bforms.add(bformKey)
                        }
                    }
                }
            }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        return imported
    }
    fun teachers(): List<Teacher> {
        val out=mutableListOf<Teacher>()
        readableDatabase.rawQuery("SELECT id,name,father,cnic,qualification,grade,photo_uri,firebase_uid,username FROM teachers ORDER BY name",null).use {
            while(it.moveToNext()) out.add(Teacher(it.getLong(0),it.getString(1) ?: "",it.getString(2) ?: "",it.getString(3) ?: "",it.getString(4) ?: "",it.getString(5) ?: "",it.getString(6) ?: "",it.getString(7) ?: "",it.getString(8) ?: ""))
        }; return out
    }
    fun teacherByFirebaseUid(uid:String):Teacher? {
        if(uid.isBlank() || uid.length>128) return null
        readableDatabase.rawQuery("SELECT id,name,father,cnic,qualification,grade,photo_uri,firebase_uid,username FROM teachers WHERE firebase_uid=? LIMIT 1",arrayOf(uid)).use {
            return if(it.moveToFirst()) Teacher(it.getLong(0),it.getString(1) ?: "",it.getString(2) ?: "",it.getString(3) ?: "",it.getString(4) ?: "",it.getString(5) ?: "",it.getString(6) ?: "",it.getString(7) ?: "",it.getString(8) ?: "") else null
        }
    }
    /** Apply only the minimized trusted cloud fields to the already linked local teacher. */
    fun updateTeacherCloudProfile(uid:String, name:String, qualification:String, grade:String):Boolean {
        if(uid.isBlank() || uid.length>128 || name.isBlank() || name.length>200 ||
            qualification.length>160 || grade.isBlank() || grade.length>80) return false
        val values=ContentValues().apply {
            put("name",name.trim())
            put("qualification",qualification.trim())
            put("grade",grade.trim())
        }
        return writableDatabase.update("teachers",values,"firebase_uid=?",arrayOf(uid))>0
    }
    /**
     * First-install bootstrap for a Firebase-authenticated teacher. The cloud profile
     * contains only name, qualification and assigned class; no CNIC, father name,
     * local password or photo is downloaded. The Firebase UID is the unique link.
     */
    fun bootstrapTeacherFromCloud(uid:String, name:String, qualification:String, grade:String):Teacher? {
        if(uid.isBlank() || uid.length>128 || name.isBlank() || name.length>200 ||
            qualification.length>160 || grade.isBlank() || grade.length>80) return null
        teacherByFirebaseUid(uid)?.let { existing ->
            updateTeacherCloudProfile(uid,name,qualification,grade)
            return teacherByFirebaseUid(uid) ?: existing
        }
        val suffix=java.security.MessageDigest.getInstance("SHA-256")
            .digest(uid.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val generatedUsername="cloud_$suffix"
        val generatedPassword=java.util.UUID.randomUUID().toString()
        val values=ContentValues().apply {
            put("name",name.trim())
            put("father","")
            putNull("cnic")
            put("qualification",qualification.trim())
            put("grade",grade.trim())
            put("username",generatedUsername)
            put("password",TeacherPassword.hash(generatedPassword))
            put("password_change_required",0)
            put("firebase_uid",uid)
            put("photo_uri","")
        }
        val id=try {
            writableDatabase.insertOrThrow("teachers",null,values)
        } catch (_:Exception) {
            return teacherByFirebaseUid(uid)
        }
        if(id<=0L) return null
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO teacher_permissions(teacher_id) VALUES(?)",
            arrayOf(id)
        )
        recordSessionActivity("TEACHER_CLOUD_BOOTSTRAP","Teacher",generatedUsername,
            "Minimal teacher profile created from trusted Firebase profile; no private identity fields downloaded")
        return Teacher(id,name.trim(),"","",qualification.trim(),grade.trim(),"",uid,generatedUsername)
    }

    fun linkTeacherFirebaseUid(teacherId:Long, uid:String):String? {
        if(teacherId<=0L || uid.length>128) return "Invalid teacher or Firebase UID."
        val normalized=uid.trim()
        if(normalized.isNotEmpty()) {
            val duplicate=readableDatabase.rawQuery("SELECT id FROM teachers WHERE firebase_uid=? AND id<>? LIMIT 1",arrayOf(normalized,teacherId.toString())).use { it.moveToFirst() }
            if(duplicate) return "This Firebase account is already linked to another teacher."
        }
        val values=ContentValues().apply { if(normalized.isBlank()) putNull("firebase_uid") else put("firebase_uid",normalized) }
        return try {
            if(writableDatabase.update("teachers",values,"id=?",arrayOf(teacherId.toString()))>0) null else "Teacher account not found."
        } catch (_:android.database.sqlite.SQLiteConstraintException) {
            "This Firebase account is already linked to another teacher."
        }
    }
    var lastTemporaryTeacherPassword: String = ""
        private set

    private fun generateTemporaryTeacherPassword(length: Int = 20): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#"
        val random = java.security.SecureRandom()
        return (1..length.coerceIn(16, 64)).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
    }

    private fun teacherValidationError(name:String,father:String,cnic:String,qualification:String,grade:String):String? {
        val normalizedCnic=cnic.trim().replace("-","").replace(" ","")
        if(name.isBlank()) return "Teacher name is required."
        if(name.trim().length>200 || father.trim().length>200) return "Teacher and father names must be 200 characters or fewer."
        if(normalizedCnic.length!=13 || !normalizedCnic.all { it.isDigit() }) return "Enter a valid 13-digit CNIC."
        if(qualification.trim().length>120) return "Qualification must be 120 characters or fewer."
        if(grade.trim().length>80) return "Class/grade must be 80 characters or fewer."
        return null
    }
    private fun teacherIdentityExists(cnic:String,excludeId:Long=-1L):Boolean {
        val normalized=cnic.trim().replace("-","").replace(" ","")
        if(normalized.isBlank()) return true
        return readableDatabase.rawQuery(
            "SELECT 1 FROM teachers WHERE id<>? AND (replace(replace(trim(cnic),'-',''),' ','')=? OR replace(replace(trim(username),'-',''),' ','')=?) LIMIT 1",
            arrayOf(excludeId.toString(),normalized,normalized)
        ).use { it.moveToFirst() }
    }
    fun addTeacher(name:String,father:String,cnic:String,qualification:String,grade:String,photoUri:String,passwordLength:Int=20):Boolean {
        if(teacherValidationError(name,father,cnic,qualification,grade)!=null || teacherIdentityExists(cnic)) { lastTemporaryTeacherPassword=""; cleanupPhotoIfUnreferenced(photoUri); return false }
        lastTemporaryTeacherPassword = generateTemporaryTeacherPassword(passwordLength)
        val v=ContentValues().apply { put("name",name.trim());put("father",father.trim());put("cnic",cnic.trim());put("qualification",qualification.trim());put("grade",grade.trim());put("photo_uri",photoUri);put("username",cnic.trim());put("password",TeacherPassword.hash(lastTemporaryTeacherPassword));put("password_change_required",1) }
        val id=writableDatabase.insertWithOnConflict("teachers",null,v,SQLiteDatabase.CONFLICT_IGNORE)
        if(id == -1L) { lastTemporaryTeacherPassword = ""; cleanupPhotoIfUnreferenced(photoUri); return false }
        writableDatabase.execSQL("INSERT OR IGNORE INTO teacher_permissions(teacher_id) VALUES(?)", arrayOf(id))
        return true
    }
    fun updateTeacher(id:Long,name:String,father:String,cnic:String,qualification:String,grade:String,photoUri:String):Boolean {
        if(teacherValidationError(name,father,cnic,qualification,grade)!=null || teacherIdentityExists(cnic,id)) { cleanupPhotoIfUnreferenced(photoUri); return false }
        val old=readableDatabase.rawQuery("SELECT photo_uri FROM teachers WHERE id=?",arrayOf(id.toString())).use {
            if(it.moveToFirst()) it.getString(0) ?: "" else ""
        }
        val values=ContentValues().apply {
            put("name",name.trim());put("father",father.trim());put("cnic",cnic.trim())
            put("qualification",qualification.trim());put("grade",grade.trim());put("photo_uri",photoUri)
        }
        val updated=try { writableDatabase.update("teachers",values,"id=?",arrayOf(id.toString())) > 0 } catch (_:android.database.sqlite.SQLiteConstraintException) { false }
        if(updated && old.isNotBlank() && old!=photoUri) cleanupPhotoIfUnreferenced(old)
        if(!updated) cleanupPhotoIfUnreferenced(photoUri)
        return updated
    }
    fun deleteTeacher(id:Long) {
        val old=readableDatabase.rawQuery("SELECT photo_uri FROM teachers WHERE id=?",arrayOf(id.toString())).use {
            if(it.moveToFirst()) it.getString(0) ?: "" else ""
        }
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete("teacher_permissions","teacher_id=?",arrayOf(id.toString()))
            writableDatabase.delete("teachers","id=?",arrayOf(id.toString()))
            recordAdminAction("DELETE_TEACHER","TEACHER",id.toString())
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
        if(old.isNotBlank()) cleanupPhotoIfUnreferenced(old)
    }
    fun resetTeacherPassword(id:Long,passwordLength:Int=20):Boolean {
        lastTemporaryTeacherPassword = generateTemporaryTeacherPassword(passwordLength)
        val values=ContentValues().apply { put("password",TeacherPassword.hash(lastTemporaryTeacherPassword));put("password_change_required",1) }
        val changed = writableDatabase.update("teachers",values,"id=?",arrayOf(id.toString())) > 0
        if(changed) recordAdminAction("RESET_TEACHER_PASSWORD","TEACHER",id.toString(),"Temporary password issued; change required")
        if(!changed) lastTemporaryTeacherPassword = ""
        return changed
    }
    fun teacherNeedsPasswordChange(id:Long):Boolean {
        return readableDatabase.rawQuery("SELECT password_change_required FROM teachers WHERE id=?",arrayOf(id.toString())).use {
            it.moveToFirst() && it.getInt(0) == 1
        }
    }
    fun authenticateTeacher(login:String, pass:String):Teacher? {
        val row = readableDatabase.rawQuery("SELECT id,name,father,cnic,qualification,grade,password FROM teachers WHERE username=? OR cnic=? LIMIT 1", arrayOf(login,login)).use {
            if(it.moveToFirst()) arrayOf(it.getLong(0),it.getString(1) ?: "",it.getString(2) ?: "",it.getString(3) ?: "",it.getString(4) ?: "",it.getString(5) ?: "",it.getString(6) ?: "") else null
        } ?: return null
        val stored = row[6] as String
        if(!TeacherPassword.verify(pass,stored)) return null
        if(!TeacherPassword.isHashed(stored)) {
            val upgraded = ContentValues().apply { put("password",TeacherPassword.hash(pass)) }
            writableDatabase.update("teachers",upgraded,"id=?",arrayOf((row[0] as Long).toString()))
        }
        return Teacher(row[0] as Long,row[1] as String,row[2] as String,row[3] as String,row[4] as String,row[5] as String)
    }
    fun changeTeacherCredentials(id:Long,newUsername:String,oldPassword:String,newPassword:String):String? {
        if(newUsername.isBlank()) return "Username cannot be blank."
        TeacherPassword.validateNewPassword(newPassword)?.let { return it }
        val stored = readableDatabase.rawQuery("SELECT password FROM teachers WHERE id=?",arrayOf(id.toString())).use {
            if(it.moveToFirst()) it.getString(0) ?: "" else return "Teacher account not found."
        }
        if(!TeacherPassword.verify(oldPassword,stored)) return "Current password is incorrect."
        val duplicate = readableDatabase.rawQuery("SELECT id FROM teachers WHERE username=? AND id<>?",arrayOf(newUsername,id.toString())).use { it.moveToFirst() }
        if(duplicate) return "That username is already in use."
        val values=ContentValues().apply { put("username",newUsername);put("password",TeacherPassword.hash(newPassword));put("password_change_required",0) }
        writableDatabase.update("teachers",values,"id=?",arrayOf(id.toString()))
        return null
    }
    fun permission(teacherId:Long, key:String):Boolean {
        val allowed=setOf("attendance","students","reports","sms","teacher_manage")
        if(key !in allowed) return false
        readableDatabase.rawQuery("SELECT $key FROM teacher_permissions WHERE teacher_id=?", arrayOf(teacherId.toString())).use { return it.moveToFirst() && it.getInt(0)==1 }
    }
    fun applyCloudTeacherPermissions(teacherId:Long, permissions:Map<String,Boolean>):Boolean {
        val allowed=listOf("attendance","students","reports","sms","teacher_manage")
        if(teacherId<=0L || allowed.any { permissions[it]==null }) return false
        val values=ContentValues().apply { allowed.forEach { put(it,if(permissions[it]==true) 1 else 0) } }
        val changed=writableDatabase.update("teacher_permissions",values,"teacher_id=?",arrayOf(teacherId.toString()))
        if(changed>0) recordSessionActivity("CLOUD_TEACHER_PERMISSIONS_SYNCED","Teacher","Cloud","branch=$branchId")
        return changed>0
    }
    fun setPermission(teacherId:Long,key:String,enabled:Boolean) {
        val allowed=setOf("attendance","students","reports","sms","teacher_manage")
        if(key !in allowed || teacherId<=0L) return
        val previous=permission(teacherId,key)
        if(previous==enabled) return
        val values=ContentValues().apply { put(key,if(enabled) 1 else 0) }
        val changed=writableDatabase.update("teacher_permissions",values,"teacher_id=?", arrayOf(teacherId.toString()))
        if(changed>0) {
            val detail="permission=$key; previous=$previous; new=$enabled; branch=$branchId"
            recordAdminAction("UPDATE_TEACHER_PERMISSION","TEACHER",teacherId.toString(),detail)
            recordSessionActivity("TEACHER_PERMISSION_CHANGED","Admin","Admin",detail)
        }
    }
    fun mark(studentId:Long,status:String,actorRole:String="Unknown",teacherId:Long?=null) {
        if(status !in setOf("Present","Absent","Late")) return
        if(actorRole=="Teacher" && (teacherId==null || !permission(teacherId,"attendance"))) return
        if(actorRole!="Admin" && actorRole!="Teacher") return
        val activeStudent=readableDatabase.rawQuery("SELECT grade FROM students WHERE id=? AND active=1",arrayOf(studentId.toString())).use {
            if(it.moveToFirst()) it.getString(0)?.trim() ?: "" else null
        } ?: return
        if(actorRole=="Teacher" && !activeStudent.equals(teacherAssignedGrade(teacherId!!),true)) return
        val day=pakistanDateTime("yyyy-MM-dd")
        val now=pakistanDateTime("yyyy-MM-dd HH:mm:ss")
        val database=writableDatabase
        database.beginTransaction()
        try {
            val old=database.rawQuery("SELECT status FROM attendance WHERE student_id=? AND day=?",arrayOf(studentId.toString(),day)).use { if(it.moveToFirst()) it.getString(0) else "Not marked" }
            val studentName=database.rawQuery("SELECT name FROM students WHERE id=?",arrayOf(studentId.toString())).use { if(it.moveToFirst()) it.getString(0) ?: "" else "" }
            val v=ContentValues().apply { put("student_id",studentId);put("day",day);put("status",status);put("marked_at",now) }
            database.insertWithOnConflict("attendance",null,v,SQLiteDatabase.CONFLICT_REPLACE)
            supersedePendingAttendanceConflict(database,studentId,day,now,actorRole)
            val outbox=ContentValues().apply { put("entity_type","attendance");put("entity_key","attendance_${studentId}_$day");put("student_id",studentId);put("day",day);put("status",status);put("marked_at",now);put("state","PENDING");put("created_at",now) }
            database.insertWithOnConflict("sync_outbox",null,outbox,SQLiteDatabase.CONFLICT_REPLACE)
            if(old!=status) {
                val audit=ContentValues().apply { put("student_id",studentId);put("student_name",studentName);put("day",day);put("old_status",old);put("new_status",status);put("changed_at",now);put("actor_role",actorRole);if(teacherId!=null) put("teacher_id",teacherId) }
                database.insert("attendance_audit",null,audit)
            }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
    }
    /** Atomically mark a manually reviewed group-photo selection Present. */
    fun markGroupPhotoAttendance(studentIds:List<Long>, actorRole:String, teacherId:Long?=null):Int {
        val ids=studentIds.distinct()
        if(ids.isEmpty() || ids.any { it<=0L }) return 0
        if(actorRole=="Teacher" && teacherId==null) return 0
        if(actorRole!="Admin" && actorRole!="Teacher") return 0
        val assigned=if(actorRole=="Teacher") teacherAssignedGrade(teacherId!!) else ""
        val studentNames=linkedMapOf<Long,String>()
        ids.forEach { id ->
            val row=readableDatabase.rawQuery(
                "SELECT name,grade FROM students WHERE id=? AND active=1",
                arrayOf(id.toString())
            ).use { if(it.moveToFirst()) (it.getString(0) ?: "") to (it.getString(1) ?: "") else null }
                ?: return 0
            if(actorRole=="Teacher" && !row.second.trim().equals(assigned.trim(),true)) return 0
            studentNames[id]=row.first
        }
        val day=pakistanDateTime("yyyy-MM-dd")
        if(isSchoolClosed(day)) return 0
        val now=pakistanDateTime("yyyy-MM-dd HH:mm:ss")
        val cutoffPrefs=context.getSharedPreferences("school_notification_settings",Context.MODE_PRIVATE)
        val cutoffHour=cutoffPrefs.getInt("attendance_cutoff_hour",9)
        val cutoffMinute=cutoffPrefs.getInt("attendance_cutoff_minute",0)
        val karachiNow=java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Karachi"))
        val currentMinutes=karachiNow.get(java.util.Calendar.HOUR_OF_DAY)*60+karachiNow.get(java.util.Calendar.MINUTE)
        val attendanceStatus=if(currentMinutes>=cutoffHour*60+cutoffMinute) "Late" else "Present"
        val database=writableDatabase
        database.beginTransaction()
        try {
            ids.forEach { id ->
                val old=database.rawQuery(
                    "SELECT status FROM attendance WHERE student_id=? AND day=?",
                    arrayOf(id.toString(),day)
                ).use { if(it.moveToFirst()) it.getString(0) ?: "Not marked" else "Not marked" }
                val values=ContentValues().apply {
                    put("student_id",id);put("day",day);put("status",attendanceStatus);put("marked_at",now)
                }
                check(database.insertWithOnConflict("attendance",null,values,SQLiteDatabase.CONFLICT_REPLACE)!=-1L) {
                    "Could not save group-photo attendance."
                }
                supersedePendingAttendanceConflict(database,id,day,now,actorRole)
                val outbox=ContentValues().apply {
                    put("entity_type","attendance");put("entity_key","attendance_${id}_$day")
                    put("student_id",id);put("day",day);put("status",attendanceStatus)
                    put("marked_at",now);put("state","PENDING");put("created_at",now)
                }
                check(database.insertWithOnConflict("sync_outbox",null,outbox,SQLiteDatabase.CONFLICT_REPLACE)!=-1L) {
                    "Could not queue group-photo attendance for cloud sync."
                }
                if(old!=attendanceStatus) {
                    val audit=ContentValues().apply {
                        put("student_id",id);put("student_name",studentNames[id] ?: "")
                        put("day",day);put("old_status",old);put("new_status",attendanceStatus)
                        put("changed_at",now);put("actor_role","${actorRole} (automatic face recognition)")
                        if(teacherId!=null) put("teacher_id",teacherId)
                    }
                    check(database.insert("attendance_audit",null,audit)!=-1L) {
                        "Could not write group-photo attendance audit."
                    }
                }
            }
            database.setTransactionSuccessful()
            return ids.size
        } finally {
            database.endTransaction()
        }
    }

    fun teacherAttendanceSummary(fromDay:String,toDay:String):List<TeacherAttendanceSummary> {
        val out=mutableListOf<TeacherAttendanceSummary>()
        readableDatabase.rawQuery("SELECT t.id,t.name,COUNT(a.id),COALESCE(SUM(CASE WHEN a.new_status='Present' THEN 1 ELSE 0 END),0),COALESCE(SUM(CASE WHEN a.new_status='Absent' THEN 1 ELSE 0 END),0),COALESCE(SUM(CASE WHEN a.new_status='Late' THEN 1 ELSE 0 END),0) FROM teachers t LEFT JOIN attendance_audit a ON a.teacher_id=t.id AND a.day>=? AND a.day<=? GROUP BY t.id,t.name ORDER BY t.name",arrayOf(fromDay,toDay)).use {
            while(it.moveToNext()) out.add(TeacherAttendanceSummary(it.getLong(0),it.getString(1) ?: "",it.getInt(2),it.getInt(3),it.getInt(4),it.getInt(5)))
        }
        return out
    }
    fun auditHistory(fromDay:String="",toDay:String="",search:String="",limit:Int=1000):List<AttendanceAuditRecord> {
        val out=mutableListOf<AttendanceAuditRecord>()
        val sql="SELECT a.student_name,a.day,a.old_status,a.new_status,a.changed_at,a.actor_role,COALESCE(t.name,'') FROM attendance_audit a LEFT JOIN teachers t ON t.id=a.teacher_id WHERE (?='' OR a.day>=?) AND (?='' OR a.day<=?) AND (?='' OR a.student_name LIKE '%'||?||'%' OR a.actor_role LIKE '%'||?||'%' OR t.name LIKE '%'||?||'%') ORDER BY a.id DESC LIMIT ?"
        readableDatabase.rawQuery(sql,arrayOf(fromDay,fromDay,toDay,toDay,search,search,search,search,limit.toString())).use {
            while(it.moveToNext()) out.add(AttendanceAuditRecord(it.getString(0) ?: "",it.getString(1) ?: "",it.getString(2) ?: "",it.getString(3) ?: "",it.getString(4) ?: "",it.getString(5) ?: "",it.getString(6) ?: ""))
        }
        return out
    }
    fun status(studentId:Long):String {
        val day=pakistanDateTime("yyyy-MM-dd")
        readableDatabase.rawQuery("SELECT status FROM attendance WHERE student_id=? AND day=?", arrayOf(studentId.toString(),day)).use { return if(it.moveToFirst()) it.getString(0) else "Not marked" }
    }
    fun attendanceStatusForDate(studentId:Long,day:String):String {
        readableDatabase.rawQuery("SELECT status FROM attendance WHERE student_id=? AND day=?",arrayOf(studentId.toString(),day)).use {
            return if(it.moveToFirst()) it.getString(0) ?: "Not marked" else "Not marked"
        }
    }
    fun correctAttendanceForDate(studentId:Long,day:String,status:String,actorRole:String="Admin",teacherId:Long?=null):Boolean {
        if(actorRole=="Teacher" && (teacherId==null || !permission(teacherId,"attendance"))) return false
        if(actorRole!="Admin" && actorRole!="Teacher") return false
        val activeStudent=readableDatabase.rawQuery("SELECT grade FROM students WHERE id=? AND active=1",arrayOf(studentId.toString())).use {
            if(it.moveToFirst()) it.getString(0)?.trim() ?: "" else null
        } ?: return false
        if(actorRole=="Teacher" && !activeStudent.equals(teacherAssignedGrade(teacherId!!),true)) return false
        if(status !in setOf("Present","Absent","Late") || !Regex("\\d{4}-\\d{2}-\\d{2}").matches(day)) return false
        val parsed=runCatching { SimpleDateFormat("yyyy-MM-dd",Locale.US).apply { isLenient=false }.parse(day) }.getOrNull() ?: return false
        if(SimpleDateFormat("yyyy-MM-dd",Locale.US).format(parsed)!=day) return false
        val database=writableDatabase
        val now=pakistanDateTime("yyyy-MM-dd HH:mm:ss")
        database.beginTransaction()
        try {
            val student=database.rawQuery("SELECT name FROM students WHERE id=?",arrayOf(studentId.toString())).use { if(it.moveToFirst()) it.getString(0) ?: "" else return false }
            val old=database.rawQuery("SELECT status FROM attendance WHERE student_id=? AND day=?",arrayOf(studentId.toString(),day)).use { if(it.moveToFirst()) it.getString(0) else "Not marked" }
            val values=ContentValues().apply { put("student_id",studentId);put("day",day);put("status",status);put("marked_at",now) }
            database.insertWithOnConflict("attendance",null,values,SQLiteDatabase.CONFLICT_REPLACE)
            supersedePendingAttendanceConflict(database,studentId,day,now,"${actorRole} (newer correction)")
            val outbox=ContentValues().apply { put("entity_type","attendance");put("entity_key","attendance_${studentId}_$day");put("student_id",studentId);put("day",day);put("status",status);put("marked_at",now);put("state","PENDING");put("created_at",now) }
            database.insertWithOnConflict("sync_outbox",null,outbox,SQLiteDatabase.CONFLICT_REPLACE)
            if(old!=status) {
                val audit=ContentValues().apply { put("student_id",studentId);put("student_name",student);put("day",day);put("old_status",old);put("new_status",status);put("changed_at",now);put("actor_role","$actorRole (historical correction)") }
                database.insert("attendance_audit",null,audit)
            }
            database.setTransactionSuccessful()
            return true
        } finally { database.endTransaction() }
    }
    fun todayCount(status:String):Int {
        val day=pakistanDateTime("yyyy-MM-dd")
        readableDatabase.rawQuery("SELECT COUNT(*) FROM attendance WHERE day=? AND status=?",arrayOf(day,status)).use { it.moveToFirst();return it.getInt(0) }
    }
    fun studentAttendanceSummary(fromDay:String,toDay:String,gradeFilter:String=""):List<StudentAttendanceSummary> {
        val out=mutableListOf<StudentAttendanceSummary>()
        val sql="SELECT s.id,s.name,s.father,s.grade,COUNT(a.id),COALESCE(SUM(CASE WHEN a.status='Present' THEN 1 ELSE 0 END),0),COALESCE(SUM(CASE WHEN a.status='Absent' THEN 1 ELSE 0 END),0),COALESCE(SUM(CASE WHEN a.status='Late' THEN 1 ELSE 0 END),0) FROM students s LEFT JOIN attendance a ON a.student_id=s.id AND a.day>=? AND a.day<=? WHERE s.active=1 AND (?='' OR s.grade=?) GROUP BY s.id,s.name,s.father,s.grade ORDER BY s.grade,s.name"
        readableDatabase.rawQuery(sql,arrayOf(fromDay,toDay,gradeFilter,gradeFilter)).use {
            while(it.moveToNext()) out.add(StudentAttendanceSummary(it.getLong(0),it.getString(1) ?: "",it.getString(2) ?: "",it.getString(3) ?: "",it.getInt(4),it.getInt(5),it.getInt(6),it.getInt(7)))
        }
        return out
    }
    fun classAttendanceSummary(fromDay:String,toDay:String):List<ClassAttendanceSummary> {
        val out=mutableListOf<ClassAttendanceSummary>()
        val sql="SELECT s.grade,COUNT(DISTINCT s.id),COUNT(DISTINCT CASE WHEN a.id IS NOT NULL THEN s.id END),COALESCE(SUM(CASE WHEN a.status='Present' THEN 1 ELSE 0 END),0),COALESCE(SUM(CASE WHEN a.status='Absent' THEN 1 ELSE 0 END),0),COALESCE(SUM(CASE WHEN a.status='Late' THEN 1 ELSE 0 END),0) FROM students s LEFT JOIN attendance a ON a.student_id=s.id AND a.day>=? AND a.day<=? WHERE s.active=1 GROUP BY s.grade ORDER BY s.grade"
        readableDatabase.rawQuery(sql,arrayOf(fromDay,toDay)).use {
            while(it.moveToNext()) out.add(ClassAttendanceSummary(it.getString(0) ?: "",it.getInt(1),it.getInt(2),it.getInt(3),it.getInt(4),it.getInt(5)))
        }
        return out
    }
    fun studentMonthAttendance(studentId:Long,year:Int,month:Int):List<StudentDayAttendance> {
        if(month !in 1..12 || year !in 2000..2100) return emptyList()
        val start="$year-${month.toString().padStart(2,'0')}-01"
        val cal=Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Karachi")).apply { set(year,month-1,1) }
        val max=cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val end="$year-${month.toString().padStart(2,'0')}-${max.toString().padStart(2,'0')}"
        val out=mutableListOf<StudentDayAttendance>()
        readableDatabase.rawQuery("SELECT day,status FROM attendance WHERE student_id=? AND day>=? AND day<=?",arrayOf(studentId.toString(),start,end)).use {
            while(it.moveToNext()) {
                val day=it.getString(0) ?: ""
                val number=day.takeLast(2).toIntOrNull() ?: continue
                out.add(StudentDayAttendance(number,it.getString(1) ?: ""))
            }
        }
        return out
    }
    fun attendanceHistory(fromDay:String, toDay:String, gradeFilter:String = ""):List<AttendanceRecord> {
        val out=mutableListOf<AttendanceRecord>()
        val sql = "SELECT s.name,s.father,s.grade,a.day,a.status,a.marked_at FROM attendance a INNER JOIN students s ON s.id=a.student_id WHERE a.day>=? AND a.day<=? AND (?='' OR s.grade=?) ORDER BY a.day DESC,s.grade,s.name"
        readableDatabase.rawQuery(sql,arrayOf(fromDay,toDay,gradeFilter,gradeFilter)).use {
            while(it.moveToNext()) out.add(AttendanceRecord(it.getString(0) ?: "",it.getString(1) ?: "",it.getString(2) ?: "",it.getString(3) ?: "",it.getString(4) ?: "",it.getString(5) ?: ""))
        }
        return out
    }
    fun markUnmarkedAbsentAfterCutoff(cutoffHour:Int = 9, cutoffMinute:Int = 0):Int {
        val now=java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Karachi"))
        val currentMinutes=now.get(java.util.Calendar.HOUR_OF_DAY)*60+now.get(java.util.Calendar.MINUTE)
        if(currentMinutes < cutoffHour*60+cutoffMinute) return 0
        val day=pakistanDateTime("yyyy-MM-dd")
        if(isSchoolClosed(day)) return 0
        val stamp=pakistanDateTime("yyyy-MM-dd HH:mm:ss")
        val database=writableDatabase
        var insertedCount=0
        database.beginTransaction()
        try {
            // Query only after taking the write transaction so the foreground screen and
            // WorkManager cannot both report the same students as newly auto-marked.
            val ids=mutableListOf<Long>()
            database.rawQuery(
                "SELECT id FROM students WHERE active=1 AND id NOT IN (SELECT student_id FROM attendance WHERE day=?) AND id NOT IN (SELECT student_id FROM student_leave_requests WHERE state='APPROVED' AND start_day<=? AND end_day>=?)",
                arrayOf(day,day,day)
            ).use { cursor -> while(cursor.moveToNext()) ids.add(cursor.getLong(0)) }
            ids.forEach { id ->
                val values=ContentValues().apply {
                    put("student_id",id);put("day",day);put("status","Absent");put("marked_at",stamp)
                }
                val inserted=database.insertWithOnConflict("attendance",null,values,SQLiteDatabase.CONFLICT_IGNORE)
                if(inserted != -1L) {
                    insertedCount++
                    val outbox=ContentValues().apply {
                        put("entity_type","attendance");put("entity_key","attendance_${id}_$day")
                        put("student_id",id);put("day",day);put("status","Absent")
                        put("marked_at",stamp);put("state","PENDING");put("created_at",stamp)
                    }
                    database.insertWithOnConflict("sync_outbox",null,outbox,SQLiteDatabase.CONFLICT_IGNORE)
                    val name=database.rawQuery("SELECT name FROM students WHERE id=?",arrayOf(id.toString())).use {
                        if(it.moveToFirst()) it.getString(0) ?: "" else ""
                    }
                    val audit=ContentValues().apply {
                        put("student_id",id);put("student_name",name);put("day",day)
                        put("old_status","Not marked");put("new_status","Absent")
                        put("changed_at",stamp);put("actor_role","System (auto cutoff)")
                    }
                    database.insert("attendance_audit",null,audit)
                }
            }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        return insertedCount
    }
}

@Composable
fun SchoolApp(initialDb: SchoolDb) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val startupBranchId = remember { SchoolBranchRegistry.activeId(context) }
    val startupBranch = SchoolBranchRegistry.all(context).firstOrNull { it.id==startupBranchId }
        ?: SchoolBranch("main","Main Campus","aljaffar_school.db")
    var currentDb by remember {
        mutableStateOf(
            if(startupBranch.id=="main") initialDb
            else {
                initialDb.close()
                SchoolDb(context,startupBranch.id,startupBranch.databaseName).also { it.ensureSchoolFeatures() }
            }
        )
    }
    val db = currentDb
    val savedLoginPrefs = remember { context.getSharedPreferences("school_saved_login",android.content.Context.MODE_PRIVATE) }
    var rememberLogin by remember { mutableStateOf(savedLoginPrefs.getBoolean("remember_login",false)) }
    var showPassword by remember { mutableStateOf(false) }
    var loggedIn by remember { mutableStateOf(false) }
    var role by remember { mutableStateOf(savedLoginPrefs.getString("role","Admin") ?: "Admin") }
    var teacherId by remember { mutableLongStateOf(-1L) }
    var username by remember { mutableStateOf(if(savedLoginPrefs.getBoolean("remember_login",false)) savedLoginPrefs.getString("username","") ?: "" else "") }
    var password by remember { mutableStateOf("") }
    val saveLoginChoice:(String,String)->Unit = { selectedRole,selectedUsername ->
        if(rememberLogin) savedLoginPrefs.edit().putBoolean("remember_login",true)
            .putString("role",selectedRole).putString("username",selectedUsername.trim()).apply()
        else savedLoginPrefs.edit().clear().apply()
    }
    var page by remember { mutableStateOf("Home") }
    val pageHistory = remember { mutableStateListOf<String>() }
    var moreMenuExpanded by remember { mutableStateOf(false) }
    val navigateTo: (String) -> Unit = { destination ->
        if (destination != page) {
            pageHistory.add(page)
            page = destination
        }
        moreMenuExpanded = false
    }
    val navigateBack: () -> Unit = {
        if (pageHistory.isNotEmpty()) page = pageHistory.removeAt(pageHistory.lastIndex)
        else page = "Home"
        moreMenuExpanded = false
    }
    var refresh by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var mustChangeTeacherPassword by remember { mutableStateOf(false) }
    val loginSecurityPrefs = remember { context.getSharedPreferences("school_login_security", android.content.Context.MODE_PRIVATE) }
    val sessionPrefs = remember { context.getSharedPreferences("school_session_security",android.content.Context.MODE_PRIVATE) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner,sessionPrefs) {
        val observer=LifecycleEventObserver { _,event ->
            if(event==Lifecycle.Event.ON_RESUME && sessionPrefs.getBoolean("session_active",false)) {
                val backgroundedAt=sessionPrefs.getLong("backgrounded_at",0L)
                val timeoutMs=sessionPrefs.getLong("timeout_ms",5L*60L*1000L).coerceIn(60_000L,60L*60L*1000L)
                if(backgroundedAt>0L && System.currentTimeMillis()-backgroundedAt>=timeoutMs) {
                    db.recordSessionActivity("SESSION_EXPIRED",role,username,"Background timeout")
                    sessionPrefs.edit().putBoolean("session_active",false).remove("backgrounded_at").remove("force_logout").apply()
                    FirebaseAuth.getInstance().signOut()
                    loggedIn=false;role="Admin";teacherId=-1L;username="";password=""
                    mustChangeTeacherPassword=false;page="Home";pageHistory.clear();moreMenuExpanded=false
                    error="Your session expired after being in the background. Please sign in again."
                } else sessionPrefs.edit().remove("backgrounded_at").apply()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var selectedBranchId by remember { mutableStateOf(startupBranchId) }
    var branchMenuExpanded by remember { mutableStateOf(false) }
    val availableBranches = SchoolBranchRegistry.all(context)
    val selectedBranch = availableBranches.firstOrNull { it.id==selectedBranchId } ?: availableBranches.first()
    val cloudScope = rememberCoroutineScope()

    // Only Firebase-authenticated teachers get class-scoped live listeners.
    // Local/offline teacher login deliberately has no Firebase cloud session.
    LaunchedEffect(loggedIn, role, teacherId, selectedBranchId) {
        if (!loggedIn || role != "Teacher" || teacherId <= 0L) return@LaunchedEffect
        val user = FirebaseAuth.getInstance().currentUser ?: return@LaunchedEffect
        var repository: CloudSchoolRepository? = null
        var studentListener: com.google.firebase.firestore.ListenerRegistration? = null
        var attendanceListener: com.google.firebase.firestore.ListenerRegistration? = null
        try {
            val claims = user.getIdToken(true).await().claims
            val schoolId = resolveCloudSchoolId(claims, db.branchId) ?: return@LaunchedEffect
            val classIds = (claims["classIds"] as? List<*>)?.filterIsInstance<String>()?.map { it.trim() }?.toSet() ?: emptySet()
            val localGrade = db.teacherAssignedGrade(teacherId)
            if (claims["role"] != "teacher" || claims["cloudSyncEnabled"] != true ||
                !schoolId.matches(Regex("[A-Za-z0-9_-]{3,64}")) ||
                localGrade.isBlank() || localGrade !in classIds) {
                return@LaunchedEffect
            }
            val allowedClasses = setOf(localGrade)
            val repo = CloudSchoolRepository()
            repository = repo
            var latestAttendanceRecords: List<Map<String,Any>> = emptyList()
            studentListener = repo.observeStudentsForTeacher(
                schoolId, listOf(localGrade),
                onData = { records ->
                    cloudScope.launch {
                        withContext(Dispatchers.IO) {
                            db.mergeCloudStudents(records, allowedClasses)
                            db.mergeCloudAttendance(latestAttendanceRecords, teacherId, allowedClasses)
                        }
                        refresh++
                    }
                },
                onError = { issue ->
                    Toast.makeText(context, "Teacher student cloud read failed: ${issue.localizedMessage}", Toast.LENGTH_LONG).show()
                }
            )
            val today = pakistanDateTime("yyyy-MM-dd")
            attendanceListener = repo.observeAttendanceForTeacher(
                schoolId, today, listOf(localGrade),
                onData = { records ->
                    latestAttendanceRecords = records
                    cloudScope.launch {
                        withContext(Dispatchers.IO) { db.mergeCloudAttendance(records, teacherId, allowedClasses) }
                        refresh++
                    }
                },
                onError = { issue ->
                    Toast.makeText(context, "Teacher attendance cloud read failed: ${issue.localizedMessage}", Toast.LENGTH_LONG).show()
                }
            )
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (issue: Exception) {
            Toast.makeText(context, "Teacher cloud sync unavailable: ${issue.localizedMessage}", Toast.LENGTH_LONG).show()
        } finally {
            repository?.removeListener(studentListener)
            repository?.removeListener(attendanceListener)
        }
    }

    if (!loggedIn) {
        Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FE)).padding(24.dp), horizontalAlignment=Alignment.CenterHorizontally, verticalArrangement=Arrangement.Center) {
            Text("🎓", fontSize=64.sp)
            Text("AL JAFFAR", fontSize=30.sp, fontWeight=FontWeight.ExtraBold, color=Blue)
            Text("PUBLIC SCHOOL", fontSize=24.sp, fontWeight=FontWeight.Bold, color=Blue)
            Text("Smart Attendance System", color=Color.DarkGray)
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth()) {
                OutlinedButton(onClick={branchMenuExpanded=true},modifier=Modifier.fillMaxWidth()) {
                    Text("Branch: ${selectedBranch.name}  ▾")
                }
                DropdownMenu(expanded=branchMenuExpanded,onDismissRequest={branchMenuExpanded=false}) {
                    availableBranches.forEach { branch ->
                        DropdownMenuItem(text={Text(branch.name)},onClick={
                            val chosen=SchoolBranchRegistry.select(context,branch.id)
                            selectedBranchId=chosen.id
                            val nextDb=SchoolDb(context,chosen.id,chosen.databaseName).also { it.ensureSchoolFeatures() }
                            val previousDb=currentDb
                            currentDb=nextDb
                            if(previousDb!==nextDb) previousDb.close()
                            branchMenuExpanded=false
                            error=""
                            page="Home"
                        })
                    }
                }
            }
            Text("Branch records are kept separate on this device.",fontSize=11.sp,color=Color.Gray)
            Spacer(Modifier.height(12.dp))
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilterChip(selected=role=="Admin",onClick={role="Admin"},label={Text("Admin")},modifier=Modifier.weight(1f))
                FilterChip(selected=role=="Teacher",onClick={role="Teacher"},label={Text("Teacher")},modifier=Modifier.weight(1f))
            }
            OutlinedTextField(username,{username=it},label={Text(if(role=="Admin") "Admin username" else "Teacher username / Firebase email")},modifier=Modifier.fillMaxWidth(),singleLine=true)
            OutlinedTextField(password,{password=it},label={Text("Password")},visualTransformation=if(showPassword) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),trailingIcon={
                IconButton(onClick={showPassword=!showPassword}) {
                    Icon(if(showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription=if(showPassword) "Hide password" else "Show password")
                }
            },modifier=Modifier.fillMaxWidth(),singleLine=true)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Checkbox(checked=rememberLogin,onCheckedChange={ checked ->
                    rememberLogin=checked
                    if(!checked) savedLoginPrefs.edit().clear().apply()
                    else savedLoginPrefs.edit().putBoolean("remember_login",true).putString("role",role).putString("username",username.trim()).apply()
                })
                Text("Save login (remember username)",fontSize=14.sp)
            }
            if(error.isNotBlank()) Text(error,color=Color.Red)
            Button(onClick={
                error = ""
                if (role=="Admin") {
                    val email = username.trim()
                    if (email.lowercase(Locale.ROOT) != "samiu8949@gmail.com") {
                        db.recordSessionActivity("FAILED_LOGIN","Admin",email,"Unrecognized Admin email entered")
                        error = "Please use the registered school Admin email."
                    } else if (password.isBlank()) {
                        error = "Please enter your password."
                    } else {
                        isLoading = true
                        FirebaseAuth.getInstance().signInWithEmailAndPassword(email,password)
                            .addOnCompleteListener { task ->
                                val signedInUser = FirebaseAuth.getInstance().currentUser
                                if (task.isSuccessful && signedInUser?.email.equals("samiu8949@gmail.com", ignoreCase=true)) {
                                    signedInUser?.getIdToken(true)?.addOnCompleteListener { tokenTask ->
                                        isLoading = false
                                        val claims = if(tokenTask.isSuccessful) tokenTask.result?.claims.orEmpty() else emptyMap()
                                        val schoolId = claims["schoolId"] as? String ?: ""
                                        val trustedAdmin = tokenTask.isSuccessful &&
                                            claims["role"] == "admin" &&
                                            claims["cloudSyncEnabled"] == true &&
                                            schoolId.matches(Regex("[A-Za-z0-9_-]{3,64}"))
                                        if(trustedAdmin) {
                                            loginSecurityPrefs.edit().remove("admin_login_attempts").apply()
                                            loggedIn = true
                                            saveLoginChoice("Admin",email)
                                            sessionPrefs.edit().putBoolean("session_active",true).remove("backgrounded_at").apply()
                                            db.recordSessionActivity("LOGIN","Admin",signedInUser?.email ?: username,"Trusted Firebase Admin sign-in")
                                            error = ""
                                        } else {
                                            val adminAttempts=loginSecurityPrefs.getInt("admin_login_attempts",0)+1
                                            loginSecurityPrefs.edit().putInt("admin_login_attempts",adminAttempts).apply()
                                            db.recordSessionActivity("FAILED_LOGIN","Admin",email,"Trusted Admin claims missing or invalid; attempt $adminAttempts")
                                            if(adminAttempts==3) db.recordSessionActivity("SUSPICIOUS_LOGIN","Admin",email,"Repeated failed Admin sign-ins: $adminAttempts consecutive attempts")
                                            FirebaseAuth.getInstance().signOut()
                                            error = "Admin Firebase account is not provisioned with trusted school Admin claims. Ask the project administrator to configure schoolId, role=admin and cloudSyncEnabled."
                                        }
                                    } ?: run {
                                        isLoading = false
                                        FirebaseAuth.getInstance().signOut()
                                        error = "Admin Firebase account could not be verified."
                                    }
                                } else {
                                    isLoading = false
                                    val adminAttempts=loginSecurityPrefs.getInt("admin_login_attempts",0)+1
                                    loginSecurityPrefs.edit().putInt("admin_login_attempts",adminAttempts).apply()
                                    db.recordSessionActivity("FAILED_LOGIN","Admin",email,"Firebase authentication failed; consecutive attempt $adminAttempts")
                                    if(adminAttempts>=3) db.recordSessionActivity("SUSPICIOUS_LOGIN","Admin",email,"Repeated failed Admin sign-ins: $adminAttempts consecutive attempts")
                                    FirebaseAuth.getInstance().signOut()
                                    val authFailure = task.exception
                                    val authCode = (authFailure as? com.google.firebase.auth.FirebaseAuthException)?.errorCode
                                        ?: authFailure?.javaClass?.simpleName
                                        ?: "UNKNOWN"
                                    error = "Firebase sign-in failed [" + authCode + "]: " + (authFailure?.localizedMessage ?: "Check your email and password.")
                                }
                            }
                    }
                } else {
                    // A previous Admin Firebase session must never remain active while
                    // a locally authenticated Teacher is using this device.
                    FirebaseAuth.getInstance().signOut()
                    val loginKey = username.trim().lowercase(Locale.ROOT)
                    val lockKey = "teacher_login_" + loginKey
                    val now = System.currentTimeMillis()
                    val lockedUntil = loginSecurityPrefs.getLong(lockKey + "_locked_until", 0L)
                    if (lockedUntil > now) {
                        db.recordSessionActivity("FAILED_LOGIN","Teacher",username.trim(),"Login attempted while account lockout was active")
                        val remainingMinutes = ((lockedUntil - now + 59_999L) / 60_000L).coerceAtLeast(1L)
                        error = "Too many failed attempts. Try again in " + remainingMinutes + " minute(s)."
                    } else {
                        if (lockedUntil != 0L) loginSecurityPrefs.edit().remove(lockKey + "_locked_until").remove(lockKey + "_attempts").apply()
                        val teacher = db.authenticateTeacher(username.trim(),password)
                        if (teacher != null) {
                            loginSecurityPrefs.edit().remove(lockKey + "_attempts").remove(lockKey + "_locked_until").apply()
                            loggedIn = true
                            saveLoginChoice("Teacher",teacher.loginUsername)
                            sessionPrefs.edit().putBoolean("session_active",true).remove("backgrounded_at").apply()
                            db.recordSessionActivity("LOGIN","Teacher",teacher.loginUsername,"Local teacher sign-in")
                            teacherId = teacher.id
                            mustChangeTeacherPassword = db.teacherNeedsPasswordChange(teacher.id)
                            page = if(mustChangeTeacherPassword) "Account" else "Home"
                            error = ""
                        } else {
                            val attempts = loginSecurityPrefs.getInt(lockKey + "_attempts", 0) + 1
                            db.recordSessionActivity("FAILED_LOGIN","Teacher",username.trim(),"Invalid local teacher credentials; consecutive attempt $attempts")
                            val edit = loginSecurityPrefs.edit()
                            if (attempts == 3) db.recordSessionActivity("SUSPICIOUS_LOGIN","Teacher",username.trim(),"Repeated failed sign-ins: $attempts consecutive attempts")
                            if (attempts >= 5) {
                                edit.putInt(lockKey + "_attempts", 0)
                                edit.putLong(lockKey + "_locked_until", now + 5 * 60_000L)
                                db.recordSessionActivity("LOGIN_LOCKOUT","Teacher",username.trim(),"Five consecutive failures; locked for 5 minutes")
                                error = "Too many failed attempts. Teacher login is locked for 5 minutes."
                            } else {
                                edit.putInt(lockKey + "_attempts", attempts)
                                error = "Teacher login details are incorrect. " + (5 - attempts) + " attempt(s) remaining before a 5-minute lock."
                            }
                            edit.apply()
                        }
                    }
                }
            },enabled=!isLoading,modifier=Modifier.fillMaxWidth().padding(top=16.dp),colors=ButtonDefaults.buttonColors(containerColor=Blue)) {
                Text(if(isLoading) "PLEASE WAIT..." else "LOGIN",fontSize=18.sp)
            }
            if(role=="Teacher") {
                OutlinedButton(
                    onClick={
                        error=""
                        val email=username.trim()
                        if(email.isBlank() || password.isBlank()) {
                            error="Enter your Firebase teacher email and password."
                        } else {
                            isLoading=true
                            val auth=FirebaseAuth.getInstance()
                            auth.signInWithEmailAndPassword(email,password).addOnCompleteListener { signInTask ->
                                if(!signInTask.isSuccessful) {
                                    isLoading=false
                                    auth.signOut()
                                    val authFailure=signInTask.exception
                                    val authCode=(authFailure as? com.google.firebase.auth.FirebaseAuthException)?.errorCode
                                        ?: authFailure?.javaClass?.simpleName
                                        ?: "UNKNOWN"
                                    error="Firebase sign-in failed [" + authCode + "]: " + (authFailure?.localizedMessage ?: "Teacher cloud sign-in failed.")
                                } else {
                                    val user=auth.currentUser
                                    if(user==null) {
                                        isLoading=false
                                        error="Firebase sign-in completed but no user session was found."
                                    } else {
                                        user.getIdToken(true).addOnCompleteListener { tokenTask ->
                                            isLoading=false
                                            val claims=if(tokenTask.isSuccessful) tokenTask.result?.claims.orEmpty() else emptyMap()
                                            val schoolId=resolveCloudSchoolId(claims,db.branchId) ?: ""
                                            val classIds=(claims["classIds"] as? List<*>)?.filterIsInstance<String>()?.map { it.trim() } ?: emptyList()
                                            val localTeacher=db.teacherByFirebaseUid(user.uid)
                                            val trustedTeacher=tokenTask.isSuccessful &&
                                                claims["role"]=="teacher" &&
                                                claims["cloudSyncEnabled"]==true &&
                                                claims["studentCloudSyncEnabled"]==true &&
                                                claims["attendanceEnabled"]==true &&
                                                schoolId.matches(Regex("[A-Za-z0-9_-]{3,64}")) &&
                                                classIds.isNotEmpty() && classIds.size<=30 &&
                                                (localTeacher==null || localTeacher.grade.trim() in classIds)
                                            if(!trustedTeacher) {
                                                auth.signOut()
                                                error="Teacher cloud account is not trusted or this branch is not included in its Firebase schoolIds claim."
                                            } else if(localTeacher!=null && db.teacherNeedsPasswordChange(localTeacher.id)) {
                                                auth.signOut()
                                                error="First use local Teacher login with the temporary password and change it on the Account screen. Then use Teacher Cloud Login."
                                            } else {
                                                isLoading=true
                                                scope.launch {
                                                    try {
                                                        val repository=CloudSchoolRepository()
                                                        val profile=withContext(Dispatchers.IO) {
                                                            repository.fetchTeacherProfile(schoolId,user.uid)
                                                        } ?: throw IllegalStateException("Admin has not published this teacher's cloud profile yet.")
                                                        val cloudName=profile["name"] as? String ?: throw IllegalStateException("Teacher cloud profile has no name.")
                                                        val qualification=profile["qualification"] as? String ?: ""
                                                        val cloudClass=profile["className"] as? String ?: throw IllegalStateException("Teacher cloud profile has no assigned class.")
                                                        if(cloudClass !in classIds) throw IllegalStateException("The published teacher class does not match trusted Firebase class claims.")
                                                        val activeTeacher=withContext(Dispatchers.IO) {
                                                            if(localTeacher==null) db.bootstrapTeacherFromCloud(user.uid,cloudName,qualification,cloudClass)
                                                            else if(db.updateTeacherCloudProfile(user.uid,cloudName,qualification,cloudClass)) db.teacherByFirebaseUid(user.uid)
                                                            else null
                                                        } ?: error("The local teacher profile could not be created or updated.")
                                                        val cloudPermissions=withContext(Dispatchers.IO) {
                                                            repository.fetchTeacherPermissions(schoolId,user.uid)
                                                        } ?: throw IllegalStateException("Admin has not synchronized this branch teacher's permissions yet.")
                                                        val permissionsApplied=withContext(Dispatchers.IO) {
                                                            db.applyCloudTeacherPermissions(activeTeacher.id,cloudPermissions)
                                                        }
                                                        if(!permissionsApplied) {
                                                            throw IllegalStateException("Branch teacher permissions could not be applied to this device.")
                                                        }
                                                        if(!db.permission(activeTeacher.id,"attendance")) error("Attendance permission is not enabled for this teacher.")
                                                        withContext(Dispatchers.Main) {
                                                            isLoading=false
                                                            role="Teacher"
                                                            username=activeTeacher.loginUsername
                                                            teacherId=activeTeacher.id
                                                            mustChangeTeacherPassword=false
                                                            page="Home"
                                                            loggedIn=true
                                                            saveLoginChoice("Teacher",activeTeacher.loginUsername)
                                                            sessionPrefs.edit().putBoolean("session_active",true).remove("backgrounded_at").apply()
                                                            db.recordSessionActivity("LOGIN","Teacher",activeTeacher.loginUsername,"Trusted Firebase teacher sign-in and local profile sync")
                                                            requestSchoolCloudSync(context)
                                                            error=""
                                                        }
                                                    } catch (failure:Exception) {
                                                        withContext(Dispatchers.Main) {
                                                            isLoading=false
                                                            auth.signOut()
                                                            error="Teacher cloud setup failed: ${failure.localizedMessage ?: failure.javaClass.simpleName}"
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    enabled=!isLoading,
                    modifier=Modifier.fillMaxWidth()
                ) { Text("TEACHER CLOUD LOGIN") }
                Text("Use the Firebase email/password provisioned by School Admin. On first use, the app downloads the minimum teacher profile and creates the local record automatically.",fontSize=11.sp,color=Color.Gray)
            }
            Text("Admin email: " + "samiu8949@gmail.com",modifier=Modifier.padding(top=14.dp),color=Color.Gray,fontSize=12.sp)
        }
    } else {
        val allFeatureItems = if (mustChangeTeacherPassword) {
            listOf("Account")
        } else if (role == "Admin") {
            listOf("Settings","Student Report","Class Summary","Attendance Analytics","Student Profiles","Student Leave",
                "Correction Approvals","Attendance Audit","Admin Action Audit","Cloud Sync","Conflicts","Teacher Performance")
        } else buildList {
            if (db.permission(teacherId,"teacher_manage")) add("Teachers")
            if (db.permission(teacherId,"attendance")) {
                add("Correction Request"); add("Student Leave"); add("Cloud Sync")
                if (db.branchId=="main") add("Conflicts")
            }
            add("Account")
        }
        val bottomItems = if (mustChangeTeacherPassword) listOf("Account")
            else if (role=="Admin") listOf("Home","Students","Teachers","Attendance","Reports")
            else buildList {
                add("Home")
                if (db.permission(teacherId,"attendance")) add("Attendance")
                if (db.permission(teacherId,"reports")) add("Reports")
                if (size < 4) add("Account")
            }.take(5)
        BackHandler(enabled = !mustChangeTeacherPassword && page != "Home") { navigateBack() }
        Scaffold(topBar={
            TopAppBarSchool(
                page=page,
                showBack=!mustChangeTeacherPassword && page!="Home",
                menuItems=allFeatureItems,
                onBack=navigateBack,
                onNavigate={ destination -> navigateTo(destination); refresh++ },
                onLogout={
                    db.recordSessionActivity("LOGOUT",role,username,"User initiated logout")
                    FirebaseAuth.getInstance().signOut()
                    sessionPrefs.edit().putBoolean("session_active",false).remove("backgrounded_at").remove("force_logout").apply()
                    loggedIn=false
                    role="Admin"
                    teacherId=-1L
                    username=""
                    password=""
                    mustChangeTeacherPassword=false
                    page="Home"
                    pageHistory.clear()
                    moreMenuExpanded=false
                    isLoading=false
                    error=""
                }
            )
        }, bottomBar={
            NavigationBar {
                bottomItems.forEach { item ->
                    NavigationBarItem(selected=page==item,onClick={
                        navigateTo(item)
                        refresh++
                    },icon={
                        Icon(when(item){"Home"->Icons.Default.Home;"Students"->Icons.Default.People;"Teachers"->Icons.Default.School;"Attendance"->Icons.Default.CheckCircle;else->Icons.Default.Assessment},null)
                    },label={Text(item)})
                }
            }
        }) { pad ->
            Column(Modifier.padding(pad).fillMaxSize().background(Color(0xFFF6F8FD)).padding(14.dp)) {
                if (page != "Home" && !mustChangeTeacherPassword) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                        TextButton(onClick = navigateBack) {
                            Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                            Spacer(Modifier.width(6.dp))
                            Text(if (pageHistory.isNotEmpty()) "Back to ${pageHistory.last()}" else "Back to Home")
                        }
                    }
                }
                when(page) {
                    "Home" -> HomePage(db,role,teacherId,refresh,{navigateTo("Face Scan")},{ destination -> navigateTo(destination); refresh++ })
                    "Students" -> if(role=="Admin" || db.permission(teacherId,"students")) StudentsPage(db,role,teacherId,refresh,{refresh++}) else AccessDenied()
                    "Teachers" -> if(role=="Admin" || db.permission(teacherId,"teacher_manage")) TeachersPage(db,role,teacherId,{refresh++}) else AccessDenied()
                    "Attendance" -> if(role=="Admin" || db.permission(teacherId,"attendance")) AttendancePage(db,role,teacherId,refresh,{refresh++}) else AccessDenied()
                    "Settings" -> if(role=="Admin") SettingsHubPage(onNavigate={ destination -> navigateTo(destination); refresh++ }) else AccessDenied()
                    "Attendance Timing" -> if(role=="Admin") AttendanceTimingPage() else AccessDenied()
                    "Session Security" -> if(role=="Admin") SessionSecurityPage() else AccessDenied()
                    "Historical Attendance Correction" -> if(role=="Admin") HistoricalAttendanceCorrectionPage(db,refresh,{refresh++}) else AccessDenied()
                    "Face Scan" -> if(role=="Admin" || role=="Teacher") FaceCameraScreen(db,role,teacherId,refresh,{refresh++}) else AccessDenied()
                    "School Entry" -> if(role=="Admin") SchoolEntryDashboardPage(db) { navigateTo("Unknown Face Review"); refresh++ } else AccessDenied()
                    "Unknown Face Review" -> if(role=="Admin") AdminUnrecognizedFacesReview(db,refresh) { refresh++ } else AccessDenied()
                    "Reports" -> if(role=="Admin" || db.permission(teacherId,"reports")) ReportsPage(db,role,teacherId,refresh) else AccessDenied()
                    "Student Report" -> if(role=="Admin" || db.permission(teacherId,"reports")) StudentAttendanceReportPage(db,role,teacherId,refresh) else AccessDenied()
                    "Attendance Verification" -> if(role=="Admin") AdminAttendanceVerificationPage(db,refresh) { refresh++ } else AccessDenied()
                    "Attendance Audit" -> if(role=="Admin") AttendanceAuditPage(db) else AccessDenied()
                    "Admin Action Audit" -> if(role=="Admin") AdminActionAuditPage(db) else AccessDenied()
                    "Session Activity" -> if(role=="Admin") SessionActivityPage(db) else AccessDenied()
                    "Login Security" -> if(role=="Admin") LoginSecurityPage(db) else AccessDenied()
                    "Teacher Access Overview" -> if(role=="Admin") TeacherAccessOverviewPage(db) else AccessDenied()
                    "Class Summary" -> if(role=="Admin" || db.permission(teacherId,"reports")) ClassAttendanceSummaryPage(db,role,teacherId,refresh) else AccessDenied()
                    "Attendance Analytics" -> if(role=="Admin" || db.permission(teacherId,"reports")) AttendanceAnalyticsPage(db) else AccessDenied()
                    "Student Profiles" -> if(role=="Admin" || db.permission(teacherId,"students")) StudentProfilesPage(db) else AccessDenied()
                    "Student Leave" -> if(role=="Admin" || (role=="Teacher" && db.permission(teacherId,"attendance"))) StudentLeaveManagementPage(db,role,teacherId,username) { refresh++ } else AccessDenied()
                    "School Calendar" -> if(role=="Admin") SchoolCalendarPage(db,{refresh++}) else AccessDenied()
                    "Correction Approvals" -> if(role=="Admin") AttendanceCorrectionApprovalPage(db,{refresh++}) else AccessDenied()
                    "Correction Request" -> if(role=="Teacher" && db.permission(teacherId,"attendance")) TeacherCorrectionRequestPage(db,teacherId) else AccessDenied()
                    "Academic Sessions" -> if(role=="Admin") AcademicSessionPage(db,{refresh++}) else AccessDenied()
 
                    "Backup" -> if(role=="Admin") BackupRestorePage(db) else AccessDenied()
                    "Backup Status" -> if(role=="Admin") BackupStatusPage(db) else AccessDenied()
                    "Storage Health" -> if(role=="Admin") StorageHealthPage(db) else AccessDenied()
                    "Database Integrity" -> if(role=="Admin") DatabaseIntegrityPage(db) else AccessDenied()
                    "Face Enroll" -> if(role=="Admin") FaceEnrollmentPage(db) else AccessDenied()
                    "Biometric Privacy" -> if(role=="Admin") BiometricPrivacyPage(db) else AccessDenied()
                    "Face Model" -> if(role=="Admin") FaceModelFoundationPage() else AccessDenied()
                    "Cloud Sync" -> if(role=="Admin" || (role=="Teacher" && db.permission(teacherId,"attendance"))) CloudSyncStatusPage(db,role,teacherId) else AccessDenied()
                    "Conflicts" -> if(db.branchId=="main" && (role=="Admin" || (role=="Teacher" && db.permission(teacherId,"attendance")))) AttendanceConflictReviewPage(db,role,teacherId) else AccessDenied()
                    "CCTV Setup" -> if(role=="Admin") CameraConfigurationPage() else AccessDenied()
                    "CCTV Auto Attendance" -> if(role=="Admin") CctvAutoAttendancePage(db,refresh) { refresh++ } else AccessDenied()
                    "Notifications" -> if(role=="Admin") SchoolNotificationPage() else AccessDenied()
                    "Parent Notifications" -> if(role=="Admin") ParentNotificationCenterPage(db) else AccessDenied()
                    "Teacher Performance" -> if(role=="Admin") TeacherPerformancePage(db) else AccessDenied()
                    "Branches" -> if(role=="Admin") BranchManagementPage(context,selectedBranchId) { chosen ->
                        val selected=SchoolBranchRegistry.select(context,chosen.id)
                        selectedBranchId=selected.id
                        val nextDb=SchoolDb(context,selected.id,selected.databaseName).also { it.ensureSchoolFeatures() }
                        val previousDb=currentDb
                        currentDb=nextDb
                        if(previousDb!==nextDb) previousDb.close()
                        refresh++
                        page="Home"
                    } else AccessDenied()
                    "Account" -> if(role=="Teacher") TeacherAccountPage(db,teacherId,username,{username=it;if(mustChangeTeacherPassword){mustChangeTeacherPassword=false;pageHistory.clear();page="Home"}}) else AccessDenied()
                }
            }
        }
    }
}

@Composable
fun SettingsHubPage(onNavigate:(String)->Unit) {
    val context = LocalContext.current
    val autoSavePrefs = remember { context.getSharedPreferences("camera_setup",android.content.Context.MODE_PRIVATE) }
    var autoTextSave by remember { mutableStateOf(autoSavePrefs.getBoolean("auto_text_save_enabled",true)) }
    val groups = listOf(
        "School & Academic" to listOf(
            "School Calendar" to "School holidays, working days and calendar",
            "Student Leave" to "Student leave requests, approvals and attendance cutoff handling",
            "Academic Sessions" to "Academic year and session configuration",
            "Branches" to "Manage campuses and branch records"
        ),
        "Attendance & Camera" to listOf(
            "Attendance Verification" to "Admin review and correction after daily absentee cutoff",
            "Attendance Timing" to "Opening time and automatic absent cutoff",
            "Historical Attendance Correction" to "Admin-only correction of saved attendance with audit trail",
            "CCTV Auto Attendance" to "Continuous RTSP video monitoring and automatic face attendance",
            "Camera Configuration" to "Add and test IP cameras and RTSP streams"
        ),
        "Notifications" to listOf(
            "Notifications" to "School notification preferences",
        ),
        "Backup & Security" to listOf(
            "Login Security" to "Review failed sign-ins and suspicious login patterns",
            "Teacher Access Overview" to "Review each teacher account access permissions",
            "Session Activity" to "Review recent sign-ins, logouts and session expirations",
            "Session Security" to "Configure automatic logout after app inactivity",
            "Backup" to "Create or restore an encrypted school backup",
            "Backup Status" to "Review last backup date and overdue backup reminders",
            "Storage Health" to "Review database, photos and available device storage",
            "Database Integrity" to "Run a read-only SQLite consistency check",
            "Face Enroll" to "School-authorized face attendance setup",
            "Biometric Privacy" to "Biometric data privacy and retention",
            "Face Model" to "Face recognition model status"
        )
    )
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("Settings",fontSize=24.sp,fontWeight=FontWeight.Bold,color=Blue)
        Text("Tamam school configuration yahan grouped hai. Kisi option ko open karne ke liye select karein.",fontSize=13.sp,color=Color.Gray)
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(14.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Auto Text Save",fontWeight=FontWeight.SemiBold)
                    Text("Camera configuration aur attendance timing ki valid entries typing ke duran automatically save hongi.",fontSize=12.sp,color=Color.Gray)
                }
                Switch(checked=autoTextSave,onCheckedChange={ enabled ->
                    autoTextSave=enabled
                    autoSavePrefs.edit().putBoolean("auto_text_save_enabled",enabled).apply()
                })
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("School Face Recognition Policy",fontWeight=FontWeight.SemiBold)
                Text("Only the trusted School Admin can publish the school-wide ON/OFF policy. Open Cloud Sync to update Firebase; staff devices follow the latest verified policy.",fontSize=12.sp,color=Color.Gray)
                OutlinedButton(onClick={ onNavigate("Cloud Sync") },modifier=Modifier.fillMaxWidth()) { Text("Manage School Policy in Cloud Sync") }
            }
        }
        groups.forEach { (heading,items) ->
            Text(heading,fontSize=16.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(top=6.dp))
            Card(Modifier.fillMaxWidth()) {
                Column {
                    items.forEachIndexed { index, item ->
                        ListItem(
                            headlineContent={Text(item.first,fontWeight=FontWeight.SemiBold)},
                            supportingContent={Text(item.second,fontSize=12.sp)},
                            leadingContent={
                                Icon(when(item.first) {
                                    "School Calendar"->Icons.Default.CalendarMonth
                                    "Academic Sessions"->Icons.Default.School
                                    "Branches"->Icons.Default.Business
                                    "Attendance Timing"->Icons.Default.Schedule
                                    "Camera Configuration"->Icons.Default.Videocam
                                    "Notifications"->Icons.Default.Notifications
                                    "Login Security"->Icons.Default.Warning
                                    "Session Activity"->Icons.Default.History
                                    "Session Security"->Icons.Default.Lock
                                    "Backup"->Icons.Default.Backup
                                    "Face Enroll"->Icons.Default.Face
                                    "Biometric Privacy"->Icons.Default.Security
                                    else->Icons.Default.Settings
                                },contentDescription=null,tint=Blue)
                            },
                            trailingContent={Icon(Icons.Default.ChevronRight,contentDescription=null)},
                            modifier=Modifier.fillMaxWidth().clickable { onNavigate(when(item.first) { "Camera Configuration" -> "CCTV Setup"; else -> item.first }) }
                        )
                        if(index<items.lastIndex) HorizontalDivider(color=Color(0xFFE8ECF4))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun TopAppBarSchool(
    page:String,
    showBack:Boolean,
    menuItems:List<String>,
    onBack:()->Unit,
    onNavigate:(String)->Unit,
    onLogout:()->Unit
) {
    var expanded by remember { mutableStateOf(false) }
    TopAppBar(
        title={Column {
            Text("AL JAFFAR PUBLIC SCHOOL",fontWeight=FontWeight.Bold,fontSize=17.sp)
            Text(page,fontSize=12.sp)
        }},
        navigationIcon={
            if(showBack) IconButton(onClick=onBack) {
                Icon(Icons.Default.ArrowBack,contentDescription="Back",tint=Color.White)
            } else {
                Icon(Icons.Default.School,null,Modifier.padding(start=16.dp),tint=Color.White)
            }
        },
        actions={
            Box {
                IconButton(onClick={expanded=true}) {
                    Icon(Icons.Default.MoreVert,contentDescription="More features",tint=Color.White)
                }
                DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
                    menuItems.forEach { item ->
                        DropdownMenuItem(
                            text={Text(item)},
                            leadingIcon={Icon(when(item) {
                                "Attendance Timing"->Icons.Default.Schedule
                                "Backup"->Icons.Default.Backup
                                "Notifications","Parent Notifications"->Icons.Default.Notifications
                                "Branches"->Icons.Default.Business
                                "Cloud Sync"->Icons.Default.CloudSync
                                "Account"->Icons.Default.AccountCircle
                                else->Icons.Default.Apps
                            },contentDescription=null)},
                            onClick={expanded=false;onNavigate(item)}
                        )
                    }
                    if(!menuItems.contains("Account") || page!="Account") HorizontalDivider()
                    DropdownMenuItem(
                        text={Text("Logout")},
                        leadingIcon={Icon(Icons.Default.Logout,contentDescription=null)},
                        onClick={expanded=false;onLogout()}
                    )
                }
            }
        },
        colors=TopAppBarDefaults.topAppBarColors(containerColor=Blue,titleContentColor=Color.White)
    )
}

@Composable fun HomePage(db:SchoolDb,role:String,teacherId:Long,refreshKey:Int,onScan:()->Unit,onNavigate:(String)->Unit) {
    val visibleStudents=remember(refreshKey,role,teacherId) { if(role=="Teacher") db.studentsForTeacher(teacherId) else db.students() }
    val total=visibleStudents.size
    val present=visibleStudents.count { db.status(it.id)=="Present" }
    val late=visibleStudents.count { db.status(it.id)=="Late" }
    val absent=visibleStudents.count { db.status(it.id)=="Absent" }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Welcome, $role",fontSize=22.sp,fontWeight=FontWeight.Bold)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            StatCard("Students",total.toString(),Blue,Modifier.weight(1f))
            StatCard("Present",present.toString(),Green,Modifier.weight(1f))
            StatCard("Absent",absent.toString(),Orange,Modifier.weight(1f))
            StatCard("Late",late.toString(),Color(0xFFB26A00),Modifier.weight(1f))
        }
        Text("Quick Access",fontSize=17.sp,fontWeight=FontWeight.Bold)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            if(role=="Admin" || db.permission(teacherId,"students")) Button(onClick={onNavigate("Students")},modifier=Modifier.weight(1f)) { Icon(Icons.Default.People,null);Text(" Students") }
            if(role=="Admin" || db.permission(teacherId,"teacher_manage")) Button(onClick={onNavigate("Teachers")},modifier=Modifier.weight(1f)) { Icon(Icons.Default.School,null);Text(" Teachers") }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(onClick={onNavigate("Attendance")},modifier=Modifier.weight(1f)) { Icon(Icons.Default.CheckCircle,null);Text(" Attendance") }
            if(role=="Admin" || db.permission(teacherId,"reports")) OutlinedButton(onClick={onNavigate("Reports")},modifier=Modifier.weight(1f)) { Icon(Icons.Default.Assessment,null);Text(" Reports") }
        }
        Button(onClick=onScan,modifier=Modifier.fillMaxWidth().height(50.dp),colors=ButtonDefaults.buttonColors(containerColor=Blue)) { Icon(Icons.Default.Face,null);Spacer(Modifier.width(10.dp));Text("FACE SCAN / MARK ATTENDANCE") }
        if(role=="Admin") OutlinedButton(onClick={onNavigate("School Entry")},modifier=Modifier.fillMaxWidth()) { Icon(Icons.Default.Assessment,null);Spacer(Modifier.width(8.dp));Text("SCHOOL ENTRY DASHBOARD") }
        if(role=="Admin") OutlinedButton(onClick={onNavigate("CCTV Auto Attendance")},modifier=Modifier.fillMaxWidth()) { Icon(Icons.Default.Videocam,null);Spacer(Modifier.width(8.dp));Text("CCTV AUTOMATIC ATTENDANCE") }
        Card { Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text("Today's Attendance Summary",fontWeight=FontWeight.Bold)
            Text("Attendance: ${if(total==0) "0%" else "${((present+late)*100/total)}%"}  •  Present $present  •  Absent $absent  •  Late $late",fontSize=13.sp)
        } }
    }
}

@Composable fun StatCard(title:String,value:String,color:Color,modifier:Modifier=Modifier) {
    Card(modifier=modifier,colors=CardDefaults.cardColors(containerColor=color),shape=RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Text(title,color=Color.White,fontWeight=FontWeight.Medium);Text(value,color=Color.White,fontSize=28.sp,fontWeight=FontWeight.Bold)
        }
    }
}

@Composable fun StudentsPage(db:SchoolDb,role:String,teacherId:Long=0L,refreshKey:Int=0,onChange:()->Unit) {
    val context = LocalContext.current
    var showPreviousStudents by remember { mutableStateOf(false) }
    var showDeleteAllConfirm by remember { mutableStateOf(false) }
    var promotingStudentId by remember { mutableLongStateOf(-1L) }
    var demotingStudentId by remember { mutableLongStateOf(-1L) }
    var classPromotionSource by remember { mutableStateOf("Nursery") }
    var classPromotionExpanded by remember { mutableStateOf(false) }
    var classDemotionSource by remember { mutableStateOf("Prep") }
    var classDemotionExpanded by remember { mutableStateOf(false) }
    var showClassPromotionConfirm by remember { mutableStateOf(false) }
    var showClassDemotionConfirm by remember { mutableStateOf(false) }
    var studentOperationTab by remember { mutableStateOf("Students") }
    val scopedStudents=remember(refreshKey,role,teacherId,showPreviousStudents) {
        if(role=="Teacher") db.studentsForTeacher(teacherId)
        else if(showPreviousStudents) db.previousStudents() else db.students()
    }
    var pendingStudentImport by remember { mutableStateOf<StudentImportReview?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if(uri!=null) runCatching { context.contentResolver.openOutputStream(uri)?.use { StudentCsv.write(scopedStudents,it) } }
            .onSuccess {
                db.recordSessionActivity("STUDENT_CSV_EXPORTED",role,detail="branch=${db.branchId}; rows=${scopedStudents.size}")
                Toast.makeText(context,"Student CSV exported.",Toast.LENGTH_SHORT).show()
            }
            .onFailure { Toast.makeText(context,"Export failed: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) runCatching {
            val rows=context.contentResolver.openInputStream(uri)?.use { StudentCsv.read(it) } ?: emptyList()
            db.existingStudentImportKeys().let { keys -> StudentXlsx.review(rows,keys.first,keys.second) }
        }.onSuccess { review ->
            pendingStudentImport=review
            if(review.totalRows==0) Toast.makeText(context,"CSV file has no student rows.",Toast.LENGTH_LONG).show()
        }.onFailure { Toast.makeText(context,"CSV import failed: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
    }
    val xlsxExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) { uri ->
        if(uri!=null) runCatching {
            val stream=context.contentResolver.openOutputStream(uri) ?: error("Unable to open selected file.")
            stream.use { StudentXlsx.write(scopedStudents,it) }
        }.onSuccess {
            db.recordSessionActivity("STUDENT_XLSX_EXPORTED",role,detail="branch=${db.branchId}; rows=${scopedStudents.size}")
            Toast.makeText(context,"Excel workbook exported successfully.",Toast.LENGTH_LONG).show()
        }
         .onFailure { Toast.makeText(context,"Excel export failed: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
    }
    val xlsxImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) runCatching {
            val rows=context.contentResolver.openInputStream(uri)?.use { StudentXlsx.read(it) } ?: error("Unable to read selected file.")
            db.existingStudentImportKeys().let { keys -> StudentXlsx.review(rows,keys.first,keys.second) }
        }.onSuccess { review ->
            pendingStudentImport=review
            if(review.totalRows==0) Toast.makeText(context,"Excel file has no student rows.",Toast.LENGTH_LONG).show()
        }.onFailure { Toast.makeText(context,"Excel import failed: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
    }
    var query by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var editingId by remember { mutableLongStateOf(-1L) }
    var archivingId by remember { mutableLongStateOf(-1L) }
    var reg by remember { mutableStateOf("") }; var name by remember { mutableStateOf("") }
    var father by remember { mutableStateOf("") }; var bform by remember { mutableStateOf("") }
    var grade by remember { mutableStateOf("Nursery") }; var phone by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var photoUri by remember { mutableStateOf("") }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) { photoUri=runCatching { copyPhotoToAppStorage(context,uri,db.branchId) }.getOrElse { feedback="Photo copy failed: ${it.localizedMessage}"; photoUri } }
    }
    val grades=listOf("Nursery","Prep","1","2","3","4","5","6","7","8")
    fun clearForm() { editingId=-1L;reg="";name="";father="";bform="";grade="Nursery";phone="";photoUri="";show=false }
    Text("Student Registration",fontSize=21.sp,fontWeight=FontWeight.Bold)
    OutlinedTextField(query,{query=it},modifier=Modifier.fillMaxWidth(),label={Text("Search name / class / registration no.")},leadingIcon={Icon(Icons.Default.Search,null)})
    if(role=="Admin") Button(onClick={clearForm();feedback="";show=true},modifier=Modifier.fillMaxWidth()) { Icon(Icons.Default.Add,null);Text(" Add Student") }
    if(role=="Admin") {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically) {
            Button(
                onClick={showPreviousStudents=false},
                modifier=Modifier.weight(1f).height(38.dp),
                contentPadding=PaddingValues(horizontal=8.dp,vertical=4.dp),
                shape=RoundedCornerShape(12.dp),
                colors=ButtonDefaults.buttonColors(
                    containerColor=if(!showPreviousStudents) Color(0xFF1769AA) else Color(0xFFE8F1FA),
                    contentColor=if(!showPreviousStudents) Color.White else Color(0xFF24547A)
                )
            ) { Text("Active Students",fontSize=11.sp,fontWeight=FontWeight.SemiBold,maxLines=1) }
            Button(
                onClick={showPreviousStudents=true},
                modifier=Modifier.weight(1f).height(38.dp),
                contentPadding=PaddingValues(horizontal=8.dp,vertical=4.dp),
                shape=RoundedCornerShape(12.dp),
                colors=ButtonDefaults.buttonColors(
                    containerColor=if(showPreviousStudents) Color(0xFF6A4C93) else Color(0xFFF0EAF7),
                    contentColor=if(showPreviousStudents) Color.White else Color(0xFF604080)
                )
            ) { Text("Previous / Alumni",fontSize=11.sp,fontWeight=FontWeight.SemiBold,maxLines=1) }
            if(!showPreviousStudents) {
                OutlinedButton(
                    onClick={showDeleteAllConfirm=true},
                    modifier=Modifier.height(38.dp),
                    contentPadding=PaddingValues(horizontal=8.dp,vertical=4.dp),
                    shape=RoundedCornerShape(12.dp)
                ) { Text("Archive All",fontSize=10.sp,maxLines=1) }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            listOf("Students","Promote","Demote").forEach { tab ->
                val active=studentOperationTab==tab
                Button(onClick={studentOperationTab=tab;showPreviousStudents=false},
                    modifier=Modifier.weight(1f).height(36.dp),
                    contentPadding=PaddingValues(horizontal=5.dp,vertical=3.dp),
                    colors=ButtonDefaults.buttonColors(
                        containerColor=if(active) Color(0xFF1769AA) else Color(0xFFE8F1FA),
                        contentColor=if(active) Color.White else Color(0xFF24547A)
                    )) { Text(tab,fontSize=11.sp,maxLines=1) }
            }
        }
        if(!showPreviousStudents && studentOperationTab=="Promote") {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                ExposedDropdownMenuBox(expanded=classPromotionExpanded,onExpandedChange={classPromotionExpanded=!classPromotionExpanded},modifier=Modifier.weight(1f)) {
                    OutlinedTextField(value=classPromotionSource,onValueChange={},readOnly=true,label={Text("Promote whole class")},modifier=Modifier.menuAnchor().fillMaxWidth(),singleLine=true)
                    ExposedDropdownMenu(expanded=classPromotionExpanded,onDismissRequest={classPromotionExpanded=false}) {
                        grades.forEach { item -> DropdownMenuItem(text={Text(item)},onClick={classPromotionSource=item;classPromotionExpanded=false}) }
                    }
                }
                OutlinedButton(onClick={showClassPromotionConfirm=true},enabled=classPromotionSource.isNotBlank()) { Text("Promote Class") }
            }
            Text("Select an individual student below to promote, or promote the entire selected class.",fontSize=11.sp,color=Color.Gray)
        }
        if(!showPreviousStudents && studentOperationTab=="Demote") {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                ExposedDropdownMenuBox(expanded=classDemotionExpanded,onExpandedChange={classDemotionExpanded=!classDemotionExpanded},modifier=Modifier.weight(1f)) {
                    OutlinedTextField(value=classDemotionSource,onValueChange={},readOnly=true,label={Text("Demote whole class")},modifier=Modifier.menuAnchor().fillMaxWidth(),singleLine=true)
                    ExposedDropdownMenu(expanded=classDemotionExpanded,onDismissRequest={classDemotionExpanded=false}) {
                        grades.filter { it!="Nursery" }.forEach { item -> DropdownMenuItem(text={Text(item)},onClick={classDemotionSource=item;classDemotionExpanded=false}) }
                    }
                }
                OutlinedButton(onClick={showClassDemotionConfirm=true}) { Text("Demote Class") }
            }
            Text("Select an individual student below to demote, or demote the entire selected class. Nursery has no lower class.",fontSize=11.sp,color=Color.Gray)
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick={xlsxExportLauncher.launch("AL_JAFFAR_students.xlsx")},modifier=Modifier.weight(1f)) { Text("Export Excel") }
            OutlinedButton(onClick={xlsxImportLauncher.launch(arrayOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet","application/octet-stream"))},modifier=Modifier.weight(1f)) { Text("Import Excel") }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            TextButton(onClick={exportLauncher.launch("AL_JAFFAR_students.csv")},modifier=Modifier.weight(1f)) { Text("Export CSV") }
            TextButton(onClick={importLauncher.launch(arrayOf("text/*","application/csv","application/vnd.ms-excel"))},modifier=Modifier.weight(1f)) { Text("Import CSV") }
        }
    }
    pendingStudentImport?.let { review ->
        AlertDialog(
            onDismissRequest={pendingStudentImport=null},
            title={Text("Review Student Import")},
            text={
                Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text("Total rows: ${review.totalRows}")
                    Text("Valid rows ready to import: ${review.validRows.size}",color=Green)
                    Text("Rows with errors / duplicates in this file: ${review.invalidRows.size}",color=if(review.invalidRows.isEmpty()) Green else Orange)
                    review.invalidRows.take(5).forEach { (row,reason) -> Text("Row $row: $reason",fontSize=12.sp,color=Orange) }
                    if(review.invalidRows.size>5) Text("And ${review.invalidRows.size-5} more invalid rows.",fontSize=12.sp,color=Color.Gray)
                    Text("Existing students in the database and duplicate registration/B-Form values will also be skipped.",fontSize=12.sp,color=Color.Gray)
                }
            },
            confirmButton={
                TextButton(onClick={
                    runCatching { db.importStudents(review.validRows) }
                        .onSuccess { imported ->
                            db.recordSessionActivity("STUDENT_IMPORT_COMPLETED",role,detail="branch=${db.branchId}; imported=$imported; valid_rows=${review.validRows.size}; skipped_or_invalid=${review.invalidRows.size}")
                            onChange()
                            Toast.makeText(context,"Student import complete: $imported students added.",Toast.LENGTH_LONG).show()
                        }
                        .onFailure { Toast.makeText(context,"Import failed: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
                    pendingStudentImport=null
                },enabled=review.validRows.isNotEmpty()) { Text("Import Valid Rows") }
            },
            dismissButton={TextButton(onClick={pendingStudentImport=null}) { Text("Cancel") }}
        )
    }
    if(feedback.isNotBlank()) Text(feedback,color=if(feedback.contains("success",true)) Green else Orange)
    val filtered=scopedStudents.filter { it.name.contains(query,true)||it.grade.contains(query,true)||it.reg.contains(query,true) }
    LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        items(filtered,key={it.id}) { student ->
            Card { Row(Modifier.fillMaxWidth().padding(horizontal=8.dp, vertical=6.dp), verticalAlignment=Alignment.CenterVertically) {
                val studentBitmap = remember(student.photoUri) { runCatching { if(student.photoUri.isNotBlank()) context.contentResolver.openInputStream(Uri.parse(student.photoUri))?.use { BitmapFactory.decodeStream(it)?.asImageBitmap() } else null }.getOrNull() }
                if(studentBitmap!=null) Image(bitmap=studentBitmap,contentDescription="Student photo",modifier=Modifier.size(46.dp),contentScale=ContentScale.Crop)
                Column(Modifier.weight(1f).padding(start=8.dp), verticalArrangement=Arrangement.spacedBy(1.dp)) {
                    Text(student.name,fontWeight=FontWeight.SemiBold,fontSize=14.sp,maxLines=1)
                    Text("Reg: ${student.reg}  •  Class: ${student.grade}",fontSize=11.sp,maxLines=1)
                    Text("Father: ${student.father}  •  B-Form: ${student.bform}",fontSize=11.sp,maxLines=1)
                    Text("Mobile: ${student.phone}",fontSize=11.sp,maxLines=1)
                }
                if(role=="Admin") {
                    if(!showPreviousStudents) {
                        when(studentOperationTab) {
                            "Promote" -> TextButton(onClick={promotingStudentId=student.id}) { Text("Promote") }
                            "Demote" -> TextButton(onClick={demotingStudentId=student.id},enabled=student.grade!="Nursery") { Text("Demote") }
                            else -> {
                                IconButton(onClick={editingId=student.id;reg=student.reg;name=student.name;father=student.father;bform=student.bform;grade=student.grade;phone=student.phone;photoUri=student.photoUri;feedback="";show=true}) { Icon(Icons.Default.Edit,"Edit student") }
                                TextButton(onClick={archivingId=student.id}) { Text("Delete") }
                            }
                        }
                    } else {
                        Text("Previous",fontSize=11.sp,color=Color.Gray)
                    }
                }
            } }
        }
    }
    if(show) AlertDialog(onDismissRequest={clearForm()},title={Text(if(editingId==-1L) "Add Student" else "Edit Student")},text={
        Column(verticalArrangement=Arrangement.spacedBy(5.dp)) {
            val previewBitmap = remember(photoUri) { runCatching { if(photoUri.isNotBlank()) context.contentResolver.openInputStream(Uri.parse(photoUri))?.use { BitmapFactory.decodeStream(it)?.asImageBitmap() } else null }.getOrNull() }
            if(previewBitmap!=null) Image(bitmap=previewBitmap,contentDescription="Selected student photo",modifier=Modifier.size(88.dp),contentScale=ContentScale.Crop)
            OutlinedButton(onClick={photoPicker.launch(arrayOf("image/*"))}) { Icon(Icons.Default.PhotoCamera,null);Text(if(photoUri.isBlank()) "Choose Student Photo" else "Change Student Photo") }
            OutlinedTextField(reg,{reg=it},label={Text("Registration No.")})
            OutlinedTextField(name,{name=it},label={Text("Student name")})
            OutlinedTextField(father,{father=it},label={Text("Father name")})
            OutlinedTextField(bform,{bform=it},label={Text("B-Form number")})
            var expanded by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(expanded=expanded,onExpandedChange={expanded=!expanded}) {
                OutlinedTextField(grade,{grade=it},readOnly=true,label={Text("Class")},modifier=Modifier.menuAnchor().fillMaxWidth())
                ExposedDropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) { grades.forEach { DropdownMenuItem(text={Text(it)},onClick={grade=it;expanded=false}) } }
            }
            OutlinedTextField(phone,{phone=it},label={Text("Mobile number")})
        }
    },confirmButton={TextButton(onClick={
        if(name.isBlank()) feedback="Student name is required."
        else if(photoUri.isNotBlank() && !runCatching {
            val parsed=Uri.parse(photoUri)
            parsed.scheme=="file" && parsed.path?.let { java.io.File(it).isFile && java.io.File(it).length()>0L }==true
        }.getOrDefault(false)) feedback="Student photo file nahi mil rahi. Photo dobara select karein."
        else if(editingId==-1L) {
            if(db.addStudent(reg,name,father,bform,grade,phone,photoUri)){requestSchoolCloudSync(context);feedback="Student added successfully.";clearForm();onChange()}
            else feedback=db.studentNumberExists(reg,bform) ?: "Student could not be saved. Please check details and try again."
        } else {
            val error=db.updateStudent(editingId,reg,name,father,bform,grade,phone,photoUri)
            if(error==null){requestSchoolCloudSync(context);feedback="Student updated successfully.";clearForm();onChange()} else feedback=error
        }
    }) { Text("Save") }},dismissButton={TextButton(onClick={clearForm()}){Text("Cancel")}})
    if(promotingStudentId!=-1L) {
        val selected=scopedStudents.firstOrNull { it.id==promotingStudentId }
        val target=selected?.let { when(it.grade.trim()) {
            "Nursery"->"Prep";"Prep"->"1";"1"->"2";"2"->"3";"3"->"4";"4"->"5";"5"->"6";"6"->"7";"7"->"8";"8"->"Graduated";else->""
        } }.orEmpty()
        AlertDialog(onDismissRequest={promotingStudentId=-1L},title={Text(if(target=="Graduated") "Graduate student?" else "Promote student?")},
            text={Text(if(target=="Graduated") "This student will move to Previous Students / Alumni. All attendance history will be retained." else "Promote ${selected?.name ?: "this student"} from ${selected?.grade ?: ""} to class $target? Previous attendance history will be retained.")},
            confirmButton={TextButton(onClick={
                val result=db.promoteStudentToNextGrade(promotingStudentId)
                promotingStudentId=-1L
                feedback=if(result!=null) { requestSchoolCloudSync(context);if(result=="Graduated") "Student moved to Previous Students / Alumni." else "Student promoted to class $result." } else "Promotion failed. Check the student's class."
                onChange()
            },enabled=target.isNotBlank()) { Text(if(target=="Graduated") "Graduate" else "Promote") }},
            dismissButton={TextButton(onClick={promotingStudentId=-1L}){Text("Cancel")}})
    }
    if(demotingStudentId!=-1L) {
        val selected=scopedStudents.firstOrNull { it.id==demotingStudentId }
        val target=selected?.let { when(it.grade.trim()) {
            "Prep"->"Nursery";"1"->"Prep";"2"->"1";"3"->"2";"4"->"3";"5"->"4";"6"->"5";"7"->"6";"8"->"7";else->""
        } }.orEmpty()
        AlertDialog(onDismissRequest={demotingStudentId=-1L},title={Text("Demote student?")},
            text={Text("Demote ${selected?.name ?: "this student"} from class ${selected?.grade ?: ""} to class $target? Attendance history will be retained.")},
            confirmButton={TextButton(onClick={
                val result=db.demoteStudentToPreviousGrade(demotingStudentId)
                demotingStudentId=-1L
                feedback=if(result!=null) { requestSchoolCloudSync(context); "Student demoted to class $result." } else "Demotion failed. Check the student's class."
                onChange()
            },enabled=target.isNotBlank()) { Text("Demote") }},
            dismissButton={TextButton(onClick={demotingStudentId=-1L}){Text("Cancel")}})
    }
    val classDemotionTarget=when(classDemotionSource) {
        "Prep"->"Nursery";"1"->"Prep";"2"->"1";"3"->"2";"4"->"3";"5"->"4";"6"->"5";"7"->"6";"8"->"7";else->""
    }
    if(showClassDemotionConfirm) AlertDialog(onDismissRequest={showClassDemotionConfirm=false},
        title={Text("Demote whole class?")},
        text={Text("All active students in class $classDemotionSource will move to class $classDemotionTarget. Attendance history will be retained.")},
        confirmButton={TextButton(onClick={
            val (count,target)=db.demoteClassToPreviousGrade(classDemotionSource)
            showClassDemotionConfirm=false
            feedback=if(count>0) { requestSchoolCloudSync(context); "$count students demoted to class $target." } else "No active students found in class $classDemotionSource."
            onChange()
        }) { Text("Demote Class") }},
        dismissButton={TextButton(onClick={showClassDemotionConfirm=false}){Text("Cancel")}})
    if(showClassPromotionConfirm) AlertDialog(onDismissRequest={showClassPromotionConfirm=false},
        title={Text(if(classPromotionSource=="8") "Graduate whole class?" else "Promote whole class?")},
        text={Text(if(classPromotionSource=="8") "All active class 8 students will move to Previous Students / Alumni. Their attendance history will be retained." else "All active students in class $classPromotionSource will move to the next class. Their attendance history will be retained.")},
        confirmButton={TextButton(onClick={
            val (count,target)=db.promoteClassToNextGrade(classPromotionSource)
            showClassPromotionConfirm=false
            feedback=if(count>0) { requestSchoolCloudSync(context);if(target=="Graduated") "$count students moved to Previous Students / Alumni." else "$count students promoted to class $target." } else "No active students found in class $classPromotionSource."
            onChange()
        }) { Text(if(classPromotionSource=="8") "Graduate class" else "Promote class") }},
        dismissButton={TextButton(onClick={showClassPromotionConfirm=false}){Text("Cancel")}})
    if(showDeleteAllConfirm) AlertDialog(onDismissRequest={showDeleteAllConfirm=false},
        title={Text("Remove all active students?")},
        text={Text("This will move every active student to Previous Students / Alumni instead of permanently deleting records. Attendance and reports history will remain intact. This action affects this branch only.")},
        confirmButton={TextButton(onClick={
            val count=db.archiveAllActiveStudents()
            showDeleteAllConfirm=false
            feedback="$count active students moved to Previous Students / Alumni. Attendance history retained."
            requestSchoolCloudSync(context);onChange()
        }) { Text("Remove all") }},
        dismissButton={TextButton(onClick={showDeleteAllConfirm=false}){Text("Cancel")}})
    if(archivingId!=-1L) AlertDialog(onDismissRequest={archivingId=-1L},title={Text("Delete student from active list?")},
        text={Text("This student will move to Previous Students / Alumni. Existing attendance and report history will be retained; the student record will not be permanently erased.")},
        confirmButton={TextButton(onClick={val ok=db.archiveStudent(archivingId);if(ok) requestSchoolCloudSync(context);archivingId=-1L;feedback=if(ok) "Student moved to Previous Students / Alumni." else "Student could not be removed.";onChange()}){Text("Delete")}},
        dismissButton={TextButton(onClick={archivingId=-1L}){Text("Cancel")}})
}
@Composable fun TeachersPage(db:SchoolDb,role:String,teacherId:Long,onChange:()->Unit) {
    val context=LocalContext.current
    var showCredentialDialog by remember { mutableStateOf(false) }
    var credentialUsername by remember { mutableStateOf("") }
    var credentialPassword by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var editingId by remember { mutableLongStateOf(-1L) }
    var deletingId by remember { mutableLongStateOf(-1L) }
    var resetTargetId by remember { mutableLongStateOf(-1L) }
    var resetTargetName by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var father by remember { mutableStateOf("") }
    var cnic by remember { mutableStateOf("") }
    var qual by remember { mutableStateOf("") }
    var grade by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var photoUri by remember { mutableStateOf("") }
    var firebaseUid by remember { mutableStateOf("") }
    var passwordLength by remember { mutableIntStateOf(20) }
    var passwordLengthExpanded by remember { mutableStateOf(false) }
    val photoPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if(uri!=null) { photoUri=runCatching { copyPhotoToAppStorage(context,uri,db.branchId) }.getOrElse { feedback="Photo copy failed: ${it.localizedMessage}"; photoUri } } }
    fun clearForm() {
        editingId=-1L;name="";father="";cnic="";qual="";grade="";photoUri="";firebaseUid="";show=false;passwordLength=20
    }
    Text("Teachers",fontSize=22.sp,fontWeight=FontWeight.Bold)
    if(feedback.isNotBlank()) Text(feedback,color=Green,fontSize=12.sp)
    if(role=="Admin") Button(onClick={clearForm();show=true},modifier=Modifier.fillMaxWidth()){
        Icon(Icons.Default.Add,null);Text(" Add Teacher")
    }
    LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        items(if(role=="Admin") db.teachers() else db.teachers().filter { it.id==teacherId },key={it.id}) { t ->
            Card { Column(Modifier.padding(horizontal=10.dp, vertical=7.dp), verticalArrangement=Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    val teacherBitmap=remember(t.photoUri) { runCatching { if(t.photoUri.isNotBlank()) context.contentResolver.openInputStream(Uri.parse(t.photoUri))?.use { BitmapFactory.decodeStream(it)?.asImageBitmap() } else null }.getOrNull() }
                    if(teacherBitmap!=null) Image(bitmap=teacherBitmap,contentDescription="Teacher photo",modifier=Modifier.size(44.dp),contentScale=ContentScale.Crop)
                    Column(Modifier.weight(1f).padding(start=8.dp), verticalArrangement=Arrangement.spacedBy(1.dp)) {
                        Text(t.name,fontWeight=FontWeight.SemiBold,fontSize=14.sp,maxLines=1)
                        Text("Father: ${t.father}  •  CNIC: ${t.cnic}",fontSize=11.sp,maxLines=1)
                        Text("${t.qualification}  •  Class: ${t.grade}",fontSize=11.sp,maxLines=1)
                    }
                }
                Text("Firebase: ${if(t.firebaseUid.isBlank()) "Not linked" else "Linked"}",fontSize=10.sp,color=Color.Gray)
                if(role=="Admin") {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick={
                            editingId=t.id;name=t.name;father=t.father;cnic=t.cnic
                            qual=t.qualification;grade=t.grade;photoUri=t.photoUri;firebaseUid=t.firebaseUid;show=true;feedback=""
                        }) { Icon(Icons.Default.Edit,null);Text("Edit") }
                        TextButton(onClick={deletingId=t.id}) { Icon(Icons.Default.Delete,null);Text("Delete") }
                        TextButton(onClick={resetTargetId=t.id;resetTargetName=t.name}) { Icon(Icons.Default.LockReset,null);Text("Reset password") }
                    }
                    Text("Teacher permissions",fontWeight=FontWeight.SemiBold,modifier=Modifier.padding(top=8.dp))
                    listOf("attendance" to "Attendance", "students" to "Students", "reports" to "Reports", "sms" to "SMS", "teacher_manage" to "Manage teachers").forEach { (key,label) ->
                        var enabled by remember(t.id,key) { mutableStateOf(db.permission(t.id,key)) }
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            Text(label,modifier=Modifier.weight(1f))
                            Switch(checked=enabled,onCheckedChange={value -> enabled=value;db.setPermission(t.id,key,value);requestSchoolCloudSync(context);onChange()})
                        }
                    }
                }
            } }
        }
    }
    if(show) AlertDialog(
        onDismissRequest={clearForm()},
        title={Text(if(editingId==-1L) "Add Teacher" else "Edit Teacher")},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                val teacherPreview=remember(photoUri) { runCatching { if(photoUri.isNotBlank()) context.contentResolver.openInputStream(Uri.parse(photoUri))?.use { BitmapFactory.decodeStream(it)?.asImageBitmap() } else null }.getOrNull() }
                if(teacherPreview!=null) Image(bitmap=teacherPreview,contentDescription="Selected teacher photo",modifier=Modifier.size(88.dp),contentScale=ContentScale.Crop)
                OutlinedButton(onClick={photoPicker.launch(arrayOf("image/*"))}) { Icon(Icons.Default.PhotoCamera,null);Text(if(photoUri.isBlank()) "Choose Teacher Photo" else "Change Teacher Photo") }
                OutlinedTextField(name,{name=it},label={Text("Teacher name")})
                OutlinedTextField(father,{father=it},label={Text("Father name")})
                OutlinedTextField(cnic,{cnic=it},label={Text("CNIC")})
                OutlinedTextField(qual,{qual=it},label={Text("Qualification")})
                var classExpanded by remember { mutableStateOf(false) }
                val assignableClasses=listOf("Nursery","Prep","1","2","3","4","5","6","7","8")
                ExposedDropdownMenuBox(expanded=classExpanded,onExpandedChange={classExpanded=!classExpanded}) {
                    OutlinedTextField(value=grade,onValueChange={},readOnly=true,label={Text("Assign Class")},placeholder={Text("Select teacher's class")},modifier=Modifier.menuAnchor().fillMaxWidth())
                    ExposedDropdownMenu(expanded=classExpanded,onDismissRequest={classExpanded=false}) {
                        assignableClasses.forEach { className ->
                            DropdownMenuItem(text={Text(className)},onClick={grade=className;classExpanded=false})
                        }
                    }
                }
                OutlinedTextField(firebaseUid,{firebaseUid=it.trim()},label={Text("Firebase Authentication UID (optional)")},singleLine=true)
                Text("Cloud login link: create the teacher in Firebase Authentication, assign trusted teacher claims, then paste that user UID here. Never paste a password or service-account key.",fontSize=11.sp,color=Color.Gray)
                if(editingId==-1L) {
                    Text("Username = CNIC. Choose a strong temporary password length; it is generated securely and shown once after saving.",fontSize=12.sp)
                    ExposedDropdownMenuBox(expanded=passwordLengthExpanded,onExpandedChange={passwordLengthExpanded=!passwordLengthExpanded}) {
                        OutlinedTextField(value="$passwordLength characters",onValueChange={},readOnly=true,label={Text("Temporary password length")},modifier=Modifier.menuAnchor().fillMaxWidth())
                        ExposedDropdownMenu(expanded=passwordLengthExpanded,onDismissRequest={passwordLengthExpanded=false}) {
                            listOf(16,20,24,32,40,48,64).forEach { length ->
                                DropdownMenuItem(text={Text("$length characters")},onClick={passwordLength=length;passwordLengthExpanded=false})
                            }
                        }
                    }
                }
                else Text("Changing CNIC here updates the profile CNIC only; existing login username remains unchanged.",fontSize=12.sp,color=Color.Gray)
            }
        },
        confirmButton={TextButton(onClick={
            val validPhoto=photoUri.isBlank() || runCatching {
                val parsed=Uri.parse(photoUri)
                parsed.scheme=="file" && parsed.path?.let { java.io.File(it).isFile && java.io.File(it).length()>0L }==true
            }.getOrDefault(false)
            if(name.isBlank() || cnic.isBlank()) feedback="Teacher name and CNIC are required."
            else if(!validPhoto) feedback="Teacher photo file nahi mil rahi. Photo dobara select karein."
            else {
                val creating=editingId==-1L
                val ok=if(creating) db.addTeacher(name,father,cnic,qual,grade,photoUri,passwordLength)
                    else db.updateTeacher(editingId,name,father,cnic,qual,grade,photoUri)
                if(ok) {
                    val issuedPassword=if(creating) db.lastTemporaryTeacherPassword else ""
                    val issuedUsername=cnic.trim()
                    val linkedTeacherId=if(creating) db.teachers().firstOrNull { it.cnic==cnic.trim() }?.id else editingId
                    if(linkedTeacherId==null) {
                        feedback="Teacher profile saved, but its local record could not be found for Firebase linking."
                    } else {
                        val linkError=db.linkTeacherFirebaseUid(linkedTeacherId,firebaseUid)
                        if(linkError==null) {
                            feedback=if(creating) "Teacher added. Login details are shown in the secure credential window." else "Teacher profile and Firebase link updated."
                            if(creating) { credentialUsername=issuedUsername;credentialPassword=issuedPassword;showCredentialDialog=issuedPassword.isNotBlank() }
                            clearForm()
                        } else feedback="Teacher profile saved, but Firebase link was not saved: $linkError"
                    }
                    requestSchoolCloudSync(context)
                    onChange()
                } else feedback="Could not save. Check required fields and duplicate CNIC."
            }
        }) { Text("Save") }},
        dismissButton={TextButton(onClick={clearForm()}) { Text("Cancel") }}
    )
    if(showCredentialDialog) AlertDialog(
        onDismissRequest={showCredentialDialog=false;credentialPassword=""},
        title={Text("Teacher login details")},
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Save these details and share them privately with the teacher. The temporary password will not be shown again after closing this window.")
            Text("Username: $credentialUsername",fontWeight=FontWeight.SemiBold)
            Text("Temporary password: $credentialPassword",fontWeight=FontWeight.Bold,color=Blue)
            Text("The teacher must change this password after the first login.",fontSize=12.sp,color=Color.Gray)
        }},
        confirmButton={TextButton(onClick={
            val clip=android.content.ClipData.newPlainText("Teacher login details","Username: $credentialUsername\nPassword: $credentialPassword")
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
            Toast.makeText(context,"Teacher login details copied",Toast.LENGTH_LONG).show()
        }) { Text("Copy details") }},
        dismissButton={TextButton(onClick={showCredentialDialog=false;credentialPassword=""}) { Text("Done") }}
    )
    if(deletingId!=-1L) AlertDialog(
        onDismissRequest={deletingId=-1L},
        title={Text("Delete teacher?")},
        text={Text("This permanently removes this teacher login and permissions from this device. Attendance history is retained.")},
        confirmButton={TextButton(onClick={db.deleteTeacher(deletingId);requestSchoolCloudSync(context);deletingId=-1L;feedback="Teacher deleted.";onChange()}) { Text("Delete") }},
        dismissButton={TextButton(onClick={deletingId=-1L}) { Text("Cancel") }}
    )
    if(resetTargetId!=-1L) AlertDialog(
        onDismissRequest={resetTargetId=-1L;resetTargetName=""},
        title={Text("Reset teacher password?")},
        text={Text("A new one-time temporary password will be generated for $resetTargetName. The teacher must change it at next login. The current password will stop working immediately.")},
        confirmButton={TextButton(onClick={
            val targetId=resetTargetId
            if(db.resetTeacherPassword(targetId,passwordLength)) {
                val teacher=db.teachers().firstOrNull { it.id==targetId }
                credentialUsername=teacher?.cnic.orEmpty()
                credentialPassword=db.lastTemporaryTeacherPassword
                showCredentialDialog=credentialPassword.isNotBlank()
                feedback="Password reset. New login details are shown in the secure credential window."
            } else feedback="Password reset failed."
            resetTargetId=-1L;resetTargetName="";onChange()
        }) { Text("Reset password") }},
        dismissButton={TextButton(onClick={resetTargetId=-1L;resetTargetName=""}) { Text("Cancel") }}
    )
}

@Composable fun AttendancePage(db:SchoolDb,role:String,teacherId:Long,refreshKey:Int,onChange:()->Unit) {
    var q by remember { mutableStateOf("") }
    var autoMarked by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val attendanceWindowOpen = isAttendanceWindowOpen(context)
    LaunchedEffect(Unit) {
        val cutoffPrefs=context.getSharedPreferences("school_notification_settings",Context.MODE_PRIVATE)
        val cutoffHour=cutoffPrefs.getInt("attendance_cutoff_hour",9)
        val cutoffMinute=cutoffPrefs.getInt("attendance_cutoff_minute",0)
        autoMarked = withContext(Dispatchers.IO) { db.markUnmarkedAbsentAfterCutoff(cutoffHour,cutoffMinute) }
        if (autoMarked > 0) {
            requestSchoolCloudSync(context)
            SchoolNotifications.show(context, "Attendance cutoff completed", "$autoMarked unmarked student(s) were automatically marked Absent.", 9101)
        }
    }
    val allStudents = remember(refreshKey,role,teacherId) { if(role=="Teacher") db.studentsForTeacher(teacherId) else db.students() }
    var selectedClass by remember(role,teacherId) { mutableStateOf("All Classes") }
    var searchMode by remember { mutableStateOf("Name") }
    val classOptions = remember(allStudents) { listOf("All Classes") + allStudents.map { it.grade }.filter { it.isNotBlank() }.distinct().sorted() }
    val visibleStudents = remember(allStudents,q,selectedClass,searchMode) {
        allStudents.filter { student ->
            (selectedClass=="All Classes" || student.grade==selectedClass) &&
            (q.isBlank() || when(searchMode) {
                "Registration No." -> student.reg.contains(q,true)
                "B-Form No." -> student.bform.contains(q,true)
                else -> student.name.contains(q,true)
            })
        }
    }
    val statusById = remember(refreshKey,allStudents) { allStudents.associate { it.id to db.status(it.id) } }
    // Bulk absent messaging always covers the whole school, independent of the search filter.
    val absentStudents = allStudents.filter { statusById[it.id] == "Absent" && it.phone.isNotBlank() }
    Text("Daily Attendance",fontSize=22.sp,fontWeight=FontWeight.Bold)
    if(!attendanceWindowOpen) Text("Attendance marking is available only between the Admin-set start and stop times.",color=Orange,fontSize=12.sp)
    if(autoMarked>0) Text("$autoMarked unmarked students were automatically marked absent after the configured cut-off time.",color=Orange,fontSize=12.sp)
    Text(pakistanDateTime("EEEE, dd MMM yyyy",Locale.getDefault()),color=Color.Gray)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically) {
        var classExpanded by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(expanded=classExpanded,onExpandedChange={classExpanded=!classExpanded},modifier=Modifier.weight(0.82f)) {
            OutlinedTextField(value=selectedClass,onValueChange={},readOnly=true,label={Text("Class",fontSize=10.sp)},modifier=Modifier.menuAnchor().fillMaxWidth().height(58.dp),singleLine=true,textStyle=MaterialTheme.typography.bodySmall,trailingIcon={ExposedDropdownMenuDefaults.TrailingIcon(expanded=classExpanded)})
            ExposedDropdownMenu(expanded=classExpanded,onDismissRequest={classExpanded=false}) {
                classOptions.forEach { option -> DropdownMenuItem(text={Text(option)},onClick={selectedClass=option;classExpanded=false}) }
            }
        }
        var searchExpanded by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(expanded=searchExpanded,onExpandedChange={searchExpanded=!searchExpanded},modifier=Modifier.weight(0.82f)) {
            OutlinedTextField(value=searchMode,onValueChange={},readOnly=true,label={Text("Search",fontSize=10.sp)},modifier=Modifier.menuAnchor().fillMaxWidth().height(58.dp),singleLine=true,textStyle=MaterialTheme.typography.bodySmall,trailingIcon={ExposedDropdownMenuDefaults.TrailingIcon(expanded=searchExpanded)})
            ExposedDropdownMenu(expanded=searchExpanded,onDismissRequest={searchExpanded=false}) {
                listOf("Name","Registration No.","B-Form No.").forEach { option -> DropdownMenuItem(text={Text(option)},onClick={searchMode=option;q="";searchExpanded=false}) }
            }
        }
        OutlinedTextField(q,{q=it},modifier=Modifier.weight(1.35f).height(58.dp),singleLine=true,textStyle=MaterialTheme.typography.bodySmall,label={Text("Find",fontSize=10.sp)},leadingIcon={Icon(Icons.Default.Search,null,Modifier.size(16.dp))})
    }
    if(role=="Admin") {
        OutlinedButton(
            onClick={
                val recipients=absentStudents.map { it.phone.trim() }.distinct()
                if(recipients.isNotEmpty()) {
                    val message="AL JAFFAR PUBLIC SCHOOL: Your child is marked ABSENT today. Please contact the school for details."
                    val uri=Uri.parse("smsto:"+recipients.joinToString(";"))
                    runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO,uri).putExtra("sms_body",message)) }
                        .onFailure { Toast.makeText(context,"Unable to open SMS app: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
                } else Toast.makeText(context,"No absent students with mobile numbers found.",Toast.LENGTH_SHORT).show()
            },
            enabled=absentStudents.isNotEmpty(),
            modifier=Modifier.fillMaxWidth()
        ) { Icon(Icons.Default.Message,null);Text(" Message All Absent Parents (${absentStudents.size})") }
        Text("Bulk message opens your phone's SMS app. Review recipients and press Send yourself.",fontSize=11.sp,color=Color.Gray)
    }
    LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        items(visibleStudents,key={it.id}) { s ->
            val currentStatus = statusById[s.id] ?: "Not marked"
            Card { Row(Modifier.fillMaxWidth().padding(horizontal=7.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                    Text(s.name,fontWeight=FontWeight.Bold,fontSize=13.sp,maxLines=1)
                    Text("${s.grade} • ${s.reg}",fontSize=10.sp,color=Color.Gray,maxLines=1)
                    Text(currentStatus,color=when(currentStatus){"Present"->Green;"Absent"->Color.Red;"Late"->Color(0xFFB26A00);else->Color.Gray},fontSize=10.sp)
                }
                FilledTonalButton(onClick={db.mark(s.id,"Present",role,if(role=="Teacher") teacherId else null);requestSchoolCloudSync(context);onChange()},contentPadding=PaddingValues(horizontal=5.dp,vertical=0.dp),modifier=Modifier.width(68.dp).height(32.dp),enabled=attendanceWindowOpen,colors=ButtonDefaults.filledTonalButtonColors(containerColor=LightBlue,contentColor=Green)){ Text("Present",fontSize=9.sp,maxLines=1) }
                FilledTonalButton(onClick={db.mark(s.id,"Absent",role,if(role=="Teacher") teacherId else null);requestSchoolCloudSync(context);onChange()},contentPadding=PaddingValues(horizontal=5.dp,vertical=0.dp),modifier=Modifier.width(64.dp).height(32.dp),enabled=attendanceWindowOpen,colors=ButtonDefaults.filledTonalButtonColors(containerColor=Color(0xFFFFEEEE),contentColor=Color.Red)){ Text("Absent",fontSize=9.sp,maxLines=1) }
                FilledTonalButton(onClick={db.mark(s.id,"Late",role,if(role=="Teacher") teacherId else null);requestSchoolCloudSync(context);onChange()},contentPadding=PaddingValues(horizontal=5.dp,vertical=0.dp),modifier=Modifier.width(54.dp).height(32.dp),enabled=attendanceWindowOpen,colors=ButtonDefaults.filledTonalButtonColors(containerColor=Color(0xFFFFF0D6),contentColor=Color(0xFF9A5B00))){ Text("Late",fontSize=9.sp,maxLines=1) }
            }
                if(role=="Admin" && s.phone.isNotBlank()) {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick={
                            runCatching { context.startActivity(Intent(Intent.ACTION_DIAL,Uri.parse("tel:${s.phone.trim()}"))) }
                                .onFailure { Toast.makeText(context,"Unable to open phone dialer.",Toast.LENGTH_SHORT).show() }
                        }) { Icon(Icons.Default.Call,null);Text("Call Parent") }
                        TextButton(onClick={
                            val message="Dear Parent, ${s.name} (${s.grade}) is marked ${currentStatus.uppercase()} today. Please contact AL JAFFAR PUBLIC SCHOOL for details."
                            runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO,Uri.parse("smsto:${s.phone.trim()}")).putExtra("sms_body",message)) }
                                .onFailure { Toast.makeText(context,"Unable to open SMS app.",Toast.LENGTH_SHORT).show() }
                        }) { Icon(Icons.Default.Message,null);Text("SMS Parent") }
                    }
                }
            } }
        }
    }

@Composable
fun HistoricalAttendanceCorrectionPage(db:SchoolDb,refreshKey:Int,onChange:()->Unit) {
    val context = LocalContext.current
    val allStudents=remember(refreshKey) { db.students() }
    var correctionDay by remember { mutableStateOf(pakistanDateTime("yyyy-MM-dd")) }
    var correctionSearch by remember { mutableStateOf("") }
    var correctionStudentId by remember { mutableLongStateOf(-1L) }
    var correctionMessage by remember { mutableStateOf("") }
    val matches=remember(allStudents,correctionSearch) {
        allStudents.filter { correctionSearch.isNotBlank() && (it.name.contains(correctionSearch,true) || it.reg.contains(correctionSearch,true) || it.bform.contains(correctionSearch,true)) }.take(8)
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Historical Attendance Correction",fontSize=21.sp,fontWeight=FontWeight.Bold)
        Text("Admin only • Correct a saved date. Every change is recorded in the attendance audit log.",fontSize=12.sp,color=Color.Gray)
        OutlinedTextField(value=correctionDay,onValueChange={correctionDay=it},label={Text("Date (YYYY-MM-DD)")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(value=correctionSearch,onValueChange={correctionSearch=it;correctionStudentId=-1L},label={Text("Find by name, registration or B-Form")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        matches.forEach { student ->
            TextButton(onClick={correctionStudentId=student.id;correctionSearch="${student.name} • ${student.reg}"},modifier=Modifier.fillMaxWidth()) {
                Text("${student.name} • ${student.grade} • ${student.reg}")
            }
        }
        if(correctionStudentId>0L) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                Button(onClick={
                    val ok=db.correctAttendanceForDate(correctionStudentId,correctionDay,"Present","Admin",null)
                    correctionMessage=if(ok) "Historical attendance saved as Present." else "Check the date and student."
                    if(ok) { requestSchoolCloudSync(context); onChange() }
                },modifier=Modifier.weight(1f)) { Text("Present") }
                Button(onClick={
                    val ok=db.correctAttendanceForDate(correctionStudentId,correctionDay,"Absent","Admin",null)
                    correctionMessage=if(ok) "Historical attendance saved as Absent." else "Check the date and student."
                    if(ok) { requestSchoolCloudSync(context); onChange() }
                },modifier=Modifier.weight(1f),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFB3261E))) { Text("Absent") }
                Button(onClick={
                    val ok=db.correctAttendanceForDate(correctionStudentId,correctionDay,"Late","Admin",null)
                    correctionMessage=if(ok) "Historical attendance saved as Late." else "Check the date and student."
                    if(ok) { requestSchoolCloudSync(context); onChange() }
                },modifier=Modifier.weight(1f),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFFFF0D6),contentColor=Color(0xFF9A5B00))) { Text("Late") }
            }
        }
        if(correctionMessage.isNotBlank()) Text(correctionMessage,color=MaterialTheme.colorScheme.primary,fontSize=12.sp)
    }
}

@Composable fun AccessDenied() {
    Column(Modifier.fillMaxWidth().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        Icon(Icons.Default.Lock,null,tint=Orange,modifier=Modifier.size(44.dp))
        Text("Access not allowed",fontWeight=FontWeight.Bold,fontSize=20.sp)
        Text("Please contact Admin to enable this permission.")
    }
}

@Composable fun ReportsPage(db:SchoolDb,role:String,teacherId:Long,refreshKey:Int) {
    val today=pakistanDateTime("yyyy-MM-dd")
    val assignedGrade=if(role=="Teacher") db.teacherAssignedGrade(teacherId) else ""
    var fromDay by remember { mutableStateOf(today) }
    var toDay by remember { mutableStateOf(today) }
    var grade by remember(role,teacherId) { mutableStateOf(if(role=="Teacher") assignedGrade else "All") }
    var dateError by remember { mutableStateOf("") }
    val grades=if(role=="Teacher") listOf(assignedGrade).filter { it.isNotBlank() } else listOf("All","Nursery","Prep","1","2","3","4","5","6","7","8")
    val validDates = remember(fromDay,toDay) {
        runCatching {
            val format=SimpleDateFormat("yyyy-MM-dd",Locale.US).apply { isLenient=false }
            val from=format.parse(fromDay) ?: error("Invalid start date")
            val to=format.parse(toDay) ?: error("Invalid end date")
            from.time <= to.time
        }.getOrDefault(false)
    }
    val reportRangeDays=remember(fromDay,toDay,validDates) {
        if(!validDates) 0L else runCatching {
            val format=SimpleDateFormat("yyyy-MM-dd",Locale.US).apply { isLenient=false }
            val from=format.parse(fromDay)!!.time
            val to=format.parse(toDay)!!.time
            ((to-from)/86400000L)+1L
        }.getOrDefault(0L)
    }
    val context=LocalContext.current
    val auditRecords=remember(fromDay,toDay,validDates,refreshKey,role,teacherId) {
        if(validDates) db.auditHistory(fromDay,toDay,limit=300) else emptyList()
    }
    val auditExportLauncher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if(uri!=null && role=="Admin") runCatching {
            fun auditCsvCell(raw:String):String {
                val safe=if(raw.trimStart().startsWith("=") || raw.trimStart().startsWith("+") || raw.trimStart().startsWith("-") || raw.trimStart().startsWith("@")) "'" + raw else raw
                return "\"" + safe.replace("\"","\"\"") + "\""
            }
            val header=listOf("Student","Date","Previous Status","New Status","Changed At","Actor Role","Teacher")
            val rows=auditRecords.map { listOf(it.studentName,it.day,it.oldStatus,it.newStatus,it.changedAt,it.actorRole,it.teacherName) }
            val csv=(listOf(header)+rows).joinToString("\r\n") { row -> row.joinToString(",") { auditCsvCell(it) } }+"\r\n"
            context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) } ?: error("Unable to save CSV file.")
        }.onSuccess {
            db.recordSessionActivity("ATTENDANCE_AUDIT_EXPORTED","Admin","Admin","branch=${db.branchId}; rows=${auditRecords.size}; range=${fromDay}..${toDay}; format=CSV")
            Toast.makeText(context,"Attendance audit CSV exported.",Toast.LENGTH_LONG).show()
        }.onFailure { Toast.makeText(context,"Export failed: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
    }
    var cloudReportStatus by remember { mutableStateOf("") }
    var cloudRefresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(fromDay,toDay,role,teacherId,validDates,reportRangeDays) {
        if(role!="Teacher" || !validDates || assignedGrade.isBlank()) return@LaunchedEffect
        if(reportRangeDays>366L) {
            cloudReportStatus="Cloud history download is limited to 366 days per request. Local records remain available."
            return@LaunchedEffect
        }
        if(FirebaseAuth.getInstance().currentUser==null) return@LaunchedEffect
        cloudReportStatus="Loading assigned-class cloud attendance…"
        try {
            val result=syncTeacherAttendanceRange(db,teacherId,assignedGrade,fromDay,toDay)
            if(result!=null) {
                cloudRefresh++
                cloudReportStatus="Cloud history checked: ${result.first} row(s) received; ${result.second} local row(s) merged."
            }
        } catch(issue:Exception) {
            cloudReportStatus="Cloud history unavailable: ${issue.localizedMessage ?: "connection or permissions error"}"
        }
    }
    val reportGrade=if(role=="Teacher") assignedGrade else if(grade=="All") "" else grade
    val records=remember(fromDay,toDay,reportGrade,validDates,refreshKey,role,cloudRefresh) { if(validDates && (role!="Teacher" || assignedGrade.isNotBlank())) db.attendanceHistory(fromDay,toDay,reportGrade) else emptyList() }
    val present=records.count { it.status=="Present" }
    val late=records.count { it.status=="Late" }
    val absent=records.count { it.status=="Absent" }
    val classSummaries=records.groupBy { it.grade }.toSortedMap().map { (className,items) ->
        className to Triple(items.count { it.status=="Present" },items.count { it.status=="Late" },items.count { it.status=="Absent" })
    }
    fun setRange(kind:String) {
        val calendar=Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Karachi"))
        val end=calendar.time
        when(kind) {
            "Week" -> calendar.add(Calendar.DAY_OF_YEAR,-6)
            "Month" -> calendar.set(Calendar.DAY_OF_MONTH,1)
            "Year" -> { calendar.set(Calendar.MONTH,Calendar.JANUARY);calendar.set(Calendar.DAY_OF_MONTH,1) }
            "Today" -> Unit
        }
        fromDay=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(calendar.time)
        toDay=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(end)
        dateError=""
    }
    Text("Attendance Reports",fontSize=22.sp,fontWeight=FontWeight.Bold)
    if(cloudReportStatus.isNotBlank()) Text(cloudReportStatus,fontSize=12.sp,color=Color.Gray)
    Text("Quick date ranges",fontWeight=FontWeight.Medium)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        listOf("Today","Week","Month","Year").forEach { range ->
            FilterChip(selected=false,onClick={setRange(range)},label={Text(range)},modifier=Modifier.weight(1f))
        }
    }
    Text("Custom date range: YYYY-MM-DD",color=Color.Gray,fontSize=12.sp)
    OutlinedTextField(fromDay,{fromDay=it;dateError=""},label={Text("From date")},modifier=Modifier.fillMaxWidth(),isError=fromDay.isNotBlank() && !validDates)
    OutlinedTextField(toDay,{toDay=it;dateError=""},label={Text("To date")},modifier=Modifier.fillMaxWidth(),isError=toDay.isNotBlank() && !validDates)
    if(!validDates) Text("Please enter valid dates (YYYY-MM-DD) and ensure From date is not after To date.",color=Color.Red,fontSize=12.sp)
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded=expanded,onExpandedChange={expanded=!expanded}) {
        OutlinedTextField(grade,{grade=it},readOnly=true,label={Text("Class filter")},modifier=Modifier.menuAnchor().fillMaxWidth())
        ExposedDropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) { grades.forEach { DropdownMenuItem(text={Text(it)},onClick={grade=it;expanded=false}) } }
    }
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        StatCard("Present",present.toString(),Green,Modifier.weight(1f))
        StatCard("Late",late.toString(),Color(0xFFB26A00),Modifier.weight(1f))
        StatCard("Absent",absent.toString(),Orange,Modifier.weight(1f))
        StatCard("Total",records.size.toString(),Blue,Modifier.weight(1f))
    }
    Text("Class-wise summary",fontWeight=FontWeight.Bold,modifier=Modifier.padding(top=12.dp))
    if(classSummaries.isEmpty()) Text("No attendance records for this date range.",color=Color.Gray,fontSize=12.sp)
    classSummaries.forEach { (className,counts) ->
        Card { Row(Modifier.fillMaxWidth().padding(10.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("Class $className",fontWeight=FontWeight.SemiBold)
            Text("P: ${counts.first} • L: ${counts.second} • A: ${counts.third}",fontSize=12.sp)
        } }
    }
    Text("Attendance history (${records.size} records)",fontWeight=FontWeight.Bold,modifier=Modifier.padding(top=12.dp))
    LazyColumn(verticalArrangement=Arrangement.spacedBy(6.dp)) {
        items(records) { r ->
            Card { Column(Modifier.fillMaxWidth().padding(10.dp)) {
                Text(r.studentName,fontWeight=FontWeight.Bold)
                Text("${r.grade} • ${r.day} • ${r.status}")
                Text("Father: ${r.fatherName} • Marked: ${r.markedAt}",fontSize=11.sp,color=Color.Gray)
            } }
        }
        item {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                Text("Attendance Audit Log (latest 300 changes)",fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
                if(role=="Admin") OutlinedButton(onClick={auditExportLauncher.launch("AL_JAFFAR_attendance_audit.csv")},enabled=auditRecords.isNotEmpty() && validDates) { Text("Export Audit CSV") }
            }
        }
        items(auditRecords) { a ->
            Card { Column(Modifier.fillMaxWidth().padding(10.dp)) {
                Text(a.studentName,fontWeight=FontWeight.Bold)
                Text("${a.day}: ${a.oldStatus} → ${a.newStatus}")
                Text("Changed: ${a.changedAt} • By: ${a.actorRole}",fontSize=11.sp,color=Color.Gray)
            } }
        }
    }
}


@Composable fun AdminActionAuditPage(db:SchoolDb) {
    val context=LocalContext.current
    var search by remember { mutableStateOf("") }
    var refreshKey by remember { mutableIntStateOf(0) }
    val actions=remember(refreshKey) { db.recentAdminActions(500) }
    val exportLauncher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if(uri!=null) runCatching {
            val header=listOf("Changed At","Action","Target Type","Target ID","Detail")
            fun csvCell(raw:String):String {
                val safe=if(raw.trimStart().startsWith("=") || raw.trimStart().startsWith("+") || raw.trimStart().startsWith("-") || raw.trimStart().startsWith("@")) "'" + raw else raw
                return "\"" + safe.replace("\"","\"\"") + "\""
            }
            val csv=(listOf(header)+actions.map { row ->
                val parts=row.split(" • ",limit=5)
                (0..4).map { parts.getOrElse(it){""} }
            }).joinToString("\r\n") { row -> row.joinToString(",") { csvCell(it) } }+"\r\n"
            context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) } ?: error("Unable to save CSV file.")
        }.onSuccess {
            db.recordSessionActivity("ADMIN_ACTION_AUDIT_EXPORTED","Admin","Admin","branch=${db.branchId}; rows=${actions.size}; format=CSV")
            Toast.makeText(context,"Admin action audit CSV exported.",Toast.LENGTH_LONG).show()
            refreshKey++
        }.onFailure { Toast.makeText(context,"Export failed: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
    }
    val filtered=remember(actions,search) { if(search.isBlank()) actions else actions.filter { it.contains(search.trim(),ignoreCase=true) } }
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Admin Action Audit",fontSize=22.sp,fontWeight=FontWeight.Bold)
        Text("Local history of sensitive Admin actions on this device. Latest 500 entries.",fontSize=12.sp,color=Color.Gray)
        OutlinedTextField(value=search,onValueChange={search=it},modifier=Modifier.fillMaxWidth(),label={Text("Search action, record ID or detail")},singleLine=true)
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Showing ${filtered.size} of ${actions.size}",modifier=Modifier.weight(1f),fontSize=12.sp,color=Color.Gray)
            OutlinedButton(onClick={refreshKey++}) { Icon(Icons.Default.Refresh,null);Text("Refresh") }
            OutlinedButton(onClick={exportLauncher.launch("AL_JAFFAR_admin_action_audit.csv")}) { Text("Export CSV") }
        }
        if(filtered.isEmpty()) {
            Text(if(actions.isEmpty()) "No Admin actions have been recorded yet." else "No matching audit entries found.",color=Color.Gray,modifier=Modifier.padding(12.dp))
        } else LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(filtered) { entry ->
                val parts=entry.split(" • ",limit=5)
                Card {
                    Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                        Text(parts.getOrElse(1) { "Admin action" }.replace('_',' '),fontWeight=FontWeight.Bold)
                        Text("${parts.getOrElse(2) { "" }} • ID: ${parts.getOrElse(3) { "" }}",fontSize=12.sp)
                        if(parts.getOrElse(4) { "" }.isNotBlank()) Text(parts[4],fontSize=12.sp,color=Color.Gray)
                        Text(parts.firstOrNull().orEmpty(),fontSize=11.sp,color=Color.Gray)
                    }
                }
            }
        }
    }
}

@Composable fun TeacherAccountPage(db:SchoolDb,teacherId:Long,currentUsername:String,onUsernameChanged:(String)->Unit) {
    val context = LocalContext.current
    val teacherProfile = remember(teacherId) { db.teachers().firstOrNull { it.id == teacherId } }
    var cloudEmail by remember { mutableStateOf("") }
    var cloudPassword by remember { mutableStateOf("") }
    var cloudBusy by remember { mutableStateOf(false) }
    var cloudMessage by remember { mutableStateOf("") }
    var cloudLinked by remember(teacherId) { mutableStateOf(teacherProfile?.firebaseUid?.isNotBlank() == true) }
    var username by remember(currentUsername) { mutableStateOf(currentUsername) }
    var oldPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("My Teacher Account",fontSize=22.sp,fontWeight=FontWeight.Bold)
        TeacherCloudProfileCard(db,teacherId)
        if(db.teacherNeedsPasswordChange(teacherId)) Text("Security notice: Your password is still the temporary default. Change it now to continue using the app.",color=Orange,fontWeight=FontWeight.SemiBold)
        OutlinedTextField(username,{username=it},label={Text("Login username")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(oldPassword,{oldPassword=it},label={Text("Current password")},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        OutlinedTextField(newPassword,{newPassword=it},label={Text("New password (minimum 8 characters)")},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        OutlinedTextField(confirmPassword,{confirmPassword=it},label={Text("Confirm new password")},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        if(message.isNotBlank()) Text(message,color=if(saved) Green else Color.Red)
        Button(onClick={
            message=""
            saved=false
            if(newPassword!=confirmPassword) message="New passwords do not match."
            else {
                val error=db.changeTeacherCredentials(teacherId,username.trim(),oldPassword,newPassword)
                if(error==null) {
                    saved=true
                    message="Account updated successfully. Please use your new login details next time."
                    onUsernameChanged(username.trim())
                    oldPassword=""
                    newPassword=""
                    confirmPassword=""
                } else message=error
            }
        },modifier=Modifier.fillMaxWidth()) { Text("Update account") }
        Text("Passwords are stored as PBKDF2 hashes on this device. Ask Admin for a reset if you lose your current password.",fontSize=12.sp,color=Color.Gray)
        Divider()
        Text("Secure School Cloud Connection",fontSize=18.sp,fontWeight=FontWeight.Bold)
        Text(if(cloudLinked) "This local teacher account is linked to a trusted Firebase identity." else "Connect the Firebase account provisioned for your teacher profile to download the latest assigned-class roster and encrypted face templates.")
        OutlinedTextField(
            value=cloudEmail,
            onValueChange={cloudEmail=it},
            label={Text("School cloud email")},
            enabled=!cloudBusy,
            modifier=Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value=cloudPassword,
            onValueChange={cloudPassword=it},
            label={Text("School cloud password")},
            visualTransformation=PasswordVisualTransformation(),
            enabled=!cloudBusy,
            modifier=Modifier.fillMaxWidth()
        )
        if(cloudMessage.isNotBlank()) Text(cloudMessage,color=if(cloudLinked) Green else Color.Red)
        Button(
            onClick={
                cloudMessage=""
                val localTeacher=teacherProfile
                if(db.branchId!="main") {
                    cloudMessage="Cloud connection is currently enabled only for Main Campus."
                } else if(localTeacher==null || cloudEmail.isBlank() || cloudPassword.isBlank()) {
                    cloudMessage="Enter the Firebase cloud email and password provisioned for this teacher."
                } else {
                    cloudBusy=true
                    FirebaseAuth.getInstance().signOut()
                    FirebaseAuth.getInstance().signInWithEmailAndPassword(cloudEmail.trim(),cloudPassword)
                        .addOnCompleteListener { signInTask ->
                            if(!signInTask.isSuccessful) {
                                cloudBusy=false
                                FirebaseAuth.getInstance().signOut()
                                cloudMessage="Cloud sign-in failed: ${signInTask.exception?.localizedMessage ?: "Check cloud credentials."}"
                            } else {
                                val signedIn=FirebaseAuth.getInstance().currentUser
                                signedIn?.getIdToken(true)?.addOnCompleteListener { tokenTask ->
                                    val claims=if(tokenTask.isSuccessful) tokenTask.result?.claims.orEmpty() else emptyMap()
                                    val classes=(claims["classIds"] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
                                    val authorized=tokenTask.isSuccessful &&
                                        claims["role"]=="teacher" &&
                                        claims["cloudSyncEnabled"]==true &&
                                        claims["studentCloudSyncEnabled"]==true &&
                                        claims["attendanceEnabled"]==true &&
                                        (claims["schoolId"] as? String)?.matches(Regex("[A-Za-z0-9_-]{3,64}"))==true &&
                                        localTeacher.grade.trim() in classes
                                    if(!authorized || signedIn==null) {
                                        cloudBusy=false
                                        FirebaseAuth.getInstance().signOut()
                                        cloudMessage="This Firebase account is not authorized for this teacher's assigned class and student-directory sync. Ask Admin to provision the trusted claims."
                                    } else {
                                        val existingUid=localTeacher.firebaseUid.trim()
                                        if(existingUid.isBlank()) {
                                            cloudBusy=false
                                            FirebaseAuth.getInstance().signOut()
                                            cloudMessage="Admin must first link this teacher's Firebase UID in the Teachers section. This prevents a different school account from claiming the local teacher record."
                                        } else if(existingUid!=signedIn.uid) {
                                            cloudBusy=false
                                            FirebaseAuth.getInstance().signOut()
                                            cloudMessage="This Firebase account does not match the UID linked by School Admin."
                                        } else {
                                            cloudBusy=false
                                            cloudLinked=true
                                            cloudPassword=""
                                            cloudMessage=if(claims["biometricSyncEnabled"]==true) "Secure cloud account connected. Student roster syncs automatically; face templates sync only when the Admin face-recognition policy is enabled." else "Secure cloud account connected. Student roster will sync automatically; this account is not authorized for face-template sync."
                                            requestSchoolCloudSync(context)
                                        }
                                    }
                                } ?: run {
                                    cloudBusy=false
                                    FirebaseAuth.getInstance().signOut()
                                    cloudMessage="Could not verify the Firebase teacher claims."
                                }
                            }
                        }
                }
            },
            enabled=!cloudBusy,
            modifier=Modifier.fillMaxWidth()
        ) { Text(if(cloudBusy) "Connecting…" else if(cloudLinked) "Reconnect School Cloud Account" else "Connect School Cloud Account") }
        Text("The cloud account must be created and assigned by the school Firebase administrator. The private cloud password is used only for Firebase sign-in; it is not saved in the school database.",fontSize=12.sp,color=Color.Gray)
    }
}


@Composable
fun BackupRestorePage(db: SchoolDb) {
    val context= LocalContext.current
    var backupPassword by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val exportLauncher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if(uri!=null) {
            if(backupPassword.length<10) { message="Backup password kam az kam 10 characters ka hona chahiye."; return@rememberLauncherForActivityResult }
            busy=true
            scope.launch {
                val result=withContext(Dispatchers.IO) {
                    val lease=runCatching { SchoolDatabaseLock.acquire(context) }.getOrElse { null }
                    if(lease==null) "Backup failed: school database is busy." else try {
                        runCatching {
                    val file=context.getDatabasePath(db.dbFileName)
                    val checkpointed=db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(FULL)",null).use {
                        it.moveToFirst() && it.getInt(0)==0
                    }
                    require(checkpointed) { "Database is busy; backup dobara try karein." }
                    db.close()
                    try {
                        require(file.isFile && file.length()>0L) { "School database file nahi mili." }
                        val bytes=file.readBytes()
                        val archive=SchoolBackup.createArchive(bytes,java.io.File(context.filesDir,db.photoDirectoryName),db.branchId)
                        val encrypted=SchoolBackup.encrypt(archive,backupPassword)
                        context.contentResolver.openOutputStream(uri)?.use { it.write(encrypted) } ?: error("Backup file save nahi ho saki.")
                        context.getSharedPreferences("school_backup_status",Context.MODE_PRIVATE).edit().putLong("last_backup_"+db.branchId,System.currentTimeMillis()).apply()
                        "Encrypted backup successfully saved. Password safe rakhein."
                    } finally {
                        db.writableDatabase
                    }
                    db.recordSessionActivity("BACKUP_CREATED","Admin","Admin","Encrypted backup export completed for branch ${db.branchId}")
                    "Encrypted backup successfully saved. Password safe rakhein."
                        }.getOrElse { "Backup failed: ${it.localizedMessage}" }
                    } finally { lease.close() }
                }
                message=result;busy=false;backupPassword=""
            }
        }
    }
    val importLauncher=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) {
            if(backupPassword.length<10) { message="Restore password enter karein (minimum 10 characters)."; return@rememberLauncherForActivityResult }
            busy=true
            scope.launch {
                val result=withContext(Dispatchers.IO) {
                    val lease=runCatching { SchoolDatabaseLock.acquire(context) }.getOrElse { null }
                    if(lease==null) "Restore failed: school database is busy." else try {
                        runCatching {
                    val encrypted=context.contentResolver.openInputStream(uri)?.use { input ->
                        val output=java.io.ByteArrayOutputStream()
                        val buffer=ByteArray(8192)
                        while(true) {
                            val count=input.read(buffer)
                            if(count<0) break
                            require(output.size()+count <= 102*1024*1024) { "Encrypted backup exceeds the 102 MB import limit." }
                            output.write(buffer,0,count)
                        }
                        output.toByteArray()
                    } ?: error("Backup file read nahi ho saki.")
                    val plain=SchoolBackup.decrypt(encrypted,backupPassword)
                    val isArchive=plain.size>=2 && plain[0]==0x50.toByte() && plain[1]==0x4b.toByte()
                    require(isArchive || db.branchId=="main") { "Unlabelled legacy database backups can only be restored to Main Campus. Use this branch's encrypted archive for secondary branches." }
                    val temp=java.io.File(context.cacheDir,"restore_check.db")
                    try {
                        if(isArchive) {
                            val stageDir=java.io.File(context.cacheDir,"restore_validation").apply { mkdirs() }
                            try {
                                val stageDb=java.io.File(stageDir,"school.db")
                                SchoolBackup.restoreArchive(plain,stageDb,java.io.File(stageDir,"photos"),db.photoDirectoryName,db.branchId)
                                stageDb.copyTo(temp,overwrite=true)
                            } finally {
                                stageDir.deleteRecursively()
                            }
                        } else temp.writeBytes(plain)
                        val check=try {
                            SQLiteDatabase.openDatabase(temp.absolutePath,null,SQLiteDatabase.OPEN_READONLY)
                        } catch(error:Exception) {
                            temp.delete()
                            throw error
                        }
                        val required=setOf("students","teachers","attendance","teacher_permissions","attendance_audit")
                        val found=mutableSetOf<String>()
                        var integrityOk=false
                        var validationPassed=false
                        try {
                            check.rawQuery("SELECT name FROM sqlite_master WHERE type='table'",null).use { c -> while(c.moveToNext()) found.add(c.getString(0)) }
                            integrityOk=check.rawQuery("PRAGMA quick_check",null).use { cursor ->
                                cursor.moveToFirst() && cursor.getString(0).equals("ok",ignoreCase=true)
                            }
                            require(found.containsAll(required)) { "Backup file mein required school tables nahi hain." }
                            require(integrityOk) { "Backup database integrity check failed; original data was not changed." }
                            validationPassed=true
                        } finally {
                            check.close()
                            if(isArchive || !validationPassed) temp.delete()
                        }
                    val live=context.getDatabasePath(db.dbFileName)
                    val recoveryDir=java.io.File(context.filesDir,if(db.branchId=="main") "restore_recovery" else "restore_recovery_${db.branchId}")
                    require(recoveryDir.exists() || recoveryDir.mkdirs()) { "Could not create restore recovery folder." }
                    val previous=java.io.File(recoveryDir,"before_restore.db")
                    val livePhotos=java.io.File(context.filesDir,db.photoDirectoryName)
                    val previousPhotos=java.io.File(recoveryDir,"before_restore_photos")
                    val restoreMarker=java.io.File(recoveryDir,"restore_in_progress.flag")
                    val restoreMarkerTemp=java.io.File(recoveryDir,"restore_in_progress.tmp")
                    require(!previous.exists() && !previousPhotos.exists() && !restoreMarker.exists() && !restoreMarkerTemp.exists()) {
                        "A previous restore recovery snapshot is still present. Preserve it and resolve recovery before starting another restore."
                    }
                    val checkpointed=db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(FULL)",null).use {
                        it.moveToFirst() && it.getInt(0)==0
                    }
                    require(checkpointed) { "Database is busy; restore dobara try karein." }
                    db.close()
                    var databaseSnapshotReady=false
                    var photoSnapshotReady=false
                    var rollbackCompleted=false
                    try {
                        if(live.exists()) live.copyTo(previous,overwrite=true)
                        databaseSnapshotReady=true
                        if(isArchive) {
                            if(livePhotos.exists()) livePhotos.copyRecursively(previousPhotos,overwrite=true)
                            photoSnapshotReady=true
                        }
                        restoreMarkerTemp.delete()
                        restoreMarkerTemp.writeText("databaseExists=${live.exists()}\nphotosExist=${livePhotos.exists()}")
                        require(restoreMarkerTemp.renameTo(restoreMarker)) { "Could not write restore recovery marker." }
                        if(isArchive) {
                            val restoreDir=java.io.File(context.cacheDir,"restore_apply").apply { mkdirs() }
                            val stagedDb=java.io.File(restoreDir,"school.db")
                            stagedDb.delete()
                            SchoolBackup.restoreArchive(plain,stagedDb,livePhotos,db.photoDirectoryName,db.branchId)
                            require(stagedDb.isFile && stagedDb.length()>0L) { "Restored database stage is missing." }
                            stagedDb.copyTo(live,overwrite=true)
                        } else {
                            temp.copyTo(live,overwrite=true)
                            SchoolBackup.rebasePhotoUris(live,livePhotos,livePhotos,db.photoDirectoryName)
                        }
                        db.writableDatabase
                        // Keystore keys are device-bound; restored biometric templates must be re-enrolled.
                        db.deleteAllFaceTemplates()
                        runCatching { SecureFaceTemplateCrypto.deleteKey() }
                        require(!restoreMarker.exists() || restoreMarker.delete()) { "Could not finalize restore recovery marker." }
                        rollbackCompleted=true
                        db.writableDatabase
                        db.recordSessionActivity("BACKUP_RESTORED","Admin","Admin","Encrypted backup restore completed for branch ${db.branchId}")
                        "Restore successful. App data updated. Face templates were excluded and must be re-enrolled on this device."
                    } catch(e:Exception) {
                        if(databaseSnapshotReady) {
                            if(previous.exists()) previous.copyTo(live,overwrite=true) else live.delete()
                        }
                        if(isArchive && photoSnapshotReady) {
                            livePhotos.deleteRecursively()
                            if(previousPhotos.exists()) previousPhotos.copyRecursively(livePhotos,overwrite=true)
                        }
                        db.writableDatabase
                        require(!restoreMarker.exists() || restoreMarker.delete()) { "Restore rollback completed, but its recovery marker could not be cleared." }
                        rollbackCompleted=true
                        throw e
                    } finally {
                        if(rollbackCompleted) {
                            previous.delete()
                            previousPhotos.deleteRecursively()
                            recoveryDir.delete()
                        }
                    }
                    } finally {
                        temp.delete()
                        java.io.File(context.cacheDir,"restore_validation").deleteRecursively()
                        java.io.File(context.cacheDir,"restore_apply").deleteRecursively()
                    }
                        }.getOrElse { "Restore failed: ${it.localizedMessage}" }
                    } finally { lease.close() }
                }
                message=result;busy=false;backupPassword=""
            }
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("Encrypted Backup & Restore",fontSize=22.sp,fontWeight=FontWeight.Bold)
        Text("Admin-only • AES-256-GCM encryption",color=Color.Gray,fontSize=12.sp)
        OutlinedTextField(backupPassword,{backupPassword=it},label={Text("Backup / restore password")},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth(),singleLine=true)
        Text("Password minimum 10 characters. Restore ke liye bilkul yehi password use karein. Password bhoolne par backup open nahi ho sakega.",fontSize=12.sp,color=Color.Gray)
        Button(onClick={exportLauncher.launch("AL_JAFFAR_encrypted_backup.ajbackup")},enabled=!busy && backupPassword.length>=10,modifier=Modifier.fillMaxWidth()) { Text("Create Encrypted Backup") }
        OutlinedButton(onClick={importLauncher.launch(arrayOf("application/octet-stream","application/zip","*/*"))},enabled=!busy && backupPassword.length>=10,modifier=Modifier.fillMaxWidth()) { Text("Restore From Backup") }
        if(busy) CircularProgressIndicator()
        if(message.isNotBlank()) Text(message,color=if(message.contains("successful") || message.contains("saved")) Green else Color.Red)
        Text("Backup mein school database aur app ke private storage mein copied student/teacher photos encrypted form mein shamil hoti hain. Biometric face templates portable backup mein shamil nahi hote because Android Keystore keys device-bound hain; restore ke baad face enrollment dobara karni hogi. Purane database-only backups bhi restore kiye ja sakte hain; un mein photos shamil nahi hotin.",fontSize=12.sp,color=Color.Gray)
    }
}


@Composable fun SessionSecurityPage() {
    val context=LocalContext.current
    val prefs=remember { context.getSharedPreferences("school_session_security",Context.MODE_PRIVATE) }
    var selectedMinutes by remember { mutableStateOf((prefs.getLong("timeout_ms",5L*60L*1000L)/60_000L).coerceIn(1L,60L).toString()) }
    var saved by remember { mutableStateOf(false) }
    val choices=listOf("5","10","15","30")
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        Text("Session Security",fontSize=23.sp,fontWeight=FontWeight.Bold,color=Blue)
        Text("Agar app background mein selected duration se zyada rahe, Admin aur Teacher session expire ho jayega. App dobara kholne par login zaroori hoga.",fontSize=14.sp,color=Color.Gray)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("Automatic logout timeout",fontWeight=FontWeight.SemiBold)
                choices.forEach { minutes ->
                    Row(Modifier.fillMaxWidth().clickable { selectedMinutes=minutes;saved=false }.padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically) {
                        RadioButton(selected=selectedMinutes==minutes,onClick={selectedMinutes=minutes;saved=false})
                        Text("$minutes minutes",modifier=Modifier.padding(start=8.dp))
                    }
                }
                Button(onClick={
                    prefs.edit().putLong("timeout_ms",selectedMinutes.toLong()*60_000L).apply()
                    saved=true
                },modifier=Modifier.fillMaxWidth()) { Text("Save timeout") }
                if(saved) Text("Session timeout setting saved.",color=Green,fontSize=13.sp)
                Text("Default: 5 minutes. This setting applies when the app is sent to the background; it does not log out users during active use.",fontSize=12.sp,color=Color.Gray)
            }
        }
    }
}

@Composable fun SessionActivityPage(db:SchoolDb) {
    val context=LocalContext.current
    var search by remember { mutableStateOf("") }
    var refreshKey by remember { mutableIntStateOf(0) }
    val entries=remember(refreshKey) { db.recentSessionActivity(500) }
    val exportLauncher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if(uri!=null) runCatching {
            val header=listOf("Changed At","Event","Actor Role","Username","Detail")
            fun csvCell(raw:String):String {
                val safe=if(raw.trimStart().startsWith("=") || raw.trimStart().startsWith("+") || raw.trimStart().startsWith("-") || raw.trimStart().startsWith("@")) "'" + raw else raw
                return "\"" + safe.replace("\"","\"\"") + "\""
            }
            val csv=(listOf(header)+entries.map { row ->
                val parts=row.split(" • ",limit=5)
                (0..4).map { parts.getOrElse(it){""} }
            }).joinToString("\r\n") { row -> row.joinToString(",") { csvCell(it) } }+"\r\n"
            context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) } ?: error("Unable to save CSV file.")
        }.onSuccess {
            db.recordSessionActivity("SESSION_ACTIVITY_EXPORTED","Admin","Admin","branch=${db.branchId}; rows=${entries.size}; format=CSV")
            Toast.makeText(context,"Session activity CSV exported.",Toast.LENGTH_LONG).show()
            refreshKey++
        }.onFailure { Toast.makeText(context,"Export failed: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
    }
    val filtered=remember(entries,search) { if(search.isBlank()) entries else entries.filter { it.contains(search.trim(),ignoreCase=true) } }
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Session Activity",fontSize=22.sp,fontWeight=FontWeight.Bold)
        Text("Is device aur selected branch ki recent sign-in, logout aur session-expiry history. Latest 500 entries.",fontSize=12.sp,color=Color.Gray)
        OutlinedTextField(value=search,onValueChange={search=it},modifier=Modifier.fillMaxWidth(),label={Text("Search event, role or username")},singleLine=true)
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Showing ${filtered.size} of ${entries.size}",modifier=Modifier.weight(1f),fontSize=12.sp,color=Color.Gray)
            OutlinedButton(onClick={refreshKey++}) { Icon(Icons.Default.Refresh,null);Text("Refresh") }
            OutlinedButton(onClick={exportLauncher.launch("AL_JAFFAR_session_activity.csv")}) { Text("Export CSV") }
        }
        if(filtered.isEmpty()) Text(if(entries.isEmpty()) "No session activity recorded yet. New events will appear after sign-in." else "No matching entries.",color=Color.Gray,modifier=Modifier.padding(12.dp))
        else LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(filtered) { entry ->
                val parts=entry.split(" • ",limit=5)
                Card { Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Text(parts.getOrElse(1){"Session event"}.replace('_',' '),fontWeight=FontWeight.Bold)
                    Text("${parts.getOrElse(2){""}} • ${parts.getOrElse(3){""}}",fontSize=12.sp)
                    Text(parts.getOrElse(4){""},fontSize=12.sp,color=Color.Gray)
                    Text(parts.getOrElse(0){""},fontSize=11.sp,color=Color.Gray)
                } }
            }
        }
    }
}

@Composable fun TeacherAccessOverviewPage(db:SchoolDb) {
    val context=LocalContext.current
    var refreshKey by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    val teachers=remember(refreshKey) { db.teachers() }
    val permissionKeys=listOf("attendance" to "Attendance","students" to "Students","reports" to "Reports","sms" to "SMS","teacher_manage" to "Manage teachers")
    val rows=remember(teachers,refreshKey) {
        teachers.map { teacher ->
            teacher to permissionKeys.map { (key,label) -> label to db.permission(teacher.id,key) }
        }
    }
    val filtered=remember(rows,search) { if(search.isBlank()) rows else rows.filter { (teacher,perms) -> teacher.name.contains(search.trim(),true) || teacher.grade.contains(search.trim(),true) || teacher.loginUsername.contains(search.trim(),true) } }
    val exportLauncher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if(uri!=null) runCatching {
            fun cell(raw:String):String {
                val safe=if(raw.trimStart().startsWith("=") || raw.trimStart().startsWith("+") || raw.trimStart().startsWith("-") || raw.trimStart().startsWith("@")) "'" + raw else raw
                return "\"" + safe.replace("\"","\"\"") + "\""
            }
            val header=listOf("Teacher ID","Teacher Name","Assigned Class","Username") + permissionKeys.map { it.second }
            val data=filtered.map { (teacher,perms) ->
                listOf(teacher.id.toString(),teacher.name,teacher.grade,teacher.loginUsername) + perms.map { if(it.second) "Enabled" else "Disabled" }
            }
            val csv=(listOf(header)+data).joinToString("\r\n") { row -> row.joinToString(",") { cell(it) } }+"\r\n"
            context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) } ?: error("Unable to save CSV file.")
        }.onSuccess {
            db.recordSessionActivity("TEACHER_ACCESS_OVERVIEW_EXPORTED","Admin","Admin","branch=${db.branchId}; teachers=${filtered.size}; format=CSV")
            Toast.makeText(context,"Teacher access report exported.",Toast.LENGTH_LONG).show()
            refreshKey++
        }.onFailure { Toast.makeText(context,"Export failed: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
    }
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Teacher Access Overview",fontSize=22.sp,fontWeight=FontWeight.Bold)
        Text("Manage each teacher’s access for ${db.branchId}. Switch a permission on or off here; changes are saved on this device and queued for authorized cloud sync.",fontSize=12.sp,color=Color.Gray)
        OutlinedTextField(value=search,onValueChange={search=it},modifier=Modifier.fillMaxWidth(),label={Text("Search teacher, class or username")},singleLine=true)
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Showing ${filtered.size} of ${teachers.size} teachers",modifier=Modifier.weight(1f),fontSize=12.sp,color=Color.Gray)
            OutlinedButton(onClick={refreshKey++}) { Icon(Icons.Default.Refresh,null);Text("Refresh") }
            OutlinedButton(onClick={exportLauncher.launch("AL_JAFFAR_teacher_access.csv")},enabled=filtered.isNotEmpty()) { Text("Export CSV") }
        }
        if(filtered.isEmpty()) Text(if(teachers.isEmpty()) "No teacher accounts found." else "No matching teachers.",color=Color.Gray)
        else LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(filtered,key={it.first.id}) { (teacher,perms) ->
                Card {
                    Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        Text(teacher.name,fontWeight=FontWeight.Bold)
                        Text("Class: ${teacher.grade.ifBlank { "Not assigned" }} • Username: ${teacher.loginUsername}",fontSize=12.sp,color=Color.Gray)
                        perms.forEachIndexed { index,(label,enabled) ->
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                Text(label,modifier=Modifier.weight(1f),fontSize=13.sp)
                                Switch(checked=enabled,onCheckedChange={value ->
                                    val key=permissionKeys[index].first
                                    db.setPermission(teacher.id,key,value)
                                    requestSchoolCloudSync(context)
                                    refreshKey++
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable fun LoginSecurityPage(db:SchoolDb) {
    val context=LocalContext.current
    var search by remember { mutableStateOf("") }
    var refreshKey by remember { mutableIntStateOf(0) }
    val entries=remember(refreshKey) { db.recentSessionActivity(500).filter { row -> row.split(" • ").getOrNull(1) in setOf("FAILED_LOGIN","SUSPICIOUS_LOGIN","LOGIN_LOCKOUT") } }
    val filtered=remember(entries,search) { if(search.isBlank()) entries else entries.filter { it.contains(search.trim(),ignoreCase=true) } }
    val exportLauncher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if(uri!=null) runCatching {
            fun securityCsvCell(raw:String):String {
                val safe=if(raw.trimStart().startsWith("=") || raw.trimStart().startsWith("+") || raw.trimStart().startsWith("-") || raw.trimStart().startsWith("@")) "'" + raw else raw
                return "\"" + safe.replace("\"","\"\"") + "\""
            }
            val header=listOf("Changed At","Security Event","Actor Role","Username","Detail")
            val rows=filtered.map { entry ->
                val parts=entry.split(" • ",limit=5)
                (0..4).map { parts.getOrElse(it){""} }
            }
            val csv=(listOf(header)+rows).joinToString("\r\n") { row -> row.joinToString(",") { securityCsvCell(it) } }+"\r\n"
            context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) } ?: error("Unable to save CSV file.")
        }.onSuccess {
            db.recordSessionActivity("LOGIN_SECURITY_EXPORTED","Admin","Admin","branch=${db.branchId}; rows=${filtered.size}; format=CSV")
            Toast.makeText(context,"Login security CSV exported.",Toast.LENGTH_LONG).show()
            refreshKey++
        }.onFailure { Toast.makeText(context,"Export failed: ${it.localizedMessage}",Toast.LENGTH_LONG).show() }
    }
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Login Security",fontSize=22.sp,fontWeight=FontWeight.Bold)
        Text("Failed sign-ins, repeated attempts and teacher account lockouts. Suspicious alert is raised after 3 consecutive failed local Teacher attempts; lockout applies after 5.",fontSize=12.sp,color=Color.Gray)
        OutlinedTextField(value=search,onValueChange={search=it},modifier=Modifier.fillMaxWidth(),label={Text("Search username, role or event")},singleLine=true)
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Showing ${filtered.size} events",modifier=Modifier.weight(1f),fontSize=12.sp,color=Color.Gray)
            OutlinedButton(onClick={refreshKey++}) { Icon(Icons.Default.Refresh,null);Text("Refresh") }
            OutlinedButton(onClick={exportLauncher.launch("AL_JAFFAR_login_security.csv")},enabled=filtered.isNotEmpty()) { Text("Export CSV") }
        }
        if(filtered.isEmpty()) Text("No failed or suspicious login events recorded in the latest activity records.",color=Color.Gray,modifier=Modifier.padding(12.dp))
        else LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(filtered) { entry ->
                val parts=entry.split(" • ",limit=5)
                val alert=parts.getOrElse(1){""}=="SUSPICIOUS_LOGIN" || parts.getOrElse(1){""}=="LOGIN_LOCKOUT"
                Card { Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text(parts.getOrElse(1){"Login event"}.replace('_',' '),fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
                        if(alert) Text("ALERT",color=Color.Red,fontWeight=FontWeight.Bold,fontSize=11.sp)
                    }
                    Text("${parts.getOrElse(2){""}} • ${parts.getOrElse(3){""}}",fontSize=12.sp)
                    Text(parts.getOrElse(4){""},fontSize=12.sp,color=Color.Gray)
                    Text(parts.getOrElse(0){""},fontSize=11.sp,color=Color.Gray)
                } }
            }
        }
    }
}

@Composable fun BackupStatusPage(db:SchoolDb) {
    val context=LocalContext.current
    val prefs=remember { context.getSharedPreferences("school_backup_status",Context.MODE_PRIVATE) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var reminderDays by remember { mutableStateOf(prefs.getInt("reminder_days_"+db.branchId,7).toString()) }
    val lastBackup=remember(refreshKey) { prefs.getLong("last_backup_"+db.branchId,0L) }
    val now=System.currentTimeMillis()
    val ageDays=if(lastBackup>0L) ((now-lastBackup).coerceAtLeast(0L)/86_400_000L) else -1L
    val due=lastBackup==0L || ageDays>=reminderDays.toLong()
    val dateText=if(lastBackup>0L) SimpleDateFormat("dd MMM yyyy, hh:mm a",Locale.getDefault()).apply { timeZone=java.util.TimeZone.getTimeZone("Asia/Karachi") }.format(Date(lastBackup)) else "No successful backup recorded on this device"
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("Backup Status & Reminders",fontSize=22.sp,fontWeight=FontWeight.Bold,color=Blue)
        Text("Branch: ${db.branchId}",fontSize=13.sp,color=Color.Gray)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Last successful encrypted backup",fontWeight=FontWeight.SemiBold)
                Text(dateText,fontSize=16.sp)
                if(lastBackup>0L) Text("Approx. $ageDays day(s) ago",fontSize=12.sp,color=Color.Gray)
                Text(if(due) "Backup reminder due — create a fresh encrypted backup." else "Backup is within your selected reminder interval.",color=if(due) Color(0xFFB45309) else Green,fontWeight=FontWeight.SemiBold)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("Reminder interval",fontWeight=FontWeight.SemiBold)
                Text("Show an in-app reminder when this branch has no recorded backup or the selected number of days has passed.",fontSize=12.sp,color=Color.Gray)
                listOf("7","14","30").forEach { days ->
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        RadioButton(selected=reminderDays==days,onClick={reminderDays=days})
                        Text("Every $days days")
                    }
                }
                Button(onClick={
                    prefs.edit().putInt("reminder_days_"+db.branchId,reminderDays.toInt()).apply()
                    refreshKey++
                },modifier=Modifier.fillMaxWidth()) { Text("Save reminder interval") }
                OutlinedButton(onClick={refreshKey++},modifier=Modifier.fillMaxWidth()) { Icon(Icons.Default.Refresh,null);Text("Refresh status") }
            }
        }
        Text("This status is recorded on this device and separately for each branch. Only a successful backup export from this app updates the date. Restoring a file does not count as creating a new backup. The reminder is shown in the app; it does not run a background backup or send an SMS/email notification. Keep a copy of the encrypted backup somewhere safe.",fontSize=12.sp,color=Color.Gray)
    }
}

@Composable fun DatabaseIntegrityPage(db:SchoolDb) {
    var refreshKey by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<List<String>?>(null) }
    var checkedAt by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf("") }

    LaunchedEffect(refreshKey,db.branchId) {
        checking=true
        result=null
        errorMessage=""
        val outcome=withContext(Dispatchers.IO) {
            runCatching {
                val rows=mutableListOf<String>()
                db.readableDatabase.rawQuery("PRAGMA quick_check",null).use { cursor ->
                    while(cursor.moveToNext()) rows.add(cursor.getString(0) ?: "Unknown SQLite result")
                }
                rows
            }
        }
        outcome.onSuccess { rows ->
            result=rows
            checkedAt=pakistanDateTime("yyyy-MM-dd HH:mm:ss",Locale.getDefault())
        }.onFailure { error ->
            errorMessage=error.localizedMessage ?: "Database check could not be completed."
        }
        checking=false
    }

    val healthy=result?.let { it.size==1 && it.first().equals("ok",ignoreCase=true) }==true
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("Database Integrity",fontSize=22.sp,fontWeight=FontWeight.Bold,color=Blue)
        Text("Branch: ${db.branchId}",fontSize=13.sp,color=Color.Gray)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("SQLite consistency check",fontWeight=FontWeight.SemiBold)
                when {
                    checking -> {
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(modifier=Modifier.size(22.dp),strokeWidth=2.dp)
                            Text("Checking database pages…")
                        }
                    }
                    errorMessage.isNotBlank() -> {
                        Text("Check could not complete",fontWeight=FontWeight.SemiBold,color=Orange)
                        Text(errorMessage,fontSize=13.sp)
                    }
                    result!=null && healthy -> {
                        Text("SQLite reports: OK",fontWeight=FontWeight.SemiBold,color=Green)
                        Text("No consistency issue was reported by PRAGMA quick_check.",fontSize=13.sp)
                    }
                    result!=null -> {
                        Text("SQLite reported a possible issue",fontWeight=FontWeight.SemiBold,color=Color(0xFFB45309))
                        result.orEmpty().forEach { Text("• ${it.take(500)}",fontSize=13.sp,color=Color(0xFFB45309)) }
                        Text("Do not delete or overwrite this database. Create/preserve an encrypted backup if possible and ask the project administrator to review it.",fontSize=12.sp)
                    }
                }
                if(checkedAt.isNotBlank()) Text("Last checked: $checkedAt",fontSize=11.sp,color=Color.Gray)
                OutlinedButton(onClick={refreshKey++},enabled=!checking,modifier=Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Refresh,null)
                    Text("Run check again")
                }
            }
        }
        Text("This is a read-only SQLite PRAGMA quick_check for the selected local branch. It does not repair data, verify photos or encrypted backup archives, or confirm cloud consistency. Run it when the app is otherwise idle; large databases may take time.",fontSize=12.sp,color=Color.Gray)
    }
}

@Composable fun StorageHealthPage(db:SchoolDb) {
    val context=LocalContext.current
    var refreshKey by remember { mutableIntStateOf(0) }
    val stats=remember(refreshKey) {
        val database=context.getDatabasePath(db.dbFileName)
        val dbBytes=listOf(database,java.io.File(database.path+"-wal"),java.io.File(database.path+"-shm")).filter { it.isFile }.sumOf { it.length() }
        val photoRoot=java.io.File(context.filesDir,db.photoDirectoryName)
        fun folderBytes(folder:java.io.File):Long = folder.listFiles()?.sumOf { child -> if(child.isDirectory) folderBytes(child) else child.length() } ?: 0L
        val photoBytes=if(photoRoot.exists()) folderBytes(photoRoot) else 0L
        val stat=android.os.StatFs(context.filesDir.absolutePath)
        val free=stat.availableBytes
        val total=stat.totalBytes
        Triple(dbBytes to photoBytes,free to total, database.exists())
    }
    fun formatBytes(value:Long):String {
        val mb=value/1024.0/1024.0
        return if(mb>=1024.0) String.format(Locale.getDefault(),"%.2f GB",mb/1024.0) else String.format(Locale.getDefault(),"%.1f MB",mb)
    }
    val dbBytes=stats.first.first
    val photoBytes=stats.first.second
    val freeBytes=stats.second.first
    val totalBytes=stats.second.second
    val warnings=buildList {
        if(!stats.third) add("Database file is not currently present on disk.")
        if(freeBytes<500L*1024L*1024L) add("Device free storage is below 500 MB. Export a backup and free device space.")
        if(dbBytes>200L*1024L*1024L) add("Database files exceed 200 MB. Review old records and create an encrypted backup.")
        if(photoBytes>500L*1024L*1024L) add("School photo storage exceeds 500 MB. Review photo retention and backup.")
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("Database Storage Health",fontSize=22.sp,fontWeight=FontWeight.Bold,color=Blue)
        Text("Branch: ${db.branchId}",fontSize=13.sp,color=Color.Gray)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Storage overview",fontWeight=FontWeight.SemiBold)
                Text("Database + WAL/SHM: ${formatBytes(dbBytes)}")
                Text("School photos: ${formatBytes(photoBytes)}")
                Text("Available device storage: ${formatBytes(freeBytes)}")
                Text("Device data partition: ${formatBytes(totalBytes)}")
                Text("Photo and database figures are branch-specific; free device storage is shared.",fontSize=11.sp,color=Color.Gray)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(if(warnings.isEmpty()) "No storage warning detected" else "Storage warnings (${warnings.size})",fontWeight=FontWeight.SemiBold,color=if(warnings.isEmpty()) Green else Color(0xFFB45309))
                if(warnings.isEmpty()) Text("Current storage readings are within the app's advisory thresholds.",fontSize=13.sp)
                warnings.forEach { Text("• $it",fontSize=13.sp,color=Color(0xFFB45309)) }
            }
        }
        OutlinedButton(onClick={refreshKey++},modifier=Modifier.fillMaxWidth()) { Icon(Icons.Default.Refresh,null);Text("Refresh storage readings") }
        Text("Read-only device storage estimates. These readings do not verify backup contents, database integrity, or cloud storage. Android may reserve system storage, and other apps can change free space at any time.",fontSize=12.sp,color=Color.Gray)
    }
}

