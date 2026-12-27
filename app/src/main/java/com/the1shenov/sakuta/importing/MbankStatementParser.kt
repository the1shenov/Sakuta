package com.the1shenov.sakuta.importing

import com.the1shenov.sakuta.domain.AmountParseResult
import com.the1shenov.sakuta.domain.MoneyParser
import java.io.InputStream
import java.math.BigDecimal
import kotlin.math.abs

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
 * Parses synthetic and real MBANK XLS (BIFF8) / XLSX statements strictly according to AGENTS.md §4:
 * - Detects format by file content (magic bytes), never by extension.
 * - Re-validates account identity, unambiguous columns, and KGS currency on every sheet and repeated header.
 * - Rejects unknown/non-KGS currencies (any 3-letter ISO code != KGS), mixed accounts, duplicate columns,
 *   unparsed non-empty sheets, both directions non-zero, blank amounts, formulas, macros, external links,
 *   or any row error (including the last row) with 0 partial results.
 * - Distinguishes strict footer/summary rows from transaction rows (a row with a date is NEVER skipped as footer).
 * - Checks declared turnovers (debit & credit) when present in footer rows.
 * - Preserves text bank IDs with leading zeros ("000123") and alphanumeric IDs ("PAYE-1");
 *   flags numeric or scientific-notation IDs as unreliable.
 */
object MbankStatementParser {

    private const val SUPPORTED_CURRENCY = "KGS"
    private val SCIENTIFIC_NUMBER_REGEX = Regex("^[+-]?\\d+(?:[.,]\\d+)?[eE][+-]?\\d+$")
    private val ISO_CURRENCY_TOKEN_REGEX = Regex("^[A-Z]{3}$")
    private val NON_CURRENCY_LATIN_WORDS = setOf(
        "ID", "DOC", "NO", "NUM", "OP", "TX", "REF", "ATM", "POS", "QR", "SMS", "MBK", "SUM", "ALL",
    )

    private data class ColumnMap(
        val dateCol: Int,
        val counterpartyCol: Int,
        val debitCol: Int,
        val creditCol: Int,
        val operationCol: Int,
        val currencyCol: Int?,
        val idCol: Int?,
    )

    fun parse(
        input: InputStream,
        limits: ImportLimits = ImportLimits(),
        isCancelled: () -> Boolean = { false },
    ): MbankStatement {
        val bytes = FormatDetector.readBounded(input, limits.maxFileBytes, isCancelled)
        return parse(bytes, limits, isCancelled)
    }

    fun parse(
        bytes: ByteArray,
        limits: ImportLimits = ImportLimits(),
        isCancelled: () -> Boolean = { false },
    ): MbankStatement {
        val format = FormatDetector.detect(bytes)
        val workbook = when (format) {
            SpreadsheetFormat.XLS_BIFF8 -> XlsBiff8Reader.read(bytes, limits, isCancelled)
            SpreadsheetFormat.XLSX -> XlsxStreamingReader.read(bytes, limits, isCancelled)
        }
        return parseWorkbook(workbook, isCancelled)
    }

