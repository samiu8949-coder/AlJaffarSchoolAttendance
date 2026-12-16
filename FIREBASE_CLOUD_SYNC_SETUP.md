# Firebase Setup, Cloud Sync and Security Runbook

This runbook describes the current source implementation and the actions required before enabling the school's real Firebase project. **A successful CI build or emulator test does not deploy rules or prove that real accounts/devices can sync.**

## 1. Project configuration

- Android application ID: `com.aljaffar.attendance`
- Firebase project ID configured for this school: `aljaffarschoolattendance`
- Required Android file: `AlJaffarSchoolAttendance/app/google-services.json`
- Required Firebase Authentication provider: Email/Password (or another explicitly configured provider).

Download the real `google-services.json` from Firebase Console → Project settings → Your apps, verify the Android package ID, and place the file at the path above. It is ignored by Git. Never commit it, a service-account private key, signing credentials, student data, photos or biometric data.

## 2. Canonical rules and indexes

The **repository-root** `firebase.json` is the only deployment configuration. It points to:

- `firestore.rules`
- `firestore.indexes.json`
- `storage.rules`

The nested `AlJaffarSchoolAttendance/firestore.rules` file is a legacy deny-all placeholder and is not the deployment target. Run Firebase CLI commands from the repository root.

On a trusted administrator workstation or Cloud Shell:

```bash
npm install -g firebase-tools
firebase login
firebase deploy --project aljaffarschoolattendance --only firestore:rules,firestore:indexes,storage
```

Review the deployment output and Firebase Console rules pages. Do not replace restrictive rules with test mode or allow-all rules. The app intentionally fails closed if trusted identity claims are missing.

## 3. Trusted identity claims (server-side only)

Never let the Android client or an ordinary user assign their own school, role or class permissions. The ID token must contain the following. The Android Admin sign-in also checks the refreshed server-issued Admin role, school ID and cloud-sync claim before opening Admin screens:

- `schoolId`: stable string, 3–64 characters, matching `[A-Za-z0-9_-]+`; this remains the Main Campus tenant.
- Optional `schoolIds`: list of explicitly authorized branch tenant IDs. For branch code `north-campus`, its isolated Firestore tenant is `<schoolId>-north-campus`; include the base `<schoolId>` in a Teacher claim only if that Teacher also has Main Campus access (use `--branches=main,north-campus`). The app schedules one sync job per registered branch and fails closed unless the exact tenant is present. Admins may access the base Main Campus tenant plus listed secondary tenants; Teachers with `schoolIds` are restricted to the listed tenants.
  Create the identical branch code on each device before its first sync; for example, use `north-campus` on the Admin and Teacher phones. Branch code spelling is part of the tenant ID. Attendance reports (PDF/Excel) are generated from that branch database after its roster and attendance data sync; exported report files themselves are not automatically uploaded.
- `role`: `admin` or `teacher`
- `cloudSyncEnabled`: boolean `true`
- Teacher only: `classIds`, an array of 1–30 exact class names matching local student `grade` values; each class name is at most 80 characters and combined class-name length is at most 500 characters.
- Optional explicit opt-ins: `studentCloudSyncEnabled`, `biometricSyncEnabled`; teacher bootstrap additionally requires `attendanceEnabled`. The provisioning utility preserves existing values when a flag is omitted and defaults new accounts to false.

The repository utility `tools/firebase/set-custom-claims.mjs` uses Firebase Admin SDK from a trusted environment. Example:

```bash
cd tools/firebase
npm install
gcloud auth application-default login
export FIREBASE_PROJECT_ID=aljaffarschoolattendance

# Use the Firebase Authentication UID, not an email address.
node set-custom-claims.mjs <admin-uid> <schoolId> admin
# Enable only after school approval and privacy review:
node set-custom-claims.mjs <admin-uid> <schoolId> admin --enable-student-sync --enable-biometric-sync
node set-custom-claims.mjs <teacher-uid> <schoolId> teacher "Class 1,Class 2" --enable-student-sync --enable-biometric-sync --enable-attendance --branches=north-campus
# For Admin, grant every secondary branch the Admin is allowed to manage:
node set-custom-claims.mjs <admin-uid> <schoolId> admin --enable-student-sync --enable-biometric-sync --branches=north-campus,south-campus
# Disable a permission explicitly when access is withdrawn:
node set-custom-claims.mjs <teacher-uid> <schoolId> teacher "Class 1,Class 2" --disable-biometric-sync
```

