# Firebase Cloud Sync — Deployment and Verification Runbook

This project intentionally fails closed. A successful Android build does not prove that Firebase authentication, authorization, Firestore rules, or live synchronization work.

## Current application contract

- Android application ID: `com.aljaffar.attendance`
- Firebase project ID: `aljaffarschoolattendance`
- Firestore paths: `schools/{schoolId}/attendance/{registrationNumber_YYYY-MM-DD}` and `schools/{schoolId}/teacherProfiles/{firebaseUid}`
- Required Firebase Authentication: Email/Password (or another explicitly configured provider).
- Required trusted ID-token custom claims:
  - `schoolId`: string, 3–64 characters, matching `[A-Za-z0-9_-]+`
  - `role`: `admin` or `teacher`
  - `cloudSyncEnabled`: boolean `true`
  - `classIds`: list of exact class-name strings for teachers
- Teacher `classIds` values must exactly match the local student's `grade` value.
- Attendance document ID is exactly `{registrationNumber}_{YYYY-MM-DD}`. Registration numbers must be unique school-wide and contain only letters, digits, underscores or hyphens (maximum 100 characters); local and cloud keys normalize them to uppercase. Cloud attendance statuses are `Present`, `Late` and `Absent`; Late counts as attended in reports, while the automatic cutoff still marks only unmarked students Absent.
- Attendance fields are restricted by root `firestore.rules`; the client sets `updatedBy` to the authenticated UID.

## 1. Configure Firebase Android app

1. Open https://console.firebase.google.com/ and select `aljaffarschoolattendance`.
2. In Project settings → Your apps, verify Android package `com.aljaffar.attendance`.
3. Download the project's real `google-services.json` and place it at:
   `AlJaffarSchoolAttendance/app/google-services.json`.
4. Do not commit this file or any service-account key. Confirm it remains ignored by Git.
5. Enable Authentication → Sign-in method → Email/Password.
6. Create a test admin and test teacher account. Do not use the app's local demo credentials as Firebase identities.

## 2. Deploy the security rules

The repository-root `firebase.json` points to root `firestore.rules`, `firestore.indexes.json`, and `storage.rules`. The composite attendance indexes support teacher day + assigned-class listeners and assigned-class historical date-range queries.

Install the Firebase CLI and authenticate on a trusted administrator workstation, then run from the repository root:

```bash
firebase login
firebase use aljaffarschoolattendance
firebase deploy --only firestore:rules,firestore:indexes,storage
```

Review the deployment output and Firebase Console → Firestore Database → Rules / Storage → Rules. Do not replace the rules with test mode or allow-all rules.

## 3. Provision trusted custom claims (server-side only)

Custom claims must be assigned by a trusted administrator backend using Firebase Admin SDK after verifying the user's identity and school membership. Never let the Android client or an ordinary user set their own role, schoolId, classIds, or cloudSyncEnabled.

Example Node.js Admin SDK operation for a verified administrator-controlled provisioning process:

```javascript
await getAuth().setCustomUserClaims(uid, {
  schoolId: "YOUR_SCHOOL_ID",
  role: "admin",
  cloudSyncEnabled: true
});

// For a teacher, use role "teacher" and exact class names:
await getAuth().setCustomUserClaims(teacherUid, {
  schoolId: "YOUR_SCHOOL_ID",
  role: "teacher",
  classIds: ["Class 1", "Class 2"],
  cloudSyncEnabled: true
});
```

This is an example of the claim shape, not a ready-to-run public endpoint. Keep Admin SDK credentials in a protected server environment (for example Cloud Functions or a controlled admin workstation). Never put service-account JSON in the Android app, repository, or chat. Revoke/disable claims when a staff member leaves or loses access. After changing claims, the user must refresh their ID token / sign in again.

## 4. Important query and data-scope constraints

Firestore rules are not query filters. A teacher cannot query an entire school collection and expect rules to silently remove other classes. The broad `observeStudents()` and day-only `observeAttendance()` APIs are for Admin use; teacher sessions use `observeStudentsForTeacher()` and `observeAttendanceForTeacher()` with trusted assigned-class constraints. Do not weaken rules to make a broad query succeed.

