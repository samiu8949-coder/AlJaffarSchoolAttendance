# Biometric device synchronization setup

This document describes the source implementation. It is not proof that Firebase rules, Android build, or device cryptography have been deployed or validated.

## Required Firebase custom claims

The trusted claims must be assigned by a trusted server using Firebase Admin SDK. Never put a service-account private key in the Android app. The repository provisioning utility now supports `--enable-biometric-sync` / `--disable-biometric-sync`, `--enable-student-sync` / `--disable-student-sync`, and teacher-only `--enable-attendance` / `--disable-attendance`. Omitted flags preserve an existing value and default to false for a new account.

Admin account claims:

```json
{
  "schoolId": "aljaffar-main",
  "role": "admin",
  "cloudSyncEnabled": true,
  "studentCloudSyncEnabled": true,
  "biometricSyncEnabled": true
}
```

Teacher account claims:

```json
{
  "schoolId": "aljaffar-main",
  "role": "teacher",
  "cloudSyncEnabled": true,
  "studentCloudSyncEnabled": true,
  "biometricSyncEnabled": true,
  "attendanceEnabled": true,
  "classIds": ["Class 1", "Class 2"]
}
```

For ordinary roster and attendance sync, `cloudSyncEnabled`, `studentCloudSyncEnabled`, `attendanceEnabled`, `schoolId`, `role`, and `classIds` are required. `biometricSyncEnabled=true` is additionally required only when that teacher phone should receive face templates and perform face matching. The central Admin biometric policy can still disable recognition on every teacher phone.

The `attendanceEnabled=true` teacher claim is required before a fresh phone may create the minimal local teacher record. This grants only the attendance permission; other local permissions remain off until separately granted. The claim must reflect the school's current Admin-approved teacher permission.

Teacher accounts also need `studentCloudSyncEnabled=true` to download and reconcile assigned student rosters. If that opt-in is false, the app preserves the existing local roster rather than treating an empty cloud result as an archive instruction.

For each teacher, create the Firebase Auth account through the trusted school process, then enter that account's Firebase UID in the Admin app's Teachers record. Admin's next cloud sync publishes the minimal teacher profile. On a new phone, the teacher selects **Teacher Cloud Login** and signs in with that Firebase email/password; the app verifies the trusted claims, downloads only the name, qualification and assigned class, then creates the local teacher record automatically. On a phone with an existing teacher record, the Firebase UID must match the Admin-linked record. A teacher cannot claim a different local account.

Preserve any other existing claims when updating a user. The Admin's biometric claim authorizes guardian-consent publishing, central policy updates, device-key listing, and encrypted template distribution. A teacher's claim authorizes only that teacher's own device-key registration and assigned-class reads.

## Firestore rules

Deploy the repository's root `firestore.rules` to the matching Firebase project before enabling cloud biometric sync:

```bash
firebase deploy --only firestore:rules
```

The rules restrict:
- Consent metadata writes to the trusted Admin; teacher reads are assigned-class scoped.
- Device public-key registration to the signed-in teacher and the exact trusted class claims.
- Face-template envelope writes/deletes to the trusted Admin.
- Envelope reads to the Firebase UID named as the target.
- Central face-recognition policy writes to the trusted Admin.

## Which phone stores and processes the data

- The Admin phone is the master enrollment source: its own private app database stores the guardian-consented encrypted templates. If the Admin uses its camera, recognition reads that Admin phone's local database.
- Each authorized teacher phone receives only the assigned-class encrypted templates, decrypts them inside the app, and stores a separate encrypted copy in that phone's private app database. When that teacher takes/selects a combined class photo, recognition runs on the teacher phone's own processor and local copy; it does not remotely read the Admin phone's memory.
- Student face enrollment photos are read temporarily to create the numeric SFace template. The original enrollment photo and group attendance photo are not uploaded or saved to Gallery by this recognition flow. Templates are encrypted in the app-private SQLite database; Android app-private files are not shown as Gallery photos.
- The app manifest disables Android backup for app data. Do not export raw database files or Android Keystore keys to another phone.

