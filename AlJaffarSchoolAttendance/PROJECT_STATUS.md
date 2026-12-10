# AL JAFFAR PUBLIC SCHOOL Attendance App

## Current development status — consolidated release in progress

This branch is still a development build. A GitHub Actions run for an earlier commit is in progress; it does not yet verify the latest password-security changes, and no device test has been completed. Do not use it for live student records until the security and verification work below is complete.

### Implemented in source so far
- Local student and teacher registration records.
- Teacher permission toggles controlled by Admin.\n- Teacher local passwords are now stored with PBKDF2-HMAC-SHA256 hashes; existing plaintext teacher passwords are upgraded after successful login.\n- Teachers have a self-service Account screen to change username and password (new password minimum 8 characters).
- Daily Present/Absent/Late attendance.\n- Attendance screen provides Present, Late and Absent actions; student list/status data is cached for the current screen refresh, and the 9:00 AM cutoff database operation runs off the UI thread.
- Date-range and class-filtered attendance history screen.
- A 9:00 AM cutoff check in the attendance screen.
- WorkManager periodic background cutoff worker (Android may delay periodic work; it is not an exact-time alarm).
- Parent absence SMS composer launched from the attendance list, with the student's name and class in the draft. The user reviews and sends the SMS; the app does not silently send messages.\n- Admin student import/export in Excel-compatible UTF-8 CSV format (not native XLSX).\n- GitHub Actions workflow added to compile a debug APK and upload it as a build artifact.
- Firebase Admin email/password sign-in.
- Initial Firestore repository methods for student and attendance upload/listeners, scoped by a school identifier.

### Still not implemented or verified
- Full bidirectional Firestore synchronization, teacher-screen cloud read integration, conflict resolution and cloud photo upload/download.
- Native Excel (.xlsx) import/export and import preview/validation (CSV is available, but XLSX is not).
- Student and teacher photo capture, storage and editing.
- Face recognition/matching. A camera permission or face-detection library alone is not face recognition.
- CCTV live viewing/ingestion. RTSP/ONVIF/Hikvision/V380 support depends on the exact camera/NVR model, firmware, credentials and network access.
- SMS gateway automation, delivery reports and provider credentials. Current feature only opens the phone's SMS composer.
- Verify Admin teacher password reset and trusted server-issued cloud role enforcement in final security testing; local password hashing and forced first-login change are implemented.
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


---

## Current source audit addendum (2026-12-09)

This section supersedes older feature-status bullets above where they conflict. It is a source-tree review only; no Android build, automated test, Firebase emulator test, or physical-device test was run for this audit.

### Features now present in the current source tree
- Student attendance reports with date/class filtering, monthly calendar, monthly totals and attendance percentage.
- Student attendance XLSX export and class-wise attendance XLSX export.
- Low-attendance filter/alert below 75% in the student attendance report.
- Attendance audit history and teacher attendance activity summary.
- Encrypted backup archive using AES-GCM/PBKDF2 includes the SQLite database and copied student/teacher photos from app-private storage; restore rollback logic is present but still needs device verification.
- Camera configuration includes RTSP playback and ONVIF WS-Discovery/media-profile support (HTTPS device endpoints only); no exact physical camera model has been verified and proprietary V380 P2P is not supported.
- Face consent, encrypted template storage and privacy controls exist as foundations. ML Kit face detection is not identity recognition; no production recognition model is integrated.
- Cloud outbox/status foundation and trusted-claim-gated attendance uploads are present. Firestore rules require server-issued claims and remain intentionally restrictive; cloud behavior is not production-verified.
- XLSX read/write utility exists in StudentXlsx.kt. The existence of the parser alone does not prove end-to-end import preview, validation, duplicate handling or UI wiring; verify those flows on-device before release.
- Student/teacher photo URI fields and picker flows exist. The current encrypted archive includes the app-private photo directory; verify photo URI continuity after restore on a second device.

