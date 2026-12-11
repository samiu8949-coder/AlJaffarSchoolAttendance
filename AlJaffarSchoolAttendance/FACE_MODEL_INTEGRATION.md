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
- This is an inference adapter only. It is deliberately not connected to student enrollment, the matcher, teacher attendance, or automatic attendance writes.

Official references:
- https://opencv.org/opencv4android-usage-models/
- https://docs.opencv.org/4.x/d5/df8/tutorial_dev_with_OCV_on_Android.html
- https://central.sonatype.com/artifact/org.opencv/opencv/4.10.0

Official references:
- https://opencv.org/opencv4android-usage-models/
- https://docs.opencv.org/4.x/d5/df8/tutorial_dev_with_OCV_on_Android.html
- https://central.sonatype.com/artifact/org.opencv/opencv/4.10.0

## Required implementation sequence

1. Vendor the exact upstream ONNX model files into app assets, pin their cryptographic SHA-256 checksums, and reject any file that fails checksum verification.
2. Include the separate YuNet MIT and SFace Apache-2.0 licence/attribution notices in the app's third-party notices.
3. Initialize the OpenCV Android runtime locally; no remote inference service or paid API is permitted.
4. Run YuNet on camera frames, obtain all five landmarks, and use the SFace five-landmark alignment path before feature extraction.
5. Verify the embedding output dimension and preprocessing against the exact pinned SFace model.
6. Store only consent-authorized templates using encryption; preserve withdrawal/deletion behavior. Do not sync device-bound ciphertext or copy a device Keystore key to another phone.
7. Calibrate thresholds on a representative, appropriately consented dataset. Existing generic cosine thresholds are provisional, not a validated child-safe operating point.
8. Add presentation-attack/liveness safeguards and a teacher confirmation screen. A similarity score is not proof that a live child is physically present.
9. Enforce Admin-only model/recognition controls and guardian-consent checks at enrollment, matching, template sync, and attendance write.
10. Keep uncertain, ambiguous, missing-consent, runtime-error, or offline-unavailable outcomes as review/no-match; never write attendance automatically for them.

## Current implementation state

- Model pair selection is recorded in `FaceEmbeddingModel.kt` and the Admin-facing foundation screen.
- The ONNX files are fetched by a pinned Gradle task, SHA-256 verified, and added to generated APK assets at build time; this has not yet been confirmed by a build because build/testing are postponed.
- The OpenCV Android dependency and a YuNet + SFace embedding adapter are present in source. Runtime execution has not been compiled or device-verified.
- Face identity matching remains disabled and is not connected to enrollment or attendance. No face-based attendance writes are enabled.
- Guardian consent and withdrawal remain mandatory.
- Model integration, child false-match assessment, spoof resistance, device performance validation, and two-device template distribution remain open.
- Android build, tests, and physical-device verification remain postponed as requested.
