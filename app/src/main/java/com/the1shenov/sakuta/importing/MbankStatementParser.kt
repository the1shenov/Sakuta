package com.the1shenov.sakuta.importing

import com.the1shenov.sakuta.domain.AmountParseResult
import com.the1shenov.sakuta.domain.MoneyParser
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale

enum class OverlapClassification {
    MATCHED,
    CONFLICT,
    NEW,
}

data class OverlapOutcome(
    val row: MbankStatementRow,
    val classification: OverlapClassification,
    val reason: String? = null,
)

/**
 * Strict T03 and MBANK account report profiles. Ambiguous headers are rejected.
 * Parsing never reads the ledger and never returns a partial statement.
 */
object MbankStatementParser {
    private val scientificId = Regex("^[+-]?\\d+(?:[.,]\\d+)?[eE][+-]?\\d+$")
    private val spaces = Regex("[\\s\\u00A0\\u2009\\u202F]+")
    private val accounts = setOf("счёт", "счет", "выписка по счёту", "выписка по счету", "account")
    private val currencies = setOf("валюта", "currency")
    private val opening = setOf("входящий остаток", "начальный остаток", "остаток на начало")
    private val closing = setOf("исходящий остаток", "конечный остаток", "остаток на конец")
    private val turnover = setOf("итого", "итого обороты", "всего обороты")

    private enum class Column {
        DATE, POSTED, PARTY, DEBIT, CREDIT, OPERATION, CURRENCY, ID, DOCUMENT
    }
    private val headers = mapOf(
        "дата" to Column.DATE, "дата операции" to Column.DATE,
        "дата проведения" to Column.POSTED,
        "получатель/плательщик" to Column.PARTY, "плательщик/получатель" to Column.PARTY,
        "получатель" to Column.PARTY, "плательщик" to Column.PARTY, "контрагент" to Column.PARTY,
        "дебет" to Column.DEBIT, "списание" to Column.DEBIT,
        "кредит" to Column.CREDIT, "зачисление" to Column.CREDIT,
        "операция" to Column.OPERATION, "назначение платежа" to Column.OPERATION, "описание" to Column.OPERATION,
        "валюта" to Column.CURRENCY, "currency" to Column.CURRENCY,
        "id" to Column.ID, "ид" to Column.ID, "bankid" to Column.ID, "номер документа" to Column.DOCUMENT,
    )

    fun parse(
        input: InputStream,
        limits: ImportLimits = ImportLimits(),
        isCancelled: () -> Boolean = { false },
    ): MbankStatement = parse(FormatDetector.readBounded(input, limits.maxFileBytes, isCancelled), limits, isCancelled)

    fun parse(
        bytes: ByteArray,
        limits: ImportLimits = ImportLimits(),
        isCancelled: () -> Boolean = { false },
    ): MbankStatement {
        if (isCancelled()) throw ImportCancelledException()
        if (bytes.size > limits.maxFileBytes) throw ImportFailureException(null, null, "Превышен лимит размера файла")
        val workbook = when (val format = FormatDetector.detect(bytes)) {
            SpreadsheetFormat.XLS_BIFF8 -> XlsBiff8Reader.read(bytes, limits, isCancelled)
            SpreadsheetFormat.XLSX -> XlsxStreamingReader.read(bytes, limits, isCancelled)
            SpreadsheetFormat.HTML, SpreadsheetFormat.SPREADSHEET_ML ->
                XmlTableReader.read(bytes, format, limits, isCancelled)
        }
        return parseWorkbook(workbook, isCancelled)
    }

