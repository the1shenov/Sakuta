package com.the1shenov.sakuta.importing

import org.xml.sax.Attributes
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Streaming, zero-POI XLSX reader using JDK ZipInputStream + hardened SAXParser.
 * Enforces ZIP EOCD integrity, unique paths, decompressed byte/entry/sheet/row/cell/SST limits,
 * rejects DTD/XXE, macros, external links (including worksheet .rels), and formulas.
 */
object XlsxStreamingReader {
    private val EOCD_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x05, 0x06)

    fun read(
        bytes: ByteArray,
        limits: ImportLimits = ImportLimits(),
        isCancelled: () -> Boolean = { false },
    ): ParsedWorkbook {
        if (bytes.size.toLong() > limits.maxFileBytes) {
            throw ImportFailureException(null, null, "Размер XLSX превышает лимит (${limits.maxFileBytes} байт)")
        }
        if (isCancelled()) throw ImportCancelledException()
        val expectedCount = verifyZipEndOfCentralDirectory(bytes)

        val entries = LinkedHashMap<String, ByteArray>()
        val seenPaths = HashSet<String>()
        var entryCount = 0
        var totalDecompressed = 0L

        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                while (true) {
                    if (isCancelled()) throw ImportCancelledException()
                    val entry: ZipEntry = zis.nextEntry ?: break
                    entryCount += 1
                    if (entryCount > limits.maxZipEntries) {
                        throw ImportFailureException(
                            null,
                            null,
                            "Слишком много элементов в архиве XLSX (>${limits.maxZipEntries})",
                        )
                    }
                    val normName = normalizeZipPath(entry.name)
                    if (normName.isEmpty() || normName.contains("..")) {
                        throw ImportFailureException(null, null, "Недопустимый путь в архиве XLSX")
                    }
                    if (!seenPaths.add(normName.lowercase())) {
                        throw ImportFailureException(null, null, "Дублирующийся путь в архиве XLSX")
                    }
                    if (normName.equals("xl/vbaProject.bin", ignoreCase = true) ||
                        (normName.endsWith(".bin", ignoreCase = true) && normName.contains("vba", ignoreCase = true))
                    ) {
                        throw ImportFailureException(null, null, "Файлы с макросами (VBA) запрещены")
                    }
                    if (normName.startsWith("xl/externalLinks/", ignoreCase = true)) {
                        throw ImportFailureException(null, null, "Внешние ссылки в XLSX запрещены")
                    }

                    // Always drain and count decompressed bytes, even for directory entries (zip-bomb defense).
                    val keep = shouldKeepEntry(normName)
                    val content = readBoundedZipEntry(
                        partLimit = limits.maxXmlPartBytes,
                        zis = zis,
                        alreadyRead = totalDecompressed,
                        maxTotal = limits.maxDecompressedBytes,
                        isCancelled = isCancelled,
                    )
                    totalDecompressed += content.size.toLong()
                    if (entry.isDirectory && content.isNotEmpty()) {
                        throw ImportFailureException(null, null, "Каталог в архиве XLSX содержит данные")
                    }
                    if (!entry.isDirectory && keep) {
                        entries[normName] = content
                    }
                    zis.closeEntry()
                }
            }
        } catch (e: ImportFailureException) {
            throw e
        } catch (e: ImportCancelledException) {
            throw e
        } catch (e: Exception) {
            throw ImportFailureException(null, null, "Повреждённый архив XLSX", e)
        }

        if (entryCount != expectedCount || entryCount == 0 || !entries.containsKey("[Content_Types].xml") || !entries.containsKey("xl/workbook.xml")) {
            throw ImportFailureException(null, null, "Некорректный XLSX: отсутствуют обязательные части OOXML")
        }

        // Validate [Content_Types].xml and ALL .rels files (including worksheet .rels) for macros/external links.
        validateContentTypes(entries.getValue("[Content_Types].xml"), isCancelled)
        val workbookRels = LinkedHashMap<String, String>()
        for ((path, data) in entries) {
            if (path.endsWith(".rels", ignoreCase = true)) {
                val rels = parseRelsFile(data, isCancelled)
                if (path.equals("xl/_rels/workbook.xml.rels", ignoreCase = true)) {
                    workbookRels.putAll(rels)
                }
            }
        }

        val workbookMeta = parseWorkbookXml(entries.getValue("xl/workbook.xml"), limits, isCancelled)
        if (workbookMeta.sheets.isEmpty()) {
            throw ImportFailureException(null, null, "В файле XLSX нет листов")
        }
        if (workbookMeta.sheets.size > limits.maxSheets) {
            throw ImportFailureException(
                null,
                null,
                "Слишком много листов (${workbookMeta.sheets.size} > ${limits.maxSheets})",
            )
        }

        val sharedStrings = entries["xl/sharedStrings.xml"]?.let {
            parseSharedStrings(it, limits, isCancelled)
        } ?: emptyList()

        val parsedSheets = ArrayList<ParsedSheet>(workbookMeta.sheets.size)
        val budget = SheetBudget(limits)
        val usedSheets = hashSetOf<String>()
        for (sheetRef in workbookMeta.sheets) {
            if (isCancelled()) throw ImportCancelledException()
            val target = workbookRels[sheetRef.relId]
                ?: throw ImportFailureException(sheetRef.name, null, "Не найдена связь с листом")
            val targetPath = resolveSheetPath(target)
            if (!targetPath.startsWith("xl/worksheets/") || !usedSheets.add(targetPath)) {
                throw ImportFailureException(sheetRef.name, null, "Неоднозначная ссылка на лист")
            }
            val sheetBytes = entries[targetPath]
                ?: throw ImportFailureException(
                    sheetRef.name,
                    null,
                    "Не найден XML листа",
                )
            val rows = parseWorksheet(
                sheetName = sheetRef.name,
                xmlBytes = sheetBytes,
                sharedStrings = sharedStrings,
                limits = limits,
                budget = budget,
                isCancelled = isCancelled,
            )
            parsedSheets.add(
                ParsedSheet(
                    name = sheetRef.name,
                    isDate1904 = workbookMeta.isDate1904,
                    rows = rows,
                ),
            )
        }

        if (entries.keys.any { it.startsWith("xl/worksheets/") && it.endsWith(".xml") && it !in usedSheets }) {
            throw ImportFailureException(null, null, "В книге есть неучтённые листы")
        }
        return ParsedWorkbook(
            format = SpreadsheetFormat.XLSX,
            sheets = parsedSheets,
            decompressedBytes = totalDecompressed,
        )
    }

    /**
     * Verifies presence of ZIP End-Of-Central-Directory record so truncated ZIPs (e.g. missing
     * last 22 bytes) are rejected instead of silently accepted by ZipInputStream.
     */
    private fun verifyZipEndOfCentralDirectory(bytes: ByteArray): Int {
        fun short(i: Int) = (bytes[i].toInt() and 255) or ((bytes[i + 1].toInt() and 255) shl 8)
        fun uint(i: Int) = short(i).toLong() + (short(i + 2).toLong() shl 16)
        if (bytes.size < 22) {
            throw ImportFailureException(null, null, "Повреждённый архив XLSX: файл слишком короткий")
        }
        val searchStart = (bytes.size - 65_557).coerceAtLeast(0)
        for (i in (bytes.size - 22) downTo searchStart) {
            if (bytes[i] == EOCD_SIGNATURE[0] &&
                bytes[i + 1] == EOCD_SIGNATURE[1] &&
                bytes[i + 2] == EOCD_SIGNATURE[2] &&
                bytes[i + 3] == EOCD_SIGNATURE[3]
            ) {
                val commentLen = (bytes[i + 20].toInt() and 0xFF) or ((bytes[i + 21].toInt() and 0xFF) shl 8)
                if (i + 22 + commentLen == bytes.size) {
                    if (uint(i + 4) != 0L || short(i + 8) != short(i + 10) ||
                        uint(i + 12) + uint(i + 16) != i.toLong()) break
                    var offset = uint(i + 16).toInt()
                    repeat(short(i + 10)) {
                        if (offset + 46 > i || uint(offset) != 0x02014b50L) {
                            throw ImportFailureException(null, null, "Повреждён центральный каталог ZIP")
                        }
                        offset += 46 + short(offset + 28) + short(offset + 30) + short(offset + 32)
                    }
                    if (offset == i) return short(i + 10)
                    break
                }
            }
        }
        throw ImportFailureException(null, null, "Повреждённый архив XLSX: отсутствует или усечён центральный каталог ZIP")
    }

    private fun shouldKeepEntry(path: String): Boolean {
        return path == "[Content_Types].xml" ||
            path == "xl/workbook.xml" ||
            path == "xl/sharedStrings.xml" ||
            path.endsWith(".rels", ignoreCase = true) ||
            (path.startsWith("xl/worksheets/") && path.endsWith(".xml"))
    }

    private fun normalizeZipPath(raw: String): String =
        raw.replace('\\', '/').trimStart('/')

    private fun resolveSheetPath(relTarget: String): String {
        val clean = relTarget.replace('\\', '/').trimStart('/')
        return if (clean.startsWith("xl/")) clean else "xl/$clean"
    }

    private fun readBoundedZipEntry(
        zis: InputStream,
        alreadyRead: Long,
        maxTotal: Long,
        partLimit: Int,
        isCancelled: () -> Boolean,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var running = alreadyRead
        while (true) {
            if (isCancelled()) throw ImportCancelledException()
            val n = zis.read(buf)
            if (n < 0) break
            running += n
            if (running > maxTotal || out.size() + n > partLimit) {
                throw ImportFailureException(
                    null,
                    null,
                    "Превышен лимит распакованной книги или её части",
                )
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun validateContentTypes(xmlBytes: ByteArray, isCancelled: () -> Boolean) {
        try {
            parseSheetXml(
                xmlBytes, isCancelled,
                object : DefaultHandler() {
                    override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                        val contentType = attrs.getValue("ContentType")?.lowercase().orEmpty()
                        if (contentType.contains("macroenabled") || contentType.contains("vbaproject")) {
                            throw ImportFailureException(null, null, "Файлы с макросами (VBA) запрещены")
                        }
                        if (contentType.contains("externallink")) {
                            throw ImportFailureException(null, null, "Внешние ссылки в XLSX запрещены")
                        }
                    }
                },
            )
        } catch (e: ImportFailureException) {
            throw e
        } catch (e: Exception) {
            unwrapImportException(e)?.let { throw it }
            throw ImportFailureException(null, null, "Повреждён [Content_Types].xml", e)
        }
    }

    private data class SheetRef(val name: String, val relId: String)
    private data class WorkbookMeta(val isDate1904: Boolean, val sheets: List<SheetRef>)

    private fun parseWorkbookXml(xmlBytes: ByteArray, limits: ImportLimits, isCancelled: () -> Boolean): WorkbookMeta {
        var sawWorkbookProperties = false
        var isDate1904 = false
        val sheets = mutableListOf<SheetRef>()
        try {
            parseSheetXml(
                xmlBytes, isCancelled,
                object : DefaultHandler() {
                    override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                        val name = localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()
                        when (name) {
                            "workbookPr" -> {
                                if (sawWorkbookProperties) {
                                    throw ImportFailureException(null, null, "Повторяются свойства книги XLSX")
                                }
                                sawWorkbookProperties = true
                                isDate1904 = when (attrs.getValue("date1904")) {
                                    null, "0", "false" -> false
                                    "1", "true" -> true
                                    else -> throw ImportFailureException(null, null, "Неизвестная система дат XLSX")
                                }
                            }
                            "sheet" -> {
                                val sheetName = attrs.getValue("name") ?: "Лист ${sheets.size + 1}"
                                val state = attrs.getValue("state")
                                if (state != null && state != "visible") {
                                    throw ImportFailureException(sheetName, null, "Скрытый лист или неизвестный режим видимости XLSX")
                                }
                                val rId = attrs.getValue("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                                    ?: attrs.getValue("r:id")
                                if (sheets.size >= limits.maxSheets || sheetName.isBlank() || sheetName.length > 64 ||
                                    rId.isNullOrBlank() || sheets.any { it.name.equals(sheetName, true) }) {
                                    throw ImportFailureException(null, null, "Неоднозначный лист или превышен лимит листов")
                                }
                                sheets.add(SheetRef(sheetName, rId))
                            }
                            "externalReference" -> {
                                throw ImportFailureException(null, null, "Внешние ссылки в workbook.xml запрещены")
                            }
                        }
                    }
                },
            )
        } catch (e: ImportFailureException) {
            throw e
        } catch (e: Exception) {
            unwrapImportException(e)?.let { throw it }
            throw ImportFailureException(null, null, "Повреждён xl/workbook.xml", e)
        }
        return WorkbookMeta(isDate1904 = isDate1904, sheets = sheets)
    }

    private fun parseRelsFile(xmlBytes: ByteArray, isCancelled: () -> Boolean): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        try {
            parseSheetXml(
                xmlBytes, isCancelled,
                object : DefaultHandler() {
                    override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                        val name = localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()
                        if (name == "Relationship") {
                            val id = attrs.getValue("Id")
                            val target = attrs.getValue("Target")
                            val type = attrs.getValue("Type").orEmpty()
                            val targetMode = attrs.getValue("TargetMode")
                            if (targetMode.equals("External", ignoreCase = true) ||
                                type.contains("externalLink", ignoreCase = true) ||
                                type.contains("vbaProject", ignoreCase = true)
                            ) {
                                throw ImportFailureException(null, null, "Внешние связи и макросы в XLSX запрещены")
                            }
                            if (id != null && target != null) {
                                if (map.size >= 1024 || map.put(id, target) != null || ':' in target || target.startsWith("//")) {
                                    throw ImportFailureException(null, null, "Неоднозначные связи в XLSX")
                                }
                            }
                        }
                    }
                },
            )
        } catch (e: ImportFailureException) {
            throw e
        } catch (e: Exception) {
            unwrapImportException(e)?.let { throw it }
            throw ImportFailureException(null, null, "Повреждены связи XLSX", e)
        }
        return map
    }

    private fun parseSharedStrings(
        xmlBytes: ByteArray,
        limits: ImportLimits,
        isCancelled: () -> Boolean,
    ): List<String> {
        val strings = ArrayList<String>()
        var totalLength = 0
        try {
            parseSheetXml(
                xmlBytes, isCancelled,
                object : DefaultHandler() {
                    private var inSi = false
                    private var inT = false
                    private val buf = StringBuilder()

                    override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                        if (isCancelled()) throw ImportCancelledException()
                        val name = localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()
                        when (name) {
                            "si" -> {
                                if (strings.size >= limits.maxSharedStrings) {
                                    throw ImportFailureException(
                                        null,
                                        null,
                                        "Превышен лимит таблицы sharedStrings (${limits.maxSharedStrings})",
                                    )
                                }
                                inSi = true
                                buf.setLength(0)
                            }
                            "t" -> if (inSi) inT = true
                        }
                    }

                    override fun characters(ch: CharArray, start: Int, length: Int) {
                        if (inT) {
                            if (buf.length + length > limits.maxCellTextLength) {
                                throw ImportFailureException(
                                    null,
                                    null,
                                    "Строка в sharedStrings превышает лимит (${limits.maxCellTextLength} символов)",
                                )
                            }
                            buf.append(ch, start, length)
                        }
                    }

                    override fun endElement(uri: String?, localName: String?, qName: String?) {
                        val name = localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()
                        when (name) {
                            "t" -> inT = false
                            "si" -> {
                                inSi = false
                                totalLength += buf.length
                                if (totalLength > limits.maxTotalTextLength) {
                                    throw ImportFailureException(null, null, "Превышен лимит текста книги")
                                }
                                strings.add(buf.toString())
                            }
                        }
                    }
                },
            )
        } catch (e: ImportFailureException) {
            throw e
        } catch (e: ImportCancelledException) {
            throw e
        } catch (e: Exception) {
            unwrapImportException(e)?.let { throw it }
            throw ImportFailureException(null, null, "Повреждён sharedStrings.xml", e)
        }
        return strings
    }

    private fun ensureVisible(attrs: Attributes, sheetName: String, row: Int?) {
        when (attrs.getValue("hidden")) {
            null, "0", "false" -> Unit
            else -> throw ImportFailureException(sheetName, row, "Скрытая строка или столбец XLSX")
        }
    }

    private fun parseWorksheet(
        sheetName: String,
        xmlBytes: ByteArray,
        sharedStrings: List<String>,
        limits: ImportLimits,
        budget: SheetBudget,
        isCancelled: () -> Boolean,
    ): List<ParsedRow> {
        val rows = ArrayList<ParsedRow>()
        try {
            parseSheetXml(
                xmlBytes, isCancelled,
                object : DefaultHandler() {
                    private var currentRowNum = 0
                    private var inRow = false
                    private var inCell = false
                    private var hadValue = false

                    private fun invalid(): Nothing =
                        throw ImportFailureException(sheetName, currentRowNum, "Неоднозначная строка или ячейка XLSX")

                    private var rowCounter = 0
                    private var currentCells = LinkedHashMap<Int, CellValue>()
                    private var currentCellCol = -1
                    private var currentCellType: String? = null
                    private var inValue = false
                    private var inInlineText = false
                    private val textBuf = StringBuilder()

                    override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                        if (isCancelled()) throw ImportCancelledException()
                        val name = localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()
                        when (name) {
                            "col" -> ensureVisible(attrs, sheetName, null)
                            "row" -> {
                                rowCounter += 1
                                if (inRow) invalid()
                                inRow = true
                                val r = attrs.getValue("r")
                                val next = if (r == null) currentRowNum + 1 else r.toIntOrNull() ?: invalid()
                                if (next <= currentRowNum) invalid()
                                currentRowNum = next
                                ensureVisible(attrs, sheetName, currentRowNum)
                                if (rowCounter > limits.maxRowsPerSheet || currentRowNum > limits.maxRowsPerSheet) {
                                    throw ImportFailureException(
                                        sheetName,
                                        currentRowNum,
                                        "Превышен лимит строк на лист (${limits.maxRowsPerSheet})",
                                    )
                                }
                                currentCells = LinkedHashMap()
                                currentCellCol = -1
                            }
                            "c" -> {
                                val ref = attrs.getValue("r")
                                if (!inRow || inCell) invalid()
                                inCell = true
                                hadValue = false
                                val col = if (ref != null) {
                                    val letters = ref.takeWhile { it in 'a'..'z' || it in 'A'..'Z' }
                                    if (letters.length !in 1..3 || ref.drop(letters.length).toIntOrNull() != currentRowNum) invalid()
                                    parseColIndex(ref)
                                } else currentCellCol + 1
                                if (col <= currentCellCol) invalid()
                                currentCellCol = col
                                if (currentCellCol < 0 || currentCellCol >= limits.maxCellsPerRow) {
                                    throw ImportFailureException(
                                        sheetName,
                                        currentRowNum,
                                        "Превышен лимит столбцов в строке (${limits.maxCellsPerRow})",
                                    )
                                }
                                currentCellType = attrs.getValue("t")
                                textBuf.setLength(0)
                            }
                            "f" -> {
                                throw ImportFailureException(
                                    sheetName,
                                    currentRowNum,
                                    "Формулы в выписке не поддерживаются и не исполняются",
                                )
                            }
                            "v" -> {
                                if (!inCell || hadValue || currentCellType == "inlineStr") invalid()
                                hadValue = true
                                inValue = true
                                textBuf.setLength(0)
                            }
                            "t" -> {
                                if (!inCell || currentCellType != "inlineStr") invalid()
                                if (currentCellType == "inlineStr") {
                                    inInlineText = true
                                }
                            }
                        }
                    }

                    override fun characters(ch: CharArray, start: Int, length: Int) {
                        if (inValue || inInlineText) {
                            if (textBuf.length + length > limits.maxCellTextLength) {
                                throw ImportFailureException(
                                    sheetName,
                                    currentRowNum,
                                    "Текст ячейки превышает лимит (${limits.maxCellTextLength} символов)",
                                )
                            }
                            textBuf.append(ch, start, length)
                        }
                    }

                    override fun endElement(uri: String?, localName: String?, qName: String?) {
                        val name = localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()
                        when (name) {
                            "v" -> inValue = false
                            "t" -> inInlineText = false
                            "c" -> {
                                inCell = false
                                val raw = textBuf.toString()
                                val cellVal = decodeCell(sheetName, currentRowNum, currentCellType, raw, sharedStrings)
                                budget.count(sheetName, currentRowNum, cellVal)
                                if (cellVal !is CellValue.Blank) {
                                    currentCells[currentCellCol] = cellVal
                                    if (currentCells.size > limits.maxCellsPerRow) {
                                        throw ImportFailureException(
                                            sheetName,
                                            currentRowNum,
                                            "Превышен лимит ячеек в строке (${limits.maxCellsPerRow})",
                                        )
                                    }
                                }
                                currentCellType = null
                                textBuf.setLength(0)
                            }
                            "row" -> {
                                inRow = false
                                if (currentCells.isNotEmpty()) {
                                    rows.add(ParsedRow(rowNumber1Based = currentRowNum, cells = currentCells))
                                }
                            }
                        }
                    }
                },
            )
        } catch (e: ImportFailureException) {
            throw e
        } catch (e: ImportCancelledException) {
            throw e
        } catch (e: Exception) {
            unwrapImportException(e)?.let { throw it }
            throw ImportFailureException(
                sheetName,
                null,
                "Повреждён XML листа",
                e,
            )
        }
        return rows
    }

    private fun unwrapImportException(e: Throwable): Throwable? {
        var cur: Throwable? = e
        while (cur != null) {
            if (cur is ImportFailureException || cur is ImportCancelledException) return cur
            val next = if (cur is SAXException) cur.exception ?: cur.cause else cur.cause
            if (next === cur) break
            cur = next
        }
        return null
    }

    private fun decodeCell(
        sheetName: String,
        rowNum: Int,
        type: String?,
        raw: String,
        sharedStrings: List<String>,
    ): CellValue {
        if (raw.isEmpty()) return CellValue.Blank
        return when (type) {
            "s" -> {
                val idx = raw.trim().toIntOrNull()
                    ?: throw ImportFailureException(sheetName, rowNum, "Некорректный индекс sharedStrings")
                val str = sharedStrings.getOrNull(idx)
                    ?: throw ImportFailureException(sheetName, rowNum, "Индекс sharedStrings вне диапазона: $idx")
                if (str.isEmpty()) CellValue.Blank else CellValue.Text(str)
            }
            "inlineStr", "str" -> CellValue.Text(raw)
            "b" -> CellValue.BooleanValue(raw == "1" || raw.equals("true", ignoreCase = true))
            "e" -> throw ImportFailureException(sheetName, rowNum, "Ячейка содержит ошибку Excel")
            null, "n" -> excelNumber(raw.trim(), sheetName, rowNum)
            else -> throw ImportFailureException(sheetName, rowNum, "Неизвестный тип ячейки XLSX")
        }
    }

    private fun parseColIndex(cellRef: String): Int {
        var col = 0
        var hasLetters = false
        for (ch in cellRef) {
            if (ch in 'A'..'Z') {
                hasLetters = true
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                hasLetters = true
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return if (hasLetters) col - 1 else -1
    }
}