Student cloud mirroring is implemented for Admin only, but is **off by default** and runs only when the trusted token also contains `studentCloudSyncEnabled: true`. The cloud student document contains only local ID, registration number, student name, class, updater UID and schema version; B-Form, father name, parent phone, photos and biometric templates are not uploaded. Do not add the opt-in claim until the school has approved the purpose, guardian/privacy notices where required, retention/deletion policy and least-privilege access. Without that separate claim, the worker skips student-directory mirroring but still handles attendance and the minimized linked-teacher profile mirror when running as Admin.

## 4A. Teacher-safe query APIs and session handling

The cloud repository now provides `observeStudentsForTeacher(..., assignedClassIds, ...)`
and `observeAttendanceForTeacher(..., day, assignedClassIds, ...)`. These APIs
constrain reads to the trusted class list rather than issuing a school-wide query.
The attendance composite index is declared in `firestore.indexes.json` and must be
deployed with the rules.

The app also signs out any prior Firebase session before a local Teacher login and
provides a Logout action that clears the Firebase session. This prevents a previously
signed-in Admin token from being silently reused while a local Teacher is operating
the app.

**Current source behavior:** Teachers can use Firebase Authentication through
the separate Teacher Cloud Login after an Admin links the Firebase UID to the local
teacher record and trusted claims are verified. The local/offline login remains
available. After cloud login, class-scoped listeners are wired into the session and
merge the assigned-class roster plus the current day's attendance into local SQLite.
Pending/failed local attendance outbox entries are protected from incoming overwrite.
Imported attendance is audited locally and is not echoed back into the upload queue.
Teacher Reports, Student Attendance Report and Class Summary also fetch assigned-class
historical attendance for their selected date range (up to 366 days per request),
paginate the Firestore read, and merge the results into local SQLite. Pending/failed local outbox records keep priority.
Admin cloud sync now mirrors linked teacher profiles to `teacherProfiles/{firebaseUid}`. The profile contains only display name, qualification and assigned class plus UID/updater/server timestamp/schema metadata; CNIC, father name, username, passwords, photos and permission flags are excluded. A teacher can read only their own profile document, and teachers cannot write or list teacher profiles. This is one-way Admin-to-cloud profile sync, not teacher self-editing. When unlinking/deleting a teacher Firebase account, revoke its trusted teacher claims server-side; a stale profile document is not account revocation. Attendance disagreements are now published to the shared `attendanceConflicts` queue by the sync worker. Admins can review school-wide; teachers can review only their trusted assigned classes. A shared decision is applied locally, audited and queued for attendance upload. If a newer local attendance edit supersedes a previously published conflict, the worker marks the shared item `SUPERSEDED` so it is no longer actionable. Conflict publication is batched, and the local database tracks published/superseded queue state. These flows are source-implemented; Firebase deployment and device verification are still required.

## 5. End-to-end test checklist

Use synthetic test students only. Do not use children's real personal or biometric data for initial testing.

- [ ] Android app contains the correct Firebase configuration (kept out of Git).
- [ ] Firebase Authentication sign-in succeeds for a test account.
- [ ] Refreshed ID token contains the expected trusted claims.
- [ ] Admin can upload a synthetic attendance record.
- [ ] Teacher can upload only for a class in `classIds`.
- [ ] Teacher write for an unassigned class is denied.
- [ ] Admin can upload a minimized linked teacher profile.
- [ ] A teacher can read only the profile document matching their own Firebase UID.
- [ ] Teacher profile writes, profile listing, cross-school reads and unlinked-account access are denied.
- [ ] A detected attendance conflict appears in `attendanceConflicts` after the next successful WorkManager sync.
- [ ] Two devices observing the same conflict in opposite directions create one shared queue item.
- [ ] Admin can review school-wide conflicts; Teacher can read/resolve only assigned-class conflicts.
- [ ] A shared conflict decision updates local attendance, writes an audit entry, queues the selected version and marks the central item resolved.
- [ ] A newer local edit that matches neither reviewed version blocks central conflict application.
- [ ] A newer manual/group-photo/historical correction changes a previously published shared conflict to `SUPERSEDED` after the next successful sync.
- [ ] Cross-school reads and writes are denied.
- [ ] Unauthenticated and claim-less users cannot read or write.
- [ ] Same student/date upload is idempotent (same document ID).
- [ ] Offline attendance remains in the local outbox and uploads after connectivity returns.
- [ ] Failed uploads retry; permanently invalid records are visible for administrator review.
- [ ] Read-back is tested with a query compatible with the user's role.
- [ ] Rules are tested in Firebase Emulator Suite or a dedicated test project before production rollout.