    fun parseWorkbook(workbook: ParsedWorkbook, isCancelled: () -> Boolean = { false }): MbankStatement {
        if (workbook.format == SpreadsheetFormat.XLS_BIFF8) {
            val reports = workbook.sheets.filter { sheet ->
                val first = sheet.rows.firstOrNull { row ->
                    if (isCancelled()) throw ImportCancelledException()
                    row.cells.values.any { !text(it).isNullOrBlank() }
                }
                institution.matches(normalize(text(first?.cells?.get(0)).orEmpty()))
            }
            if (reports.isNotEmpty()) {
                if (workbook.sheets.size != 1) {
                    throw ImportFailureException(null, null, "В отчёте ожидается один лист одного счёта")
                }
                return parseAccountReport(workbook, reports.single(), isCancelled)
            }
        }
        var account: String? = null
        var start: Long? = null
        var end: Long? = null
        var declaredDebit: Long? = null
        var declaredCredit: Long? = null
        var debits = 0L
        var credits = 0L
        val rows = mutableListOf<MbankStatementRow>()

        for (sheet in workbook.sheets) {
            if (isCancelled()) throw ImportCancelledException()
            if (sheet.rows.isEmpty()) continue
            var section = 0
            var sectionRows = 0
            var sectionAccount: String? = null
            var kgs = false
            var header: Map<Column, Int>? = null
            for (row in sheet.rows) {
                if (isCancelled()) throw ImportCancelledException()
                val num = row.rowNumber1Based
                fun fail(reason: String): Nothing = throw ImportFailureException(sheet.name, num, reason)
                val cells = row.cells.filterValues { !text(it).isNullOrBlank() }
                if (cells.isEmpty()) continue
                val first = label(cells.getValue(cells.keys.minOrNull()!!))
                val key = first.substringBefore(':').trim()
                val isMeta = key in accounts || key in currencies || first == "kgs" || first == "сом"
                val isHeader = first in headers && cells.values.any {
                    headers[label(it)] == Column.DATE || headers[label(it)] == Column.POSTED
                }
                if ((isMeta || isHeader) && header != null) {
                    if (sectionRows == 0) fail("Пустой раздел выписки")
                    header = null
                    sectionAccount = null
                    kgs = false
                }
                if (isHeader) {
                    val columns = mutableMapOf<Column, Int>()
                    for ((index, value) in cells) {
                        val col = headers[label(value)] ?: fail("Неизвестный столбец выписки")
                        if (columns.put(col, index) != null) fail("Дублируется столбец выписки")
                    }
                    if (Column.POSTED !in columns && cells.values.any { label(it) == "дата операции" }) {
                        fail("Дата операции не подтверждает проведение. Нужен столбец «Дата проведения»")
                    }
                    if (Column.PARTY !in columns || Column.DEBIT !in columns || Column.CREDIT !in columns ||
                        Column.OPERATION !in columns) fail("В заголовке нужны дата, контрагент, дебет, кредит и операция")
                    if (!kgs && Column.CURRENCY !in columns) fail("Не указана валюта выписки. Нужна KGS")
                    if (sectionAccount == null && (section != 0 || rows.isNotEmpty())) fail("Не подтверждён счёт нового раздела")
                    if (sectionAccount != null && account == null && rows.isNotEmpty()) fail("Не указан счёт первого раздела")
                    if (sectionAccount != account && rows.isNotEmpty()) fail("В разделах указаны разные счета")
                    account = sectionAccount
                    header = columns
                    section++
                    sectionRows = 0
                    continue
                }
                if (isMeta) {
                    val values = cells.toSortedMap().values.toList()
                    var i = 0
                    while (i < values.size) {
                        val raw = text(values[i++])!!
                        val metaKey = normalize(raw.substringBefore(':')).lowercase()
                        if (metaKey == "kgs" || metaKey == "сом") {
                            kgs = true
                            continue
                        }
                        val inline = raw.substringAfter(':', "").trim()
                        val value = if (inline.isNotEmpty()) inline else {
                            val next = values.getOrNull(i++) as? CellValue.Text ?: fail("Нужно текстовое значение реквизита")
                            next.value.trim()
                        }
                        when (metaKey) {
                            in currencies -> {
                                if (!isKgs(value)) fail("Валюта не указана или отличается от KGS")
                                kgs = true
                            }
                            in accounts -> {
                                if (value.isBlank() || sectionAccount != null || isKgs(value) ||
                                    normalize(value).substringBefore(':').lowercase() in currencies) fail("Неоднозначный счёт выписки")
                                sectionAccount = normalize(value)
                                if (account != null && sectionAccount != account) fail("В выписке несколько разных счетов")
                            }
                            else -> fail("Неизвестный реквизит выписки")
                        }
                    }
                    continue
                }
                val columns = header
                fun cell(column: Column): CellValue? = columns?.get(column)?.let(cells::get)
                if (first in opening || first in closing) {
                    val entries = cells.toSortedMap().values.toList()
                    if (entries.size !in 2..3 || (entries.size == 3 && !isKgs(text(entries.last())))) {
                        fail("Неоднозначная строка остатка")
                    }
                    val value = amount(entries[1], allowNegative = true) ?: fail("Некорректная сумма остатка")
                    if (first in opening) {
                        if (start != null || rows.isNotEmpty()) fail("Неожиданный начальный остаток")
                        start = value
                    } else {
                        if (end != null || rows.isEmpty()) fail("Неожиданный конечный остаток")
                        end = value
                    }
                    continue
                }
                if (columns == null) fail("Ожидается заголовок выписки или реквизиты счёта и валюты")
                if (first in turnover) {
                    val unexpected = cells.keys - cells.keys.minOrNull()!! - columns.getValue(Column.DEBIT) - columns.getValue(Column.CREDIT)
                    if (unexpected.isNotEmpty() || declaredDebit != null || declaredCredit != null || rows.isEmpty()) {
                        fail("Неоднозначная строка итогов")
                    }
                    declaredDebit = amount(cell(Column.DEBIT)) ?: fail("Не указан или неверен итог списаний")
                    declaredCredit = amount(cell(Column.CREDIT)) ?: fail("Не указан или неверен итог зачислений")
                    continue
                }
                if (end != null || declaredDebit != null) fail("Обнаружена операция после итогов")
                if (cells.keys.any { it !in columns.values }) fail("Данные за пределами заголовка")
                if (Column.CURRENCY in columns && !isKgs(text(cell(Column.CURRENCY)))) fail("Валюта строки должна быть KGS")

                val posted = if (Column.POSTED in columns) {
                    cell(Column.POSTED)?.let { ExcelDateConverter.fromCell(it, sheet.isDate1904) }
                        ?: fail("Некорректная или отсутствующая дата проведения")
                } else null
                val date = if (Column.DATE in columns) {
                    cell(Column.DATE)?.let { ExcelDateConverter.fromCell(it, sheet.isDate1904) }
                        ?: fail("Некорректная или отсутствующая дата операции")
                } else posted ?: fail("Не указана дата")
                val debit = cell(Column.DEBIT)?.let {
                    val n = amount(it, allowNegative = true) ?: fail("Некорректная сумма списания")
                    if (n < 0) -n else n
                } ?: 0L
                val credit = cell(Column.CREDIT)?.let { amount(it) ?: fail("Некорректная сумма зачисления") } ?: 0L
                if ((debit > 0) == (credit > 0)) fail("Нужна одна ненулевая сумма в дебете или кредите")
                debits = checkedAdd(debits, debit, sheet.name, num)
                credits = checkedAdd(credits, credit, sheet.name, num)
                val idCell = cell(Column.ID)
                val raw = text(idCell ?: cell(Column.DOCUMENT))
                // A document reference is not necessarily unique. Retain it only as a hint.
                val reliable = raw?.takeIf { value ->
                    idCell is CellValue.Text && value.length in 1..128 &&
                        value.any { it in '1'..'9' } &&
                        value.all { it.isLetterOrDigit() || it == '-' || it == '_' } &&
                        !scientificId.matches(value)
                }
                rows += MbankStatementRow(
                    sheet.name, num, date, text(cell(Column.PARTY)).orEmpty(), credit - debit,
                    text(cell(Column.OPERATION)).orEmpty(), "KGS", reliable, raw, section, posted, Column.DATE !in columns,
                )
                sectionRows++
            }
            if (sectionRows == 0 || header == null) {
                throw ImportFailureException(sheet.name, sheet.rows.last().rowNumber1Based, "В разделе нет операций")
            }
        }
        if (rows.isEmpty()) throw ImportFailureException(null, null, "В выписке нет операций")
        val balanceMatches = if (start != null && end != null) {
            checkedSub(checkedAdd(start, credits, null, null), debits, null, null) == end
        } else null
        val valid = when {
            balanceMatches == false -> false
            declaredDebit != null && declaredDebit != debits -> false
            declaredCredit != null && declaredCredit != credits -> false
            balanceMatches == true || declaredDebit != null || declaredCredit != null -> true
            else -> null
        }
        return MbankStatement(workbook.format, account, "KGS", start, end, debits, credits, valid,
            rows, workbook.decompressedBytes, declaredDebit, declaredCredit)
    }

