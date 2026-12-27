package com.the1shenov.sakuta.domain

import java.math.BigInteger
import java.time.LocalDate

/**
 * Shared pure-Kotlin calculations for screens, analytics, and import/reconciliation.
 *
 * Rules (AGENTS.md §3):
 * - Balance = account.openingMinor + sum of active postings on [account.openingOn .. throughDate].
 *   Opening balance is NEVER income.
 * - Order-independent exact integer summation (checked against Long bounds, zero Float/Double).
 * - Statistics use operation.occurredOn (civil date Asia/Bishkek); reconciliation uses posting.postedOn
 *   of POSTED postings only.
 * - Transfers between own accounts produce two opposite postings, 0 income, 0 expense; when filtered
 *   to a subset of accounts, balanceDeltaMinor still reflects boundary-crossing transfers.
 * - Refunds reduce net expenses on the refund's occurredOn date under the original purchase's CURRENT
 *   category (including null / "Без категории" when the purchase's category was cleared); refunds are
 *   never income (even if net expenses become negative in an otherwise empty month, T09).
 */
object LedgerCalculator {

    /**
     * Returns null when [throughDate] is before [account.openingOn] (unknown/incomplete history),
     * distinguishing incomplete history from a true zero balance.
     */
    fun accountBalanceThroughOrNull(
        account: Account,
        operationsById: Map<String, Operation>,
        postings: Iterable<Posting>,
        throughDate: LocalDate,
        usePostedDate: Boolean = false,
    ): Long? {
        if (throughDate < account.openingOn) {
            return null
        }
        var balance = BigInteger.valueOf(account.openingMinor)
        for (posting in postings) {
            if (posting.accountId != account.id) continue
            if (posting.status == PostingStatus.CANCELLED) continue
            val op = operationsById[posting.operationId] ?: continue
            if (op.cancelled) continue

            val effectiveDate = if (usePostedDate) {
                if (posting.status != PostingStatus.POSTED) continue
                posting.postedOn ?: continue
            } else {
                op.occurredOn
            }

            if (effectiveDate >= account.openingOn && effectiveDate <= throughDate) {
                balance = balance.add(BigInteger.valueOf(posting.signedMinor))
            }
        }
        return CheckedMoneyMath.toExactLong(balance)
    }

    fun accountBalanceThrough(
        account: Account,
        operationsById: Map<String, Operation>,
        postings: Iterable<Posting>,
        throughDate: LocalDate,
        usePostedDate: Boolean = false,
    ): Long = accountBalanceThroughOrNull(account, operationsById, postings, throughDate, usePostedDate) ?: 0L

    /**
     * Computes posted balance strictly BEFORE [beforeDate], used to validate statement opening balance.
     * - If [beforeDate] == account.openingOn: returns account.openingMinor (opening is start-of-day before movements).
     * - If [beforeDate] > account.openingOn: returns posted balance through [beforeDate.minusDays(1)].
     * - If [beforeDate] < account.openingOn: returns null (statement starts before account opening).
     */
    fun postedBalanceBeforeStartOfDay(
        account: Account,
        operationsById: Map<String, Operation>,
        postings: Iterable<Posting>,
        beforeDate: LocalDate,
    ): Long? {
        if (beforeDate < account.openingOn) return null
        if (beforeDate == account.openingOn) return account.openingMinor
        return accountBalanceThroughOrNull(
            account = account,
            operationsById = operationsById,
            postings = postings,
            throughDate = beforeDate.minusDays(1),
            usePostedDate = true,
        )
    }

    fun totalBalanceThrough(
        accounts: Iterable<Account>,
        operationsById: Map<String, Operation>,
        postings: Iterable<Posting>,
        throughDate: LocalDate,
        accountIdsFilter: Set<String>? = null,
        usePostedDate: Boolean = false,
    ): Long {
        var total = BigInteger.ZERO
        for (account in accounts) {
            if (accountIdsFilter != null && account.id !in accountIdsFilter) continue
            val bal = accountBalanceThrough(account, operationsById, postings, throughDate, usePostedDate)
            total = total.add(BigInteger.valueOf(bal))
        }
        return CheckedMoneyMath.toExactLong(total)
    }