## 6. What the current CI build proves

The GitHub Actions workflow creates a placeholder Firebase configuration for compilation. Its successful APK build proves that the Android project compiles and packages; it does **not** prove that the production Firebase project is configured, that the test user can authenticate, that rules are deployed, or that a cloud upload succeeds.

## 7. Current status and safe rollout

Cloud sync is implemented as a local outbox + WorkManager uploader, gated by trusted custom claims. Until the preceding deployment and device tests pass, treat cloud sync as **not production-verified**. Keep local attendance and manual correction available.

Never deploy permissive rules, expose service-account credentials, or enable student biometric cloud storage as a shortcut.

## 3A. Provision a test Admin or Teacher account safely

The Android app cannot assign its own roles. Use the repository utility
`tools/firebase/set-custom-claims.mjs` from a trusted workstation or Firebase
Cloud Shell after authenticating with an administrator identity that has
permission to manage Firebase Authentication users.

1. Install Node.js 18 or newer. From the repository root, install the isolated utility dependency:
   `cd tools/firebase && npm install`
2. Authenticate with Application Default Credentials using a trusted admin identity.
   On a workstation, use `gcloud auth application-default login`; in Cloud Shell,
   use the authenticated Cloud Shell identity.
3. Set the project environment variable:
   `export FIREBASE_PROJECT_ID=aljaffarschoolattendance`
4. From `tools/firebase`, run the script, supplying the Firebase Authentication
   user's UID (not their email address):
   - Admin: `node set-custom-claims.mjs <uid> <schoolId> admin`
   - Teacher: `node set-custom-claims.mjs <uid> <schoolId> teacher "Class 1,Class 2"`
   - Optional Admin-only student mirror after privacy approval: `node set-custom-claims.mjs <uid> <schoolId> admin "" --enable-student-sync`
   - Disable the mirror: `node set-custom-claims.mjs <uid> <schoolId> admin "" --disable-student-sync`
5. Use a real, stable school identifier for `<schoolId>`. Teacher class names must
   exactly match the local student `grade` values, including spaces and spelling.
6. Ask the test user to sign out and sign in again, then open the app's Cloud Sync
   status screen and refresh the account claims.

The script preserves unrelated existing claims but sets the school, role and cloud
sync permission. It removes `classIds` when assigning an Admin. Run it only with
trusted Admin SDK credentials; never paste credentials into chat, Android, or GitHub.

## 3B. Link a local teacher to Firebase Authentication

The app now supports a separate **Teacher Cloud Login** button while retaining
the local/offline teacher login.

1. Create the teacher's Firebase Authentication email/password user in the Firebase
   Console or a trusted Admin SDK workflow. Never store this password in the app's
   local teacher profile.
2. Provision trusted claims with the teacher UID:
   `node set-custom-claims.mjs <uid> <schoolId> teacher "Class 1,Class 2"`
   The class strings must match the teacher's local assigned class exactly.
3. In the app, sign in as Admin, open Teachers, edit that teacher, and paste the
   Firebase Authentication **UID** into the optional Firebase UID field. Save.
   The UID is unique per local teacher on this device.
4. The teacher selects Teacher on the login screen, enters the Firebase email and
   password, and taps **TEACHER CLOUD LOGIN**. The app refreshes the ID token and
   checks the trusted teacher role, school, cloudSyncEnabled claim, local UID link
   and assigned class before opening the teacher session.
5. A teacher who has not changed the local temporary password must first use the
   ordinary local Teacher login and change it on the Account screen. Then use the
   Firebase cloud login.

The UID link is local to this device/database and must be added on each school
device that uses that teacher. Deleting or unlinking a local teacher does not
delete their Firebase Authentication account or revoke its claims; a trusted
administrator must disable/revoke the Firebase account and claims separately.
The cloud login enables trusted attendance outbox uploads and class-scoped
Firestore listeners for the linked teacher's assigned local class. Mirrored student
records and the current day's attendance are merged into local SQLite. Pending or
failed local attendance changes are not overwritten by an incoming cloud record.
For newly added or changed roster records to reach teacher devices, the Admin must
enable the separate student mirror claim; otherwise the teacher device still needs
a locally imported roster. Historical attendance/report downloads and the minimized Admin-to-cloud teacher profile mirror are implemented. The shared attendance conflict queue is also implemented in source; deploy and test the rules/indexes before relying on cross-device review.