### Release blockers — do not mark project production-complete yet
1. Build and resolve all compile/resource/dependency errors, then run unit/instrumentation checks.
2. Test fresh install and database upgrades from every supported prior schema version; verify attendance, student/teacher CRUD, permissions, reports, Excel import/export and backup/restore.
3. Complete a safe native XLSX import flow with preview, required-column mapping, row-level validation, duplicate summary and explicit confirmation; reject malformed/oversized workbooks safely.
4. Verify encrypted photo archive restore, photo URI continuity, WAL/SHM handling and rollback after an interrupted restore on target devices.
5. Security review: random one-time temporary teacher passwords, PBKDF2 password hashing, forced first-login change and Admin-only password reset are present in source. Verify them on-device and validate teacher permissions at every sensitive action, not only navigation visibility.
6. Cloud: provision identities and custom claims only from a trusted backend; implement retry-safe two-way sync and conflict policy; test Firestore/Storage rules in emulator, including cross-school denial. Keep cloud sync disabled until all are complete.
7. CCTV: obtain exact V380 Pro camera model/firmware and determine whether ONVIF/RTSP is available; implement and test discovery/stream connection only against that supported device. Current camera screen is configuration-only.
8. Face recognition: integrate only a licensed, validated model with documented accuracy/liveness safeguards and guardian consent/withdrawal; do not auto-mark attendance from face detection alone. Keep recognition disabled until verified.
9. Test real SMS composer behavior, notification permission handling, cutoff scheduling and manual attendance fallback on target Android devices.
10. Generate and install the final signed release APK, verify app label/version, permissions, offline behavior, data migration and restore on school devices.

### Release policy
- Never use real student data on an unverified build.
- Never commit Firebase config secrets, signing keys, student records, photos, passwords or biometric data.
- Do not deploy permissive Firestore/Storage rules to bypass missing identity provisioning.
- This branch remains a development/release-candidate source tree until the blockers above are completed and tested.


---

## Cloud-sync development update (2026-12-10)

- The local database is now schema version 15. It tracks successful student-cloud sync fingerprints and stable registration keys, normalizes registration numbers to uppercase for cross-device IDs, and stores an optional unique Firebase UID link for each local teacher.
- Admin WorkManager sync can mirror changed active student records and remove cloud records for locally archived students, but only when the refreshed trusted Firebase token contains the separate claim `studentCloudSyncEnabled: true`.
- Student cloud documents are minimized to local ID, registration number, student name and class, plus updater/schema metadata. B-Form, father name, parent phone, student/teacher photos and face templates are not uploaded by this mirror.
- Student and attendance cloud document IDs use the school registration number (not the device-local SQLite student ID), allowing matching records on separate devices to target the same cloud document. Registration numbers must be non-empty, unique school-wide and limited to letters, digits, underscore or hyphen. Last successful write currently wins; conflict review remains pending.
- Student mirroring is **off by default**. The ordinary `cloudSyncEnabled` claim does not enable it. A trusted Firebase administrator must explicitly approve and set the additional claim after privacy, purpose, retention and deletion review.
- Revoking the student mirror claim causes the next successful Admin worker run to delete cloud student documents previously mirrored by that device.
- Student mirroring is one-way from local Admin device to Firestore. Teacher Firebase cloud sign-in and Admin UID linking are now present in source. Class-scoped teacher Firestore listeners now merge mirrored student records and current-day attendance into local SQLite. Historical attendance/report downloads, teacher profile sync and conflict-review workflow remain incomplete.
- Teacher cloud login refreshes and validates trusted `role`, `schoolId`, `cloudSyncEnabled` and `classIds` claims, then requires the Firebase UID to be linked by Admin to a local teacher whose assigned class is present in the claim. Local offline login remains available.
- After cloud teacher login, class-scoped Firestore listeners merge assigned-class student records and current-day attendance into the local database. Incoming attendance does not overwrite local pending/failed outbox changes; cloud imports are audited locally and are not echoed back to the upload queue.
- These are source changes only. They have not been build-verified, emulator-tested or exercised with a Firebase project/device. Keep production student mirroring disabled until those checks and school approval are complete.
---

## Latest development update — 2026-12-10 (source changes; verification pending)

This section supersedes older status bullets above where they conflict.

