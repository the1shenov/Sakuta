package com.the1shenov.sakuta.data

import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.Allocation
import com.the1shenov.sakuta.domain.BalanceSource
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.DatasetMeta
import com.the1shenov.sakuta.domain.DateSemantics
import com.the1shenov.sakuta.domain.ImportBatch
import com.the1shenov.sakuta.domain.ImportRow
import com.the1shenov.sakuta.domain.ImportRowDecision
import com.the1shenov.sakuta.domain.Operation
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.domain.Posting
import com.the1shenov.sakuta.domain.PostingRole
import com.the1shenov.sakuta.domain.PostingStatus
import com.the1shenov.sakuta.domain.Reconciliation
import com.the1shenov.sakuta.domain.ReconciliationStatus
import java.time.LocalDate

fun DatasetEntity.toDomain(): DatasetMeta = DatasetMeta(
    generation = generation,
    revision = revision,
    updatedAtEpochMs = updatedAtEpochMs,
)

fun AccountEntity.toDomain(): Account = Account(
    id = id,
    name = name,
    kind = AccountKind.valueOf(kind),
    currency = currency,
    openingMinor = openingMinor,
    openingOn = LocalDate.parse(openingOn),
    archived = archived,
    sortOrder = sortOrder,
    hiddenOnHome = hiddenOnHome,
    isPrimary = isPrimary,
)

fun Account.toEntity(): AccountEntity = AccountEntity(
    id = id,
    name = name,
    kind = kind.name,
    currency = currency,
    openingMinor = openingMinor,
    openingOn = openingOn.toString(),
    archived = archived,
    sortOrder = sortOrder,
    hiddenOnHome = hiddenOnHome,
    isPrimary = isPrimary,
)

fun CategoryEntity.toDomain(): Category = Category(
    id = id,
    name = name,
    kind = CategoryKind.valueOf(kind),
    archived = archived,
    sortOrder = sortOrder,
)

fun Category.toEntity(): CategoryEntity = CategoryEntity(
    id = id,
    name = name,
    kind = kind.name,
    archived = archived,
    sortOrder = sortOrder,
)

fun OperationEntity.toDomain(): Operation = Operation(
    id = id,
    kind = OperationKind.valueOf(kind),
    occurredOn = LocalDate.parse(occurredOn),
    dateSemantics = DateSemantics.valueOf(dateSemantics),
    categoryId = categoryId,
    note = note,
    originalId = originalId,
    version = version,
    cancelled = cancelled,
    cancelledAtEpochMs = cancelledAtEpochMs,
)

fun Operation.toEntity(): OperationEntity = OperationEntity(
    id = id,
    kind = kind.name,
    occurredOn = occurredOn.toString(),
    dateSemantics = dateSemantics.name,
    categoryId = categoryId,
    note = note,
    originalId = originalId,
    version = version,
    cancelled = cancelled,
    cancelledAtEpochMs = cancelledAtEpochMs,
)

fun PostingEntity.toDomain(): Posting = Posting(
    id = id,
    operationId = operationId,
    accountId = accountId,
    signedMinor = signedMinor,
    role = PostingRole.valueOf(role),
    postedOn = postedOn?.let(LocalDate::parse),
    status = PostingStatus.valueOf(status),
)

fun Posting.toEntity(): PostingEntity = PostingEntity(
    id = id,
    operationId = operationId,
    accountId = accountId,
    signedMinor = signedMinor,
    role = role.name,
    postedOn = postedOn?.toString(),
    status = status.name,
)

fun ImportBatchEntity.toDomain(): ImportBatch = ImportBatch(
    id = id,
    accountId = accountId,
    periodStart = LocalDate.parse(periodStart),
    periodEnd = LocalDate.parse(periodEnd),
    fileFingerprint = fileFingerprint,
    parserVersion = parserVersion,
    openingMinor = openingMinor,
    closingMinor = closingMinor,
    declaredDebitMinor = declaredDebitMinor,
    declaredCreditMinor = declaredCreditMinor,
    computedDebitMinor = computedDebitMinor,
    computedCreditMinor = computedCreditMinor,
    rowCount = rowCount,
    importedAtEpochMs = importedAtEpochMs,
)

fun ImportRowEntity.toDomain(): ImportRow = ImportRow(
    id = id,
    batchId = batchId,
    sheetName = sheetName,
    sectionIndex = sectionIndex,
    rowNumber = rowNumber,
    occurredOn = occurredOn?.let(LocalDate::parse),
    postedOn = postedOn?.let(LocalDate::parse),
    bankId = bankId,
    currency = currency,
    signedMinor = signedMinor,
    description = description,
    decision = ImportRowDecision.valueOf(decision),
)

fun AllocationEntity.toDomain(): Allocation = Allocation(
    id = id,
    rowId = rowId,
    postingId = postingId,
    signedMinor = signedMinor,
)

fun ReconciliationEntity.toDomain(): Reconciliation = Reconciliation(
    id = id,
    accountId = accountId,
    periodStart = LocalDate.parse(periodStart),
    periodEnd = LocalDate.parse(periodEnd),
    balanceSource = BalanceSource.valueOf(balanceSource),
    batchId = batchId,
    calculatedClosingMinor = calculatedClosingMinor,
    externalClosingMinor = externalClosingMinor,
    discrepancyMinor = discrepancyMinor,
    status = ReconciliationStatus.valueOf(status),
    checkedRevision = checkedRevision,
    reasonSummary = reasonSummary,
    checkedAtEpochMs = checkedAtEpochMs,
)