## 4B. Student cloud mirror: explicit opt-in

The WorkManager worker compares a local SHA-256 fingerprint for each active student
and uploads only changed records when the signed-in Admin token includes
`studentCloudSyncEnabled: true`. Unchanged records are not rewritten on every run.
When a previously mirrored student is archived locally, the Admin worker deletes
that student's cloud document and clears its local sync marker.
If the Admin revokes or disables `studentCloudSyncEnabled`, the next successful Admin worker run also deletes every student document previously mirrored by this device and clears its local markers.

This is intentionally a separate trusted custom claim; the ordinary
`cloudSyncEnabled` claim does **not** enable student mirroring. Set
`studentCloudSyncEnabled: true` only through a trusted Firebase Admin SDK
environment after the school approves the data purpose, privacy/guardian notice,
retention and deletion process. Do not set it from the Android app. Cloud student
documents exclude B-Form, father name, parent phone, photos and face templates.
Teacher accounts do not upload the student directory. The Admin mirror remains
one-way from the Admin device to Firestore. Firebase-authenticated teachers can
download their assigned class roster and current-day attendance through the
class-scoped listeners described above; historical attendance/report downloads and the shared attendance conflict queue are also implemented, subject to deployed rules/indexes and device verification.
Cloud document IDs now use the student's registration number rather than a
device-local SQLite row ID: `student-<registrationNumber>` and
`<registrationNumber>_<YYYY-MM-DD>` for attendance. This lets two devices referring
to the same registration number update the same cloud attendance document even if
their local SQLite IDs differ. Registration numbers must be non-empty and contain
only letters, digits, underscores or hyphens (maximum 100 characters); records
without a valid registration key remain local and their cloud attendance item is
marked failed. Registration numbers must also be unique across the school. The
current conflict policy is last successful write wins; a versioned conflict-review
workflow is still outstanding.


## 4C. Shared attendance conflict queue deployment

The Android source now writes pending conflicts to
`schools/{schoolId}/attendanceConflicts/{conflictId}`. Before testing cross-device
review, deploy the repository's updated rules and indexes from the repository root
using the Firebase CLI:

`firebase deploy --only firestore:rules,firestore:indexes`

Use the correct Firebase project alias or select the intended project explicitly.
The queue includes student registration number, display name, class, date and the
two conflicting attendance versions; it excludes B-Form, parent contact details,
photos and biometric information. Apply the school's access, retention and privacy
policies to this cloud attendance metadata.

A successful Android CI build does not deploy Firebase rules or indexes. Until
deployment and the checklist above pass in an emulator/test project and on devices,
keep the cloud queue in verification status.

## Current source status — 2026-12-10 (supersedes older conflict/profile statements)

The current branch includes the Admin-to-cloud teacher profile mirror and the shared `attendanceConflicts` queue. The queue is published by WorkManager, uses deterministic document IDs, is visible school-wide to Admins and only within assigned classes to Teachers, supports atomic first-writer-wins resolution, and is marked SUPERSEDED when a newer local edit replaces the conflict. Teacher historical attendance/report downloads are also implemented.

The student XLSX import UI includes a review dialog, row-level validation, duplicate registration/B-Form detection and explicit confirmation before importing valid rows. A unit-test suite for this validation has been added.

The root `firestore.rules`, `firestore.indexes.json` and `storage.rules` are the deployment sources referenced by root `firebase.json`. The nested `AlJaffarSchoolAttendance/firestore.rules` file is an older deny-all placeholder and is not the configured deployment target.

The latest completed Android CI run before the new Firestore emulator job passed unit tests and debug APK packaging. A dedicated Firestore Emulator authorization suite is now included in GitHub Actions. Until that suite passes, the rules/indexes are deployed, trusted test accounts are provisioned and two-device tests pass, cloud sync remains not production-verified.

Never place Firebase service-account credentials, `google-services.json`, signing keys or real student/biometric records in this repository.
