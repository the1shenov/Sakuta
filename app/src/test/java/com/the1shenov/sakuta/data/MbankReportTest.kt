package com.the1shenov.sakuta.data

import com.the1shenov.sakuta.importing.*
import org.junit.Assert.*
import org.junit.Test

class MbankReportTest {
    @Test fun previousParserStopsAtBankTitleInBothReports() {
        for (name in listOf("01_balanced.xls", "02_mismatch.xls")) {
            val bytes = javaClass.getResourceAsStream("/mbank/$name")!!.use { it.readBytes() }
            val failure = assertThrows(ImportFailureException::class.java) { MbankStatementParser.parse(bytes) }
            assertEquals(2, failure.rowNumber1Based)
            assertEquals("Ожидается заголовок выписки или реквизиты счёта и валюты", failure.reason)
        }
    }
}
