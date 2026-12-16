> **Superseding status update — 16 December 2026**
>
> This update supersedes older CI/build statements and the older Main-Campus-only cloud-sync limitation below. Student Leave Management is now implemented in source: branch-local leave requests, Admin approve/reject, Teacher submission for assigned students, and approved leave exclusion from automatic absent marking. Latest source commit `21656e07bf70d27ca3117c13e75739ddf9087b4b`; GitHub Actions run [#891](https://github.com/samiu8949-coder/AlJaffarSchoolAttendance/actions/runs/49822718280) is in progress and must pass before this change is build-verified.
>
> **Current source implementation:** monthly PDF/XLSX reports; branch-isolated local databases and branch-aware cloud-sync paths/claims; configurable 9:00 AM default auto-absence; backup/restore safeguards; offline YuNet + SFace group-photo suggestions with encrypted per-device template distribution, School Admin biometric-policy authorization and teacher confirmation; Admin/Teacher roster and attendance sync paths. These are source/build-level claims, not proof of live Firebase or physical-device behavior.
>
> **Multi-branch clarification:** branch-specific sync code, branch tenant resolution, branch-specific Admin/Teacher access checks and branch rules/tests are now present in source. Live secondary-branch operation still requires correctly provisioned trusted `schoolIds` claims, deployed production rules/indexes, and real multi-device validation. Do not describe secondary-branch production sync as verified.
>
> **Still not verified / release gates:** live Firebase custom-claim provisioning and production rules deployment; real Admin/Teacher account sign-in and cloud sync; installation/runtime behavior on the Vivo V21e and other target phones; PDF/XLSX output against real sample records; multi-device branch isolation; face model performance, child-age false-match rates and spoof/liveness safeguards; school release signing. The earlier ADC 403 (`SERVICE_DISABLED` / quota-project error for `identitytoolkit.googleapis.com`) must be resolved by a Firebase/Google Cloud project administrator before trusted claims can be issued.
>
> **APK:** latest CI debug APK is a development/test build, not a production-signed release. Stable CI debug signing is optional and was not configured for this run; installing over an APK signed with a different key may require uninstalling the older app, which can erase local data. Back up school records first.
>
> **Scope update:** Student Leave Management core workflow is now coded; CI and regression verification remain pending.
>
> ---
>
# AL JAFFAR PUBLIC SCHOOL — Attendance App

## Release status

**Status: Release candidate under development; not yet approved for live school records.**

Latest verified CI run recorded in this document: GitHub Actions run **48747674806** (run 535), commit `d610a580df498c0c4ac3bf533c710fa82db314d2`. Later cloud-sync changes are awaiting their own CI result; do not treat this older successful build as verification of the latest source.
- Android debug build completed successfully and both debug and unsigned release APK artifacts were uploaded.
- The run verifies compilation after correcting an extra top-level closing brace in `MainActivity.kt`.
- Earlier security-emulator checks passed in run **48745670251**: Firestore rules tests passed. The current build still uses placeholder Firebase configuration and does not validate the real school's Firebase project, real accounts, production deployment, signed APK, or physical devices.
- Recent dashboard/navigation and compact attendance-row redesign is included in the branch.

## Implemented in source

### Attendance and school records
- Offline-first local SQLite records for students, teachers and daily attendance. SQLite database schema version 18 adds non-destructive indexes for active student name/class rosters, attendance date/status summaries, audit date history, sync outbox queues and cloud-conflict review queues. The same index setup runs on fresh databases and upgrades; existing student/attendance rows are not rewritten.
- An Admin-only Admin Action Audit screen now displays up to the latest 500 recorded actions, with search across action, record type/ID and detail plus manual refresh. SQLite database schema version 19 adds a local Admin action audit trail for teacher deletion, teacher password reset and student archival. Teacher password reset now requires a separate confirmation dialog explaining that the old password stops working and a one-time temporary password is issued; existing teacher deletion and student archive confirmations remain. - Admin and Teacher roles, teacher permission controls, and local teacher password hashing with PBKDF2-HMAC-SHA256; legacy plaintext passwords are upgraded after successful login. Local teacher login now applies a per-username five-failure throttle with a five-minute lockout, persisted across app restarts; successful login clears the counter. Logout clears in-memory role, teacher identity, password-change gate, navigation history and loading state. New teacher-chosen passwords must be at least 10 characters and include uppercase, lowercase, a number and a special character; existing credentials remain usable until changed.
- Teacher account screen, password change, first-login password change flow and Admin-controlled account/permission management. Authenticated Admin and Teacher sessions expire after the app remains in the background for a configurable 5, 10, 15 or 30 minutes (default 5 minutes); Admin controls the duration in Settings > Session Security; returning requires a fresh login and clears local session state plus Firebase auth. Background time is persisted so process recreation does not bypass the timeout. Admin Settings > Session Activity now lists up to 500 locally recorded sign-ins, user-initiated logouts and background session expirations, with search and manual refresh; the history is device/branch-local and does not represent a centralized cloud security log. Admin Settings > Login Security now displays locally recorded failed Admin/Teacher sign-ins, repeated-attempt suspicious alerts (after 3 consecutive failures) and Teacher lockouts (after 5 failures); it supports search and refresh and reads the latest 500 session activity records. Admin repeated failures are flagged at the third consecutive failed authentication; successful Admin login clears that counter. Teacher create/update validates a 13-digit CNIC (hyphens/spaces accepted), name and field lengths; it rejects CNIC collisions against existing CNIC or login username values and safely handles database uniqueness conflicts.
- Present, Late and Absent statuses; date/class-filtered history, student reports, monthly calendar, attendance percentages and low-attendance indicator.
- Configurable automatic absence cutoff, default **9:00 AM**. Foreground and WorkManager paths use transactional marking to avoid duplicate absence entries. WorkManager timing is inexact and Android may delay execution.
- School notification settings now show whether Android app notifications, the runtime permission and the reminder channel currently allow notifications; users can refresh that status. Reminder enable/disable actions report scheduling errors and warn when notifications are blocked. The daily reminder remains an inexact 24-hour WorkManager task, not an exact alarm.
- Attendance audit history now resolves and displays the linked teacher's name from the stored teacher ID; teacher-wise activity summaries and manual attendance correction are available. The audit search can match student, actor role, or teacher name.
- Parent SMS communication center stores a separate draft per parent, supports search/history, opens each message in the phone's SMS composer, and allows staff to manually mark a draft as sent after confirmation. The app labels this as staff-confirmed only; it does not claim carrier delivery.

### Import, export and backup
- Admin Settings > Storage Health provides read-only, branch-specific estimates for SQLite database plus WAL/SHM files and school photo storage, alongside shared device free/total data-partition storage. It warns below 500 MB free device storage, above 200 MB database files, or above 500 MB photo storage. These are advisory thresholds and do not verify backup integrity or cloud storage.
- Successful encrypted backup exports and restores are now recorded in the existing local Admin Session Activity audit stream with branch context; passwords and backup contents are never logged.
- Admin Settings > Storage Health provides read-only, branch-specific estimates for SQLite database plus WAL/SHM files and school photo storage, alongside shared device free/total data-partition storage. It warns below 500 MB free device storage, above 200 MB database files, or above 500 MB photo storage. These are advisory thresholds and do not verify backup integrity or cloud storage.
- Admin Settings > Backup Status tracks the last successful encrypted backup export separately for each local branch and provides configurable 7/14/30-day in-app reminders. The date updates only after a successful export; restore does not count as a new backup. This is on-device status/reminder only, not automatic background backup or SMS/email notification.
- Student CSV import/export and native XLSX workbook read/write utilities. Student create/update now validate required name and class, enforce sensible field-length limits, and require at least one registration or B-Form identifier. Bulk import applies the same validation, normalizes identifier comparisons, and skips a row if either supplied identifier already exists locally or was already seen in the same import batch. Student CSV exports now prefix spreadsheet-formula-leading text with an apostrophe to reduce CSV formula-injection risk; student and class-summary XLSX exports remove XML 1.0-illegal control code points while preserving valid Unicode supplementary characters.
- XLSX import review supports header mapping, row-level validation, school-existing and file-internal duplicate checks, and Admin confirmation of valid rows.
- Student and class attendance XLSX report exports.
- Monthly student attendance report export to both Excel (.xlsx) and printable multi-page PDF, with current-month/previous-month shortcuts, class and student filters, totals, attendance-rate calculation, and branch name in the report header.
- Password-protected encrypted backup archive uses PBKDF2-HMAC-SHA256 and AES-256-GCM; includes database and private student/teacher photos, excludes device-bound face templates, validates archive paths and size limits, and stages rollback copies.
- Restore photo URI rebasing is implemented for app-private photo files. SQLite `PRAGMA integrity_check` now validates the source database before archive creation and validates the sanitized staged database before restore can replace live records. A recent source fix preserves recovery copies if automatic rollback itself fails; integrity validation and interrupted-restore behavior still require the postponed regression/device testing.

- Admin Settings > Database Integrity runs a read-only SQLite `PRAGMA quick_check` for the selected local branch on an IO thread, displays the returned status/details and check time, and supports manual re-check. It does not repair data or verify photos, encrypted backup archives, or cloud consistency; this source change still requires the postponed regression/device testing.

- Successful Admin student CSV and XLSX exports now add local Session Activity audit entries with export format, active branch and exported row count. The audit stores no student names, identifiers, phone numbers or file contents; records remain local to the selected branch/device.

- Successful Admin student CSV/XLSX imports now create a local Session Activity entry with branch, imported count, valid-row count and invalid/skipped count. No student names, identifiers, contacts or imported file contents are written to the audit record.

- Admin Settings > Session Activity now exports the latest 500 local session/security events to CSV, with timestamp, event, role, username and detail columns. CSV cells are quoted and formula-leading values are neutralized; successful exports are themselves recorded in Session Activity. The export contains sensitive account activity and should be stored securely.

- Admin Settings > Admin Action Audit now exports the latest 500 sensitive Admin action records to CSV with timestamp, action, target type/ID and detail. CSV values are quoted and formula-leading values neutralized; successful exports are recorded in the Session Activity stream. The export may contain sensitive record references and must be stored securely.

### On-device roster sync and face recognition update
- The existing 15-minute WorkManager cloud worker now downloads the Main Campus student directory onto authorized devices. Admin receives the full directory only when the trusted `studentCloudSyncEnabled` claim is enabled; teachers receive only their trusted assigned classes. Local SQLite merges by registration number and never copies another phone's database file.
- Teacher cloud login devices download only the signed-in teacher's minimized cloud profile (name, qualification and assigned class). CNIC, father name, username, password, permissions and photo are never overwritten by the cloud profile.
- Each device stores its own last successful roster-download timestamp and row count in private app preferences; Cloud Sync shows the last download time. Automatic sync is network-constrained and Android WorkManager timing is inexact; the 15-minute interval is a minimum scheduling interval, not a guaranteed exact update time.
- The Admin's local teacher/student records remain the source for the existing Main Campus cloud mirrors. New teacher installs can now bootstrap a minimal local teacher record from their own trusted cloud profile when the server grants `attendanceEnabled=true` and the profile class matches trusted `classIds`; only name, qualification and class are copied. The generated local login is not exposed, local password is random, and only attendance permission is granted by default. CNIC, father name, photo, local password and other elevated permissions are never downloaded. A full Admin teacher-directory restore and first-install Admin recovery remain separate work.
- Combined group-photo recognition now runs YuNet + SFace locally on the phone using active students with an encrypted local template when the School Admin biometric policy is enabled. Strong matches prefill suggestions; unknown/ambiguous faces stay unassigned. A separate review checkbox is required after the teacher reviews every suggested face/name; attendance is saved only after the explicit confirmation button. Temporary probe and template vectors are cleared from memory after comparison.
- Face-template transfer now uses a separate hybrid-encrypted envelope for each trusted teacher phone: the Admin decrypts only its own local template, encrypts the embedding with a fresh AES-256-GCM key, and wraps that key to the teacher phone's non-exportable Android Keystore RSA public key. The teacher stores the received embedding again under its own device-bound AES key. No private key is copied between phones.
- Teacher phones register a device public key using trusted Firebase identity and assigned-class claims. Admin distributes student templates only to devices whose trusted class list includes the student. Envelopes are limited to recently active devices and sent in bounded batches.
- Legacy per-student guardian-consent records are not consulted for biometric authorization or template distribution. The School Admin's central biometric policy is the authorization gate; old consent metadata APIs/rules remain for backward compatibility and should not be used as an access-control dependency.
- Admin's local recognition switch is mirrored as a central Firestore policy. Teacher phones apply it during background sync; disabling the central policy purges their local encrypted template cache and AES key. Admin's Delete All Biometric Templates action also disables the central policy and queues a cloud purge; deleting one local template alone does not withdraw consent or revoke already distributed copies. Revoking the teacher biometric claim also purges the local RSA device key and template-version cache. Teacher face matching and confirmation fail closed unless the trusted Admin biometric policy sync succeeded within the previous 30 minutes.
- Firebase `biometricSyncEnabled` is a server-managed custom claim required only when a teacher phone should receive face templates and perform face matching. Teacher roster sync requires `studentCloudSyncEnabled=true`; first-install teacher profile bootstrap additionally requires `attendanceEnabled=true` and matching trusted `classIds`. Local app settings cannot grant these permissions.
- Hybrid crypto, cloud rules and synchronization are source-implemented but not build/device/security verified. Teacher biometric Firestore reads are now restricted to accounts with both student-directory and biometric opt-ins, and template queries are limited to trusted assigned classes. RSA-OAEP provider compatibility, child false-match rates, spoof/liveness, key rotation, revoked-device cleanup and real-world multi-phone behavior remain release gates.
- No raw face photos are uploaded or placed in Gallery by the enrollment/matching flow. Enrollment reads one selected photo temporarily and stores only its encrypted embedding in the phone's private database.

### Multi-branch operation
- Admin can register branches and select the active branch before login.
- Each branch uses a separate SQLite database and a separate private photo directory; students, teachers, attendance, calendar, corrections, academic sessions, message drafts, and reports are isolated by branch.
- Backup/restore and interrupted-restore recovery use the selected branch database and photo folder. Automatic absence cutoff processes every registered branch.
- **Cloud limitation:** branch-aware tenant resolution and branch-specific cloud paths/claims are implemented in source. Secondary-branch production operation remains unverified until trusted `schoolIds` claims are provisioned, production rules/indexes are deployed and multi-device isolation tests pass. Keep unauthorized branches fail-closed.

### Privacy, camera and cloud foundations
- School Admin biometric policy controls YuNet + SFace enrollment and combined-photo identity suggestions. The app does not require an individual guardian-consent row; the school remains responsible for applicable notices, permissions and lawful use. Only encrypted 128-value templates are stored in each phone's private app database/Android Keystore; source photos are processed temporarily and not copied to Gallery. Group-photo matches are suggestions only; the teacher must review names and confirm before attendance is written. Recognition preference is stored per device, not centrally.
- RTSP playback foundation and LAN ONVIF discovery/media-profile retrieval for compatible devices. ONVIF control currently requires HTTPS endpoints. Proprietary V380 P2P is not implemented; no exact school camera/NVR has been verified.
- Firebase Auth and trusted custom-claim checks, local attendance outbox, WorkManager upload/retry, class-scoped teacher roster/current-day and historical attendance reads, minimized teacher profile mirror (stale profiles are removed after teacher unlink/deletion), shared attendance conflict queue/review and Admin opt-in student-directory mirror. Local student/teacher edits, attendance marks, automatic cutoff marking and historical corrections enqueue cloud reconciliation; concurrent sync requests are chained rather than silently discarded.
- Admin-only, read-only live Main Campus cloud snapshot monitoring shows mirrored student totals and today's Present/Absent/Late attendance counts through Firestore listeners; listeners are removed when the screen is left or trusted Admin access is lost. This is monitoring only, not a merge into local records.
- Student directory cloud mirroring is separately gated by the trusted `studentCloudSyncEnabled` claim and defaults off. Sensitive student identifiers, parent contacts, photos and face templates are excluded from the minimized student mirror.
- Root `firebase.json` targets root `firestore.rules`, `firestore.indexes.json` and `storage.rules`. Admins can delete stored school photos for privacy cleanup; teachers cannot. Emulator tests cover school/class access restrictions, student mirror opt-in, teacher-profile cleanup permissions and photo storage rules. Production deployment has not occurred.

## Known limitations — do not describe these as completed

- Automated SMS gateway delivery and carrier delivery receipts are not implemented. The message history's `SENT_CONFIRMED` state is a manual staff confirmation, not a verified network delivery receipt.
- Offline face identity suggestions and per-device hybrid-encrypted template distribution are connected in source, but thresholds are provisional and not validated for children; liveness/spoof resistance, RSA-OAEP provider compatibility, build/runtime/device verification and real-world false-match assessment remain release gates. Admin recognition enable/disable is mirrored to teacher devices through a trusted Firestore policy; updates depend on inexact background sync.
- CCTV compatibility is not guaranteed; it depends on exact model, firmware, credentials, network and exposed RTSP/ONVIF services.
- Cloud source code and emulator tests do not prove live Firebase deployment or multi-device production sync. Admin Cloud Sync includes read-only live student/today-attendance snapshot counts; it does not reconcile or merge remote changes into the Admin local database. Teacher listeners remain limited to authorized assigned classes.
- Secondary branch cloud sync paths and authorization checks are present in source; live operation remains blocked until branch-specific trusted claims and production rules/indexes are provisioned and verified.
- CI build uses placeholder Firebase configuration and outputs an **unsigned** release APK. It is not a store-ready or production-signed release.
- Audit entries created before teacher attribution was active may have no teacher ID; the app does not guess or retroactively assign those historical actions.
- No school Android device acceptance test has been completed.

## Remaining release gates

1. Resume regression and device testing when the postponed testing phase is authorized; cover database migrations, attendance cutoff/idempotency, cloud retry/conflict handling and backup/restore safety. Latest source changes are awaiting CI; the last verified build is the run recorded above.
3. Test fresh install and supported database upgrades using synthetic data; verify Admin/Teacher permissions at every sensitive operation.
4. Test CSV/XLSX import preview, duplicate handling, malformed/oversized files and monthly PDF/Excel export accuracy on Android devices.
4a. Test branch creation, switching, data isolation, branch-specific backup/restore, interrupted restore recovery and cutoff on at least two Android devices. Secondary branch cloud sync must remain disabled until its claims/rules are implemented and tested.
5. Test encrypted backup/restore on a second device, including photos, SQLite WAL/SHM state, interrupted restore and rollback failure recovery.
6. Deploy Firestore rules, indexes and Storage rules to Firebase project `aljaffarschoolattendance`; provision real identities and custom claims only through a trusted Admin SDK environment. Never put service-account credentials in the app, repository or chat.
7. Test two-device offline attendance, retry, duplicate safety and conflict review against the real Firebase project. Keep cloud sync disabled until authorization and data-flow tests pass.
8. Test cutoff behavior, notification permission, WorkManager scheduling and manual attendance fallback on target Android versions.
9. Verify the exact school CCTV model/firmware before promising camera compatibility.
10. Keep face recognition in supervised, teacher-confirmed pilot use only. Do not rely on it for unattended or production attendance until child-age false-match rates, spoof/liveness risk, consent propagation, device sync and retention have been validated.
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


### Attendance Audit CSV Export
- Admin can export up to the latest 300 attendance-audit entries within the selected valid report date range as CSV.
- Export includes student name, attendance date, previous/new status, change timestamp, actor role and attributed teacher name.
- CSV values are quoted and formula-leading cells are neutralized; successful exports are recorded in Session Activity with branch, row count and date range.
- Export is Admin-only; this change adds no new teacher export access.
- Implementation committed; Android build/device testing remains postponed as requested.


### Teacher Permission Change Audit
- Every actual Admin change to a teacher permission is now recorded in both Admin Action Audit and Session Activity.
- Audit details capture teacher record ID, permission key, previous value, new value and branch; no teacher password or student data is recorded.
- No-op switches do not create duplicate audit events. Existing permission defaults and access rules are unchanged.
- Also corrected the Attendance Audit CSV export's local refresh dependency and audit detail interpolation.
- Android build/device verification remains postponed as requested; this feature is implemented but not yet runtime-tested.


### Login Security CSV Export
- Admin can export the currently filtered login-security events from the latest 500 local session records to CSV.
- Export columns include timestamp, security event, actor role, username and event detail; the search filter is respected.
- CSV fields are quoted and formula-leading values neutralized. Successful exports are recorded in Session Activity with branch and exported row count.
- Export remains Admin-only through the existing Login Security route guard.
- Android build/device testing remains postponed as requested; implementation is not yet runtime-verified.


### Teacher Access Overview
- Added an Admin-only, read-only overview of each local teacher account's effective Attendance, Students, Reports, SMS and Manage Teachers permissions.
- Displays assigned class and username, supports search by teacher/class/username, refresh, and CSV export of the filtered list.
- CSV cells are quoted and formula-leading values neutralized. Successful exports are logged in Session Activity with branch and teacher count.
- Permission changes remain in the existing Teachers screen; this overview does not modify access settings.
- Android build/device testing remains postponed as requested; implementation is not yet runtime-verified.


### Offline YuNet + SFace model pair — source implementation added
- Selected and implemented the two-part offline pipeline: YuNet `face_detection_yunet_2023mar.onnx` for face detection/five landmarks and SFace `face_recognition_sface_2021dec.onnx` for aligned 128-dimensional identity embeddings.
- Gradle downloads both exact files from pinned OpenCV Zoo revision `48b10fa505aeb51fbd127fc60a5c660040e823b7`, verifies SHA-256, and packages them into generated APK assets. APK build needs internet if the files are not cached; inference on the installed phone is offline.
- YuNet SHA-256 `8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4`; model-directory licence MIT. SFace SHA-256 `0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79`; model-directory licence Apache-2.0. Both notices are included in the app assets and repository.
- Added OpenCV Android `4.10.0` dependency and `OpenCvYuNetSFaceEmbeddingModel`, which verifies the packaged assets again, requires exactly one detected face, uses YuNet's five landmarks for SFace alignment, and returns a finite 128-value embedding.
- The adapter is connected to enrollment, encrypted local template storage, the cosine matcher, and combined group-photo identity suggestions. The app's biometric authorization is the School Admin policy; teacher devices require a fresh trusted central policy. Applicable school notices and permissions remain the school's responsibility.
- Admin stores the master templates in its own private encrypted database. Authorized teacher phones receive per-device hybrid-encrypted copies for their assigned classes and store them locally for offline inference. The Admin phone's storage is not accessed remotely by teacher phones.
- A separate review checkbox and explicit confirmation button are required before any suggested student is marked Present. Unknown/ambiguous faces remain unassigned. Temporary probe/template vectors are cleared after comparison.
- Individual guardian-consent records are not required by the app's biometric authorization gate. The School Admin policy controls enrollment and recognition. The enrollment source photo and combined group photo are processed temporarily and are not uploaded or saved as Gallery photos by this biometric flow; only encrypted numeric templates are stored in the app-private database. The school remains responsible for applicable notices, permissions and lawful use.
- Still outstanding: compile/APK packaging verification, device inference and performance checks, child-age false-match evaluation, calibrated thresholds, presentation-attack/liveness protection, RSA-OAEP provider compatibility, Firestore rules/claims deployment, and real multi-phone validation.
- No paid API or subscription is introduced. Build and tests remain postponed as requested; no build/tests were run for this update.


### Offline YuNet + SFace implementation (source added; verification pending)
- Added OpenCV Android dependency `org.opencv:opencv:4.10.0` and a Gradle model-asset task. It fetches both ONNX files from pinned OpenCV Zoo revision `48b10fa505aeb51fbd127fc60a5c660040e823b7`, verifies SHA-256, and packages them into generated APK assets. Model files are not committed as Git LFS binaries; the APK build fetches them if not cached. Runtime inference does not need internet.
- YuNet detector: `face_detection_yunet_2023mar.onnx`, SHA-256 `8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4`, MIT.
- SFace recognizer: `face_recognition_sface_2021dec.onnx`, SHA-256 `0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79`, Apache-2.0.
- Added `OpenCvYuNetSFaceEmbeddingModel` source adapter. It loads checksum-verified APK assets, detects a single face with YuNet, passes the five landmarks to SFace alignment, and returns a finite 128-dimensional embedding. Missing assets, initialization/inference errors, invalid input, or zero/multiple detected faces fail closed with no embedding.
- The source adapter is connected to enrollment, matching, encrypted per-device template distribution, combined-photo suggestions, and teacher-confirmed attendance. The Admin switch controls the central policy; teachers fail closed when trusted policy sync is stale.
- Runtime/build/device validation, child-age accuracy assessment, liveness safeguards, and live Firebase claims/rules deployment remain release gates; see the biometric device synchronization section above.
- Build and testing remain postponed as requested; no build or tests were run for this update.
