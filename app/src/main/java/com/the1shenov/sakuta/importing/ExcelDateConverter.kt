package com.the1shenov.sakuta.importing

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import kotlin.math.floor

/**
 * Converts Excel serial dates (both 1900 with Lotus 1-2-3 bug and 1904 date systems)
 * and common MBANK text date formats into civil [LocalDate].
 */
object ExcelDateConverter {
    private val EPOCH_1900_BASE: LocalDate = LocalDate.of(1899, 12, 31)
    private val EPOCH_1900_POST_LEAP_BUG: LocalDate = LocalDate.of(1899, 12, 30)
    private val EPOCH_1904: LocalDate = LocalDate.of(1904, 1, 1)

    private val TEXT_DATE_FORMATS = listOf(
        DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm:ss").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT),
    )

    fun fromExcelSerial(serial: Double, isDate1904: Boolean): LocalDate? {
        if (!serial.isFinite() || serial < 0.0) return null
        val wholeDays = floor(serial).toLong()
        val maxDays = if (isDate1904) 2_957_003L else 2_958_465L
        if (wholeDays > maxDays) return null // beyond 9999-12-31

        return if (isDate1904) {
            EPOCH_1904.plusDays(wholeDays)
        } else {
            when {
                wholeDays == 0L -> null
                wholeDays < 60L -> EPOCH_1900_BASE.plusDays(wholeDays)
                wholeDays == 60L -> null // Fictional 1900-02-29 from Lotus 1-2-3 bug
                else -> EPOCH_1900_POST_LEAP_BUG.plusDays(wholeDays)
            }
        }
    }

    fun fromText(raw: String): LocalDate? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        for (fmt in TEXT_DATE_FORMATS) {
            try {
                return LocalDate.parse(trimmed, fmt)
            } catch (_: DateTimeParseException) {
                // try next format
            }
        }
        return null
    }

    fun fromCell(cell: CellValue, isDate1904: Boolean): LocalDate? = when (cell) {
        is CellValue.NumberValue -> fromExcelSerial(cell.numericValue, isDate1904)
        is CellValue.Text -> fromText(cell.value)
        CellValue.Blank, is CellValue.BooleanValue -> null
    }
}
