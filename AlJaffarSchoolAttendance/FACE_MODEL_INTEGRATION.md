# Face model integration record

## Selected local model pair

- Detector: OpenCV Zoo `models/face_detection_yunet/face_detection_yunet_2023mar.onnx`
  - Purpose: face detection and five facial landmarks for alignment.
  - Model-directory licence: MIT. Preserve the YuNet model directory's licence notice.
  - Upstream: https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet
- Recognizer: OpenCV Zoo `models/face_recognition_sface/face_recognition_sface_2021dec.onnx`
  - Purpose: aligned-face identity embedding extraction and similarity comparison.
  - Model-directory licence: Apache License 2.0. Include a copy of this licence and preserve applicable attribution/NOTICE text when redistributing.
  - Upstream: https://github.com/opencv/opencv_zoo/tree/main/models/face_recognition_sface
- These are separate model directories with separate licence terms. Do not describe YuNet as Apache-2.0 or apply SFace's licence to YuNet.

## Android runtime and asset packaging — added to source

- Android dependency: `org.opencv:opencv:4.10.0`.
- Gradle's `prepareFaceModelAssets` task downloads both ONNX files from pinned OpenCV Zoo commit `48b10fa505aeb51fbd127fc60a5c660040e823b7` and checks SHA-256 before packaging them under APK assets at `face_models/`.
- YuNet SHA-256: `8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4` (232,589 bytes).
- SFace SHA-256: `0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79` (38,696,353 bytes).
- The app copies the packaged assets into its private files directory and verifies the same hashes again before loading. Inference itself is local/offline; an internet connection is needed only when building the APK if Gradle has not cached the models.
- Added `OpenCvYuNetSFaceEmbeddingModel`: converts the input Bitmap to BGR, runs YuNet, requires exactly one detected face, uses the five-landmark row for SFace alignment, and returns a finite 128-dimensional embedding. Errors, invalid images, missing models and zero/multiple faces return no embedding.
- The adapter is connected to consent-gated Admin enrollment and combined-photo matching. Enrollment stores only the encrypted 128-value embedding in the phone's private database; the selected source photo is decoded temporarily and is not copied into Gallery or uploaded. Group-photo matches are suggestions only and require teacher confirmation before attendance is written.

Official references:
- https://opencv.org/opencv4android-usage-models/
- https://docs.opencv.org/4.x/d5/df8/tutorial_dev_with_OCV_on_Android.html
- https://central.sonatype.com/artifact/org.opencv/opencv/4.10.0

Official references:
- https://opencv.org/opencv4android-usage-models/
- https://docs.opencv.org/4.x/d5/df8/tutorial_dev_with_OCV_on_Android.html
- https://central.sonatype.com/artifact/org.opencv/opencv/4.10.0

## Required implementation sequence

1. Keep the Gradle task pinned to the exact upstream OpenCV Zoo revision, download the ONNX files during APK build, verify SHA-256 before packaging, and reject any file that fails checksum verification.
2. Include the separate YuNet MIT and SFace Apache-2.0 licence/attribution notices in the app's third-party notices.
3. Initialize the OpenCV Android runtime locally; no remote inference service or paid API is permitted.
4. Run YuNet on camera frames, obtain all five landmarks, and use the SFace five-landmark alignment path before feature extraction.
5. Verify the embedding output dimension and preprocessing against the exact pinned SFace model.
6. Store only consent-authorized templates using encryption; preserve withdrawal/deletion behavior. Never sync a phone's device-bound ciphertext or copy its Keystore private key. For authorized phones, create a fresh per-device AES-GCM envelope and wrap its key to that phone's RSA public key.
7. Calibrate thresholds on a representative, appropriately consented dataset. Existing generic cosine thresholds are provisional, not a validated child-safe operating point.
8. Teacher review and explicit attendance confirmation are implemented. Presentation-attack/liveness safeguards remain outstanding; a similarity score is not proof that a live child is physically present.
9. Admin-only model/recognition controls and guardian-consent checks are connected in source at enrollment, matching, template sync, and attendance write; validate these controls on real phones.
10. Keep uncertain, ambiguous, missing-consent, runtime-error, or offline-unavailable outcomes as review/no-match; never write attendance automatically for them.

## Current implementation state

- Model pair selection is recorded in `FaceEmbeddingModel.kt` and the Admin-facing foundation screen.
- The ONNX files are fetched by a pinned Gradle task, SHA-256 verified, and added to generated APK assets at build time; this has not yet been confirmed by a build because build/testing are postponed.
- The OpenCV Android dependency and YuNet + SFace adapter are connected in source to the Admin enrollment screen and combined-photo matcher. Runtime execution has not been compiled or device-verified.
- Recognition preference is Admin-controlled per device and defaults on. The group-photo workflow creates identity suggestions only; a teacher must verify every name and explicitly confirm attendance. No automatic attendance writes occur.
- Guardian consent and withdrawal are checked before enrollment and matching. Withdrawal deletes that student's local template.
- Templates are encrypted locally with a device-bound Android Keystore AES key. Source now includes per-device hybrid envelopes: the Admin encrypts the embedding with a fresh AES-256-GCM key and wraps that key to each trusted teacher phone's RSA public key. The private key never leaves that phone; the received vector is re-encrypted under the teacher phone's own local key.
- Teacher phones register public keys only under trusted Firebase teacher identity and assigned-class claims. The Admin distributes only guardian-consented templates for matching assigned classes. Envelopes are sent in bounded batches to recently active devices.
- Guardian consent metadata (not embeddings or photos) is now mirrored to Firestore by an Admin with trusted `biometricSyncEnabled=true`; teacher phones download only assigned-class consent records. A withdrawal is applied locally with timestamp ordering and deletes the local face template.
- Teacher identity matching and attendance confirmation are blocked unless consent sync and the central Admin policy sync are authorized and succeeded within the last 30 minutes. This deliberately fails closed when the device is offline or synchronization is stale.
- Admin's local recognition switch is mirrored to a central Firestore policy; teacher phones apply it during background sync. Admin can revoke cloud template envelopes when recognition is disabled.
- `biometricSyncEnabled` is a server-managed Firebase custom claim; local app settings cannot grant this permission.
- The cryptographic and cloud synchronization source has not been built, device-tested, or security-reviewed. RSA-OAEP provider compatibility, key rotation/revocation, child false-match assessment, spoof/liveness resistance and real-world multi-device behavior remain open release gates.
- Existing cosine thresholds remain provisional; they are not validated for children.
- Android build, tests, and physical-device verification remain postponed as requested.
