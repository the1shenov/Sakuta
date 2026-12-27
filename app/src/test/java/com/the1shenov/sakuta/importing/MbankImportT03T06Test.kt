package com.the1shenov.sakuta.importing

import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecCell.Empty
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecCell.Formula
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecCell.Num
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecCell.Str
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean

class MbankImportT03T06Test {

    private fun t03Rows(): List<List<SyntheticSpreadsheetBuilder.SpecCell>> = listOf(
        listOf(Str("Выписка по счёту"), Str("MBANK 123456"), Str("Валюта: KGS")),
        listOf(Str("Входящий остаток"), Str("100,00")),
        listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция"), Str("ID")),
        listOf(Str("02.04.2026"), Str("Тулпар"), Str("17,00"), Empty, Str("Оплата проезда"), Str("000123")),
        listOf(Str("03.04.2026"), Str("Перевод от клиента"), Empty, Str("50,02"), Str("Пополнение"), Str("000124")),
        listOf(Str("Исходящий остаток"), Str("133,02")),
    )

    @Test
    fun t03Biff8AndXlsxParseIdenticallyAndOverlapProducesZeroNewRows() {
        val sheet = SpecSheet("Выписка", t03Rows())
        val xlsBytes = SyntheticSpreadsheetBuilder.buildXlsBiff8(listOf(sheet))
        val xlsxBytes = SyntheticSpreadsheetBuilder.buildXlsx(listOf(sheet))

        val xlsStmt = MbankStatementParser.parse(xlsBytes)
        val xlsxStmt = MbankStatementParser.parse(xlsxBytes)

        for (stmt in listOf(xlsStmt, xlsxStmt)) {
            assertEquals("KGS", stmt.currency)
            assertEquals(10000L, stmt.openingBalanceMinor)
            assertEquals(13302L, stmt.closingBalanceMinor)
            assertEquals(1700L, stmt.totalDebitMinor)
            assertEquals(5002L, stmt.totalCreditMinor)
            assertEquals(true, stmt.arithmeticValid)
            assertEquals(2, stmt.rows.size)

            assertEquals(LocalDate.of(2026, 4, 2), stmt.rows[0].date)
            assertEquals(-1700L, stmt.rows[0].signedMinor)
            assertEquals("000123", stmt.rows[0].reliableBankId)

            assertEquals(LocalDate.of(2026, 4, 3), stmt.rows[1].date)
            assertEquals(5002L, stmt.rows[1].signedMinor)
            assertEquals("000124", stmt.rows[1].reliableBankId)
        }

        // Repeat of same format yields 0 new rows.
        assertEquals(0, MbankStatementParser.filterNewRowsForConfirmedOverlap(xlsStmt.rows, xlsStmt.rows).size)
        // Confirmed cross-format overlap (XLS -> XLSX and XLSX -> XLS) yields 0 new rows.
        assertEquals(0, MbankStatementParser.filterNewRowsForConfirmedOverlap(xlsStmt.rows, xlsxStmt.rows).size)
        assertEquals(0, MbankStatementParser.filterNewRowsForConfirmedOverlap(xlsxStmt.rows, xlsStmt.rows).size)
    }

    @Test
    fun t06RejectsUsdAfterKgsTwoDirectionsCorruptFileAndLastRowError() {
        // 1. USD after KGS on second sheet -> rejected with 0 partial results.
        val usdAfterKgs = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(
                SpecSheet("KGS_Sheet", t03Rows()),
                SpecSheet(
                    "USD_Sheet",
                    listOf(
                        listOf(Str("Валюта: USD")),
                        listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция")),
                        listOf(Str("04.04.2026"), Str("Shop"), Str("10,00"), Empty, Str("Покупка")),
                    ),
                ),
            ),
        )
        assertImportFails(usdAfterKgs, expectedSheet = "USD_Sheet", expectedRow = 1)

        // 2. Both Debit and Credit non-zero on same row -> rejected.
        val twoDirections = SyntheticSpreadsheetBuilder.buildXlsBiff8(
            listOf(
                SpecSheet(
                    "Выписка",
                    listOf(
                        listOf(Str("Валюта: KGS")),
                        listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция")),
                        listOf(Str("02.04.2026"), Str("Магазин"), Str("17,00"), Str("5,00"), Str("Спорная строка")),
                    ),
                ),
            ),
        )
        assertImportFails(twoDirections, expectedSheet = "Выписка", expectedRow = 3)

        // 3. Corrupted bytes -> rejected.
        assertImportFails("not-an-excel-file-at-all".toByteArray(), expectedSheet = null, expectedRow = null)

