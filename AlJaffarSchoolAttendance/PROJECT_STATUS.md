# AL JAFFAR PUBLIC SCHOOL — Attendance App

## Release status

**Status: Release candidate under development; not yet approved for live school records.**

Latest verified CI run: GitHub Actions run **48575778527** (run 466), commit `ff256b8fce00db6602daf54f9fd45b8a3156129a`.
- Android `testDebugUnitTest`, `assembleDebug`, and `assembleRelease` completed successfully (`BUILD SUCCESSFUL`).
- Debug APK and unsigned release candidate APK artifacts were uploaded.
- Firestore emulator security checks: **19 passed**. Firebase Storage emulator security checks: **9 passed**.
- The verified source includes restore rollback recovery-copy preservation, stale teacher-profile cleanup, Admin-only school-photo deletion, and deletion of legacy lowercase student mirror documents when the Admin revokes student-directory opt-in.
- CI uses a placeholder Firebase configuration solely to compile. It does not validate the real school's Firebase project, real accounts, production deployment, signed APK, or physical devices.

## Implemented in source

### Attendance and school records
- Offline-first local SQLite records for students, teachers and daily attendance.
- Admin and Teacher roles, teacher permission controls, and local teacher password hashing with PBKDF2-HMAC-SHA256; legacy plaintext passwords are upgraded after successful login.
- Teacher account screen, password change, first-login password change flow and Admin-controlled account/permission management.
- Present, Late and Absent statuses; date/class-filtered history, student reports, monthly calendar, attendance percentages and low-attendance indicator.
- Configurable automatic absence cutoff, default **9:00 AM**. Foreground and WorkManager paths use transactional marking to avoid duplicate absence entries. WorkManager timing is inexact and Android may delay execution.
- Attendance audit history, teacher activity summary, and manual attendance correction support.
- Parent SMS action opens the phone's composer with a draft; staff must review and send it.

### Import, export and backup
- Student CSV import/export and native XLSX workbook read/write utilities.
- XLSX import review supports header mapping, row-level validation, school-existing and file-internal duplicate checks, and Admin confirmation of valid rows.
- Student and class attendance XLSX report exports.
- Monthly student attendance report export to both Excel (.xlsx) and printable multi-page PDF, with current-month/previous-month shortcuts, class and student filters, totals, attendance-rate calculation, and branch name in the report header.
- Password-protected encrypted backup archive uses PBKDF2-HMAC-SHA256 and AES-256-GCM; includes database and private student/teacher photos, excludes device-bound face templates, validates archive paths and size limits, and stages rollback copies.
- Restore photo URI rebasing is implemented for app-private photo files. A recent source fix preserves recovery copies if automatic rollback itself fails; this behavior is compile/unit-test verified but still needs real-device interrupted-restore testing.

### Multi-branch operation
- Admin can register branches and select the active branch before login.
- Each branch uses a separate SQLite database and a separate private photo directory; students, teachers, attendance, calendar, corrections, academic sessions, message drafts, and reports are isolated by branch.
- Backup/restore and interrupted-restore recovery use the selected branch database and photo folder. Automatic absence cutoff processes every registered branch.
- **Cloud limitation:** Firebase cloud sync remains enabled only for the existing Main Campus tenant. Secondary branches are deliberately fail-closed for cloud sync until branch-specific trusted claims, Firestore paths/rules, and multi-branch cloud tests are provisioned. Do not enable cloud sync for secondary branches by bypassing this gate.

