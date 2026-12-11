package com.aljaffar.attendance

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.PushbackReader

/**
 * Excel-compatible UTF-8 CSV interchange. This is CSV, not a native XLSX workbook.
 * Columns: registration_no,student_name,father_name,b_form,class,mobile
 */
object StudentCsv {
    private val headers = listOf("registration_no", "student_name", "father_name", "b_form", "class", "mobile")

    fun write(students: List<Student>, output: OutputStream) {
        OutputStreamWriter(output, Charsets.UTF_8).use { writer ->
            writer.write("\uFEFF")
            writer.write(headers.joinToString(",") { quote(it) })
            writer.write("\r\n")
            students.forEach { student ->
                val row = listOf(student.reg, student.name, student.father, student.bform, student.grade, student.phone)
                writer.write(row.joinToString(",") { quote(safeSpreadsheetText(it)) })
                writer.write("\r\n")
            }
            writer.flush()
        }
    }

    fun read(input: InputStream): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val reader = PushbackReader(BufferedReader(InputStreamReader(input, Charsets.UTF_8)), 1)
        reader.use {
            var row = mutableListOf<String>()
            var cell = StringBuilder()
            var quoted = false
            var afterQuote = false
            var firstCharacter = true
            var totalCharacters = 0
            fun finishCell() {
                require(row.size < 32) { "CSV contains too many columns." }
                row.add(cell.toString())
                cell = StringBuilder()
                afterQuote = false
            }
            fun finishRow() {
                finishCell()
                if (row.any { value -> value.isNotBlank() }) {
                    require(rows.size < 10001) { "CSV exceeds the 10,000-row import limit." }
                    rows.add(row.toList())
                }
                row = mutableListOf()
            }
            while (true) {
                val value = reader.read()
                if (value < 0) break
                totalCharacters++
                require(totalCharacters <= 12 * 1024 * 1024) { "CSV file is too large." }
                val ch = value.toChar()
                if (firstCharacter) {
                    firstCharacter = false
                    if (ch == '\uFEFF') continue
                }
                if (quoted) {
                    if (ch == '"') {
                        val next = reader.read()
                        if (next == '"'.code) {
                            cell.append('"')
                            totalCharacters++
                        } else {
                            quoted = false
                            afterQuote = true
                            if (next >= 0) reader.unread(next)
                        }
                    } else cell.append(ch)
                } else {
                    when {
                        afterQuote && ch == ',' -> finishCell()
                        afterQuote && (ch == '\n' || ch == '\r') -> {
                            if (ch == '\r') {
                                val next = reader.read()
                                if (next >= 0 && next != '\n'.code) reader.unread(next)
                            }
                            finishRow()
                        }
                        afterQuote && ch.isWhitespace() -> Unit
                        afterQuote -> error("CSV contains unexpected characters after a quoted field.")
                        ch == '"' -> {
                            require(cell.isEmpty()) { "CSV quote must begin at the start of a field." }
                            quoted = true
                        }
                        ch == ',' -> finishCell()
                        ch == '\n' || ch == '\r' -> {
                            if (ch == '\r') {
                                val next = reader.read()
                                if (next >= 0 && next != '\n'.code) reader.unread(next)
                            }
                            finishRow()
                        }
                        else -> cell.append(ch)
                    }
                }
                require(cell.length <= 10000) { "CSV contains a field that is too large." }
            }
            require(!quoted) { "CSV contains an unterminated quoted field." }
            if (cell.isNotEmpty() || row.isNotEmpty() || afterQuote) finishRow()
        }
        if (rows.isEmpty()) return emptyList()
        val header = rows.first().map { it.trim().lowercase().filter { ch -> ch.isLetterOrDigit() } }
        fun findHeader(vararg names: String): Int = header.indexOfFirst { it in names }
        val mapping = listOf(
            findHeader("registrationno", "registrationnumber", "regno", "regnumber"),
            findHeader("studentname"),
            findHeader("fathername"),
            findHeader("bform", "bformnumber", "bayform", "bayformnumber"),
            findHeader("class", "classname", "grade"),
            findHeader("mobile", "mobileno", "phone", "phonenumber", "contactnumber")
        )
        require(mapping.all { it >= 0 } && mapping.distinct().size == 6) {
            "CSV must contain Registration No, Student Name, Father Name, B-Form, Class and Mobile/Phone columns."
        }
        return rows.drop(1).map { source -> mapping.map { source.getOrElse(it) { "" } } }
    }

    // CSV opened in spreadsheet apps must not interpret untrusted student text as a formula.
    private fun safeSpreadsheetText(value: String): String {
        val firstMeaningful = value.firstOrNull { it != ' ' && it != '\\t' && it != '\\r' && it != '\\n' }
        return if (value.firstOrNull() == '\\t' || value.firstOrNull() == '\\r' ||
            firstMeaningful == '=' || firstMeaningful == '+' || firstMeaningful == '-' || firstMeaningful == '@') {
            "'" + value
        } else value
    }

    private fun quote(value: String): String = "\"" + value.replace("\"", "\"\"") + "\""
}
