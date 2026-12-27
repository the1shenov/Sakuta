package com.the1shenov.sakuta.domain

import java.math.BigInteger
import java.time.LocalDate

data class ReconciliationCheckInput(
    val account: Account,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val statementOpeningMinor: Long?,
    val statementClosingMinor: Long,
    val statementDeclaredDebitMinor: Long? = null,
    val statementDeclaredCreditMinor: Long? = null,
    val batchRows: List<ImportRow>,
    val batchAllocations: List<Allocation>,
    val accountPostings: List<Posting>,
    val operationsById: Map<String, Operation>,
    val hasUnresolvedConflicts: Boolean = false,
    val dateSemantics: DateSemantics = DateSemantics.OCCURRED,
)

data class ReconciliationResult(
    val status: ReconciliationStatus,
    val calculatedClosingMinor: Long,
    val externalClosingMinor: Long,
    /** Difference = calculated - bank (AGENTS.md §4.5 & T07). */
    val discrepancyMinor: Long,
    val unmatchedStatementRowIds: List<String>,
    val unmatchedPostedPostingIds: List<String>,
    val reasons: List<String>,
)

/**
 * Pure domain bank-statement reconciliation verifier (AGENTS.md §4.5 & T07).
 *
 * "RECONCILED" is returned ONLY when ALL checks pass with zero hidden adjustments:
 * 1. Date semantics are known (not UNKNOWN) and periodStart <= periodEnd.
 * 2. Account is KGS, periodStart >= account.openingOn, AND statementOpeningMinor is present and matches
 *    the calculated posted balance strictly before periodStart.
 * 3. No unresolved conflicts and no skipped financial rows in the batch.
 * 4. Currency and full-file arithmetic (opening + credits - debits == closing) and declared turnovers
 *    are verified across ALL financial rows (including SKIPPED rows).
 * 5. Bidirectional posted-movement match in [periodStart..periodEnd]:
 *    - Every statement row has non-null postedOn in [periodStart..periodEnd], sum(allocations) == row.signedMinor
 *      on same account/sign/currency, and each allocated posting has postedOn == row.postedOn.
 *    - Every active POSTED posting on the account with postedOn in [periodStart..periodEnd] is fully
 *      allocated in this batch (catches extra +100 and -100 postings even when closing balance matches!).
 * 6. Calculated posted closing balance equals statementClosingMinor (discrepancyMinor == 0).
 */
object ReconciliationEngine {

