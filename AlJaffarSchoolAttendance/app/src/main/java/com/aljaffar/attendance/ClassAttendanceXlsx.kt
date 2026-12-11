package com.aljaffar.attendance

import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ClassAttendanceXlsx {
    fun write(rows: List<ClassAttendanceSummary>, fromDay: String, toDay: String, output: OutputStream) {
        ZipOutputStream(output).use { zip ->
            fun entry(name: String, body: String) { zip.putNextEntry(ZipEntry(name)); zip.write(body.toByteArray(Charsets.UTF_8)); zip.closeEntry() }
            entry("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""")
            entry("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            entry("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Class Summary" sheetId="1" r:id="rId1"/></sheets></workbook>""")
            entry("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
            val data = mutableListOf(listOf("From",fromDay),listOf("To",toDay),emptyList(),listOf("Class","Active Students","Students Marked","Present Records","Late Records","Absent Records","Attendance %"))
            rows.forEach { data.add(listOf(it.grade,it.totalStudents.toString(),it.markedStudents.toString(),it.present.toString(),it.late.toString(),it.absent.toString(),String.format(Locale.US,"%.1f",it.rate))) }
            val sheet=buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
                data.forEachIndexed { ri,row -> append("<row r=\"").append(ri+1).append("\">"); row.forEachIndexed { ci,v -> append("<c r=\"").append(col(ci+1)).append(ri+1).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">").append(escape(v)).append("</t></is></c>") }; append("</row>") }
                append("</sheetData></worksheet>")
            }
            entry("xl/worksheets/sheet1.xml",sheet)
        }
    }
    private fun col(number:Int):String { var n=number; var out=""; while(n>0){val r=(n-1)%26;out=('A'.code+r).toChar()+out;n=(n-1)/26};return out }
    private fun escape(value:String):String {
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
        return clean.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;")
    }
}