        // 4. Error on the VERY LAST row (missing amount; blank != 0) -> entire import fails.
        val lastRowBroken = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(
                SpecSheet(
                    "Выписка",
                    listOf(
                        listOf(Str("Валюта: KGS")),
                        listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция")),
                        listOf(Str("02.04.2026"), Str("Тулпар"), Str("17,00"), Empty, Str("Поездка")),
                        listOf(Str("03.04.2026"), Str("Сломанная последняя"), Empty, Empty, Str("Нет суммы")),
                    ),
                ),
            ),
        )
        assertImportFails(lastRowBroken, expectedSheet = "Выписка", expectedRow = 4)
    }

    @Test
    fun t06Checks1900And1904ExcelDatesAndLeadingZeroTextIdVsNumericId() {
        // 2026-04-02: serial in 1900 system = 46114; in 1904 system = 44652
        val serial1900 = 46114.0
        val serial1904 = 44652.0
        assertEquals(LocalDate.of(2026, 4, 2), ExcelDateConverter.fromExcelSerial(serial1900, isDate1904 = false))
        assertEquals(LocalDate.of(2026, 4, 2), ExcelDateConverter.fromExcelSerial(serial1904, isDate1904 = true))
        assertNull(ExcelDateConverter.fromExcelSerial(60.0, isDate1904 = false)) // Lotus 1-2-3 fake leap day

        val sheet1900 = SpecSheet(
            "D1900",
            listOf(
                listOf(Str("Валюта: KGS")),
                listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция"), Str("ID")),
                listOf(Num(serial1900), Str("A"), Num(17.0), Empty, Str("Op"), Str("000123")),
                listOf(Num(serial1900), Str("B"), Num(17.0), Empty, Str("Op"), Num(123.0)),
            ),
        )
        val sheet1904 = SpecSheet(
            "D1904",
            listOf(
                listOf(Str("Валюта: KGS")),
                listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция"), Str("ID")),
                listOf(Num(serial1904), Str("A"), Num(17.0), Empty, Str("Op"), Str("000123")),
            ),
        )

        val stmt1900 = MbankStatementParser.parse(SyntheticSpreadsheetBuilder.buildXlsBiff8(listOf(sheet1900), isDate1904 = false))
        assertEquals(LocalDate.of(2026, 4, 2), stmt1900.rows[0].date)
        assertEquals("000123", stmt1900.rows[0].reliableBankId)
        assertNull(stmt1900.rows[1].reliableBankId) // Numeric ID is unreliable!

        val stmt1904 = MbankStatementParser.parse(SyntheticSpreadsheetBuilder.buildXlsx(listOf(sheet1904), isDate1904 = true))
        assertEquals(LocalDate.of(2026, 4, 2), stmt1904.rows[0].date)
        assertEquals("000123", stmt1904.rows[0].reliableBankId)
    }

    @Test
    fun rejectsFormulasMacrosExternalLinksAndSupportsCancellation() {
        val withFormula = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(
                SpecSheet(
                    "Выписка",
                    listOf(
                        listOf(Str("Валюта: KGS")),
                        listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция")),
                        listOf(Str("02.04.2026"), Str("A"), Formula("10+7"), Empty, Str("Op")),
                    ),
                ),
            ),
        )
        assertImportFails(withFormula, expectedSheet = "Выписка", expectedRow = 3)

        val withMacro = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(SpecSheet("Выписка", t03Rows())),
            extraEntries = mapOf("xl/vbaProject.bin" to byteArrayOf(1, 2, 3)),
        )
        assertImportFails(withMacro, expectedSheet = null, expectedRow = null)

        val withExternalLink = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(SpecSheet("Выписка", t03Rows())),
            extraEntries = mapOf("xl/externalLinks/externalLink1.xml" to "<externalLink/>".toByteArray()),
        )
        assertImportFails(withExternalLink, expectedSheet = null, expectedRow = null)

        val cancelled = AtomicBoolean(true)
        try {
            MbankStatementParser.parse(
                SyntheticSpreadsheetBuilder.buildXlsx(listOf(SpecSheet("Выписка", t03Rows()))),
                isCancelled = { cancelled.get() },
            )
            fail("Expected ImportCancelledException")
        } catch (_: ImportCancelledException) {
            // expected
        }
    }

    @Test
    fun s1Benchmark10000RowsAndNeighborLimitsForXlsxAndXls() {
        val limits = ImportLimits()
        // 10,000 total rows on sheet: 2 header/meta rows + 9,998 data rows = 10,000 rows (passes).
        val rows10k = ArrayList<List<SyntheticSpreadsheetBuilder.SpecCell>>(10_000)
        rows10k.add(listOf(Str("Валюта: KGS")))
        rows10k.add(listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция"), Str("ID")))
        for (i in 1..9_998) {
            rows10k.add(
                listOf(
                    Str("02.04.2026"),
                    Str("Магазин #$i"),
                    Str("17,00"),
                    Empty,
                    Str("Покупка #$i"),
                    Str(i.toString().padStart(6, '0')),
                ),
            )
        }

        // XLSX 10,000 rows benchmark
        val xlsx10k = SyntheticSpreadsheetBuilder.buildXlsx(listOf(SpecSheet("Выписка", rows10k)))
        val (xlsxStmt, xlsxMs, xlsxMemMb) = measure { MbankStatementParser.parse(xlsx10k, limits) }
        assertEquals(9_998, xlsxStmt.rows.size)
        assertEquals(9_998L * 1700L, xlsxStmt.totalDebitMinor)

        // XLS BIFF8 10,000 rows benchmark
        val xls10k = SyntheticSpreadsheetBuilder.buildXlsBiff8(listOf(SpecSheet("Выписка", rows10k)))
        val (xlsStmt, xlsMs, xlsMemMb) = measure { MbankStatementParser.parse(xls10k, limits) }
        assertEquals(9_998, xlsStmt.rows.size)
        assertEquals(9_998L * 1700L, xlsStmt.totalDebitMinor)

        println("S1_BENCHMARK XLSX_10000_ROWS: fileBytes=${xlsx10k.size} decompressedBytes=${xlsxStmt.decompressedBytes} timeMs=$xlsxMs heapDeltaMiB=$xlsxMemMb")
        println("S1_BENCHMARK XLS_10000_ROWS: fileBytes=${xls10k.size} timeMs=$xlsMs heapDeltaMiB=$xlsMemMb")

        // Neighbor boundary: 10,001 rows on a sheet must fail!
        val rows10001 = ArrayList(rows10k)
        rows10001.add(listOf(Str("02.04.2026"), Str("Лишняя"), Str("17,00"), Empty, Str("Лишняя"), Str("010001")))
        val xlsx10001 = SyntheticSpreadsheetBuilder.buildXlsx(listOf(SpecSheet("Выписка", rows10001)))
        assertImportFails(xlsx10001, expectedSheet = "Выписка", expectedRow = 10_001)

        // Neighbor boundary: 10 MiB exact vs 10 MiB + 1 byte file size limit!
        val exact10MiB = ByteArray(limits.maxFileBytes.toInt())
        val readExact = FormatDetector.readBounded(ByteArrayInputStream(exact10MiB), limits.maxFileBytes)
        assertEquals(limits.maxFileBytes.toInt(), readExact.size)

        val over10MiB = ByteArray(limits.maxFileBytes.toInt() + 1)
        try {
            FormatDetector.readBounded(ByteArrayInputStream(over10MiB), limits.maxFileBytes)
            fail("Expected ImportFailureException for 10 MiB + 1 byte")
        } catch (e: ImportFailureException) {
            assertTrue(e.reason.contains("лимит"))
        }
    }

    @Test
    fun astraAuditRegressionsStrictFootersAccountsCurrenciesZipAndOverlap() {
        // P0.1: Last row with valid date + description "Итого обороты" + two directions must NOT be skipped as footer.
        val fakeFooterOp = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(
                SpecSheet(
                    "Выписка",
                    listOf(
                        listOf(Str("Валюта: KGS")),
                        listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция")),
                        listOf(Str("02.04.2026"), Str("Тулпар"), Str("17,00"), Empty, Str("Поездка")),
                        listOf(Str("03.04.2026"), Str("Магазин"), Str("10,00"), Str("5,00"), Str("Итого обороты")),
                    ),
                ),
            ),
        )
        assertImportFails(fakeFooterOp, expectedSheet = "Выписка", expectedRow = 4)

        // Declared turnover mismatch sets arithmeticValid = false.
        val badTurnovers = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(
                SpecSheet(
                    "Выписка",
                    listOf(
                        listOf(Str("Валюта: KGS")),
                        listOf(Str("Входящий остаток"), Str("100,00")),
                        listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция")),
                        listOf(Str("02.04.2026"), Str("Тулпар"), Str("17,00"), Empty, Str("Поездка")),
                        listOf(Str("Итого обороты"), Empty, Str("20,00"), Str("0,00"), Empty),
                        listOf(Str("Исходящий остаток"), Str("83,00")),
                    ),
                ),
            ),
        )
        assertEquals(false, MbankStatementParser.parse(badTurnovers).arithmeticValid)

        // P0.2: Mixed accounts across sheets rejected.
        val mixedAccounts = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(
                SpecSheet("S1", t03Rows()),
                SpecSheet(
                    "S2",
                    listOf(
                        listOf(Str("Выписка по счёту"), Str("MBANK 999999"), Str("Валюта: KGS")),
                        listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция")),
                        listOf(Str("04.04.2026"), Str("Shop"), Str("17,00"), Empty, Str("Op")),
                    ),
                ),
            ),
        )
        assertImportFails(mixedAccounts, expectedSheet = "S2", expectedRow = 1)

        // P0.2: Non-empty sheet without header rejected.
        val noHeaderSheet = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(
                SpecSheet("S1", t03Rows()),
                SpecSheet("S2", listOf(listOf(Str("04.04.2026"), Str("Shop"), Str("17,00")))),
            ),
        )
        assertImportFails(noHeaderSheet, expectedSheet = "S2", expectedRow = 1)

        // P0.2: Duplicate Debit column rejected.
        val dupDebitCol = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(
                SpecSheet(
                    "Выписка",
                    listOf(
                        listOf(Str("Валюта: KGS")),
                        listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Дебет"), Str("Кредит"), Str("Операция")),
                        listOf(Str("02.04.2026"), Str("Shop"), Str("17,00"), Str("2,00"), Empty, Str("Op")),
                    ),
                ),
            ),
        )
        assertImportFails(dupDebitCol, expectedSheet = "Выписка", expectedRow = 2)

        // P0.2: Foreign ISO currency CHF rejected.
        val chfCurrency = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(
                SpecSheet(
                    "Выписка",
                    listOf(
                        listOf(Str("Валюта: CHF")),
                        listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция")),
                        listOf(Str("02.04.2026"), Str("Shop"), Str("17,00"), Empty, Str("Op")),
                    ),
                ),
            ),
        )
        assertImportFails(chfCurrency, expectedSheet = "Выписка", expectedRow = 1)

        // P1.2: Truncated ZIP missing EOCD (last 22 bytes) rejected.
        val validXlsx = SyntheticSpreadsheetBuilder.buildXlsx(listOf(SpecSheet("Выписка", t03Rows())))
        val truncatedZip = validXlsx.copyOf(validXlsx.size - 22)
        assertImportFails(truncatedZip, expectedSheet = null, expectedRow = null)

        // P1.4: External relationship in worksheet .rels rejected.
        val sheetExternalRel = SyntheticSpreadsheetBuilder.buildXlsx(
            listOf(SpecSheet("Выписка", t03Rows())),
            extraEntries = mapOf(
                "xl/worksheets/_rels/sheet1.xml.rels" to
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="https://evil.example" TargetMode="External"/>
                    </Relationships>""".toByteArray(),
            ),
        )
        assertImportFails(sheetExternalRel, expectedSheet = null, expectedRow = null)

        // P1.5: Account-scoped overlap + conflict detection + alphanumeric ID "PAYE-1".
        val baseRow = MbankStatementRow("Выписка", 3, LocalDate.of(2026, 4, 2), "Shop", -1700L, "Op", "KGS", "PAYE-1", "PAYE-1")
        val changedAmountSameId = baseRow.copy(signedMinor = -1800L)
        val conflictOutcomes = MbankStatementParser.classifyOverlap("acc-1", listOf(baseRow), "acc-1", listOf(changedAmountSameId))
        assertEquals(OverlapClassification.CONFLICT, conflictOutcomes.single().classification)
        val diffAccountOutcomes = MbankStatementParser.classifyOverlap("acc-1", listOf(baseRow), "acc-2", listOf(baseRow))
        assertEquals(OverlapClassification.NEW, diffAccountOutcomes.single().classification)

        // P2: 1904 upper serial boundary (2_957_003 -> 9999-12-31, 2_957_004 -> null).
        assertEquals(LocalDate.of(9999, 12, 31), ExcelDateConverter.fromExcelSerial(2_957_003.0, isDate1904 = true))
        assertNull(ExcelDateConverter.fromExcelSerial(2_957_004.0, isDate1904 = true))
    }

    private fun assertImportFails(bytes: ByteArray, expectedSheet: String?, expectedRow: Int?) {
        try {
            MbankStatementParser.parse(bytes)
            fail("Expected ImportFailureException")
        } catch (e: ImportFailureException) {
            if (expectedSheet != null) assertEquals(expectedSheet, e.sheetName)
            if (expectedRow != null) assertEquals(expectedRow, e.rowNumber1Based)
        }
    }

    private inline fun <T> measure(block: () -> T): Triple<T, Long, Double> {
        val rt = Runtime.getRuntime()
        System.gc()
        val beforeUsed = rt.totalMemory() - rt.freeMemory()
        val startNs = System.nanoTime()
        val result = block()
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        val afterUsed = rt.totalMemory() - rt.freeMemory()
        val deltaMiB = ((afterUsed - beforeUsed).coerceAtLeast(0L)).toDouble() / (1024.0 * 1024.0)
        return Triple(result, elapsedMs, Math.round(deltaMiB * 100.0) / 100.0)
    }
}