    fun evaluate(input: ReconciliationCheckInput): ReconciliationResult {
        val reasons = mutableListOf<String>()
        var primaryStatus: ReconciliationStatus? = null
        fun fail(status: ReconciliationStatus, reason: String) {
            if (primaryStatus == null) primaryStatus = status
            reasons.add(reason)
        }

        val calculatedClosing = LedgerCalculator.accountBalanceThrough(
            account = input.account,
            operationsById = input.operationsById,
            postings = input.accountPostings,
            throughDate = input.periodEnd,
            usePostedDate = true,
        )
        val discrepancy = CheckedMoneyMath.subtractExact(calculatedClosing, input.statementClosingMinor)

        // 1. Date semantics and period ordering check
        if (input.dateSemantics == DateSemantics.UNKNOWN) {
            fail(ReconciliationStatus.UNKNOWN_DATE_SEMANTICS, "Неизвестная семантика даты исключает статус «Сверено»")
        }
        if (input.periodStart > input.periodEnd) {
            fail(
                ReconciliationStatus.INVALID_OPENING,
                "Начало периода (${input.periodStart}) позже конца периода (${input.periodEnd})",
            )
        }

        // 2. Currency and opening boundary check (opening balance MUST be known and verified for RECONCILED)
        if (input.account.currency != LedgerConstants.CURRENCY_KGS) {
            fail(ReconciliationStatus.INVALID_OPENING, "Счёт не в валюте KGS")
        }
        val expectedOpening = LedgerCalculator.postedBalanceBeforeStartOfDay(
            account = input.account,
            operationsById = input.operationsById,
            postings = input.accountPostings,
            beforeDate = input.periodStart,
        )
        if (expectedOpening == null) {
            fail(
                ReconciliationStatus.INVALID_OPENING,
                "Начало периода (${input.periodStart}) раньше даты начального остатка счёта (${input.account.openingOn})",
            )
        } else if (input.statementOpeningMinor == null) {
            fail(
                ReconciliationStatus.INVALID_OPENING,
                "Отсутствует начальный остаток выписки — статус «Сверено» невозможен",
            )
        } else if (expectedOpening != input.statementOpeningMinor) {
            fail(
                ReconciliationStatus.INVALID_OPENING,
                "Начальный остаток выписки (${input.statementOpeningMinor}) не совпадает с расчётным ($expectedOpening)",
            )
        }

        // 3. Conflicts check
        val hasRowConflict = input.batchRows.any { it.decision == ImportRowDecision.CONFLICT }
        if (input.hasUnresolvedConflicts || hasRowConflict) {
            fail(ReconciliationStatus.CONFLICTS_PRESENT, "Есть неразрешённые конфликты строк выписки")
        }

        // 4. Currency & full-file arithmetic across ALL rows (NEVER skip SKIPPED rows in currency/arithmetic!)
        var rowsDebitBig = BigInteger.ZERO
        var rowsCreditBig = BigInteger.ZERO
        var skippedFinancialRows = 0
        for (row in input.batchRows) {
            if (row.currency != input.account.currency) {
                fail(ReconciliationStatus.ARITHMETIC_MISMATCH, "Валюта строки ${row.id} (${row.currency}) не совпадает со счётом")
            }
            if (row.decision == ImportRowDecision.SKIPPED) {
                skippedFinancialRows += 1
            }
            if (row.signedMinor < 0L) {
                rowsDebitBig = rowsDebitBig.add(BigInteger.valueOf(row.signedMinor).negate())
            } else if (row.signedMinor > 0L) {
                rowsCreditBig = rowsCreditBig.add(BigInteger.valueOf(row.signedMinor))
            }
        }
        val rowsDebit = CheckedMoneyMath.toExactLong(rowsDebitBig)
        val rowsCredit = CheckedMoneyMath.toExactLong(rowsCreditBig)

        if (skippedFinancialRows > 0) {
            fail(
                ReconciliationStatus.UNMATCHED_POSTINGS,
                "Пропущены финансовые строки выписки ($skippedFinancialRows) — полная сверка невозможна",
            )
        }
        if (input.statementDeclaredDebitMinor != null && input.statementDeclaredDebitMinor != rowsDebit) {
            fail(
                ReconciliationStatus.ARITHMETIC_MISMATCH,
                "Оборот по дебету выписки (${input.statementDeclaredDebitMinor}) не равен сумме строк ($rowsDebit)",
            )
        }
        if (input.statementDeclaredCreditMinor != null && input.statementDeclaredCreditMinor != rowsCredit) {
            fail(
                ReconciliationStatus.ARITHMETIC_MISMATCH,
                "Оборот по кредиту выписки (${input.statementDeclaredCreditMinor}) не равен сумме строк ($rowsCredit)",
            )
        }
        if (input.statementOpeningMinor != null) {
            val expectedStmtClose = CheckedMoneyMath.toExactLong(
                BigInteger.valueOf(input.statementOpeningMinor)
                    .add(rowsCreditBig)
                    .subtract(rowsDebitBig),
            )
            if (expectedStmtClose != input.statementClosingMinor) {
                fail(
                    ReconciliationStatus.ARITHMETIC_MISMATCH,
                    "Арифметика файла не сходится: начало + кредит − дебет = $expectedStmtClose != ${input.statementClosingMinor}",
                )
            }
        }

        // 5. Bidirectional posted movements & allocations check across ALL rows
        val postingsById = input.accountPostings.associateBy { it.id }
        val allocationsByRowId = input.batchAllocations.groupBy { it.rowId }
        val allocatedPerPostingInBatch = HashMap<String, BigInteger>()
        val unmatchedRowIds = mutableListOf<String>()

        for (row in input.batchRows) {
            val rowPostedOn = row.postedOn
            if (row.decision == ImportRowDecision.SKIPPED ||
                rowPostedOn == null ||
                rowPostedOn < input.periodStart ||
                rowPostedOn > input.periodEnd
            ) {
                unmatchedRowIds.add(row.id)
                continue
            }
            val allocs = allocationsByRowId[row.id].orEmpty()
            var allocSumBig = BigInteger.ZERO
            var validRow = allocs.isNotEmpty()
            for (alloc in allocs) {
                val posting = postingsById[alloc.postingId]
                val op = posting?.let { input.operationsById[it.operationId] }
                if (posting == null || op == null || op.cancelled || posting.status != PostingStatus.POSTED) {
                    validRow = false
                    continue
                }
                if (posting.accountId != input.account.id) {
                    validRow = false
                    continue
                }
                if (signum(alloc.signedMinor) == 0 || signum(alloc.signedMinor) != signum(row.signedMinor) ||
                    signum(alloc.signedMinor) != signum(posting.signedMinor)
                ) {
                    validRow = false
                    continue
                }
                // Exact bank posting date match required.
                val postedOn = posting.postedOn
                if (postedOn == null || postedOn != rowPostedOn || postedOn < input.periodStart || postedOn > input.periodEnd) {
                    validRow = false
                    continue
                }
                val allocBig = BigInteger.valueOf(alloc.signedMinor)
                allocSumBig = allocSumBig.add(allocBig)
                val prev = allocatedPerPostingInBatch[posting.id] ?: BigInteger.ZERO
                allocatedPerPostingInBatch[posting.id] = prev.add(allocBig)
            }
            val allocSum = CheckedMoneyMath.toExactLong(allocSumBig)
            if (!validRow || allocSum != row.signedMinor) {
                unmatchedRowIds.add(row.id)
            }
        }
        if (unmatchedRowIds.isNotEmpty()) {
            fail(
                ReconciliationStatus.UNMATCHED_POSTINGS,
                "Есть неподтверждённые или некорректно связанные строки выписки (${unmatchedRowIds.size})",
            )
        }

        // Reverse direction: every active POSTED posting in [periodStart..periodEnd] must be fully matched!
        val unmatchedPostingIds = mutableListOf<String>()
        for (posting in input.accountPostings) {
            if (posting.accountId != input.account.id) continue
            if (posting.status != PostingStatus.POSTED) continue
            val op = input.operationsById[posting.operationId] ?: continue
            if (op.cancelled) continue
            val postedOn = posting.postedOn ?: continue
            if (postedOn < input.periodStart || postedOn > input.periodEnd) continue

            val allocated = allocatedPerPostingInBatch[posting.id] ?: BigInteger.ZERO
            if (allocated != BigInteger.valueOf(posting.signedMinor)) {
                unmatchedPostingIds.add(posting.id)
            }
        }
        if (unmatchedPostingIds.isNotEmpty()) {
            fail(
                ReconciliationStatus.UNMATCHED_POSTINGS,
                "Обнаружены лишние или неполностью сверенные проведённые движения в БД (${unmatchedPostingIds.size})",
            )
        }

        // 6. External closing balance check
        if (discrepancy != 0L) {
            fail(
                ReconciliationStatus.DISCREPANCY,
                "Расхождение конечного остатка (расчёт − банк): ${MoneyParser.formatKgs(discrepancy)}",
            )
        }

        return ReconciliationResult(
            status = primaryStatus ?: ReconciliationStatus.RECONCILED,
            calculatedClosingMinor = calculatedClosing,
            externalClosingMinor = input.statementClosingMinor,
            discrepancyMinor = discrepancy,
            unmatchedStatementRowIds = unmatchedRowIds,
            unmatchedPostedPostingIds = unmatchedPostingIds,
            reasons = reasons,
        )
    }

    private fun signum(v: Long): Int = when {
        v > 0L -> 1
        v < 0L -> -1
        else -> 0
    }
}