    private val institution = Regex("""ОАО ["«]Мбанк["»]""", RegexOption.IGNORE_CASE)
    private val periodText = Regex(
        """Выписка из лицевого сч[её]та за период с (\d{2}\.\d{2}\.\d{4}) по (\d{2}\.\d{2}\.\d{4})""",
        RegexOption.IGNORE_CASE,
    )
    private val reportDate = DateTimeFormatter.ofPattern("dd.MM.uuuu", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)
    private val reportTimestamp = DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)

    // The institution line selects the stricter grammar. No other row can be ignored
    // except a blank or an empty cell in a merged range.
    private fun parseAccountReport(workbook: ParsedWorkbook, sheet: ParsedSheet, cancelled: () -> Boolean): MbankStatement {
        val lines = sheet.rows.filter { row ->
            if (cancelled()) throw ImportCancelledException()
            row.cells.values.any { !text(it).isNullOrBlank() }
        }
        var index = 0
        var rowNumber = lines.first().rowNumber1Based
        fun fail(reason: String): Nothing = throw ImportFailureException("Отчёт MBANK", rowNumber, reason)
        fun take(vararg positions: Int): Map<Int, String> {
            if (cancelled()) throw ImportCancelledException()
            val line = lines.getOrNull(index++) ?: fail("Отсутствует обязательная строка отчёта")
            rowNumber = line.rowNumber1Based
            val values = line.cells.filterValues { !text(it).isNullOrBlank() }
            if (values.keys != positions.toSet()) fail("Неожиданное расположение полей отчёта")
            return values.mapValues { (_, cell) ->
                val raw = (cell as? CellValue.Text)?.value ?: fail("Поле отчёта должно быть текстовым")
                normalize(raw)
            }
        }
        fun field(key: String): String {
            val raw = take(0).getValue(0)
            if (raw.substringBefore(':').trim().lowercase().replace('ё', 'е') != key) {
                fail("Нарушена последовательность реквизитов отчёта")
            }
            return raw.substringAfter(':', "").trim().ifEmpty { fail("Не заполнен реквизит отчёта") }
        }
        fun date(raw: String): LocalDate = try {
            LocalDate.parse(raw, reportDate)
        } catch (_: DateTimeParseException) {
            fail("Ожидается календарная дата ДД.ММ.ГГГГ")
        }
        fun money(raw: String, signed: Boolean = false): Long =
            amount(CellValue.Text(raw), allowNegative = signed) ?: fail("Некорректная сумма отчёта")
        fun total(key: String, signed: Boolean = false): Long {
            val line = take(0, 2)
            if (line.getValue(0).removeSuffix(":").trim().lowercase() != key) fail("Ожидается итог «$key»")
            return money(line.getValue(2), signed)
        }

        if (!institution.matches(take(0).getValue(0))) fail("Не подтверждён банк")
        val period = periodText.matchEntire(take(0).getValue(0)) ?: fail("Не указан период выписки")
        val start = date(period.groupValues[1])
        val end = date(period.groupValues[2])
        if (end < start) fail("Конец периода раньше его начала")
        val account = field("лицевой счет")
        if (!account.all { it in '0'..'9' }) fail("Неоднозначный лицевой счёт")
        if (!field("валюта").equals("KGS", ignoreCase = true)) fail("Допускается только валюта KGS")
        field("фио/наименование клиента") // Validate presence only. Do not retain identity.
        val asOf = date(field("состояние счета на"))
        val current = money(field("текущий остаток средств"), signed = true)
        val columns = take(0, 1, 2, 3, 4)
        val expected = listOf("дата", "получатель/плательщик", "дебет", "кредит", "операция")
        if (expected.indices.any { columns.getValue(it).lowercase() != expected[it] }) {
            fail("Неоднозначный заголовок таблицы операций")
        }
        val rows = mutableListOf<MbankStatementRow>()
        var creditTotal = 0L
        var debitTotal = 0L
        while (index < lines.size) {
            val first = lines[index].cells[0]
            if (first != null && label(first).trim() == "средства на начало периода") break
            val line = take(0, 1, 2, 3, 4)
            val stamp = try {
                LocalDateTime.parse(line.getValue(0), reportTimestamp)
            } catch (_: DateTimeParseException) {
                fail("Ожидаются дата и время ДД.ММ.ГГГГ ЧЧ:ММ")
            }
            val day = stamp.toLocalDate()
            if (day !in start..end) fail("Дата операции за пределами выписки")
            val debit = money(line.getValue(2))
            val credit = money(line.getValue(3))
            if ((debit > 0) == (credit > 0)) fail("Нужна одна ненулевая сумма в дебете или кредите")
            creditTotal = checkedAdd(creditTotal, credit, "Отчёт MBANK", rowNumber)
            debitTotal = checkedAdd(debitTotal, debit, "Отчёт MBANK", rowNumber)
            rows += MbankStatementRow(
                sheet.name, rowNumber, day, line.getValue(1), credit - debit, line.getValue(4),
                "KGS", null, null, time = stamp.toLocalTime(),
            )
        }
        if (rows.isEmpty()) fail("В отчёте нет операций")
        val initial = total("средства на начало периода", signed = true)
        val declaredCredit = total("зачисления за период")
        if (creditTotal != declaredCredit) fail("Сумма зачислений не совпадает с оборотом по кредиту")
        val declaredDebit = total("списания за период")
        if (debitTotal != declaredDebit) fail("Сумма списаний не совпадает с оборотом по дебету")
        val closing = total("средства на конец периода", signed = true)
        val calculated = checkedSub(checkedAdd(initial, creditTotal, "Отчёт MBANK", rowNumber), debitTotal, "Отчёт MBANK", rowNumber)
        val discrepancy = checkedSub(calculated, closing, "Отчёт MBANK", rowNumber)
        val generated = date(field("дата"))
        if (index < lines.size) {
            rowNumber = lines[index].rowNumber1Based
            fail("Неожиданные данные после даты формирования")
        }
        return MbankStatement(
            workbook.format, account, "KGS", initial, closing, debitTotal, creditTotal, discrepancy == 0L,
            rows, workbook.decompressedBytes, declaredDebit, declaredCredit,
            periodStart = start, periodEnd = end, asOfDate = asOf, generatedOn = generated,
            currentBalanceMinor = current, calculatedClosingMinor = calculated, discrepancyMinor = discrepancy,
        )
    }

    private fun normalize(s: String) = s.trim().replace(spaces, " ")
    private fun label(cell: CellValue) = normalize(text(cell).orEmpty()).lowercase().removeSuffix(":")
    private fun isKgs(s: String?) = s.equals("KGS", true) || s.equals("сом", true)

    private fun text(cell: CellValue?): String? = when (cell) {
        null, CellValue.Blank -> null
        is CellValue.Text -> cell.value.trim()
        is CellValue.NumberValue -> cell.plainText
        is CellValue.BooleanValue -> cell.value.toString()
    }

    private fun amount(cell: CellValue?, allowNegative: Boolean = false): Long? {
        val raw = when (cell) {
            is CellValue.Text -> cell.value.trim()
            is CellValue.NumberValue -> {
                val n = cell.plainText.toBigDecimalOrNull()?.stripTrailingZeros() ?: return null
                if (n.scale() !in -20..2 || n.precision() > 15) return null
                n.toPlainString()
            }
            else -> return null
        }
        val negative = raw.startsWith('-') || raw.startsWith('−')
        if (negative && !allowNegative) return null
        val unsigned = if (negative || raw.startsWith('+')) raw.substring(1).trimStart() else raw
        val result = MoneyParser.parseTyiyn(unsigned, allowZero = true) as? AmountParseResult.Valid ?: return null
        return if (negative) -result.minorUnits else result.minorUnits
    }

    /**
     * Classifies incoming rows against confirmed rows on a specific [accountKey]:
     * - Same account + same reliableBankId + same date/amount/currency -> MATCHED (0 new postings).
     * - Same account + same reliableBankId + DIFFERENT date/amount/currency -> CONFLICT (must show user).
     * - Without reliableBankId: a candidate must be resolved by the owner.
     */
    fun classifyOverlap(
        existingAccountKey: String,
        existingConfirmedRows: List<MbankStatementRow>,
        incomingAccountKey: String,
        incomingRows: List<MbankStatementRow>,
    ): List<OverlapOutcome> {
        if (!existingAccountKey.equals(incomingAccountKey, ignoreCase = true)) {
            return incomingRows.map { OverlapOutcome(it, OverlapClassification.NEW) }
        }

        val existingByBankId = HashMap<String, MutableList<MbankStatementRow>>()
        val existingNoIdCounts = HashMap<String, Int>()
        for (row in existingConfirmedRows) {
            val id = row.reliableBankId
            if (id != null) {
                existingByBankId.getOrPut(id) { mutableListOf() }.add(row)
            } else {
                val fp = fingerprintKey(existingAccountKey, row)
                existingNoIdCounts[fp] = (existingNoIdCounts[fp] ?: 0) + 1
            }
        }

        val outcomes = ArrayList<OverlapOutcome>(incomingRows.size)
        for (row in incomingRows) {
            val id = row.reliableBankId
            if (id != null) {
                val candidates = existingByBankId[id]
                if (candidates.isNullOrEmpty()) {
                    outcomes.add(OverlapOutcome(row, OverlapClassification.NEW))
                } else {
                    val exactIdx = candidates.indexOfFirst {
                        it.date == row.date && it.signedMinor == row.signedMinor && it.currency == row.currency
                    }
                    if (exactIdx >= 0) {
                        candidates.removeAt(exactIdx)
                        outcomes.add(OverlapOutcome(row, OverlapClassification.MATCHED))
                    } else {
                        outcomes.add(
                            OverlapOutcome(
                                row = row,
                                classification = OverlapClassification.CONFLICT,
                                reason = "Конфликт по ID: дата, сумма или валюта отличаются от подтверждённой записи",
                            ),
                        )
                    }
                }
            } else {
                val fp = fingerprintKey(incomingAccountKey, row)
                val remaining = existingNoIdCounts[fp] ?: 0
                if (remaining > 0) {
                    existingNoIdCounts[fp] = remaining - 1
                    outcomes.add(OverlapOutcome(row, OverlapClassification.CONFLICT, "Требуется подтверждение совпадения"))
                } else {
                    outcomes.add(OverlapOutcome(row, OverlapClassification.NEW))
                }
            }
        }
        return outcomes
    }

    fun filterNewRowsForConfirmedOverlap(
        existingConfirmedRows: List<MbankStatementRow>,
        incomingRows: List<MbankStatementRow>,
        accountKey: String = "default",
    ): List<MbankStatementRow> =
        classifyOverlap(accountKey, existingConfirmedRows, accountKey, incomingRows)
            .filter { it.classification == OverlapClassification.NEW || it.row.reliableBankId == null }
            .map { it.row }

    private fun fingerprintKey(accountKey: String, row: MbankStatementRow): String =
        "$accountKey|${row.date}|${row.signedMinor}|${row.currency}|${row.counterparty}|${row.operationText}"

    private fun checkedAdd(a: Long, b: Long, sheetName: String?, rowNum: Int?): Long =
        try {
            Math.addExact(a, b)
        } catch (e: ArithmeticException) {
            throw ImportFailureException(sheetName, rowNum, "Переполнение суммы при расчёте итогов", e)
        }

    private fun checkedSub(a: Long, b: Long, sheetName: String?, rowNum: Int?): Long =
        try {
            Math.subtractExact(a, b)
        } catch (e: ArithmeticException) {
            throw ImportFailureException(sheetName, rowNum, "Переполнение разности при расчёте итогов", e)
        }
}
