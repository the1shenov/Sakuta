package com.the1shenov.sakuta.importing

import org.apache.poi.hssf.record.DateWindow1904Record
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Generates synthetic BIFF8 (.xls) and OOXML (.xlsx) workbooks for T03, T06, and S1 limit tests.
 */
object SyntheticSpreadsheetBuilder {

    sealed interface SpecCell {
        data object Empty : SpecCell
        data class Str(val value: String) : SpecCell
        data class Num(val value: Double) : SpecCell
        data class Formula(val formula: String) : SpecCell
    }

    data class SpecSheet(
        val name: String,
        val rows: List<List<SpecCell>>,
    )

    fun buildXlsBiff8(
        sheets: List<SpecSheet>,
        isDate1904: Boolean = false,
    ): ByteArray {
        val wb = HSSFWorkbook()
        if (isDate1904) {
            val rec = wb.internalWorkbook.findFirstRecordBySid(DateWindow1904Record.sid) as? DateWindow1904Record
            rec?.windowing = 1
        }
        wb.use {
            for (specSheet in sheets) {
                val sheet = wb.createSheet(specSheet.name)
                specSheet.rows.forEachIndexed { rIdx, specRow ->
                    val row = sheet.createRow(rIdx)
                    specRow.forEachIndexed { cIdx, specCell ->
                        when (specCell) {
                            SpecCell.Empty -> Unit
                            is SpecCell.Str -> row.createCell(cIdx).setCellValue(specCell.value)
                            is SpecCell.Num -> row.createCell(cIdx).setCellValue(specCell.value)
                            is SpecCell.Formula -> row.createCell(cIdx).cellFormula = specCell.formula
                        }
                    }
                }
            }
            val out = ByteArrayOutputStream()
            wb.write(out)
            return out.toByteArray()
        }
    }

    fun buildXlsx(
        sheets: List<SpecSheet>,
        isDate1904: Boolean = false,
        extraEntries: Map<String, ByteArray> = emptyMap(),
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            writeZipEntry(
                zos,
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""".trimIndent(),
            )

            val sheetTags = sheets.mapIndexed { idx, s ->
                """<sheet name="${escapeXml(s.name)}" sheetId="${idx + 1}" r:id="rId${idx + 1}"/>"""
            }.joinToString("")
            val dateAttr = if (isDate1904) """ date1904="1"""" else ""
            writeZipEntry(
                zos,
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                          xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <workbookPr$dateAttr/>
                  <sheets>$sheetTags</sheets>
                </workbook>""".trimIndent(),
            )

            val relTags = sheets.mapIndexed { idx, _ ->
                """<Relationship Id="rId${idx + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${idx + 1}.xml"/>"""
            }.joinToString("")
            writeZipEntry(
                zos,
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  $relTags
                </Relationships>""".trimIndent(),
            )

            sheets.forEachIndexed { sIdx, sheet ->
                val sb = StringBuilder(4096)
                sb.append("""<?xml version="1.0" encoding="UTF-8"?>""")
                sb.append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
                sheet.rows.forEachIndexed { rIdx, row ->
                    val rNum = rIdx + 1
                    sb.append("""<row r="$rNum">""")
                    row.forEachIndexed { cIdx, cell ->
                        val ref = "${colLetter(cIdx)}$rNum"
                        when (cell) {
                            SpecCell.Empty -> Unit
                            is SpecCell.Str -> {
                                sb.append("""<c r="$ref" t="inlineStr"><is><t>${escapeXml(cell.value)}</t></is></c>""")
                            }
                            is SpecCell.Num -> {
                                sb.append("""<c r="$ref"><v>${cell.value}</v></c>""")
                            }
                            is SpecCell.Formula -> {
                                sb.append("""<c r="$ref"><f>${escapeXml(cell.formula)}</f><v>0</v></c>""")
                            }
                        }
                    }
                    sb.append("</row>")
                }
                sb.append("</sheetData></worksheet>")
                writeZipEntry(zos, "xl/worksheets/sheet${sIdx + 1}.xml", sb.toString())
            }

            for ((path, data) in extraEntries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun writeZipEntry(zos: ZipOutputStream, name: String, text: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(text.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
    }

    private fun colLetter(index0Based: Int): String {
        var n = index0Based
        val sb = StringBuilder()
        while (n >= 0) {
            sb.append(('A'.code + (n % 26)).toChar())
            n = (n / 26) - 1
        }
        return sb.reverse().toString()
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
}
