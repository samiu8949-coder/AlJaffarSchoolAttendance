# School Operations, Privacy and Reliability Plan

This plan is part of the AL JAFFAR PUBLIC SCHOOL release scope. It does not claim that the listed capabilities are already implemented.

## 1. Offline-first attendance
- Local attendance remains available without internet.
- Cloud sync must resume after connectivity returns; it must not overwrite newer records silently.
- Each record needs a stable ID, school ID, device/actor metadata, and server/local timestamps.
- Conflicts must be surfaced for review with a documented policy; never silently discard attendance.
- Until Firebase identity linking, server-issued custom claims, rules emulator tests and bidirectional sync are complete, local SQLite remains the active source of truth.

## 2. Duplicate-safe attendance
- Enforce one attendance record per student per school day.
- A face match is only a suggested identity; teacher confirmation is required before marking Present.
- Repeated camera frames for the same student/day must not create extra attendance events.
- Manual correction must preserve the previous value and record who changed it and when.

## 3. Audit trail
Record security-relevant events: login/logout, student/teacher create or update, permission changes, attendance mark/correction, backup/restore, consent grant/withdrawal and biometric-template deletion.
- Store actor, role, action, entity ID, timestamp and a minimal before/after summary.
- Never log passwords, access tokens, raw face images or biometric embeddings.
- Restrict audit viewing to Admin; prevent ordinary users from editing or deleting audit entries.
- Cloud audit events require trusted server-side authorization before production deployment.

## 4. Encrypted backup and restore
- Admin-triggered backup should use Android's Storage Access Framework so the user chooses the destination.
- Encrypt backup contents with an Android Keystore-protected key; include schema version and integrity verification.
- Restore must validate the archive before replacing any database, show a confirmation and create a safety backup first.
- Never include raw face photos/templates by default. Biometric backup requires a separate reviewed consent and key-management design.
- Test backup/restore on a separate test device before using production records.

## 5. Parent communication
- Keep the current SMS composer user-reviewed.
- Automated SMS and delivery receipts require a Pakistan-supported provider, approved sender ID, secure server-side credentials and budget approval.
- Do not store provider secrets in the Android app or Git repository.

## 6. Face recognition safeguards
- Parent/guardian consent must be recorded and withdrawable.
- Use a licensed on-device embedding model; ML Kit face detection alone is not identity recognition.
- Store templates encrypted locally by default, not in public/cloud storage.
- Unknown and ambiguous faces never auto-enroll or auto-mark attendance.
- Provide deletion, retention limits, manual attendance fallback and accuracy testing under real classroom lighting and age ranges.

## 7. Release gates
Do not call the system production-ready until:
- Android build succeeds using the real local Firebase configuration (without committing it).
- Database migration, duplicate attendance and backup/restore tests pass.
- Firebase rules are emulator-tested and trusted custom claims/teacher identity linking are implemented.
- Offline sync and conflict scenarios pass on multiple devices.
- Face enrollment/matching is validated with consented test data and teacher confirmation.
- Supported SMS/camera models are tested; unsupported devices are clearly documented.
- A final APK is installed and tested on the school's actual Android devices.

## 8. Current limitations to preserve honestly
- Current student import/export is CSV, not native XLSX.
- Current SMS flow opens the phone's composer; it does not send automatically or provide delivery reports.
- Face camera currently detects faces; student identity matching and face-based attendance are not yet active.
- Firebase repository methods are not a complete two-way sync implementation.
- V380/Hikvision compatibility depends on exact model, firmware, protocols and network access.
