package com.aljaffar.attendance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FaceEmbeddingMatcherTest {
    private val matcher = FaceEmbeddingMatcher(minimumSimilarity = 0.363f, minimumMargin = 0.08f)

    @Test fun matchesOnlyConsentedStudent() {
        val result = matcher.match(floatArrayOf(1f, 0f), listOf(
            FaceTemplate(7, floatArrayOf(1f, 0f), true),
            FaceTemplate(8, floatArrayOf(0f, 1f), false)
        ))
        assertEquals(MatchStatus.MATCHED, result.status)
        assertEquals(7L, result.studentId)
    }

    @Test fun blocksWhenNoConsentExists() {
        val result = matcher.match(floatArrayOf(1f, 0f), listOf(FaceTemplate(7, floatArrayOf(1f, 0f), false)))
        assertEquals(MatchStatus.NO_CONSENT, result.status)
        assertNull(result.studentId)
    }

    @Test fun rejectsInvalidProbeAndTemplate() {
        assertEquals(MatchStatus.INVALID_EMBEDDING, matcher.match(floatArrayOf(Float.NaN), emptyList()).status)
        assertEquals(MatchStatus.INVALID_EMBEDDING, matcher.match(floatArrayOf(1f, 0f),
            listOf(FaceTemplate(7, floatArrayOf(Float.POSITIVE_INFINITY, 0f), true))).status)
    }

    @Test fun returnsUnknownBelowThreshold() {
        val result = matcher.match(floatArrayOf(1f, 0f), listOf(FaceTemplate(7, floatArrayOf(0f, 1f), true)))
        assertEquals(MatchStatus.UNKNOWN, result.status)
        assertNull(result.studentId)
    }

    @Test fun acceptsCosineScoreAboveOpenCvSFaceReferenceCutoff() {
        val result = matcher.match(floatArrayOf(1f, 0f), listOf(
            FaceTemplate(7, floatArrayOf(0.40f, 0.9165151f), true)
        ))
        assertEquals(MatchStatus.MATCHED, result.status)
        assertEquals(7L, result.studentId)
    }

    @Test fun rejectsCosineScoreBelowOpenCvSFaceReferenceCutoff() {
        val result = matcher.match(floatArrayOf(1f, 0f), listOf(
            FaceTemplate(7, floatArrayOf(0.35f, 0.93675f), true)
        ))
        assertEquals(MatchStatus.UNKNOWN, result.status)
        assertNull(result.studentId)
    }

    @Test fun returnsAmbiguousForTwoSimilarStudents() {
        val result = matcher.match(floatArrayOf(1f, 0f), listOf(
            FaceTemplate(7, floatArrayOf(1f, 0f), true),
            FaceTemplate(8, floatArrayOf(0.999f, 0.04f), true)
        ))
        assertEquals(MatchStatus.AMBIGUOUS, result.status)
        assertNull(result.studentId)
    }

    @Test fun multipleSamplesForOneStudentDoNotCauseAmbiguity() {
        val result = matcher.match(floatArrayOf(1f, 0f), listOf(
            FaceTemplate(7, floatArrayOf(1f, 0f), true),
            FaceTemplate(7, floatArrayOf(0.99f, 0.01f), true),
            FaceTemplate(8, floatArrayOf(0f, 1f), true)
        ))
        assertEquals(MatchStatus.MATCHED, result.status)
        assertEquals(7L, result.studentId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonFiniteThreshold() {
        FaceEmbeddingMatcher(Float.NaN, 0.08f)
    }
}
