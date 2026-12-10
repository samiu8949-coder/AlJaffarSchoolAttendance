# Face Detection, Consent and Recognition Status

## Implemented foundation

- CameraX front-camera preview and ML Kit face detection are available.
- Guardian consent records can be created and withdrawn. Withdrawal removes the stored encrypted face template.
- Admin has a face-enrollment screen and biometric privacy controls.
- Face templates are encrypted locally using Android Keystore-backed cryptography.
- Group-photo attendance detects faces, draws numbered boxes, and allows Admin or an authorized Teacher to manually assign a detected face to a student with active consent. The staff member confirms the selection before attendance is written.
- Duplicate student assignments are blocked and the group-photo attendance write is atomic and audited.
- The group photo is processed for the in-memory review only; this workflow does not save or upload the photo.
- Portable encrypted backups exclude Keystore-encrypted face templates because the key is device-bound. A restore clears older template data and requires re-enrollment on the destination device.
- `FaceEmbeddingMatcher.kt` provides a guarded cosine-similarity comparison core and returns UNKNOWN/AMBIGUOUS rather than guessing.

## Important limitation

**There is no production face-identity model integrated.** ML Kit detects and tracks face locations; it does not produce identity embeddings. The matcher cannot identify a student until a separate, licensed and validated embedding model generates the embeddings. Do not pass ML Kit landmarks, bounding boxes or raw pixels into the matcher as if they were identity embeddings.

Automated identity matching and automatic face-based attendance remain disabled. The current group-photo workflow is human identification by staff, not automated recognition.

## Required before identity matching can be enabled

1. Select an Android-compatible model with a license that permits the school's intended use. Record model provenance and redistribution terms.
2. Document and test image alignment, crop size, color order, normalization and embedding dimensions.
3. Evaluate false-match and false-reject rates using appropriately consented test data, including children across age groups, lighting and camera conditions. Do not use real student data until the school has approved the test and consent process.
4. Add liveness/anti-spoofing safeguards and assess printed-photo, screen replay and camera-feed spoofing risks.
5. Calibrate thresholds on representative data; do not treat the current default threshold as validated.
6. Require repeated observations and teacher confirmation before attendance is saved. A single match must never silently mark a student Present.
7. Complete retention, deletion, access-audit and consent-withdrawal procedures. Keep biometric data local by default; no face templates are uploaded to Firestore or Storage.
8. Keep manual attendance available as a fallback at all times.

## Release status

The consent, encrypted local template and manual group-photo review foundations are source-implemented. Identity recognition is intentionally **not enabled** and remains a release limitation until a licensed model and the above validation are completed.
