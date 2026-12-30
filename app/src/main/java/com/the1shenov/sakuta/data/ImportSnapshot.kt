package com.the1shenov.sakuta.data

import com.the1shenov.sakuta.domain.*
import com.the1shenov.sakuta.importing.MbankStatement
import com.the1shenov.sakuta.importing.MbankStatementRow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.math.BigDecimal
import java.time.LocalDate

/** Matching is scoped to one account and a consistent revision. Similarity never removes a row. */
internal class ImportSnapshot(
    private val account: Account,
    private val accounts: List<Account>,
    private val meta: DatasetMeta,
    private val fingerprint: String,
    private val previousId: String?,
    private val replay: Reconciliation?,
    private val operations: Map<String, Operation>,
    private val postings: List<Posting>,
    private val imported: List<ImportRowEntity>,
    private val allocations: Map<String, List<AllocationEntity>>,
) {
    private val byPosting = postings.associateBy { it.id }
    private val numbers = postings.mapIndexed { i, p -> p.id to (i + 1) }.toMap()
    private val byId = imported.filter { it.bankId != null }.groupBy { it.bankId }
    private val byLocation = imported.filter { it.batchId == previousId }.associateBy {
        Triple(it.sheetName, it.sectionIndex, it.rowNumber)
    }
    private val assigned = buildMap<String, String> {
        for (row in imported) row.bankId?.let { id ->
            for (link in allocations[row.id].orEmpty()) put(link.postingId, id)
        }
    }
    private val pending = postings.filter { it.status == PostingStatus.PENDING }.groupBy { it.signedMinor }
    private val byDateAmount = postings.groupBy {
        (if (it.status == PostingStatus.PENDING) operations[it.operationId]?.occurredOn else it.postedOn ?: operations[it.operationId]?.occurredOn) to it.signedMinor
    }
    private val purchases = postings.filter { active(it) && operations[it.operationId]?.kind == OperationKind.EXPENSE }
        .sortedByDescending { operations[it.operationId]?.occurredOn }
    private val fees = postings.filter { active(it) && it.role == PostingRole.FEE }
        .groupBy { operations[it.operationId]?.originalId }
    private val transfers = postings.filter { active(it) && it.role == PostingRole.TRANSFER_OUT }
        .groupBy { operations[it.operationId]?.occurredOn }

    private fun active(p: Posting) = p.status != PostingStatus.CANCELLED && operations[p.operationId]?.cancelled == false
    private fun title(p: Posting): String {
        val op = operations.getValue(p.operationId)
        val note = op.note.take(48).ifBlank { "Без заметки" }
        return "№${numbers[p.id]} · ${op.occurredOn} · ${BigDecimal.valueOf(p.signedMinor, 2).toPlainString()} сом · $note"
    }

    suspend fun build(s: MbankStatement, hint: String?): ImportPreview {
        if (s.rows.isEmpty() || s.currency != "KGS") throw ImportProblem("Нужна непустая выписка в KGS")
        if (s.rows.size > 10_000) throw ImportProblem("Разделите выписку на периоды до 10 000 операций")
        val start = s.periodStart ?: s.rows.minOf { it.postedOn ?: it.date }
        val end = s.periodEnd ?: s.rows.maxOf { it.postedOn ?: it.date }
        val ids = HashSet<String>()
        val counts = s.rows.groupingBy { it.date to it.signedMinor }.eachCount()
        val lines = ArrayList<PreviewLine>()
        var budget = 100_000
        val debits = s.rows.indices.filter { s.rows[it].signedMinor < 0 }
        for (row in s.rows) {
            currentCoroutineContext().ensureActive()
            val line = when {
                row.date < account.openingOn || (row.postedOn ?: row.date) < account.openingOn ->
                    errorLine(row, "Операция раньше начального остатка счёта")
                row.reliableBankId != null && !ids.add(row.reliableBankId) ->
                    errorLine(row, "Повтор банковского ID внутри файла")
                previousId != null ->
                    match(row, listOfNotNull(byLocation[Triple(row.sheetName, row.section, row.rowNumber1Based)]))
                row.reliableBankId != null && row.reliableBankId in byId ->
                    match(row, byId.getValue(row.reliableBankId))
                else -> options(row, s.rows, debits, counts.getValue(row.date to row.signedMinor) > 1)
            }
            budget -= line.options.size
            if (budget < 0) throw ImportProblem("Слишком много вариантов связей. Выберите более короткий период")
            lines.add(line)
        }
        return ImportPreview(
            account, s, lines, s.rows.any { it.postedOn == null }, start, end,
            LedgerCalculator.postedBalanceBeforeStartOfDay(account, operations, postings, start),
            hint?.takeIf { it.length > 4 }?.let { "•••• ${it.takeLast(4)}" },
            meta, fingerprint, replay,
        )
    }

    private fun errorLine(row: MbankStatementRow, text: String) = PreviewLine(row, null, emptyList(), text)

    private fun match(row: MbankStatementRow, prior: List<ImportRowEntity>): PreviewLine {
        val bad = errorLine(row, "Конфликт с ранее загруженной строкой. Проверьте даты, сумму и связи")
        if (prior.isEmpty()) return bad
        var expected: Map<String, Long>? = null
        for (old in prior) {
            if (old.currency != row.currency || old.signedMinor != row.signedMinor ||
                old.postedOn != (row.postedOn ?: row.date).toString() ||
                old.occurredOn != (if (row.usedPostingDate) null else row.date.toString()) ||
                old.bankId != row.reliableBankId) return bad
            val refs = allocations[old.id].orEmpty().associate { it.postingId to it.signedMinor }
            if (refs.isEmpty() || (expected != null && expected != refs) ||
                CheckedMoneyMath.sumExact(refs.values) != row.signedMinor) return bad
            for ((id, amount) in refs) {
                val p = byPosting[id] ?: return bad
                if (!active(p) || p.postedOn?.toString() != old.postedOn || p.signedMinor != amount) return bad
            }
            expected = refs
        }
        val fixed = ImportChoice("Уже учтено", ImportRowDecision.DUPLICATE, allocations = checkNotNull(expected).toList())
        return PreviewLine(row, fixed, listOf(fixed))
    }

    private fun options(
        row: MbankStatementRow,
        rows: List<MbankStatementRow>,
        debits: List<Int>,
        repeated: Boolean,
    ): PreviewLine {
        val amount = row.signedMinor
        val date = row.postedOn ?: row.date
        val id = row.reliableBankId
        val choices = ArrayList<ImportChoice>()
        val candidates = (byDateAmount[date to amount].orEmpty() +
            (if (date != row.date) byDateAmount[row.date to amount].orEmpty() else emptyList()) +
            pending[amount].orEmpty().filter { operations.getValue(it.operationId).occurredOn <= date }).distinctBy { it.id }
        var truncated = false
        var cancelled = false
        fun canUse(p: Posting) = (p.status == PostingStatus.PENDING || p.postedOn == date) &&
            (id == null || assigned[p.id] == null || assigned[p.id] == id)
        for (p in candidates) {
            if (!active(p)) {
                cancelled = true
                continue
            }
            if (!canUse(p)) continue
            choices += ImportChoice("Связать · ${title(p)}", ImportRowDecision.LINKED,
                allocations = listOf(p.id to amount))
        }
        // A cash withdrawal and its separate fee can be represented by a single bank debit.
        for (p in transfers[row.date].orEmpty()) {
            if (amount >= 0 || !canUse(p)) continue
            for (fee in fees[p.operationId].orEmpty()) {
                if (canUse(fee) && CheckedMoneyMath.addExact(p.signedMinor, fee.signedMinor) == amount) {
                    choices += ImportChoice("Связать перевод и комиссию · ${title(p)}",
                        ImportRowDecision.LINKED, allocations = listOf(p.id to p.signedMinor, fee.id to fee.signedMinor))
                }
            }
        }
        val ambiguous = choices.isNotEmpty() || cancelled
        val simple = if (amount < 0) ImportChoice(
            if (ambiguous) "Оставить обе · новый расход" else "Новый расход",
            ImportRowDecision.NEW, OperationKind.EXPENSE,
        ) else ImportChoice("Новый доход", ImportRowDecision.NEW, OperationKind.INCOME)
        choices += simple
        val otherAccounts = accounts.filter { it.id != account.id && !it.archived && it.currency == "KGS" && it.openingOn <= row.date }
        for (other in otherAccounts) {
            val direction = if (amount < 0) "на" else "со счёта"
            choices += ImportChoice("Перевод $direction ${other.name}", ImportRowDecision.NEW, OperationKind.TRANSFER, target = other.id)
        }
        if (amount > 0) {
            for (p in purchases) {
                if (operations.getValue(p.operationId).occurredOn <= row.date && p.signedMinor <= -amount) {
                    choices += ImportChoice("Возврат · ${title(p)}", ImportRowDecision.NEW, OperationKind.REFUND, target = p.operationId)
                }
                if (choices.size > 100) {
                    truncated = true
                    break
                }
            }
        } else {
            for (p in transfers[row.date].orEmpty()) {
                choices += ImportChoice("Комиссия · ${title(p)}", ImportRowDecision.NEW, OperationKind.FEE, target = p.operationId)
            }
        }
        val sources = when {
            amount > 0 -> debits.asReversed()
            otherAccounts.isNotEmpty() && row.operationText.contains("комис", ignoreCase = true) -> debits.asReversed()
            else -> emptyList()
        }
        for (i in sources) {
            val source = rows[i]
            if (source === row) continue
            if (source.date > row.date || (amount > 0 && source.signedMinor > -amount) ||
                (amount < 0 && source.date != row.date)) continue
            val reference = "${source.sheetName} · строка ${source.rowNumber1Based} · ${BigDecimal.valueOf(source.signedMinor, 2)} сом · ${source.operationText.take(32)}"
            if (amount > 0 && source.date <= row.date && source.signedMinor <= -amount) {
                choices += ImportChoice("Возврат · $reference", ImportRowDecision.NEW, OperationKind.REFUND, sourceIndex = i)
            } else if (amount < 0 && otherAccounts.isNotEmpty() && source.date == row.date) {
                choices += ImportChoice("Комиссия за перевод · $reference", ImportRowDecision.NEW, OperationKind.FEE, sourceIndex = i)
            }
            if (choices.size > 100) {
                    truncated = true
                    break
                }
        }
        val warning = when {
            truncated -> "Показаны не все связи. Для отсутствующей операции уточните период выписки"
            cancelled -> "Есть отменённая операция. Автоматической связи нет"
            ambiguous -> "Возможное совпадение. Выберите связь или отдельную запись"
            repeated && id == null -> "Похожая строка в этом файле. Учтена отдельно"
            else -> null
        }
        val requiresChoice = amount > 0 || ambiguous ||
            Regex("перевод|комисси|сняти|возврат|transfer|fee|refund", RegexOption.IGNORE_CASE)
                .containsMatchIn(row.operationText + " " + row.counterparty)
        return PreviewLine(row, simple.takeUnless { requiresChoice }, choices, warning = warning)
    }
}