    fun parseWorkbook(
        workbook: ParsedWorkbook,
        isCancelled: () -> Boolean = { false },
    ): MbankStatement {
        var accountHint: String? = null
        var openingBalanceMinor: Long? = null
        var closingBalanceMinor: Long? = null
        var declaredTotalDebitMinor: Long? = null
        var declaredTotalCreditMinor: Long? = null
        var totalDebitMinor = 0L
        var totalCreditMinor = 0L
        val allRows = ArrayList<MbankStatementRow>()
        var sawAnyHeader = false

        for (sheet in workbook.sheets) {
            if (isCancelled()) throw ImportCancelledException()
            if (sheet.rows.isEmpty()) continue

            // Re-check account, currency, and columns on EVERY sheet!
            var sheetCurrency: String? = null
            var columns: ColumnMap? = null

            for (row in sheet.rows) {
                if (isCancelled()) throw ImportCancelledException()
                val textValues = row.cells.values.mapNotNull(::cellAsPlainText)
                val joinedLower = textValues.joinToString(" ").lowercase()

                // 1. Check if this row is a header row (first or repeated header).
                val detectedHeader = tryMatchHeaderRow(row.cells, sheet.name, row.rowNumber1Based)
                if (detectedHeader != null) {
                    val isRepeatedHeader = columns != null
                    columns = detectedHeader
                    sawAnyHeader = true
                    if (isRepeatedHeader) {
                        // On repeated header, re-verify currency from scratch (do NOT silently carry over).
                        sheetCurrency = null
                    }
                    checkCurrencyTokens(row.cells, sheet.name, row.rowNumber1Based, allowUnlabeled = true)?.let { cur ->
                        sheetCurrency = cur
                    }
                    continue
                }

                // 2. Before the table header: extract metadata (account, currency, opening balance).
                if (columns == null) {
                    checkCurrencyTokens(row.cells, sheet.name, row.rowNumber1Based, allowUnlabeled = true)?.let { cur ->
                        sheetCurrency = cur
                    }
                    val extractedAccount = extractAccountHint(row.cells)
                    if (extractedAccount != null) {
                        if (accountHint != null && !accountHint.equals(extractedAccount, ignoreCase = true)) {
                            throw ImportFailureException(
                                sheet.name,
                                row.rowNumber1Based,
                                "Обнаружен другой банковский счёт («$extractedAccount» вместо «$accountHint»)",
                            )
                        }
                        accountHint = extractedAccount
                    }
                    if (isStrictSummaryRow(row, null, sheet.isDate1904, ::isOpeningBalanceLabel)) {
                        checkCurrencyTokens(row.cells, sheet.name, row.rowNumber1Based, allowUnlabeled = true)
                        openingBalanceMinor = extractSummaryAmount(row, sheet.name)
                    } else if (isStrictSummaryRow(row, null, sheet.isDate1904, ::isClosingBalanceLabel)) {
                        checkCurrencyTokens(row.cells, sheet.name, row.rowNumber1Based, allowUnlabeled = true)
                        closingBalanceMinor = extractSummaryAmount(row, sheet.name)
                    }
                    continue
                }

                // 3. After the table header: check for strict summary/footer rows ONLY when the row
                //    does NOT have a transaction date in dateCol (prevents skipping a real/broken operation).
                if (isStrictSummaryRow(row, columns, sheet.isDate1904, ::isClosingBalanceLabel)) {
                    checkCurrencyTokens(row.cells, sheet.name, row.rowNumber1Based, allowUnlabeled = true)
                    closingBalanceMinor = extractSummaryAmount(row, sheet.name)
                    continue
                }
                if (isStrictSummaryRow(row, columns, sheet.isDate1904, ::isOpeningBalanceLabel)) {
                    checkCurrencyTokens(row.cells, sheet.name, row.rowNumber1Based, allowUnlabeled = true)
                    openingBalanceMinor = extractSummaryAmount(row, sheet.name)
                    continue
                }
                if (isStrictSummaryRow(row, columns, sheet.isDate1904, ::isTotalsFooterLabel)) {
                    checkCurrencyTokens(row.cells, sheet.name, row.rowNumber1Based, allowUnlabeled = true)
                    val dCol = row.cells[columns.debitCol]
                    val cCol = row.cells[columns.creditCol]
                    if (dCol != null && dCol !is CellValue.Blank) {
                        declaredTotalDebitMinor = parseOptionalAmount(dCol, sheet.name, row.rowNumber1Based, "Итого Дебет")
                    }
                    if (cCol != null && cCol !is CellValue.Blank) {
                        declaredTotalCreditMinor = parseOptionalAmount(cCol, sheet.name, row.rowNumber1Based, "Итого Кредит")
                    }
                    continue
                }

                // 4. Transaction row: validate currency, date, single direction, amount, ID.
                val rowCurrency = resolveRowCurrency(
                    row = row,
                    currencyCol = columns.currencyCol,
                    sheetCurrency = sheetCurrency,
                    sheetName = sheet.name,
                )

                val dateCell = row.cells[columns.dateCol] ?: CellValue.Blank
                val date = ExcelDateConverter.fromCell(dateCell, sheet.isDate1904)
                    ?: throw ImportFailureException(
                        sheet.name,
                        row.rowNumber1Based,
                        "Некорректная или отсутствующая дата операции",
                    )

                val debitCell = row.cells[columns.debitCol] ?: CellValue.Blank
                val creditCell = row.cells[columns.creditCol] ?: CellValue.Blank

                val debitMinor = parseOptionalAmount(debitCell, sheet.name, row.rowNumber1Based, "Дебет")
                val creditMinor = parseOptionalAmount(creditCell, sheet.name, row.rowNumber1Based, "Кредит")

                val hasDebit = debitMinor != null && debitMinor > 0L
                val hasCredit = creditMinor != null && creditMinor > 0L

                if (hasDebit && hasCredit) {
                    throw ImportFailureException(
                        sheet.name,
                        row.rowNumber1Based,
                        "Одновременно заполнены Дебет и Кредит — допускается только одно ненулевое направление",
                    )
                }
                if (!hasDebit && !hasCredit) {
                    throw ImportFailureException(
                        sheet.name,
                        row.rowNumber1Based,
                        "Отсутствует ненулевая сумма (пропуск не равен нулю)",
                    )
                }

                val signedMinor: Long = if (hasDebit) {
                    totalDebitMinor = checkedAdd(totalDebitMinor, debitMinor!!, sheet.name, row.rowNumber1Based)
                    -debitMinor
                } else {
                    totalCreditMinor = checkedAdd(totalCreditMinor, creditMinor!!, sheet.name, row.rowNumber1Based)
                    creditMinor!!
                }

                val counterparty = cellAsPlainText(row.cells[columns.counterpartyCol] ?: CellValue.Blank)
                    ?.trim().orEmpty()
                val operationText = cellAsPlainText(row.cells[columns.operationCol] ?: CellValue.Blank)
                    ?.trim().orEmpty()

                val idCell = columns.idCol?.let { row.cells[it] } ?: CellValue.Blank
                val (reliableId, rawId) = extractBankId(idCell)

                allRows.add(
                    MbankStatementRow(
                        sheetName = sheet.name,
                        rowNumber1Based = row.rowNumber1Based,
                        date = date,
                        counterparty = counterparty,
                        signedMinor = signedMinor,
                        operationText = operationText,
                        currency = rowCurrency,
                        reliableBankId = reliableId,
                        rawBankId = rawId,
                    ),
                )
            }

            if (columns == null) {
                throw ImportFailureException(
                    sheet.name,
                    sheet.rows.first().rowNumber1Based,
                    "На непустом листе не найден заголовок таблицы выписки",
                )
            }
            if (sheetCurrency == null && columns.currencyCol == null) {
                throw ImportFailureException(
                    sheet.name,
                    null,
                    "Валюта выписки не указана (ожидается $SUPPORTED_CURRENCY)",
                )
            }
        }

        if (!sawAnyHeader) {
            throw ImportFailureException(
                null,
                null,
                "Не найден заголовок таблицы выписки (Дата, Получатель/Плательщик, Дебет, Кредит, Операция)",
            )
        }

        val balanceMatches: Boolean? = if (openingBalanceMinor != null && closingBalanceMinor != null) {
            val withCredits = checkedAdd(openingBalanceMinor, totalCreditMinor, null, null)
            val expectedClosing = checkedSub(withCredits, totalDebitMinor, null, null)
            expectedClosing == closingBalanceMinor
        } else {
            null
        }
        val debitMatches = declaredTotalDebitMinor == null || declaredTotalDebitMinor == totalDebitMinor
        val creditMatches = declaredTotalCreditMinor == null || declaredTotalCreditMinor == totalCreditMinor
        val arithmeticValid: Boolean? = when {
            balanceMatches == null && declaredTotalDebitMinor == null && declaredTotalCreditMinor == null -> null
            else -> (balanceMatches ?: true) && debitMatches && creditMatches
        }

        return MbankStatement(
            format = workbook.format,
            accountHint = accountHint,
            currency = SUPPORTED_CURRENCY,
            openingBalanceMinor = openingBalanceMinor,
            closingBalanceMinor = closingBalanceMinor,
            totalDebitMinor = totalDebitMinor,
            totalCreditMinor = totalCreditMinor,
            arithmeticValid = arithmeticValid,
            rows = allRows,
            decompressedBytes = workbook.decompressedBytes,
        )
    }

