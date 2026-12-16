package com.aljaffar.attendance

import android.graphics.Bitmap
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import org.opencv.objdetect.FaceRecognizerSF
import java.io.File
import java.security.MessageDigest

/**
 * Produces a real SFace 128-dimensional embedding from a single-face image.
 * YuNet supplies the five landmarks; SFace performs its own landmark alignment.
 *
 * The adapter is used by School-Admin-authorized local enrollment and group-photo matching.
 * Callers must enforce the centrally synchronized Admin policy and the attendance review rules.
 * Similarity thresholds and spoof resistance still require child-age validation.
 */
interface FaceEmbeddingModel {
    val modelId: String
    val modelVersion: String
    val embeddingDimension: Int

    /** Returns a finite identity embedding, or null when inference is unavailable/uncertain. */
    suspend fun createEmbedding(faceImage: Bitmap): FloatArray?
}

enum class FaceModelAvailability {
    NOT_SELECTED,
    LICENSE_REVIEW_REQUIRED,
    READY_FOR_VALIDATION,
    VALIDATED
}

object FaceRecognitionModelStatus {
    const val SELECTED_MODEL_ID = "opencv-zoo-yunet-sface"
    const val SELECTED_MODEL_VERSION = "yunet-2023mar+sface-2021dec"
    const val DETECTOR_MODEL_FILE = "face_detection_yunet_2023mar.onnx"
    const val RECOGNIZER_MODEL_FILE = "face_recognition_sface_2021dec.onnx"
    const val RECOGNIZER_EMBEDDING_DIMENSION = 128
    const val MODEL_ASSETS_PACKAGED_BY_BUILD = true
    const val RECOGNITION_ENABLED = true
    val availability = FaceModelAvailability.READY_FOR_VALIDATION
}

/**
 * Offline OpenCV Zoo YuNet + SFace implementation.
 * The ONNX files are checksum-verified and copied from APK assets to private app storage.
 */
class OpenCvYuNetSFaceEmbeddingModel(context: Context) : FaceEmbeddingModel {
    override val modelId: String = FaceRecognitionModelStatus.SELECTED_MODEL_ID
    override val modelVersion: String = FaceRecognitionModelStatus.SELECTED_MODEL_VERSION
    override val embeddingDimension: Int = FaceRecognitionModelStatus.RECOGNIZER_EMBEDDING_DIMENSION

    private val appContext = context.applicationContext
    private val inferenceLock = Any()
    @Volatile private var detector: FaceDetectorYN? = null
    @Volatile private var recognizer: FaceRecognizerSF? = null
    @Volatile var lastDiagnostic: String = "Face model has not been initialized."
        private set

    override suspend fun createEmbedding(faceImage: Bitmap): FloatArray? =
        withContext(Dispatchers.Default) {
            if (faceImage.isRecycled || faceImage.width < 40 || faceImage.height < 40) {
                lastDiagnostic = "Face crop is too small or has already been released."
                return@withContext null
            }
            synchronized(inferenceLock) {
                try {
                    inferSingleFace(faceImage)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    lastDiagnostic = "OpenCV inference error: ${error.localizedMessage ?: error.javaClass.simpleName}"
                    null
                }
            }
        }

    private fun inferSingleFace(bitmap: Bitmap): FloatArray? {
        if (!OpenCVLoader.initLocal()) {
            lastDiagnostic = "OpenCV native runtime could not be initialized on this Android device."
            return null
        }
        val models = ensureModelFiles() ?: run {
            lastDiagnostic = "YuNet/SFace ONNX model assets are missing or failed checksum verification. Rebuild APK with network access."
            return null
        }
        val yunet = detector ?: FaceDetectorYN.create(
            models.first.absolutePath,
            "",
            Size(320.0, 320.0),
            0.75f,
            0.30f,
            5000
        ).also { detector = it }
        val sface = recognizer ?: FaceRecognizerSF.create(
            models.second.absolutePath,
            ""
        ).also { recognizer = it }

        val rgba = Mat()
        val bgr = Mat()
        val faces = Mat()
        val aligned = Mat()
        val feature = Mat()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            yunet.setInputSize(Size(bgr.cols().toDouble(), bgr.rows().toDouble()))
            yunet.detect(bgr, faces)

            // Multiple/no faces are not a usable enrollment probe.
            if (faces.rows() != 1 || faces.cols() < 15) {
                lastDiagnostic = when {
                    faces.rows() == 0 -> "YuNet could not detect a clear face in the cropped image. Use a larger, front-facing, well-lit face."
                    faces.rows() > 1 -> "YuNet found multiple faces in one crop. Move closer or use a tighter single-face crop."
                    else -> "YuNet returned an invalid face landmark result."
                }
                return null
            }
            val faceRow = faces.row(0).colRange(0, 14)
            try {
                sface.alignCrop(bgr, faceRow, aligned)
            } finally {
                faceRow.release()
            }
            sface.feature(aligned, feature)
            if (feature.total() != embeddingDimension.toLong()) {
                lastDiagnostic = "SFace returned an unexpected embedding size."
                return null
            }
            val embedding = FloatArray(embeddingDimension)
            val read = feature.get(0, 0, embedding)
            if (read <= 0 || embedding.any { !it.isFinite() }) {
                lastDiagnostic = "SFace returned an invalid identity embedding."
                return null
            }
            var normSquared = 0.0
            embedding.forEach { normSquared += it.toDouble() * it.toDouble() }
            if (!normSquared.isFinite() || normSquared <= 1e-12) {
                lastDiagnostic = "SFace identity embedding had zero or invalid magnitude."
                return null
            }
            lastDiagnostic = "YuNet detected one face and SFace created a valid 128-value embedding."
            return embedding
        } finally {
            rgba.release()
            bgr.release()
            faces.release()
            aligned.release()
            feature.release()
        }
    }

    private fun ensureModelFiles(): Pair<File, File>? {
        val dir = File(appContext.filesDir, "face_models").apply { mkdirs() }
        val yunet = copyVerifiedAsset(
            FaceRecognitionModelStatus.DETECTOR_MODEL_FILE,
            "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
            dir
        ) ?: return null
        val sface = copyVerifiedAsset(
            FaceRecognitionModelStatus.RECOGNIZER_MODEL_FILE,
            "0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79",
            dir
        ) ?: return null
        return yunet to sface
    }

    private fun copyVerifiedAsset(fileName: String, expectedSha256: String, directory: File): File? {
        val destination = File(directory, fileName)
        fun digest(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    md.update(buffer, 0, count)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        if (destination.isFile && runCatching { digest(destination) }.getOrNull() == expectedSha256) {
            return destination
        }
        destination.delete()
        return runCatching {
            appContext.assets.open("face_models/$fileName").use { input ->
                destination.outputStream().use { output -> input.copyTo(output) }
            }
            if (digest(destination) != expectedSha256) {
                destination.delete()
                null
            } else destination
        }.getOrNull()
    }
}
