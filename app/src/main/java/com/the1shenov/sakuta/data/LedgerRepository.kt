package com.the1shenov.sakuta.data

import androidx.room.withTransaction
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.Allocation
import com.the1shenov.sakuta.domain.AmountParseResult
import com.the1shenov.sakuta.domain.BalanceSource
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.CheckedMoneyMath
import com.the1shenov.sakuta.domain.CommandConflictException
import com.the1shenov.sakuta.domain.DatasetMeta
import com.the1shenov.sakuta.domain.DateSemantics
import com.the1shenov.sakuta.domain.GenerationMismatchException
import com.the1shenov.sakuta.domain.ImportBatch
import com.the1shenov.sakuta.domain.ImportRow
import com.the1shenov.sakuta.domain.ImportRowDecision
import com.the1shenov.sakuta.domain.LedgerCalculator
import com.the1shenov.sakuta.domain.LedgerConstants
import com.the1shenov.sakuta.domain.LedgerValidationException
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.domain.Operation
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.domain.Posting
import com.the1shenov.sakuta.domain.PostingRole
import com.the1shenov.sakuta.domain.PostingStatus
import com.the1shenov.sakuta.domain.Reconciliation
import com.the1shenov.sakuta.domain.ReconciliationCheckInput
import com.the1shenov.sakuta.domain.ReconciliationEngine
import com.the1shenov.sakuta.domain.ReconciliationResult
import com.the1shenov.sakuta.domain.ReconciliationStatus
import com.the1shenov.sakuta.domain.StaleRevisionException
import com.the1shenov.sakuta.domain.VersionConflictException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.LocalDate

data class CommandOutcome(
    val resultId: String,
    val generation: Long,
    val resultingRevision: Long,
    val replayed: Boolean,
)

data class ImportRowSpec(
    val rowId: String,
    val sheetName: String,
    val sectionIndex: Int = 0,
    val rowNumber: Int,
    val occurredOn: LocalDate?,
    val postedOn: LocalDate?,
    val bankId: String?,
    val currency: String = LedgerConstants.CURRENCY_KGS,
    val signedMinor: Long,
    val description: String,
    val decision: ImportRowDecision,
    /** Explicit allocations to existing postings (for LINKED / DUPLICATE / split transfer+fee rows). */
    val existingAllocations: List<Pair<String, Long>> = emptyList(),
    /** When decision == NEW (and not auto-deduplicated by reliable bankId), creates a new operation + posting. */
    val newOperationId: String? = null,
    val newPostingId: String? = null,
    val newOperationKind: OperationKind? = null,
    val newCategoryId: String? = null,
    val newNote: String? = null,
    /** Opposite account for a transfer or parent operation for a refund / fee. */
    val relatedId: String? = null,
)

data class StatementImportCommand(
    val commandId: String,
    val batchId: String,
    val reconciliationId: String,
    val accountId: String,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val fileFingerprint: String,
    val parserVersion: Int,
    val statementOpeningMinor: Long?,
    val statementClosingMinor: Long,
    val declaredDebitMinor: Long? = null,
    val declaredCreditMinor: Long? = null,
    val dateSemantics: DateSemantics = DateSemantics.OCCURRED,
    val rows: List<ImportRowSpec>,
    val expectedGeneration: Long,
    val expectedRevision: Long,
)

data class StatementImportOutcome(
    val commandOutcome: CommandOutcome,
    val reconciliation: ReconciliationResult,
    val createdOperationsCount: Int,
)

/**
 * Transactional repository enforcing AGENTS.md §3 & §4 invariants:
 * - Mandatory generation, preview revision, and optimistic entity version checks inside Room transactions.
 * - Complete versioned length-prefixed payloadHash & immutable Receipt records per (generation, commandId).
 * - Archive instead of delete for referenced accounts/categories (including manual reconciliations).
 * - Unified validation for manual, imported, and historical operations (no misclassified credits or bare linked ops).
 * - Transactional bankId deduplication & conflict detection, allocation protection on edits/cancellations,
 *   exact postedOn confirmation semantics, and dependent reconciliation STALE invalidation.
 */
