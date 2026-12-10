# School Operations, Privacy and Reliability Plan

This document distinguishes implemented source behavior from release work that still requires deployment, testing or a supported external device/model.

## 1. Offline-first attendance and cloud sync
- Attendance remains saved locally in SQLite and queued in a local outbox.
- Admin attendance uploads use school-scoped Firestore records keyed by student registration number plus school day.
- Firebase-authenticated teachers with trusted server claims receive class-scoped student and current-day attendance listeners.
- Teacher report screens can fetch assigned-class historical attendance for up to 366 days per request; roster rows are merged before attendance history.
- Admin student-directory mirroring is a separate opt-in claim and remains off by default.
- Current conflict policy: pending/failed local outbox changes are not overwritten by cloud imports; otherwise the latest successful cloud write is applied. A versioned review/merge workflow and teacher profile sync are still outstanding.
- Do not treat source-level cloud support as production-ready until Firebase rules/indexes are deployed and emulator/device authorization tests pass.

## 2. Attendance and audit trail
- One attendance entry is stored per local student and school day; cloud document IDs use the unique school registration number plus day.
- Supported statuses are Present, Late and Absent. Late counts as attended in attendance percentages; automatic cutoff only marks unmarked students Absent.
- Admin historical corrections and manual group-photo confirmation write audit entries.
- A manually reviewed group-photo selection is written atomically, queued for cloud sync and audited.
- Audit entries record the previous and new status, actor role, student and timestamp. Audit behavior still requires final migration and on-device verification.

## 3. Parent communication
- SMS actions open the phone's composer for staff review; the app does not send automatically or provide delivery receipts.
- Automated SMS requires a Pakistan-supported provider, approved sender ID, secure server-side credentials and budget approval.
- Never store provider secrets in the Android app or Git repository.

## 4. Encrypted backup and restore
- Admin-triggered backup uses Android's Storage Access Framework.
- The archive is encrypted with a password-derived PBKDF2-HMAC-SHA256 key and AES-256-GCM; the password must be at least 10 characters.
- The archive includes the school database and copied private student/teacher photos.
- Biometric face templates are removed from portable backups because their Android Keystore encryption key is device-bound. Restoring any backup clears old templates and requires re-enrollment on the destination device.
- Restore validates archive entries and database tables, stages files, retains a rollback copy and restores the previous database if installation fails.
- Final cross-device backup/restore testing is still required before production use.

## 5. Face privacy and recognition
- Guardian consent is recorded and can be withdrawn; withdrawal deletes the stored encrypted template.
- Live/group-photo face detection requires an explicit staff consent confirmation; only students with active recorded consent can be selected for manual photo attendance.
- Group-photo attendance is human-reviewed: numbered face boxes are shown, staff selects each student and confirms before marking Present. Unknown/non-consented faces can be left unassigned.
- The selected group photo is held temporarily in memory and is not saved or uploaded by this workflow.
- No real identity embedding model is selected or integrated. ML Kit face detection/tracking is not identity recognition. Automated identity matching and face-based automatic attendance remain disabled.
- A licensed, Android-compatible embedding model, documented preprocessing, child-age accuracy/false-match evaluation, spoof/liveness review and teacher confirmation are required before enabling identity matching.

## 6. CCTV and IP camera support
- Camera setup supports direct RTSP playback with Media3 when a compatible local RTSP stream is exposed; preview credentials are memory-only and are not persisted.
- ONVIF WS-Discovery searches the current LAN. HTTPS ONVIF device endpoints can use WS-Security to retrieve a media profile and RTSP stream URI; cleartext HTTP camera control is blocked.
- Proprietary V380 Pro cloud/P2P login is not implemented. A V380 device is usable only if its exact model/firmware exposes a compatible direct RTSP stream.
- No physical Hikvision, V380 or other camera/NVR has yet been verified. Actual model, firmware, network and stream-path testing remains a release gate.

## 7. Release gates
Do not call the system production-ready until:
- Android build succeeds using the real local Firebase configuration (without committing it).
- Database migrations, Late status, duplicate attendance and historical correction tests pass.
- Backup/restore tests pass on a separate test device and preserve rollback behavior.
- Firestore rules and composite indexes are deployed and emulator-tested; cross-school and unassigned-class reads/writes are denied.
- Offline upload, retry, duplicate safety and multi-device conflict scenarios pass.
- A licensed face embedding model is selected and validated with consented test data before identity matching is enabled.
- Supported SMS and exact school camera/NVR models are tested; unsupported protocols are documented.
- A final APK is installed and verified on the school's actual Android devices.

## 8. Current limitations
- Student CSV and XLSX import/export are implemented; report Excel export is implemented. Final data-accuracy verification remains pending.
- SMS opens the phone's composer and requires staff to send manually.
- Face identity matching and automatic face-based attendance are disabled; current group-photo workflow is manual and consent-gated.
- Cloud sync is partial, not full bidirectional synchronization: teacher profile sync and versioned conflict review remain incomplete.
- ONVIF media retrieval currently requires HTTPS device endpoints; many cameras expose HTTP-only control services.
- V380 P2P and exact camera-model compatibility remain unverified.