After changing claims, sign out/in or refresh the ID token. Revoke or disable claims when staff leave or lose access. Do not paste service-account credentials into chat or store them in the app/repository.

To revoke a staff member's school access, run the separate trusted utility:

```bash
cd tools/firebase
npm install
gcloud auth application-default login
export FIREBASE_PROJECT_ID=aljaffarschoolattendance
node revoke-school-access.mjs <uid>
# Add --disable-auth-user only when the Firebase account itself should be disabled.
```

This removes the school role, school ID, branch `schoolIds`, cloud-sync, biometric, attendance and class claims while preserving unrelated custom claims. The optional flag also disables Firebase Authentication for that UID.

## 4. Link a Teacher to Firebase Authentication

1. Create the teacher's Firebase Authentication account using a trusted Admin workflow.
2. Assign the teacher custom claims with exact class names.
3. Sign in to the app as local Admin, open Teachers → Edit, and save the teacher's Firebase Authentication UID in the Firebase UID field.
4. Repeat the local UID link on each school device that uses that teacher; the link is stored in that device's SQLite database.
5. The teacher selects Teacher → Teacher Cloud Login and uses their Firebase email/password. The app validates the trusted role, school, cloud-sync claim, local UID link and assigned class.

The ordinary local Teacher login remains available for offline operation. A local teacher account and Firebase identity are separate credentials. A local unlink/delete does not revoke the Firebase account; a trusted Firebase administrator must disable/revoke it separately.

## 5. What cloud synchronization currently does

- Every registered branch has a separate local SQLite database, photo folder, sync metadata, and WorkManager job. The worker receives an explicit `branch_id`, resolves that branch to `<schoolId>-<branch-code>`, and stops without writing if the exact tenant is absent from the refreshed trusted claims. Main Campus retains the legacy base `schoolId` tenant.
- The selected branch is used by Teacher Cloud Login, live student/attendance listeners, manual sync, retry-failed uploads, face-consent/template sync, and report history. Admin Cloud Sync status checks the resolved tenant for the selected branch instead of assuming Main Campus.
- Firestore rules authorize each `schools/{tenantId}` independently. A Teacher with a `schoolIds` claim can access only listed tenant IDs and assigned classes; an Admin can access its base tenant plus explicitly listed branch tenants. The app never copies or merges records between local branch databases.
- Attendance remains local-first in SQLite and enters a retryable outbox. WorkManager uploads when network is available.
- Admin attendance uploads use the normalized school registration number plus date as a stable Firestore document ID.
- Firebase-authenticated Teachers read only their trusted assigned classes. Current-day roster and attendance listeners merge data into local SQLite.
- Teacher report screens can fetch assigned-class historical attendance for date ranges up to 366 days and merge it locally. Admin report screens can fetch the selected branch's attendance history for the chosen date range (maximum 366 days / 20,000 rows) and merge it into that branch's local database. The Admin roster download remains behind the explicit `studentCloudSyncEnabled` opt-in. PDF/Excel reports are generated from the currently selected branch database; exported files are not uploaded to Firestore.
- Admin can mirror linked teacher profile metadata to `teacherProfiles/{firebaseUid}`. The profile is minimized to display name, qualification and assigned class plus UID/updater/server metadata. CNIC, father name, username, password/hash, photo and permission flags are excluded. Teacher can read only their own profile; this is not teacher self-editing.
- Admin mirrors each branch database `teacher_permissions` flags to `teacherPermissions/{firebaseUid}` in that branch tenant. Teachers can read only their own permission document; only Admin can write/delete it. The worker applies the branch-specific values to the local teacher account. This keeps Attendance, Students, Reports, SMS and Manage Teachers permissions separate between campuses.
- Admin student-directory mirroring is a separate opt-in claim, `studentCloudSyncEnabled: true`, and is **off by default**. The mirror excludes B-Form, father name, parent phone, photos and face templates. Do not enable it until the school approves purpose, consent/privacy notices, retention/deletion and access policy.
- Attendance disagreements are recorded locally rather than silently overwriting a differing local status when there is no pending/failed local outbox write. The worker publishes minimized conflicts to `schools/{schoolId}/attendanceConflicts`.
- Shared conflict IDs are deterministic to deduplicate matching observations. Admin can review school-wide; Teachers can review only assigned classes. A shared decision is first-writer-wins/atomic, is audited locally, and queues the selected attendance version. A newer local edit supersedes the stale conflict.
- This is not general-purpose full bidirectional synchronization. Student directory mirroring is Admin-to-cloud; teacher profile mirror is Admin-to-cloud; face templates and group photos are not uploaded.

