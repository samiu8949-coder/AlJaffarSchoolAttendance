package com.aljaffar.attendance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class StudentCsvTest {
    @Test fun mapsReorderedHeadersAndPreservesQuotedCommas() {
        val csv = "mobile,student_name,class,b_form,registration_no,father_name\r\n03000000000,\"Ali, Khan\",Class 1,12345,AJ-001,\"Mr, Khan\"\r\n"
        val rows = StudentCsv.read(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        assertEquals(1, rows.size)
        assertEquals(listOf("AJ-001", "Ali, Khan", "Mr, Khan", "12345", "Class 1", "03000000000"), rows.single())
    }

    @Test fun supportsUtf8BomEscapedQuotesAndMultilineCells() {
        val csv = "\uFEFFregistration_no,student_name,father_name,b_form,class,mobile\nAJ-001,\"Ali \"\"Junior\"\"\nKhan\",Father,,Class 1,03000000000\n"
        val rows = StudentCsv.read(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        assertEquals("Ali \"Junior\"\nKhan", rows.single()[1])
    }

    @Test fun rejectsMissingRequiredHeaders() {
        val csv = "registration_no,student_name,class\nAJ-001,Ali,Class 1\n"
        val error = runCatching { StudentCsv.read(ByteArrayInputStream(csv.toByteArray())) }.exceptionOrNull()
        assertTrue(error?.message?.contains("must contain") == true)
    }

    @Test fun rejectsUnterminatedQuotedField() {
        val csv = "registration_no,student_name,father_name,b_form,class,mobile\nAJ-001,\"Ali,Father,,Class 1,03000000000\n"
        val error = runCatching { StudentCsv.read(ByteArrayInputStream(csv.toByteArray())) }.exceptionOrNull()
        assertTrue(error?.message?.contains("unterminated") == true)
    }
}
