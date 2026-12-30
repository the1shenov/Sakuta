package com.the1shenov.sakuta.importing

import java.time.LocalDate
import java.time.LocalTime

enum class SpreadsheetFormat(val title: String) {
    XLS_BIFF8("XLS (BIFF8)"),
    XLSX("XLSX"),
    HTML("HTML"),
    SPREADSHEET_ML("SpreadsheetML"),
}

data class ImportLimits(
    val maxFileBytes: Long = 10L * 1024 * 1024,          // 10 MiB
    val maxDecompressedBytes: Long = 64L * 1024 * 1024,  // 64 MiB
    val maxZipEntries: Int = 128,
    val maxSheets: Int = 16,
    val maxRowsPerSheet: Int = 10_000,
    val maxCellsPerRow: Int = 64,
    val maxTotalCells: Int = 150_000,
    val maxSharedStrings: Int = 100_000,
    val maxCellTextLength: Int = 4_096,
    val maxTotalTextLength: Int = 2_000_000,
    val maxXmlPartBytes: Int = 16 * 1024 * 1024,
)

sealed interface CellValue {
    data object Blank : CellValue
    data class Text(val value: String) : CellValue
    data class NumberValue(val plainText: String, val numericValue: Double) : CellValue
    data class BooleanValue(val value: Boolean) : CellValue
}

data class ParsedRow(
    val rowNumber1Based: Int,
    val cells: Map<Int, CellValue>,
)

data class ParsedSheet(
    val name: String,
    val isDate1904: Boolean,
    val rows: List<ParsedRow>,
)

data class ParsedWorkbook(
    val format: SpreadsheetFormat,
    val sheets: List<ParsedSheet>,
    val decompressedBytes: Long,
)

class ImportFailureException(
    val sheetName: String?,
    val rowNumber1Based: Int?,
    val reason: String,
    cause: Throwable? = null,
) : Exception(buildMessage(sheetName, rowNumber1Based, reason), cause) {
    companion object {
        private fun buildMessage(sheet: String?, row: Int?, reason: String): String {
            val location = buildString {
                if (sheet != null) append("Лист «$sheet»")
                if (row != null) {
                    if (isNotEmpty()) append(", ")
                    append("строка $row")
                }
            }
            return if (location.isEmpty()) reason else "$location: $reason"
        }
    }
}

class ImportCancelledException : java.util.concurrent.CancellationException("Импорт отменён пользователем")

data class MbankStatementRow(
    val sheetName: String,
    val rowNumber1Based: Int,
    val date: LocalDate,
    val counterparty: String,
    /** Positive for credit (inflow), negative for debit (outflow), in tyiyn. */
    val signedMinor: Long,
    val operationText: String,
    val currency: String,
    /** Reliable text ID preserving leading zeros; null if absent or numeric/truncated. */
    val reliableBankId: String?,
    val rawBankId: String?,
    val section: Int = 1,
    val postedOn: LocalDate? = null,
    val usedPostingDate: Boolean = false,
    val time: LocalTime? = null,
)

data class MbankStatement(
    val format: SpreadsheetFormat,
    val accountHint: String?,
    val currency: String,
    val openingBalanceMinor: Long?,
    val closingBalanceMinor: Long?,
    val totalDebitMinor: Long,
    val totalCreditMinor: Long,
    val arithmeticValid: Boolean?,
    val rows: List<MbankStatementRow>,
    val decompressedBytes: Long,
    val declaredDebitMinor: Long? = null,
    val declaredCreditMinor: Long? = null,
    val periodStart: LocalDate? = null,
    val periodEnd: LocalDate? = null,
    val asOfDate: LocalDate? = null,
    val generatedOn: LocalDate? = null,
    val currentBalanceMinor: Long? = null,
    val calculatedClosingMinor: Long? = null,
    val discrepancyMinor: Long? = null,
)

/** Preserve decimal text for money. Only the Excel date decoder needs a serial. */
internal fun excelNumber(raw: String, sheet: String, row: Int): CellValue.NumberValue {
    val n = if (raw.length <= 64) raw.toBigDecimalOrNull() else null
    if (n == null || n.scale() !in -20..20 || n.precision() > 24) {
        throw ImportFailureException(sheet, row, "Число выходит за пределы допустимой точности")
    }
    return CellValue.NumberValue(n.toPlainString(), n.toDouble())
}
