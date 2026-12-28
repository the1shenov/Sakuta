package com.the1shenov.sakuta.ui

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.the1shenov.sakuta.data.DraftStore
import com.the1shenov.sakuta.data.LedgerRepository
import com.the1shenov.sakuta.data.SakutaDatabase
import com.the1shenov.sakuta.data.ThemeMode
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.OperationKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.concurrent.Executor

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class S3ScenariosT11ToT13Test {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var db: SakutaDatabase
    private lateinit var repo: LedgerRepository
    private lateinit var draftStore: DraftStore

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directExecutor = Executor { it.run() }
        db = Room.inMemoryDatabaseBuilder(context, SakutaDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(directExecutor)
            .setTransactionExecutor(directExecutor)
            .build()
        repo = LedgerRepository(db)
        draftStore = DraftStore(db)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun t11_draftPersistence_doubleTap_newTrip_andCrashAfterCommit() = runTest(testDispatcher) {
        val today = LocalDate.of(2026, 4, 10)
        repo.createAccount(
            commandId = "acc_cash",
            account = Account("cash", "Наличные", AccountKind.CASH, openingMinor = 10_000L, openingOn = LocalDate.of(2026, 4, 1)),
        )

        // 1. Enter draft 17,00 and simulate process death (SavedStateHandle keeps ONLY draftId).
        val handle1 = SavedStateHandle()
        val vm1 = OperationEditorViewModel(repo, draftStore, handle1) { today }
        vm1.openNew("cash")
        advanceUntilIdle()
        assertTrue(vm1.state.value.isReady)
        vm1.onAmountChange("17,00")
        vm1.onNoteChange("Автобус 1")
        advanceUntilIdle()

        val persistedDraftId = handle1.get<String>(OperationEditorViewModel.KEY_DRAFT_ID)
        assertNotNull(persistedDraftId)

        // 2. Recreate ViewModel with only the draftId in SavedStateHandle.
        val handle2 = SavedStateHandle(mapOf(OperationEditorViewModel.KEY_DRAFT_ID to persistedDraftId))
        val vm2 = OperationEditorViewModel(repo, draftStore, handle2) { today }
        vm2.openNew("cash")
        advanceUntilIdle()
        assertTrue(vm2.state.value.isReady)
        assertEquals("17,00", vm2.state.value.amountRaw)
        assertEquals("Автобус 1", vm2.state.value.note)

        // Double-tap submit -> only ONE 17,00 expense recorded!
        vm2.submit()
        vm2.submit()
        advanceUntilIdle()
        assertNotNull(vm2.state.value.savedOperationId)
        assertNull(draftStore.loadDraft(persistedDraftId!!))

        val snapAfterFirst = repo.readLedgerSnapshot()
        assertEquals(1, snapAfterFirst.operations.size)
        assertEquals(-1700L, snapAfterFirst.postings.single().signedMinor)

        // 3. Simulate crash AFTER commit before UI cleared SavedStateHandle:
        // Reopening with the same draftId must detect Receipt and NOT duplicate!
        val handleCrash = SavedStateHandle(mapOf(OperationEditorViewModel.KEY_DRAFT_ID to persistedDraftId))
        val vmCrash = OperationEditorViewModel(repo, draftStore, handleCrash) { today }
        vmCrash.openNew("cash")
        advanceUntilIdle()
        assertTrue(vmCrash.state.value.wasReplayed)
        assertEquals(1, repo.readLedgerSnapshot().operations.size)

        // 4. New trip for 17,00 -> new draft UUID -> total expense 34,00 (2 operations).
        val handle3 = SavedStateHandle()
        val vm3 = OperationEditorViewModel(repo, draftStore, handle3) { today }
        vm3.openNew("cash")
        advanceUntilIdle()
        assertTrue(vm3.state.value.isReady)
        vm3.onAmountChange("17")
        vm3.onNoteChange("Автобус 2")
        advanceUntilIdle()
        vm3.submit()
        advanceUntilIdle()

        val snapAfterSecond = repo.readLedgerSnapshot()
        assertEquals(2, snapAfterSecond.operations.size)
        assertEquals(-3400L, snapAfterSecond.postings.sumOf { it.signedMinor })
    }

    @Test
    fun t12_versionConflictAndGenerationMismatchRejectStaleForms() = runTest(testDispatcher) {
        val today = LocalDate.of(2026, 4, 10)
        repo.createAccount(
            commandId = "acc_cash",
            account = Account("cash", "Наличные", AccountKind.CASH, openingMinor = 100_000L, openingOn = LocalDate.of(2026, 4, 1)),
        )
        repo.recordExpense(
            commandId = "exp_100",
            operationId = "op_100",
            accountId = "cash",
            amountMinor = 10_000L,
            occurredOn = today,
            note = "Исходная",
        )

        // Open two edit forms on the same operation (both capture version=1, generation=1).
        val form1 = OperationEditorViewModel(repo, draftStore, SavedStateHandle()) { today }
        val form2 = OperationEditorViewModel(repo, draftStore, SavedStateHandle()) { today }
        form1.openForEdit("op_100")
        form2.openForEdit("op_100")
        advanceUntilIdle()
        assertTrue(form1.state.value.isReady)
        assertTrue(form2.state.value.isReady)

        // Form 1 updates 100 -> 125,50 (version becomes 2).
        form1.onAmountChange("125,50")
        form1.submit()
        advanceUntilIdle()
        assertNotNull(form1.state.value.savedOperationId)

        // Form 2 with stale version=1 tries to write 90 -> MUST fail with VersionConflict and keep 125,50 in DB.
        form2.onAmountChange("90")
        form2.submit()
        advanceUntilIdle()
        assertTrue(form2.state.value.conflict is EditorConflict.VersionConflict)
        assertEquals("90", form2.state.value.amountRaw)
        assertEquals(-12_550L, repo.readLedgerSnapshot().postings.single().signedMinor)

        // Simulate restore (generation bumps from 1 -> 2).
        repo.bumpGenerationForRestore()
        form2.submit()
        advanceUntilIdle()
        assertTrue(form2.state.value.conflict is EditorConflict.GenerationMismatch)
        assertEquals(-12_550L, repo.readLedgerSnapshot().postings.single().signedMinor)
    }

    @Test
    fun t13_hideCash_renameCategory_offlineRestart_andTalkBack() = runTest(testDispatcher) {
        val openDate = LocalDate.of(2026, 4, 1)
        val gen = repo.getDatasetMeta().generation

        // Seed T01 dataset.
        repo.createAccount("c_mbank", Account("mbank", "MBANK", AccountKind.MBANK, openingMinor = 1_000_000L, openingOn = openDate, isPrimary = true), gen)
        repo.createAccount("c_cash", Account("cash", "Наличные", AccountKind.CASH, openingMinor = 50_000L, openingOn = openDate), gen)
        repo.setPrimaryAccount("c_prim", "mbank", gen)
        repo.createCategory("cat_food", Category("food", "Продукты", CategoryKind.EXPENSE), gen)
        repo.createCategory("cat_tr", Category("tr", "Транспорт", CategoryKind.EXPENSE), gen)

        repo.recordIncome("op1", "op1", accountId = "mbank", amountMinor = 500_000L, occurredOn = LocalDate.of(2026, 4, 2), expectedGeneration = gen)
        repo.recordExpense("op2", "op2", accountId = "mbank", amountMinor = 125_050L, occurredOn = LocalDate.of(2026, 4, 3), categoryId = "food", expectedGeneration = gen)
        repo.recordRefund("op3", "op3", originalPurchaseId = "op2", amountMinor = 20_000L, occurredOn = LocalDate.of(2026, 4, 4), expectedGeneration = gen)
        repo.recordTransfer(
            commandId = "op4",
            transferOperationId = "op4",
            fromAccountId = "mbank",
            toAccountId = "cash",
            amountMinor = 200_000L,
            occurredOn = LocalDate.of(2026, 4, 5),
            feeAmountMinor = 1_000L,
            feeOperationId = "op5",
            expectedGeneration = gen,
        )
        repo.recordExpense("op6", "op6", accountId = "mbank", amountMinor = 30_000L, occurredOn = LocalDate.of(2026, 4, 8), categoryId = "tr", expectedGeneration = gen)

        // Hide Cash, rename category "Продукты" -> "Еда и продукты", switch theme to LIGHT.
        repo.updateAccountDisplay("hide_cash", "cash", hiddenOnHome = true, expectedGeneration = gen)
        repo.renameCategory("ren_food", "food", "Еда и продукты", expectedGeneration = gen)
        repo.updateViewSettings(themeMode = ThemeMode.LIGHT)

        // Simulate offline restart by reading a fresh snapshot.
        val snap = repo.readLedgerSnapshot()
        assertEquals(ThemeMode.LIGHT, snap.settings.themeMode)

        val homeStateAll = SakutaUiState(
            isLoading = false,
            snapshot = snap,
            homeDate = LocalDate.of(2026, 4, 8),
            homeAccountFilterId = null,
        )
        val summaryAll = SakutaViewModel.computeHomeSummary(homeStateAll)!!
        assertEquals(1_413_950L, summaryAll.totalBalanceMinor)
        assertEquals(1, summaryAll.hiddenAccountsCount)
        assertEquals(250_000L, summaryAll.hiddenBalanceMinor)

        // Filter to MBANK only -> 11 639,50 (1_163_950 minor).
        val summaryMbank = SakutaViewModel.computeHomeSummary(homeStateAll.copy(homeAccountFilterId = "mbank"))!!
        assertEquals(1_163_950L, summaryMbank.totalBalanceMinor)

        // Verify renamed category in history & TalkBack description.
        val historyRows = SakutaViewModel.computeHistoryRows(homeStateAll)
        val foodRow = historyRows.first { it.operation.id == "op2" }
        assertEquals("Еда и продукты", foodRow.categoryName)
        val talkBack = SakutaFormatters.operationTalkBackDescription(foodRow)
        assertTrue(talkBack.contains("Расход"))
        assertTrue(talkBack.contains("1\u00A0250,50"))
        assertTrue(talkBack.contains("MBANK"))
        assertTrue(talkBack.contains("03.04.2026"))

        // Archiving primary account clears settings.primaryAccountId.
        repo.archiveOrDeleteAccount("arch_mbank", "mbank", expectedGeneration = gen)
        assertNull(repo.getSettings().primaryAccountId)
    }

    @Test
    fun s31_balanceMaskingPersistence_andAnalyticsMatchesLedgerCalculator() = runTest(testDispatcher) {
        val openDate = LocalDate.of(2026, 4, 1)
        val gen = repo.getDatasetMeta().generation
        repo.createAccount("c_mbank", Account("mbank", "MBANK", AccountKind.MBANK, openingMinor = 1_000_000L, openingOn = openDate, isPrimary = true), gen)
        repo.createCategory("cat_food", Category("food", "Продукты", CategoryKind.EXPENSE), gen)
        repo.recordIncome("op1", "op1", accountId = "mbank", amountMinor = 500_000L, occurredOn = LocalDate.of(2026, 4, 2), expectedGeneration = gen)
        repo.recordExpense("op2", "op2", accountId = "mbank", amountMinor = 120_000L, occurredOn = LocalDate.of(2026, 4, 3), categoryId = "food", expectedGeneration = gen)

        // Eye-icon privacy toggle persists via UiPreferences and masks TalkBack amounts.
        val prefs = com.the1shenov.sakuta.data.InMemoryUiPreferences(initialHidden = false)
        val vm = SakutaViewModel(repo, prefs) { LocalDate.of(2026, 4, 8) }
        assertEquals(false, vm.uiState.value.hideBalances)
        vm.toggleHideBalances()
        assertEquals(true, vm.uiState.value.hideBalances)
        assertEquals(true, prefs.isBalanceHidden())

        val snap = repo.readLedgerSnapshot()
        val uiState = SakutaUiState(
            isLoading = false,
            snapshot = snap,
            homeDate = LocalDate.of(2026, 4, 8),
            analyticsPeriod = AnalyticsPeriod.MONTH,
            analyticsAnchorDate = LocalDate.of(2026, 4, 8),
            hideBalances = true,
        )
        val rows = SakutaViewModel.computeHistoryRows(uiState)
        val maskedTb = SakutaFormatters.operationTalkBackDescription(rows.first(), hideBalances = true)
        assertTrue(maskedTb.contains("сумма скрыта"))

        val analytics = SakutaViewModel.computeAnalyticsSummary(uiState)!!
        assertEquals(500_000L, analytics.summary.incomeMinor)
        assertEquals(120_000L, analytics.summary.netExpenseMinor)
        assertEquals(1, analytics.categories.size)
        assertEquals("Продукты", analytics.categories.single().name)
        assertEquals(100, analytics.categories.single().sharePercent)
    }
}
