package com.aljaffar.attendance

import android.graphics.Bitmap

/**
 * Adapter contract for the selected OpenCV Zoo on-device model pair.
 *
 * SFace creates identity embeddings from a YuNet-aligned face crop.
 * ML Kit landmarks, tracking IDs, bounding boxes and raw pixels are NOT embeddings.
 * The model weights and Android inference runtime are not bundled yet; keep
 * recognition disabled until those assets are integrated and validated.
 */
interface FaceEmbeddingModel {
    val modelId: String
    val modelVersion: String
    val embeddingDimension: Int

    /** Returns a finite, non-empty identity embedding, or null when inference fails. */
    suspend fun createEmbedding(alignedFace: Bitmap): FloatArray?
}

enum class FaceModelAvailability {
    NOT_SELECTED,
    LICENSE_REVIEW_REQUIRED,
    READY_FOR_VALIDATION,
    VALIDATED
}

/**
 * Model selection is recorded separately from deployment readiness.
 * SFace: OpenCV Zoo face_recognition_sface_2021dec.onnx (Apache-2.0).
 * YuNet: OpenCV Zoo face_detection_yunet_2023mar.onnx (MIT).
 */
object FaceRecognitionModelStatus {
    const val SELECTED_MODEL_ID = "opencv-zoo-yunet-sface"
    const val SELECTED_MODEL_VERSION = "yunet-2023mar+sface-2021dec"
    const val DETECTOR_MODEL_FILE = "face_detection_yunet_2023mar.onnx"
    const val RECOGNIZER_MODEL_FILE = "face_recognition_sface_2021dec.onnx"
    const val RECOGNIZER_EMBEDDING_DIMENSION = 128

    // Selection does not mean weights/runtime are present or validated.
    const val MODEL_ASSETS_BUNDLED = false
    const val RECOGNITION_ENABLED = false
    val availability = FaceModelAvailability.READY_FOR_VALIDATION
}
