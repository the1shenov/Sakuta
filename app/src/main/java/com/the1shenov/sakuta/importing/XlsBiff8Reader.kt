package com.the1shenov.sakuta.importing

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.poifs.filesystem.DirectoryEntry
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.ss.usermodel.CellType
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import kotlin.math.abs

/**
 * Reads XLS (BIFF8 / OLE2) workbooks via Apache POI HSSF without evaluating formulas or macros.
 */
object XlsBiff8Reader {
    private val FORBIDDEN_OLE_ENTRIES = setOf("macros", "_vba_project_cur", "vba", "_vba_project")

    fun read(
        bytes: ByteArray,
        limits: ImportLimits = ImportLimits(),
        isCancelled: () -> Boolean = { false },
    ): ParsedWorkbook {
        if (bytes.size.toLong() > limits.maxFileBytes) {
            throw ImportFailureException(null, null, "Размер XLS превышает лимит (${limits.maxFileBytes} байт)")
        }
        if (isCancelled()) throw ImportCancelledException()

        val poifs = try {
            POIFSFileSystem(ByteArrayInputStream(bytes))
        } catch (e: Exception) {
            throw ImportFailureException(null, null, "Повреждённый контейнер XLS (OLE2): ${e.message ?: "ошибка чтения"}", e)
        }

        poifs.use { fs ->
            rejectForbiddenOleEntries(fs.root)

            val workbook = try {
                HSSFWorkbook(fs)
            } catch (e: Exception) {
                throw ImportFailureException(null, null, "Повреждённая книга XLS (BIFF8): ${e.message ?: "ошибка разбора"}", e)
            }

            workbook.use { wb ->
                if (wb.numberOfSheets > limits.maxSheets) {
                    throw ImportFailureException(
                        null,
                        null,
                        "Слишком много листов (${wb.numberOfSheets} > ${limits.maxSheets})",
                    )
                }

                val isDate1904 = wb.internalWorkbook.isUsing1904DateWindowing
                val sheets = ArrayList<ParsedSheet>(wb.numberOfSheets)
                var totalCells = 0

                for (sheetIdx in 0 until wb.numberOfSheets) {
                    if (isCancelled()) throw ImportCancelledException()
                    val sheet = wb.getSheetAt(sheetIdx)
                    val sheetName = sheet.sheetName ?: "Лист ${sheetIdx + 1}"
                    val rows = ArrayList<ParsedRow>()
                    var rowCount = 0

                    for (row in sheet) {
                        if (isCancelled()) throw ImportCancelledException()
                        val rowNum1Based = row.rowNum + 1
                        rowCount += 1
                        if (rowCount > limits.maxRowsPerSheet || rowNum1Based > limits.maxRowsPerSheet) {
                            throw ImportFailureException(
                                sheetName,
                                rowNum1Based,
                                "Превышен лимит строк на лист (${limits.maxRowsPerSheet})",
                            )
                        }

                        val cells = LinkedHashMap<Int, CellValue>()
                        var cellCount = 0
                        for (cell in row) {
                            val colIdx = cell.columnIndex
                            cellCount += 1
                            totalCells += 1
                            if (cellCount > limits.maxCellsPerRow || colIdx >= limits.maxCellsPerRow) {
                                throw ImportFailureException(
                                    sheetName,
                                    rowNum1Based,
                                    "Превышен лимит столбцов в строке (${limits.maxCellsPerRow})",
                                )
                            }
                            if (totalCells > limits.maxTotalCells) {
                                throw ImportFailureException(
                                    sheetName,
                                    rowNum1Based,
                                    "Превышен общий лимит ячеек книги (${limits.maxTotalCells})",
                                )
                            }

                            val value = when (cell.cellType) {
                                CellType.BLANK -> CellValue.Blank
                                CellType.STRING -> {
                                    val text = cell.stringCellValue ?: ""
                                    if (text.length > limits.maxCellTextLength) {
                                        throw ImportFailureException(
                                            sheetName,
                                            rowNum1Based,
                                            "Текст ячейки превышает лимит (${limits.maxCellTextLength} символов)",
                                        )
                                    }
                                    if (text.isEmpty()) CellValue.Blank else CellValue.Text(text)
                                }
                                CellType.NUMERIC -> {
                                    val d = cell.numericCellValue
                                    if (!d.isFinite() || abs(d) > 1e17) {
                                        throw ImportFailureException(
                                            sheetName,
                                            rowNum1Based,
                                            "Некорректное или выходящее за пределы числовое значение в ячейке",
                                        )
                                    }
                                    val bd = BigDecimal.valueOf(d).stripTrailingZeros()
                                    if (abs(bd.scale()) > 20) {
                                        throw ImportFailureException(
                                            sheetName,
                                            rowNum1Based,
                                            "Недопустимый масштаб числовой ячейки",
                                        )
                                    }
                                    CellValue.NumberValue(plainText = bd.toPlainString(), numericValue = d)
                                }
                                CellType.BOOLEAN -> CellValue.BooleanValue(cell.booleanCellValue)
                                CellType.FORMULA -> {
                                    throw ImportFailureException(
                                        sheetName,
                                        rowNum1Based,
                                        "Формулы в выписке не поддерживаются и не исполняются",
                                    )
                                }
                                CellType.ERROR, CellType._NONE, null -> {
                                    throw ImportFailureException(
                                        sheetName,
                                        rowNum1Based,
                                        "Ошибка или неизвестный тип ячейки",
                                    )
                                }
                            }
                            if (value !is CellValue.Blank) {
                                cells[colIdx] = value
                            }
                        }
                        if (cells.isNotEmpty()) {
                            rows.add(ParsedRow(rowNumber1Based = rowNum1Based, cells = cells))
                        }
                    }

                    sheets.add(ParsedSheet(name = sheetName, isDate1904 = isDate1904, rows = rows))
                }

                return ParsedWorkbook(
                    format = SpreadsheetFormat.XLS_BIFF8,
                    sheets = sheets,
                    decompressedBytes = bytes.size.toLong(),
                )
            }
        }
    }

    private fun rejectForbiddenOleEntries(dir: DirectoryEntry) {
        for (entry in dir) {
            if (entry.name.lowercase() in FORBIDDEN_OLE_ENTRIES) {
                throw ImportFailureException(null, null, "Файлы с макросами (VBA) запрещены")
            }
            if (entry is DirectoryEntry) {
                rejectForbiddenOleEntries(entry)
            }
        }
    }
}