    /**
     * Classifies incoming rows against confirmed rows on a specific [accountKey]:
     * - Same account + same reliableBankId + same date/amount/currency -> MATCHED (0 new postings).
     * - Same account + same reliableBankId + DIFFERENT date/amount/currency -> CONFLICT (must show user).
     * - Without reliableBankId: exact confirmed fingerprint on same account -> MATCHED; otherwise NEW.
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
                                reason = "Конфликт по ID «$id»: дата, сумма или валюта отличаются от подтверждённой записи",
                            ),
                        )
                    }
                }
            } else {
                val fp = fingerprintKey(incomingAccountKey, row)
                val remaining = existingNoIdCounts[fp] ?: 0
                if (remaining > 0) {
                    existingNoIdCounts[fp] = remaining - 1
                    outcomes.add(OverlapOutcome(row, OverlapClassification.MATCHED))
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
            .filter { it.classification == OverlapClassification.NEW }
            .map { it.row }

    private fun fingerprintKey(accountKey: String, row: MbankStatementRow): String =
        "$accountKey|${row.date}|${row.signedMinor}|${row.currency}|${row.counterparty}|${row.operationText}"

    private fun tryMatchHeaderRow(cells: Map<Int, CellValue>, sheetName: String, rowNum: Int): ColumnMap? {
        var dateCol = -1
        var counterpartyCol = -1
        var debitCol = -1
        var creditCol = -1
        var operationCol = -1
        var currencyCol: Int? = null
        var idCol: Int? = null

        var duplicateError: String? = null

        for ((colIdx, cell) in cells) {
            val label = cellAsPlainText(cell)?.trim()?.lowercase() ?: continue
            when {
                label == "дата" || label.startsWith("дата ") -> {
                    if (dateCol >= 0) duplicateError = "Дублируется столбец «Дата»" else dateCol = colIdx
                }
                label.contains("получател") || label.contains("плательщик") || label.contains("контрагент") -> {
                    if (counterpartyCol >= 0) duplicateError = "Дублируется столбец «Получатель/Плательщик»"
                    else counterpartyCol = colIdx
                }
                label == "дебет" || label.startsWith("дебет") || label.contains("списан") -> {
                    if (debitCol >= 0) duplicateError = "Дублируется столбец «Дебет»" else debitCol = colIdx
                }
                label == "кредит" || label.startsWith("кредит") || label.contains("зачислен") -> {
                    if (creditCol >= 0) duplicateError = "Дублируется столбец «Кредит»" else creditCol = colIdx
                }
                label == "операция" || label.contains("описание") || label.contains("назначение") -> {
                    if (operationCol >= 0) duplicateError = "Дублируется столбец «Операция»" else operationCol = colIdx
                }
                label == "валюта" || label == "currency" -> {
                    if (currencyCol != null) duplicateError = "Дублируется столбец «Валюта»" else currencyCol = colIdx
                }
                label == "id" || label == "ид" || label.contains("номер документа") || label.contains("bankid") -> {
                    if (idCol != null) duplicateError = "Дублируется столбец «ID»" else idCol = colIdx
                }
            }
        }

        val matchedRequired = dateCol >= 0 && counterpartyCol >= 0 && debitCol >= 0 && creditCol >= 0 && operationCol >= 0
        if (!matchedRequired) return null
        if (duplicateError != null) {
            throw ImportFailureException(sheetName, rowNum, duplicateError)
        }
        return ColumnMap(
            dateCol = dateCol,
            counterpartyCol = counterpartyCol,
            debitCol = debitCol,
            creditCol = creditCol,
            operationCol = operationCol,
            currencyCol = currencyCol,
            idCol = idCol,
        )
    }

    private fun extractAccountHint(cells: Map<Int, CellValue>): String? {
        val entries = cells.entries.sortedBy { it.key }
        for ((idx, entry) in entries.withIndex()) {
            val text = cellAsPlainText(entry.value)?.trim() ?: continue
            val lower = text.lowercase()
            if (lower.contains("счёт") || lower.contains("счет") || lower.contains("account")) {
                val nextText = entries.getOrNull(idx + 1)?.value?.let(::cellAsPlainText)?.trim()
                if (!nextText.isNullOrEmpty() && !nextText.lowercase().contains("валют")) {
                    return nextText
                }
                val afterColon = text.substringAfter(':', "").trim()
                if (afterColon.isNotEmpty()) return afterColon
            }
        }
        return null
    }

    /**
     * Checks cells for currency declarations. Rejects ANY 3-letter uppercase ISO currency code
     * (e.g. USD, EUR, RUB, CHF, TRY) other than KGS when it appears in a currency context or
     * as a standalone currency token.
     */
    private fun checkCurrencyTokens(
        cells: Map<Int, CellValue>,
        sheetName: String,
        rowNum: Int,
        allowUnlabeled: Boolean,
    ): String? {
        var sawKgs = false
        val entries = cells.entries.sortedBy { it.key }
        for ((idx, entry) in entries.withIndex()) {
            val raw = cellAsPlainText(entry.value)?.trim() ?: continue
            val lower = raw.lowercase()
            val isCurrencyLabelCell = lower.contains("валют") || lower.contains("currency")
            val tokens = raw.split(Regex("[^A-Za-zА-Яа-яЁё0-9]+")).filter { it.isNotEmpty() }

            if (isCurrencyLabelCell) {
                // Inspect tokens in this cell AND the next cell (e.g. ["Валюта:", "CHF"]).
                val candidateTokens = ArrayList<String>(tokens)
                entries.getOrNull(idx + 1)?.value?.let(::cellAsPlainText)?.trim()?.let { next ->
                    candidateTokens.addAll(next.split(Regex("[^A-Za-zА-Яа-яЁё0-9]+")).filter { it.isNotEmpty() })
                }
                for (tok in candidateTokens) {
                    val up = tok.uppercase()
                    if (up == SUPPORTED_CURRENCY || up == "СОМ") {
                        sawKgs = true
                    } else if (ISO_CURRENCY_TOKEN_REGEX.matches(tok) && up !in NON_CURRENCY_LATIN_WORDS) {
                        throw ImportFailureException(
                            sheetName,
                            rowNum,
                            "Обнаружена неподдерживаемая валюта «$up» (допускается только $SUPPORTED_CURRENCY)",
                        )
                    }
                }
            } else if (allowUnlabeled) {
                for (tok in tokens) {
                    if (tok == SUPPORTED_CURRENCY) {
                        sawKgs = true
                    } else if (ISO_CURRENCY_TOKEN_REGEX.matches(tok) && tok !in NON_CURRENCY_LATIN_WORDS) {
                        throw ImportFailureException(
                            sheetName,
                            rowNum,
                            "Обнаружена неподдерживаемая валюта «$tok» (допускается только $SUPPORTED_CURRENCY)",
                        )
                    }
                }
            }
        }
        return if (sawKgs) SUPPORTED_CURRENCY else null
    }

