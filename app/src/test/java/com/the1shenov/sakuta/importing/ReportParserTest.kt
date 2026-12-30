package com.the1shenov.sakuta.importing

import org.apache.poi.hssf.usermodel.HSSFSheet
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalTime

class ReportParserTest {
    private fun sample(name: String = "01_balanced.xls") =
        checkNotNull(javaClass.getResourceAsStream("/mbank/$name")).use { it.readBytes() }

    // Modify only synthetic workbooks in memory. Every test uses the BIFF8 reader.
    private fun modified(edit: HSSFSheet.() -> Unit): ByteArray =
        HSSFWorkbook().use { book ->
            // Rebuild the BIFF stream from the synthetic sheet's text cells.
            // Rewriting its original OLE container can invalidate the workbook BOF.
            val sheet = book.createSheet("synthetic-private-label")
            HSSFWorkbook(sample().inputStream()).use { source ->
                for (row in source.getSheetAt(0)) {
                    val target = sheet.createRow(row.rowNum)
                    for (cell in row) {
                        if (cell.cellType == org.apache.poi.ss.usermodel.CellType.STRING) {
                            target.createCell(cell.columnIndex).setCellValue(cell.stringCellValue)
                        }
                    }
                }
            }
            sheet.edit()
            ByteArrayOutputStream().use { out ->
                book.write(out)
                out.toByteArray()
            }
        }

    private fun rejects(edit: HSSFSheet.() -> Unit) {
        val bytes = modified(edit)
        val error = assertThrows(ImportFailureException::class.java) {
            MbankStatementParser.parse(bytes)
        }
        assertEquals("Отчёт MBANK", error.sheetName)
        assertTrue(error.rowNumber1Based != null)
        assertFalse(error.message.orEmpty().contains("synthetic-private-label"))
        assertFalse(error.message.orEmpty().contains("PRIVATE"))
    }

    @Test fun balancedKeepsEveryPaymentTimestampAndPeriod() {
        val statement = MbankStatementParser.parse(sample())
        assertTrue(statement.accountHint?.startsWith("0") == true)
        assertEquals(LocalDate.of(2025, 2, 1), statement.periodStart)
        assertEquals(LocalDate.of(2025, 2, 28), statement.periodEnd)
        assertEquals(statement.periodEnd, statement.asOfDate)
        assertEquals(LocalDate.of(2025, 3, 1), statement.generatedOn)
        assertEquals(10000L, statement.openingBalanceMinor)
        assertEquals(250000L, statement.totalCreditMinor)
        assertEquals(211000L, statement.totalDebitMinor)
        assertEquals(statement.declaredCreditMinor, statement.totalCreditMinor)
        assertEquals(statement.declaredDebitMinor, statement.totalDebitMinor)
        assertEquals(49000L, statement.closingBalanceMinor)
        assertEquals(49000L, statement.calculatedClosingMinor)
        assertEquals(0L, statement.discrepancyMinor)
        assertEquals(true, statement.arithmeticValid)
        val rows = statement.rows
        assertEquals((14..46).toList(), rows.map { it.rowNumber1Based })
        assertEquals(1, rows.count { it.signedMinor == 250000L })
        assertEquals(30, rows.count { it.signedMinor == -1700L })
        assertEquals(2, rows.count { it.signedMinor == -80000L })
        assertEquals(LocalTime.of(9, 0), rows.first().time)
        assertEquals(LocalTime.of(21, 0), rows[1].time)
        assertEquals(LocalDate.of(2025, 2, 17), rows.last().date)
        assertEquals(LocalTime.of(9, 0), rows.last().time)
        assertEquals(-80000L, rows.last().signedMinor)
        for (row in rows) {
            assertNull(row.postedOn)
            assertNull(row.reliableBankId)
        }
    }

    @Test fun mismatchExposesSignedDifferenceWithoutInventingEntries() {
        val statement = MbankStatementParser.parse(sample("02_mismatch.xls"))
        assertEquals(33, statement.rows.size)
        assertEquals(49000L, statement.calculatedClosingMinor)
        assertEquals(44997L, statement.closingBalanceMinor)
        assertEquals(4003L, statement.discrepancyMinor)
        assertEquals(statement.declaredCreditMinor, statement.totalCreditMinor)
        assertEquals(statement.declaredDebitMinor, statement.totalDebitMinor)
        assertEquals(false, statement.arithmeticValid)
    }

    @Test fun currentAmountIsSeparateAndBlankSpacingDoesNotDefineTheProfile() {
        val statement = MbankStatementParser.parse(modified {
            getRow(3).getCell(0).setCellValue("Выписка  из лицевого счета за период с 01.02.2025  по   28.02.2025")
            getRow(10).getCell(0).setCellValue("Текущий остаток средств: 750,10")
            shiftRows(47, 52, 1)
        })
        assertEquals(75010L, statement.currentBalanceMinor)
        assertEquals(49000L, statement.closingBalanceMinor)
        assertEquals(10000L, statement.openingBalanceMinor)
        assertEquals(true, statement.arithmeticValid)
    }

    @Test fun rejectsAnotherAccountCurrencyAndUnrecognizedRecords() {
        rejects { getRow(6).getCell(0).setCellValue("Валюта: USD") }
        rejects { createRow(8).createCell(0).setCellValue("Лицевой счет: PRIVATE") }
        rejects { createRow(46).createCell(0).setCellValue("PRIVATE") }
        rejects { createRow(53).createCell(0).setCellValue("PRIVATE") }
    }

    @Test fun verifiesBothTurnoversEvenWhenTheNetIsUnchanged() {
        rejects { removeRow(getRow(45)) }
        rejects { getRow(48).getCell(2).setCellValue("2 500,01") }
        rejects { getRow(49).getCell(2).setCellValue("2 110,01") }
        rejects {
            getRow(48).getCell(2).setCellValue("2 501,00")
            getRow(49).getCell(2).setCellValue("2 111,00")
        }
        rejects { getRow(13).getCell(2).setCellValue("1,00") }
    }

    @Test fun rejectsAmbiguousDateMissingTimeAndTruncation() {
        rejects { getRow(12).getCell(0).setCellValue("Дата операции") }
        rejects { getRow(13).getCell(0).setCellValue("01/02/2025 09:00") }
        rejects { getRow(13).getCell(0).setCellValue("01.02.2025") }
        rejects { getRow(13).getCell(0).setCellValue("29.02.2025 01:00") }
        rejects { getRow(13).getCell(0).setCellValue("01.02.2025 24:00") }
        rejects { getRow(13).getCell(0).setCellValue("01.03.2025 09:00") }
        rejects { removeRow(getRow(52)) }
        val bytes = sample()
        assertThrows(ImportFailureException::class.java) {
            MbankStatementParser.parse(bytes.copyOf(bytes.size / 2))
        }
    }
}