### Cloud synchronization
- Admin attendance uploads use the stable student registration number plus date as the Firestore document key, rather than a device-local SQLite row ID.
- Registration numbers are normalized to uppercase in local writes/migration and cloud document keys so case differences cannot create separate cross-device attendance records.
- Admin student directory mirroring remains explicitly opt-in through the separate trusted `studentCloudSyncEnabled` claim and is off by default.
- Firebase-authenticated teachers now have class-scoped Firestore listeners wired into the logged-in session. The assigned-class roster and current-day attendance are merged into local SQLite.
- Pending/failed local attendance outbox changes are not overwritten by incoming cloud attendance. Imported cloud attendance is written to the local audit history without being re-queued as a new upload.
- Teacher Reports, Student Attendance Report and Class Summary can now fetch assigned-class historical attendance for their selected range (maximum 366 days per request), paginate Firestore results, and merge them into local SQLite. Teacher profile synchronization and a full versioned conflict-review workflow are still incomplete. Last successful cloud write remains the current conflict policy.

### Late arrival tracking
- Staff can mark students Late separately from Present or Absent; Admin historical corrections also support Late. Automatic cutoff continues to mark unmarked students Absent only.
- Home dashboard, student reports, class summaries, monthly calendar, teacher activity reports, Excel exports and Firestore validation include Late. Attendance percentage treats Late as attended (Present + Late) over all marked entries.

### Group-photo attendance
- Face scan now supports temporary group-photo analysis, draws numbered face boxes over the selected photo, and lets Admin/authorized Teacher manually assign detected faces to students.
- Staff must confirm that the students they may identify have active guardian consent. Only students with a recorded active consent can be selected; unknown/non-consented faces may be left unassigned. Staff must confirm before selected students are marked Present; duplicate student assignments are blocked and the database write is atomic/audited.
- The selected photo is decoded only for the in-memory review and is not saved or uploaded by this workflow. This is manual human identification, not automated face recognition.
- Portable encrypted backups now exclude Keystore-encrypted face templates because the encryption key is device-bound. Restore clears any templates from older backups and requires face re-enrollment on the destination device.
- Live camera face detection remains detection-only. No identity embedding model is selected or integrated; biometric recognition and automatic face-based attendance remain disabled.

### CCTV / IP cameras
- Camera setup now includes direct RTSP playback using Media3 when a camera exposes a compatible local RTSP stream. Optional username/password are entered for preview only and are not saved in camera preferences.
- ONVIF WS-Discovery can probe the current Wi-Fi/LAN and add discovered device-service endpoints.
- ONVIF WS-Security authentication, media-profile lookup and RTSP URI retrieval are implemented for discovered HTTPS ONVIF device endpoints. Cleartext HTTP camera control remains blocked by app network policy. Proprietary V380 Pro cloud/P2P login is not supported; a V380 model is usable only if it exposes a compatible local RTSP stream.
- TCP port reachability is not proof of successful video playback. No physical camera has been tested.

### Still-open release blockers
1. Select and license a real on-device face embedding model, then implement enrollment, threshold calibration, false-match/liveness evaluation and explicit teacher confirmation before any identity-based attendance.
2. Verify ONVIF HTTPS authentication, media-profile lookup and RTSP URI retrieval against the actual school camera/NVR models; verify direct RTSP playback, including whether the exact V380 Pro model/firmware exposes a local RTSP endpoint.
3. Complete teacher profile synchronization and versioned cloud conflict review; historical attendance/report downloads are now implemented for assigned teachers.
4. Resolve remaining cloud security and deployment tasks: deploy trusted rules/indexes, run emulator tests and verify cross-school/class denial using synthetic accounts.
5. Build and test the latest source, database migrations, group-photo review, RTSP playback, ONVIF discovery, backup/restore, cutoff scheduling and permissions on actual school devices.
6. Produce and verify the final release APK only after the above work and final testing.

No final acceptance testing or physical-device camera test is claimed by this update. Keep real student data and production biometric processing off until the release blockers are resolved.


## Attendance cutoff notifications — 2026-12-10

- The periodic cutoff worker now shows a device-local Android notification when it automatically marks one or more unmarked students Absent.
- Opening the attendance screen after cutoff also shows the same notification if that foreground check marks students.
- Notifications use the existing school reminders channel and Android 13+ notification permission. The app requests that permission once; if it is denied, attendance continues normally and the notification is skipped.
- This is a staff-device operational alert only. It does not send SMS, WhatsApp messages, or parent notifications.
- WorkManager remains inexact; Android may delay the cutoff worker. Source change only; notification permission and delivery still require final device verification.

- The cutoff database operation now selects and inserts missing attendance rows inside one SQLite write transaction, so the foreground attendance screen and WorkManager cannot both count the same rows as newly marked. Outbox and audit entries are created only for rows actually inserted.