    private fun resolveRowCurrency(
        row: ParsedRow,
        currencyCol: Int?,
        sheetCurrency: String?,
        sheetName: String,
    ): String {
        if (currencyCol != null) {
            val cellText = cellAsPlainText(row.cells[currencyCol] ?: CellValue.Blank)?.trim()?.uppercase()
            if (cellText.isNullOrEmpty()) {
                return sheetCurrency ?: throw ImportFailureException(
                    sheetName,
                    row.rowNumber1Based,
                    "Не указана валюта строки (ожидается $SUPPORTED_CURRENCY)",
                )
            }
            if (cellText != SUPPORTED_CURRENCY && cellText != "СОМ") {
                throw ImportFailureException(
                    sheetName,
                    row.rowNumber1Based,
                    "Неподдерживаемая валюта «$cellText» (допускается только $SUPPORTED_CURRENCY)",
                )
            }
            return SUPPORTED_CURRENCY
        }
        return sheetCurrency ?: throw ImportFailureException(
            sheetName,
            row.rowNumber1Based,
            "Неизвестная валюта выписки (ожидается $SUPPORTED_CURRENCY)",
        )
    }

    /**
     * Strict summary/footer check: a row is NEVER treated as a summary/footer if it has a valid
     * transaction date in [columns.dateCol]. Moreover, the summary label must appear in the first
     * non-empty cell of the row (not buried in a transaction description/operation column).
     */
    private fun isStrictSummaryRow(
        row: ParsedRow,
        columns: ColumnMap?,
        isDate1904: Boolean,
        labelMatcher: (String) -> Boolean,
    ): Boolean {
        if (columns != null) {
            val dateCell = row.cells[columns.dateCol]
            if (dateCell != null && dateCell !is CellValue.Blank) {
                // If dateCol is populated with a valid date, this is a transaction row, NEVER a footer.
                if (ExcelDateConverter.fromCell(dateCell, isDate1904) != null) {
                    return false
                }
            }
        }
        val firstCell = row.cells.entries.minByOrNull { it.key }?.value ?: return false
        val firstText = cellAsPlainText(firstCell)?.trim()?.lowercase() ?: return false
        return labelMatcher(firstText)
    }

