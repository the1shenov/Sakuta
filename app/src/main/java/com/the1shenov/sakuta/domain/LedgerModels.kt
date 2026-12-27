package com.the1shenov.sakuta.domain

import java.time.LocalDate
import java.time.ZoneId

/**
 * Pure domain models for Sakuta ledger (zero Android, Room, or Excel dependencies).
 */
object LedgerConstants {
    const val CURRENCY_KGS = "KGS"
    val BISHKEK_ZONE: ZoneId = ZoneId.of("Asia/Bishkek")
}

enum class AccountKind {
    MBANK,
    CASH,
    TRANSIT,
    CARD,
    OTHER,
}

enum class CategoryKind {
    EXPENSE,
    INCOME,
}

enum class OperationKind {
    EXPENSE,
    INCOME,
    TRANSFER,
    REFUND,
    FEE,
}

enum class DateSemantics {
    OCCURRED,
    POSTED_FALLBACK,
    UNKNOWN,
}

enum class PostingRole {
    MAIN,
    TRANSFER_OUT,
    TRANSFER_IN,
    FEE,
    REFUND,
}

enum class PostingStatus {
    PENDING,
    POSTED,
    CANCELLED,
}

enum class ImportRowDecision {
    NEW,
    LINKED,
    DUPLICATE,
    SKIPPED,
    CONFLICT,
}

enum class BalanceSource {
    STATEMENT,
    MANUAL,
}

enum class ReconciliationStatus {
    RECONCILED,
    DISCREPANCY,
    UNMATCHED_POSTINGS,
    INVALID_OPENING,
    CONFLICTS_PRESENT,
    UNKNOWN_DATE_SEMANTICS,
    ARITHMETIC_MISMATCH,
    STALE,
}

data class DatasetMeta(
    val generation: Long,
    val revision: Long,
    val updatedAtEpochMs: Long,
)

data class Account(
    val id: String,
    val name: String,
    val kind: AccountKind,
    val currency: String = LedgerConstants.CURRENCY_KGS,
    val openingMinor: Long,
    val openingOn: LocalDate,
    val archived: Boolean = false,
    val sortOrder: Int = 0,
    val hiddenOnHome: Boolean = false,
    val isPrimary: Boolean = false,
)

data class Category(
    val id: String,
    val name: String,
    val kind: CategoryKind,
    val archived: Boolean = false,
    val sortOrder: Int = 0,
)

data class Operation(
    val id: String,
    val kind: OperationKind,
    val occurredOn: LocalDate,
    val dateSemantics: DateSemantics = DateSemantics.OCCURRED,
    val categoryId: String? = null,
    val note: String = "",
    val originalId: String? = null,
    val version: Long = 1L,
    val cancelled: Boolean = false,
    val cancelledAtEpochMs: Long? = null,
)

data class Posting(
    val id: String,
    val operationId: String,
    val accountId: String,
    val signedMinor: Long,
    val role: PostingRole,
    val postedOn: LocalDate? = null,
    val status: PostingStatus = PostingStatus.POSTED,
)

data class ImportBatch(
    val id: String,
    val accountId: String,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val fileFingerprint: String,
    val parserVersion: Int,
    val openingMinor: Long?,
    val closingMinor: Long?,
    val declaredDebitMinor: Long?,
    val declaredCreditMinor: Long?,
    val computedDebitMinor: Long,
    val computedCreditMinor: Long,
    val rowCount: Int,
    val importedAtEpochMs: Long,
)

data class ImportRow(
    val id: String,
    val batchId: String,
    val sheetName: String,
    val sectionIndex: Int,
    val rowNumber: Int,
    val occurredOn: LocalDate?,
    val postedOn: LocalDate?,
    val bankId: String?,
    val currency: String,
    val signedMinor: Long,
    val description: String,
    val decision: ImportRowDecision,
)

data class Allocation(
    val id: String,
    val rowId: String,
    val postingId: String,
    val signedMinor: Long,
)

data class Reconciliation(
    val id: String,
    val accountId: String,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val balanceSource: BalanceSource,
    val batchId: String?,
    val calculatedClosingMinor: Long,
    val externalClosingMinor: Long,
    val discrepancyMinor: Long,
    val status: ReconciliationStatus,
    val checkedRevision: Long,
    val reasonSummary: String,
    val checkedAtEpochMs: Long,
)

data class PeriodSummary(
    val incomeMinor: Long,
    val grossExpenseMinor: Long,
    val refundMinor: Long,
    val netExpenseMinor: Long,
    val balanceDeltaMinor: Long,
    val categoryNetExpenses: Map<String?, Long>,
)

open class LedgerDomainException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class GenerationMismatchException(expected: Long, actual: Long) :
    LedgerDomainException("Поколение базы изменилось (ожидалось $expected, текущее $actual)")

class StaleRevisionException(expected: Long, actual: Long) :
    LedgerDomainException("Данные изменились после предпросмотра (ожидалась ревизия $expected, текущая $actual)")

class VersionConflictException(entityId: String, expected: Long, actual: Long) :
    LedgerDomainException("Запись «$entityId» была изменена (ожидалась версия $expected, текущая $actual)")

class CommandConflictException(commandId: String) :
    LedgerDomainException("Команда «$commandId» уже выполнена с другим содержимым")

class LedgerValidationException(message: String) : LedgerDomainException(message)