    fun periodSummary(
        accountsById: Map<String, Account>,
        operationsById: Map<String, Operation>,
        postings: Iterable<Posting>,
        fromDate: LocalDate,
        toDate: LocalDate,
        accountIdsFilter: Set<String>? = null,
    ): PeriodSummary {
        var income = BigInteger.ZERO
        var grossExpense = BigInteger.ZERO
        var refund = BigInteger.ZERO
        var balanceDelta = BigInteger.ZERO
        val categoryMap = LinkedHashMap<String?, BigInteger>()

        for (posting in postings) {
            if (posting.status == PostingStatus.CANCELLED) continue
            if (accountIdsFilter != null && posting.accountId !in accountIdsFilter) continue
            val account = accountsById[posting.accountId] ?: continue
            val op = operationsById[posting.operationId] ?: continue
            if (op.cancelled) continue

            val date = op.occurredOn
            if (date < account.openingOn || date < fromDate || date > toDate) continue

            val signedBig = BigInteger.valueOf(posting.signedMinor)
            balanceDelta = balanceDelta.add(signedBig)

            when (op.kind) {
                OperationKind.INCOME -> {
                    if (posting.signedMinor > 0L) {
                        income = income.add(signedBig)
                    }
                }
                OperationKind.EXPENSE, OperationKind.FEE -> {
                    if (posting.signedMinor < 0L) {
                        val absBig = signedBig.negate()
                        grossExpense = grossExpense.add(absBig)
                        val prev = categoryMap[op.categoryId] ?: BigInteger.ZERO
                        categoryMap[op.categoryId] = prev.add(absBig)
                    }
                }
                OperationKind.REFUND -> {
                    if (posting.signedMinor > 0L) {
                        refund = refund.add(signedBig)
                        // Distinguish missing original operation from an existing purchase whose categoryId was cleared to null.
                        val targetCategoryId = if (op.originalId != null && operationsById.containsKey(op.originalId)) {
                            operationsById.getValue(op.originalId).categoryId
                        } else {
                            op.categoryId
                        }
                        val prev = categoryMap[targetCategoryId] ?: BigInteger.ZERO
                        categoryMap[targetCategoryId] = prev.subtract(signedBig)
                    }
                }
                OperationKind.TRANSFER -> {
                    // Transfers never affect income or expenses; balanceDelta already accounted for them above.
                }
            }
        }

        val incomeLong = CheckedMoneyMath.toExactLong(income)
        val grossLong = CheckedMoneyMath.toExactLong(grossExpense)
        val refundLong = CheckedMoneyMath.toExactLong(refund)
        val netLong = CheckedMoneyMath.toExactLong(grossExpense.subtract(refund))
        val deltaLong = CheckedMoneyMath.toExactLong(balanceDelta)
        val exactCategories = LinkedHashMap<String?, Long>(categoryMap.size)
        for ((catId, amount) in categoryMap) {
            exactCategories[catId] = CheckedMoneyMath.toExactLong(amount)
        }

        return PeriodSummary(
            incomeMinor = incomeLong,
            grossExpenseMinor = grossLong,
            refundMinor = refundLong,
            netExpenseMinor = netLong,
            balanceDeltaMinor = deltaLong,
            categoryNetExpenses = exactCategories,
        )
    }

    /**
     * Computes net posted movement on [account] within [fromDate..toDate] by [Posting.postedOn]
     * (used for bank-statement period checks like T08 where occurredOn is Jan 31 and postedOn is Feb 1).
     */
    fun postedMovementInPeriod(
        account: Account,
        operationsById: Map<String, Operation>,
        postings: Iterable<Posting>,
        fromDate: LocalDate,
        toDate: LocalDate,
    ): Long {
        var sum = BigInteger.ZERO
        for (posting in postings) {
            if (posting.accountId != account.id) continue
            if (posting.status != PostingStatus.POSTED) continue
            val op = operationsById[posting.operationId] ?: continue
            if (op.cancelled) continue
            val postedOn = posting.postedOn ?: continue
            if (postedOn >= account.openingOn && postedOn >= fromDate && postedOn <= toDate) {
                sum = sum.add(BigInteger.valueOf(posting.signedMinor))
            }
        }
        return CheckedMoneyMath.toExactLong(sum)
    }
}