    private fun isOpeningBalanceLabel(lower: String): Boolean =
        lower.startsWith("входящий остаток") ||
            lower.startsWith("начальный остаток") ||
            lower.startsWith("остаток на начало")

    private fun isClosingBalanceLabel(lower: String): Boolean =
        lower.startsWith("исходящий остаток") ||
            lower.startsWith("конечный остаток") ||
            lower.startsWith("остаток на конец")

    private fun isTotalsFooterLabel(lower: String): Boolean =
        lower.startsWith("итого") || lower.startsWith("всего обороты")

    private fun extractSummaryAmount(row: ParsedRow, sheetName: String): Long {
        for (cell in row.cells.values) {
            when (cell) {
                is CellValue.NumberValue -> {
                    return parseNumericCellToTyiyn(cell, sheetName, row.rowNumber1Based, allowZero = true)
                }
                is CellValue.Text -> {
                    val trimmed = cell.value.trim()
                    if (trimmed.isNotEmpty() && trimmed[0].isDigit()) {
                        val parsed = MoneyParser.parseTyiyn(trimmed, allowZero = true)
                        if (parsed is AmountParseResult.Valid) return parsed.minorUnits
                    }
                }
                else -> Unit
            }
        }
        throw ImportFailureException(sheetName, row.rowNumber1Based, "Не удалось прочитать сумму остатка")
    }

