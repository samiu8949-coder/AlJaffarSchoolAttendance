# AL JAFFAR PUBLIC SCHOOL Attendance App

## Current development status — consolidated release in progress

This branch is still a development build. A GitHub Actions run for an earlier commit is in progress; it does not yet verify the latest password-security changes, and no device test has been completed. Do not use it for live student records until the security and verification work below is complete.

### Implemented in source so far
- Local student and teacher registration records.
- Teacher permission toggles controlled by Admin.\n- Teacher local passwords are now stored with PBKDF2-HMAC-SHA256 hashes; existing plaintext teacher passwords are upgraded after successful login.\n- Teachers have a self-service Account screen to change username and password (new password minimum 8 characters).
- Daily Present/Absent attendance.\n- Attendance screen updated: Present and Absent actions are compact stacked controls; student list/status data is cached for the current screen refresh, and the 9:00 AM cutoff database operation runs off the UI thread.
- Date-range and class-filtered attendance history screen.
- A 9:00 AM cutoff check in the attendance screen.
- WorkManager periodic background cutoff worker (Android may delay periodic work; it is not an exact-time alarm).
- Parent absence SMS composer launched from the attendance list, with the student's name and class in the draft. The user reviews and sends the SMS; the app does not silently send messages.\n- Admin student import/export in Excel-compatible UTF-8 CSV format (not native XLSX).\n- GitHub Actions workflow added to compile a debug APK and upload it as a build artifact.
- Firebase Admin email/password sign-in.
- Initial Firestore repository methods for student and attendance upload/listeners, scoped by a school identifier.

### Still not implemented or verified
- Full bidirectional Firestore synchronization, teacher Firebase identity linking, trusted custom-claim provisioning, conflict resolution and cloud photo upload/download.
- Native Excel (.xlsx) import/export and import preview/validation (CSV is available, but XLSX is not).
- Student and teacher photo capture, storage and editing.
- Face recognition/matching. A camera permission or face-detection library alone is not face recognition.
- CCTV live viewing/ingestion. RTSP/ONVIF/Hikvision/V380 support depends on the exact camera/NVR model, firmware, credentials and network access.
- SMS gateway automation, delivery reports and provider credentials. Current feature only opens the phone's SMS composer.
- Admin teacher password reset workflow and server-side role enforcement.
- Local/cloud audit event coverage, backup/restore automation, consent records and biometric retention controls.

## Firebase security rules added (not yet deployed)
- Root firestore.rules and storage.rules now scope access to request.auth.token.schoolId and request.auth.token.role.
- Admin claim can manage school data; teacher claim is limited to assigned classIds for attendance and read access.
- Audit log documents are append-only for members and readable only by Admin.
- Student/teacher photo Storage paths are limited to Admin writes, image MIME types and 5 MB files. Face-data Storage is explicitly denied.
- Deploy with firebase deploy --only firestore:rules,storage from the repository root after configuring the Firebase CLI project.
- IMPORTANT: these rules require trusted server-issued custom claims (schoolId, role, and teacher classIds). Do not set claims from the Android client. Existing teacher accounts use local SQLite login and are not yet Firebase-authenticated, so cloud sync is not live and teachers will not pass these cloud rules until a secure identity-linking/backend flow is implemented.
- Rules have not been deployed or emulator-tested. Keep the existing deny-all production rules until a Firebase Admin SDK claims-provisioning process and emulator tests are complete. The repository class remains a data-access foundation, not proof that cloud sync is live.

## Local setup
1. Open the nested `AlJaffarSchoolAttendance` project folder in Android Studio.
2. Put your own Firebase `google-services.json` in `app/google-services.json`.
3. Never commit `google-services.json`, signing keys, student records or biometric data to this public repository.
4. Build with `gradlew.bat assembleDebug` on Windows.
5. APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## CCTV compatibility
The intended generic integration is RTSP/ONVIF where the camera/NVR exposes a compatible stream/API. Hikvision ISAPI/RTSP and V380 vendor-specific support require model/firmware verification. No camera brand or model can be guaranteed universally compatible.

## Production privacy and safety requirements
- Obtain parent/guardian consent before processing children's face data.
- Encrypt sensitive data in transit and at rest; strictly limit access and retention.
- Keep manual attendance available at all times.
- Do not upload face templates or student photos until secure rules, consent and retention are in place.
- Test cloud access rules, offline conflicts, backups, SMS behavior, cutoff scheduling, supported cameras and the final APK on actual school devices.
