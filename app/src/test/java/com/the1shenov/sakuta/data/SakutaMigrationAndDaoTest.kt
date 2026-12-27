package com.the1shenov.sakuta.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.CheckedMoneyMath
import com.the1shenov.sakuta.domain.CommandConflictException
import com.the1shenov.sakuta.domain.GenerationMismatchException
import com.the1shenov.sakuta.domain.ImportRowDecision
import com.the1shenov.sakuta.domain.LedgerCalculator
import com.the1shenov.sakuta.domain.LedgerValidationException
import com.the1shenov.sakuta.domain.MoneyOverflowException
import com.the1shenov.sakuta.domain.PostingRole
import com.the1shenov.sakuta.domain.PostingStatus
import com.the1shenov.sakuta.domain.VersionConflictException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SakutaMigrationAndDaoTest {

    @Test
    fun migration1To2PreservesV1ProbeDataAndPassesIntegrityAndForeignKeyChecks() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "sakuta-mig-1-2.db"
        context.deleteDatabase(dbName)

        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        val rawV1 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawV1.execSQL(
                "CREATE TABLE IF NOT EXISTS `s0_probe_entries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `amount_minor` INTEGER NOT NULL, `created_at_epoch_ms` INTEGER NOT NULL)",
            )
            rawV1.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            rawV1.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, '72270e0462a521a322eb9aa6c32a5f06')",
            )
            rawV1.execSQL("INSERT INTO s0_probe_entries (amount_minor, created_at_epoch_ms) VALUES (1700, 1700000000000)")
            rawV1.version = 1
        } finally {
            rawV1.close()
        }

        val db = Room.databaseBuilder(context, SakutaDatabase::class.java, dbName)
            .addMigrations(SakutaDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        try {
            val probeRows = db.probeEntryDao().getAll()
            assertEquals(1, probeRows.size)
            assertEquals(1700L, probeRows.single().amountMinor)

            val sqldb = db.openHelper.readableDatabase
            sqldb.query("PRAGMA integrity_check").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("ok", c.getString(0))
            }
            sqldb.query("PRAGMA foreign_key_check").use { c ->
                assertFalse("Expected zero FK violations after MIGRATION_1_2", c.moveToFirst())
            }
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun enforcesForeignKeysReceiptsConcurrencyArchiveRefundGuardsAndOrderIndependentMath() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SakutaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LedgerRepository(db, clockEpochMs = { 10_000L })

            // 1. Foreign key enforcement directly on DAO.
            try {
                db.postingDao().insert(
                    PostingEntity(
                        id = "bad_p",
                        operationId = "nonexistent_op",
                        accountId = "nonexistent_acc",
                        signedMinor = -100L,
                        role = PostingRole.MAIN.name,
                        postedOn = "2026-04-01",
                        status = PostingStatus.POSTED.name,
                    ),
                )
                fail("Expected SQLiteConstraintException for missing FK")
            } catch (_: SQLiteConstraintException) {
                // expected
            }

            // 2. Create accounts + categories.
            repo.createAccount(
                commandId = "cmd_acc_1",
                account = Account(
                    id = "acc_mbank",
                    name = "MBANK",
                    kind = AccountKind.MBANK,
                    openingMinor = 100_000L,
                    openingOn = LocalDate.of(2026, 4, 1),
                ),
            )
            repo.createAccount(
                commandId = "cmd_acc_2",
                account = Account(
                    id = "acc_cash",
                    name = "Наличные",
                    kind = AccountKind.CASH,
                    openingMinor = 50_000L,
                    openingOn = LocalDate.of(2026, 4, 1),
                ),
            )
            repo.createAccount(
                commandId = "cmd_acc_unused",
                account = Account(
                    id = "acc_unused",
                    name = "Лишний",
                    kind = AccountKind.OTHER,
                    openingMinor = 0L,
                    openingOn = LocalDate.of(2026, 4, 1),
                ),
            )
            repo.createCategory("cmd_cat_food", Category("cat_food", "Продукты", CategoryKind.EXPENSE))
            repo.createCategory("cmd_cat_unused", Category("cat_unused", "Пустая", CategoryKind.EXPENSE))

            val gen = repo.getDatasetMeta().generation

            // 3. Idempotent Receipt replay + payloadHash completeness (transfer date mismatch -> conflict!).
            val first = repo.recordExpense(
                commandId = "cmd_exp_1",
                operationId = "op_1",
                accountId = "acc_mbank",
                amountMinor = 10_000L,
                occurredOn = LocalDate.of(2026, 4, 2),
                categoryId = "cat_food",
                note = "Магазин",
            )
            assertFalse(first.replayed)
            val replay = repo.recordExpense(
                commandId = "cmd_exp_1",
                operationId = "op_1",
                accountId = "acc_mbank",
                amountMinor = 10_000L,
                occurredOn = LocalDate.of(2026, 4, 2),
                categoryId = "cat_food",
                note = "Магазин",
            )
            assertTrue(replay.replayed)
            assertEquals(first.resultingRevision, replay.resultingRevision)
            assertEquals(1, db.operationDao().getAll().size)

            repo.recordTransfer(
                commandId = "cmd_tr_hash",
                transferOperationId = "op_tr_hash",
                fromAccountId = "acc_mbank",
                toAccountId = "acc_cash",
                amountMinor = 1_000L,
                occurredOn = LocalDate.of(2026, 4, 2),
                fromPostedOn = LocalDate.of(2026, 4, 2),
            )
            try {
                // Same commandId with DIFFERENT fromPostedOn must raise CommandConflictException (P1-01)!
                repo.recordTransfer(
                    commandId = "cmd_tr_hash",
                    transferOperationId = "op_tr_hash",
                    fromAccountId = "acc_mbank",
                    toAccountId = "acc_cash",
                    amountMinor = 1_000L,
                    occurredOn = LocalDate.of(2026, 4, 2),
                    fromPostedOn = LocalDate.of(2026, 4, 3),
                )
                fail("Expected CommandConflictException on changed transfer fromPostedOn")
            } catch (_: CommandConflictException) {
                // expected
            }

            // 4. Optimistic version conflict (T12): first edit 100 -> 125.50 succeeds, stale v1 -> 90 rejected.
            repo.editOperation(
                commandId = "cmd_edit_1",
                operationId = "op_1",
                expectedVersion = 1L,
                expectedGeneration = gen,
                newAmountMinor = 12_550L,
            )
            try {
                repo.editOperation(
                    commandId = "cmd_edit_stale",
                    operationId = "op_1",
                    expectedVersion = 1L,
                    expectedGeneration = gen,
                    newAmountMinor = 9_000L,
                )
                fail("Expected VersionConflictException")
            } catch (_: VersionConflictException) {
                // expected
            }
            assertEquals(-12_550L, db.postingDao().getByOperationId("op_1").single().signedMinor)

            // 5. Refund cap, link protection, and cleared purchase category (Astra audit §3).
            repo.recordRefund(
                commandId = "cmd_ref_1",
                refundOperationId = "op_ref_1",
                originalPurchaseId = "op_1",
                amountMinor = 5_000L,
                occurredOn = LocalDate.of(2026, 4, 3),
            )
            try {
                repo.recordRefund(
                    commandId = "cmd_ref_over",
                    refundOperationId = "op_ref_over",
                    originalPurchaseId = "op_1",
                    amountMinor = 8_000L,
                    occurredOn = LocalDate.of(2026, 4, 4),
                )
                fail("Expected LedgerValidationException when refund exceeds purchase")
            } catch (_: LedgerValidationException) {
                // expected
            }
            try {
                repo.cancelOperation("cmd_cancel_blocked", "op_1", expectedVersion = 2L, expectedGeneration = gen)
                fail("Expected LedgerValidationException when cancelling purchase with active refund")
            } catch (_: LedgerValidationException) {
                // expected
            }
            try {
                repo.editOperation("cmd_reduce_blocked", "op_1", expectedVersion = 2L, expectedGeneration = gen, newAmountMinor = 4_000L)
                fail("Expected LedgerValidationException when reducing purchase below active refunds")
            } catch (_: LedgerValidationException) {
                // expected
            }

            // Clearing category on original purchase moves its refund to null ("Без категории") too!
            repo.editOperation(
                commandId = "cmd_clear_cat",
                operationId = "op_1",
                expectedVersion = 2L,
                expectedGeneration = gen,
                updateCategory = true,
                newCategoryId = null,
            )
            val accountsById = db.accountDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val opsById = db.operationDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val postings = db.postingDao().getAll().map { it.toDomain() }
            val summaryAfterClear = LedgerCalculator.periodSummary(
                accountsById,
                opsById,
                postings,
                LocalDate.of(2026, 4, 1),
                LocalDate.of(2026, 4, 30),
            )
            assertEquals(7_550L, summaryAfterClear.categoryNetExpenses[null])
            assertNull(summaryAfterClear.categoryNetExpenses["cat_food"])

            // 6. Archive instead of delete for used account/category; delete for unused.
            val accArchived = repo.archiveOrDeleteAccount("cmd_arch_acc", "acc_mbank")
            assertEquals("archived:acc_mbank", accArchived.resultId)
            assertTrue(db.accountDao().getById("acc_mbank")!!.archived)

            val accDeleted = repo.archiveOrDeleteAccount("cmd_del_acc", "acc_unused")
            assertEquals("deleted:acc_unused", accDeleted.resultId)
            assertNull(db.accountDao().getById("acc_unused"))

            val catArchived = repo.archiveOrDeleteCategory("cmd_arch_cat", "cat_food")
            assertEquals("archived:cat_food", catArchived.resultId)
            assertTrue(db.categoryDao().getById("cat_food")!!.archived)

            val catDeleted = repo.archiveOrDeleteCategory("cmd_del_cat", "cat_unused")
            assertEquals("deleted:cat_unused", catDeleted.resultId)
            assertNull(db.categoryDao().getById("cat_unused"))

            // 7. Generation bump rejects stale forms (T12 post-restore protection).
            val beforeGen = repo.getDatasetMeta().generation
            val afterMeta = repo.bumpGenerationForRestore()
            assertEquals(beforeGen + 1L, afterMeta.generation)
            assertEquals(0L, afterMeta.revision)
            try {
                repo.createCategory(
                    commandId = "cmd_stale_gen",
                    category = Category("cat_new", "Новая", CategoryKind.EXPENSE),
                    expectedGeneration = beforeGen,
                )
                fail("Expected GenerationMismatchException")
            } catch (_: GenerationMismatchException) {
                // expected
            }

            // 8. Order-independent exact integer summation & true Long overflow check.
            assertEquals(Long.MAX_VALUE, CheckedMoneyMath.sumExact(listOf(Long.MAX_VALUE, 1L, -1L)))
            assertEquals(Long.MAX_VALUE, CheckedMoneyMath.sumExact(listOf(-1L, 1L, Long.MAX_VALUE)))
            try {
                CheckedMoneyMath.sumExact(listOf(Long.MAX_VALUE, 1L))
                fail("Expected MoneyOverflowException")
            } catch (_: MoneyOverflowException) {
                // expected
            }
            assertNotNull(db.datasetDao().get())
        } finally {
            db.close()
        }
    }

    @Test
    fun atomicTransactionRollbackOnLateFailurePreservesStateAndAllowsSameCommandIdRetry() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SakutaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LedgerRepository(db, clockEpochMs = { 20_000L })
            val d1 = LocalDate.of(2026, 4, 1)
            val d2 = LocalDate.of(2026, 4, 2)
            repo.createAccount("c1", Account("acc_mbank", "MBANK", AccountKind.MBANK, openingMinor = 100_000L, openingOn = d1))

            val metaBefore = repo.getDatasetMeta()
            val opsBefore = db.operationDao().getAll().size
            val postingsBefore = db.postingDao().getAll().size
            val batchesBefore = db.importDao().getBatchesByAccount("acc_mbank").size

            // Row 1 is valid NEW expense, Row 2 references a NON-EXISTENT postingId -> late failure must rollback ENTIRE transaction!
            try {
                repo.commitStatementImport(
                    StatementImportCommand(
                        commandId = "cmd_atomic_test",
                        batchId = "batch_atomic",
                        reconciliationId = "rec_atomic",
                        accountId = "acc_mbank",
                        periodStart = d1,
                        periodEnd = d2,
                        fileFingerprint = "sha256:atomic",
                        parserVersion = 1,
                        statementOpeningMinor = 100_000L,
                        statementClosingMinor = 96_600L,
                        expectedGeneration = metaBefore.generation,
                        expectedRevision = metaBefore.revision,
                        rows = listOf(
                            ImportRowSpec(
                                rowId = "r_ok",
                                sheetName = "S",
                                rowNumber = 3,
                                occurredOn = d2,
                                postedOn = d2,
                                bankId = "B1",
                                signedMinor = -1_700L,
                                description = "Поездка 1",
                                decision = ImportRowDecision.NEW,
                            ),
                            ImportRowSpec(
                                rowId = "r_fail",
                                sheetName = "S",
                                rowNumber = 4,
                                occurredOn = d2,
                                postedOn = d2,
                                bankId = "B2",
                                signedMinor = -1_700L,
                                description = "Поездка 2",
                                decision = ImportRowDecision.LINKED,
                                existingAllocations = listOf("nonexistent_posting" to -1_700L),
                            ),
                        ),
                    ),
                )
                fail("Expected LedgerValidationException on missing postingId")
            } catch (_: LedgerValidationException) {
                // expected
            }

            // Verify ZERO partial state, unchanged revision, and NO Receipt recorded!
            assertEquals(metaBefore.revision, repo.getDatasetMeta().revision)
            assertEquals(opsBefore, db.operationDao().getAll().size)
            assertEquals(postingsBefore, db.postingDao().getAll().size)
            assertEquals(batchesBefore, db.importDao().getBatchesByAccount("acc_mbank").size)
            assertNull(db.receiptDao().find(metaBefore.generation, "cmd_atomic_test"))

            // Retrying with the SAME commandId after fixing Row 2 succeeds cleanly!
            val fixedOutcome = repo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_atomic_test",
                    batchId = "batch_atomic",
                    reconciliationId = "rec_atomic",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d2,
                    fileFingerprint = "sha256:atomic",
                    parserVersion = 1,
                    statementOpeningMinor = 100_000L,
                    statementClosingMinor = 96_600L,
                    expectedGeneration = metaBefore.generation,
                    expectedRevision = metaBefore.revision,
                    rows = listOf(
                        ImportRowSpec("r_ok", "S", 0, 3, d2, d2, "B1", signedMinor = -1_700L, description = "Поездка 1", decision = ImportRowDecision.NEW),
                        ImportRowSpec("r_ok2", "S", 0, 4, d2, d2, "B2", signedMinor = -1_700L, description = "Поездка 2", decision = ImportRowDecision.NEW),
                    ),
                ),
            )
            assertEquals(2, fixedOutcome.createdOperationsCount)
            assertEquals(metaBefore.revision + 1L, repo.getDatasetMeta().revision)
            assertNotNull(db.receiptDao().find(metaBefore.generation, "cmd_atomic_test"))
        } finally {
            db.close()
        }
    }
}