## Per-phone key flow

1. A teacher phone creates an RSA-3072 key pair in Android Keystore. The private key is non-exportable.
2. The teacher phone registers only its public key, Firebase UID, device ID, and trusted class list.
3. The Admin phone reads its own consented SFace embeddings from its local encrypted database.
4. For each authorized teacher device, the Admin creates a fresh AES-256-GCM key, encrypts the 128-value embedding, and wraps the AES key to that device's RSA public key using RSA-OAEP with SHA-256 and Android-compatible MGF1-SHA1 parameters.
5. The teacher phone unwraps the AES key with its own private key, decrypts the embedding in memory, and re-encrypts it under that phone's local Android Keystore AES key.
6. The app never uploads the original student reference photo or a plaintext embedding.

## Consent and Admin policy

- The Admin mirrors guardian consent/withdrawal metadata to `schools/{schoolId}/faceConsents`.
- Teacher devices download only their assigned-class consent records. A newer withdrawal deletes the local encrypted template.
- The Admin's face-recognition switch is mirrored to `biometricPolicy/current`. Teacher phones apply it during background sync; when the central policy is disabled, each teacher phone deletes its local encrypted face-template cache and AES key. If the teacher's biometric claim is revoked, the app also deletes its local RSA device key and cached template versions.
- The Admin removes cloud envelopes when a student has withdrawn consent or when the central face-recognition switch is disabled.
- Teacher device keys are refreshed during background sync. The Admin removes envelopes for devices that have not checked in for seven days; returning authorized devices register again and receive fresh envelopes.
- Teacher recognition and confirmation require both consent and Admin-policy synchronization within the previous 30 minutes. If offline or stale, recognition fails closed.
- Background WorkManager scheduling is inexact; the 15-minute periodic interval is not an exact update guarantee.

## School operating sequence

1. On the Admin phone, add the student and record guardian consent before enrollment. A missing or withdrawn consent must never be bypassed.
2. Open **Settings → Face Enroll** on the Admin phone, select the student, and choose one clear individual photo. The app creates and stores only the encrypted SFace embedding; it does not copy the selected source photo into the app's biometric store.
3. In **Settings → Face Model**, confirm the YuNet + SFace engine is available. Keep the Admin face-recognition switch enabled only while the school is authorized to run the supervised pilot.
4. In **Teachers**, link each teacher's Firebase Auth UID. Ensure the Admin cloud account has published the minimal teacher profile and that the teacher account has the required trusted claims.
5. On a teacher phone, choose **Teacher Cloud Login**. The app downloads that teacher's minimal profile and assigned-class student roster. When biometric sync is authorized and the Admin policy is enabled, it registers that phone's public key and downloads only consented templates for the assigned classes.
6. Open **Cloud Sync** and wait until roster, guardian-consent, Admin-policy and face-template sync timestamps show successful updates. The periodic worker is inexact; tap Sync Now when online if an immediate update is needed.
7. Open **Student Face Scan**, select a combined class photo, review every suggested name, tick the explicit review confirmation, and then tap **Confirm Selected Students as Present**. Unknown/ambiguous faces remain unassigned and are never automatically marked present.

## Important release gates

- Run Android build and instrumented tests; neither has been run for this source change.
- Verify RSA-OAEP with SHA-256 and Android-compatible MGF1-SHA1 parameters support on the minimum supported Android devices and validate encrypt/decrypt round trips.
- Test two or more physical phones with different teacher accounts and class assignments.
- Test consent withdrawal, teacher class reassignment, account revocation, phone reinstall/key loss, Admin disable/re-enable, and offline expiry.
- Add formal device revocation/key rotation and cleanup for stale device registrations.
- Assess false-match rates on a representative, appropriately consented child-age dataset and implement spoof/liveness safeguards before production attendance use.
- Teacher first-install sign-in/profile bootstrap remains separate work: current teacher cloud sync still expects an Admin-linked local teacher record.
