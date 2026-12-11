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

## Android runtime direction

OpenCV's official Android AAR is available from Maven Central starting with OpenCV 4.9.0. The official OpenCV Android guide documents the Maven dependency route and local native-library initialization. Candidate dependency for implementation review: `org.opencv:opencv:4.10.0`.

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
- The model files are **not yet bundled**.
- The OpenCV Android dependency and inference implementation are **not yet added**.
- Face identity matching remains disabled. No face-based attendance writes are enabled.
- Guardian consent and withdrawal remain mandatory.
- Model integration, child false-match assessment, spoof resistance, device performance validation, and two-device template distribution remain open.
- Android build, tests, and physical-device verification remain postponed as requested.
