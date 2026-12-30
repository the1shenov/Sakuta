package com.the1shenov.sakuta.importing

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.poifs.filesystem.DirectoryEntry
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.ss.usermodel.CellType
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
            throw ImportFailureException(null, null, "Повреждённый контейнер XLS (OLE2)", e)
        }

        poifs.use { fs ->
            try {
                rejectForbiddenOleEntries(fs.root)
                preflight(fs, limits, isCancelled)
            } catch (e: ImportCancelledException) {
                throw e
            } catch (e: ImportFailureException) {
                throw e
            } catch (_: Exception) {
                throw ImportFailureException(null, null, "Повреждена структура XLS")
            }

            val workbook = try {
                HSSFWorkbook(fs)
            } catch (e: Exception) {
                throw ImportFailureException(null, null, "Повреждённая книга XLS (BIFF8)", e)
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
                val budget = SheetBudget(limits)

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
                            if (cellCount > limits.maxCellsPerRow || colIdx >= limits.maxCellsPerRow) {
                                throw ImportFailureException(
                                    sheetName,
                                    rowNum1Based,
                                    "Превышен лимит столбцов в строке (${limits.maxCellsPerRow})",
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
                            budget.count(sheetName, rowNum1Based, value)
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

    /**
     * Bound allocation before HSSF builds its in-memory model. Validate BIFF8
     * record boundaries, workbook type, SST and packed cell counts. Never
     * interpret formulas, macros, encrypted content or external workbooks.
     */
    private fun preflight(fs: POIFSFileSystem, limits: ImportLimits, cancelled: () -> Boolean) {
        fun bad(reason: String): Nothing = throw ImportFailureException(null, null, reason)
        if (!fs.root.hasEntry("Workbook")) bad("Не найдена книга BIFF8")
        val bytes = fs.createDocumentInputStream("Workbook").use {
            FormatDetector.readBounded(it, minOf(limits.maxFileBytes, limits.maxDecompressedBytes), cancelled)
        }
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun word(offset: Int) = data.getShort(offset).toInt() and 65535
        var cells = 0
        var sheets = 0
        var records = 0
        var pos = 0
        while (pos < bytes.size) {
            if (cancelled()) throw ImportCancelledException()
            if (bytes.size - pos < 4) bad("Оборванная запись BIFF8")
            val id = word(pos)
            val len = word(pos + 2)
            val start = pos + 4
            if (len > 8224 || start + len > bytes.size) bad("Нарушен размер записи BIFF8")
            if (pos == 0 && (id != 0x0809 || len < 4 || word(start) != 0x0600 || word(start + 2) != 5)) {
                bad("Нужна книга XLS версии BIFF8")
            }
            if (++records > limits.maxTotalCells + 200_000) bad("Слишком много записей BIFF8")
            when (id) {
                0x0000 -> {
                    if ((pos until bytes.size).any { bytes[it] != 0.toByte() }) bad("Повреждён конец книги")
                    break
                }
                0x0085 -> {
                    if (++sheets > limits.maxSheets || len < 6 || word(start + 4) != 0) {
                        bad("Скрытый или неподдерживаемый лист либо превышен лимит листов")
                    }
                }
                0x00FC -> if (len < 8 || data.getInt(start + 4) !in 0..limits.maxSharedStrings) {
                    bad("Превышен лимит общих строк XLS")
                }
                0x01AE -> if (len != 4 || word(start + 2) != 0x0401) bad("Внешние связи XLS запрещены")
                0x002F, 0x00D3 -> bad("Зашифрованные книги и макросы запрещены")
                0x0006, 0x0201, 0x0203, 0x0204, 0x0205, 0x027E, 0x00FD, 0x00BE, 0x00BD -> {
                    if (len < 6) bad("Повреждена запись ячейки XLS")
                    val first = word(start + 2)
                    val last = if (id == 0x00BE || id == 0x00BD) word(start + len - 2) else first
                    if (first > last || last >= limits.maxCellsPerRow) bad("Превышен лимит столбцов XLS")
                    cells += last - first + 1
                    if (cells > limits.maxTotalCells) bad("Превышен лимит ячеек XLS")
                }
            }
            pos = start + len
        }
    }

    private fun rejectForbiddenOleEntries(dir: DirectoryEntry, depth: Int = 0) {
        if (depth > 8) throw ImportFailureException(null, null, "Превышена вложенность каталога XLS")
        for (entry in dir) {
            if (entry.name.lowercase() in FORBIDDEN_OLE_ENTRIES) {
                throw ImportFailureException(null, null, "Файлы с макросами (VBA) запрещены")
            }
            if (entry is DirectoryEntry) {
                rejectForbiddenOleEntries(entry, depth + 1)
            }
        }
    }
}
