package com.aljaffar.attendance

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class StudentImportReview(val validRows: List<List<String>>, val invalidRows: List<Pair<Int, String>>) {
    val totalRows: Int get() = validRows.size + invalidRows.size
}

object StudentXlsx {
    private val headers = listOf("Registration No", "Student Name", "Father Name", "B-Form", "Class", "Mobile")

    fun write(students: List<Student>, output: OutputStream) {
        ZipOutputStream(output).use { zip ->
            fun entry(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""")
            entry("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            entry("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Students" sheetId="1" r:id="rId1"/></sheets></workbook>""")
            entry("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
            val rows = mutableListOf(headers)
            students.forEach { rows.add(listOf(it.reg,it.name,it.father,it.bform,it.grade,it.phone)) }
            val sheet = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
                rows.forEachIndexed { index, row ->
                    append("<row r=\"").append(index + 1).append("\">")
                    row.forEachIndexed { col, value ->
                        val ref = columnName(col + 1) + (index + 1)
                        append("<c r=\"").append(ref).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                        append(escape(value))
                        append("</t></is></c>")
                    }
                    append("</row>")
                }
                append("</sheetData></worksheet>")
            }
            entry("xl/worksheets/sheet1.xml", sheet)
        }
    }

    fun read(input: InputStream): List<List<String>> {
        val files = mutableMapOf<String, ByteArray>()
        var expandedBytes = 0L
        var entryCount = 0
        ZipInputStream(input).use { zip ->
            var item = zip.nextEntry
            while (item != null) {
                entryCount++
                require(entryCount <= 100) { "Excel workbook contains too many ZIP entries." }
                if (!item.isDirectory) {
                    val keep = item.name == "xl/worksheets/sheet1.xml" || item.name == "xl/sharedStrings.xml"
                    val limit = if (item.name == "xl/worksheets/sheet1.xml") 8 * 1024 * 1024 else 5 * 1024 * 1024
                    val buffer = ByteArray(8192)
                    val output = if (keep) java.io.ByteArrayOutputStream() else null
                    var entryBytes = 0
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        expandedBytes += count
                        entryBytes += count
                        require(expandedBytes <= 12L * 1024 * 1024) { "Excel workbook is too large after decompression." }
                        if (keep) {
                            require(entryBytes <= limit) { "Excel worksheet/shared strings are too large." }
                            output!!.write(buffer, 0, count)
                        }
                    }
                    if (keep) {
                        require(files.put(item.name, output!!.toByteArray()) == null) {
                            "Excel workbook contains a duplicate worksheet or shared-strings entry."
                        }
                    }
                }
                zip.closeEntry()
                item = zip.nextEntry
            }
        }
        val sheet = files["xl/worksheets/sheet1.xml"] ?: error("Invalid Excel workbook: first worksheet not found.")
        val shared = files["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) } ?: emptyList()
        val parser = Xml.newPullParser()
        parser.setInput(sheet.inputStream(), "UTF-8")
        val result = mutableListOf<List<String>>()
        var row = MutableList(32) { "" }
        var cellType = ""
        var cellText = StringBuilder()
        var inValue = false
        var column = -1
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> row = MutableList(32) { "" }
                    "c" -> {
                        cellType = parser.getAttributeValue(null, "t") ?: ""
                        val ref = parser.getAttributeValue(null, "r") ?: ""
                        val letters = ref.takeWhile { it.isLetter() }
                        column = if (letters.isEmpty()) -1 else letters.fold(0) { acc, ch ->
                            acc * 26 + (ch.uppercaseChar() - 'A' + 1)
                        } - 1
                        require(column in 0..31) { "Excel worksheet contains an invalid or unsupported column reference." }
                        cellText = StringBuilder()
                    }
                    "v", "t" -> inValue = true
                }
                XmlPullParser.TEXT -> if (inValue) cellText.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "v", "t" -> inValue = false
                    "c" -> if (column in 0..31) {
                        val raw = cellText.toString()
                        row[column] = if (cellType == "s") {
                            shared.getOrNull(raw.toIntOrNull() ?: -1)
                                ?: error("Excel workbook refers to a missing shared string.")
                        } else raw
                    }
                    "row" -> if (result.isEmpty() || row.any { it.isNotBlank() }) {
                        require(result.size < 10001) { "Excel file exceeds the 10,000-row import limit." }
                        result.add(row.toList())
                    }
                }
            }
            event = parser.next()
        }
        if (result.isEmpty()) error("No student rows found in Excel file.")
        val header = result.first().map { it.trim().lowercase().filter { ch -> ch.isLetterOrDigit() } }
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
            "Excel must contain Registration No, Student Name, Father Name, B-Form, Class and Mobile/Phone columns."
        }
        return result.drop(1).map { source -> mapping.map { source.getOrElse(it) { "" } } }
    }

    fun review(rows: List<List<String>>, existingRegistrations: Set<String> = emptySet(), existingBforms: Set<String> = emptySet()): StudentImportReview {
        val valid = mutableListOf<List<String>>()
        val invalid = mutableListOf<Pair<Int, String>>()
        val schoolRegistrations = existingRegistrations.map { it.trim().uppercase(java.util.Locale.US) }.filter { it.isNotBlank() }.toSet()
        val schoolBforms = existingBforms.map { it.trim().uppercase(java.util.Locale.US) }.filter { it.isNotBlank() }.toSet()
        val fileRegistrations = mutableSetOf<String>()
        val fileBforms = mutableSetOf<String>()
        rows.forEachIndexed { index, source ->
            val rowNumber = index + 2
            val row = (source + List((6 - source.size).coerceAtLeast(0)) { "" }).take(6).map { it.trim() }
            val registration = row[0].uppercase(java.util.Locale.US)
            val bform = row[3].uppercase(java.util.Locale.US)
            val reason = when {
                row[1].isBlank() -> "Student name is missing."
                row[1].length > 200 -> "Student name exceeds 200 characters."
                row[2].length > 200 -> "Father name exceeds 200 characters."
                row[4].isBlank() -> "Class is missing."
                row[4].length > 80 -> "Class exceeds 80 characters."
                registration.isNotBlank() && !registration.matches(Regex("[A-Z0-9_-]{1,100}")) -> "Registration number contains unsupported characters or is too long."
                bform.length > 32 -> "B-Form exceeds 32 characters."
                row[5].length > 32 -> "Mobile number exceeds 32 characters."
                registration.isNotBlank() && registration in schoolRegistrations -> "Registration number already exists in school records."
                registration.isNotBlank() && registration in fileRegistrations -> "Duplicate registration number in this file."
                bform.isNotBlank() && bform in schoolBforms -> "B-Form already exists in school records."
                bform.isNotBlank() && bform in fileBforms -> "Duplicate B-Form number in this file."
                else -> null
            }
            if (reason == null) {
                valid.add(row)
                if (registration.isNotBlank()) fileRegistrations.add(registration)
                if (bform.isNotBlank()) fileBforms.add(bform)
            } else invalid.add(rowNumber to reason)
        }
        return StudentImportReview(valid, invalid)
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val parser = Xml.newPullParser()
        parser.setInput(bytes.inputStream(), "UTF-8")
        val values = mutableListOf<String>()
        var current = StringBuilder()
        var inItem = false
        var inText = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "si" -> { current = StringBuilder(); inItem = true }
                    "t" -> if (inItem) inText = true
                }
                XmlPullParser.TEXT -> if (inText) current.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> inText = false
                    "si" -> { values.add(current.toString()); inItem = false }
                }
            }
            event = parser.next()
        }
        return values
    }
    private fun columnName(number: Int): String {
        var n = number
        var out = ""
        while (n > 0) { val rem = (n - 1) % 26; out = ('A'.code + rem).toChar() + out; n = (n - 1) / 26 }
        return out
    }
    private fun escape(value: String): String {
        val clean = buildString {
            var index = 0
            while (index < value.length) {
                val codePoint = value.codePointAt(index)
                if (codePoint == 0x9 || codePoint == 0xA || codePoint == 0xD ||
                    codePoint in 0x20..0xD7FF || codePoint in 0xE000..0xFFFD ||
                    codePoint in 0x10000..0x10FFFF) appendCodePoint(codePoint)
                index += Character.charCount(codePoint)
            }
        }
        return clean.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
    }
}
