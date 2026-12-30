package com.the1shenov.sakuta.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.the1shenov.sakuta.domain.*
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecCell.Str
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecCell.Empty
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecSheet
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class S42ImportTest {
    private val start = LocalDate.of(2026, 1, 1)
    private lateinit var db: SakutaDatabase
    private lateinit var repo: LedgerRepository
    private lateinit var service: MbankImportService
    private val bank = Account("bank", "Банк", AccountKind.MBANK, openingMinor = 10000, openingOn = start)

    @Before fun init() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), SakutaDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = LedgerRepository(db)
        service = MbankImportService(db)
        runBlocking {
            repo.createAccount("one", bank)
            repo.createAccount("two", Account("cash", "Кошелёк", AccountKind.CASH, openingMinor = 0, openingOn = start))
        }
    }

    @After fun close() = db.close()

    private fun file(vararg amounts: Int, ids: List<String> = emptyList(), label: String = "Поездка",
                     posted: Boolean = false, account: String = "MBANK TEST"): ByteArray {
        val rows = listOf(
            listOf(Str("Выписка по счёту"), Str(account), Str("Валюта: KGS")),
            listOf(Str("Входящий остаток"), Str("100")),
            listOf(Str(if (posted) "Дата проведения" else "Дата"), Str("Получатель/Плательщик"),
                Str("Дебет"), Str("Кредит"), Str("Операция"), Str("ID")),
        ) + amounts.mapIndexed { i, v ->
            listOf(Str("01.02.2026"), Str("Город"), if (v < 0) Str((-v).toString()) else Empty,
                if (v > 0) Str(v.toString()) else Empty, Str(label), ids.getOrNull(i)?.let { Str(it) } ?: Empty)
        } + listOf(listOf(Str("Исходящий остаток"), Str((100 + amounts.sum()).toString())))
        return SyntheticSpreadsheetBuilder.buildXlsx(listOf(SpecSheet("Лист", rows)))
    }

    private suspend fun analyze(bytes: ByteArray) = service.preview("bank") { bytes.inputStream() }
    private suspend fun applyFile(p: ImportPreview, bytes: ByteArray, decisions: Map<Int, ImportChoice> = emptyMap()) =
        service.confirm(p, decisions, true, true) { bytes.inputStream() }
    private suspend fun blocked(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected rejection")
        } catch (_: ImportProblem) { }
    }

    @Test fun manualRideMultiplicityAndConcurrentConfirmation() = runBlocking {
        repo.recordExpense("a", "manual", accountId = "bank", amountMinor = 1700,
            occurredOn = LocalDate.of(2026, 2, 1), note = "Моя заметка")
        val bytes = file(-17, -17)
        val before = repo.readLedgerSnapshot()
        val p = analyze(bytes)
        assertEquals(before, repo.readLedgerSnapshot())
        assertEquals(2, p.summary(emptyMap()).unresolved)
        val link = p.rows.first().options.first { it.decision == ImportRowDecision.LINKED }
        val add = p.rows.last().options.first { it.kind == OperationKind.EXPENSE }
        blocked { applyFile(p, bytes, mapOf(0 to link, 1 to link)) }
        val selected = mapOf(0 to link, 1 to add)
        val results = List(2) { async(Dispatchers.IO) { applyFile(p, bytes, selected) } }.awaitAll()
        assertEquals(1, results.count { it.commandOutcome.replayed })
        val saved = repo.readLedgerSnapshot()
        assertEquals(2, saved.operations.size)
        assertEquals("Моя заметка", saved.operations.single { it.id == "manual" }.note)
        assertEquals(6600L, saved.reconciliations.single().calculatedClosingMinor)
        assertEquals(0, applyFile(analyze(bytes), bytes).createdOperationsCount)
        assertEquals(saved, repo.readLedgerSnapshot())
        assertEquals(2, analyze(file(-17, -17, label = "Новый период")).summary(emptyMap()).unresolved)
    }

    @Test fun idConflictDifferentIdsAndChangedAccount() = runBlocking {
        val bytes = file(-10, ids = listOf("0001"))
        applyFile(analyze(bytes), bytes)
        val p = analyze(file(-10, -10, ids = listOf("0001", "0002")))
        assertEquals(1, p.summary(emptyMap()).duplicates)
        assertEquals(1, p.summary(emptyMap()).created)
        assertEquals(1, analyze(file(-20, ids = listOf("0001"))).summary(emptyMap()).errors)
        assertEquals(1, analyze(file(-10, -10, ids = listOf("0001", "0001"))).summary(emptyMap()).errors)
        blocked { analyze(file(-10, account = "MBANK OTHER")) }
        assertEquals(1, repo.readLedgerSnapshot().operations.size)
    }

    @Test fun rejectChangedBytesStaleRevisionAndCancelledRead() = runBlocking {
        val bytes = file(-17)
        val p = analyze(bytes)
        blocked { applyFile(p, file(-16)) }
        blocked { service.confirm(p, emptyMap(), false, false) { bytes.inputStream() } }
        blocked { service.confirm(p, emptyMap(), true, false) { bytes.inputStream() } }
        val job = launch {
            val own = coroutineContext.job
            service.preview("bank") { own.cancel(); bytes.inputStream() }
        }
        job.join()
        assertTrue(job.isCancelled)
        repo.createAccount("three", bank.copy(id = "b", name = "Банк Б"))
        blocked { applyFile(p, bytes) }
        assertTrue(db.importDao().getAllBatches().isEmpty())
        assertTrue(db.operationDao().getAll().isEmpty())
    }

    @Test fun refundLimitRollsBackWholeBatchThenPartialAndFullRefund() = runBlocking {
        val bad = file(-20, 12, 9)
        val p = analyze(bad)
        fun select(q: ImportPreview) = listOf(1, 2).associateWith { i ->
            q.rows[i].options.single { it.kind == OperationKind.REFUND }
        }
        val meta = repo.getDatasetMeta()
        blocked { applyFile(p, bad, select(p)) }
        assertEquals(meta, repo.getDatasetMeta())
        assertTrue(db.importDao().getAllRows().isEmpty())
        assertTrue(db.operationDao().getAll().isEmpty())
        val ok = file(-20, 12, 8)
        val q = analyze(ok)
        val outcome = applyFile(q, ok, select(q))
        assertEquals(3, outcome.createdOperationsCount)
        assertEquals(0L, outcome.reconciliation.discrepancyMinor)
        assertEquals(2, repo.readLedgerSnapshot().operations.count { it.kind == OperationKind.REFUND })
    }

    @Test fun refundBeforePurchaseInFileKeepsSourceCoordinates() = runBlocking {
        val bytes = file(8, -20)
        val p = analyze(bytes)
        val refund = p.rows.first().options.single { it.kind == OperationKind.REFUND }
        val result = applyFile(p, bytes, mapOf(0 to refund))
        assertEquals(2, result.createdOperationsCount)
        assertEquals(listOf(4, 5), db.importDao().getAllRows().map { it.rowNumber })
        assertEquals(0, applyFile(analyze(bytes), bytes).createdOperationsCount)
    }

    @Test fun transferAndSeparateFeeCreateOppositePostingAndLinkedExpense() = runBlocking {
        val bytes = file(-40, -1, label = "Комиссия")
        val p = analyze(bytes)
        val selected = mapOf(0 to p.rows[0].options.first { it.kind == OperationKind.TRANSFER },
            1 to p.rows[1].options.first { it.kind == OperationKind.FEE })
        applyFile(p, bytes, selected)
        val snapshot = repo.readLedgerSnapshot()
        assertEquals(2, snapshot.operations.size)
        val cash = snapshot.postings.single { it.accountId == "cash" }
        assertEquals(4000L, cash.signedMinor)
        assertEquals(PostingStatus.POSTED, cash.status)
        assertEquals(cash.operationId, snapshot.operations.single { it.kind == OperationKind.FEE }.originalId)
        assertEquals(-100L, snapshot.postings.sumOf { it.signedMinor })
    }

    @Test fun postingDateOnlyAcrossMonthAndCancelledOperationRequireExplicitDecision() = runBlocking {
        repo.recordExpense("a", "pending", accountId = "bank", amountMinor = 1700,
            occurredOn = LocalDate.of(2026, 1, 31), postedOn = null, status = PostingStatus.PENDING)
        val bytes = file(-17, posted = true)
        val p = analyze(bytes)
        assertNull(p.rows.single().defaultChoice)
        val link = p.rows.single().options.single { it.decision == ImportRowDecision.LINKED }
        assertEquals(0, applyFile(p, bytes, mapOf(0 to link)).createdOperationsCount)
        assertEquals(LocalDate.of(2026, 1, 31), repo.readLedgerSnapshot().operations.single().occurredOn)
        repo.recordExpense("b", "gone", accountId = "bank", amountMinor = 1300, postedOn = null, status = PostingStatus.PENDING,
            occurredOn = LocalDate.of(2026, 2, 1))
        repo.cancelOperation("cancel", "gone", 1, repo.getDatasetMeta().generation)
        val cancelled = analyze(file(-13))
        assertNull(cancelled.rows.single().defaultChoice)
        assertFalse(cancelled.rows.single().options.any { it.decision == ImportRowDecision.LINKED })
    }
}