## Attendance conflict review — 2026-12-10 (source changes; verification pending)

- Local database schema is now version 17 and includes a durable attendance-conflict review table plus a publication marker that prevents repeatedly uploading the same pending conflict with a pending-only uniqueness guard for each student/date.
- During a trusted class-scoped cloud attendance import, if an existing local attendance status differs from the incoming cloud status and there is no pending/failed local outbox write, the app records both versions as a pending conflict instead of silently replacing the local row.
- Admin can review all conflicts stored on that device. A Teacher with attendance permission can review only conflicts belonging to the teacher's own assigned class.
- **Keep local** preserves the local attendance and places it back in the upload outbox. **Accept cloud** updates local attendance and creates an audit entry.
- Resolution is protected against stale snapshots: if the local attendance changed after conflict detection, or a newer local upload is pending/failed, the app refuses the resolution and asks the user to refresh.
- Local conflict snapshots remain on the detecting device; their minimized two-version representation is now published to the central cloud queue by WorkManager. Authorized Admins and assigned-class teachers can review the shared record from another device.
- This is attendance conflict handling, not full teacher profile synchronization or general-purpose document versioning. Firestore rules, cloud behavior, database migration, and UI still require final build/emulator/device verification.
- If a newer manual attendance mark, group-photo confirmation, or Admin historical correction is made while a conflict is pending, the old conflict is marked SUPERSEDED and the newer local edit remains queued for upload; this prevents a stale review item from blocking later corrections.
- Both resolution choices are now written to the attendance audit history (including the decision-maker role and teacher ID where applicable), even when the chosen local status remains unchanged.


## Teacher profile cloud mirror — 2026-12-10 (source changes; verification pending)

- Admin cloud sync now mirrors linked teacher profiles to `schools/{schoolId}/teacherProfiles/{firebaseUid}`.
- The cloud profile is deliberately minimized to teacher display name, qualification, assigned class, Firebase UID, updater UID, server timestamp and schema version.
- CNIC, father name, login username, password/hash, teacher photo, local SQLite ID and permission flags are never uploaded by this feature.
- Admin sync compares the existing profile before writing, avoiding repeat writes when the profile has not changed. Only locally linked Firebase teacher accounts are published.
- Firestore rules permit Admin-only profile creation/update/deletion and permit a teacher to read only the document whose ID and `teacherUid` match their signed-in Firebase UID. Teacher listing and teacher writes are denied.
- The Teacher Account screen now displays the cloud-synced name, qualification and class after validating the Firebase teacher role, school claim, local UID link and assigned-class claim.
- This is a one-way Admin-to-cloud profile mirror plus teacher self-read. It does not let teachers edit their school profile. When an account is unlinked/deleted, the trusted Firebase administrator must revoke its teacher claims; do not rely on a stale profile document as account revocation.
- The rules have not yet been deployed or emulator-tested. Build, claim-based access, cross-school denial, profile refresh and unlink/revocation behavior remain part of final verification.


## Centralized attendance conflict queue — 2026-12-10 (source changes; verification pending)

- Locally detected attendance disagreements are now published by the authenticated sync worker to `schools/{schoolId}/attendanceConflicts/{conflictId}`.
- Conflict document IDs are deterministic from registration number, day and the two canonical attendance versions. The two versions are sorted before hashing, so devices observing the same disagreement in opposite directions converge on one queue item.
- The shared document contains only registration number, student display name, class, day, both status/timestamp versions, the cloud updater UID, detection metadata and resolution metadata. It does not include B-Form, parent phone, father name, photos or biometric information.
- Admin can list pending conflicts for the school. A teacher can list/create/resolve only conflicts whose class is in the teacher's trusted Firebase `classIds` claim. Firestore rules deny unassigned-class access and prevent deleting queue history.
- The conflict review page now displays local conflicts plus shared cloud conflicts from other devices. A decision on a shared item is applied to the local attendance row, recorded in the local audit, queued for cloud attendance upload, and then marked resolved in the central queue.
- Local conflict review also attempts to mark its matching shared queue item resolved. If network resolution fails after the local decision, the central item remains pending and can still be reviewed from an authorized device.
- Applying a shared decision refuses to overwrite a local attendance edit that is neither of the two reviewed versions, and rejects ambiguous duplicate active registration/class matches.
- When a newer manual mark, group-photo confirmation or historical correction supersedes a locally pending conflict, the sync worker also marks its shared cloud item SUPERSEDED so it no longer appears as an actionable stale conflict.
- Local schema version 17 tracks whether pending/superseded conflict state has reached Firestore; publication is batched in groups of 100 so older queue items are not starved.
- Added Firestore composite indexes for Admin and class-scoped teacher conflict queries.
- This is source-implemented only. Deploy updated `firestore.rules` and `firestore.indexes.json`, then run emulator/device tests for reverse-direction deduplication, cross-device visibility, assigned-class denial, concurrent resolution, offline retry, local audit/outbox behavior and stale-edit protection. The queue is not operational until the deployed Firebase project receives these rules and indexes.