    private fun parseOptionalAmount(
        cell: CellValue,
        sheetName: String,
        rowNum: Int,
        columnLabel: String,
    ): Long? = when (cell) {
        CellValue.Blank -> null
        is CellValue.NumberValue -> parseNumericCellToTyiyn(cell, sheetName, rowNum, allowZero = true)
        is CellValue.Text -> {
            val trimmed = cell.value.trim()
            if (trimmed.isEmpty()) {
                null
            } else {
                when (val res = MoneyParser.parseTyiyn(trimmed, allowZero = true)) {
                    is AmountParseResult.Valid -> res.minorUnits
                    is AmountParseResult.Invalid -> throw ImportFailureException(
                        sheetName,
                        rowNum,
                        "Некорректная сумма в столбце «$columnLabel»: «$trimmed» (${res.reason})",
                    )
                }
            }
        }
        is CellValue.BooleanValue -> throw ImportFailureException(
            sheetName,
            rowNum,
            "Логическое значение в столбце суммы «$columnLabel»",
        )
    }

    private fun parseNumericCellToTyiyn(
        cell: CellValue.NumberValue,
        sheetName: String,
        rowNum: Int,
        allowZero: Boolean,
    ): Long {
        if (!cell.numericValue.isFinite() || abs(cell.numericValue) > 1e17) {
            throw ImportFailureException(sheetName, rowNum, "Числовая сумма вне допустимого диапазона")
        }
        val bd = try {
            BigDecimal(cell.plainText).stripTrailingZeros()
        } catch (e: Exception) {
            throw ImportFailureException(sheetName, rowNum, "Некорректное число: ${cell.plainText}", e)
        }
        if (abs(bd.scale()) > 20) {
            throw ImportFailureException(sheetName, rowNum, "Недопустимый масштаб числовой суммы")
        }
        val normalized = bd.toPlainString()
        if (normalized.startsWith("-")) {
            throw ImportFailureException(sheetName, rowNum, "Отрицательная сумма в ячейке направления: $normalized")
        }
        return when (val res = MoneyParser.parseTyiyn(normalized, allowZero = allowZero)) {
            is AmountParseResult.Valid -> res.minorUnits
            is AmountParseResult.Invalid -> throw ImportFailureException(
                sheetName,
                rowNum,
                "Некорректная числовая сумма «$normalized» (${res.reason})",
            )
        }
    }

    private fun extractBankId(cell: CellValue): Pair<String?, String?> = when (cell) {
        CellValue.Blank -> null to null
        is CellValue.Text -> {
            val trimmed = cell.value.trim()
            if (trimmed.isEmpty()) {
                null to null
            } else if (SCIENTIFIC_NUMBER_REGEX.matches(trimmed)) {
                // Full-string scientific notation (e.g. "1.23E+15") indicates truncated numeric ID.
                null to trimmed
            } else {
                trimmed to trimmed
            }
        }
        is CellValue.NumberValue -> {
            // Numeric cell loses leading zeros / precision — mark as unreliable.
            null to cell.plainText
        }
        is CellValue.BooleanValue -> null to null
    }

    private fun cellAsPlainText(cell: CellValue): String? = when (cell) {
        CellValue.Blank -> null
        is CellValue.Text -> cell.value
        is CellValue.NumberValue -> cell.plainText
        is CellValue.BooleanValue -> cell.value.toString()
    }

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
