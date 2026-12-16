package com.aljaffar.attendance

import kotlin.math.sqrt

/**
 * Compares face embeddings produced by a real face-embedding model.
 *
 * ML Kit Face Detection only locates faces; it does not produce identity embeddings.
 * This matcher consumes real SFace vectors from the on-device YuNet/SFace adapter.
 * The default cosine cutoff follows OpenCV's published SFace reference threshold (0.363); this is a starting point, not a child-age validation or a guarantee against false matches.
 * Each workflow must apply its own safety gate: manual review for photo suggestions and repeated high-confidence matches for live CCTV attendance.
 */
data class FaceTemplate(
    val studentId: Long,
    val embedding: FloatArray,
    val consentRecorded: Boolean
)

data class FaceMatchResult(
    val studentId: Long?,
    val confidence: Float,
    val status: MatchStatus
)

enum class MatchStatus {
    MATCHED,
    UNKNOWN,
    AMBIGUOUS,
    NO_CONSENT,
    INVALID_EMBEDDING
}

class FaceEmbeddingMatcher(
    private val minimumSimilarity: Float = 0.363f,
    private val minimumMargin: Float = 0.08f
) {
    init {
        require(minimumSimilarity.isFinite() && minimumSimilarity in -1f..1f)
        require(minimumMargin.isFinite() && minimumMargin >= 0f)
    }

    fun match(
        probe: FloatArray,
        templates: List<FaceTemplate>
    ): FaceMatchResult {
        if (probe.isEmpty() || probe.any { !it.isFinite() } || norm(probe) == 0f) {
            return FaceMatchResult(null, 0f, MatchStatus.INVALID_EMBEDDING)
        }

        val eligible = templates.filter { it.consentRecorded && it.studentId > 0 }
        if (eligible.isEmpty()) return FaceMatchResult(null, 0f, MatchStatus.NO_CONSENT)

        // Multiple enrolled samples for one student must not create false ambiguity.
        val scores = eligible.mapNotNull { template ->
            if (template.embedding.size != probe.size ||
                template.embedding.isEmpty() ||
                template.embedding.any { !it.isFinite() } ||
                norm(template.embedding) == 0f
            ) null else template.studentId to cosine(probe, template.embedding)
        }.groupBy { it.first }
            .map { (studentId, samples) -> studentId to samples.maxOf { it.second } }
            .sortedByDescending { it.second }

        if (scores.isEmpty()) return FaceMatchResult(null, 0f, MatchStatus.INVALID_EMBEDDING)
        val best = scores.first()
        val secondScore = scores.getOrNull(1)?.second ?: -1f

        if (best.second < minimumSimilarity) {
            return FaceMatchResult(null, best.second, MatchStatus.UNKNOWN)
        }
        if (best.second - secondScore < minimumMargin) {
            return FaceMatchResult(null, best.second, MatchStatus.AMBIGUOUS)
        }
        return FaceMatchResult(best.first, best.second, MatchStatus.MATCHED)
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0
        for (i in a.indices) dot += a[i].toDouble() * b[i].toDouble()
        return (dot / (norm(a).toDouble() * norm(b).toDouble())).coerceIn(-1.0, 1.0).toFloat()
    }

    private fun norm(values: FloatArray): Float {
        var sum = 0.0
        values.forEach { sum += it.toDouble() * it.toDouble() }
        return sqrt(sum).toFloat()
    }
}