---

## Authoritative consolidated status — 2026-12-10

This section supersedes earlier status bullets in this file wherever they conflict. It reflects the source tree and the latest completed GitHub Actions run, not production acceptance.

### Build and automated checks
- GitHub Actions run **48475542476** for commit `2b605a1b56cc41587f048746e69f89df24d7750a` completed successfully. The Android `testDebugUnitTest` and `assembleDebug` steps passed and the debug APK artifact was uploaded.
- The build uses a temporary placeholder Firebase configuration. It proves Android compilation and packaging only; it does not verify the school's Firebase project or physical devices.
- A separate Firestore Emulator security-rules test job has now been added to CI. Its first run is pending and must pass before considering the rules regression suite verified.

### Implemented in source
- Offline-first attendance stored in SQLite, Admin and Teacher roles, attendance permissions, Present/Late/Absent, date/class reports, audit history and Excel-compatible exports.
- Default automatic absence cutoff is **9:00 AM**; Admin can change it in attendance timing settings. Foreground and WorkManager checks use a transaction to avoid duplicate marking. The notification is local to the staff device; WorkManager is not an exact-time alarm.
- Student and teacher management, local teacher password hashing with PBKDF2, first-login password change, teacher account controls and Admin-controlled permissions.
- Encrypted password-protected backup/restore with rollback foundation. Cross-device restore and photo URI continuity still require device tests. Device-bound face templates are excluded from portable backups and require re-enrollment.
- CSV and XLSX utilities/exports, student attendance calendar and reports. The full XLSX import preview/validation/duplicate-confirmation flow still requires end-to-end verification and may need further implementation.
- Face consent, encrypted local template storage and human-reviewed group-photo attendance. ML Kit face detection is not identity recognition. No licensed, validated student identity model is integrated; automatic face matching remains disabled.
- RTSP playback for compatible local streams, ONVIF LAN discovery and HTTPS ONVIF profile/stream retrieval. HTTP-only ONVIF and proprietary V380 P2P are not supported. No physical school camera has been verified.
- Firebase Authentication integration, trusted custom-claim checks, local attendance outbox/WorkManager uploads, class-scoped teacher roster/current-day listeners, teacher historical attendance reads, Admin opt-in student directory mirror, minimized teacher profile mirror and shared attendance-conflict review queue.
- Local conflict snapshots are published to a deterministic shared Firestore queue. Admins can review school-wide; teachers are restricted to their claimed classes. Shared resolution is first-writer-wins and local application checks for newer edits. Newer attendance edits supersede stale conflicts.
- Firestore rules and composite indexes are in the repository root and are intentionally restrictive. Root `firebase.json` is authoritative and points to root `firestore.rules`, `firestore.indexes.json` and `storage.rules`. The nested `AlJaffarSchoolAttendance/firestore.rules` file is an old deny-all placeholder and is **not** the configured deployment target.

