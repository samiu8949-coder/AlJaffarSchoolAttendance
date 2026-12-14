package com.aljaffar.attendance

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object AttendanceXlsx {
    fun write(rows: List<StudentAttendanceSummary>, fromDay: String, toDay: String, output: OutputStream, schoolName:String="AL JAFFAR PUBLIC SCHOOL") {
        ZipOutputStream(output).use { zip ->
            fun entry(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""")
            entry("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            entry("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Attendance Report" sheetId="1" r:id="rId1"/></sheets></workbook>""")
            entry("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
            val data = mutableListOf(listOf("School / Branch", schoolName), listOf("From", fromDay), listOf("To", toDay), emptyList(), listOf("Student Name","Father Name","Class","Present","Late","Absent","Marked Days","Attendance %"))
            rows.forEach { data.add(listOf(it.studentName,it.fatherName,it.grade,it.present.toString(),it.late.toString(),it.absent.toString(),it.markedDays.toString(),String.format(java.util.Locale.US,"%.1f",it.percentage))) }
            val sheet = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
                data.forEachIndexed { ri, row ->
                    append("<row r=\"").append(ri+1).append("\">")
                    row.forEachIndexed { ci, value ->
                        val ref = col(ci+1)+(ri+1)
                        val numericAttendanceCell = ri >= 5 && ci in 3..7 && value.toDoubleOrNull() != null
                        if (numericAttendanceCell) {
                            append("<c r=\"").append(ref).append("\" t=\"n\"><v>")
                            append(value.toDoubleOrNull())
                            append("</v></c>")
                        } else {
                            append("<c r=\"").append(ref).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                            append(escape(value))
                            append("</t></is></c>")
                        }
                    }
                    append("</row>")
                }
                append("</sheetData></worksheet>")
            }
            entry("xl/worksheets/sheet1.xml",sheet)
        }
    }
    private fun col(number:Int):String {
        var n=number
        var out=""
        while(n>0){val rem=(n-1)%26;out=('A'.code+rem).toChar()+out;n=(n-1)/26}
        return out
    }
    private fun escape(value:String)=value.filter { it == '\\t' || it == '\\n' || it == '\\r' || it.code >= 0x20 }.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;")
}
