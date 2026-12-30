package com.the1shenov.sakuta.backup

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelChildren
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.the1shenov.sakuta.data.DraftEntity
import com.the1shenov.sakuta.data.DraftStore
import com.the1shenov.sakuta.data.HomeSection
import com.the1shenov.sakuta.data.ImportRowSpec
import com.the1shenov.sakuta.data.LedgerRepository
import com.the1shenov.sakuta.data.MbankImportService
import com.the1shenov.sakuta.data.ProbeEntryEntity
import com.the1shenov.sakuta.data.SakutaDatabase
import com.the1shenov.sakuta.data.StatementImportCommand
import com.the1shenov.sakuta.data.ThemeMode
import com.the1shenov.sakuta.data.toDomain
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.CommandConflictException
import com.the1shenov.sakuta.domain.GenerationMismatchException
import com.the1shenov.sakuta.domain.ImportRowDecision
import com.the1shenov.sakuta.domain.LedgerCalculator
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.domain.ReconciliationStatus
import com.the1shenov.sakuta.domain.StaleRevisionException
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecCell.Empty
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecCell.Str
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecSheet
import com.the1shenov.sakuta.ui.BackupViewModel
import com.the1shenov.sakuta.ui.EditorConflict
import com.the1shenov.sakuta.ui.OperationEditorViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.coroutines.ContinuationInterceptor
import org.json.JSONObject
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class S41FullBackupRestoreTest {

    @Test
    fun oversizedBackupAbortsTheWholeRoomTransaction() = runBlocking {
        val db = newInMemoryDb()
        try {
            val before = captureFullState(db)
            val meta = db.datasetDao().get()
            try {
                db.withTransaction {
                    LedgerRepository(db).createAccount(
                        "open", Account("test", "Кошелёк", AccountKind.CASH, openingMinor = 0L,
                            openingOn = LocalDate.of(2026, 1, 1)),
                    )
                    ensureBackupFitsAfterImport(db)
                    ensureBackupFitsAfterImport(db, limit = 1L)
                }
                fail("Oversized snapshot accepted")
            } catch (_: com.the1shenov.sakuta.data.ImportProblem) {
                assertEquals(before, captureFullState(db))
                assertEquals(meta, db.datasetDao().get())
            }
        } finally {
            db.close()
        }
    }

    private val fastLimits = BackupLimits(kdfIterations = 100_000)

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun newInMemoryDb(direct: Boolean = false): SakutaDatabase {
        val builder = Room.inMemoryDatabaseBuilder(appContext(), SakutaDatabase::class.java)
            .allowMainThreadQueries()
        if (direct) {
            val directExecutor = Executor { it.run() }
            builder.setQueryExecutor(directExecutor).setTransactionExecutor(directExecutor)
        }
        return builder.build()
    }

    private fun newTempCacheDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun countRows(db: SakutaDatabase, table: String): Int {
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    private data class FullDbState(
        val accounts: List<com.the1shenov.sakuta.data.AccountEntity>,
        val categories: List<com.the1shenov.sakuta.data.CategoryEntity>,
        val operations: List<com.the1shenov.sakuta.data.OperationEntity>,
        val postings: List<com.the1shenov.sakuta.data.PostingEntity>,
        val importBatches: List<com.the1shenov.sakuta.data.ImportBatchEntity>,
        val importRows: List<com.the1shenov.sakuta.data.ImportRowEntity>,
        val allocations: List<com.the1shenov.sakuta.data.AllocationEntity>,
        val reconciliations: List<com.the1shenov.sakuta.data.ReconciliationEntity>,
        val settings: com.the1shenov.sakuta.data.SettingsEntity?,
    )

    private suspend fun captureFullState(db: SakutaDatabase): FullDbState = FullDbState(
        accounts = db.accountDao().getAll().sortedBy { it.id },
        categories = db.categoryDao().getAll().sortedBy { it.id },
        operations = db.operationDao().getAll().sortedBy { it.id },
        postings = db.postingDao().getAll().sortedBy { it.id },
        importBatches = db.importDao().getAllBatches().sortedBy { it.id },
        importRows = db.importDao().getAllRows().sortedBy { it.id },
        allocations = db.importDao().getAllAllocations().sortedBy { it.id },
        reconciliations = db.reconciliationDao().getAll().sortedBy { it.id },
        settings = db.settingsDao().get(),
    )

    /**
     * Populates ALL 9 working Room v2 tables (accounts, categories, operations with refunds/transfers/
     * fees/edits/cancellations, postings, import_batches, import_rows with bankId, allocations,
     * reconciliations, settings) PLUS excluded local tables (drafts, receipts, s0_probe_entries).
     */
    private suspend fun populateRichLedger(db: SakutaDatabase): LedgerRepository {
        val repo = LedgerRepository(db)
        val apr1 = LocalDate.of(2026, 4, 1)
        val apr2 = LocalDate.of(2026, 4, 2)
        val apr3 = LocalDate.of(2026, 4, 3)
        val apr4 = LocalDate.of(2026, 4, 4)
        val apr5 = LocalDate.of(2026, 4, 5)
        val apr6 = LocalDate.of(2026, 4, 6)

        repo.createAccount(
            "c_acc_mbank",
            Account("acc_mbank", "MBANK", AccountKind.MBANK, openingMinor = 1_000_000L, openingOn = apr1, sortOrder = 0, isPrimary = true),
        )
        repo.createAccount(
            "c_acc_cash",
            Account("acc_cash", "Наличные", AccountKind.CASH, openingMinor = 50_000L, openingOn = apr1, sortOrder = 1, hiddenOnHome = true),
        )
        repo.createAccount(
            "c_acc_arch",
            Account("acc_arch", "Старая карта", AccountKind.CARD, openingMinor = 10_000L, openingOn = apr1, archived = true, sortOrder = 2),
        )
        repo.setPrimaryAccount("c_primary", "acc_mbank", expectedGeneration = 1L)

        repo.createCategory("c_cat_food", Category("cat_food", "Продукты", CategoryKind.EXPENSE, sortOrder = 0))
        repo.createCategory("c_cat_fee", Category("cat_fee", "Комиссия", CategoryKind.EXPENSE, sortOrder = 1))
        repo.createCategory("c_cat_sal", Category("cat_sal", "Зарплата", CategoryKind.INCOME, sortOrder = 2))
        repo.createCategory("c_cat_old", Category("cat_old", "Архив", CategoryKind.EXPENSE, archived = true, sortOrder = 3))

        // Income
        repo.recordIncome(
            commandId = "c_op_inc",
            operationId = "op_inc",
            postingId = "post_inc",
            accountId = "acc_mbank",
            amountMinor = 500_000L,
            occurredOn = apr2,
            categoryId = "cat_sal",
            note = "Аванс",
            postedOn = apr2,
        )
        // Expense + Refund (self-FK originalId)
        repo.recordExpense(
            commandId = "c_op_buy",
            operationId = "op_buy",
            postingId = "post_buy",
            accountId = "acc_mbank",
            amountMinor = 125_050L,
            occurredOn = apr3,
            categoryId = "cat_food",
            note = "Супермаркет",
            postedOn = apr3,
        )
        repo.recordRefund(
            commandId = "c_op_refund",
            refundOperationId = "op_refund",
            postingId = "post_refund",
            originalPurchaseId = "op_buy",
            amountMinor = 20_000L,
            occurredOn = apr4,
            note = "Частичный возврат",
            postedOn = apr4,
        )
        // Transfer + Fee (self-FK originalId)
        repo.recordTransfer(
            commandId = "c_op_transfer",
            transferOperationId = "op_transfer",
            fromPostingId = "post_tr_out",
            toPostingId = "post_tr_in",
            fromAccountId = "acc_mbank",
            toAccountId = "acc_cash",
            amountMinor = 200_000L,
            occurredOn = apr5,
            note = "Снятие в банкомате",
            fromPostedOn = apr5,
            toPostedOn = apr5,
            feeAmountMinor = 1_000L,
            feeOperationId = "op_fee",
            feePostingId = "post_fee",
            feeCategoryId = "cat_fee",
        )
        // Edited operation (version = 2)
        repo.recordExpense(
            commandId = "c_op_edit_create",
            operationId = "op_edited",
            postingId = "post_edited",
            accountId = "acc_cash",
            amountMinor = 5_000L,
            occurredOn = apr5,
            categoryId = "cat_food",
            note = "До правки",
        )
        repo.editOperation(
            commandId = "c_op_edit_apply",
            operationId = "op_edited",
            expectedVersion = 1L,
            expectedGeneration = 1L,
            newAmountMinor = 7_500L,
            newNote = "После правки",
        )
        // Cancelled operation
        repo.recordExpense(
            commandId = "c_op_cancel_create",
            operationId = "op_cancelled",
            postingId = "post_cancelled",
            accountId = "acc_cash",
            amountMinor = 9_900L,
            occurredOn = apr6,
            categoryId = "cat_food",
            note = "Ошибочная запись",
        )
        repo.cancelOperation(
            commandId = "c_op_cancel_apply",
            operationId = "op_cancelled",
            expectedVersion = 1L,
            expectedGeneration = 1L,
        )

        // Statement import with bankId (leading zeros), allocations, and reconciliation
        val meta = repo.getDatasetMeta()
        val imp = repo.commitStatementImport(
            StatementImportCommand(
                commandId = "c_imp_apr",
                batchId = "batch_apr",
                reconciliationId = "rec_apr",
                accountId = "acc_mbank",
                periodStart = apr1,
                periodEnd = apr5,
                fileFingerprint = "sha256:s41-rich-fixture",
                parserVersion = 1,
                statementOpeningMinor = 1_000_000L,
                statementClosingMinor = 1_193_950L,
                expectedGeneration = meta.generation,
                expectedRevision = meta.revision,
                rows = listOf(
                    ImportRowSpec(
                        rowId = "row_inc",
                        sheetName = "Выписка",
                        rowNumber = 2,
                        occurredOn = apr2,
                        postedOn = apr2,
                        bankId = "000101",
                        signedMinor = 500_000L,
                        description = "Зачисление",
                        decision = ImportRowDecision.LINKED,
                        existingAllocations = listOf("post_inc" to 500_000L),
                    ),
                    ImportRowSpec(
                        rowId = "row_buy",
                        sheetName = "Выписка",
                        rowNumber = 3,
                        occurredOn = apr3,
                        postedOn = apr3,
                        bankId = "000102",
                        signedMinor = -125_050L,
                        description = "Покупка",
                        decision = ImportRowDecision.LINKED,
                        existingAllocations = listOf("post_buy" to -125_050L),
                    ),
                    ImportRowSpec(
                        rowId = "row_refund",
                        sheetName = "Выписка",
                        rowNumber = 4,
                        occurredOn = apr4,
                        postedOn = apr4,
                        bankId = "000103",
                        signedMinor = 20_000L,
                        description = "Возврат",
                        decision = ImportRowDecision.LINKED,
                        existingAllocations = listOf("post_refund" to 20_000L),
                    ),
                    ImportRowSpec(
                        rowId = "row_atm",
                        sheetName = "Выписка",
                        rowNumber = 5,
                        occurredOn = apr5,
                        postedOn = apr5,
                        bankId = "000104",
                        signedMinor = -201_000L,
                        description = "Снятие ATM + комиссия",
                        decision = ImportRowDecision.LINKED,
                        existingAllocations = listOf("post_tr_out" to -200_000L, "post_fee" to -1_000L),
                    ),
                ),
            ),
        )
        assertEquals(ReconciliationStatus.RECONCILED, imp.reconciliation.status)

        // Non-default view settings
        repo.updateViewSettings(
            themeMode = ThemeMode.DARK,
            recentLimit = 12,
            homeSectionOrder = listOf(HomeSection.RECENT_OPERATIONS, HomeSection.MONTH_SUMMARY, HomeSection.BALANCE, HomeSection.LAST_STATEMENT),
            expectedGeneration = 1L,
        )

        // Excluded local tables: Draft, Receipt (already created by commands above), and s0_probe_entries
        db.draftDao().upsert(
            DraftEntity(
                id = "draft_secret_sentinel",
                kind = OperationKind.EXPENSE.name,
                amountRaw = "777,77",
                accountId = "acc_mbank",
                targetAccountId = null,
                categoryId = "cat_food",
                occurredOn = apr6.toString(),
                note = "SECRET_DRAFT_NOTE_NOT_FOR_BACKUP",
                feeRaw = "",
                updatedAtEpochMs = 1_700_000_000_000L,
            ),
        )
        db.probeEntryDao().insert(
            ProbeEntryEntity(amountMinor = 999_888L, createdAtEpochMs = 1_700_000_000_123L),
        )
        return repo
    }

    @Test
    fun fullSchemaExportRestoreCleanInstallAndRepeatRestoreAreExactAndIdempotent() = runTest {
        val srcDb = newInMemoryDb()
        val cleanDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-full-")
        val backupFile = File(cacheDir, "full-backup.sktb")
        val password = "Sakuta-S41-Strong-Passphrase!".toCharArray()
        val fixedExportTime = Instant.parse("2026-04-15T10:30:00Z").toEpochMilli() // 16:30 Asia/Bishkek

        try {
            assertEquals("sakuta-backup-2026-04-15-1630.sktb", FullLedgerBackupService.defaultBackupFileName(fixedExportTime))

            populateRichLedger(srcDb)
            val srcState = captureFullState(srcDb)
            assertEquals(3, srcState.accounts.size)
            assertEquals(4, srcState.categories.size)
            assertEquals(7, srcState.operations.size)
            assertEquals(2L, srcState.operations.first { it.id == "op_edited" }.version)
            assertTrue(srcState.operations.first { it.id == "op_cancelled" }.cancelled)
            assertEquals(1, srcState.importBatches.size)
            assertEquals(4, srcState.importRows.size)
            assertEquals(5, srcState.allocations.size)
            assertEquals(1, srcState.reconciliations.size)
            assertEquals(ThemeMode.DARK.name, srcState.settings?.themeMode)
            assertEquals(12, srcState.settings?.recentLimit)

            // Export with default BackupLimits() (210,000 PBKDF2 iterations) to verify production defaults.
            val exportService = FullLedgerBackupService(
                context = appContext(),
                db = srcDb,
                cacheDir = cacheDir,
                clockEpochMs = { fixedExportTime },
            )
            val exportPhases = mutableListOf<BackupProgressPhase>()
            val exportResult = exportService.exportToFile(
                destinationFile = backupFile,
                password = password,
                onProgress = { exportPhases.add(it.phase) },
            )
            assertTrue(backupFile.exists() && backupFile.length() > BackupContainer.HEADER_BYTES)
            assertEquals(fixedExportTime, exportResult.exportedAtEpochMs)
            assertEquals(3, exportResult.counts.accounts)
            assertEquals(7, exportResult.counts.operations)
            assertEquals(5, exportResult.counts.allocations)
            assertTrue(exportPhases.contains(BackupProgressPhase.READING_DATABASE))
            assertTrue(exportPhases.contains(BackupProgressPhase.ENCRYPTING))
            assertTrue(exportPhases.contains(BackupProgressPhase.COMPLETED))

            // Verify excluded tables (drafts, receipts, s0_probe_entries) are NOT present in decrypted JSON.
            val rawPlain = ByteArrayOutputStream()
            backupFile.inputStream().use { input ->
                BackupContainer.decrypt(input = input, output = rawPlain, password = password)
            }
            val jsonText = rawPlain.toString(StandardCharsets.UTF_8.name())
            assertFalse("drafts must be excluded from snapshot", jsonText.contains("SECRET_DRAFT_NOTE_NOT_FOR_BACKUP"))
            assertFalse("drafts key must be excluded", jsonText.contains("\"drafts\""))
            assertFalse("receipts key must be excluded", jsonText.contains("\"receipts\""))
            assertFalse("s0_probe_entries must be excluded", jsonText.contains("999888"))
            assertFalse("s0_probe_entries key must be excluded", jsonText.contains("s0_probe_entries"))

            // 1. Restore onto CLEAN install (empty DB).
            val cleanService = FullLedgerBackupService(
                context = appContext(),
                db = cleanDb,
                cacheDir = cacheDir,
                clockEpochMs = { fixedExportTime + 60_000L },
            )
            val preview = cleanService.prepareRestorePreview(backupFile, password)
            assertEquals(FullLedgerSnapshotCodec.SNAPSHOT_FORMAT_VERSION, preview.snapshotFormatVersion)
            assertEquals("KGS", preview.currency)
            assertEquals(fixedExportTime, preview.exportedAtEpochMs)
            assertEquals(0, preview.diff.current.accountsCount)
            assertEquals(3, preview.diff.backup.accountsCount)
            assertTrue(preview.diff.differences.isNotEmpty())

            val restoreResult = cleanService.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(2L, restoreResult.newGeneration)
            assertEquals(1L, restoreResult.newRevision)

            // Exact equality of ALL 9 working tables, IDs, versions, relations, and settings.
            val restoredState = captureFullState(cleanDb)
            assertEquals(srcState, restoredState)

            // Exact equality of financial totals (balances + period summary).
            val srcAccountsById = srcState.accounts.map { it.toDomain() }.associateBy { it.id }
            val dstAccountsById = restoredState.accounts.map { it.toDomain() }.associateBy { it.id }
            val srcOpsById = srcState.operations.map { it.toDomain() }.associateBy { it.id }
            val dstOpsById = restoredState.operations.map { it.toDomain() }.associateBy { it.id }
            val srcPostings = srcState.postings.map { it.toDomain() }
            val dstPostings = restoredState.postings.map { it.toDomain() }
            val apr10 = LocalDate.of(2026, 4, 10)

            assertEquals(
                LedgerCalculator.accountBalanceThrough(srcAccountsById.getValue("acc_mbank"), srcOpsById, srcPostings, apr10),
                LedgerCalculator.accountBalanceThrough(dstAccountsById.getValue("acc_mbank"), dstOpsById, dstPostings, apr10),
            )
            assertEquals(
                LedgerCalculator.accountBalanceThrough(srcAccountsById.getValue("acc_cash"), srcOpsById, srcPostings, apr10),
                LedgerCalculator.accountBalanceThrough(dstAccountsById.getValue("acc_cash"), dstOpsById, dstPostings, apr10),
            )
            assertEquals(
                LedgerCalculator.periodSummary(srcAccountsById, srcOpsById, srcPostings, LocalDate.of(2026, 4, 1), LocalDate.of(2026, 4, 30)),
                LedgerCalculator.periodSummary(dstAccountsById, dstOpsById, dstPostings, LocalDate.of(2026, 4, 1), LocalDate.of(2026, 4, 30)),
            )

            // 2. Repeated restore onto the already-restored DB -> zero duplicates, generation increments +1 again.
            val preview2 = cleanService.prepareRestorePreview(backupFile, password)
            assertEquals(2L, preview2.capturedGeneration)
            assertEquals(1L, preview2.capturedRevision)
            assertTrue("Identical state should report no differences", preview2.diff.differences.isEmpty())

            val restoreResult2 = cleanService.confirmRestore(preview2, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(3L, restoreResult2.newGeneration)
            assertEquals(1L, restoreResult2.newRevision)
            assertEquals(srcState, captureFullState(cleanDb))
            assertEquals(0, countRows(cleanDb, "drafts"))
            assertEquals(0, countRows(cleanDb, "receipts"))

            // No leftover temporary files in cacheDir besides our explicit backupFile.
            val remainingCacheFiles = cacheDir.listFiles()?.map { it.name }.orEmpty()
            assertEquals(listOf(backupFile.name), remainingCacheFiles)
        } finally {
            srcDb.close()
            cleanDb.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun restoreClearsDraftsAndReceiptsIncrementsLocalGenerationNotFromFileAndPreservesProbeEntries() = runTest {
        val srcDb = newInMemoryDb()
        val targetDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-local-gen-")
        val backupFile = File(cacheDir, "local-gen.sktb")
        val password = "pass-local-gen-123".toCharArray()

        try {
            // Source DB has generation = 1.
            populateRichLedger(srcDb)
            val srcService = FullLedgerBackupService(appContext(), srcDb, cacheDir)
            srcService.exportToFile(backupFile, password, limits = fastLimits)

            // Target DB has local generation = 7, existing drafts, receipts, and s0_probe_entries.
            val targetRepo = LedgerRepository(targetDb)
            targetRepo.createAccount(
                "t_acc",
                Account("t_acc", "Старый счёт", AccountKind.CASH, openingMinor = 1_000L, openingOn = LocalDate.of(2026, 4, 1)),
            )
            targetDb.openHelper.writableDatabase.execSQL("UPDATE datasets SET generation = 7, revision = 19 WHERE id = 1")
            targetDb.draftDao().upsert(
                DraftEntity(
                    id = "target_draft_1",
                    kind = OperationKind.EXPENSE.name,
                    amountRaw = "500",
                    accountId = "t_acc",
                    targetAccountId = null,
                    categoryId = null,
                    occurredOn = "2026-04-10",
                    note = "Черновик до восстановления",
                    feeRaw = "",
                    updatedAtEpochMs = 1000L,
                ),
            )
            targetDb.probeEntryDao().insert(ProbeEntryEntity(amountMinor = 42_00L, createdAtEpochMs = 555L))

            assertTrue(countRows(targetDb, "drafts") > 0)
            assertTrue(countRows(targetDb, "receipts") > 0)
            assertEquals(1, countRows(targetDb, "s0_probe_entries"))

            val targetService = FullLedgerBackupService(appContext(), targetDb, cacheDir)
            val preview = targetService.prepareRestorePreview(backupFile, password, limits = fastLimits)
            assertEquals(7L, preview.capturedGeneration)
            assertEquals(19L, preview.capturedRevision)

            val res = targetService.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)
            // Generation MUST be local 7 + 1 = 8 (NOT source's 1 or 2).
            assertEquals(8L, res.newGeneration)
            assertEquals(1L, res.newRevision)
            val meta = targetRepo.getDatasetMeta()
            assertEquals(8L, meta.generation)
            assertEquals(1L, meta.revision)

            // Drafts & receipts cleared; s0_probe_entries untouched.
            assertEquals(0, countRows(targetDb, "drafts"))
            assertEquals(0, countRows(targetDb, "receipts"))
            assertEquals(listOf(42_00L), targetDb.probeEntryDao().getAll().map { it.amountMinor })
        } finally {
            srcDb.close()
            targetDb.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun t10NegativeScenariosLeaveLiveDbDraftsReceiptsAndGenerationCompletelyUntouched() = runTest {
        val srcDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-t10-neg-")
        val validBackup = File(cacheDir, "valid.sktb")
        val password = "correct-password-2026".toCharArray()

        try {
            populateRichLedger(srcDb)
            FullLedgerBackupService(appContext(), srcDb, cacheDir)
                .exportToFile(validBackup, password, limits = fastLimits)

            // Seed liveDb with sentinel state + draft + receipt + generation=3.
            val liveRepo = LedgerRepository(liveDb)
            liveRepo.createAccount(
                "live_c1",
                Account("live_acc", "Живой счёт", AccountKind.MBANK, openingMinor = 77_700L, openingOn = LocalDate.of(2026, 4, 1)),
            )
            liveDb.openHelper.writableDatabase.execSQL("UPDATE datasets SET generation = 3 WHERE id = 1")
            liveDb.draftDao().upsert(
                DraftEntity(
                    id = "live_draft",
                    kind = OperationKind.EXPENSE.name,
                    amountRaw = "123",
                    accountId = "live_acc",
                    targetAccountId = null,
                    categoryId = null,
                    occurredOn = "2026-04-10",
                    note = "Не удалять при ошибке",
                    feeRaw = "",
                    updatedAtEpochMs = 2000L,
                ),
            )

            val expectedState = captureFullState(liveDb)
            val expectedMeta = liveRepo.getDatasetMeta()
            val expectedDraftCount = countRows(liveDb, "drafts")
            val expectedReceiptCount = countRows(liveDb, "receipts")

            suspend fun assertLiveUntouched() {
                assertEquals(expectedState, captureFullState(liveDb))
                assertEquals(expectedMeta, liveRepo.getDatasetMeta())
                assertEquals(expectedDraftCount, countRows(liveDb, "drafts"))
                assertEquals(expectedReceiptCount, countRows(liveDb, "receipts"))
                assertNotNull(liveDb.draftDao().getById("live_draft"))
            }

            val liveService = FullLedgerBackupService(appContext(), liveDb, cacheDir)

            // 1. Wrong password
            assertBackupFails(BackupErrorCode.WRONG_PASSWORD_OR_CORRUPTED) {
                liveService.prepareRestorePreview(validBackup, "wrong-password".toCharArray(), limits = fastLimits)
            }
            assertLiveUntouched()

            // 2. Empty password (both restore & export)
            assertBackupFails(BackupErrorCode.EMPTY_PASSWORD) {
                liveService.prepareRestorePreview(validBackup, CharArray(0), limits = fastLimits)
            }
            assertBackupFails(BackupErrorCode.EMPTY_PASSWORD) {
                liveService.exportToFile(File(cacheDir, "empty-pass.sktb"), CharArray(0), limits = fastLimits)
            }
            assertLiveUntouched()

            // 3. Corrupted ciphertext byte
            val corruptedFile = File(cacheDir, "corrupted.sktb").apply {
                val bytes = validBackup.readBytes()
                bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0xFF).toByte()
                writeBytes(bytes)
            }
            assertBackupFails(BackupErrorCode.WRONG_PASSWORD_OR_CORRUPTED) {
                liveService.prepareRestorePreview(corruptedFile, password, limits = fastLimits)
            }
            assertLiveUntouched()

            // 4. Truncated file
            val truncatedFile = File(cacheDir, "truncated.sktb").apply {
                val bytes = validBackup.readBytes()
                writeBytes(bytes.copyOf(bytes.size - 10))
            }
            assertBackupFails(BackupErrorCode.WRONG_PASSWORD_OR_CORRUPTED) {
                liveService.prepareRestorePreview(truncatedFile, password, limits = fastLimits)
            }
            assertLiveUntouched()

            // 5. "{}" / non-container file
            val emptyObjFile = File(cacheDir, "empty-obj.sktb").apply { writeText("{}") }
            assertBackupFails(BackupErrorCode.INVALID_FORMAT) {
                liveService.prepareRestorePreview(emptyObjFile, password, limits = fastLimits)
            }
            assertLiveUntouched()

            // 6. Invalid JSON payloads inside valid encrypted SKTB container
            val badPayloads = listOf(
                "{}",
                "not-json-at-all",
                """{"snapshotFormatVersion":2,"exportedAtEpochMs":1000,"currency":"USD","counts":{"accounts":0,"categories":0,"operations":0,"postings":0,"importBatches":0,"importRows":0,"allocations":0,"reconciliations":0,"hasSettings":false},"totals":{"activeAccountsCount":0,"activeOperationsCount":0,"activeAccountsBalanceMinor":0,"allAccountsBalanceMinor":0},"accounts":[],"categories":[],"operations":[],"postings":[],"importBatches":[],"importRows":[],"allocations":[],"reconciliations":[],"settings":null}""",
                """{"snapshotFormatVersion":2.5,"exportedAtEpochMs":1000}""",
            )
            for ((idx, payload) in badPayloads.withIndex()) {
                val badEnc = File(cacheDir, "bad-json-$idx.sktb")
                val bytes = payload.toByteArray(StandardCharsets.UTF_8)
                badEnc.outputStream().use { out ->
                    BackupContainer.encrypt(bytes.inputStream(), bytes.size.toLong(), out, password, limits = fastLimits)
                }
                assertBackupFails(BackupErrorCode.INVALID_FORMAT) {
                    liveService.prepareRestorePreview(badEnc, password, limits = fastLimits)
                }
                assertLiveUntouched()
            }

            // 7. Incompatible container version (99)
            val foreignContainerFile = File(cacheDir, "foreign-container.sktb").apply {
                val bytes = validBackup.readBytes()
                ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).putShort(4, 99.toShort())
                writeBytes(bytes)
            }
            assertBackupFails(BackupErrorCode.UNSUPPORTED_VERSION) {
                liveService.prepareRestorePreview(foreignContainerFile, password, limits = fastLimits)
            }
            assertLiveUntouched()

            // 8. Incompatible snapshot format version (99) inside valid SKTB container
            val foreignSnapshotFile = File(cacheDir, "foreign-snapshot.sktb")
            val foreignJson = """{"snapshotFormatVersion":99,"exportedAtEpochMs":1000}""".toByteArray(StandardCharsets.UTF_8)
            foreignSnapshotFile.outputStream().use { out ->
                BackupContainer.encrypt(foreignJson.inputStream(), foreignJson.size.toLong(), out, password, limits = fastLimits)
            }
            assertBackupFails(BackupErrorCode.UNSUPPORTED_VERSION) {
                liveService.prepareRestorePreview(foreignSnapshotFile, password, limits = fastLimits)
            }
            assertLiveUntouched()

            // 9. Insufficient free space
            val lowSpaceService = FullLedgerBackupService(
                context = appContext(),
                db = liveDb,
                cacheDir = cacheDir,
                freeSpaceProvider = FreeSpaceProvider { 64L },
            )
            assertBackupFails(BackupErrorCode.INSUFFICIENT_SPACE) {
                lowSpaceService.prepareRestorePreview(validBackup, password, limits = fastLimits)
            }
            assertBackupFails(BackupErrorCode.INSUFFICIENT_SPACE) {
                lowSpaceService.exportToFile(File(cacheDir, "low-space-out.sktb"), password, limits = fastLimits)
            }
            assertLiveUntouched()

            // 10. Interruption / cancellation during export, preview, and confirmRestore
            try {
                liveService.exportToFile(
                    destinationFile = File(cacheDir, "cancelled-export.sktb"),
                    password = password,
                    limits = fastLimits,
                    isCancelled = { true },
                )
                fail("Expected CancellationException on cancelled export")
            } catch (_: CancellationException) {
                // expected
            }
            try {
                liveService.prepareRestorePreview(
                    sourceFile = validBackup,
                    password = password,
                    limits = fastLimits,
                    isCancelled = { true },
                )
                fail("Expected CancellationException on cancelled preview")
            } catch (_: CancellationException) {
                // expected
            }
            val validPreview = liveService.prepareRestorePreview(validBackup, password, limits = fastLimits)
            try {
                liveService.confirmRestore(
                    preview = validPreview,
                    safetyBackupPassword = password,
                    limits = fastLimits,
                    isCancelled = { true },
                )
                fail("Expected CancellationException on cancelled confirmRestore")
            } catch (_: CancellationException) {
                // expected
            }
            assertLiveUntouched()
        } finally {
            srcDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun liveDbModificationBetweenPreviewAndConfirmBlocksRestore() = runTest {
        val srcDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-stale-preview-")
        val backupFile = File(cacheDir, "backup.sktb")
        val password = "stale-preview-pass".toCharArray()

        try {
            populateRichLedger(srcDb)
            FullLedgerBackupService(appContext(), srcDb, cacheDir)
                .exportToFile(backupFile, password, limits = fastLimits)

            val liveRepo = LedgerRepository(liveDb)
            liveRepo.createAccount(
                "live_acc_1",
                Account("live_acc", "Текущий", AccountKind.CASH, openingMinor = 10_000L, openingOn = LocalDate.of(2026, 4, 1)),
            )

            val service = FullLedgerBackupService(appContext(), liveDb, cacheDir)
            val preview = service.prepareRestorePreview(backupFile, password, limits = fastLimits)

            // Mutate live DB AFTER preview -> revision advances!
            liveRepo.recordExpense(
                commandId = "live_exp_after_preview",
                operationId = "op_after_preview",
                accountId = "live_acc",
                amountMinor = 2_500L,
                occurredOn = LocalDate.of(2026, 4, 10),
                note = "Новая покупка после предпросмотра",
            )
            val stateAfterMutation = captureFullState(liveDb)

            try {
                service.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)
                fail("Expected StaleRevisionException when live DB changed after preview")
            } catch (_: StaleRevisionException) {
                // expected
            }
            // Live DB must still contain the new expense and NOT be replaced.
            assertEquals(stateAfterMutation, captureFullState(liveDb))

            // Also verify generation mismatch between preview and confirm blocks restore.
            val preview2 = service.prepareRestorePreview(backupFile, password, limits = fastLimits)
            liveDb.openHelper.writableDatabase.execSQL("UPDATE datasets SET generation = generation + 1 WHERE id = 1")
            try {
                service.confirmRestore(preview2, safetyBackupPassword = password, limits = fastLimits)
                fail("Expected GenerationMismatchException when live generation changed after preview")
            } catch (_: GenerationMismatchException) {
                // expected
            }
            assertEquals(stateAfterMutation, captureFullState(liveDb))
        } finally {
            srcDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun safetyBackupFailureStopsRestoreWithoutMutatingLiveDb() = runTest {
        val srcDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-safety-fail-")
        val backupFile = File(cacheDir, "backup.sktb")
        val password = "safety-test-pass".toCharArray()

        try {
            populateRichLedger(srcDb)
            FullLedgerBackupService(appContext(), srcDb, cacheDir)
                .exportToFile(backupFile, password, limits = fastLimits)

            val liveRepo = LedgerRepository(liveDb)
            liveRepo.createAccount(
                "live_c1",
                Account("live_acc", "Живой", AccountKind.CASH, openingMinor = 55_000L, openingOn = LocalDate.of(2026, 4, 1)),
            )
            liveDb.draftDao().upsert(
                DraftEntity(
                    id = "d_keep",
                    kind = OperationKind.EXPENSE.name,
                    amountRaw = "100",
                    accountId = "live_acc",
                    targetAccountId = null,
                    categoryId = null,
                    occurredOn = "2026-04-10",
                    note = "Должен выжить",
                    feeRaw = "",
                    updatedAtEpochMs = 1000L,
                ),
            )

            val beforeState = captureFullState(liveDb)
            val beforeMeta = liveRepo.getDatasetMeta()

            val service = FullLedgerBackupService(appContext(), liveDb, cacheDir)
            val preview = service.prepareRestorePreview(backupFile, password, limits = fastLimits)

            // 1. Empty explicit safety backup password -> SafetyBackupFailedException, DB untouched.
            try {
                service.confirmRestore(preview, safetyBackupPassword = CharArray(0), limits = fastLimits)
                fail("Expected SafetyBackupFailedException on empty safety password")
            } catch (_: SafetyBackupFailedException) {
                // expected
            }
            assertEquals(beforeState, captureFullState(liveDb))
            assertEquals(beforeMeta, liveRepo.getDatasetMeta())
            assertNotNull(liveDb.draftDao().getById("d_keep"))

            // 2. Invalid BackupLimits for safety backup -> SafetyBackupFailedException, DB untouched.
            try {
                service.confirmRestore(preview, safetyBackupPassword = password, limits = BackupLimits(chunkSizeBytes = 1024))
                fail("Expected SafetyBackupFailedException on invalid safety limits")
            } catch (_: SafetyBackupFailedException) {
                // expected
            }
            assertEquals(beforeState, captureFullState(liveDb))
            assertEquals(beforeMeta, liveRepo.getDatasetMeta())

            // 3. Insufficient disk space during safety backup -> BackupException(INSUFFICIENT_SPACE), DB untouched.
            val lowSpaceConfirmService = FullLedgerBackupService(
                context = appContext(),
                db = liveDb,
                cacheDir = cacheDir,
                freeSpaceProvider = FreeSpaceProvider { 10L },
            )
            assertBackupFails(BackupErrorCode.INSUFFICIENT_SPACE) {
                lowSpaceConfirmService.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)
            }
            assertEquals(beforeState, captureFullState(liveDb))
            assertEquals(beforeMeta, liveRepo.getDatasetMeta())
            assertNotNull(liveDb.draftDao().getById("d_keep"))
        } finally {
            srcDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun generationRegressionBlocksStaleFormsCommandsDraftsAndEnforcesNewGenerationIdempotency() = runBlocking {
        val mainDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        Dispatchers.setMain(mainDispatcher)
        val db = newInMemoryDb(direct = true)
        val cacheDir = newTempCacheDir("sakuta-s41-gen-reg-")
        val backupFile = File(cacheDir, "gen-reg.sktb")
        val password = "gen-reg-password".toCharArray()
        val today = LocalDate.of(2026, 4, 10)

        try {
            val repo = LedgerRepository(db)
            val draftStore = DraftStore(db)
            val service = FullLedgerBackupService(appContext(), db, cacheDir)

            repo.createAccount(
                "c_acc",
                Account("acc_cash", "Наличные", AccountKind.CASH, openingMinor = 100_000L, openingOn = LocalDate.of(2026, 4, 1), isPrimary = true),
            )
            repo.recordExpense(
                commandId = "c_op1",
                operationId = "op_1",
                accountId = "acc_cash",
                amountMinor = 10_000L,
                occurredOn = today,
                note = "Исходная",
            )

            // Export generation 1 snapshot (runs on Dispatchers.IO, resumes on JUnit main thread).
            service.exportToFile(backupFile, password, limits = fastLimits)

            // Open an edit form AND a new-draft form BEFORE restore (both capture generation = 1).
            val staleEditVm = OperationEditorViewModel(repo, draftStore, SavedStateHandle()) { today }
            staleEditVm.openForEdit("op_1")
            withTimeout(5_000) { staleEditVm.state.first { it.isReady } }
            assertEquals("100", staleEditVm.state.value.amountRaw)

            val draftHandle = SavedStateHandle()
            val staleNewVm = OperationEditorViewModel(repo, draftStore, draftHandle) { today }
            staleNewVm.openNew("acc_cash", OperationKind.EXPENSE)
            withTimeout(5_000) { staleNewVm.state.first { it.isReady } }
            staleNewVm.onAmountChange("55")
            staleNewVm.onNoteChange("Старый черновик")
            repeat(5) { yield() }
            val oldDraftId = draftHandle.get<String>(OperationEditorViewModel.KEY_DRAFT_ID)!!
            assertNotNull(draftStore.loadDraft(oldDraftId))

            // Perform restore -> generation advances from 1 to 2, drafts & receipts cleared.
            val preview = service.prepareRestorePreview(backupFile, password, limits = fastLimits)
            val restoreRes = service.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(2L, restoreRes.newGeneration)
            assertNull(draftStore.loadDraft(oldDraftId))

            val stateRightAfterRestore = captureFullState(db)

            // 1. Stale edit form from generation 1 tries to submit -> rejected, DB untouched!
            staleEditVm.onAmountChange("999")
            staleEditVm.submit()
            withTimeout(5_000) { staleEditVm.state.first { !it.isSaving && it.conflict is EditorConflict.GenerationMismatch } }
            assertNull(staleEditVm.state.value.savedOperationId)
            assertTrue(staleEditVm.state.value.conflict is EditorConflict.GenerationMismatch)
            assertEquals(stateRightAfterRestore, captureFullState(db))

            // 2. Stale edit form tries to cancel operation -> rejected, DB untouched!
            staleEditVm.cancelEditingOperation()
            withTimeout(5_000) { staleEditVm.state.first { !it.isSaving && it.conflict is EditorConflict.GenerationMismatch } }
            assertFalse(db.operationDao().getById("op_1")!!.cancelled)
            assertEquals(stateRightAfterRestore, captureFullState(db))

            // 3. Stale new-draft form from generation 1 tries to submit -> rejected, DB untouched!
            staleNewVm.submit()
            withTimeout(5_000) { staleNewVm.state.first { !it.isSaving && it.conflict is EditorConflict.GenerationMismatch } }
            assertNull(staleNewVm.state.value.savedOperationId)
            assertTrue(staleNewVm.state.value.conflict is EditorConflict.GenerationMismatch)
            assertEquals(stateRightAfterRestore, captureFullState(db))

            // 4. Stale DraftStore.saveDraft with old generation = 1 returns false and does not persist.
            val staleSaved = draftStore.saveDraft(
                DraftEntity(
                    id = oldDraftId,
                    kind = OperationKind.EXPENSE.name,
                    amountRaw = "55",
                    accountId = "acc_cash",
                    targetAccountId = null,
                    categoryId = null,
                    occurredOn = today.toString(),
                    note = "Не должен сохраниться",
                    feeRaw = "",
                    updatedAtEpochMs = 9999L,
                ),
                expectedGeneration = 1L,
            )
            assertFalse(staleSaved)
            assertNull(draftStore.loadDraft(oldDraftId))

            // 5. Deferred repository commands with old expectedGeneration = 1 are rejected!
            assertGenerationMismatch {
                repo.recordExpense("cmd_old_1", "op_old_1", accountId = "acc_cash", amountMinor = 1_000L, occurredOn = today, expectedGeneration = 1L)
            }
            assertGenerationMismatch {
                repo.editOperation("cmd_old_2", "op_1", expectedVersion = 1L, expectedGeneration = 1L, newAmountMinor = 2_000L)
            }
            assertGenerationMismatch {
                repo.cancelOperation("cmd_old_3", "op_1", expectedVersion = 1L, expectedGeneration = 1L)
            }
            assertGenerationMismatch {
                repo.updateViewSettings(recentLimit = 30, expectedGeneration = 1L)
            }
            assertGenerationMismatch {
                repo.resetHomeViewSettings(expectedGeneration = 1L)
            }
            assertEquals(stateRightAfterRestore, captureFullState(db))

            // 6. In NEW generation (2): same commandId with same payload is idempotent; different payload conflicts!
            val firstOutcome = repo.recordExpense(
                commandId = "cmd_gen2_same",
                operationId = "op_gen2_1",
                accountId = "acc_cash",
                amountMinor = 3_500L,
                occurredOn = today,
                note = "Покупка в новом поколении",
                expectedGeneration = 2L,
            )
            assertFalse(firstOutcome.replayed)
            assertEquals(2L, firstOutcome.generation)

            val replayOutcome = repo.recordExpense(
                commandId = "cmd_gen2_same",
                operationId = "op_gen2_1",
                accountId = "acc_cash",
                amountMinor = 3_500L,
                occurredOn = today,
                note = "Покупка в новом поколении",
                expectedGeneration = 2L,
            )
            assertTrue(replayOutcome.replayed)
            assertEquals(firstOutcome.resultId, replayOutcome.resultId)
            assertEquals(2, db.operationDao().getAll().size)

            try {
                repo.recordExpense(
                    commandId = "cmd_gen2_same",
                    operationId = "op_gen2_1",
                    accountId = "acc_cash",
                    amountMinor = 9_900L, // changed payload!
                    occurredOn = today,
                    note = "Другой payload",
                    expectedGeneration = 2L,
                )
                fail("Expected CommandConflictException for same commandId with different payload")
            } catch (_: CommandConflictException) {
                // expected
            }
            assertEquals(2, db.operationDao().getAll().size)
        } finally {
            db.close()
            cacheDir.deleteRecursively()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun t14MbankImportReplaysIdenticalXlsxAfterRestoreWithoutReceiptOrExtraBatch() = runTest {
        val source = newInMemoryDb()
        val target = newInMemoryDb()
        val cache = newTempCacheDir("statement-transfer-cache-")
        val safety = newTempCacheDir("statement-transfer-safety-")
        val password = "synthetic-transfer".toCharArray()
        val file = File(cache, "statement.sktb")
        try {
            LedgerRepository(source).createAccount("open", Account("test", "MBANK", AccountKind.MBANK,
                openingMinor = 10_000L, openingOn = LocalDate.of(2026, 4, 1)))
            val sheet = SpecSheet("Выписка", listOf(
                listOf(Str("Выписка по счёту"), Str("MBANK TEST"), Str("Валюта: KGS")),
                listOf(Str("Входящий остаток"), Str("100,00")),
                listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция"), Str("ID")),
                listOf(Str("02.04.2026"), Str("Тулпар"), Str("17,00"), Empty, Str("Оплата проезда"), Str("000123")),
                listOf(Str("03.04.2026"), Str("Клиент"), Empty, Str("50,02"), Str("Пополнение"), Str("000124")),
                listOf(Str("Исходящий остаток"), Str("133,02")),
            ))
            val bytes = SyntheticSpreadsheetBuilder.buildXlsx(listOf(sheet))
            val service = MbankImportService(source)
            val before = captureFullState(source)
            val preview = service.preview("test") { bytes.inputStream() }
            assertEquals(before, captureFullState(source))
            val selected = preview.rows.mapIndexed { index, line ->
                val kind = if (index == 0) OperationKind.EXPENSE else OperationKind.INCOME
                index to line.options.single { it.decision == ImportRowDecision.NEW && it.kind == kind }
            }.toMap()
            val imported = service.confirm(preview, selected, true, true) { bytes.inputStream() }
            assertEquals(2, imported.createdOperationsCount)
            val expected = captureFullState(source)
            assertEquals(1, expected.importBatches.size)
            assertEquals(2, expected.allocations.size)
            assertEquals(setOf("000123", "000124"), expected.importRows.map { it.bankId }.toSet())
            val exported = FullLedgerBackupService(appContext(), source, cache, safety)
                .exportToFile(file, password, fastLimits)
            assertEquals(13_302L, exported.totals.activeAccountsBalanceMinor)

            val restore = FullLedgerBackupService(appContext(), target, cache, safety)
            restore.confirmRestore(restore.prepareRestorePreview(file, password, fastLimits), password, fastLimits)
            assertEquals(expected, captureFullState(target))
            assertEquals(0, countRows(target, "receipts"))
            val meta = target.datasetDao().get()!!
            val restarted = MbankImportService(target)
            val repeat = restarted.preview("test") { bytes.inputStream() }
            val summary = repeat.summary(emptyMap())
            assertEquals(2, summary.duplicates)
            assertEquals(0, summary.created)
            assertEquals(0L, summary.deltaMinor)
            val replay = restarted.confirm(repeat, emptyMap(), true, true) { bytes.inputStream() }
            assertEquals(0, replay.createdOperationsCount)
            assertEquals(meta, target.datasetDao().get())
            assertEquals(expected, captureFullState(target))
            assertEquals(0, countRows(target, "receipts"))
        } finally {
            source.close()
            target.close()
            cache.deleteRecursively()
            safety.deleteRecursively()
        }
    }

    @Test
    fun incompleteImportGraphIsRejectedEvenWithMatchingGlobalCountsAndValidEncryption() = runTest {
        val db = newInMemoryDb()
        val cache = newTempCacheDir("import-validation-")
        val password = "synthetic-import-check".toCharArray()
        val file = File(cache, "initial.sktb")
        try {
            populateRichLedger(db)
            val service = FullLedgerBackupService(appContext(), db, cache)
            service.exportToFile(file, password, fastLimits)
            val initial = service.prepareRestorePreview(file, password, fastLimits).snapshot
            val before = captureFullState(db)
            val row = initial.importRows.first()
            val reduced = initial.allocations.filterNot { it.rowId == row.id }
            assertTrue(reduced.size < initial.allocations.size)
            val unlinked = initial.copy(
                allocations = reduced,
                counts = initial.counts.copy(allocations = reduced.size),
            )
            val missingRow = unlinked.copy(
                importRows = initial.importRows.drop(1),
                counts = unlinked.counts.copy(importRows = initial.importRows.size - 1),
            )
            val badTotals = initial.copy(importBatches = initial.importBatches.map {
                it.copy(computedDebitMinor = it.computedDebitMinor + 1L)
            })
            val badCheck = initial.copy(reconciliations = initial.reconciliations.map {
                it.copy(accountId = "acc_cash")
            })
            val skippedWithLinks = initial.copy(importRows = initial.importRows.map {
                it.copy(decision = ImportRowDecision.SKIPPED.name)
            })
            for (invalid in listOf(unlinked, missingRow, badTotals, badCheck, skippedWithLinks)) {
                val plain = ByteArrayOutputStream().also { FullLedgerSnapshotCodec.encode(invalid, it) }
                val encoded = ByteArrayOutputStream()
                BackupContainer.encrypt(plain.toByteArray().inputStream(), plain.size().toLong(),
                    encoded, password, limits = fastLimits)
                assertBackupFails(BackupErrorCode.INVALID_FORMAT) {
                    service.prepareRestorePreview(encoded.toByteArray().inputStream(), password, fastLimits)
                }
                assertEquals(before, captureFullState(db))
            }
        } finally {
            db.close()
            cache.deleteRecursively()
        }
    }

    @Test
    fun bankIdAndAllocationsSurviveRestoreAndReimportWithoutReceiptsCreatesZeroDuplicates() = runTest {
        val srcDb = newInMemoryDb()
        val restoredDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-bankid-")
        val backupFile = File(cacheDir, "bankid.sktb")
        val password = "bankid-password-2026".toCharArray()
        val d1 = LocalDate.of(2026, 4, 1)
        val d2 = LocalDate.of(2026, 4, 2)

        try {
            val srcRepo = LedgerRepository(srcDb)
            srcRepo.createAccount("c1", Account("acc_mbank", "MBANK", AccountKind.MBANK, openingMinor = 100_000L, openingOn = d1))
            srcRepo.createCategory("c2", Category("cat_coffee", "Кофе", CategoryKind.EXPENSE))

            srcRepo.recordExpense(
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

            val m1 = srcRepo.getDatasetMeta()
            val imp1 = srcRepo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_imp_orig",
                    batchId = "batch_orig",
                    reconciliationId = "rec_orig",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d2,
                    fileFingerprint = "sha256:t14-repeat",
                    parserVersion = 1,
                    statementOpeningMinor = 100_000L,
                    statementClosingMinor = 70_000L,
                    expectedGeneration = m1.generation,
                    expectedRevision = m1.revision,
                    rows = listOf(
                        ImportRowSpec(
                            rowId = "orig_r1",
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
                            rowId = "orig_r2",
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
            assertEquals(1, imp1.createdOperationsCount)
            assertEquals(ReconciliationStatus.RECONCILED, imp1.reconciliation.status)

            // Export and restore into clean DB (which will have ZERO receipts!).
            FullLedgerBackupService(appContext(), srcDb, cacheDir)
                .exportToFile(backupFile, password, limits = fastLimits)

            val restoredService = FullLedgerBackupService(appContext(), restoredDb, cacheDir)
            val preview = restoredService.prepareRestorePreview(backupFile, password, limits = fastLimits)
            restoredService.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)

            assertEquals("Receipts must be empty after restore", 0, countRows(restoredDb, "receipts"))
            val restoredRows = restoredDb.importDao().getAllRows()
            assertEquals(setOf("000101", "000102"), restoredRows.map { it.bankId }.toSet())
            assertEquals(2, restoredDb.importDao().getAllAllocations().size)

            // Re-import the exact same statement AFTER restore (new commandId, new batchId, decision=NEW, no receipts!).
            val restoredRepo = LedgerRepository(restoredDb)
            val mAfter = restoredRepo.getDatasetMeta()
            val repeatOutcome = restoredRepo.commitStatementImport(
                StatementImportCommand(
                    commandId = "cmd_imp_after_restore",
                    batchId = "batch_after_restore",
                    reconciliationId = "rec_after_restore",
                    accountId = "acc_mbank",
                    periodStart = d1,
                    periodEnd = d2,
                    fileFingerprint = "sha256:t14-repeat",
                    parserVersion = 1,
                    statementOpeningMinor = 100_000L,
                    statementClosingMinor = 70_000L,
                    expectedGeneration = mAfter.generation,
                    expectedRevision = mAfter.revision,
                    rows = listOf(
                        ImportRowSpec("rep_r1", "Выписка", 0, 3, d2, d2, "000101", signedMinor = -15_000L, description = "Кофейня", decision = ImportRowDecision.NEW),
                        ImportRowSpec("rep_r2", "Выписка", 0, 4, d2, d2, "000102", signedMinor = -15_000L, description = "Кофейня #2", decision = ImportRowDecision.NEW),
                    ),
                ),
            )
            assertEquals(0, repeatOutcome.createdOperationsCount)
            assertEquals(ReconciliationStatus.RECONCILED, repeatOutcome.reconciliation.status)
            assertEquals(2, restoredDb.operationDao().getAll().size)

            val accountsById = restoredDb.accountDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val opsById = restoredDb.operationDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val postings = restoredDb.postingDao().getAll().map { it.toDomain() }
            assertEquals(30_000L, LedgerCalculator.periodSummary(accountsById, opsById, postings, d1, d2).netExpenseMinor)
            assertEquals("Утренний латте", restoredDb.operationDao().getById("op_manual_150")?.note)
        } finally {
            srcDb.close()
            restoredDb.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun p1PersistentSafetyBackupAllowsRollbackExportAndDeleteWithoutLeakingSecrets() = runTest {
        val srcDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-p1-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-p1-safety-")
        val backupFile = File(cacheDir, "incoming.sktb")
        val password = "P1-Rollback-Password-2026!".toCharArray()

        try {
            populateRichLedger(srcDb)
            FullLedgerBackupService(appContext(), srcDb, cacheDir, safetyDir)
                .exportToFile(backupFile, password, limits = fastLimits)

            // Seed liveDb with distinct pre-restore state.
            val liveRepo = LedgerRepository(liveDb)
            liveRepo.createAccount(
                "live_c1",
                Account("live_acc", "Личный до восстановления", AccountKind.MBANK, openingMinor = 333_300L, openingOn = LocalDate.of(2026, 4, 1), isPrimary = true),
            )
            liveRepo.recordExpense(
                commandId = "live_c2",
                operationId = "live_op_1",
                accountId = "live_acc",
                amountMinor = 12_300L,
                occurredOn = LocalDate.of(2026, 4, 9),
                note = "Секретная заметка до отката",
            )
            val preRestoreState = captureFullState(liveDb)

            val service = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            assertNull(service.getLatestSafetyBackup())

            val preview = service.prepareRestorePreview(backupFile, password, limits = fastLimits)
            val restoreRes = service.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)

            // Safety backup MUST persist after successful restore!
            val safetyInfo = service.getLatestSafetyBackup()
            assertNotNull(safetyInfo)
            assertNotNull(restoreRes.safetyBackup)
            assertTrue(safetyInfo!!.file.exists() && safetyInfo.file.length() > BackupContainer.HEADER_BYTES)
            assertEquals(1, safetyInfo.counts.accounts)
            assertEquals(1, safetyInfo.counts.operations)
            assertEquals(321_000L, safetyInfo.totals.activeAccountsBalanceMinor)

            // Metadata file must NOT leak password or operation details.
            val metaFile = File(safetyDir, "latest-safety-backup.meta.json")
            assertTrue(metaFile.exists())
            val metaText = metaFile.readText(StandardCharsets.UTF_8)
            assertFalse("Meta must not leak password", metaText.contains("P1-Rollback-Password-2026!"))
            assertFalse("Meta must not leak operation note", metaText.contains("Секретная заметка до отката"))

            // Export safety backup to SAF stream produces exact encrypted bytes.
            val exportedStream = ByteArrayOutputStream()
            val exportedBytes = service.exportSafetyBackupToStream(exportedStream)
            assertEquals(safetyInfo.file.length(), exportedBytes)
            assertTrue(safetyInfo.file.readBytes().contentEquals(exportedStream.toByteArray()))

            // Full rollback using the saved safety backup restores pre-restore state bit-for-bit!
            val rollbackPreview = service.prepareRestorePreview(safetyInfo.file, password, limits = fastLimits)
            val rollbackRes = service.confirmRestore(rollbackPreview, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(restoreRes.newGeneration + 1L, rollbackRes.newGeneration)
            assertEquals(preRestoreState, captureFullState(liveDb))

            // Explicit delete removes safety backup cleanly.
            assertTrue(service.deleteLatestSafetyBackup())
            assertNull(service.getLatestSafetyBackup())
        } finally {
            srcDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    @Test
    fun p2ApplyingRestoreIsNonCancellableAndExportToStreamWritesZeroBytesOnCancel() = runTest {
        val srcDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-p2-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-p2-safety-")
        val backupFile = File(cacheDir, "p2.sktb")
        val password = "P2-Cancel-Password-2026".toCharArray()

        try {
            // Verify isCancellable contract on all phases.
            assertFalse(BackupProgressPhase.APPLYING_RESTORE.isCancellable)
            assertFalse(BackupProgressPhase.COMPLETED.isCancellable)
            assertTrue(BackupProgressPhase.READING_DATABASE.isCancellable)
            assertTrue(BackupProgressPhase.SERIALIZING.isCancellable)
            assertTrue(BackupProgressPhase.ENCRYPTING.isCancellable)
            assertTrue(BackupProgressPhase.DECRYPTING.isCancellable)
            assertTrue(BackupProgressPhase.PARSING.isCancellable)
            assertTrue(BackupProgressPhase.VERIFYING_TEMP_DB.isCancellable)
            assertTrue(BackupProgressPhase.CREATING_SAFETY_BACKUP.isCancellable)

            populateRichLedger(srcDb)
            val srcState = captureFullState(srcDb)
            val srcService = FullLedgerBackupService(appContext(), srcDb, cacheDir, safetyDir)

            // 1. Cancel exportToStream during ENCRYPTING -> 0 bytes written to outputStream, temp files cleaned.
            val sink = ByteArrayOutputStream()
            var cancelExport = false
            try {
                srcService.exportToStream(
                    outputStream = sink,
                    password = password,
                    limits = fastLimits,
                    onProgress = { if (it.phase == BackupProgressPhase.ENCRYPTING) cancelExport = true },
                    isCancelled = { cancelExport },
                )
                fail("Expected CancellationException when cancelling exportToStream during ENCRYPTING")
            } catch (_: CancellationException) {
                // expected
            }
            assertEquals("Cancelled exportToStream must not write partial bytes to SAF stream", 0, sink.size())
            assertTrue("Cache dir must have no leftover export temp files", cacheDir.listFiles().orEmpty().isEmpty())

            // Export valid backup for restore test.
            srcService.exportToFile(backupFile, password, limits = fastLimits)

            // 2. Flip isCancelled=true ONLY once APPLYING_RESTORE starts -> transaction completes & returns RestoreResult!
            val liveService = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            val preview = liveService.prepareRestorePreview(backupFile, password, limits = fastLimits)
            var cancelLate = false
            val res = liveService.confirmRestore(
                preview = preview,
                safetyBackupPassword = password,
                limits = fastLimits,
                onProgress = { if (it.phase == BackupProgressPhase.APPLYING_RESTORE) cancelLate = true },
                isCancelled = { cancelLate },
            )
            assertTrue(cancelLate)
            assertEquals(2L, res.newGeneration)
            assertEquals(srcState, captureFullState(liveDb))
        } finally {
            srcDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    @Test
    fun p1FailedRollbackPreservesPreviousLatestSafetyBackupAndDeletesPending() = runTest {
        val novDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-p1-rb-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-p1-rb-safety-")
        val novBackupFile = File(cacheDir, "november.sktb")
        val password = "P1-Rollback-Fail-Pass!".toCharArray()

        try {
            // Prepare November backup.
            populateRichLedger(novDb)
            FullLedgerBackupService(appContext(), novDb, cacheDir, safetyDir)
                .exportToFile(novBackupFile, password, limits = fastLimits)

            // Live DB starts with December data.
            val liveRepo = LedgerRepository(liveDb)
            liveRepo.createAccount(
                "dec_acc",
                Account("dec_acc", "Декабрь", AccountKind.MBANK, openingMinor = 900_000L, openingOn = LocalDate.of(2026, 12, 1), isPrimary = true),
            )
            liveRepo.recordExpense(
                commandId = "dec_op",
                operationId = "dec_op",
                accountId = "dec_acc",
                amountMinor = 50_000L,
                occurredOn = LocalDate.of(2026, 12, 5),
                note = "Декабрьская покупка",
            )
            val decState = captureFullState(liveDb)

            // Restore November -> December becomes latest-safety-backup.
            val service = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            val novPreview = service.prepareRestorePreview(novBackupFile, password, limits = fastLimits)
            service.confirmRestore(novPreview, safetyBackupPassword = password, limits = fastLimits)

            val decSafety = service.getLatestSafetyBackup()!!
            assertEquals(850_000L, decSafety.totals.activeAccountsBalanceMinor)
            val decSafetyBytesBefore = decSafety.file.readBytes()

            // Start rollback to December, but mutate live DB right when APPLYING_RESTORE starts
            // (AFTER pending-safety-* was created & verified, BEFORE Room transaction commits).
            val rollbackPreview = service.prepareRestorePreview(decSafety.file, password, limits = fastLimits)
            var mutatedDuringApply = false
            try {
                service.confirmRestore(
                    preview = rollbackPreview,
                    safetyBackupPassword = password,
                    limits = fastLimits,
                    onProgress = { progress ->
                        if (progress.phase == BackupProgressPhase.APPLYING_RESTORE && !mutatedDuringApply) {
                            mutatedDuringApply = true
                            liveDb.openHelper.writableDatabase.execSQL(
                                "UPDATE datasets SET revision = revision + 1 WHERE id = 1",
                            )
                        }
                    },
                )
                fail("Expected StaleRevisionException when live DB mutated before commit")
            } catch (_: StaleRevisionException) {
                // expected
            }
            assertTrue(mutatedDuringApply)

            // Previous latest-safety-backup (December) MUST remain completely intact, and pending-safety-* deleted!
            val safetyAfterFailure = service.getLatestSafetyBackup()!!
            assertEquals(850_000L, safetyAfterFailure.totals.activeAccountsBalanceMinor)
            assertTrue(decSafetyBytesBefore.contentEquals(safetyAfterFailure.file.readBytes()))
            val pendingFiles = safetyDir.listFiles()?.filter { it.name.startsWith("pending-safety-") }.orEmpty()
            assertTrue("All pending-safety-* files must be deleted on failure: $pendingFiles", pendingFiles.isEmpty())

            // And a fresh rollback using the preserved December safety backup STILL succeeds!
            val freshRollbackPreview = service.prepareRestorePreview(safetyAfterFailure.file, password, limits = fastLimits)
            service.confirmRestore(freshRollbackPreview, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(decState, captureFullState(liveDb))
        } finally {
            novDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    @Test
    fun restoreDecisionKeepsRoomSafetyAndViewModelInSync() = runBlocking {
        Dispatchers.setMain(coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
        val source = newInMemoryDb(direct = true)
        val live = newInMemoryDb(direct = true)
        val cache = newTempCacheDir("restore-decision-")
        val safety = newTempCacheDir("restore-decision-safety-")
        val incoming = File(cache, "incoming.sktb")
        val password = "synthetic-restore-test".toCharArray()
        class Barrier {
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            fun pause() {
                entered.complete(Unit)
                check(release.await(20, TimeUnit.SECONDS))
            }
        }
        val staged = Barrier()
        val hashing = Barrier()
        val deciding = Barrier()
        val applying = Barrier()
        try {
            populateRichLedger(source)
            val expected = captureFullState(source)
            FullLedgerBackupService(appContext(), source, cache, safety)
                .exportToFile(incoming, password, limits = fastLimits)
            val seed = FullLedgerBackupService(appContext(), live, cache, safety)
            val repo = LedgerRepository(live)
            repo.createAccount("seed", Account("old", "До", AccountKind.CASH,
                openingMinor = 9900L, openingOn = LocalDate.of(2026, 4, 1)))
            seed.confirmRestore(seed.prepareRestorePreview(incoming, password, limits = fastLimits),
                password, limits = fastLimits)
            val previous = safety.listFiles()!!.associate { it.name to it.readBytes() }
            assertTrue(previous.size >= 2)
            repo.recordIncome(commandId = "before", operationId = "extra", accountId = "acc_mbank",
                amountMinor = 8800L, occurredOn = LocalDate.of(2026, 4, 10), note = "До замены")
            val draft = DraftEntity(id = "keep", kind = OperationKind.EXPENSE.name, amountRaw = "17",
                accountId = "acc_mbank", targetAccountId = null, categoryId = null, occurredOn = "2026-04-10",
                note = "Черновик", feeRaw = "", updatedAtEpochMs = 5000L)
            live.draftDao().upsert(draft)
            val before = captureFullState(live)
            val dataset = live.datasetDao().get()!!
            val receipts = countRows(live, "receipts")
            assertTrue(receipts > 0)

            val service = FullLedgerBackupService(appContext(), live, cache, safety,
                beforeApplyRestoreHook = staged::pause,
                onSafetyHashChunk = hashing::pause,
                beforeRestoreDecision = deciding::pause,
                afterRestoreDecision = applying::pause)
            val vm = BackupViewModel(service, { null }, { incoming.inputStream() }, { incoming.name })
            vm.onRestoreFileSelected(Uri.parse("content://test/restore.sktb"))
            vm.onRestorePasswordChange(String(password))
            vm.startRestorePreview()
            withTimeout(30_000) { vm.state.first { !it.isBusy && it.restorePreview != null } }

            // Retry the same preview. Previously released barriers remain open.
            for (barrier in listOf(staged, hashing, deciding)) {
                vm.confirmRestore()
                withTimeout(30_000) { barrier.entered.await() }
                assertTrue(vm.state.value.canCancelActiveOperation)
                assertTrue(vm.cancelActiveOperation())
                assertFalse(vm.state.value.canCancelActiveOperation)
                barrier.release.countDown()
                val cancelled = withTimeout(30_000) { vm.state.first { !it.isBusy } }
                assertTrue(cancelled.statusMessage.orEmpty().contains("не изменены"))
                assertNull(cancelled.lastRestoreResult)
                assertEquals(dataset, live.datasetDao().get())
                assertEquals(before, captureFullState(live))
                assertEquals(draft, live.draftDao().getById("keep"))
                assertEquals(receipts, countRows(live, "receipts"))
                assertEquals(previous.keys, safety.list()!!.toSet())
                previous.forEach { (name, bytes) -> assertTrue(bytes.contentEquals(File(safety, name).readBytes())) }
            }

            vm.confirmRestore()
            withTimeout(30_000) { applying.entered.await() }
            assertFalse(vm.state.value.canCancelActiveOperation)
            assertFalse(vm.cancelActiveOperation())
            assertFalse(vm.onScreenClosed())
            vm.confirmRestore()
            assertEquals(BackupProgressPhase.APPLYING_RESTORE, vm.state.value.progress?.phase)
            vm.viewModelScope.coroutineContext.cancelChildren()
            applying.release.countDown()
            val result = withTimeout(30_000) { vm.state.first { !it.isBusy } }
            assertTrue(result.statusMessage.orEmpty().contains("успешно восстановлены"))
            assertNull(result.errorMessage)
            assertEquals(dataset.generation + 1L, result.lastRestoreResult!!.newGeneration)
            assertEquals(dataset.generation + 1L, live.datasetDao().get()!!.generation)
            assertEquals(expected, captureFullState(live))
            assertNull(live.draftDao().getById("keep"))
            assertEquals(0, countRows(live, "receipts"))
            val rollback = service.prepareRestorePreview(result.latestSafetyBackup!!.file, password, limits = fastLimits)
            seed.confirmRestore(rollback, password, limits = fastLimits)
            assertEquals(before, captureFullState(live))
        } finally {
            listOf(staged, hashing, deciding, applying).forEach { it.release.countDown() }
            live.close()
            source.close()
            cache.deleteRecursively()
            safety.deleteRecursively()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun p2RealJobCancelDuringApplyingRestoreStillCompletesAndReturnsRestoreResult() = runBlocking {
        val srcDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-p2-job-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-p2-job-safety-")
        val backupFile = File(cacheDir, "p2-job.sktb")
        val password = "P2-JobCancel-Password!".toCharArray()

        try {
            populateRichLedger(srcDb)
            val srcState = captureFullState(srcDb)
            FullLedgerBackupService(appContext(), srcDb, cacheDir, safetyDir)
                .exportToFile(backupFile, password, limits = fastLimits)

            val liveService = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            val preview = liveService.prepareRestorePreview(backupFile, password, limits = fastLimits)

            var result: RestoreResult? = null
            var thrown: Throwable? = null
            var cancelTriggered = false
            lateinit var job: Job
            job = launch {
                try {
                    result = liveService.confirmRestore(
                        preview = preview,
                        safetyBackupPassword = password,
                        limits = fastLimits,
                        onProgress = { progress ->
                            if (progress.phase == BackupProgressPhase.APPLYING_RESTORE && !cancelTriggered) {
                                cancelTriggered = true
                                job.cancel()
                            }
                        },
                    )
                } catch (t: Throwable) {
                    thrown = t
                }
            }
            job.join()

            assertTrue("job.cancel() must have fired during APPLYING_RESTORE", cancelTriggered)
            assertNull("confirmRestore must NOT throw CancellationException once APPLYING_RESTORE began: $thrown", thrown)
            assertNotNull("confirmRestore must return RestoreResult", result)
            assertEquals(2L, result!!.newGeneration)
            assertEquals(srcState, captureFullState(liveDb))
            assertNotNull("Safety backup must be promoted after commit", liveService.getLatestSafetyBackup())
        } finally {
            srcDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    @Test
    fun providerCloseFailureAndReadDenialDoNotReportBackupSuccessOrExposeDetails() = runBlocking {
        Dispatchers.setMain(coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
        val db = newInMemoryDb(direct = true)
        val cache = newTempCacheDir("saf-error-cache-")
        val safety = newTempCacheDir("saf-error-safety-")
        val uri = Uri.parse("content://synthetic/test.sktb")
        val output = object : ByteArrayOutputStream() {
            override fun close() {
                throw IOException("private-provider-detail")
            }
        }
        try {
            LedgerRepository(db).createAccount("open", Account("a", "Касса", AccountKind.CASH,
                openingMinor = 100L, openingOn = LocalDate.of(2026, 4, 1)))
            val before = captureFullState(db)
            val vm = BackupViewModel(
                backupService = FullLedgerBackupService(appContext(), db, cache, safety),
                openOutputStream = { output },
                openInputStream = { throw SecurityException("private-provider-detail") },
                resolveDisplayName = { throw SecurityException("private-provider-detail") },
                deleteDocument = { throw IOException("private-provider-detail") },
            )
            vm.onExportPasswordChange("synthetic-close")
            vm.onExportPasswordConfirmChange("synthetic-close")
            vm.startExport(uri)
            val failed = withTimeout(30_000) { vm.state.first { !it.isBusy } }
            assertTrue(output.size() > 0)
            assertNull(failed.statusMessage)
            assertNull(failed.lastExportResult)
            assertTrue(failed.errorMessage.orEmpty().contains("вручную"))
            assertFalse(failed.errorMessage.orEmpty().contains("private-provider-detail"))
            assertTrue(failed.exportPassword.isEmpty() && failed.exportPasswordConfirm.isEmpty())
            vm.onRestoreFileSelected(uri)
            vm.onRestorePasswordChange("synthetic-close")
            vm.startRestorePreview()
            val denied = withTimeout(15_000) { vm.state.first { !it.isBusy } }
            assertNull(denied.restorePreview)
            assertNull(denied.statusMessage)
            assertNotNull(denied.errorMessage)
            assertFalse(denied.errorMessage.orEmpty().contains("private-provider-detail"))
            assertTrue(denied.restorePassword.isEmpty())
            assertEquals(before, captureFullState(db))
        } finally {
            db.close()
            cache.deleteRecursively()
            safety.deleteRecursively()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun p2SafDeleteWarningDistinguishesDeletedTrueAndFalse() {
        val cancelDeleted = BackupViewModel.formatExportCancelledMessage(deletedIncompleteFile = true)
        assertTrue(cancelDeleted.contains("удалён"))
        assertFalse(cancelDeleted.contains("вручную"))

        val cancelNotDeleted = BackupViewModel.formatExportCancelledMessage(deletedIncompleteFile = false)
        assertTrue(cancelNotDeleted.contains("Android не позволил удалить незавершённый файл"))
        assertTrue(cancelNotDeleted.contains("вручную"))

        val safetyCancelNotDeleted = BackupViewModel.formatExportCancelledMessage(
            deletedIncompleteFile = false,
            isSafetyBackup = true,
        )
        assertTrue(safetyCancelNotDeleted.contains("Android не позволил удалить незавершённый файл"))

        val errorDeleted = BackupViewModel.formatExportErrorMessage("Ошибка записи", deletedIncompleteFile = true)
        assertTrue(errorDeleted.contains("Ошибка записи"))
        assertTrue(errorDeleted.contains("удалён"))
        assertFalse(errorDeleted.contains("вручную"))

        val errorNotDeleted = BackupViewModel.formatExportErrorMessage("Ошибка записи", deletedIncompleteFile = false)
        assertTrue(errorNotDeleted.contains("Ошибка записи"))
        assertTrue(errorNotDeleted.contains("Android не позволил удалить незавершённый файл"))
        assertTrue(errorNotDeleted.contains("вручную"))
    }

    @Test
    fun p3CleanupOrphanedTempFilesDeletesStaleCacheAndPreservesSafetyBackup() = runTest {
        val db = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-p3-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-p3-safety-")
        val outFile = File(cacheDir, "active-export.sktb")
        val password = "P3-Sync-Password-2026".toCharArray()

        try {
            populateRichLedger(db)
            val orphans = listOf(
                File(cacheDir, "sakuta-backup-orphan.tmp"),
                File(cacheDir, "sakuta-restore-orphan.tmp"),
                File(cacheDir, "sakuta-temp-verify-orphan.db"),
                File(cacheDir, "sakuta-temp-verify-orphan.db-wal"),
                File(cacheDir, "sakuta-temp-verify-orphan.db-shm"),
                File(cacheDir, "sakuta-export-plain-orphan.tmp"),
                File(cacheDir, "sakuta-safety-staging-orphan.tmp"),
            ).onEach { it.writeText("orphan") }
            val unrelated = File(cacheDir, "other-app-cache.txt").apply { writeText("keep") }
            val safetyFile = File(safetyDir, "latest-safety-backup.sktb").apply { writeText("keep-safety") }
            val safetyMeta = File(safetyDir, "latest-safety-backup.meta.json").apply { writeText("{}") }

            val service = FullLedgerBackupService(appContext(), db, cacheDir, safetyDir)

            // 1. While an operation is actively running, cleanupOrphanedTempFiles() MUST skip safely (return false).
            var cleanupDuringActive: Boolean? = null
            service.exportToFile(
                destinationFile = outFile,
                password = password,
                limits = fastLimits,
                onProgress = { progress ->
                    if (progress.phase == BackupProgressPhase.ENCRYPTING && cleanupDuringActive == null) {
                        cleanupDuringActive = service.cleanupOrphanedTempFiles()
                    }
                },
            )
            assertEquals("Cleanup must be skipped while active temp operation is in progress", false, cleanupDuringActive)
            assertTrue("Orphans were not touched while active op was running", orphans.first().exists())

            // 2. Once idle, cleanupOrphanedTempFiles() returns true, deletes all orphans, and preserves unrelated + safetyDir.
            assertTrue(service.cleanupOrphanedTempFiles())
            for (orphan in orphans) {
                assertFalse("Orphan should be deleted: ${orphan.name}", orphan.exists())
            }
            assertTrue("Unrelated cache file must remain", unrelated.exists())
            assertTrue("Safety backup file must remain", safetyFile.exists())
            assertTrue("Safety backup meta must remain", safetyMeta.exists())
        } finally {
            db.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    @Test
    fun promotionFailureBeforeFirstRenameReportsPartialSuccessPreservesPendingAndRecoversOnRestart() = runTest {
        val srcDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-fail1-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-fail1-safety-")
        val backupFile = File(cacheDir, "incoming.sktb")
        val password = "Fail-Before-First-Rename!".toCharArray()

        try {
            populateRichLedger(srcDb)
            FullLedgerBackupService(appContext(), srcDb, cacheDir, safetyDir)
                .exportToFile(backupFile, password, limits = fastLimits)

            val liveRepo = LedgerRepository(liveDb)
            liveRepo.createAccount(
                "live_c1",
                Account("live_acc", "До сбоя #1", AccountKind.MBANK, openingMinor = 444_000L, openingOn = LocalDate.of(2026, 5, 1), isPrimary = true),
            )
            val preRestoreState = captureFullState(liveDb)

            val failingService = FullLedgerBackupService(
                context = appContext(),
                db = liveDb,
                cacheDir = cacheDir,
                safetyBackupDir = safetyDir,
                fileMover = { src, dst ->
                    throw IOException("Injected failure before first rename: ${src.name} -> ${dst.name}")
                },
            )

            val preview = failingService.prepareRestorePreview(backupFile, password, limits = fastLimits)
            val res = failingService.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)

            // 1. DB restored, promotion reported as PENDING_PROMOTION with explicit warning.
            assertEquals(2L, res.newGeneration)
            assertEquals(SafetyBackupPromotionStatus.PENDING_PROMOTION, res.safetyBackupStatus)
            assertNotNull(res.safetyBackupWarning)
            assertTrue(res.safetyBackupWarning!!.contains("Данные восстановлены"))
            assertNotNull(res.safetyBackup)
            assertTrue(res.safetyBackup!!.isPendingPromotion)
            assertTrue(res.safetyBackup!!.metadataVerified)
            assertTrue(res.safetyBackup!!.file.name.startsWith(FullLedgerBackupService.PENDING_SAFETY_PREFIX))
            assertEquals(444_000L, res.safetyBackup!!.totals.activeAccountsBalanceMinor)

            // 2. Even before restart (and while fileMover still fails), getLatestSafetyBackup() & export work!
            val availableBeforeRestart = failingService.getLatestSafetyBackup()
            assertNotNull(availableBeforeRestart)
            assertEquals(444_000L, availableBeforeRestart!!.totals.activeAccountsBalanceMinor)
            assertTrue(availableBeforeRestart.isPendingPromotion)
            val exported = ByteArrayOutputStream()
            val exportedLen = failingService.exportSafetyBackupToStream(exported)
            assertEquals(availableBeforeRestart.file.length(), exportedLen)
            assertTrue(exportedLen > BackupContainer.HEADER_BYTES)

            // 3. Simulate process restart after Room commit: fresh service with working fileMover.
            val restartedService = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            assertTrue(FullLedgerBackupService.hasPendingSafetyFiles(safetyDir))
            assertTrue(restartedService.recoverPendingSafetyBackups())

            // Pending files promoted cleanly to latest-safety-backup.*; no pending-* left behind.
            assertFalse(FullLedgerBackupService.hasPendingSafetyFiles(safetyDir))
            val recovered = restartedService.getLatestSafetyBackup()
            assertNotNull(recovered)
            assertFalse(recovered!!.isPendingPromotion)
            assertTrue(recovered.metadataVerified)
            assertEquals(FullLedgerBackupService.SAFETY_BACKUP_FILE_NAME, recovered.file.name)
            assertEquals(444_000L, recovered.totals.activeAccountsBalanceMinor)

            // 4. Rollback from recovered safety backup restores exact pre-restore DB state.
            val rbPreview = restartedService.prepareRestorePreview(recovered.file, password, limits = fastLimits)
            restartedService.confirmRestore(rbPreview, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(preRestoreState, captureFullState(liveDb))
        } finally {
            srcDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    @Test
    fun promotionFailureBetweenTwoRenamesKeepsSktbAndMetaConsistentAndRecoversOnRestart() = runTest {
        val backupADb = newInMemoryDb()
        val backupBDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-fail2-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-fail2-safety-")
        val backupAFile = File(cacheDir, "backup-a.sktb")
        val backupBFile = File(cacheDir, "backup-b.sktb")
        val password = "Fail-Between-Two-Renames!".toCharArray()

        try {
            // Backup A
            LedgerRepository(backupADb).createAccount(
                "a_c1",
                Account("acc_a", "Счёт A", AccountKind.CASH, openingMinor = 111_000L, openingOn = LocalDate.of(2026, 1, 1)),
            )
            FullLedgerBackupService(appContext(), backupADb, cacheDir, safetyDir)
                .exportToFile(backupAFile, password, limits = fastLimits)

            // Backup B
            LedgerRepository(backupBDb).createAccount(
                "b_c1",
                Account("acc_b", "Счёт B", AccountKind.MBANK, openingMinor = 222_000L, openingOn = LocalDate.of(2026, 2, 1)),
            )
            FullLedgerBackupService(appContext(), backupBDb, cacheDir, safetyDir)
                .exportToFile(backupBFile, password, limits = fastLimits)

            // Live DB initially holds State 0 (balance 500_000)
            LedgerRepository(liveDb).createAccount(
                "s0_c1",
                Account("acc_0", "Исходный 0", AccountKind.MBANK, openingMinor = 500_000L, openingOn = LocalDate.of(2026, 3, 1)),
            )
            val normalService = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            // First restore (to Backup A) succeeds -> State 0 (500_000) becomes latest-safety-backup.*
            val p1 = normalService.prepareRestorePreview(backupAFile, password, limits = fastLimits)
            normalService.confirmRestore(p1, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(500_000L, normalService.getLatestSafetyBackup()!!.totals.activeAccountsBalanceMinor)

            // Now live DB holds State A (balance 111_000). Capture it before restoring Backup B.
            val stateABeforeSecondRestore = captureFullState(liveDb)

            // Second restore (to Backup B): first rename (.sktb -> latest.sktb) succeeds,
            // second rename (.meta.json -> latest.meta.json) FAILS!
            val failOnMetaRenameService = FullLedgerBackupService(
                context = appContext(),
                db = liveDb,
                cacheDir = cacheDir,
                safetyBackupDir = safetyDir,
                fileMover = { src, dst ->
                    if (dst.name == FullLedgerBackupService.SAFETY_BACKUP_META_FILE_NAME) {
                        throw IOException("Injected failure between .sktb and .meta.json renames")
                    }
                    FullLedgerBackupService.defaultMoveAtomicallyOrReplace(src, dst)
                },
            )
            val p2 = failOnMetaRenameService.prepareRestorePreview(backupBFile, password, limits = fastLimits)
            val res2 = failOnMetaRenameService.confirmRestore(p2, safetyBackupPassword = password, limits = fastLimits)

            // 1. Partial success reported; safetyBackup points to final .sktb paired with State A metadata (111_000, NOT stale 500_000!).
            assertEquals(SafetyBackupPromotionStatus.PENDING_PROMOTION, res2.safetyBackupStatus)
            assertNotNull(res2.safetyBackupWarning)
            assertNotNull(res2.safetyBackup)
            assertEquals(FullLedgerBackupService.SAFETY_BACKUP_FILE_NAME, res2.safetyBackup!!.file.name)
            assertEquals(111_000L, res2.safetyBackup!!.totals.activeAccountsBalanceMinor)
            assertTrue(res2.safetyBackup!!.isPendingPromotion)
            assertTrue(res2.safetyBackup!!.metadataVerified)

            // 2. Even before restart (while meta rename still fails), getLatestSafetyBackup() MUST NOT return stale 500_000 meta!
            val consistentBeforeRestart = failOnMetaRenameService.getLatestSafetyBackup()
            assertNotNull(consistentBeforeRestart)
            assertEquals(111_000L, consistentBeforeRestart!!.totals.activeAccountsBalanceMinor)
            assertTrue(consistentBeforeRestart.isPendingPromotion)

            // 3. Simulate process restart with working fileMover: recovery completes the second rename!
            val restartedService = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            assertTrue(restartedService.recoverPendingSafetyBackups())
            assertFalse(FullLedgerBackupService.hasPendingSafetyFiles(safetyDir))

            val recovered = restartedService.getLatestSafetyBackup()
            assertNotNull(recovered)
            assertFalse(recovered!!.isPendingPromotion)
            assertTrue(recovered.metadataVerified)
            assertEquals(111_000L, recovered.totals.activeAccountsBalanceMinor)

            // 4. Rollback using recovered pair restores exact State A (111_000)!
            val rbPreview = restartedService.prepareRestorePreview(recovered.file, password, limits = fastLimits)
            restartedService.confirmRestore(rbPreview, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(stateABeforeSecondRestore, captureFullState(liveDb))
        } finally {
            backupADb.close()
            backupBDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    @Test
    fun safetyMetaSummaryAndCallerCancellationAreCheckedBeforeReplacingTheLedger() = runBlocking {
        val db = newInMemoryDb(direct = true)
        val cache = newTempCacheDir("meta-check-cache-")
        val safety = newTempCacheDir("meta-check-safety-")
        val password = "synthetic-cancel-meta".toCharArray()
        val file = File(cache, "source.sktb")
        try {
            val repo = LedgerRepository(db)
            val day = LocalDate.of(2026, 4, 1)
            repo.createAccount("open", Account("a", "Касса", AccountKind.CASH,
                openingMinor = 100L, openingOn = day))
            val service = FullLedgerBackupService(appContext(), db, cache, safety)
            service.exportToFile(file, password, fastLimits)
            repo.recordIncome("credit", "op", accountId = "a", amountMinor = 300L, occurredOn = day)
            val preview = service.prepareRestorePreview(file, password, fastLimits)
            val before = captureFullState(db)
            val tamper = FullLedgerBackupService(appContext(), db, cache, safety,
                beforeApplyRestoreHook = {
                    val meta = safety.listFiles()!!.single { it.name.endsWith(".meta.json") }
                    val changed = JSONObject(meta.readText())
                    changed.getJSONObject("totals").put("activeOperationsCount", 0)
                    meta.writeText(changed.toString())
                })
            try {
                tamper.confirmRestore(preview, password, fastLimits)
                fail("A modified active operation count must block restore")
            } catch (_: SafetyBackupFailedException) {
                assertEquals(before, captureFullState(db))
                assertFalse(FullLedgerBackupService.hasPendingSafetyFiles(safety))
            }

            // No UI cancellation flag or CAS. The Job alone cancels just before apply.
            var reached = false
            val job = launch {
                val caller = coroutineContext[Job]!!
                val cancelling = FullLedgerBackupService(appContext(), db, cache, safety,
                    beforeRestoreDecision = {
                        reached = true
                        caller.cancel()
                    })
                cancelling.confirmRestore(preview, password, fastLimits)
            }
            job.join()
            assertTrue(reached && job.isCancelled)
            assertEquals(before, captureFullState(db))
            assertFalse(FullLedgerBackupService.hasPendingSafetyFiles(safety))
            assertEquals(preview.capturedGeneration, db.datasetDao().get()!!.generation)

            val restored = service.confirmRestore(preview, password, fastLimits)
            val latest = restored.safetyBackup!!.file
            val meta = File(safety, FullLedgerBackupService.SAFETY_BACKUP_META_FILE_NAME)
            val legacy = JSONObject(meta.readText()).apply { remove("sktbSha256") }
            meta.writeText(legacy.toString())
            val fallback = service.getLatestSafetyBackup()!!
            assertFalse(fallback.metadataVerified)
            assertEquals(latest, fallback.file)
            assertEquals(1, service.prepareRestorePreview(latest, password, fastLimits)
                .backupTotals.activeOperationsCount)
        } finally {
            db.close()
            cache.deleteRecursively()
            safety.deleteRecursively()
        }
    }

    @Test
    fun skippedRecoveryRunsWhenExportEndsAndPartialDeletionNeverShowsSuccess() = runBlocking {
        Dispatchers.setMain(coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
        val db = newInMemoryDb(direct = true)
        val cache = newTempCacheDir("deferred-cache-")
        val safety = newTempCacheDir("deferred-safety-")
        val password = "synthetic-deferred".toCharArray()
        val file = File(cache, "source.sktb")
        try {
            val repo = LedgerRepository(db)
            repo.createAccount("open", Account("a", "Касса", AccountKind.CASH,
                openingMinor = 100L, openingOn = LocalDate.of(2026, 4, 1)))
            val service = FullLedgerBackupService(appContext(), db, cache, safety)
            val failedMove = FullLedgerBackupService(appContext(), db, cache, safety,
                fileMover = { _, _ -> throw IOException("rename") })
            service.exportToFile(file, password, fastLimits)
            val preview = service.prepareRestorePreview(file, password, fastLimits)
            failedMove.confirmRestore(preview, password, fastLimits)
            assertTrue(FullLedgerBackupService.hasPendingSafetyFiles(safety))
            var deferred = false
            failedMove.exportToStream(ByteArrayOutputStream(), password, fastLimits,
                onProgress = {
                    if (it.phase == BackupProgressPhase.READING_DATABASE) {
                        deferred = !service.recoverPendingSafetyBackups()
                    }
                })
            assertTrue(deferred)
            assertFalse(FullLedgerBackupService.hasPendingSafetyFiles(safety))
            val vm = BackupViewModel(service, { null }, { null }, { null })
            val loaded = withTimeout(15_000) { vm.state.first { it.latestSafetyBackup != null } }
            assertTrue(loaded.latestSafetyBackup!!.metadataVerified)
            val obstacle = File(safety, FullLedgerBackupService.PENDING_SAFETY_PREFIX + "blocked")
            assertTrue(obstacle.mkdir())
            File(obstacle, "keep").writeText("synthetic")
            vm.selectSafetyBackupForRestore()
            vm.onRestorePasswordChange(String(password))
            vm.deleteLatestSafetyBackup()
            assertFalse(vm.state.value.canCancelActiveOperation)
            val partial = withTimeout(15_000) { vm.state.first { !it.isBusy } }
            assertNull(partial.statusMessage)
            assertNotNull(partial.errorMessage)
            assertTrue(partial.latestSafetyBackup!!.file.exists())
            assertTrue(partial.restorePassword.isEmpty())
            assertTrue(obstacle.deleteRecursively())
            vm.deleteLatestSafetyBackup()
            val deleted = withTimeout(15_000) { vm.state.first { !it.isBusy } }
            assertNull(deleted.latestSafetyBackup)
            assertNull(deleted.errorMessage)
            assertTrue(deleted.statusMessage.orEmpty().contains("удалена"))
        } finally {
            db.close()
            cache.deleteRecursively()
            safety.deleteRecursively()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun recoveryNeverPromotesAnOlderPendingPairOverTheCurrentRollback() = runTest {
        val db = newInMemoryDb()
        val cache = newTempCacheDir("rollback-order-cache-")
        val safety = newTempCacheDir("rollback-order-safety-")
        val incoming = File(cache, "incoming.sktb")
        val password = "synthetic-generation-order".toCharArray()
        try {
            val service = FullLedgerBackupService(appContext(), db, cache, safety)
            val repo = LedgerRepository(db)
            val day = LocalDate.of(2026, 4, 1)
            repo.createAccount("account", Account("a", "Касса", AccountKind.CASH,
                openingMinor = 100L, openingOn = day))
            service.exportToFile(incoming, password, limits = fastLimits)
            repo.recordIncome(commandId = "first", operationId = "one", accountId = "a",
                amountMinor = 200L, occurredOn = day)
            val broken = FullLedgerBackupService(appContext(), db, cache, safety,
                fileMover = { _, _ -> throw IOException("rename") })
            val first = broken.confirmRestore(broken.prepareRestorePreview(incoming, password, fastLimits),
                password, fastLimits)
            assertEquals(SafetyBackupPromotionStatus.PENDING_PROMOTION, first.safetyBackupStatus)
            val older = safety.listFiles()!!.associate { it.name to it.readBytes() }
            assertEquals(2, older.size)

            repo.recordIncome(commandId = "second", operationId = "two", accountId = "a",
                amountMinor = 400L, occurredOn = day)
            val expected = captureFullState(db)
            val second = service.confirmRestore(service.prepareRestorePreview(incoming, password, fastLimits),
                password, fastLimits)
            assertEquals(SafetyBackupPromotionStatus.PROMOTED, second.safetyBackupStatus)
            val newest = second.safetyBackup!!.file.readBytes()
            // Crash after both renames for the second restore, before cleaning the first pair.
            older.forEach { (name, bytes) -> File(safety, name).writeBytes(bytes) }
            val restarted = FullLedgerBackupService(appContext(), db, cache, safety)
            assertTrue(restarted.recoverPendingSafetyBackups())
            val current = restarted.getLatestSafetyBackup()!!
            assertTrue(newest.contentEquals(current.file.readBytes()))
            assertTrue(current.metadataVerified)
            assertEquals(500L, current.totals.activeAccountsBalanceMinor)
            assertFalse(FullLedgerBackupService.hasPendingSafetyFiles(safety))
            restarted.confirmRestore(restarted.prepareRestorePreview(current.file, password, fastLimits),
                password, fastLimits)
            assertEquals(expected, captureFullState(db))
        } finally {
            db.close()
            cache.deleteRecursively()
            safety.deleteRecursively()
        }
    }

    @Test
    fun restartRecoveryDeletesUncommittedPendingPreservesExistingLatestAndNeverDeletesSoleSktb() = runTest {
        val srcDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-restart-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-restart-safety-")
        val backupFile = File(cacheDir, "backup.sktb")
        val password = "Restart-Recovery-Password!".toCharArray()

        try {
            populateRichLedger(srcDb)
            FullLedgerBackupService(appContext(), srcDb, cacheDir, safetyDir)
                .exportToFile(backupFile, password, limits = fastLimits)

            // Create initial live state (balance 700_000) and restore once so latest-safety-backup.* exists.
            LedgerRepository(liveDb).createAccount(
                "init_c1",
                Account("init_acc", "Сохранить при краше", AccountKind.MBANK, openingMinor = 700_000L, openingOn = LocalDate.of(2026, 6, 1)),
            )
            val preState = captureFullState(liveDb)
            val service = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            val p1 = service.prepareRestorePreview(backupFile, password, limits = fastLimits)
            val r1 = service.confirmRestore(p1, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(2L, r1.newGeneration)
            val existingLatestBytes = service.getLatestSafetyBackup()!!.file.readBytes()

            // Simulate crash AFTER staging pending-safety-* (expectedTargetGeneration = 3) BEFORE Room commit (DB still at gen = 2).
            val uncommittedSktb = File(safetyDir, "${FullLedgerBackupService.PENDING_SAFETY_PREFIX}uncommitted.sktb")
                .apply { writeBytes(backupFile.readBytes()) }
            val uncommittedMeta = File(safetyDir, "${FullLedgerBackupService.PENDING_SAFETY_PREFIX}uncommitted.meta.json")
                .apply {
                    writeText(
                        """{"schemaVersion":2,"safetyId":"uncommitted","createdAtEpochMs":9999999,"expectedTargetGeneration":3,"sktbSha256":"0000","sktbSizeBytes":${uncommittedSktb.length()},"counts":{"accounts":1,"categories":0,"operations":0,"postings":0,"importBatches":0,"importRows":0,"allocations":0,"reconciliations":0,"hasSettings":false},"totals":{"activeAccountsCount":1,"activeOperationsCount":0,"activeAccountsBalanceMinor":1,"allAccountsBalanceMinor":1}}""",
                    )
                }

            val restarted = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            assertTrue(restarted.recoverPendingSafetyBackups())

            // Uncommitted pending must be cleaned up, while existing latest (700_000) stays untouched!
            assertFalse(uncommittedSktb.exists())
            assertFalse(uncommittedMeta.exists())
            val preserved = restarted.getLatestSafetyBackup()!!
            assertEquals(700_000L, preserved.totals.activeAccountsBalanceMinor)
            assertTrue(existingLatestBytes.contentEquals(preserved.file.readBytes()))

            // Edge case: even if latest-safety-backup.meta.json disappears, never delete the sole .sktb!
            val latestMetaFile = File(safetyDir, FullLedgerBackupService.SAFETY_BACKUP_META_FILE_NAME)
            assertTrue(latestMetaFile.delete())
            val soleCopy = restarted.getLatestSafetyBackup()
            assertNotNull("Sole surviving .sktb must still be surfaced for rollback/export", soleCopy)
            assertFalse(soleCopy!!.metadataVerified)
            assertTrue(soleCopy.file.exists())

            // Rollback from sole surviving .sktb still restores exact preState!
            val rbPreview = restarted.prepareRestorePreview(soleCopy.file, password, limits = fastLimits)
            restarted.confirmRestore(rbPreview, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(preState, captureFullState(liveDb))
        } finally {
            srcDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    @Test
    fun backupViewModelShowsPartialSuccessWarningWithoutFalseConfirmationOnPromotionFailure() = runBlocking {
        val mainDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        Dispatchers.setMain(mainDispatcher)
        val srcDb = newInMemoryDb(direct = true)
        val liveDb = newInMemoryDb(direct = true)
        val cacheDir = newTempCacheDir("sakuta-s41-vm-partial-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-vm-partial-safety-")
        val backupFile = File(cacheDir, "vm-incoming.sktb")
        val password = "VM-Partial-Success-2026!".toCharArray()

        try {
            populateRichLedger(srcDb)
            FullLedgerBackupService(appContext(), srcDb, cacheDir, safetyDir)
                .exportToFile(backupFile, password, limits = fastLimits)

            LedgerRepository(liveDb).createAccount(
                "vm_c1",
                Account("vm_acc", "Счёт до VM отката", AccountKind.CASH, openingMinor = 88_000L, openingOn = LocalDate.of(2026, 7, 1)),
            )

            val failingService = FullLedgerBackupService(
                context = appContext(),
                db = liveDb,
                cacheDir = cacheDir,
                safetyBackupDir = safetyDir,
                fileMover = { _, _ -> throw IOException("Simulated promotion IO failure") },
            )

            val exportedBytes = ByteArrayOutputStream()
            val fakeUri = Uri.parse("content://com.the1shenov.sakuta.test/backup.sktb")
            val vm = BackupViewModel(
                backupService = failingService,
                openOutputStream = { exportedBytes },
                openInputStream = { backupFile.inputStream() },
                resolveDisplayName = { "vm-incoming.sktb" },
                deleteDocument = { true },
            )

            vm.onRestoreFileSelected(fakeUri)
            vm.onRestorePasswordChange(String(password))
            vm.startRestorePreview()
            withTimeout(30_000) { vm.state.first { !it.isBusy && it.restorePreview != null } }

            vm.confirmRestore()
            withTimeout(30_000) { vm.state.first { !it.isBusy && it.lastRestoreResult != null } }

            val stateAfter = vm.state.value
            // Must NOT show false success message!
            assertNull("Must not show false confirmation when promotion failed", stateAfter.statusMessage)
            assertNotNull("Must show explicit partial-success warning", stateAfter.errorMessage)
            assertTrue(stateAfter.errorMessage!!.contains("Данные восстановлены"))
            assertNotNull("Surviving safety backup must remain available in UI state", stateAfter.latestSafetyBackup)
            assertTrue(stateAfter.latestSafetyBackup!!.isPendingPromotion)

            // User can immediately export the surviving pending safety backup from ViewModel.
            vm.exportSafetyBackup(fakeUri)
            withTimeout(10_000) { vm.state.first { !it.isBusy && it.statusMessage != null } }
            assertEquals(stateAfter.latestSafetyBackup!!.file.length().toInt(), exportedBytes.size())

            // User can immediately select the surviving safety backup for rollback.
            vm.selectSafetyBackupForRestore()
            assertEquals(stateAfter.latestSafetyBackup!!.file, vm.state.value.selectedSafetyFile)
        } finally {
            srcDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun dbReadFailureDuringRecoveryNeverDeletesPendingSafetyBackup() = runTest {
        val srcDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val healthyDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-dbread-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-dbread-safety-")
        val backupFile = File(cacheDir, "incoming.sktb")
        val password = "DbRead-Failure-Safety-2026!".toCharArray()

        try {
            populateRichLedger(srcDb)
            FullLedgerBackupService(appContext(), srcDb, cacheDir, safetyDir)
                .exportToFile(backupFile, password, limits = fastLimits)

            LedgerRepository(liveDb).createAccount(
                "live_c1",
                Account("live_acc", "Не удалять при сбое БД", AccountKind.MBANK, openingMinor = 321_000L, openingOn = LocalDate.of(2026, 8, 1)),
            )

            // Stage committed pending-safety-* (generation becomes 2, promotion fails before first rename).
            val failingMoveService = FullLedgerBackupService(
                context = appContext(),
                db = liveDb,
                cacheDir = cacheDir,
                safetyBackupDir = safetyDir,
                fileMover = { _, _ -> throw IOException("Injected rename failure") },
            )
            val preview = failingMoveService.prepareRestorePreview(backupFile, password, limits = fastLimits)
            val res = failingMoveService.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(SafetyBackupPromotionStatus.PENDING_PROMOTION, res.safetyBackupStatus)
            val pendingSktb = res.safetyBackup!!.file
            assertTrue(pendingSktb.exists())
            val pendingMeta = File(safetyDir, pendingSktb.name.removeSuffix(".sktb") + ".meta.json")
            assertTrue(pendingMeta.exists())

            // Simulate real SQLite read failure on datasets table before running recovery!
            liveDb.openHelper.writableDatabase.execSQL("DROP TABLE datasets")
            val unreadableDbService = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            assertTrue(unreadableDbService.recoverPendingSafetyBackups())

            // Pending safety files MUST NOT be deleted when DB cannot be read!
            assertTrue("Pending .sktb must survive DB read failure", pendingSktb.exists())
            assertTrue("Pending .meta.json must survive DB read failure", pendingMeta.exists())
            val surfacedDuringOutage = unreadableDbService.getLatestSafetyBackup()
            assertNotNull("Sole surviving pending backup must remain accessible", surfacedDuringOutage)
            assertEquals(321_000L, surfacedDuringOutage!!.totals.activeAccountsBalanceMinor)

            // Once DB is readable again at generation 2, recovery completes promotion cleanly.
            healthyDb.datasetDao().insert(
                com.the1shenov.sakuta.data.DatasetEntity(
                    id = 1,
                    generation = 2L,
                    revision = 1L,
                    updatedAtEpochMs = 1000L,
                ),
            )
            val recoveredService = FullLedgerBackupService(appContext(), healthyDb, cacheDir, safetyDir)
            assertTrue(recoveredService.recoverPendingSafetyBackups())
            assertFalse(FullLedgerBackupService.hasPendingSafetyFiles(safetyDir))
            val promoted = recoveredService.getLatestSafetyBackup()
            assertNotNull(promoted)
            assertFalse(promoted!!.isPendingPromotion)
            assertEquals(321_000L, promoted.totals.activeAccountsBalanceMinor)
        } finally {
            runCatching { srcDb.close() }
            runCatching { liveDb.close() }
            runCatching { healthyDb.close() }
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    @Test
    fun confirmRestoreContinuousProtectionBarrierBlocksRecoveryDeleteAndConcurrentRestore() = runBlocking {
        val srcDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-barrier-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-barrier-safety-")
        val backupFile = File(cacheDir, "incoming.sktb")
        val password = "Barrier-Protection-2026!".toCharArray()

        try {
            populateRichLedger(srcDb)
            FullLedgerBackupService(appContext(), srcDb, cacheDir, safetyDir)
                .exportToFile(backupFile, password, limits = fastLimits)

            // Seed initial latest-safety-backup (State 0) so we can verify it is also preserved during barrier.
            LedgerRepository(liveDb).createAccount(
                "s0_c1",
                Account("s0_acc", "Состояние 0", AccountKind.CASH, openingMinor = 111_000L, openingOn = LocalDate.of(2026, 4, 1)),
            )
            val setupService = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            val setupPreview = setupService.prepareRestorePreview(backupFile, password, limits = fastLimits)
            setupService.confirmRestore(setupPreview, safetyBackupPassword = password, limits = fastLimits)
            assertNotNull(setupService.getLatestSafetyBackup())

            // Mutate live DB to distinct State 1 (so pending-safety-* will hold State 1).
            LedgerRepository(liveDb).recordIncome(
                commandId = "s1_inc",
                operationId = "s1_op_inc",
                accountId = "acc_mbank",
                amountMinor = 77_700L,
                occurredOn = LocalDate.of(2026, 4, 10),
                note = "Доход перед барьером",
            )
            val stateBeforeRestore = captureFullState(liveDb)

            val enteredBarrier = CountDownLatch(1)
            val releaseBarrier = CountDownLatch(1)

            val barrierService = FullLedgerBackupService(
                context = appContext(),
                db = liveDb,
                cacheDir = cacheDir,
                safetyBackupDir = safetyDir,
                beforeApplyRestoreHook = {
                    enteredBarrier.countDown()
                    assertTrue("Barrier must be released in time", releaseBarrier.await(15, TimeUnit.SECONDS))
                },
            )
            val preview = barrierService.prepareRestorePreview(backupFile, password, limits = fastLimits)

            var firstResult: RestoreResult? = null
            var firstError: Throwable? = null
            val firstJob = launch(Dispatchers.Default) {
                try {
                    firstResult = barrierService.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)
                } catch (t: Throwable) {
                    firstError = t
                }
            }

            // Wait deterministically (no sleep!) until Phase 1 finished staging pending and entered Phase 2.
            assertTrue("confirmRestore must reach barrier", enteredBarrier.await(15, TimeUnit.SECONDS))

            // While paused between staging and applying:
            // 1. pending-safety-* MUST exist on disk.
            val pendingFiles = safetyDir.listFiles()?.filter {
                it.name.startsWith(FullLedgerBackupService.PENDING_SAFETY_PREFIX) && it.name.endsWith(".sktb")
            }.orEmpty()
            assertEquals("Exactly one pending .sktb must be staged", 1, pendingFiles.size)

            // 2. recoverPendingSafetyBackups() MUST skip (return false) and NOT delete pending!
            assertFalse(barrierService.recoverPendingSafetyBackups())
            assertTrue("Pending .sktb must survive recovery attempt during active restore", pendingFiles.single().exists())

            // 3. getLatestSafetyBackup() MUST NOT touch pending and still return previous latest safely.
            val cardDuringRestore = barrierService.getLatestSafetyBackup()
            assertNotNull(cardDuringRestore)
            assertEquals(111_000L, cardDuringRestore!!.totals.activeAccountsBalanceMinor)
            assertTrue(pendingFiles.single().exists())

            // 4. deleteLatestSafetyBackup() MUST be blocked (return false).
            assertFalse(barrierService.deleteLatestSafetyBackup())
            assertTrue(pendingFiles.single().exists())

            // 5. Concurrent second confirmRestore MUST be rejected immediately without disturbing the first.
            try {
                barrierService.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)
                fail("Concurrent second confirmRestore must be rejected")
            } catch (_: SafetyBackupFailedException) {
                // expected
            }
            assertTrue(pendingFiles.single().exists())

            // Release barrier and verify the first restore finishes cleanly and rollback works bit-for-bit!
            releaseBarrier.countDown()
            firstJob.join()
            assertNull("First confirmRestore must succeed: $firstError", firstError)
            assertNotNull(firstResult)
            assertEquals(SafetyBackupPromotionStatus.PROMOTED, firstResult!!.safetyBackupStatus)

            val promoted = barrierService.getLatestSafetyBackup()
            assertNotNull(promoted)
            assertFalse(promoted!!.isPendingPromotion)
            val rbPreview = barrierService.prepareRestorePreview(promoted.file, password, limits = fastLimits)
            barrierService.confirmRestore(rbPreview, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(stateBeforeRestore, captureFullState(liveDb))
        } finally {
            srcDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    @Test
    fun missingOrTamperedPendingBeforeApplyAbortsWithoutMutatingLiveDbAndAllowsRetry() = runTest {
        val srcDb = newInMemoryDb()
        val liveDb = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-tamper-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-tamper-safety-")
        val backupFile = File(cacheDir, "incoming.sktb")
        val password = "Tamper-Verify-2026!".toCharArray()

        try {
            populateRichLedger(srcDb)
            val srcState = captureFullState(srcDb)
            FullLedgerBackupService(appContext(), srcDb, cacheDir, safetyDir)
                .exportToFile(backupFile, password, limits = fastLimits)

            // Seed previous latest-safety-backup and live DB with draft + receipt.
            LedgerRepository(liveDb).createAccount(
                "init_c1",
                Account("init_acc", "Прежняя страховка", AccountKind.CASH, openingMinor = 99_000L, openingOn = LocalDate.of(2026, 4, 1)),
            )
            val cleanService = FullLedgerBackupService(appContext(), liveDb, cacheDir, safetyDir)
            val initPreview = cleanService.prepareRestorePreview(backupFile, password, limits = fastLimits)
            cleanService.confirmRestore(initPreview, safetyBackupPassword = password, limits = fastLimits)
            val prevSafetyBytes = cleanService.getLatestSafetyBackup()!!.file.readBytes()

            liveDb.draftDao().upsert(
                DraftEntity(
                    id = "keep_draft_on_tamper",
                    kind = OperationKind.EXPENSE.name,
                    amountRaw = "50",
                    accountId = "acc_mbank",
                    targetAccountId = null,
                    categoryId = null,
                    occurredOn = "2026-04-10",
                    note = "Должен выжить при сбое страховки",
                    feeRaw = "",
                    updatedAtEpochMs = 5000L,
                ),
            )
            val liveStateBefore = captureFullState(liveDb)
            val metaBefore = LedgerRepository(liveDb).getDatasetMeta()
            val receiptsBefore = countRows(liveDb, "receipts")

            // Case 1: pending .sktb disappears right before apply!
            val vanishService = FullLedgerBackupService(
                context = appContext(),
                db = liveDb,
                cacheDir = cacheDir,
                safetyBackupDir = safetyDir,
                beforeApplyRestoreHook = {
                    safetyDir.listFiles()
                        ?.filter { it.name.startsWith(FullLedgerBackupService.PENDING_SAFETY_PREFIX) && it.name.endsWith(".sktb") }
                        ?.forEach { assertTrue(it.delete()) }
                },
            )
            val p1 = vanishService.prepareRestorePreview(backupFile, password, limits = fastLimits)
            try {
                vanishService.confirmRestore(p1, safetyBackupPassword = password, limits = fastLimits)
                fail("Expected SafetyBackupFailedException when pending .sktb vanished before apply")
            } catch (_: SafetyBackupFailedException) {
                // expected
            }
            assertEquals(liveStateBefore, captureFullState(liveDb))
            assertEquals(metaBefore, LedgerRepository(liveDb).getDatasetMeta())
            assertEquals(receiptsBefore, countRows(liveDb, "receipts"))
            assertNotNull(liveDb.draftDao().getById("keep_draft_on_tamper"))
            assertTrue(prevSafetyBytes.contentEquals(cleanService.getLatestSafetyBackup()!!.file.readBytes()))

            // Case 2: pending .sktb is tampered (same size, 1 byte flipped -> SHA-256 mismatch) right before apply!
            val tamperService = FullLedgerBackupService(
                context = appContext(),
                db = liveDb,
                cacheDir = cacheDir,
                safetyBackupDir = safetyDir,
                beforeApplyRestoreHook = {
                    safetyDir.listFiles()
                        ?.filter { it.name.startsWith(FullLedgerBackupService.PENDING_SAFETY_PREFIX) && it.name.endsWith(".sktb") }
                        ?.forEach { file ->
                            val bytes = file.readBytes()
                            bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0x5A).toByte()
                            file.writeBytes(bytes)
                        }
                },
            )
            val p2 = tamperService.prepareRestorePreview(backupFile, password, limits = fastLimits)
            try {
                tamperService.confirmRestore(p2, safetyBackupPassword = password, limits = fastLimits)
                fail("Expected SafetyBackupFailedException when pending .sktb was tampered before apply")
            } catch (_: SafetyBackupFailedException) {
                // expected
            }
            assertEquals(liveStateBefore, captureFullState(liveDb))
            assertEquals(metaBefore, LedgerRepository(liveDb).getDatasetMeta())
            assertNotNull(liveDb.draftDao().getById("keep_draft_on_tamper"))
            assertTrue(prevSafetyBytes.contentEquals(cleanService.getLatestSafetyBackup()!!.file.readBytes()))

            // Protection must be cleanly released -> subsequent valid confirmRestore succeeds!
            val p3 = cleanService.prepareRestorePreview(backupFile, password, limits = fastLimits)
            val okRes = cleanService.confirmRestore(p3, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(SafetyBackupPromotionStatus.PROMOTED, okRes.safetyBackupStatus)
            assertEquals(srcState, captureFullState(liveDb))
        } finally {
            srcDb.close()
            liveDb.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    @Test
    fun redmiScenarioCancelledOperationsExcludedFromUserActiveCountsAcrossExportRestoreRollbackAndRestart() = runTest {
        val db = newInMemoryDb()
        val cacheDir = newTempCacheDir("sakuta-s41-redmi-cache-")
        val safetyDir = newTempCacheDir("sakuta-s41-redmi-safety-")
        val backupFile = File(cacheDir, "redmi-22som.sktb")
        val password = "Redmi-Scenario-2026!".toCharArray()
        val d1 = LocalDate.of(2026, 4, 1)
        val d2 = LocalDate.of(2026, 4, 2)

        try {
            val repo = LedgerRepository(db)
            repo.createAccount(
                "r_acc",
                Account("acc_mbank", "MBANK", AccountKind.MBANK, openingMinor = 2_200L, openingOn = d1, isPrimary = true),
            )
            // Create 3 operations and cancel all 3 -> 0 active operations, 3 cancelled rows in DB, balance 22.00 som.
            for (i in 1..3) {
                repo.recordExpense(
                    commandId = "r_exp_$i",
                    operationId = "op_cancel_$i",
                    accountId = "acc_mbank",
                    amountMinor = 1_000L * i,
                    occurredOn = d1,
                    note = "Отменённая #$i",
                )
                repo.cancelOperation(
                    commandId = "r_can_$i",
                    operationId = "op_cancel_$i",
                    expectedVersion = 1L,
                    expectedGeneration = 1L,
                )
            }

            val service = FullLedgerBackupService(appContext(), db, cacheDir, safetyDir)
            val exportRes = service.exportToFile(backupFile, password, limits = fastLimits)
            assertEquals("Technical counts keep all 3 cancelled ops", 3, exportRes.counts.operations)
            assertEquals("User activeOperationsCount must be 0", 0, exportRes.totals.activeOperationsCount)
            assertEquals(2_200L, exportRes.totals.activeAccountsBalanceMinor)

            // Add +100.00 som income -> balance 122.00 som, 1 active operation (4 total rows in DB).
            repo.recordIncome(
                commandId = "r_inc_100",
                operationId = "op_inc_100",
                accountId = "acc_mbank",
                amountMinor = 10_000L,
                occurredOn = d2,
                note = "Пополнение",
            )

            // Preview restoring 22-som backup: 122 -> 22 and 1 -> 0 active operations!
            val preview = service.prepareRestorePreview(backupFile, password, limits = fastLimits)
            assertEquals(12_200L, preview.diff.current.activeAccountsBalanceMinor)
            assertEquals(2_200L, preview.diff.backup.activeAccountsBalanceMinor)
            assertEquals(1, preview.diff.current.activeOperationsCount)
            assertEquals(0, preview.diff.backup.activeOperationsCount)

            // Restore 22-som backup: restored has 0 active ops, safety card has 122 som & 1 active op!
            val restoreRes = service.confirmRestore(preview, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(0, restoreRes.totals.activeOperationsCount)
            assertEquals(2_200L, restoreRes.totals.activeAccountsBalanceMinor)
            assertEquals("Cancelled ops preserved in restored DB", 3, db.operationDao().getAll().size)

            val safety = service.getLatestSafetyBackup()!!
            assertEquals(12_200L, safety.totals.activeAccountsBalanceMinor)
            assertEquals("Safety backup active ops must be 1, not 4", 1, safety.totals.activeOperationsCount)
            assertEquals(4, safety.counts.operations)

            // Rollback to safety backup -> simulate restart with fresh service instance.
            val rbPreview = service.prepareRestorePreview(safety.file, password, limits = fastLimits)
            assertEquals(2_200L, rbPreview.diff.current.activeAccountsBalanceMinor)
            assertEquals(12_200L, rbPreview.diff.backup.activeAccountsBalanceMinor)
            assertEquals(0, rbPreview.diff.current.activeOperationsCount)
            assertEquals(1, rbPreview.diff.backup.activeOperationsCount)

            val rbRes = service.confirmRestore(rbPreview, safetyBackupPassword = password, limits = fastLimits)
            assertEquals(1, rbRes.totals.activeOperationsCount)
            assertEquals(12_200L, rbRes.totals.activeAccountsBalanceMinor)

            // Restart verification: 122.00 som balance, 1 active income, 3 cancelled ops still in DB.
            val restartedService = FullLedgerBackupService(appContext(), db, cacheDir, safetyDir)
            restartedService.recoverPendingSafetyBackups()
            val allOps = db.operationDao().getAll()
            assertEquals(4, allOps.size)
            assertEquals(3, allOps.count { it.cancelled })
            assertEquals(1, allOps.count { !it.cancelled })
            val accountsById = db.accountDao().getAll().map { it.toDomain() }.associateBy { it.id }
            val opsById = allOps.map { it.toDomain() }.associateBy { it.id }
            val postings = db.postingDao().getAll().map { it.toDomain() }
            assertEquals(12_200L, LedgerCalculator.accountBalanceThrough(accountsById.getValue("acc_mbank"), opsById, postings, d2))
        } finally {
            db.close()
            cacheDir.deleteRecursively()
            safetyDir.deleteRecursively()
        }
    }

    private suspend fun assertBackupFails(expectedCode: BackupErrorCode, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected BackupException($expectedCode)")
        } catch (e: BackupException) {
            assertEquals(expectedCode, e.code)
        }
    }

    private suspend fun assertGenerationMismatch(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected GenerationMismatchException")
        } catch (_: GenerationMismatchException) {
            // expected
        }
    }
}
