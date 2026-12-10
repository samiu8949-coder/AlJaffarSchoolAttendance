package com.aljaffar.attendance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudentXlsxReviewTest {
    @Test fun acceptsValidRowsAndTrimsWhitespace() {
        val review = StudentXlsx.review(
            listOf(listOf(" AJ-001 ", " Ali ", " Father ", " 12345 ", " Class 1 ", " 03000000000 "))
        )
        assertEquals(1, review.totalRows)
        assertEquals(1, review.validRows.size)
        assertEquals(listOf("AJ-001", "Ali", "Father", "12345", "Class 1", "03000000000"), review.validRows.single())
        assertTrue(review.invalidRows.isEmpty())
    }

    @Test fun rejectsMissingStudentNameAndClass() {
        val review = StudentXlsx.review(
            listOf(
                listOf("AJ-001", "", "Father", "", "Class 1", ""),
                listOf("AJ-002", "Student", "Father", "", "", "")
            )
        )
        assertEquals(2, review.invalidRows.size)
        assertTrue(review.invalidRows[0].second.contains("name"))
        assertTrue(review.invalidRows[1].second.contains("Class"))
    }

    @Test fun rejectsDuplicateRegistrationNumbersWithinFileCaseInsensitively() {
        val review = StudentXlsx.review(
            listOf(
                listOf("AJ-001", "Student One", "", "", "Class 1", ""),
                listOf("aj-001", "Student Two", "", "", "Class 1", "")
            )
        )
        assertEquals(1, review.validRows.size)
        assertEquals("Duplicate registration number in this file.", review.invalidRows.single().second)
        assertEquals(3, review.invalidRows.single().first)
    }

    @Test fun rejectsExistingRegistrationAndBFormNumbers() {
        val review = StudentXlsx.review(
            listOf(
                listOf("AJ-001", "Student One", "", "", "Class 1", ""),
                listOf("AJ-002", "Student Two", "", "12345", "Class 1", "")
            ),
            existingRegistrations = setOf("aj-001"),
            existingBforms = setOf("12345")
        )
        assertEquals(2, review.invalidRows.size)
        assertTrue(review.invalidRows[0].second.contains("Registration"))
        assertTrue(review.invalidRows[1].second.contains("B-Form"))
    }

    @Test fun rejectsDuplicateBFormsWithinFile() {
        val review = StudentXlsx.review(
            listOf(
                listOf("AJ-001", "Student One", "", "12345", "Class 1", ""),
                listOf("AJ-002", "Student Two", "", "12345", "Class 2", "")
            )
        )
        assertEquals(1, review.validRows.size)
        assertTrue(review.invalidRows.single().second.contains("Duplicate B-Form"))
    }

    @Test fun permitsOptionalRegistrationAndBFormButStillRequiresNameAndClass() {
        val review = StudentXlsx.review(listOf(listOf("", "Student", "", "", "Prep", "")))
        assertEquals(1, review.validRows.size)
        assertTrue(review.invalidRows.isEmpty())
    }
}