### Remaining work and release gates
1. Run the newly added Firestore Emulator test job; fix any rules syntax or authorization failures before moving on.
2. Deploy the root Firestore rules, indexes and Storage rules to the intended Firebase project from a trusted admin workstation. Verify real Admin/Teacher accounts, server-issued claims, class scoping and cross-school denial. No service-account key belongs in this repository or app.
3. Run synthetic-data end-to-end tests on at least two Android devices: offline outbox/retry, roster sync, historical reports, conflict publication, first-writer-wins resolution and superseding edits.
4. Verify database schema migrations from supported earlier versions and fresh install; test attendance, teacher permissions, cutoff, notification permission, exports/imports, backup/restore and interrupted-restore rollback.
5. Complete or explicitly defer a safe XLSX import flow with preview, column mapping, row-level validation, duplicate summary and confirmation. Reject malformed/oversized files safely.
6. Verify the exact V380 camera model/firmware, ONVIF/RTSP availability, credentials, stream stability and playback on the school Wi-Fi. Do not assume V380 Pro app compatibility means a public RTSP/ONVIF interface exists.
7. Keep face identity recognition disabled until a licensed model, preprocessing, child-age accuracy/false-match and liveness evaluation, consent, deletion/retention and teacher confirmation are validated.
8. SMS currently opens the device composer for staff review; automated gateway delivery and receipts are not implemented. No monthly fee/subscription billing feature is part of this project.
9. Produce a signed release APK only after acceptance checks. Signing credentials must be supplied and kept privately by the school; never commit them.

### Release decision
The latest debug build is successful, but the app is **not yet production-verified**. Keep real student data and biometric processing off until Firebase deployment, emulator authorization tests and device acceptance checks are complete. Manual attendance remains available as the fallback.

---

## Verification update — 2026-12-10 (latest completed CI)

GitHub Actions run **48478082446** completed successfully for the source state containing the cleaned root Firestore rules, XLSX import unit tests, and expanded CI pipeline.

### Verified in CI
- `testDebugUnitTest` — passed.
- `assembleDebug` — passed; debug APK artifact uploaded.
- `assembleRelease` — passed; unsigned release APK artifact uploaded.
- Firestore Emulator suite — **16 checks passed**, covering unauthenticated denial, cross-school isolation, Admin attendance, assigned/unassigned Teacher class access, student access, minimized teacher profile access, shared conflict queue creation/read/list/resolution, and immutable audit logs.
- Storage Emulator suite — **7 checks passed**, covering Admin photo upload/read, Teacher denial, cross-school denial, unauthenticated denial, face-data denial, MIME-type validation and the 5 MB file-size limit.
- Root `firestore.rules` had duplicated malformed trailing text removed. The canonical rules now compile in the emulator. The nested deny-all placeholder is explicitly documented as non-authoritative.
- Student XLSX review tests are included in the Android unit-test task.

Run details: https://github.com/samiu8949-coder/AlJaffarSchoolAttendance/actions/runs/48478082446

### Still outside CI / not production-verified
1. Deploy root Firestore rules, indexes and Storage rules to the school's real Firebase project; provision real trusted Admin/Teacher claims and verify real sign-in.
2. Perform synthetic-data, two-device cloud sync and conflict-resolution acceptance tests against the deployed Firebase project.
3. Test fresh install and database migrations, attendance flows, notification/cutoff behavior, XLSX/CSV import-export, and encrypted backup/restore on actual school Android devices.
4. Verify the school's exact V380 camera model/firmware and actual RTSP/HTTPS ONVIF playback on its Wi-Fi.
5. Face identity recognition remains disabled until a licensed model and child-age accuracy/false-match/liveness evaluation are completed.
6. Automated SMS delivery remains out of scope until a school-approved provider and secure server-side credentials exist.
7. The release APK produced by CI is **unsigned**. A signed production APK requires the school's private signing keystore and password; these must remain private and must not be committed.

The project now has a passing automated debug + unsigned release build and emulator security suite, but it is still a **release candidate, not production-accepted**. No monthly fee/subscription billing feature is included.


## Latest CI confirmation — 2026-12-10 05:25 UTC

- GitHub Actions run **48478819074** for commit `0a51c01d4f061dfede0bd0a839922b143e585422` completed successfully on `feature/complete-school-system-foundation`.
- Android `testDebugUnitTest`, `assembleDebug` and `assembleRelease` completed successfully. The release artifact is unsigned.
- Firestore + Storage emulator security job completed successfully.
- Debug APK artifact: `al-jaffar-debug-apk` (44,343,795 bytes).
- Unsigned release APK artifact: `al-jaffar-release-unsigned-apk` (36,350,531 bytes).
- This run confirms build and emulator CI only. It does not deploy Firebase rules/indexes, provision real custom claims, validate the school's Firebase project, or replace two-device/physical-device acceptance testing.