class LedgerRepository(
    private val db: SakutaDatabase,
    private val clockEpochMs: () -> Long = System::currentTimeMillis,
) {

    suspend fun getDatasetMeta(): DatasetMeta = db.withTransaction {
        ensureDataset().toDomain()
    }

    suspend fun createAccount(
        commandId: String,
        account: Account,
        expectedGeneration: Long? = null,
    ): CommandOutcome {
        val payload = canonicalPayload(
            "v1", "createAccount", account.id, account.name, account.kind.name, account.currency,
            account.openingMinor.toString(), account.openingOn.toString(),
            account.archived.toString(), account.sortOrder.toString(),
            account.hiddenOnHome.toString(), account.isPrimary.toString(),
        )
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            if (account.name.isBlank()) throw LedgerValidationException("Имя счёта не может быть пустым")
            if (account.currency != LedgerConstants.CURRENCY_KGS) {
                throw LedgerValidationException("Поддерживается только валюта ${LedgerConstants.CURRENCY_KGS}")
            }
            if (db.accountDao().getById(account.id) != null) {
                throw LedgerValidationException("Счёт с id=${account.id} уже существует")
            }
            db.accountDao().insert(account.toEntity())
            account.id
        }
    }

    suspend fun archiveOrDeleteAccount(
        commandId: String,
        accountId: String,
        expectedGeneration: Long? = null,
    ): CommandOutcome {
        val payload = canonicalPayload("v1", "archiveOrDeleteAccount", accountId)
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            val acc = db.accountDao().getById(accountId)
                ?: throw LedgerValidationException("Счёт $accountId не найден")
            val postingsCount = db.accountDao().countPostingsForAccount(accountId)
            val batchesCount = db.accountDao().countBatchesForAccount(accountId)
            val recsCount = db.accountDao().countReconciliationsForAccount(accountId)
            if (postingsCount > 0 || batchesCount > 0 || recsCount > 0) {
                db.accountDao().update(acc.copy(archived = true, isPrimary = false))
                db.settingsDao().get()?.let { settings ->
                    if (settings.primaryAccountId == accountId) {
                        db.settingsDao().upsert(settings.copy(primaryAccountId = null))
                    }
                }
                "archived:$accountId"
            } else {
                // Clear primary_account_id in settings if it pointed to this unused account.
                db.settingsDao().get()?.let { settings ->
                    if (settings.primaryAccountId == accountId) {
                        db.settingsDao().upsert(settings.copy(primaryAccountId = null))
                    }
                }
                db.accountDao().deleteById(accountId)
                "deleted:$accountId"
            }
        }
    }

    suspend fun createCategory(
        commandId: String,
        category: Category,
        expectedGeneration: Long? = null,
    ): CommandOutcome {
        val payload = canonicalPayload(
            "v1", "createCategory", category.id, category.name, category.kind.name,
            category.archived.toString(), category.sortOrder.toString(),
        )
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            if (category.name.isBlank()) throw LedgerValidationException("Имя категории не может быть пустым")
            if (db.categoryDao().getById(category.id) != null) {
                throw LedgerValidationException("Категория с id=${category.id} уже существует")
            }
            db.categoryDao().insert(category.toEntity())
            category.id
        }
    }

    suspend fun archiveOrDeleteCategory(
        commandId: String,
        categoryId: String,
        expectedGeneration: Long? = null,
    ): CommandOutcome {
        val payload = canonicalPayload("v1", "archiveOrDeleteCategory", categoryId)
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            val cat = db.categoryDao().getById(categoryId)
                ?: throw LedgerValidationException("Категория $categoryId не найдена")
            val usageCount = db.categoryDao().countOperationsForCategory(categoryId)
            if (usageCount > 0) {
                db.categoryDao().update(cat.copy(archived = true))
                "archived:$categoryId"
            } else {
                db.categoryDao().deleteById(categoryId)
                "deleted:$categoryId"
            }
        }
    }

    suspend fun recordExpense(
        commandId: String,
        operationId: String,
        postingId: String = "${operationId}_p1",
        accountId: String,
        amountMinor: Long,
        occurredOn: LocalDate,
        categoryId: String? = null,
        note: String = "",
        postedOn: LocalDate? = occurredOn,
        status: PostingStatus = PostingStatus.POSTED,
        dateSemantics: DateSemantics = DateSemantics.OCCURRED,
        expectedGeneration: Long? = null,
    ): CommandOutcome {
        val payload = canonicalPayload(
            "v1", "recordExpense", operationId, postingId, accountId, amountMinor.toString(),
            occurredOn.toString(), categoryId.orEmpty(), note, postedOn?.toString().orEmpty(),
            status.name, dateSemantics.name,
        )
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            if (amountMinor <= 0L) throw LedgerValidationException("Сумма расхода должна быть > 0")
            validateNewPostingStatusAndDate(status, postedOn)
            val acc = requireActiveKgsAccount(accountId)
            validateSimpleOperation(
                kind = OperationKind.EXPENSE,
                signedMinor = CheckedMoneyMath.negateExact(amountMinor),
                occurredOn = occurredOn,
                postedOn = postedOn,
                account = acc,
                categoryId = categoryId,
            )
            val signedMinor = CheckedMoneyMath.negateExact(amountMinor)
            db.operationDao().insert(
                OperationEntity(
                    id = operationId,
                    kind = OperationKind.EXPENSE.name,
                    occurredOn = occurredOn.toString(),
                    dateSemantics = dateSemantics.name,
                    categoryId = categoryId,
                    note = note,
                    originalId = null,
                    version = 1L,
                    cancelled = false,
                    cancelledAtEpochMs = null,
                ),
            )
            db.postingDao().insert(
                PostingEntity(
                    id = postingId,
                    operationId = operationId,
                    accountId = accountId,
                    signedMinor = signedMinor,
                    role = PostingRole.MAIN.name,
                    postedOn = postedOn?.toString(),
                    status = status.name,
                ),
            )
            verifyAccountBalanceFitsLong(acc)
            invalidateAffectedReconciliations(accountId, minAffectedDate(occurredOn, postedOn), "Добавлен расход $operationId")
            operationId
        }
    }

    suspend fun recordIncome(
        commandId: String,
        operationId: String,
        postingId: String = "${operationId}_p1",
        accountId: String,
        amountMinor: Long,
        occurredOn: LocalDate,
        categoryId: String? = null,
        note: String = "",
        postedOn: LocalDate? = occurredOn,
        status: PostingStatus = PostingStatus.POSTED,
        dateSemantics: DateSemantics = DateSemantics.OCCURRED,
        expectedGeneration: Long? = null,
    ): CommandOutcome {
        val payload = canonicalPayload(
            "v1", "recordIncome", operationId, postingId, accountId, amountMinor.toString(),
            occurredOn.toString(), categoryId.orEmpty(), note, postedOn?.toString().orEmpty(),
            status.name, dateSemantics.name,
        )
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            if (amountMinor <= 0L) throw LedgerValidationException("Сумма дохода должна быть > 0")
            validateNewPostingStatusAndDate(status, postedOn)
            val acc = requireActiveKgsAccount(accountId)
            validateSimpleOperation(
                kind = OperationKind.INCOME,
                signedMinor = amountMinor,
                occurredOn = occurredOn,
                postedOn = postedOn,
                account = acc,
                categoryId = categoryId,
            )
            db.operationDao().insert(
                OperationEntity(
                    id = operationId,
                    kind = OperationKind.INCOME.name,
                    occurredOn = occurredOn.toString(),
                    dateSemantics = dateSemantics.name,
                    categoryId = categoryId,
                    note = note,
                    originalId = null,
                    version = 1L,
                    cancelled = false,
                    cancelledAtEpochMs = null,
                ),
            )
            db.postingDao().insert(
                PostingEntity(
                    id = postingId,
                    operationId = operationId,
                    accountId = accountId,
                    signedMinor = amountMinor,
                    role = PostingRole.MAIN.name,
                    postedOn = postedOn?.toString(),
                    status = status.name,
                ),
            )
            verifyAccountBalanceFitsLong(acc)
            invalidateAffectedReconciliations(accountId, minAffectedDate(occurredOn, postedOn), "Добавлен доход $operationId")
            operationId
        }
    }

    suspend fun recordTransfer(
        commandId: String,
        transferOperationId: String,
        fromPostingId: String = "${transferOperationId}_out",
        toPostingId: String = "${transferOperationId}_in",
        fromAccountId: String,
        toAccountId: String,
        amountMinor: Long,
        occurredOn: LocalDate,
        note: String = "",
        fromPostedOn: LocalDate? = occurredOn,
        fromStatus: PostingStatus = PostingStatus.POSTED,
        toPostedOn: LocalDate? = occurredOn,
        toStatus: PostingStatus = PostingStatus.POSTED,
        feeAmountMinor: Long? = null,
        feeOperationId: String? = null,
        feePostingId: String? = null,
        feeCategoryId: String? = null,
        feeNote: String = "Комиссия за перевод",
        expectedGeneration: Long? = null,
    ): CommandOutcome {
        val payload = canonicalPayload(
            "v1", "recordTransfer", transferOperationId, fromPostingId, toPostingId,
            fromAccountId, toAccountId, amountMinor.toString(), occurredOn.toString(), note,
            fromPostedOn?.toString().orEmpty(), fromStatus.name,
            toPostedOn?.toString().orEmpty(), toStatus.name,
            feeAmountMinor?.toString().orEmpty(), feeOperationId.orEmpty(),
            feePostingId.orEmpty(), feeCategoryId.orEmpty(), feeNote,
        )
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            if (fromAccountId == toAccountId) {
                throw LedgerValidationException("Перевод возможен только между разными счетами")
            }
            if (amountMinor <= 0L) throw LedgerValidationException("Сумма перевода должна быть > 0")
            validateNewPostingStatusAndDate(fromStatus, fromPostedOn)
            validateNewPostingStatusAndDate(toStatus, toPostedOn)
            val fromAcc = requireActiveKgsAccount(fromAccountId)
            val toAcc = requireActiveKgsAccount(toAccountId)
            if (occurredOn < fromAcc.openingOn || occurredOn < toAcc.openingOn) {
                throw LedgerValidationException("Дата перевода раньше начальной даты одного из счетов")
            }
            if (fromPostedOn != null && fromPostedOn < fromAcc.openingOn) {
                throw LedgerValidationException("Дата проведения списания раньше начальной даты счёта")
            }
            if (toPostedOn != null && toPostedOn < toAcc.openingOn) {
                throw LedgerValidationException("Дата проведения зачисления раньше начальной даты счёта")
            }

            db.operationDao().insert(
                OperationEntity(
                    id = transferOperationId,
                    kind = OperationKind.TRANSFER.name,
                    occurredOn = occurredOn.toString(),
                    dateSemantics = DateSemantics.OCCURRED.name,
                    categoryId = null,
                    note = note,
                    originalId = null,
                    version = 1L,
                    cancelled = false,
                    cancelledAtEpochMs = null,
                ),
            )
            db.postingDao().insertAll(
                listOf(
                    PostingEntity(
                        id = fromPostingId,
                        operationId = transferOperationId,
                        accountId = fromAccountId,
                        signedMinor = CheckedMoneyMath.negateExact(amountMinor),
                        role = PostingRole.TRANSFER_OUT.name,
                        postedOn = fromPostedOn?.toString(),
                        status = fromStatus.name,
                    ),
                    PostingEntity(
                        id = toPostingId,
                        operationId = transferOperationId,
                        accountId = toAccountId,
                        signedMinor = amountMinor,
                        role = PostingRole.TRANSFER_IN.name,
                        postedOn = toPostedOn?.toString(),
                        status = toStatus.name,
                    ),
                ),
            )

            if (feeAmountMinor != null) {
                if (feeAmountMinor <= 0L) throw LedgerValidationException("Комиссия должна быть > 0")
                val actualFeeOpId = feeOperationId ?: "${transferOperationId}_fee"
                val actualFeePostId = feePostingId ?: "${actualFeeOpId}_p1"
                if (feeCategoryId != null) {
                    val cat = db.categoryDao().getById(feeCategoryId)
                        ?: throw LedgerValidationException("Категория комиссии $feeCategoryId не найдена")
                    if (cat.kind != CategoryKind.EXPENSE.name) {
                        throw LedgerValidationException("Категория комиссии должна быть расходной")
                    }
                }
                db.operationDao().insert(
                    OperationEntity(
                        id = actualFeeOpId,
                        kind = OperationKind.FEE.name,
                        occurredOn = occurredOn.toString(),
                        dateSemantics = DateSemantics.OCCURRED.name,
                        categoryId = feeCategoryId,
                        note = feeNote,
                        originalId = transferOperationId,
                        version = 1L,
                        cancelled = false,
                        cancelledAtEpochMs = null,
                    ),
                )
                db.postingDao().insert(
                    PostingEntity(
                        id = actualFeePostId,
                        operationId = actualFeeOpId,
                        accountId = fromAccountId,
                        signedMinor = CheckedMoneyMath.negateExact(feeAmountMinor),
                        role = PostingRole.FEE.name,
                        postedOn = fromPostedOn?.toString(),
                        status = fromStatus.name,
                    ),
                )
            }

            verifyAccountBalanceFitsLong(fromAcc)
            verifyAccountBalanceFitsLong(toAcc)
            invalidateAffectedReconciliations(fromAccountId, minAffectedDate(occurredOn, fromPostedOn), "Добавлен перевод $transferOperationId")
            invalidateAffectedReconciliations(toAccountId, minAffectedDate(occurredOn, toPostedOn), "Добавлен перевод $transferOperationId")
            transferOperationId
        }
    }

    suspend fun recordRefund(
        commandId: String,
        refundOperationId: String,
        postingId: String = "${refundOperationId}_p1",
        originalPurchaseId: String,
        amountMinor: Long,
        occurredOn: LocalDate,
        note: String = "",
        postedOn: LocalDate? = occurredOn,
        status: PostingStatus = PostingStatus.POSTED,
        expectedGeneration: Long? = null,
        expectedOriginalVersion: Long? = null,
    ): CommandOutcome {
        val payload = canonicalPayload(
            "v1", "recordRefund", refundOperationId, postingId, originalPurchaseId,
            amountMinor.toString(), occurredOn.toString(), note,
            postedOn?.toString().orEmpty(), status.name,
            expectedOriginalVersion?.toString().orEmpty(),
        )
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            if (amountMinor <= 0L) throw LedgerValidationException("Сумма возврата должна быть > 0")
            validateNewPostingStatusAndDate(status, postedOn)
            val original = db.operationDao().getById(originalPurchaseId)
                ?: throw LedgerValidationException("Исходная покупка $originalPurchaseId не найдена")
            if (expectedOriginalVersion != null && original.version != expectedOriginalVersion) {
                throw VersionConflictException(originalPurchaseId, expectedOriginalVersion, original.version)
            }
            if (original.cancelled) {
                throw LedgerValidationException("Нельзя оформить возврат для отменённой покупки")
            }
            if (original.kind != OperationKind.EXPENSE.name) {
                throw LedgerValidationException("Возврат можно привязать только к покупке (EXPENSE)")
            }
            val purchasePosting = db.postingDao().getByOperationId(originalPurchaseId).singleOrNull()
                ?: throw LedgerValidationException("У исходной покупки отсутствует движение")
            val purchaseAbsMinor = CheckedMoneyMath.negateExact(purchasePosting.signedMinor)
            if (purchaseAbsMinor <= 0L) {
                throw LedgerValidationException("Некорректная сумма исходной покупки")
            }

            val existingRefunds = sumActiveRefundsForPurchase(originalPurchaseId)
            val newTotalRefunds = CheckedMoneyMath.addExact(existingRefunds, amountMinor)
            if (newTotalRefunds > purchaseAbsMinor) {
                throw LedgerValidationException(
                    "Сумма возвратов ($newTotalRefunds) превышает сумму покупки ($purchaseAbsMinor)",
                )
            }

            val acc = requireActiveKgsAccount(purchasePosting.accountId)
            if (occurredOn < acc.openingOn || (postedOn != null && postedOn < acc.openingOn)) {
                throw LedgerValidationException("Дата возврата раньше начальной даты счёта (${acc.openingOn})")
            }

            db.operationDao().insert(
                OperationEntity(
                    id = refundOperationId,
                    kind = OperationKind.REFUND.name,
                    occurredOn = occurredOn.toString(),
                    dateSemantics = DateSemantics.OCCURRED.name,
                    categoryId = original.categoryId,
                    note = note,
                    originalId = originalPurchaseId,
                    version = 1L,
                    cancelled = false,
                    cancelledAtEpochMs = null,
                ),
            )
            db.postingDao().insert(
                PostingEntity(
                    id = postingId,
                    operationId = refundOperationId,
                    accountId = purchasePosting.accountId,
                    signedMinor = amountMinor,
                    role = PostingRole.REFUND.name,
                    postedOn = postedOn?.toString(),
                    status = status.name,
                ),
            )
            verifyAccountBalanceFitsLong(acc)
            invalidateAffectedReconciliations(
                purchasePosting.accountId,
                minAffectedDate(occurredOn, postedOn),
                "Добавлен возврат $refundOperationId",
            )
            refundOperationId
        }
    }

    suspend fun editOperation(
        commandId: String,
        operationId: String,
        expectedVersion: Long,
        expectedGeneration: Long,
        newAmountMinor: Long? = null,
        newOccurredOn: LocalDate? = null,
        newCategoryId: String? = null,
        updateCategory: Boolean = false,
        newNote: String? = null,
    ): CommandOutcome {
        val payload = canonicalPayload(
            "v1", "editOperation", operationId, expectedVersion.toString(), expectedGeneration.toString(),
            newAmountMinor?.toString().orEmpty(), newOccurredOn?.toString().orEmpty(),
            updateCategory.toString(), newCategoryId.orEmpty(), newNote ?: "<unchanged>",
        )
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            val op = db.operationDao().getById(operationId)
                ?: throw LedgerValidationException("Операция $operationId не найдена")
            if (op.version != expectedVersion) {
                throw VersionConflictException(operationId, expectedVersion, op.version)
            }
            if (op.cancelled) {
                throw LedgerValidationException("Нельзя редактировать отменённую операцию")
            }

            val postings = db.postingDao().getByOperationId(operationId)
            val touchedAccounts = postings.map { p ->
                db.accountDao().getById(p.accountId)?.toDomain()
                    ?: throw LedgerValidationException("Счёт ${p.accountId} не найден")
            }

            // Validate new occurredOn against ALL affected accounts' openingOn (P1-07).
            if (newOccurredOn != null) {
                for (acc in touchedAccounts) {
                    if (newOccurredOn < acc.openingOn) {
                        throw LedgerValidationException(
                            "Новая дата ($newOccurredOn) раньше начальной даты счёта «${acc.name}» (${acc.openingOn})",
                        )
                    }
                }
            }

            // Validate category change against operation kind (P1-07).
            if (updateCategory) {
                when (OperationKind.valueOf(op.kind)) {
                    OperationKind.TRANSFER -> {
                        if (newCategoryId != null) {
                            throw LedgerValidationException("У перевода не может быть категории")
                        }
                    }
                    OperationKind.REFUND -> {
                        throw LedgerValidationException("Категория возврата наследуется от исходной покупки и не задаётся вручную")
                    }
                    OperationKind.EXPENSE, OperationKind.FEE -> {
                        if (newCategoryId != null) {
                            val cat = db.categoryDao().getById(newCategoryId)
                                ?: throw LedgerValidationException("Категория $newCategoryId не найдена")
                            if (cat.kind != CategoryKind.EXPENSE.name) {
                                throw LedgerValidationException("Для расхода требуется расходная категория")
                            }
                        }
                    }
                    OperationKind.INCOME -> {
                        if (newCategoryId != null) {
                            val cat = db.categoryDao().getById(newCategoryId)
                                ?: throw LedgerValidationException("Категория $newCategoryId не найдена")
                            if (cat.kind != CategoryKind.INCOME.name) {
                                throw LedgerValidationException("Для дохода требуется доходная категория")
                            }
                        }
                    }
                }
            }

            val effectiveAmount = newAmountMinor
            var amountChanged = false
            if (effectiveAmount != null) {
                if (effectiveAmount <= 0L) throw LedgerValidationException("Сумма операции должна быть > 0")
                if (op.kind == OperationKind.EXPENSE.name) {
                    val activeRefunds = sumActiveRefundsForPurchase(operationId)
                    if (effectiveAmount < activeRefunds) {
                        throw LedgerValidationException(
                            "Нельзя уменьшить покупку ($effectiveAmount) ниже суммы активных возвратов ($activeRefunds)",
                        )
                    }
                } else if (op.kind == OperationKind.REFUND.name && op.originalId != null) {
                    val purchasePosting = db.postingDao().getByOperationId(op.originalId).singleOrNull()
                        ?: throw LedgerValidationException("Исходная покупка не найдена")
                    val purchaseAbs = CheckedMoneyMath.negateExact(purchasePosting.signedMinor)
                    val otherRefunds = CheckedMoneyMath.subtractExact(
                        sumActiveRefundsForPurchase(op.originalId),
                        postings.single().signedMinor,
                    )
                    if (CheckedMoneyMath.addExact(otherRefunds, effectiveAmount) > purchaseAbs) {
                        throw LedgerValidationException("Суммарные возвраты превысят исходную покупку")
                    }
                }

                for (p in postings) {
                    val absOld = if (p.signedMinor < 0L) CheckedMoneyMath.negateExact(p.signedMinor) else p.signedMinor
                    if (effectiveAmount != absOld) {
                        amountChanged = true
                        val allocs = db.importDao().getAllocationsByPosting(p.id)
                        if (allocs.isNotEmpty()) {
                            throw LedgerValidationException(
                                "Движение ${p.id} связано с выпиской: снимите связь перед сменой суммы",
                            )
                        }
                    }
                }
            }

            val updatedOp = op.copy(
                occurredOn = newOccurredOn?.toString() ?: op.occurredOn,
                categoryId = if (updateCategory) newCategoryId else op.categoryId,
                note = newNote ?: op.note,
                version = CheckedMoneyMath.addExact(op.version, 1L),
            )
            db.operationDao().update(updatedOp)

            if (effectiveAmount != null && amountChanged) {
                for (p in postings) {
                    val newSigned = if (p.signedMinor < 0L) CheckedMoneyMath.negateExact(effectiveAmount) else effectiveAmount
                    db.postingDao().update(p.copy(signedMinor = newSigned))
                }
                for (acc in touchedAccounts) {
                    verifyAccountBalanceFitsLong(acc)
                }
            }

            // Only invalidate reconciliations on financially significant edits (amount or date), not note/category-only edits.
            val dateChanged = newOccurredOn != null && newOccurredOn.toString() != op.occurredOn
            if (amountChanged || dateChanged) {
                val affectedDate = minOf(
                    LocalDate.parse(op.occurredOn),
                    newOccurredOn ?: LocalDate.parse(op.occurredOn),
                )
                for (p in postings) {
                    val pDate = p.postedOn?.let(LocalDate::parse)?.let { minOf(it, affectedDate) } ?: affectedDate
                    invalidateAffectedReconciliations(p.accountId, pDate, "Операция $operationId изменена")
                }
            }
            operationId
        }
    }

    suspend fun cancelOperation(
        commandId: String,
        operationId: String,
        expectedVersion: Long,
        expectedGeneration: Long,
    ): CommandOutcome {
        val payload = canonicalPayload(
            "v1", "cancelOperation", operationId, expectedVersion.toString(), expectedGeneration.toString(),
        )
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            val op = db.operationDao().getById(operationId)
                ?: throw LedgerValidationException("Операция $operationId не найдена")
            if (op.version != expectedVersion) {
                throw VersionConflictException(operationId, expectedVersion, op.version)
            }
            if (op.cancelled) {
                throw LedgerValidationException("Операция уже отменена")
            }
            val activeChildren = db.operationDao().getActiveChildren(operationId)
            if (activeChildren.isNotEmpty()) {
                throw LedgerValidationException(
                    "Нельзя отменить операцию $operationId: есть активные связанные операции (${activeChildren.size})",
                )
            }

            // P1-04: Protect confirmed bank Allocation links on cancellation!
            val postings = db.postingDao().getByOperationId(operationId)
            for (p in postings) {
                val allocs = db.importDao().getAllocationsByPosting(p.id)
                if (allocs.isNotEmpty()) {
                    throw LedgerValidationException(
                        "Нельзя отменить операцию $operationId: движение ${p.id} подтверждено связью Allocation (${allocs.size})",
                    )
                }
            }

            db.operationDao().update(
                op.copy(
                    cancelled = true,
                    cancelledAtEpochMs = clockEpochMs(),
                    version = CheckedMoneyMath.addExact(op.version, 1L),
                ),
            )
            for (p in postings) {
                db.postingDao().update(p.copy(status = PostingStatus.CANCELLED.name))
                val pDate = p.postedOn?.let(LocalDate::parse) ?: LocalDate.parse(op.occurredOn)
                invalidateAffectedReconciliations(p.accountId, pDate, "Операция $operationId отменена")
            }
            operationId
        }
    }

    /**
     * Atomically commits a previewed statement import batch:
     * - Mandatory expectedGeneration & expectedRevision checks.
     * - Rejects foreign currency on ANY row (even SKIPPED) and invalid period intervals.
     * - Enforces transactional bankId deduplication & conflict checks inside the DB transaction (T04).
     * - Validates NEW operations via the same strict rules as manual input (no auto-income for unclear credits).
     * - Enforces exact postedOn confirmation for PENDING postings (T08).
     * - Marks dependent prior reconciliations STALE BEFORE persisting the new reconciliation (P0-04).
     * - Stores immutable JSON result in Receipt so replays return the exact original outcome (P1-02).
     */
    suspend fun commitStatementImport(cmd: StatementImportCommand): StatementImportOutcome {
        val payloadParts = mutableListOf(
            "v1", "commitStatementImport", cmd.batchId, cmd.reconciliationId, cmd.accountId,
            cmd.periodStart.toString(), cmd.periodEnd.toString(), cmd.fileFingerprint,
            cmd.parserVersion.toString(), cmd.statementOpeningMinor?.toString().orEmpty(),
            cmd.statementClosingMinor.toString(), cmd.declaredDebitMinor?.toString().orEmpty(),
            cmd.declaredCreditMinor?.toString().orEmpty(), cmd.dateSemantics.name,
            cmd.expectedGeneration.toString(), cmd.expectedRevision.toString(),
            cmd.rows.size.toString(),
        )
        for (r in cmd.rows) {
            payloadParts.add(r.rowId)
            payloadParts.add(r.sheetName)
            payloadParts.add(r.sectionIndex.toString())
            payloadParts.add(r.rowNumber.toString())
            payloadParts.add(r.occurredOn?.toString().orEmpty())
            payloadParts.add(r.postedOn?.toString().orEmpty())
            payloadParts.add(r.bankId.orEmpty())
            payloadParts.add(r.currency)
            payloadParts.add(r.signedMinor.toString())
            payloadParts.add(r.description)
            payloadParts.add(r.decision.name)
            payloadParts.add(r.newOperationId.orEmpty())
            payloadParts.add(r.newPostingId.orEmpty())
            payloadParts.add(r.newOperationKind?.name.orEmpty())
            payloadParts.add(r.newCategoryId.orEmpty())
            payloadParts.add(r.newNote.orEmpty())
            if (cmd.parserVersion >= 2 || r.relatedId != null) payloadParts.add(r.relatedId.orEmpty())
            payloadParts.add(r.existingAllocations.joinToString(",") { "${it.first}=${it.second}" })
        }
        val payload = canonicalPayload(*payloadParts.toTypedArray())

        val outcome = executeCommand(
            commandId = cmd.commandId,
            canonicalPayload = payload,
            expectedGeneration = cmd.expectedGeneration,
            expectedRevision = cmd.expectedRevision,
        ) { nextRevision ->
            if (cmd.periodStart > cmd.periodEnd) {
                throw LedgerValidationException("Начало периода (${cmd.periodStart}) позже конца периода (${cmd.periodEnd})")
            }
            val account = requireActiveKgsAccount(cmd.accountId)

            // P0-01: Validate currency and non-zero amount across ALL rows (even SKIPPED!).
            var computedDebit = 0L
            var computedCredit = 0L
            for (row in cmd.rows) {
                if (row.currency != account.currency) {
                    throw LedgerValidationException("Валюта строки ${row.rowId} (${row.currency}) не совпадает со счётом (${account.currency})")
                }
                if (row.signedMinor < 0L) {
                    computedDebit = CheckedMoneyMath.addExact(computedDebit, CheckedMoneyMath.negateExact(row.signedMinor))
                } else if (row.signedMinor > 0L) {
                    computedCredit = CheckedMoneyMath.addExact(computedCredit, row.signedMinor)
                } else {
                    throw LedgerValidationException("Нулевая сумма в строке импорта ${row.rowId}")
                }
            }

            db.importDao().insertBatch(
                ImportBatchEntity(
                    id = cmd.batchId,
                    accountId = cmd.accountId,
                    periodStart = cmd.periodStart.toString(),
                    periodEnd = cmd.periodEnd.toString(),
                    fileFingerprint = cmd.fileFingerprint,
                    parserVersion = cmd.parserVersion,
                    openingMinor = cmd.statementOpeningMinor,
                    closingMinor = cmd.statementClosingMinor,
                    declaredDebitMinor = cmd.declaredDebitMinor,
                    declaredCreditMinor = cmd.declaredCreditMinor,
                    computedDebitMinor = computedDebit,
                    computedCreditMinor = computedCredit,
                    rowCount = cmd.rows.size,
                    importedAtEpochMs = clockEpochMs(),
                ),
            )

            val affectedOthers = mutableMapOf<String, LocalDate>()
            val seenIds = HashSet<String>()
            val resolvedRowEntities = ArrayList<ImportRowEntity>(cmd.rows.size)
            val allocationsToInsert = ArrayList<AllocationEntity>()
            val allocatedPerPostingInBatch = HashMap<String, Long>()
            var allocSeq = 0
            var createdOps = 0
            var earliestAffectedDate: LocalDate? = null

            fun trackAffectedDate(date: LocalDate) {
                earliestAffectedDate = earliestAffectedDate?.let { minOf(it, date) } ?: date
            }

            // Insert parents first even when a bank exports in reverse chronological order.
            // Row coordinates and the canonical command retain the original file order.
            for (row in cmd.rows.sortedBy { if (it.newOperationKind == OperationKind.REFUND ||
                it.newOperationKind == OperationKind.FEE) 1 else 0 }) {
                var effectiveDecision = row.decision
                var targetAllocations: List<Pair<String, Long>> = row.existingAllocations

                // P0-03: Transactional bankId deduplication & conflict check within the account.
                if (row.bankId != null && effectiveDecision != ImportRowDecision.SKIPPED && effectiveDecision != ImportRowDecision.CONFLICT) {
                    if (!seenIds.add(row.bankId)) throw LedgerValidationException("Повтор банковского ID")
                    val priorSameIdRows = db.importDao().findRowsByAccountAndBankId(cmd.accountId, row.bankId)
                    if (priorSameIdRows.isNotEmpty()) {
                        val matchingPrior = priorSameIdRows.firstOrNull { prior ->
                            prior.signedMinor == row.signedMinor &&
                                prior.currency == row.currency &&
                                prior.occurredOn == row.occurredOn?.toString() &&
                                prior.postedOn == row.postedOn?.toString()
                        }
                        if (matchingPrior == null) {
                            throw LedgerValidationException(
                                "Конфликт по банковскому ID «${row.bankId}» в строке ${row.rowId}: дата, сумма или валюта отличаются от ранее импортированной записи",
                            )
                        }
                        val priorAllocs = db.importDao().getAllocationsByRow(matchingPrior.id)
                        if (priorAllocs.isNotEmpty() && effectiveDecision != ImportRowDecision.NEW &&
                            priorAllocs.associate { it.postingId to it.signedMinor } != targetAllocations.toMap()) {
                            throw LedgerValidationException("Изменились связи банковского ID")
                        }
                        if (priorAllocs.isNotEmpty() && effectiveDecision == ImportRowDecision.NEW) {
                            // Deduplicate automatically: reuse existing confirmed posting(s) with 0 new operations!
                            effectiveDecision = ImportRowDecision.DUPLICATE
                            targetAllocations = priorAllocs.map { it.postingId to it.signedMinor }
                        }
                    }
                }

                val rowEntity = ImportRowEntity(
                    id = row.rowId,
                    batchId = cmd.batchId,
                    sheetName = row.sheetName,
                    sectionIndex = row.sectionIndex,
                    rowNumber = row.rowNumber,
                    occurredOn = row.occurredOn?.toString(),
                    postedOn = row.postedOn?.toString(),
                    bankId = row.bankId,
                    currency = row.currency,
                    signedMinor = row.signedMinor,
                    description = row.description,
                    decision = effectiveDecision.name,
                )
                resolvedRowEntities.add(rowEntity)
                db.importDao().insertRows(listOf(rowEntity))

                if (effectiveDecision == ImportRowDecision.SKIPPED || effectiveDecision == ImportRowDecision.CONFLICT) {
                    continue
                }

                if (effectiveDecision == ImportRowDecision.NEW && targetAllocations.isEmpty()) {
                    // P0-02: Strict unified validation for new operations created during import.
                    val opKind = row.newOperationKind ?: when {
                        row.signedMinor < 0L -> OperationKind.EXPENSE
                        else -> throw LedgerValidationException(
                            "Неясное зачисление в строке ${row.rowId} требует явной классификации (newOperationKind)",
                        )
                    }
                    val occurred = row.occurredOn ?: row.postedOn
                        ?: throw LedgerValidationException("Отсутствует дата для новой операции строки ${row.rowId}")
                    val posted = row.postedOn
                        ?: throw LedgerValidationException("Отсутствует дата проведения (postedOn) для строки выписки ${row.rowId}")
                    val opId = row.newOperationId ?: "${cmd.batchId}_${row.rowId}_op"
                    val postId = row.newPostingId ?: "${opId}_p1"
                    val semantics = if (row.occurredOn != null) cmd.dateSemantics else DateSemantics.POSTED_FALLBACK
                    val amount = row.signedMinor
                    val related = row.relatedId
                    var category = row.newCategoryId
                    var original: String? = null
                    if (minOf(occurred, posted) < account.openingOn) {
                        throw LedgerValidationException("Операция до начала учёта")
                    }
                    val role = when (opKind) {
                        OperationKind.INCOME, OperationKind.EXPENSE -> {
                            validateSimpleOperation(opKind, amount, occurred, posted, account, category)
                            PostingRole.MAIN
                        }
                        OperationKind.TRANSFER -> {
                            if (related == null || related == account.id || category != null) {
                                throw LedgerValidationException("Выберите другой счёт перевода")
                            }
                            val other = requireActiveKgsAccount(related)
                            if (occurred < other.openingOn) throw LedgerValidationException("Счёт ещё не открыт")
                            affectedOthers[related] = minOf(affectedOthers[related] ?: occurred, occurred)
                            if (amount < 0) PostingRole.TRANSFER_OUT else PostingRole.TRANSFER_IN
                        }
                        OperationKind.REFUND, OperationKind.FEE -> {
                            val parent = related?.let { db.operationDao().getById(it) }
                                ?: throw LedgerValidationException("Выберите исходную операцию")
                            val source = db.postingDao().getByOperationId(parent.id).singleOrNull {
                                it.accountId == account.id && it.signedMinor < 0 && it.status != PostingStatus.CANCELLED.name
                            }
                            if (source == null || parent.cancelled || occurred < LocalDate.parse(parent.occurredOn)) {
                                throw LedgerValidationException("Недоступна исходная операция")
                            }
                            original = parent.id
                            if (opKind == OperationKind.REFUND) {
                                if (parent.kind != OperationKind.EXPENSE.name || amount <= 0 ||
                                    CheckedMoneyMath.addExact(sumActiveRefundsForPurchase(parent.id), amount) >
                                        CheckedMoneyMath.negateExact(source.signedMinor)) {
                                    throw LedgerValidationException("Проверьте сумму возврата и покупку")
                                }
                                category = parent.categoryId
                                PostingRole.REFUND
                            } else {
                                if (parent.kind != OperationKind.TRANSFER.name || amount >= 0 || category != null) {
                                    throw LedgerValidationException("Комиссия требует исходящего перевода")
                                }
                                PostingRole.FEE
                            }
                        }
                    }
                    db.operationDao().insert(
                        OperationEntity(opId, opKind.name, occurred.toString(), semantics.name,
                            category, row.newNote ?: row.description, original, 1L, false, null),
                    )
                    db.postingDao().insert(
                        PostingEntity(postId, opId, account.id, amount, role.name, posted.toString(), PostingStatus.POSTED.name),
                    )
                    if (opKind == OperationKind.TRANSFER) {
                        val pending = requireActiveKgsAccount(checkNotNull(related)).kind == AccountKind.MBANK
                        val opposite = if (amount < 0) PostingRole.TRANSFER_IN else PostingRole.TRANSFER_OUT
                        db.postingDao().insert(
                            PostingEntity("${postId}_other", opId, checkNotNull(related),
                                CheckedMoneyMath.negateExact(amount), opposite.name,
                                if (pending) null else occurred.toString(),
                                if (pending) PostingStatus.PENDING.name else PostingStatus.POSTED.name),
                        )
                    }
                    createdOps += 1
                    trackAffectedDate(minAffectedDate(occurred, posted))
                    targetAllocations = listOf(postId to row.signedMinor)
                }

                // P1-05: Every confirmed row (NEW/LINKED/DUPLICATE) MUST have non-empty allocations summing to row.signedMinor.
                if (targetAllocations.isEmpty()) {
                    throw LedgerValidationException(
                        "Подтверждённая строка ${row.rowId} (${effectiveDecision.name}) не имеет связей Allocation",
                    )
                }

                var rowAllocSum = 0L
                val seenPostingsForRow = HashSet<String>()
                for ((postingId, allocMinor) in targetAllocations) {
                    if (!seenPostingsForRow.add(postingId)) {
                        throw LedgerValidationException("Дублируется пара Allocation (${row.rowId}, $postingId)")
                    }
                    val posting = db.postingDao().getById(postingId)
                        ?: throw LedgerValidationException("Движение $postingId для Allocation не найдено")
                    val op = db.operationDao().getById(posting.operationId)
                        ?: throw LedgerValidationException("Операция ${posting.operationId} не найдена")
                    if (op.cancelled || posting.status == PostingStatus.CANCELLED.name) {
                        throw LedgerValidationException("Нельзя автоматически связывать отменённое движение $postingId")
                    }
                    if (posting.accountId != cmd.accountId) {
                        throw LedgerValidationException("Allocation запрещён для другого счёта (${posting.accountId} != ${cmd.accountId})")
                    }
                    if (signum(allocMinor) == 0 || signum(allocMinor) != signum(row.signedMinor) ||
                        signum(allocMinor) != signum(posting.signedMinor)
                    ) {
                        throw LedgerValidationException("Несовпадение знака Allocation для строки ${row.rowId} и движения $postingId")
                    }

                    // P1-06: Strict postedOn confirmation semantics (statement postedOn takes precedence for PENDING).
                    val stmtPostedOn = row.postedOn
                        ?: throw LedgerValidationException("Отсутствует дата проведения (postedOn) в строке выписки ${row.rowId}")
                    if (posting.status == PostingStatus.PENDING.name) {
                        val oldDate = posting.postedOn?.let(LocalDate::parse) ?: LocalDate.parse(op.occurredOn)
                        db.postingDao().update(
                            posting.copy(
                                status = PostingStatus.POSTED.name,
                                postedOn = stmtPostedOn.toString(),
                            ),
                        )
                        trackAffectedDate(minOf(oldDate, stmtPostedOn))
                    } else if (posting.postedOn != stmtPostedOn.toString()) {
                        throw LedgerValidationException(
                            "Дата проведения движения $postingId (${posting.postedOn}) не совпадает с датой строки выписки ($stmtPostedOn)",
                        )
                    }

                    val batchUsed = CheckedMoneyMath.addExact(allocatedPerPostingInBatch[postingId] ?: 0L, allocMinor)
                    if (absLong(batchUsed) > absLong(posting.signedMinor)) {
                        throw LedgerValidationException(
                            "Движение $postingId учтено в одной выписке сверх своей суммы ($batchUsed vs ${posting.signedMinor})",
                        )
                    }
                    allocatedPerPostingInBatch[postingId] = batchUsed
                    rowAllocSum = CheckedMoneyMath.addExact(rowAllocSum, allocMinor)

                    allocSeq += 1
                    allocationsToInsert.add(
                        AllocationEntity(
                            id = "${cmd.batchId}_alloc_$allocSeq",
                            rowId = row.rowId,
                            postingId = postingId,
                            signedMinor = allocMinor,
                        ),
                    )
                }

                if (rowAllocSum != row.signedMinor) {
                    throw LedgerValidationException(
                        "Сумма Allocation ($rowAllocSum) не равна сумме строки ${row.rowId} (${row.signedMinor})",
                    )
                }
            }

            if (allocationsToInsert.isNotEmpty()) {
                db.importDao().insertAllocations(allocationsToInsert)
            }

            // P0-04: Invalidate previously reconciled dependent periods BEFORE inserting the new reconciliation!
            earliestAffectedDate?.let { affected ->
                invalidateAffectedReconciliations(
                    cmd.accountId,
                    affected,
                    "Изменены движения импортом выписки ${cmd.batchId}",
                )
            }

            for ((id, firstDate) in affectedOthers) {
                verifyAccountBalanceFitsLong(requireActiveKgsAccount(id))
                invalidateAffectedReconciliations(id, firstDate, "Перевод из выписки")
            }
            // Verify account balance doesn't overflow Long after import writes.
            verifyAccountBalanceFitsLong(account)

            // Evaluate full reconciliation on the post-import state inside the same transaction.
            val allOps = db.operationDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val accPostings = db.postingDao().getByAccountId(cmd.accountId).map { it.toDomain() }
            val domainRows: List<ImportRow> = resolvedRowEntities.map { it.toDomain() }
            val domainAllocs: List<Allocation> = allocationsToInsert.map { it.toDomain() }

            val recResult = ReconciliationEngine.evaluate(
                ReconciliationCheckInput(
                    account = account,
                    periodStart = cmd.periodStart,
                    periodEnd = cmd.periodEnd,
                    statementOpeningMinor = cmd.statementOpeningMinor,
                    statementClosingMinor = cmd.statementClosingMinor,
                    statementDeclaredDebitMinor = cmd.declaredDebitMinor,
                    statementDeclaredCreditMinor = cmd.declaredCreditMinor,
                    batchRows = domainRows,
                    batchAllocations = domainAllocs,
                    accountPostings = accPostings,
                    operationsById = allOps,
                    hasUnresolvedConflicts = domainRows.any { it.decision == ImportRowDecision.CONFLICT },
                    dateSemantics = cmd.dateSemantics,
                ),
            )

            db.reconciliationDao().insert(
                ReconciliationEntity(
                    id = cmd.reconciliationId,
                    accountId = cmd.accountId,
                    periodStart = cmd.periodStart.toString(),
                    periodEnd = cmd.periodEnd.toString(),
                    balanceSource = BalanceSource.STATEMENT.name,
                    batchId = cmd.batchId,
                    calculatedClosingMinor = recResult.calculatedClosingMinor,
                    externalClosingMinor = recResult.externalClosingMinor,
                    discrepancyMinor = recResult.discrepancyMinor,
                    status = recResult.status.name,
                    checkedRevision = nextRevision,
                    reasonSummary = recResult.reasons.joinToString("; "),
                    checkedAtEpochMs = clockEpochMs(),
                ),
            )

            if (cmd.parserVersion >= 2) com.the1shenov.sakuta.backup.ensureBackupFitsAfterImport(db)
            serializeImportReceipt(cmd.batchId, createdOps, recResult)
        }

        val (createdOps, recResult) = deserializeImportReceipt(outcome.resultId)
        return StatementImportOutcome(
            commandOutcome = outcome,
            reconciliation = recResult,
            createdOperationsCount = createdOps,
        )
    }

    /**
     * Shifts an account's opening boundary earlier to accommodate older historical imports (AGENTS.md §4.6 & T08).
     * - Mandatory expectedGeneration & expectedRevision checks.
     * - Validates every historical operation with the same strict rules as manual input (P0-02).
     * - Accounts for BOTH existing active posted movements in DB inside [newOpeningOn .. oldOpeningOn - 1]
     *   AND the new [historicalOperations] when verifying the prior boundary (P1-08).
     * - Marks dependent reconciliations STALE from newOpeningOn (P0-04).
     */
    suspend fun shiftOpeningBackwardsWithHistoricalMovements(
        commandId: String,
        accountId: String,
        newOpeningOn: LocalDate,
        newOpeningMinor: Long,
        historicalOperations: List<HistoricalOperationSpec>,
        expectedGeneration: Long,
        expectedRevision: Long,
    ): CommandOutcome {
        val parts = mutableListOf(
            "v1", "shiftOpening", accountId, newOpeningOn.toString(), newOpeningMinor.toString(),
            expectedGeneration.toString(), expectedRevision.toString(), historicalOperations.size.toString(),
        )
        for (h in historicalOperations) {
            parts.add(h.operationId)
            parts.add(h.postingId)
            parts.add(h.kind.name)
            parts.add(h.occurredOn.toString())
            parts.add(h.postedOn?.toString().orEmpty())
            parts.add(h.signedMinor.toString())
            parts.add(h.categoryId.orEmpty())
            parts.add(h.note)
        }
        val payload = canonicalPayload(*parts.toTypedArray())

        return executeCommand(commandId, payload, expectedGeneration, expectedRevision) {
            val accEntity = db.accountDao().getById(accountId)
                ?: throw LedgerValidationException("Счёт $accountId не найден")
            val oldOpeningOn = LocalDate.parse(accEntity.openingOn)
            if (!newOpeningOn.isBefore(oldOpeningOn)) {
                throw LedgerValidationException("Новая начальная дата ($newOpeningOn) должна быть раньше прежней ($oldOpeningOn)")
            }

            val projectedAccount = accEntity.toDomain().copy(openingOn = newOpeningOn, openingMinor = newOpeningMinor)

            // P1-08: Account for any ALREADY existing active posted movements in [newOpeningOn .. oldOpeningOn - 1].
            val existingOpsById = db.operationDao().getAll().associateBy { it.id }
            val existingPostings = db.postingDao().getByAccountId(accountId)
            var existingIntervalDelta = 0L
            for (p in existingPostings) {
                if (p.status != PostingStatus.POSTED.name) continue
                val op = existingOpsById[p.operationId] ?: continue
                if (op.cancelled) continue
                val pDate = p.postedOn?.let(LocalDate::parse) ?: continue
                if (pDate >= newOpeningOn && pDate.isBefore(oldOpeningOn)) {
                    existingIntervalDelta = CheckedMoneyMath.addExact(existingIntervalDelta, p.signedMinor)
                }
            }

            var newHistoricalDelta = 0L
            for (h in historicalOperations) {
                val effectivePosted = h.postedOn
                    ?: throw LedgerValidationException("Отсутствует postedOn у исторической операции ${h.operationId}")
                if (effectivePosted < newOpeningOn || !effectivePosted.isBefore(oldOpeningOn)) {
                    throw LedgerValidationException(
                        "Историческая операция ${h.operationId} ($effectivePosted) выходит за интервал [$newOpeningOn..${oldOpeningOn.minusDays(1)}]",
                    )
                }
                // P0-02: Strict validation matching manual operations.
                validateSimpleOperation(
                    kind = h.kind,
                    signedMinor = h.signedMinor,
                    occurredOn = h.occurredOn,
                    postedOn = effectivePosted,
                    account = projectedAccount,
                    categoryId = h.categoryId,
                )
                newHistoricalDelta = CheckedMoneyMath.addExact(newHistoricalDelta, h.signedMinor)
            }

            val totalIntervalDelta = CheckedMoneyMath.addExact(existingIntervalDelta, newHistoricalDelta)
            val projectedPriorBoundary = CheckedMoneyMath.addExact(newOpeningMinor, totalIntervalDelta)
            if (projectedPriorBoundary != accEntity.openingMinor) {
                throw LedgerValidationException(
                    "Прежняя граница не сходится: $newOpeningMinor + ($totalIntervalDelta) = $projectedPriorBoundary != ${accEntity.openingMinor}",
                )
            }

            db.accountDao().update(
                accEntity.copy(
                    openingOn = newOpeningOn.toString(),
                    openingMinor = newOpeningMinor,
                ),
            )
            for (h in historicalOperations) {
                db.operationDao().insert(
                    OperationEntity(
                        id = h.operationId,
                        kind = h.kind.name,
                        occurredOn = h.occurredOn.toString(),
                        dateSemantics = DateSemantics.OCCURRED.name,
                        categoryId = h.categoryId,
                        note = h.note,
                        originalId = null,
                        version = 1L,
                        cancelled = false,
                        cancelledAtEpochMs = null,
                    ),
                )
                db.postingDao().insert(
                    PostingEntity(
                        id = h.postingId,
                        operationId = h.operationId,
                        accountId = accountId,
                        signedMinor = h.signedMinor,
                        role = PostingRole.MAIN.name,
                        postedOn = (h.postedOn ?: h.occurredOn).toString(),
                        status = PostingStatus.POSTED.name,
                    ),
                )
            }
            verifyAccountBalanceFitsLong(projectedAccount)
            // P0-04: Mark dependent reconciliations STALE from newOpeningOn!
            invalidateAffectedReconciliations(
                accountId,
                newOpeningOn,
                "Сдвинута начальная граница счёта на $newOpeningOn",
            )
            accountId
        }
    }

    data class HistoricalOperationSpec(
        val operationId: String,
        val postingId: String = "${operationId}_p1",
        val kind: OperationKind,
        val occurredOn: LocalDate,
        val postedOn: LocalDate? = occurredOn,
        val signedMinor: Long,
        val categoryId: String? = null,
        val note: String = "",
    )

    suspend fun bumpGenerationForRestore(): DatasetMeta = db.withTransaction {
        val current = ensureDataset()
        val next = current.copy(
            generation = CheckedMoneyMath.addExact(current.generation, 1L),
            revision = 0L,
            updatedAtEpochMs = clockEpochMs(),
        )
        db.datasetDao().update(next)
        db.draftDao().deleteAll()
        next.toDomain()
    }

    private suspend fun validateSimpleOperation(
        kind: OperationKind,
        signedMinor: Long,
        occurredOn: LocalDate,
        postedOn: LocalDate?,
        account: Account,
        categoryId: String?,
    ) {
        if (occurredOn < account.openingOn) {
            throw LedgerValidationException("Дата операции ($occurredOn) раньше начальной даты счёта (${account.openingOn})")
        }
        if (postedOn != null && postedOn < account.openingOn) {
            throw LedgerValidationException("Дата проведения ($postedOn) раньше начальной даты счёта (${account.openingOn})")
        }
        when (kind) {
            OperationKind.EXPENSE -> {
                if (signedMinor >= 0L) {
                    throw LedgerValidationException("Расход (EXPENSE) должен иметь отрицательную сумму ($signedMinor)")
                }
                if (categoryId != null) {
                    val cat = db.categoryDao().getById(categoryId)
                        ?: throw LedgerValidationException("Категория $categoryId не найдена")
                    if (cat.kind != CategoryKind.EXPENSE.name) {
                        throw LedgerValidationException("Категория $categoryId не относится к расходам")
                    }
                }
            }
            OperationKind.INCOME -> {
                if (signedMinor <= 0L) {
                    throw LedgerValidationException("Доход (INCOME) должен иметь положительную сумму ($signedMinor)")
                }
                if (categoryId != null) {
                    val cat = db.categoryDao().getById(categoryId)
                        ?: throw LedgerValidationException("Категория $categoryId не найдена")
                    if (cat.kind != CategoryKind.INCOME.name) {
                        throw LedgerValidationException("Категория $categoryId не относится к доходам")
                    }
                }
            }
            OperationKind.TRANSFER, OperationKind.REFUND, OperationKind.FEE -> {
                throw LedgerValidationException(
                    "Операция типа $kind требует полной связанной структуры и не может быть создана как одиночная запись",
                )
            }
        }
    }

    private fun validateNewPostingStatusAndDate(status: PostingStatus, postedOn: LocalDate?) {
        if (status == PostingStatus.CANCELLED) {
            throw LedgerValidationException("Нельзя создать активную операцию со статусом движения CANCELLED")
        }
        if (status == PostingStatus.POSTED && postedOn == null) {
            throw LedgerValidationException("Для проведённого движения (POSTED) обязательна дата проведения postedOn")
        }
    }

    private suspend fun verifyAccountBalanceFitsLong(account: Account) {
        val ops = db.operationDao().getAll().map { it.toDomain() }.associateBy { it.id }
        val postings = db.postingDao().getByAccountId(account.id).map { it.toDomain() }
        LedgerCalculator.accountBalanceThrough(account, ops, postings, LocalDate.MAX, usePostedDate = false)
        LedgerCalculator.accountBalanceThrough(account, ops, postings, LocalDate.MAX, usePostedDate = true)
    }

    private suspend fun executeCommand(
        commandId: String,
        canonicalPayload: String,
        expectedGeneration: Long?,
        expectedRevision: Long?,
        action: suspend (nextRevision: Long) -> String,
    ): CommandOutcome {
        if (commandId.isBlank()) throw LedgerValidationException("commandId не может быть пустым")
        val payloadHash = sha256Hex(canonicalPayload)

        return db.withTransaction {
            val dataset = ensureDataset()
            if (expectedGeneration != null && dataset.generation != expectedGeneration) {
                throw GenerationMismatchException(expectedGeneration, dataset.generation)
            }

            val existingReceipt = db.receiptDao().find(dataset.generation, commandId)
            if (existingReceipt != null) {
                if (existingReceipt.payloadHash == payloadHash) {
                    return@withTransaction CommandOutcome(
                        resultId = existingReceipt.resultJson,
                        generation = dataset.generation,
                        resultingRevision = existingReceipt.resultingRevision,
                        replayed = true,
                    )
                } else {
                    throw CommandConflictException(commandId)
                }
            }

            if (expectedRevision != null && dataset.revision != expectedRevision) {
                throw StaleRevisionException(expectedRevision, dataset.revision)
            }

            val nextRevision = CheckedMoneyMath.addExact(dataset.revision, 1L)
            val resultId = action(nextRevision)

            val now = clockEpochMs()
            db.datasetDao().update(dataset.copy(revision = nextRevision, updatedAtEpochMs = now))
            db.receiptDao().insert(
                ReceiptEntity(
                    generation = dataset.generation,
                    commandId = commandId,
                    payloadHash = payloadHash,
                    resultJson = resultId,
                    resultingRevision = nextRevision,
                    createdAtEpochMs = now,
                ),
            )
            CommandOutcome(
                resultId = resultId,
                generation = dataset.generation,
                resultingRevision = nextRevision,
                replayed = false,
            )
        }
    }

    private suspend fun ensureDataset(): DatasetEntity {
        val existing = db.datasetDao().get()
        if (existing != null) return existing
        val created = DatasetEntity(id = 1, generation = 1L, revision = 0L, updatedAtEpochMs = clockEpochMs())
        db.datasetDao().insert(created)
        return created
    }

    private suspend fun requireActiveKgsAccount(accountId: String): Account {
        val entity = db.accountDao().getById(accountId)
            ?: throw LedgerValidationException("Счёт $accountId не найден")
        if (entity.archived) throw LedgerValidationException("Счёт «${entity.name}» в архиве")
        if (entity.currency != LedgerConstants.CURRENCY_KGS) {
            throw LedgerValidationException("Счёт «${entity.name}» не в валюте ${LedgerConstants.CURRENCY_KGS}")
        }
        return entity.toDomain()
    }

    private suspend fun sumActiveRefundsForPurchase(purchaseOperationId: String): Long {
        val children = db.operationDao().getActiveChildren(purchaseOperationId)
        var sum = 0L
        for (child in children) {
            if (child.kind != OperationKind.REFUND.name) continue
            for (p in db.postingDao().getByOperationId(child.id)) {
                if (p.status != PostingStatus.CANCELLED.name && p.signedMinor > 0L) {
                    sum = CheckedMoneyMath.addExact(sum, p.signedMinor)
                }
            }
        }
        return sum
    }

    private suspend fun invalidateAffectedReconciliations(accountId: String, affectedDate: LocalDate, reason: String) {
        db.reconciliationDao().markStaleFromDate(accountId, affectedDate.toString(), reason)
    }

    private fun minAffectedDate(occurredOn: LocalDate, postedOn: LocalDate?): LocalDate =
        if (postedOn != null) minOf(occurredOn, postedOn) else occurredOn

    private fun canonicalPayload(vararg parts: String): String = buildString {
        for (p in parts) {
            append(p.length)
            append(':')
            append(p)
            append(';')
        }
    }

    private fun serializeImportReceipt(
        batchId: String,
        createdOps: Int,
        rec: ReconciliationResult,
    ): String = JSONObject().apply {
        put("batchId", batchId)
        put("createdOperationsCount", createdOps)
        put("status", rec.status.name)
        put("calculatedClosingMinor", rec.calculatedClosingMinor)
        put("externalClosingMinor", rec.externalClosingMinor)
        put("discrepancyMinor", rec.discrepancyMinor)
        put("unmatchedStatementRowIds", JSONArray(rec.unmatchedStatementRowIds))
        put("unmatchedPostedPostingIds", JSONArray(rec.unmatchedPostedPostingIds))
        put("reasons", JSONArray(rec.reasons))
    }.toString()

    private fun deserializeImportReceipt(json: String): Pair<Int, ReconciliationResult> {
        val obj = JSONObject(json)
        val created = obj.getInt("createdOperationsCount")
        val unmatchedRows = obj.getJSONArray("unmatchedStatementRowIds").let { arr ->
            List(arr.length()) { arr.getString(it) }
        }
        val unmatchedPostings = obj.getJSONArray("unmatchedPostedPostingIds").let { arr ->
            List(arr.length()) { arr.getString(it) }
        }
        val reasons = obj.getJSONArray("reasons").let { arr ->
            List(arr.length()) { arr.getString(it) }
        }
        return created to ReconciliationResult(
            status = ReconciliationStatus.valueOf(obj.getString("status")),
            calculatedClosingMinor = obj.getLong("calculatedClosingMinor"),
            externalClosingMinor = obj.getLong("externalClosingMinor"),
            discrepancyMinor = obj.getLong("discrepancyMinor"),
            unmatchedStatementRowIds = unmatchedRows,
            unmatchedPostedPostingIds = unmatchedPostings,
            reasons = reasons,
        )
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(((b.toInt() ushr 4) and 0xF).toString(16))
            sb.append((b.toInt() and 0xF).toString(16))
        }
        return sb.toString()
    }

    private fun signum(v: Long): Int = when {
        v > 0L -> 1
        v < 0L -> -1
        else -> 0
    }

    private fun absLong(v: Long): Long = if (v < 0L) CheckedMoneyMath.negateExact(v) else v

    // -------------------------------------------------------------------------
    // S3: Settings, Account/Category management, Transactional Draft Commit & Snapshot
    // -------------------------------------------------------------------------

    suspend fun renameAccount(
        commandId: String,
        accountId: String,
        newName: String,
        expectedGeneration: Long,
    ): CommandOutcome {
        val trimmed = newName.trim()
        val payload = canonicalPayload("v1", "renameAccount", accountId, trimmed)
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            if (trimmed.isBlank()) throw LedgerValidationException("Имя счёта не может быть пустым")
            val acc = db.accountDao().getById(accountId)
                ?: throw LedgerValidationException("Счёт $accountId не найден")
            db.accountDao().update(acc.copy(name = trimmed))
            accountId
        }
    }

    suspend fun updateAccountDisplay(
        commandId: String,
        accountId: String,
        hiddenOnHome: Boolean? = null,
        sortOrder: Int? = null,
        expectedGeneration: Long,
    ): CommandOutcome {
        val payload = canonicalPayload(
            "v1", "updateAccountDisplay", accountId,
            hiddenOnHome?.toString().orEmpty(), sortOrder?.toString().orEmpty(),
        )
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            val acc = db.accountDao().getById(accountId)
                ?: throw LedgerValidationException("Счёт $accountId не найден")
            db.accountDao().update(
                acc.copy(
                    hiddenOnHome = hiddenOnHome ?: acc.hiddenOnHome,
                    sortOrder = sortOrder ?: acc.sortOrder,
                ),
            )
            accountId
        }
    }

    suspend fun setPrimaryAccount(
        commandId: String,
        accountId: String?,
        expectedGeneration: Long,
    ): CommandOutcome {
        val payload = canonicalPayload("v1", "setPrimaryAccount", accountId.orEmpty())
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            if (accountId != null) {
                val target = db.accountDao().getById(accountId)
                    ?: throw LedgerValidationException("Счёт $accountId не найден")
                if (target.archived) {
                    throw LedgerValidationException("Архивный счёт нельзя сделать основным")
                }
            }
            val all = db.accountDao().getAll()
            for (acc in all) {
                val shouldBePrimary = (acc.id == accountId)
                if (acc.isPrimary != shouldBePrimary) {
                    db.accountDao().update(acc.copy(isPrimary = shouldBePrimary))
                }
            }
            val current = ensureSettings()
            db.settingsDao().upsert(current.copy(primaryAccountId = accountId))
            accountId.orEmpty()
        }
    }

    suspend fun renameCategory(
        commandId: String,
        categoryId: String,
        newName: String,
        expectedGeneration: Long,
    ): CommandOutcome {
        val trimmed = newName.trim()
        val payload = canonicalPayload("v1", "renameCategory", categoryId, trimmed)
        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            if (trimmed.isBlank()) throw LedgerValidationException("Имя категории не может быть пустым")
            val cat = db.categoryDao().getById(categoryId)
                ?: throw LedgerValidationException("Категория $categoryId не найдена")
            db.categoryDao().update(cat.copy(name = trimmed))
            categoryId
        }
    }

    suspend fun getSettings(): AppSettings = db.withTransaction {
        ensureSettings().toAppSettings()
    }

    fun observeSettings(): Flow<AppSettings> = db.settingsDao().observe().map { entity ->
        entity?.toAppSettings() ?: AppSettings.DEFAULT
    }

    suspend fun updateViewSettings(
        themeMode: ThemeMode? = null,
        recentLimit: Int? = null,
        homeSectionOrder: List<HomeSection>? = null,
        expectedGeneration: Long? = null,
    ): AppSettings = db.withTransaction {
        if (expectedGeneration != null) {
            val dataset = ensureDataset()
            if (dataset.generation != expectedGeneration) {
                throw GenerationMismatchException(expectedGeneration, dataset.generation)
            }
        }
        val current = ensureSettings()
        val clampedRecent = (recentLimit ?: current.recentLimit).coerceIn(1, 50)
        val orderCsv = homeSectionOrder?.joinToString(",") { it.name } ?: current.homeSectionOrderCsv
        val updated = current.copy(
            themeMode = themeMode?.name ?: current.themeMode,
            recentLimit = clampedRecent,
            homeSectionOrderCsv = orderCsv,
        )
        db.settingsDao().upsert(updated)
        updated.toAppSettings()
    }

    /**
     * Resets Home view preferences (order, recentLimit, visibility) WITHOUT touching the ledger.
     */
    suspend fun resetHomeViewSettings(
        expectedGeneration: Long? = null,
    ): AppSettings = db.withTransaction {
        if (expectedGeneration != null) {
            val dataset = ensureDataset()
            if (dataset.generation != expectedGeneration) {
                throw GenerationMismatchException(expectedGeneration, dataset.generation)
            }
        }
        val current = ensureSettings()
        val updated = current.copy(
            recentLimit = AppSettings.DEFAULT_RECENT_LIMIT,
            homeSectionOrderCsv = AppSettings.DEFAULT_HOME_SECTIONS.joinToString(",") { it.name },
            hiddenAccountIdsCsv = "",
        )
        db.settingsDao().upsert(updated)
        for (acc in db.accountDao().getAll()) {
            if (acc.hiddenOnHome) {
                db.accountDao().update(acc.copy(hiddenOnHome = false))
            }
        }
        updated.toAppSettings()
    }

    suspend fun findCommandOutcome(generation: Long, commandId: String): CommandOutcome? {
        val receipt = db.receiptDao().find(generation, commandId) ?: return null
        return CommandOutcome(
            resultId = receipt.resultJson,
            generation = receipt.generation,
            resultingRevision = receipt.resultingRevision,
            replayed = true,
        )
    }

    /**
     * Atomically commits a local [DraftEntity] as a ledger operation, records its Receipt,
     * and deletes the draft inside a single Room transaction (T11).
     *
     * Deterministic IDs are derived from [draft.id], so double-taps or retries after
     * crash-after-commit replay the existing Receipt without duplicating the operation.
     */
    suspend fun commitDraft(
        draft: DraftEntity,
        expectedGeneration: Long,
    ): CommandOutcome {
        val kind = runCatching { OperationKind.valueOf(draft.kind) }
            .getOrElse { throw LedgerValidationException("Неизвестный тип операции: ${draft.kind}") }
        val amountMinor = when (val parsed = MoneyParser.parseTyiyn(draft.amountRaw)) {
            is AmountParseResult.Valid -> parsed.minorUnits
            is AmountParseResult.Invalid -> throw LedgerValidationException("Некорректная сумма: ${parsed.reason}")
        }
        val occurredOn = runCatching { LocalDate.parse(draft.occurredOn) }
            .getOrElse { throw LedgerValidationException("Некорректная дата: ${draft.occurredOn}") }
        val accountId = draft.accountId?.takeIf { it.isNotBlank() }
            ?: throw LedgerValidationException("Выберите счёт")

        val commandId = DraftStore.commandIdFor(draft.id)
        val operationId = DraftStore.operationIdFor(draft.id)
        val note = draft.note.trim()

        val feeMinor: Long? = if (kind == OperationKind.TRANSFER && draft.feeRaw.isNotBlank()) {
            when (val parsedFee = MoneyParser.parseTyiyn(draft.feeRaw)) {
                is AmountParseResult.Valid -> parsedFee.minorUnits
                is AmountParseResult.Invalid -> throw LedgerValidationException("Некорректная комиссия: ${parsedFee.reason}")
            }
        } else {
            null
        }

        val payload = canonicalPayload(
            "v1", "commitDraft", draft.id, kind.name, amountMinor.toString(),
            accountId, draft.targetAccountId.orEmpty(), draft.categoryId.orEmpty(),
            occurredOn.toString(), note, feeMinor?.toString().orEmpty(),
        )

        return executeCommand(commandId, payload, expectedGeneration, expectedRevision = null) {
            val acc = requireActiveKgsAccount(accountId)
            val isManualMbank = acc.kind == AccountKind.MBANK
            val postingStatus = if (isManualMbank) PostingStatus.PENDING else PostingStatus.POSTED
            val postedOn = if (isManualMbank) null else occurredOn

            when (kind) {
                OperationKind.EXPENSE -> {
                    val signedMinor = CheckedMoneyMath.negateExact(amountMinor)
                    validateSimpleOperation(
                        kind = OperationKind.EXPENSE,
                        signedMinor = signedMinor,
                        occurredOn = occurredOn,
                        postedOn = postedOn,
                        account = acc,
                        categoryId = draft.categoryId,
                    )
                    db.operationDao().insert(
                        OperationEntity(
                            id = operationId,
                            kind = OperationKind.EXPENSE.name,
                            occurredOn = occurredOn.toString(),
                            dateSemantics = DateSemantics.OCCURRED.name,
                            categoryId = draft.categoryId,
                            note = note,
                            originalId = null,
                            version = 1L,
                            cancelled = false,
                            cancelledAtEpochMs = null,
                        ),
                    )
                    db.postingDao().insert(
                        PostingEntity(
                            id = DraftStore.postingIdFor(draft.id),
                            operationId = operationId,
                            accountId = accountId,
                            signedMinor = signedMinor,
                            role = PostingRole.MAIN.name,
                            postedOn = postedOn?.toString(),
                            status = postingStatus.name,
                        ),
                    )
                    verifyAccountBalanceFitsLong(acc)
                    invalidateAffectedReconciliations(accountId, minAffectedDate(occurredOn, postedOn), "Добавлен расход $operationId")
                }

                OperationKind.INCOME -> {
                    validateSimpleOperation(
                        kind = OperationKind.INCOME,
                        signedMinor = amountMinor,
                        occurredOn = occurredOn,
                        postedOn = postedOn,
                        account = acc,
                        categoryId = draft.categoryId,
                    )
                    db.operationDao().insert(
                        OperationEntity(
                            id = operationId,
                            kind = OperationKind.INCOME.name,
                            occurredOn = occurredOn.toString(),
                            dateSemantics = DateSemantics.OCCURRED.name,
                            categoryId = draft.categoryId,
                            note = note,
                            originalId = null,
                            version = 1L,
                            cancelled = false,
                            cancelledAtEpochMs = null,
                        ),
                    )
                    db.postingDao().insert(
                        PostingEntity(
                            id = DraftStore.postingIdFor(draft.id),
                            operationId = operationId,
                            accountId = accountId,
                            signedMinor = amountMinor,
                            role = PostingRole.MAIN.name,
                            postedOn = postedOn?.toString(),
                            status = postingStatus.name,
                        ),
                    )
                    verifyAccountBalanceFitsLong(acc)
                    invalidateAffectedReconciliations(accountId, minAffectedDate(occurredOn, postedOn), "Добавлен доход $operationId")
                }

                OperationKind.TRANSFER -> {
                    val toAccountId = draft.targetAccountId?.takeIf { it.isNotBlank() }
                        ?: throw LedgerValidationException("Выберите счёт зачисления")
                    if (toAccountId == accountId) {
                        throw LedgerValidationException("Перевод возможен только между разными счетами")
                    }
                    val toAcc = requireActiveKgsAccount(toAccountId)
                    if (occurredOn < acc.openingOn || occurredOn < toAcc.openingOn) {
                        throw LedgerValidationException("Дата перевода раньше начальной даты одного из счетов")
                    }
                    val toManualMbank = toAcc.kind == AccountKind.MBANK
                    val toStatus = if (toManualMbank) PostingStatus.PENDING else PostingStatus.POSTED
                    val toPostedOn = if (toManualMbank) null else occurredOn

                    db.operationDao().insert(
                        OperationEntity(
                            id = operationId,
                            kind = OperationKind.TRANSFER.name,
                            occurredOn = occurredOn.toString(),
                            dateSemantics = DateSemantics.OCCURRED.name,
                            categoryId = null,
                            note = note,
                            originalId = null,
                            version = 1L,
                            cancelled = false,
                            cancelledAtEpochMs = null,
                        ),
                    )
                    db.postingDao().insertAll(
                        listOf(
                            PostingEntity(
                                id = DraftStore.transferOutPostingIdFor(draft.id),
                                operationId = operationId,
                                accountId = accountId,
                                signedMinor = CheckedMoneyMath.negateExact(amountMinor),
                                role = PostingRole.TRANSFER_OUT.name,
                                postedOn = postedOn?.toString(),
                                status = postingStatus.name,
                            ),
                            PostingEntity(
                                id = DraftStore.transferInPostingIdFor(draft.id),
                                operationId = operationId,
                                accountId = toAccountId,
                                signedMinor = amountMinor,
                                role = PostingRole.TRANSFER_IN.name,
                                postedOn = toPostedOn?.toString(),
                                status = toStatus.name,
                            ),
                        ),
                    )
                    if (feeMinor != null) {
                        val feeOpId = DraftStore.feeOperationIdFor(draft.id)
                        db.operationDao().insert(
                            OperationEntity(
                                id = feeOpId,
                                kind = OperationKind.FEE.name,
                                occurredOn = occurredOn.toString(),
                                dateSemantics = DateSemantics.OCCURRED.name,
                                categoryId = null,
                                note = if (note.isNotBlank()) "Комиссия: $note" else "Комиссия за перевод",
                                originalId = operationId,
                                version = 1L,
                                cancelled = false,
                                cancelledAtEpochMs = null,
                            ),
                        )
                        db.postingDao().insert(
                            PostingEntity(
                                id = DraftStore.feePostingIdFor(draft.id),
                                operationId = feeOpId,
                                accountId = accountId,
                                signedMinor = CheckedMoneyMath.negateExact(feeMinor),
                                role = PostingRole.FEE.name,
                                postedOn = postedOn?.toString(),
                                status = postingStatus.name,
                            ),
                        )
                    }
                    verifyAccountBalanceFitsLong(acc)
                    verifyAccountBalanceFitsLong(toAcc)
                    invalidateAffectedReconciliations(accountId, minAffectedDate(occurredOn, postedOn), "Добавлен перевод $operationId")
                    invalidateAffectedReconciliations(toAccountId, minAffectedDate(occurredOn, toPostedOn), "Добавлен перевод $operationId")
                }

                OperationKind.REFUND, OperationKind.FEE -> {
                    throw LedgerValidationException("Тип $kind не создаётся через черновик")
                }
            }

            // Delete the draft atomically in the same transaction so it can never be double-submitted.
            db.draftDao().deleteById(draft.id)
            operationId
        }
    }

    suspend fun readLedgerSnapshot(): LedgerSnapshot = db.withTransaction {
        val dataset = ensureDataset().toDomain()
        val settings = ensureSettings().toAppSettings()
        val accounts = db.accountDao().getAll().map { it.toDomain() }
        val categories = db.categoryDao().getAll().map { it.toDomain() }
        val operations = db.operationDao().getAll().map { it.toDomain() }
        val postings = db.postingDao().getAll().map { it.toDomain() }
        val batches = db.importDao().getAllBatches().map { it.toDomain() }
        val reconciliations = db.reconciliationDao().getAll().map { it.toDomain() }
        LedgerSnapshot(
            dataset = dataset,
            settings = settings,
            accounts = accounts,
            categories = categories,
            operations = operations,
            postings = postings,
            batches = batches,
            reconciliations = reconciliations,
        )
    }

    /**
     * Observes ledger & settings changes and emits a transactionally consistent [LedgerSnapshot],
     * avoiding transient desync between operations and postings.
     */
    fun observeLedgerSnapshot(): Flow<LedgerSnapshot> = combine(
        db.datasetDao().observe(),
        db.settingsDao().observe(),
        db.accountDao().observeAll(),
    ) { _, _, _ -> Unit }.map { readLedgerSnapshot() }

    private suspend fun ensureSettings(): SettingsEntity {
        val existing = db.settingsDao().get()
        if (existing != null) return existing
        val created = SettingsEntity(
            id = 1,
            settingsVersion = 1,
            primaryAccountId = null,
            recentLimit = AppSettings.DEFAULT_RECENT_LIMIT,
            homeSectionOrderCsv = AppSettings.DEFAULT_HOME_SECTIONS.joinToString(",") { it.name },
            hiddenAccountIdsCsv = "",
            themeMode = ThemeMode.DARK.name,
        )
        db.settingsDao().upsert(created)
        return created
    }
}

