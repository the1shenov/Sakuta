package com.the1shenov.sakuta.importing

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.nio.ByteBuffer
import java.time.LocalDateTime

/** Strict, non-rendering subset. No WebView, scripts, resources or expression evaluation. */
internal object XmlTableReader {
    private const val SS = "urn:schemas-microsoft-com:office:spreadsheet"

    fun read(bytes: ByteArray, format: SpreadsheetFormat, limits: ImportLimits, cancelled: () -> Boolean): ParsedWorkbook {
        if (bytes.size > limits.maxXmlPartBytes || bytes.size > limits.maxDecompressedBytes) {
            throw ImportFailureException(null, null, "Таблица превышает лимит размера")
        }
        val handler = TableHandler(format == SpreadsheetFormat.HTML, limits)
        try {
            val xml = if (format == SpreadsheetFormat.HTML) {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
                    .removePrefix("\uFEFF").trimStart()
                    .replaceFirst(Regex("^<!doctype\\s+html\\s*>", RegexOption.IGNORE_CASE), "")
                    .replace("&nbsp;", "&#160;")
                    .replace(Regex("<br\\s*>", RegexOption.IGNORE_CASE), "<br/>")
                    .toByteArray()
            } else bytes
            parseSheetXml(xml, cancelled, handler)
        } catch (e: ImportCancelledException) {
            throw e
        } catch (e: ImportFailureException) {
            throw e
        } catch (_: Exception) {
            handler.fail("Нужна простая таблица в UTF-8 с закрытыми тегами")
        }
        if (handler.sheets.isEmpty()) handler.fail("Нет таблиц с операциями")
        return ParsedWorkbook(format, handler.sheets, bytes.size.toLong())
    }

    private class TableHandler(private val html: Boolean, private val limits: ImportLimits) : DefaultHandler() {
        val sheets = mutableListOf<ParsedSheet>()
        private val budget = SheetBudget(limits)
        private val tags = mutableListOf<String>()
        private var sheet: String? = null
        private var row = 0
        private var col = 0
        private var cells = linkedMapOf<Int, CellValue>()
        private var rows = mutableListOf<ParsedRow>()
        private var type: String? = null
        private var inCell = false
        private val content = StringBuilder()
        private var hasTable = false

        fun fail(reason: String): Nothing = throw ImportFailureException(sheet, row.takeIf { it > 0 }, reason)

        private fun index(attrs: Attributes, prev: Int, max: Int): Int {
            val attr = attrs.getValue(SS, "Index")
            val n = if (attr == null) prev + 1 else attr.toIntOrNull() ?: fail("Некорректный индекс")
            if (n <= prev || n > max) fail("Нарушен порядок или превышен лимит строк и столбцов")
            return n
        }

        private fun startSheet(title: String) {
            if (sheet != null || sheets.size >= limits.maxSheets || title.isBlank() || title.length > 64 ||
                sheets.any { it.name.equals(title, true) }) fail("Некорректное имя или превышен лимит листов")
            sheet = title
            rows = mutableListOf()
            row = 0
            hasTable = false
        }

        override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
            val tag = localName.orEmpty().lowercase()
            val parent = tags.lastOrNull()
            tags += tag
            if (!html && uri != SS) fail("Неизвестная структура SpreadsheetML")
            for (i in 0 until attrs.length) {
                val attr = attrs.getLocalName(i).lowercase()
                if (attr.startsWith("on") || attr in FORBIDDEN) fail("Формулы, ссылки, скрытые и объединённые ячейки не поддерживаются")
            }
            when {
                html && tag == "html" && parent == null -> Unit
                html && tag in setOf("head", "body") && parent == "html" -> Unit
                html && tag == "title" && parent == "head" -> Unit
                html && tag in setOf("thead", "tbody", "tfoot") && parent == "table" -> Unit
                html && tag in setOf("b", "i", "span", "strong", "br") && inCell -> {
                    if (tag == "br") content.append(' ')
                }
                !html && tag == "workbook" && parent == null -> Unit
                !html && tag == "worksheet" && parent == "workbook" ->
                    startSheet(attrs.getValue(SS, "Name") ?: ("Лист " + (sheets.size + 1)))
                tag == "table" -> {
                    if (html && (parent == null || parent == "body" || parent == "html")) {
                        startSheet("Таблица " + (sheets.size + 1))
                    } else if (html || parent != "worksheet" || hasTable) fail("Неоднозначная структура таблицы")
                    hasTable = true
                }
                (html && tag == "tr" && parent in setOf("table", "thead", "tbody", "tfoot")) ||
                    (!html && tag == "row" && parent == "table") -> {
                    row = index(attrs, row, limits.maxRowsPerSheet)
                    col = 0
                    cells = linkedMapOf()
                }
                (html && tag in setOf("td", "th") && parent == "tr") ||
                    (!html && tag == "cell" && parent == "row") -> {
                    col = index(attrs, col, limits.maxCellsPerRow)
                    type = if (html) "String" else null
                    inCell = true
                    content.clear()
                }
                !html && tag == "data" && parent == "cell" && type == null ->
                    type = attrs.getValue(SS, "Type") ?: fail("Не указан тип ячейки SpreadsheetML")
                else -> fail("Неподдерживаемая структура таблицы")
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if ((html && inCell) || tags.lastOrNull() == "data") {
                if (length + content.length > limits.maxCellTextLength) fail("Превышен лимит текста ячейки")
                content.append(ch, start, length)
            } else if (tags.lastOrNull() != "title" && (start until start + length).any { !ch[it].isWhitespace() }) {
                fail("Текст вне ячеек таблицы")
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            when (val tag = tags.removeAt(tags.lastIndex)) {
                "td", "th", "cell" -> {
                    val raw = content.toString().trim()
                    val value = when (type) {
                        null -> CellValue.Blank
                        "String" -> if (raw.isEmpty()) CellValue.Blank else CellValue.Text(raw)
                        "DateTime" -> CellValue.Text(LocalDateTime.parse(raw).toLocalDate().toString())
                        "Number" -> excelNumber(raw, sheet!!, row)
                        else -> fail("Недопустимый тип ячейки SpreadsheetML")
                    }
                    budget.count(sheet!!, row, value)
                    if (value !is CellValue.Blank) cells[col - 1] = value
                    inCell = false
                }
                "tr", "row" -> if (cells.isNotEmpty()) rows += ParsedRow(row, cells)
                "worksheet", "table" -> if (html || tag == "worksheet") {
                    if (!hasTable) fail("На листе нет таблицы")
                    sheets += ParsedSheet(sheet!!, false, rows)
                    sheet = null
                }
            }
        }
    }

    private val FORBIDDEN = setOf("formula", "href", "src", "mergeacross", "mergedown",
        "rowspan", "colspan", "hidden", "style", "data-source", "arrayrange")
}