### Next actions requiring school-controlled access or hardware
1. Deploy root `firestore.rules`, `firestore.indexes.json` and `storage.rules` to Firebase project `aljaffarschoolattendance` from a trusted signed-in admin environment; provision test Admin/Teacher claims and run synthetic-data cloud acceptance tests.
2. Verify the exact V380 Pro camera model/firmware and local ONVIF/RTSP support on the school's Wi-Fi.
3. Complete Android device testing for migrations, attendance/cutoff notifications, XLSX import/export, group-photo consent flow, cloud sync/conflicts and encrypted backup/restore.
4. Keep automated face identity recognition disabled until a licensed model and child-age false-match/liveness validation are completed.
5. Sign the release APK only with the school's private keystore, then install and verify it on target devices.

The app remains a release candidate, not production-accepted. Manual attendance remains the fallback; do not use real student/biometric data until the above gates pass.


---

## Consolidated coding completion pass — 2026-12-10

This update supersedes earlier source-status statements above where they conflict. It records code changes only; final project testing is to be performed after the implementation pass is complete.

### Additional source fixes completed
- Fresh database creation now includes the teacher `photo_uri` column, matching the existing migration and teacher photo read/write paths. This prevents teacher-photo operations from failing on a clean install.
- XLSX import now maps the six required fields by their header names rather than assuming a fixed column order. It accepts common header aliases, rejects missing/duplicate required headers, caps worksheet columns, validates ZIP expansion and row counts, and rejects broken shared-string references.
- XLSX row review now validates field lengths and registration-number characters, normalizes existing keys consistently, and only reserves registration/B-Form values after a row is accepted. An invalid row therefore cannot incorrectly block a later valid row.
- Added unit coverage for invalid-row duplicate reservation, case/whitespace normalization and unsafe field lengths.
- Admin Cloud Sync now has a **Retry Failed Uploads** action. It resets permanently failed outbox rows to pending with a clean retry counter and queues the worker, instead of leaving failed attendance records stuck forever.
- Backup creation now checks the SQLite WAL checkpoint result and closes the helper while taking the database snapshot, then reopens it.
- Backup restore now keeps a separate copy of the existing photo directory and restores it along with the previous database if the final restore operation fails.
- Removed the HTTP-MJPEG protocol selector because the app does not currently implement MJPEG playback. The UI offers only the implemented RTSP and ONVIF workflows; actual device compatibility remains model/firmware dependent.

### Current implemented/deferred boundaries
- Native XLSX student import/export and row-review are implemented in source. Final import/export data verification remains part of the post-implementation test pass.
- Cloud attendance, class-scoped teacher reads, historical reports, minimized teacher profile mirror and shared attendance-conflict review are implemented in source, but require the school's Firebase rules deployment, trusted accounts and multi-device acceptance before production.
- Failed cloud outbox records can now be retried by Admin.
- Backup/restore now includes stronger WAL snapshot and photo rollback handling; it still requires a real second-device and interrupted-restore test.
- CCTV supports compatible direct RTSP and HTTPS ONVIF profile/stream retrieval. HTTP-MJPEG and proprietary V380 P2P/cloud login are not claimed.
- Face identity recognition remains disabled. The app provides consent management, face detection/photo quality screening and manual group-photo identification; no licensed, validated identity model or child-age false-match/liveness evaluation is present.
- Parent SMS remains a staff-reviewed device composer. Automated SMS gateway delivery needs a school-selected provider, sender approval and secure server-side credentials.

### Tasks that cannot be completed from repository access alone
1. Deploy rules/indexes/Storage rules to Firebase project `aljaffarschoolattendance` using an authorized Firebase administrator session.
2. Create/provision real Admin and Teacher Firebase Auth accounts and trusted custom claims using the school's identity policy.
3. Run two-device cloud sync and offline conflict acceptance with real devices and synthetic school records.
4. Verify exact V380 camera model, firmware, network and RTSP/ONVIF support on the school's Wi-Fi.
5. Select/license a face embedding model and complete child-age false-match/liveness validation before enabling identity matching.
6. Configure a school-approved SMS provider and server-side delivery backend.
7. Sign the production APK with the school's private release keystore.

These are external access, hardware, licensing or credential gates, not missing repository coding. No secrets, student records, face data or signing keys should be added to GitHub or chat.