enum class ThemeMode {
    DARK,
    LIGHT,
    SYSTEM,
}

enum class HomeSection {
    BALANCE,
    LAST_STATEMENT,
    MONTH_SUMMARY,
    RECENT_OPERATIONS,
}

data class AppSettings(
    val settingsVersion: Int = 1,
    val primaryAccountId: String? = null,
    val recentLimit: Int = DEFAULT_RECENT_LIMIT,
    val homeSectionOrder: List<HomeSection> = DEFAULT_HOME_SECTIONS,
    val themeMode: ThemeMode = ThemeMode.DARK,
) {
    companion object {
        const val DEFAULT_RECENT_LIMIT = 5
        val DEFAULT_HOME_SECTIONS = listOf(
            HomeSection.BALANCE,
            HomeSection.LAST_STATEMENT,
            HomeSection.MONTH_SUMMARY,
            HomeSection.RECENT_OPERATIONS,
        )
        val DEFAULT = AppSettings()
    }
}

private fun SettingsEntity.toAppSettings(): AppSettings {
    val parsedOrder = homeSectionOrderCsv
        .split(",")
        .mapNotNull { token -> runCatching { HomeSection.valueOf(token.trim()) }.getOrNull() }
        .distinct()
        .ifEmpty { AppSettings.DEFAULT_HOME_SECTIONS }
    val completeOrder = parsedOrder + AppSettings.DEFAULT_HOME_SECTIONS.filterNot { it in parsedOrder }
    val parsedTheme = runCatching { ThemeMode.valueOf(themeMode) }.getOrDefault(ThemeMode.DARK)
    return AppSettings(
        settingsVersion = settingsVersion,
        primaryAccountId = primaryAccountId,
        recentLimit = recentLimit.coerceIn(1, 50),
        homeSectionOrder = completeOrder,
        themeMode = parsedTheme,
    )
}

data class LedgerSnapshot(
    val dataset: DatasetMeta,
    val settings: AppSettings,
    val accounts: List<Account>,
    val categories: List<Category>,
    val operations: List<Operation>,
    val postings: List<Posting>,
    val batches: List<ImportBatch>,
    val reconciliations: List<Reconciliation>,
)