## 5.1 Student roster synchronization permissions

The Admin's `studentCloudSyncEnabled: true` claim is the school-wide publication switch. It is required for Admin student uploads and remains **off by default** until the school explicitly approves student-directory synchronization.

Teacher phones do not need a duplicate `studentCloudSyncEnabled` claim. A Teacher can download only the classes in the server-issued `classIds` claim; Firestore's `assignedTeacher` rule independently restricts every student document to those exact classes. The Android app also checks the local teacher's assigned class against the token claim before starting the live listener. This permits the Admin to publish the roster once while keeping each Teacher's view class-scoped.

After provisioning the Admin opt-in, the Admin app queues an immediate cloud sync whenever a student is added, edited, promoted or archived. A signed-in Teacher's live Firestore listener receives changes for the assigned class and merges them into that phone's local SQLite roster. WorkManager remains the offline/retry safety net.

Example for the configured School Admin UID (run only in the trusted `tools/firebase` environment after ADC is authorized):

```bash
node set-custom-claims.mjs 75UT95nCWsNaz7YA3lFxS0XGKw53 aljaffar-main admin --enable-student-sync
```

After updating claims, sign out and back in on the Admin phone so the refreshed token is used. Teacher accounts still require `role=teacher`, `cloudSyncEnabled=true`, `attendanceEnabled=true`, and exact `classIds`; do not grant them Admin claims.

## 6. Data privacy and Storage rules

Firestore attendance/conflict documents contain school attendance metadata (registration number, student name, class, date, status/timestamps and updater identifiers). Apply school retention and access policies.

Storage rules allow only a trusted School Admin to read/write student/teacher photo paths, restrict writes to image MIME types below 5 MB, and deny all `faceData` paths. The current app does not upload biometric templates to Storage. Do not weaken the rules to enable unsupported photo workflows.

## 7. Automated checks in GitHub Actions

The workflow runs:
- Android `testDebugUnitTest`
- Debug APK packaging
- Unsigned release APK packaging (not a signed distributable)
- Firestore and Storage Emulator security-rule tests using synthetic identities/data.

These tests validate code and rule behavior in emulators. They do not authenticate to the school's production Firebase project, deploy rules, provision real claims or test a physical Android device.

## 8. Final school acceptance checklist

Use synthetic student records first. Before production:

- [ ] Place the correct local `google-services.json` file on each device; keep it out of Git.
- [ ] Deploy root Firestore rules, indexes and Storage rules to the intended Firebase project.
- [ ] Provision one test Admin and at least two test Teachers using trusted custom claims.
- [ ] Verify Admin sign-in and Teacher cloud login with linked local UID.
- [ ] Verify teacher access to assigned class succeeds and unassigned-class/cross-school access is denied.
- [ ] Provision `schoolIds` for secondary branches and verify a granted branch syncs while an ungranted branch is denied.
- [ ] Verify attendance upload, offline queue, retry and read-back on two devices.
- [ ] Verify shared conflict publication, assigned-class visibility, first-writer-wins resolution and superseding newer edits.
- [ ] Verify teacher profile self-read and denied profile listing/writes.
- [ ] Test student mirror only if the school has explicitly approved it; verify revoking the claim deletes previously mirrored student documents on the next successful Admin sync.
- [ ] Test schema migrations, fresh install, backup/restore, notifications and cutoff on actual school devices.
- [ ] Keep face identity recognition disabled until a licensed model and child-age false-match/liveness evaluation are complete.
- [ ] Verify the exact CCTV model/firmware supports the RTSP/HTTPS ONVIF path used; no V380 P2P support is claimed.

Until the real Firebase deployment, trusted-account tests and device acceptance checks pass, cloud sync remains **not production-verified**. Keep manual attendance available.
