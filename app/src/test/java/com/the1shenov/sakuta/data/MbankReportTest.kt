package com.the1shenov.sakuta.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.the1shenov.sakuta.backup.BackupLimits
import com.the1shenov.sakuta.backup.FullLedgerBackupService
import com.the1shenov.sakuta.domain.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MbankReportTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun database() = Room.inMemoryDatabaseBuilder(context, SakutaDatabase::class.java)
        .allowMainThreadQueries().build()
    private fun load(name: String) = checkNotNull(javaClass.getResourceAsStream("/mbank/$name")).use { it.readBytes() }
    private val start = LocalDate.of(2025, 2, 1)
    private suspend fun open(db: SakutaDatabase) {
        LedgerRepository(db).createAccount("open", Account("bank", "MBANK", AccountKind.MBANK,
            openingMinor = 10_000L, openingOn = start))
    }

    private fun decisions(preview: ImportPreview) = preview.rows.mapIndexed { i, line ->
        val kind = if (line.row.signedMinor > 0) OperationKind.INCOME else OperationKind.EXPENSE
        i to line.options.single { it.decision == ImportRowDecision.NEW && it.kind == kind }
    }.toMap()

    private suspend fun rejected(block: suspend () -> Unit) {
        try {
            block()
            fail("Unverified report was accepted")
        } catch (_: ImportProblem) { }
    }

    private suspend fun repeatWithoutChanges(db: SakutaDatabase, bytes: ByteArray) {
        val service = MbankImportService(db)
        val meta = db.datasetDao().get()
        val p = service.preview("bank") { bytes.inputStream() }
        assertEquals(33, p.summary(emptyMap()).duplicates)
        val result = service.confirm(p, emptyMap(), true, true) { bytes.inputStream() }
        assertEquals(0, result.createdOperationsCount)
        assertEquals(meta, db.datasetDao().get())
        assertEquals(1, db.importDao().getAllBatches().size)
        assertEquals(33, db.operationDao().getAll().size)
        assertEquals(49_000L, db.postingDao().getAll().sumOf { it.signedMinor } + 10_000L)
    }

    @Test fun balancedReportIsAtomicAndSurvivesTransfer() = runTest {
        val db = database()
        val restored = database()
        val cache = Files.createTempDirectory("report-cache").toFile()
        val safety = Files.createTempDirectory("report-safety").toFile()
        try {
            open(db)
            val service = MbankImportService(db)
            val before = db.datasetDao().get()!!
            val bytes = load("01_balanced.xls")
            val p = service.preview("bank") { bytes.inputStream() }
            assertEquals(start, p.periodStart)
            assertEquals(start.plusDays(27), p.periodEnd)
            assertEquals(10_000L, p.expectedOpeningMinor)
            assertEquals((14..46).toList(), p.rows.map { it.row.rowNumber1Based })
            assertEquals(1, p.rows.count { it.row.signedMinor == 250_000L })
            assertEquals(30, p.rows.count { it.row.signedMinor == -1_700L })
            assertEquals(2, p.rows.count { it.row.signedMinor == -80_000L })
            assertTrue(p.needsDateConfirmation)
            assertTrue(p.rows.all { it.row.postedOn == null && it.row.time != null })
            val choices = decisions(p)
            rejected { service.confirm(p, choices, true, false) { bytes.inputStream() } }
            assertEquals(before, db.datasetDao().get())
            assertTrue(db.importDao().getAllBatches().isEmpty())
            assertTrue(db.operationDao().getAll().isEmpty())
            val results = List(2) { async { service.confirm(p, choices, true, true) { bytes.inputStream() } } }.awaitAll()
            assertEquals(1, results.count { it.commandOutcome.replayed })
            val saved = results.single { !it.commandOutcome.replayed }
            assertEquals(33, saved.createdOperationsCount)
            assertEquals(before.revision + 1, db.datasetDao().get()!!.revision)
            assertEquals(49_000L, saved.reconciliation.calculatedClosingMinor)
            assertEquals(0L, saved.reconciliation.discrepancyMinor)
            val batch = db.importDao().getAllBatches().single()
            assertEquals("2025-02-28", batch.periodEnd)
            assertEquals(33, db.importDao().getAllAllocations().size)
            val rows = db.importDao().getRowsByBatch(batch.id)
            assertEquals((14..46).toList(), rows.map { it.rowNumber })
            assertTrue(rows.indices.all { rows[it].description.startsWith(p.rows[it].row.time.toString() + " · ") })
            repeatWithoutChanges(db, bytes)

            val limits = BackupLimits(kdfIterations = 100_000)
            val file = File(cache, "synthetic.sktb")
            val pass = java.util.UUID.randomUUID().toString().toCharArray()
            val exported = FullLedgerBackupService(context, db, cache, safety).exportToFile(file, pass, limits)
            assertEquals(49_000L, exported.totals.activeAccountsBalanceMinor)
            val restore = FullLedgerBackupService(context, restored, cache, safety)
            restore.confirmRestore(restore.prepareRestorePreview(file, pass, limits), pass, limits)
            assertTrue(rows == restored.importDao().getRowsByBatch(batch.id))
            repeatWithoutChanges(restored, bytes)
        } finally {
            db.close()
            restored.close()
            cache.deleteRecursively()
            safety.deleteRecursively()
        }
    }

    @Test fun correctTurnoversDoNotOverrideClosingDiscrepancy() = runTest {
        val db = database()
        try {
            open(db)
            val before = db.datasetDao().get()
            val service = MbankImportService(db)
            val bytes = load("02_mismatch.xls")
            val p = service.preview("bank") { bytes.inputStream() }
            val s = p.statement
            assertEquals(33, p.rows.size)
            assertEquals(250_000L, s.totalCreditMinor)
            assertEquals(211_000L, s.totalDebitMinor)
            assertEquals(s.totalDebitMinor, s.declaredDebitMinor)
            assertEquals(s.totalCreditMinor, s.declaredCreditMinor)
            assertEquals(49_000L, s.calculatedClosingMinor)
            assertEquals(44_997L, s.closingBalanceMinor)
            assertEquals(4_003L, s.discrepancyMinor)
            val choices = decisions(p)
            assertNotNull(p.summary(choices).problem)
            rejected { service.confirm(p, choices, true, true) { bytes.inputStream() } }
            assertEquals(before, db.datasetDao().get())
            assertTrue(db.operationDao().getAll().isEmpty())
            assertTrue(db.postingDao().getAll().isEmpty())
            assertTrue(db.importDao().getAllBatches().isEmpty())
            assertTrue(db.importDao().getAllRows().isEmpty())
            assertTrue(db.reconciliationDao().getAll().isEmpty())
        } finally {
            db.close()
        }
    }
}