## Teacher queue recovery and backup hardening — 2026-12-10

- Teacher navigation now includes Cloud Sync when the local Teacher has attendance permission.
- The teacher Cloud Sync page verifies the trusted Firebase teacher role, claimed class, local Firebase UID link and local attendance permission before enabling cloud actions.
- Teacher queue counts and manual failed-upload retries are filtered to the teacher's assigned class. Admin retains school-wide queue visibility and retry.
- The cloud worker verifies the linked local Teacher and attendance permission before processing teacher uploads. Its outbox query is class-scoped, so other-class pending records are neither uploaded nor incorrectly marked failed by a Teacher session.
- Backup archive creation and restore now share 100 MB expanded-content and 5,000-entry bounds. Archive creation also rejects photo paths resolving outside the private photo directory; restore limits the manifest to 64 bytes.
- Restore creates its database/photo rollback snapshots only after a successful WAL checkpoint and database close. If rollback itself fails, the backup copies are retained for recovery rather than deleted.
- These changes are source implementation updates. They still require the final automated build/unit/security run and physical device acceptance after the coding pass.


## Trusted Admin login and claims validation — 2026-12-10
- Admin sign-in now refreshes the Firebase ID token and requires server-issued `role=admin`, a valid `schoolId` and `cloudSyncEnabled=true` before opening Admin screens. Email/password authentication alone is not treated as proof of school Admin authority.
- Teacher cloud sync requires the same trusted school scope plus the local Firebase UID link and local attendance permission. Teacher outbox processing is restricted to claimed classes.
- The custom-claims provisioning script now enforces the Firestore class query ceiling (maximum 30 classes), 80 characters per class and 500 total class-name characters to avoid unusable/oversized claims.


## Android platform backup privacy — 2026-12-10
- Disabled Android Auto Backup and device-transfer extraction for the app's private files, SQLite database and SharedPreferences. School data must use the app's password-protected encrypted backup/restore workflow rather than an uncontrolled platform backup.


## CSV import review and Android backup isolation — 2026-12-10
- CSV student import now uses a bounded streaming parser that supports quoted commas, escaped quotes, multiline fields and UTF-8 BOM; it validates required headers and maps fields by header name.
- CSV and XLSX imports now share the same duplicate/field review dialog and require explicit Admin confirmation before valid rows are inserted.
- Added CSV unit tests for reordered headers, quoted commas, escaped quotes, multiline cells, missing required headers and malformed quoted fields.
- Android platform cloud backup and device-transfer extraction are disabled for private school data. The app's password-protected encrypted backup is the supported backup path.


## Firebase staff access revocation utility — 2026-12-10
- Added a trusted-environment Firebase Admin SDK script to remove Al Jaffar school role/school/class/cloud-sync claims from a staff UID.
- The optional `--disable-auth-user` flag also disables the Firebase Authentication account. The script preserves unrelated custom claims and never runs from the Android client.


## Student import duplicate diagnostics — 2026-12-10

- Corrected the XLSX/CSV shared row-review logic so duplicate keys already present in the school's database are reported separately from duplicate keys repeated within the imported file.
- File-level registration/B-Form keys are reserved only after a row passes all validation, so an invalid row cannot block a later valid row.
- This resolves two unit-test failures in the latest CI run; the updated commit is awaiting its automated build/test result.


## Teacher linking and ONVIF safety fixes — 2026-12-10

- Fixed Admin teacher save feedback so a successful Firebase UID link is recognized as success instead of being converted by a null-coalescing fallback into a false failure message. The UID link itself was already written; the UI now reports its actual result and only clears the form on success.
- Removed a redundant nullable check after trusted teacher validation and made ONVIF discovery safely skip UDP replies whose source host address is unavailable.
- These are source fixes; the current automated CI run will verify compilation and unit/security tests after the coding pass.


## Student directory cloud privacy enforcement — 2026-12-10

- Firestore rules now require the separate trusted `studentCloudSyncEnabled: true` claim for Admin student-directory creates/updates. An ordinary Admin cloud-sync claim alone no longer authorizes student directory uploads.
- Admin deletion remains allowed so a previously mirrored directory can be purged after opt-in revocation.
- Emulator security tests now explicitly cover denied writes without opt-in, allowed writes with opt-in, and denied updates without opt-in.
