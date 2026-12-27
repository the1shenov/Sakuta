package com.the1shenov.sakuta.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.DateSemantics
import com.the1shenov.sakuta.domain.ImportRowDecision
import com.the1shenov.sakuta.domain.LedgerCalculator
import com.the1shenov.sakuta.domain.LedgerValidationException
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.domain.PostingStatus
import com.the1shenov.sakuta.domain.ReconciliationStatus
import com.the1shenov.sakuta.domain.StaleRevisionException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LedgerScenariosT01ToT09Test {

    private fun newDb(): SakutaDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, SakutaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @Test
    fun t01ReferenceJsonBalancesCategoriesAndDeltasMatchExactly() = runTest {
        val db = newDb()
        try {
            val repo = LedgerRepository(db)
            val openDate = LocalDate.of(2026, 4, 1)

            repo.createAccount("c1", Account("acc_mbank", "MBANK", AccountKind.MBANK, openingMinor = 1_000_000L, openingOn = openDate))
            repo.createAccount("c2", Account("acc_cash", "Наличные", AccountKind.CASH, openingMinor = 50_000L, openingOn = openDate))
            repo.createCategory("c3", Category("cat_groceries", "Продукты", CategoryKind.EXPENSE))
            repo.createCategory("c4", Category("cat_fee", "Комиссия", CategoryKind.EXPENSE))
            repo.createCategory("c5", Category("cat_transport", "Транспорт", CategoryKind.EXPENSE))
            repo.createCategory("c6", Category("cat_salary", "Доход", CategoryKind.INCOME))

            repo.recordIncome("c7", "op_income", accountId = "acc_mbank", amountMinor = 500_000L, occurredOn = LocalDate.of(2026, 4, 2), categoryId = "cat_salary")
            repo.recordExpense("c8", "op_purchase", accountId = "acc_mbank", amountMinor = 125_050L, occurredOn = LocalDate.of(2026, 4, 3), categoryId = "cat_groceries")
            repo.recordRefund("c9", "op_refund", originalPurchaseId = "op_purchase", amountMinor = 20_000L, occurredOn = LocalDate.of(2026, 4, 4))
            repo.recordTransfer(
                commandId = "c10",
                transferOperationId = "op_transfer",
                fromAccountId = "acc_mbank",
                toAccountId = "acc_cash",
                amountMinor = 200_000L,
                occurredOn = LocalDate.of(2026, 4, 5),
                feeAmountMinor = 1_000L,
                feeOperationId = "op_fee",
                feeCategoryId = "cat_fee",
            )
            repo.recordExpense("c11", "op_transport", accountId = "acc_mbank", amountMinor = 30_000L, occurredOn = LocalDate.of(2026, 4, 8), categoryId = "cat_transport")

            val accounts = db.accountDao().getAll().map { it.toDomain() }
            val accountsById = accounts.associateBy { it.id }
            val opsById = db.operationDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val postings = db.postingDao().getAll().map { it.toDomain() }

            val mbank = accountsById.getValue("acc_mbank")
            val cash = accountsById.getValue("acc_cash")

            assertEquals(1_193_950L, LedgerCalculator.accountBalanceThrough(mbank, opsById, postings, LocalDate.of(2026, 4, 7)))
            assertEquals(1_163_950L, LedgerCalculator.accountBalanceThrough(mbank, opsById, postings, LocalDate.of(2026, 4, 8)))
            assertEquals(250_000L, LedgerCalculator.accountBalanceThrough(cash, opsById, postings, LocalDate.of(2026, 4, 8)))
            assertEquals(1_413_950L, LedgerCalculator.totalBalanceThrough(accounts, opsById, postings, LocalDate.of(2026, 4, 8)))

            val allSummary = LedgerCalculator.periodSummary(
                accountsById = accountsById,
                operationsById = opsById,
                postings = postings,
                fromDate = LocalDate.of(2026, 4, 1),
                toDate = LocalDate.of(2026, 4, 30),
            )
            assertEquals(500_000L, allSummary.incomeMinor)
            assertEquals(156_050L, allSummary.grossExpenseMinor)
            assertEquals(20_000L, allSummary.refundMinor)
            assertEquals(136_050L, allSummary.netExpenseMinor)
            assertEquals(363_950L, allSummary.balanceDeltaMinor)
            assertEquals(105_050L, allSummary.categoryNetExpenses["cat_groceries"])
            assertEquals(1_000L, allSummary.categoryNetExpenses["cat_fee"])
            assertEquals(30_000L, allSummary.categoryNetExpenses["cat_transport"])

            val mbankSummary = LedgerCalculator.periodSummary(
                accountsById = accountsById,
                operationsById = opsById,
                postings = postings,
                fromDate = LocalDate.of(2026, 4, 1),
                toDate = LocalDate.of(2026, 4, 30),
                accountIdsFilter = setOf("acc_mbank"),
            )
            assertEquals(163_950L, mbankSummary.balanceDeltaMinor)
        } finally {
            db.close()
        }
    }

    @Test
    fun t04TwoIdenticalPurchasesLinkOneAddSecondPreserveNoteAndAutoDeduplicateOnRawRepeat() = runTest {
        val db = newDb()
        try {
            val repo = LedgerRepository(db)
            val d1 = LocalDate.of(2026, 4, 1)
            val d2 = LocalDate.of(2026, 4, 2)
            repo.createAccount("c1", Account("acc_mbank", "MBANK", AccountKind.MBANK, openingMinor = 100_000L, openingOn = d1))
            repo.createCategory("c2", Category("cat_coffee", "Кофе", CategoryKind.EXPENSE))

            repo.recordExpense(
                commandId = "c3",
                operationId = "op_manual_150",
                postingId = "post_manual_150",
                accountId = "acc_mbank",
                amountMinor = 15_000L,
                occurredOn = d2,
                categoryId = "cat_coffee",
                note = "Утренний латте",
                postedOn = d2,
            )

            val m1 = repo.getDatasetMeta()
            val import1 = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_imp_1",
                    batchId = "batch_1",
                    reconciliationId = "rec_1",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d2,
                    fileFingerprint = "sha256:t04",
                    parserVersion = 1,
                    statementOpeningMinor = 100_000L,
                    statementClosingMinor = 70_000L,
                    expectedGeneration = m1.generation,
                    expectedRevision = m1.revision,
                    rows = listOf(
                        ImportRowSpec(
                            rowId = "b1_r1",
                            sheetName = "Выписка",
                            rowNumber = 3,
                            occurredOn = d2,
                            postedOn = d2,
                            bankId = "000101",
                            signedMinor = -15_000L,
                            description = "Кофейня",
                            decision = ImportRowDecision.LINKED,
                            existingAllocations = listOf("post_manual_150" to -15_000L),
                        ),
                        ImportRowSpec(
                            rowId = "b1_r2",
                            sheetName = "Выписка",
                            rowNumber = 4,
                            occurredOn = d2,
                            postedOn = d2,
                            bankId = "000102",
                            signedMinor = -15_000L,
                            description = "Кофейня #2",
                            decision = ImportRowDecision.NEW,
                            newOperationId = "op_imp_150",
                            newPostingId = "post_imp_150",
                            newCategoryId = "cat_coffee",
                        ),
                    ),
                ),
            )
            assertEquals(1, import1.createdOperationsCount)
            assertEquals(ReconciliationStatus.RECONCILED, import1.reconciliation.status)

            val manualOp = db.operationDao().getById("op_manual_150")!!
            assertEquals("Утренний латте", manualOp.note)
            assertEquals("cat_coffee", manualOp.categoryId)

            val accountsById = db.accountDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val opsById = db.operationDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val postings = db.postingDao().getAll().map { it.toDomain() }
            assertEquals(30_000L, LedgerCalculator.periodSummary(accountsById, opsById, postings, d1, d2).netExpenseMinor)

            // P0-03 REAL repeat test: NEW commandId, NEW batchId, raw decision=NEW (NOT pre-tagged DUPLICATE!).
            // Transactional bankId deduplication MUST yield 0 new operations and keep total expense = 300,00!
            val m2 = repo.getDatasetMeta()
            val rawRepeat = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_imp_2_raw",
                    batchId = "batch_2",
                    reconciliationId = "rec_2",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d2,
                    fileFingerprint = "sha256:t04",
                    parserVersion = 1,
                    statementOpeningMinor = 100_000L,
                    statementClosingMinor = 70_000L,
                    expectedGeneration = m2.generation,
                    expectedRevision = m2.revision,
                    rows = listOf(
                        ImportRowSpec("b2_r1", "Выписка", 0, 3, d2, d2, "000101", signedMinor = -15_000L, description = "Кофейня", decision = ImportRowDecision.NEW),
                        ImportRowSpec("b2_r2", "Выписка", 0, 4, d2, d2, "000102", signedMinor = -15_000L, description = "Кофейня #2", decision = ImportRowDecision.NEW),
                    ),
                ),
            )
            assertEquals(0, rawRepeat.createdOperationsCount)
            assertEquals(ReconciliationStatus.RECONCILED, rawRepeat.reconciliation.status)
            assertEquals(2, db.operationDao().getAll().size)

            // Conflicting amount for same bankId "000101" must fail with exception!
            val m3 = repo.getDatasetMeta()
            try {
                repo.commitStatementImport(
                    StatementImportCommand(
                        commandId = "cmd_imp_conflict_id",
                        batchId = "batch_conflict",
                        reconciliationId = "rec_conflict",
                        accountId = "acc_mbank",
                        periodStart = d1,
                        periodEnd = d2,
                        fileFingerprint = "sha256:t04_bad",
                        parserVersion = 1,
                        statementOpeningMinor = 100_000L,
                        statementClosingMinor = 69_000L,
                        expectedGeneration = m3.generation,
                        expectedRevision = m3.revision,
                        rows = listOf(
                            ImportRowSpec("b3_r1", "Выписка", 0, 3, d2, d2, "000101", signedMinor = -16_000L, description = "Кофейня", decision = ImportRowDecision.NEW),
                        ),
                    ),
                )
                fail("Expected LedgerValidationException on conflicting bankId")
            } catch (_: LedgerValidationException) {
                // expected
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun t05AtmDebit2010SplitsAcrossTransfer2000AndFee10AndProtectsAllocationOnCancel() = runTest {
        val db = newDb()
        try {
            val repo = LedgerRepository(db)
            val d1 = LocalDate.of(2026, 4, 1)
            val d5 = LocalDate.of(2026, 4, 5)
            repo.createAccount("c1", Account("acc_mbank", "MBANK", AccountKind.MBANK, openingMinor = 500_000L, openingOn = d1))
            repo.createAccount("c2", Account("acc_cash", "Наличные", AccountKind.CASH, openingMinor = 50_000L, openingOn = d1))
            repo.createCategory("c3", Category("cat_fee", "Комиссия", CategoryKind.EXPENSE))

            repo.recordTransfer(
                commandId = "c4",
                transferOperationId = "op_atm",
                fromPostingId = "post_atm_bank",
                toPostingId = "post_atm_cash",
                fromAccountId = "acc_mbank",
                toAccountId = "acc_cash",
                amountMinor = 200_000L,
                occurredOn = d5,
                feeAmountMinor = 1_000L,
                feeOperationId = "op_atm_fee",
                feePostingId = "post_atm_fee",
                feeCategoryId = "cat_fee",
            )

            val m = repo.getDatasetMeta()
            val outcome = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "c5",
                    batchId = "batch_t05",
                    reconciliationId = "rec_t05",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d5,
                    fileFingerprint = "sha256:t05",
                    parserVersion = 1,
                    statementOpeningMinor = 500_000L,
                    statementClosingMinor = 299_000L,
                    expectedGeneration = m.generation,
                    expectedRevision = m.revision,
                    rows = listOf(
                        ImportRowSpec(
                            rowId = "t05_r1",
                            sheetName = "Выписка",
                            rowNumber = 3,
                            occurredOn = d5,
                            postedOn = d5,
                            bankId = "ATM001",
                            signedMinor = -201_000L,
                            description = "Снятие наличных ATM + комиссия",
                            decision = ImportRowDecision.LINKED,
                            existingAllocations = listOf(
                                "post_atm_bank" to -200_000L,
                                "post_atm_fee" to -1_000L,
                            ),
                        ),
                    ),
                ),
            )
            assertEquals(ReconciliationStatus.RECONCILED, outcome.reconciliation.status)

            val accountsById = db.accountDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val opsById = db.operationDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val postings = db.postingDao().getAll().map { it.toDomain() }

            assertEquals(250_000L, LedgerCalculator.accountBalanceThrough(accountsById.getValue("acc_cash"), opsById, postings, d5))
            val summary = LedgerCalculator.periodSummary(accountsById, opsById, postings, d1, d5)
            assertEquals(1_000L, summary.netExpenseMinor)
            assertEquals(0L, summary.incomeMinor)

            // P1-04: Cancelling confirmed allocated fee op_atm_fee must be blocked!
            try {
                repo.cancelOperation("c6_cancel_fee", "op_atm_fee", expectedVersion = 1L, expectedGeneration = m.generation)
                fail("Expected LedgerValidationException protecting Allocation on cancel")
            } catch (_: LedgerValidationException) {
                // expected
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun t07DiscrepancyOffsettingPostingsMissingOpeningSkippedRowsInvalidPeriodAndDependentStale() = runTest {
        val db = newDb()
        try {
            val repo = LedgerRepository(db)
            val d1 = LocalDate.of(2026, 4, 1)
            val d7 = LocalDate.of(2026, 4, 7)
            repo.createAccount("c1", Account("acc_mbank", "MBANK", AccountKind.MBANK, openingMinor = 1_000_000L, openingOn = d1))
            repo.recordIncome("c2", "op_inc", postingId = "p_inc", accountId = "acc_mbank", amountMinor = 193_950L, occurredOn = LocalDate.of(2026, 4, 2))

            // Case 1: Bank closing 11 939,49 instead of 11 939,50 -> discrepancy +1 (+0,01), NOT reconciled.
            val m1 = repo.getDatasetMeta()
            val case1 = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_t07_1",
                    batchId = "batch_t07_1",
                    reconciliationId = "rec_t07_1",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d7,
                    fileFingerprint = "sha256:t07_1",
                    parserVersion = 1,
                    statementOpeningMinor = 1_000_000L,
                    statementClosingMinor = 1_193_949L,
                    expectedGeneration = m1.generation,
                    expectedRevision = m1.revision,
                    rows = listOf(
                        ImportRowSpec("r_t07_1", "S", 0, 3, LocalDate.of(2026, 4, 2), LocalDate.of(2026, 4, 2), "ID1", signedMinor = 193_950L, description = "Inc", decision = ImportRowDecision.LINKED, existingAllocations = listOf("p_inc" to 193_950L)),
                    ),
                ),
            )
            assertEquals(1L, case1.reconciliation.discrepancyMinor)
            assertNotEquals(ReconciliationStatus.RECONCILED, case1.reconciliation.status)

            // P0-01: Missing statementOpeningMinor -> MUST NOT be RECONCILED!
            val mNoOpen = repo.getDatasetMeta()
            val caseNoOpen = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_t07_no_open",
                    batchId = "batch_t07_no_open",
                    reconciliationId = "rec_t07_no_open",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d7,
                    fileFingerprint = "sha256:t07_no_open",
                    parserVersion = 1,
                    statementOpeningMinor = null,
                    statementClosingMinor = 1_193_950L,
                    expectedGeneration = mNoOpen.generation,
                    expectedRevision = mNoOpen.revision,
                    rows = listOf(
                        ImportRowSpec("r_no_open", "S", 0, 3, LocalDate.of(2026, 4, 2), LocalDate.of(2026, 4, 2), "ID1", signedMinor = 193_950L, description = "Inc", decision = ImportRowDecision.DUPLICATE, existingAllocations = listOf("p_inc" to 193_950L)),
                    ),
                ),
            )
            assertEquals(ReconciliationStatus.INVALID_OPENING, caseNoOpen.reconciliation.status)

            // P0-01: Skipped USD row is rejected completely with 0 DB changes!
            val mUsd = repo.getDatasetMeta()
            try {
                repo.commitStatementImport(
                    StatementImportCommand(
                        commandId = "cmd_t07_usd_skip",
                        batchId = "batch_t07_usd_skip",
                        reconciliationId = "rec_t07_usd_skip",
                        accountId = "acc_mbank",
                        periodStart = d1,
                        periodEnd = d7,
                        fileFingerprint = "sha256:usd",
                        parserVersion = 1,
                        statementOpeningMinor = 1_000_000L,
                        statementClosingMinor = 1_193_950L,
                        expectedGeneration = mUsd.generation,
                        expectedRevision = mUsd.revision,
                        rows = listOf(
                            ImportRowSpec("r_usd", "S", 0, 3, LocalDate.of(2026, 4, 2), LocalDate.of(2026, 4, 2), "USD1", currency = "USD", signedMinor = -1_000L, description = "USD", decision = ImportRowDecision.SKIPPED),
                        ),
                    ),
                )
                fail("Expected LedgerValidationException on skipped USD row")
            } catch (_: LedgerValidationException) {
                // expected
            }
            assertEquals(mUsd.revision, repo.getDatasetMeta().revision)

            // P0-01: Skipped +100 and -100 rows cannot produce RECONCILED!
            val mSkipOff = repo.getDatasetMeta()
            val caseSkipOff = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_t07_skip_off",
                    batchId = "batch_t07_skip_off",
                    reconciliationId = "rec_t07_skip_off",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d7,
                    fileFingerprint = "sha256:skip_off",
                    parserVersion = 1,
                    statementOpeningMinor = 1_000_000L,
                    statementClosingMinor = 1_193_950L,
                    expectedGeneration = mSkipOff.generation,
                    expectedRevision = mSkipOff.revision,
                    rows = listOf(
                        ImportRowSpec("r_so_1", "S", 0, 3, LocalDate.of(2026, 4, 2), LocalDate.of(2026, 4, 2), "ID1", signedMinor = 193_950L, description = "Inc", decision = ImportRowDecision.DUPLICATE, existingAllocations = listOf("p_inc" to 193_950L)),
                        ImportRowSpec("r_so_2", "S", 0, 4, LocalDate.of(2026, 4, 3), LocalDate.of(2026, 4, 3), "SK1", signedMinor = 10_000L, description = "+100", decision = ImportRowDecision.SKIPPED),
                        ImportRowSpec("r_so_3", "S", 0, 5, LocalDate.of(2026, 4, 4), LocalDate.of(2026, 4, 4), "SK2", signedMinor = -10_000L, description = "-100", decision = ImportRowDecision.SKIPPED),
                    ),
                ),
            )
            assertEquals(ReconciliationStatus.UNMATCHED_POSTINGS, caseSkipOff.reconciliation.status)

            // P0-01: periodStart > periodEnd rejected!
            val mBadPeriod = repo.getDatasetMeta()
            try {
                repo.commitStatementImport(
                    StatementImportCommand(
                        commandId = "cmd_bad_period",
                        batchId = "batch_bad_period",
                        reconciliationId = "rec_bad_period",
                        accountId = "acc_mbank",
                        periodStart = d7,
                        periodEnd = d1,
                        fileFingerprint = "sha256:bp",
                        parserVersion = 1,
                        statementOpeningMinor = 1_000_000L,
                        statementClosingMinor = 1_193_950L,
                        expectedGeneration = mBadPeriod.generation,
                        expectedRevision = mBadPeriod.revision,
                        rows = emptyList(),
                    ),
                )
                fail("Expected LedgerValidationException on periodStart > periodEnd")
            } catch (_: LedgerValidationException) {
                // expected
            }

            // Case 2: Extra +100 and -100 posted movements in DB not in statement -> closing matches, STILL NOT reconciled!
            repo.recordIncome("c3", "op_extra_plus", postingId = "p_plus", accountId = "acc_mbank", amountMinor = 10_000L, occurredOn = LocalDate.of(2026, 4, 3))
            repo.recordExpense("c4", "op_extra_minus", postingId = "p_minus", accountId = "acc_mbank", amountMinor = 10_000L, occurredOn = LocalDate.of(2026, 4, 4))

            val m2 = repo.getDatasetMeta()
            val case2 = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_t07_2",
                    batchId = "batch_t07_2",
                    reconciliationId = "rec_t07_2",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d7,
                    fileFingerprint = "sha256:t07_2",
                    parserVersion = 1,
                    statementOpeningMinor = 1_000_000L,
                    statementClosingMinor = 1_193_950L,
                    expectedGeneration = m2.generation,
                    expectedRevision = m2.revision,
                    rows = listOf(
                        ImportRowSpec("r_t07_2", "S", 0, 3, LocalDate.of(2026, 4, 2), LocalDate.of(2026, 4, 2), "ID1", signedMinor = 193_950L, description = "Inc", decision = ImportRowDecision.DUPLICATE, existingAllocations = listOf("p_inc" to 193_950L)),
                    ),
                ),
            )
            assertEquals(0L, case2.reconciliation.discrepancyMinor)
            assertEquals(ReconciliationStatus.UNMATCHED_POSTINGS, case2.reconciliation.status)
            assertEquals(setOf("p_plus", "p_minus"), case2.reconciliation.unmatchedPostedPostingIds.toSet())

            // Case 3: Unknown date semantics excludes RECONCILED.
            val m3 = repo.getDatasetMeta()
            val case3 = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_t07_3",
                    batchId = "batch_t07_3",
                    reconciliationId = "rec_t07_3",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d7,
                    fileFingerprint = "sha256:t07_3",
                    parserVersion = 1,
                    statementOpeningMinor = 1_000_000L,
                    statementClosingMinor = 1_193_950L,
                    dateSemantics = DateSemantics.UNKNOWN,
                    expectedGeneration = m3.generation,
                    expectedRevision = m3.revision,
                    rows = listOf(
                        ImportRowSpec("r3_1", "S", 0, 3, LocalDate.of(2026, 4, 2), LocalDate.of(2026, 4, 2), "ID1", signedMinor = 193_950L, description = "Inc", decision = ImportRowDecision.DUPLICATE, existingAllocations = listOf("p_inc" to 193_950L)),
                        ImportRowSpec("r3_2", "S", 0, 4, LocalDate.of(2026, 4, 3), LocalDate.of(2026, 4, 3), "ID2", signedMinor = 10_000L, description = "Plus", decision = ImportRowDecision.LINKED, existingAllocations = listOf("p_plus" to 10_000L)),
                        ImportRowSpec("r3_3", "S", 0, 5, LocalDate.of(2026, 4, 4), LocalDate.of(2026, 4, 4), "ID3", signedMinor = -10_000L, description = "Minus", decision = ImportRowDecision.LINKED, existingAllocations = listOf("p_minus" to -10_000L)),
                    ),
                ),
            )
            assertEquals(ReconciliationStatus.UNKNOWN_DATE_SEMANTICS, case3.reconciliation.status)

            // P0-04: Reconcile April (d1..d7) and May (may1..may10), then import new April expense -> BOTH become STALE!
            val mApr = repo.getDatasetMeta()
            val recApr = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_rec_apr",
                    batchId = "batch_rec_apr",
                    reconciliationId = "rec_apr",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d7,
                    fileFingerprint = "sha256:apr",
                    parserVersion = 1,
                    statementOpeningMinor = 1_000_000L,
                    statementClosingMinor = 1_193_950L,
                    expectedGeneration = mApr.generation,
                    expectedRevision = mApr.revision,
                    rows = listOf(
                        ImportRowSpec("ra_1", "S", 0, 3, LocalDate.of(2026, 4, 2), LocalDate.of(2026, 4, 2), "ID1", signedMinor = 193_950L, description = "Inc", decision = ImportRowDecision.DUPLICATE, existingAllocations = listOf("p_inc" to 193_950L)),
                        ImportRowSpec("ra_2", "S", 0, 4, LocalDate.of(2026, 4, 3), LocalDate.of(2026, 4, 3), "ID2", signedMinor = 10_000L, description = "Plus", decision = ImportRowDecision.DUPLICATE, existingAllocations = listOf("p_plus" to 10_000L)),
                        ImportRowSpec("ra_3", "S", 0, 5, LocalDate.of(2026, 4, 4), LocalDate.of(2026, 4, 4), "ID3", signedMinor = -10_000L, description = "Minus", decision = ImportRowDecision.DUPLICATE, existingAllocations = listOf("p_minus" to -10_000L)),
                    ),
                ),
            )
            assertEquals(ReconciliationStatus.RECONCILED, recApr.reconciliation.status)

            val mMay = repo.getDatasetMeta()
            val recMay = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_rec_may",
                    batchId = "batch_rec_may",
                    reconciliationId = "rec_may",
                    accountId = "acc_mbank",
                    periodStart = LocalDate.of(2026, 5, 1),
                    periodEnd = LocalDate.of(2026, 5, 10),
                    fileFingerprint = "sha256:may",
                    parserVersion = 1,
                    statementOpeningMinor = 1_193_950L,
                    statementClosingMinor = 1_193_950L,
                    expectedGeneration = mMay.generation,
                    expectedRevision = mMay.revision,
                    rows = emptyList(),
                ),
            )
            assertEquals(ReconciliationStatus.RECONCILED, recMay.reconciliation.status)

            // Now import an extra April 6 movement -> both rec_apr and rec_may MUST turn STALE!
            val mExtra = repo.getDatasetMeta()
            repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_imp_apr6",
                    batchId = "batch_apr6",
                    reconciliationId = "rec_apr6",
                    accountId = "acc_mbank",
                    periodStart = LocalDate.of(2026, 4, 6),
                    periodEnd = LocalDate.of(2026, 4, 6),
                    fileFingerprint = "sha256:apr6",
                    parserVersion = 1,
                    statementOpeningMinor = 1_193_950L,
                    statementClosingMinor = 1_192_250L,
                    expectedGeneration = mExtra.generation,
                    expectedRevision = mExtra.revision,
                    rows = listOf(
                        ImportRowSpec("ra6_1", "S", 0, 3, LocalDate.of(2026, 4, 6), LocalDate.of(2026, 4, 6), "ID_APR6", signedMinor = -1_700L, description = "Тулпар", decision = ImportRowDecision.NEW),
                    ),
                ),
            )
            val recsById = db.reconciliationDao().getByAccount("acc_mbank").associateBy { it.id }
            assertEquals(ReconciliationStatus.STALE.name, recsById.getValue("rec_apr").status)
            assertEquals(ReconciliationStatus.STALE.name, recsById.getValue("rec_may").status)
            assertEquals(ReconciliationStatus.RECONCILED.name, recsById.getValue("rec_apr6").status)

            // P1-02: Replaying cmd_rec_apr returns the IMMUTABLE original RECONCILED outcome from Receipt!
            val replayedApr = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_rec_apr",
                    batchId = "batch_rec_apr",
                    reconciliationId = "rec_apr",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d7,
                    fileFingerprint = "sha256:apr",
                    parserVersion = 1,
                    statementOpeningMinor = 1_000_000L,
                    statementClosingMinor = 1_193_950L,
                    expectedGeneration = mApr.generation,
                    expectedRevision = mApr.revision,
                    rows = listOf(
                        ImportRowSpec("ra_1", "S", 0, 3, LocalDate.of(2026, 4, 2), LocalDate.of(2026, 4, 2), "ID1", signedMinor = 193_950L, description = "Inc", decision = ImportRowDecision.DUPLICATE, existingAllocations = listOf("p_inc" to 193_950L)),
                        ImportRowSpec("ra_2", "S", 0, 4, LocalDate.of(2026, 4, 3), LocalDate.of(2026, 4, 3), "ID2", signedMinor = 10_000L, description = "Plus", decision = ImportRowDecision.DUPLICATE, existingAllocations = listOf("p_plus" to 10_000L)),
                        ImportRowSpec("ra_3", "S", 0, 5, LocalDate.of(2026, 4, 4), LocalDate.of(2026, 4, 4), "ID3", signedMinor = -10_000L, description = "Minus", decision = ImportRowDecision.DUPLICATE, existingAllocations = listOf("p_minus" to -10_000L)),
                    ),
                ),
            )
            assertTrue(replayedApr.commandOutcome.replayed)
            assertEquals(ReconciliationStatus.RECONCILED, replayedApr.reconciliation.status)

            // Stale preview revision rejected!
            val staleMeta = repo.getDatasetMeta()
            try {
                repo.commitStatementImport(
                    StatementImportCommand(
                        commandId = "cmd_stale_preview",
                        batchId = "batch_stale",
                        reconciliationId = "rec_stale",
                        accountId = "acc_mbank",
                        periodStart = d1,
                        periodEnd = d7,
                        fileFingerprint = "sha256:stale",
                        parserVersion = 1,
                        statementOpeningMinor = 1_000_000L,
                        statementClosingMinor = 1_193_950L,
                        expectedGeneration = staleMeta.generation,
                        expectedRevision = staleMeta.revision - 1L,
                        rows = emptyList(),
                    ),
                )
                fail("Expected StaleRevisionException")
            } catch (_: StaleRevisionException) {
                // expected
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun t08PendingTripJan31ConfirmedFeb1AndBackwardsOpeningShiftPreservesLaterPurchases() = runTest {
        val db = newDb()
        try {
            val repo = LedgerRepository(db)
            val jan1 = LocalDate.of(2026, 1, 1)
            val jan15 = LocalDate.of(2026, 1, 15)
            val jan31 = LocalDate.of(2026, 1, 31)
            val feb1 = LocalDate.of(2026, 2, 1)
            val feb5 = LocalDate.of(2026, 2, 5)

            repo.createAccount("c1", Account("acc_mbank", "MBANK", AccountKind.MBANK, openingMinor = 100_000L, openingOn = jan15))
            repo.createCategory("c2", Category("cat_transport", "Транспорт", CategoryKind.EXPENSE))

            // P1-06 / T08: Pending trip on Jan 31 with preliminary postedOn=Jan 31, later confirmed by statement as postedOn=Feb 1!
            repo.recordExpense(
                commandId = "c3",
                operationId = "op_trip_jan31",
                postingId = "post_trip_jan31",
                accountId = "acc_mbank",
                amountMinor = 1_700L,
                occurredOn = jan31,
                categoryId = "cat_transport",
                note = "Тулпар поездка",
                postedOn = jan31,
                status = PostingStatus.PENDING,
            )
            // Link & confirm with February statement where bank postedOn = Feb 1!
            val mFeb = repo.getDatasetMeta()
            val febImp = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "c3_confirm_feb",
                    batchId = "batch_feb1",
                    reconciliationId = "rec_feb1",
                    accountId = "acc_mbank",
                    periodStart = feb1,
                    periodEnd = feb1,
                    fileFingerprint = "sha256:feb1",
                    parserVersion = 1,
                    statementOpeningMinor = 100_000L,
                    statementClosingMinor = 98_300L,
                    expectedGeneration = mFeb.generation,
                    expectedRevision = mFeb.revision,
                    rows = listOf(
                        ImportRowSpec(
                            rowId = "rfeb_1",
                            sheetName = "S",
                            rowNumber = 3,
                            occurredOn = jan31,
                            postedOn = feb1,
                            bankId = "TRIP01",
                            signedMinor = -1_700L,
                            description = "Тулпар",
                            decision = ImportRowDecision.LINKED,
                            existingAllocations = listOf("post_trip_jan31" to -1_700L),
                        ),
                    ),
                ),
            )
            assertEquals(ReconciliationStatus.RECONCILED, febImp.reconciliation.status)

            // Later February purchase that MUST be preserved after older history import.
            repo.recordExpense(
                commandId = "c4",
                operationId = "op_feb_purchase",
                accountId = "acc_mbank",
                amountMinor = 25_000L,
                occurredOn = feb5,
                categoryId = "cat_transport",
                note = "Поздняя покупка",
                postedOn = feb5,
            )

            val accountsById = db.accountDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val opsById = db.operationDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val postings = db.postingDao().getAll().map { it.toDomain() }
            val mbank = accountsById.getValue("acc_mbank")

            // January analytics (occurredOn): expense = 17,00 (1700)
            assertEquals(1_700L, LedgerCalculator.periodSummary(accountsById, opsById, postings, jan1, jan31).netExpenseMinor)
            // February bank posted movement (postedOn): -17,00 (-1700) on Feb 1!
            assertEquals(-1_700L, LedgerCalculator.postedMovementInPeriod(mbank, opsById, postings, feb1, feb1))
            assertEquals(2, db.operationDao().getAll().size)

            // Shift opening backwards from Jan 15 (100_000) to Jan 1 (120_000) with older Jan 5 expense (-20_000).
            val mShift = repo.getDatasetMeta()
            repo.shiftOpeningBackwardsWithHistoricalMovements(
                commandId = "c5",
                accountId = "acc_mbank",
                newOpeningOn = jan1,
                newOpeningMinor = 120_000L,
                expectedGeneration = mShift.generation,
                expectedRevision = mShift.revision,
                historicalOperations = listOf(
                    LedgerRepository.HistoricalOperationSpec(
                        operationId = "op_old_jan5",
                        kind = OperationKind.EXPENSE,
                        occurredOn = LocalDate.of(2026, 1, 5),
                        postedOn = LocalDate.of(2026, 1, 5),
                        signedMinor = -20_000L,
                        categoryId = "cat_transport",
                        note = "Старая история",
                    ),
                ),
            )

            val updatedAcc = db.accountDao().getById("acc_mbank")!!.toDomain()
            val updatedOps = db.operationDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val updatedPostings = db.postingDao().getAll().map { it.toDomain() }
            assertTrue(updatedOps.containsKey("op_feb_purchase"))
            assertEquals(73_300L, LedgerCalculator.accountBalanceThrough(updatedAcc, updatedOps, updatedPostings, feb5))
            // Dependent reconciliation rec_feb1 must now be STALE!
            assertEquals(
                ReconciliationStatus.STALE.name,
                db.reconciliationDao().getByAccount("acc_mbank").first { it.id == "rec_feb1" }.status,
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun t09TulparEmptyAccountCrossMonthNegativeRefundAndUnclassifiedCreditRejected() = runTest {
        val db = newDb()
        try {
            val repo = LedgerRepository(db)
            val apr1 = LocalDate.of(2026, 4, 1)
            val apr10 = LocalDate.of(2026, 4, 10)
            val may1 = LocalDate.of(2026, 5, 1)
            val may15 = LocalDate.of(2026, 5, 15)
            val may31 = LocalDate.of(2026, 5, 31)

            repo.createAccount("c1", Account("acc_mbank", "MBANK", AccountKind.MBANK, openingMinor = 100_000L, openingOn = apr1))
            repo.createAccount("c2", Account("acc_tulpar", "Тулпар", AccountKind.TRANSIT, openingMinor = 0L, openingOn = apr1))
            repo.createCategory("c3", Category("cat_transport", "Транспорт", CategoryKind.EXPENSE))
            repo.createCategory("c4", Category("cat_groceries", "Продукты", CategoryKind.EXPENSE))

            repo.recordTransfer("c5", "op_topup_tulpar", fromAccountId = "acc_mbank", toAccountId = "acc_tulpar", amountMinor = 10_000L, occurredOn = apr10)
            repo.recordExpense("c6", "op_ride_1", accountId = "acc_tulpar", amountMinor = 1_700L, occurredOn = apr10, categoryId = "cat_transport")
            repo.recordExpense("c7", "op_ride_2", accountId = "acc_tulpar", amountMinor = 1_700L, occurredOn = apr10, categoryId = "cat_transport")

            repo.recordExpense("c8", "op_apr_buy", accountId = "acc_mbank", amountMinor = 50_000L, occurredOn = apr10, categoryId = "cat_groceries")
            repo.recordRefund("c9", "op_may_refund", originalPurchaseId = "op_apr_buy", amountMinor = 20_000L, occurredOn = may15)

            // P0-02: Unclassified positive credit or bare REFUND/TRANSFER in import MUST be rejected!
            val m = repo.getDatasetMeta()
            for (badKind in listOf(null, OperationKind.REFUND, OperationKind.TRANSFER, OperationKind.FEE)) {
                try {
                    repo.commitStatementImport(
                        StatementImportCommand(
                            commandId = "cmd_bad_kind_${badKind?.name ?: "null"}",
                            batchId = "batch_bad_${badKind?.name ?: "null"}",
                            reconciliationId = "rec_bad_${badKind?.name ?: "null"}",
                            accountId = "acc_mbank",
                            periodStart = may1,
                            periodEnd = may31,
                            fileFingerprint = "sha256:bad",
                            parserVersion = 1,
                            statementOpeningMinor = 40_000L,
                            statementClosingMinor = 50_000L,
                            expectedGeneration = m.generation,
                            expectedRevision = m.revision,
                            rows = listOf(
                                ImportRowSpec(
                                    rowId = "r_bad",
                                    sheetName = "S",
                                    rowNumber = 3,
                                    occurredOn = may15,
                                    postedOn = may15,
                                    bankId = "BAD1",
                                    signedMinor = 10_000L,
                                    description = "Неясное зачисление",
                                    decision = ImportRowDecision.NEW,
                                    newOperationKind = badKind,
                                ),
                            ),
                        ),
                    )
                    fail("Expected LedgerValidationException for kind=$badKind")
                } catch (_: LedgerValidationException) {
                    // expected
                }
            }
            assertEquals(m.revision, repo.getDatasetMeta().revision)

            val accountsById = db.accountDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val opsById = db.operationDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val postings = db.postingDao().getAll().map { it.toDomain() }

            val tulpar = accountsById.getValue("acc_tulpar")
            assertEquals(6_600L, LedgerCalculator.accountBalanceThrough(tulpar, opsById, postings, apr10))
            val tulparSummary = LedgerCalculator.periodSummary(accountsById, opsById, postings, apr1, apr10, setOf("acc_tulpar"))
            assertEquals(3_400L, tulparSummary.netExpenseMinor)
            assertEquals(0L, tulparSummary.incomeMinor)

            val maySummary = LedgerCalculator.periodSummary(accountsById, opsById, postings, may1, may31)
            assertEquals(0L, maySummary.incomeMinor)
            assertEquals(0L, maySummary.grossExpenseMinor)
            assertEquals(20_000L, maySummary.refundMinor)
            assertEquals(-20_000L, maySummary.netExpenseMinor)
            assertEquals(-20_000L, maySummary.categoryNetExpenses["cat_groceries"])
        } finally {
            db.close()
        }
    }
}
