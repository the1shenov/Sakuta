package com.the1shenov.sakuta.importing

import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecCell.Str
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class S42ParsingTest {
    private val meta = listOf("Счёт", "Тест", "Валюта", "KGS")
    private val names = listOf("Дата", "Контрагент", "Дебет", "Кредит", "Операция", "ID")
    private val debit = listOf("31.01.2026", "Транспорт", "17,00", "", "Поездка", "0007")
    private val refund = listOf("01.02.2026", "Транспорт", "", "+5.09", "Частичный возврат", "1.2E+10")
    private val table = listOf(meta, names, debit, refund)

    private fun html(rows: List<List<String>> = table): ByteArray = rows.joinToString(
        separator = "", prefix = "<!DOCTYPE html><html><body><table>", postfix = "</table></body></html>",
    ) { row -> row.joinToString("", "<tr>", "</tr>") { "<td>$it</td>" } }.toByteArray()

    private fun xml(rows: List<List<String>> = table): ByteArray {
        val ss = "urn:schemas-microsoft-com:office:spreadsheet"
        return rows.joinToString(
            separator = "",
            prefix = """<Workbook xmlns="$ss" xmlns:ss="$ss"><Worksheet ss:Name="Тест"><Table>""",
            postfix = "</Table></Worksheet></Workbook>",
        ) { row ->
            row.joinToString("", "<Row>", "</Row>") { """<Cell><Data ss:Type="String">$it</Data></Cell>""" }
        }.toByteArray()
    }

    private fun workbook(rows: List<List<String>> = table) = listOf(
        SpecSheet("Тест", rows.map { row -> row.map { Str(it) } }),
    )

    private fun fails(bytes: ByteArray, limits: ImportLimits = ImportLimits()): ImportFailureException =
        assertThrows(ImportFailureException::class.java) { MbankStatementParser.parse(bytes, limits) }

    @Test
    fun allFourFormatsPreserveDirectionIdsMultiplicityAndLastRow() {
        val rows = listOf(meta, names, debit, debit.dropLast(1), debit.dropLast(1), refund)
        for ((format, input) in listOf(
            SpreadsheetFormat.HTML to html(rows),
            SpreadsheetFormat.SPREADSHEET_ML to xml(rows),
            SpreadsheetFormat.XLS_BIFF8 to SyntheticSpreadsheetBuilder.buildXlsBiff8(workbook(rows)),
            SpreadsheetFormat.XLSX to SyntheticSpreadsheetBuilder.buildXlsx(workbook(rows)),
        )) {
            val statement = MbankStatementParser.parse(input.inputStream())
            assertEquals(format, statement.format)
            assertEquals(listOf(-1700L, -1700L, -1700L, 509L), statement.rows.map { it.signedMinor })
            assertEquals("0007", statement.rows.first().reliableBankId)
            assertNull(statement.rows.last().reliableBankId)
            assertEquals("Частичный возврат", statement.rows.last().operationText)
            assertEquals(6, statement.rows.last().rowNumber1Based)
            assertEquals("Тест", statement.accountHint)
        }
    }

    @Test
    fun onlyExplicitPostingDatesAreKnownAndSectionsRevalidateAccountAndCurrency() {
        val dual = listOf(meta, names + "Дата проведения", debit + "01.02.2026")
        val second = listOf(meta, listOf("Дата проведения") + names.drop(1), refund)
        val rows = MbankStatementParser.parse(html(dual + second)).rows
        assertEquals(LocalDate.of(2026, 1, 31), rows.first().date)
        assertEquals(LocalDate.of(2026, 2, 1), rows.first().postedOn)
        assertFalse(rows.first().usedPostingDate)
        assertTrue(rows.last().usedPostingDate)
        assertEquals(2, rows.last().section)
        assertNull(MbankStatementParser.parse(html()).rows.first().postedOn)
        fails(html(dual + listOf(names, debit)))
        fails(html(table + listOf(listOf("Счёт", "Другой", "Валюта", "KGS"), names, debit)))
        fails(html(table + listOf(meta.dropLast(1) + "usd", names, debit)))
        fails(html(listOf(meta, names + "Валюта", debit + "")))
    }

    @Test
    fun strictMoneyAndTotalsAreCheckedSeparately() {
        val rows = listOf(
            meta, listOf("Начальный остаток", "−5"),
            names, debit.map { if (it == "17,00") "−1&nbsp;250,50" else it }, refund,
            listOf("Итого", "", "1250,50", "5,09"), listOf("Конечный остаток", "-1 250,41"),
        )
        val statement = MbankStatementParser.parse(html(rows))
        assertEquals(-125050L, statement.rows.first().signedMinor)
        assertEquals(125050L, statement.declaredDebitMinor)
        assertEquals(509L, statement.declaredCreditMinor)
        assertEquals(true, statement.arithmeticValid)
        for (value in listOf("1250,50", "5,09", "-1 250,41")) {
            val changed = String(html(rows)).replace(value, "7")
            assertEquals(false, MbankStatementParser.parse(changed.toByteArray()).arithmeticValid)
        }
        for (bad in listOf("17,001", "0", "", "--1", "1 2 3", "1.1.2", "1e20", "92233720368547758,08")) {
            val err = fails(html(table + listOf(debit.map { if (it == "17,00") bad else it })))
            assertEquals(5, err.rowNumber1Based)
        }
        fails(html(table + listOf(debit.map { if (it == "17,00") "92233720368547758,07" else it })))
        fails(html(table + listOf(refund.map { if (it == "+5.09") "-5.09" else it })))
    }

    @Test
    fun rejectsUnsafeMarkupUnknownFormatsAndSilentLoss() {
        assertTrue(fails("%PDF-1.7".toByteArray()).reason.contains("PDF"))
        assertTrue(fails("Дата;Дебет;Кредит".toByteArray()).reason.contains("CSV"))
        fails(byteArrayOf())
        fails(xml(listOf(meta, names)))
        fails(html(listOf(meta, names.dropLast(2), debit)))
        fails(html(listOf(meta, debit, names, refund)))
        fails(html(listOf(meta, names, debit, listOf("Итого", "Лишнее", "17", "0"))))
        fails(html(table + listOf(listOf("Итого обороты лишнее", "", "17", "5.09"))))
        fails(html(table + listOf(listOf("31.02.2026", "Лишнее", "17", "", "Итого"))))
        fails(String(html()).replace("Транспорт", "<script>test</script>").toByteArray())
        fails(String(xml()).replaceFirst("<Cell>", """<Cell ss:Formula="=1+1">""").toByteArray())
        val dtd = " ".repeat(9000) + """<!DOCTYPE Workbook [<!ENTITY x SYSTEM "urn:test">]>"""
        val xlsx = SyntheticSpreadsheetBuilder.buildXlsx(workbook())
        fails(rewriteSheet(xlsx) { it.replace("<worksheet ", "$dtd<worksheet ") })
        fails(rewriteSheet(xlsx) { it.replace("B3", "A3") })
        fails(rewriteSheet(xlsx) { it.replace("B3", "B4") })
        fails(rewriteSheet(xlsx) { it.replace("""row r="4"""", """row r="3"""") })
        fails(xlsx.copyOf(xlsx.size - 1))
    }

    @Test
    fun readsNumericAndDateCellsWithoutRoundingMoney() {
        val typed = String(xml())
            .replace("""ss:Type="String">31.01.2026""", """ss:Type="DateTime">2026-01-31T23:59:59.000""")
            .replace("""ss:Type="String">17,00""", """ss:Type="Number">17.010""")
            .replace("""ss:Type="String">0007""", """ss:Type="Number">7""")
        val row = MbankStatementParser.parse(typed.toByteArray()).rows.first()
        assertNull(row.reliableBankId)
        assertEquals(-1701L, row.signedMinor)
        assertEquals(LocalDate.of(2026, 1, 31), row.date)
        fails(typed.replace("17.010", "17.011").toByteArray())
        fails(typed.replace("17.010", "17E+2000000000").toByteArray())
    }

    @Test
    fun limitsAndCooperativeCancellationApplyToAllReaders() {
        for (input in listOf(html(), xml(), SyntheticSpreadsheetBuilder.buildXlsBiff8(workbook()),
            SyntheticSpreadsheetBuilder.buildXlsx(workbook()))) {
            fails(input, ImportLimits(maxTotalCells = 4))
            fails(input, ImportLimits(maxTotalTextLength = 8))
            fails(input, ImportLimits(maxFileBytes = input.size - 1L))
            fails(input, ImportLimits(maxDecompressedBytes = 20))
            var calls = 0
            assertThrows(ImportCancelledException::class.java) {
                MbankStatementParser.parse(input) { ++calls >= 4 }
            }
        }
    }

    private fun rewriteSheet(bytes: ByteArray, transform: (String) -> String): ByteArray {
        val result = ByteArrayOutputStream()
        ZipInputStream(bytes.inputStream()).use { input ->
            ZipOutputStream(result).use { out ->
                while (true) {
                    val path = input.nextEntry?.name ?: break
                    out.putNextEntry(ZipEntry(path))
                    val part = input.readBytes()
                    out.write(if (path.endsWith("sheet1.xml")) transform(String(part)).toByteArray() else part)
                    out.closeEntry()
                }
            }
        }
        return result.toByteArray()
    }
}
