# Firebase Cloud Sync — Deployment and Verification Runbook

This project intentionally fails closed. A successful Android build does not prove that Firebase authentication, authorization, Firestore rules, or live synchronization work.

## Current application contract

- Android application ID: `com.aljaffar.attendance`
- Firebase project ID: `aljaffarschoolattendance`
- Firestore paths: `schools/{schoolId}/attendance/{localStudentId_YYYY-MM-DD}`
- Required Firebase Authentication: Email/Password (or another explicitly configured provider).
- Required trusted ID-token custom claims:
  - `schoolId`: string, 3–64 characters, matching `[A-Za-z0-9_-]+`
  - `role`: `admin` or `teacher`
  - `cloudSyncEnabled`: boolean `true`
  - `classIds`: list of exact class-name strings for teachers
- Teacher `classIds` values must exactly match the local student's `grade` value.
- Attendance document ID is exactly `{localStudentId}_{YYYY-MM-DD}`.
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

The repository-root `firebase.json` points to root `firestore.rules` and `storage.rules`.

Install the Firebase CLI and authenticate on a trusted administrator workstation, then run from the repository root:

```bash
firebase login
firebase use aljaffarschoolattendance
firebase deploy --only firestore:rules,storage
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

Firestore rules are not query filters. A teacher cannot query an entire school collection and expect rules to silently remove other classes. The current repository's broad `observeStudents()` and day-only `observeAttendance()` listeners may be denied for teachers under the class-scoped rules. Before enabling these listeners for teachers, add query constraints that prove the requested documents are within the teacher's assigned classes, or keep those listeners admin-only. Do not weaken rules to make a broad query succeed.

Student upload currently sends personal fields (including B-Form and parent phone) and must remain disabled until a separately reviewed schema, consent basis, least-privilege rules, and retention policy are in place. The current worker uploads attendance only.

## 5. End-to-end test checklist

Use synthetic test students only. Do not use children's real personal or biometric data for initial testing.

- [ ] Android app contains the correct Firebase configuration (kept out of Git).
- [ ] Firebase Authentication sign-in succeeds for a test account.
- [ ] Refreshed ID token contains the expected trusted claims.
- [ ] Admin can upload a synthetic attendance record.
- [ ] Teacher can upload only for a class in `classIds`.
- [ ] Teacher write for an unassigned class is denied.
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