### Privacy, camera and cloud foundations
- Guardian face-consent/withdrawal and encrypted local template storage foundations. Group-photo workflow is staff-reviewed; ML Kit face detection is not identity recognition. Automatic face identity matching and automatic face attendance remain disabled.
- RTSP playback foundation and LAN ONVIF discovery/media-profile retrieval for compatible devices. ONVIF control currently requires HTTPS endpoints. Proprietary V380 P2P is not implemented; no exact school camera/NVR has been verified.
- Firebase Auth and trusted custom-claim checks, local attendance outbox, WorkManager upload/retry, class-scoped teacher roster/current-day and historical attendance reads, minimized teacher profile mirror (stale profiles are removed after teacher unlink/deletion), shared attendance conflict queue/review and Admin opt-in student-directory mirror.
- Student directory cloud mirroring is separately gated by the trusted `studentCloudSyncEnabled` claim and defaults off. Sensitive student identifiers, parent contacts, photos and face templates are excluded from the minimized student mirror.
- Root `firebase.json` targets root `firestore.rules`, `firestore.indexes.json` and `storage.rules`. Admins can delete stored school photos for privacy cleanup; teachers cannot. Emulator tests cover school/class access restrictions, student mirror opt-in, teacher-profile cleanup permissions and photo storage rules. Production deployment has not occurred.

## Known limitations — do not describe these as completed

- Automated SMS gateway delivery and delivery receipts are not implemented.
- Face identity recognition is not integrated or enabled.
- CCTV compatibility is not guaranteed; it depends on exact model, firmware, credentials, network and exposed RTSP/ONVIF services.
- Cloud source code and emulator tests do not prove live Firebase deployment or multi-device production sync.
- Secondary branch Firebase cloud sync is not implemented; secondary branch records remain isolated and local on each device until branch-specific claims/rules are deployed.
- CI build uses placeholder Firebase configuration and outputs an **unsigned** release APK. It is not a store-ready or production-signed release.
- No school Android device acceptance test has been completed.

## Remaining release gates

1. Complete the remaining source review and expand regression tests for database migrations, attendance cutoff/idempotency, cloud retry/conflict handling and backup/restore safety. Latest CI currently passes on commit `ff256b8`.
3. Test fresh install and supported database upgrades using synthetic data; verify Admin/Teacher permissions at every sensitive operation.
4. Test CSV/XLSX import preview, duplicate handling, malformed/oversized files and monthly PDF/Excel export accuracy on Android devices.
4a. Test branch creation, switching, data isolation, branch-specific backup/restore, interrupted restore recovery and cutoff on at least two Android devices. Secondary branch cloud sync must remain disabled until its claims/rules are implemented and tested.
5. Test encrypted backup/restore on a second device, including photos, SQLite WAL/SHM state, interrupted restore and rollback failure recovery.
6. Deploy Firestore rules, indexes and Storage rules to Firebase project `aljaffarschoolattendance`; provision real identities and custom claims only through a trusted Admin SDK environment. Never put service-account credentials in the app, repository or chat.
7. Test two-device offline attendance, retry, duplicate safety and conflict review against the real Firebase project. Keep cloud sync disabled until authorization and data-flow tests pass.
8. Test cutoff behavior, notification permission, WorkManager scheduling and manual attendance fallback on target Android versions.
9. Verify the exact school CCTV model/firmware before promising camera compatibility.
10. Keep face identity matching disabled unless a licensed model has been validated for child-age false matches, spoof/liveness risk, consent and retention.
11. If automated SMS is required, select and approve a Pakistan-supported provider, sender ID, budget and secure server-side integration.
12. Sign the final APK with the school's private release keystore, install it on school devices and complete acceptance testing.

## Local setup

1. Open the nested `AlJaffarSchoolAttendance` folder in Android Studio.
2. Add the school's Firebase `google-services.json` to `app/google-services.json` (this file is intentionally not committed).
3. Run `gradlew.bat testDebugUnitTest assembleDebug` on Windows.
4. Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Firebase deployment

- Android application ID: `com.aljaffar.attendance`
- Firebase project ID: `aljaffarschoolattendance`
- From the repository root, after trusted Firebase CLI authentication and project configuration:
  `firebase deploy --project aljaffarschoolattendance --only firestore:rules,firestore:indexes,storage`
- Trusted claims include `schoolId`, `role`, `cloudSyncEnabled`, teacher `classIds`, and optional Admin `studentCloudSyncEnabled`. Claims must be issued server-side by a trusted administrator.
- Do not commit `google-services.json`, service-account keys, release keystores, student records or biometric data.
