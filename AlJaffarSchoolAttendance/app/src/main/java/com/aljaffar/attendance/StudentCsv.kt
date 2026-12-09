package com.aljaffar.attendance

import java.io.BufferedReader
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter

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
                writer.write(row.joinToString(",") { quote(it) })
                writer.write("\r\n")
            }
            writer.flush()
        }
    }

    fun read(input: InputStream): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        BufferedReader(input.reader(Charsets.UTF_8)).use { reader ->
            var line: String?
            var first = true
            while (reader.readLine().also { line = it } != null) {
                var current = line ?: continue
                if (first) { current = current.removePrefix("\uFEFF"); first = false }
                if (current.isBlank()) continue
                rows.add(parseLine(current))
            }
        }
        if (rows.isEmpty()) return emptyList()
        val normalized = rows.first().map { it.trim().lowercase() }
        val hasHeader = normalized.contains("student_name") || normalized.contains("name")
        return if (hasHeader) rows.drop(1) else rows
    }

    private fun quote(value: String): String = "\"" + value.replace("\"", "\"\"") + "\""

    private fun parseLine(line: String): List<String> {
        val cells = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' && quoted && i + 1 < line.length && line[i + 1] == '"' -> { cell.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { cells.add(cell.toString()); cell.setLength(0) }
                else -> cell.append(c)
            }
            i++
        }
        cells.add(cell.toString())
        return cells
    }
}
