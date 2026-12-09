package com.aljaffar.attendance

import android.graphics.Bitmap

/**
 * Adapter contract for a future, separately licensed on-device face embedding model.
 *
 * Implementations must return identity embeddings from an aligned face crop.
 * ML Kit landmarks, tracking IDs, bounding boxes and raw pixels are NOT embeddings.
 * A model implementation must not be enabled until its exact weights, licence,
 * preprocessing, output dimension and device performance have been verified.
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

/** Safe default: recognition remains unavailable until a real model is approved. */
object FaceRecognitionModelStatus {
    const val SELECTED_MODEL_ID = ""
    const val SELECTED_MODEL_VERSION = ""
    const val RECOGNITION_ENABLED = false
    val availability = FaceModelAvailability.NOT_SELECTED
}
