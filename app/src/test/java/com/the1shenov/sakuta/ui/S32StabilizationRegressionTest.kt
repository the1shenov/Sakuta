package com.the1shenov.sakuta.ui

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.the1shenov.sakuta.data.DraftStore
import com.the1shenov.sakuta.data.LedgerRepository
import com.the1shenov.sakuta.data.SakutaDatabase
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.AmountParseError
import com.the1shenov.sakuta.domain.AmountParseResult
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.MoneyParser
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.Executor

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class S32StabilizationRegressionTest {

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
    fun td06_monthStepper_isolatesSummaryFromBalanceDate_andHandlesYearLeapFebPreOpeningAndRefresh() =
        runTest(testDispatcher) {
            val today = LocalDate.of(2026, 3, 15)
            val gen = repo.getDatasetMeta().generation
            repo.createAccount(
                "c_mbank",
                Account("mbank", "MBANK", AccountKind.MBANK, openingMinor = 100_000_00L, openingOn = LocalDate.of(2026, 2, 1), isPrimary = true),
                gen,
            )
            repo.setPrimaryAccount("c_prim", "mbank", gen)
            repo.recordExpense("op_feb", "op_feb", accountId = "mbank", amountMinor = 12_500L, occurredOn = LocalDate.of(2026, 2, 28), expectedGeneration = gen)
            repo.recordIncome("op_mar", "op_mar", accountId = "mbank", amountMinor = 50_000L, occurredOn = LocalDate.of(2026, 3, 5), expectedGeneration = gen)

            val vm = SakutaViewModel(repo) { today }
            advanceUntilIdle()

            val initialSummary = SakutaViewModel.computeHomeSummary(vm.uiState.value)!!
            assertEquals(today, vm.uiState.value.homeDate)
            assertEquals(YearMonth.of(2026, 3), vm.uiState.value.homeSummaryMonth)
            assertEquals(100_037_500L, initialSummary.totalBalanceMinor)
            assertEquals(50_000L, initialSummary.monthSummary.incomeMinor)
            assertEquals(0L, initialSummary.monthSummary.netExpenseMinor)
            assertEquals(2, initialSummary.recentOperations.size)

            // Step back to February: only monthSummary changes; balance, homeDate, account, recent stay untouched.
            vm.stepHomeSummaryMonth(-1)
            val febSummary = SakutaViewModel.computeHomeSummary(vm.uiState.value)!!
            assertEquals(today, vm.uiState.value.homeDate)
            assertEquals(YearMonth.of(2026, 2), vm.uiState.value.homeSummaryMonth)
            assertEquals(100_037_500L, febSummary.totalBalanceMinor)
            assertFalse(febSummary.hasIncompleteHistory)
            assertEquals(0L, febSummary.monthSummary.incomeMinor)
            assertEquals(12_500L, febSummary.monthSummary.netExpenseMinor)
            assertEquals(2, febSummary.recentOperations.size)

            // Step to pre-opening January and across year boundary to December 2025.
            vm.stepHomeSummaryMonth(-1) // 2026-01 (pre-opening)
            val preOpenSummary = SakutaViewModel.computeHomeSummary(vm.uiState.value)!!
            assertEquals(YearMonth.of(2026, 1), vm.uiState.value.homeSummaryMonth)
            assertEquals(today, vm.uiState.value.homeDate)
            assertEquals(100_037_500L, preOpenSummary.totalBalanceMinor)
            assertFalse(preOpenSummary.hasIncompleteHistory)
            assertEquals(0L, preOpenSummary.monthSummary.netExpenseMinor)

            vm.stepHomeSummaryMonth(-1) // 2025-12 (year change)
            assertEquals(YearMonth.of(2025, 12), vm.uiState.value.homeSummaryMonth)
            assertEquals(today, vm.uiState.value.homeDate)

            // Leap February 2024 end-of-month check in summary -> History drilldown.
            vm.setHomeSummaryMonth(YearMonth.of(2024, 2))
            vm.openHistoryFromSummary()
            assertEquals(LocalDate.of(2024, 2, 1), vm.uiState.value.historyFilter.periodStart)
            assertEquals(LocalDate.of(2024, 2, 29), vm.uiState.value.historyFilter.periodEnd)

            // Selected month MUST NOT reset on live DB updates or refreshToday().
            vm.setHomeSummaryMonth(YearMonth.of(2026, 2))
            repo.recordExpense("op_mar2", "op_mar2", accountId = "mbank", amountMinor = 1_000L, occurredOn = today, expectedGeneration = gen)
            vm.refreshToday()
            advanceUntilIdle()
            assertEquals(YearMonth.of(2026, 2), vm.uiState.value.homeSummaryMonth)
            assertEquals(100_036_500L, SakutaViewModel.computeHomeSummary(vm.uiState.value)!!.totalBalanceMinor)

            // Return back to current month.
            vm.stepHomeSummaryMonth(+1)
            assertEquals(YearMonth.of(2026, 3), vm.uiState.value.homeSummaryMonth)
            assertEquals(1_000L, SakutaViewModel.computeHomeSummary(vm.uiState.value)!!.monthSummary.netExpenseMinor)
        }

    @Test
    fun td04_td12_draftLifecycle_emptyExplicitClose_nonEmptyConflict_andActivityRecreation() =
        runTest(testDispatcher) {
            val today = LocalDate.of(2026, 4, 10)
            val gen = repo.getDatasetMeta().generation
            repo.createAccount("c_mbank", Account("mbank", "MBANK", AccountKind.MBANK, openingMinor = 100_000L, openingOn = LocalDate.of(2026, 4, 1), isPrimary = true), gen)
            repo.createAccount("c_cash", Account("cash", "Наличные", AccountKind.CASH, openingMinor = 50_000L, openingOn = LocalDate.of(2026, 4, 1)), gen)
            repo.createCategory("cat_food", Category("food", "Продукты", CategoryKind.EXPENSE), gen)

            val handle = SavedStateHandle()
            val vm = OperationEditorViewModel(repo, draftStore, handle) { today }

            // 1. "+" -> Back (explicit close without input) -> "Доход" opens clean INCOME.
            vm.openNew("mbank", OperationKind.EXPENSE)
            advanceUntilIdle()
            vm.onExplicitClose()
            advanceUntilIdle()
            assertNull(draftStore.findLatestDraft())

            vm.openNew("mbank", OperationKind.INCOME)
            advanceUntilIdle()
            assertNull(vm.state.value.pendingDraftConflict)
            assertEquals(OperationKind.INCOME, vm.state.value.kind)
            assertEquals("mbank", vm.state.value.accountId)

            // 2. Explicit close empty INCOME -> "Перевод" opens clean TRANSFER with source account.
            vm.onExplicitClose()
            advanceUntilIdle()
            vm.openNew("cash", OperationKind.TRANSFER)
            advanceUntilIdle()
            assertNull(vm.state.value.pendingDraftConflict)
            assertEquals(OperationKind.TRANSFER, vm.state.value.kind)
            assertEquals("cash", vm.state.value.accountId)
            vm.onExplicitClose()
            advanceUntilIdle()

            // 3. Note-only edit counts as meaningful input -> preserved on explicit close -> prompts on conflict!
            vm.openNew("mbank", OperationKind.EXPENSE)
            advanceUntilIdle()
            vm.onNoteChange("Кофе")
            advanceUntilIdle()
            vm.onExplicitClose()
            advanceUntilIdle()
            assertNotNull(draftStore.findLatestDraft())

            vm.openNew("mbank", OperationKind.INCOME)
            advanceUntilIdle()
            val conflict = vm.state.value.pendingDraftConflict
            assertNotNull(conflict)
            assertEquals(OperationKind.EXPENSE, conflict!!.existingKind)
            assertEquals(OperationKind.INCOME, conflict.requestedKind)

            // Resume keeps original note & kind without silent loss.
            vm.resumeConflictingDraft()
            assertNull(vm.state.value.pendingDraftConflict)
            assertEquals(OperationKind.EXPENSE, vm.state.value.kind)
            assertEquals("Кофе", vm.state.value.note)
            assertEquals("mbank", vm.state.value.accountId)

            // Discard & start new creates clean INCOME.
            vm.onExplicitClose()
            advanceUntilIdle()
            vm.openNew("mbank", OperationKind.INCOME)
            advanceUntilIdle()
            assertNotNull(vm.state.value.pendingDraftConflict)
            vm.discardConflictingDraftAndStartNew()
            advanceUntilIdle()
            assertNull(vm.state.value.pendingDraftConflict)
            assertEquals(OperationKind.INCOME, vm.state.value.kind)
            assertEquals("", vm.state.value.note)
            vm.onExplicitClose()
            advanceUntilIdle()

            // 4. Date/Category/Account change alone counts as user input.
            vm.openNew("mbank", OperationKind.EXPENSE)
            advanceUntilIdle()
            vm.onDateChange(today.minusDays(1))
            advanceUntilIdle()
            vm.onExplicitClose()
            advanceUntilIdle()
            assertNotNull(draftStore.findLatestDraft())
            vm.openNew("mbank", OperationKind.TRANSFER)
            advanceUntilIdle()
            assertNotNull(vm.state.value.pendingDraftConflict)
            vm.discardConflictingDraftAndStartNew()
            advanceUntilIdle()
            vm.onExplicitClose()
            advanceUntilIdle()

            // 5. Activity recreation (SavedStateHandle keeps KEY_DRAFT_ID, no onExplicitClose) restores exact account & values.
            val recreateHandle = SavedStateHandle()
            val vmBeforeCrash = OperationEditorViewModel(repo, draftStore, recreateHandle) { today }
            vmBeforeCrash.openNew("mbank", OperationKind.EXPENSE)
            advanceUntilIdle()
            vmBeforeCrash.onAccountChange("cash")
            vmBeforeCrash.onAmountChange("120,50")
            advanceUntilIdle()
            val savedId = recreateHandle.get<String>(OperationEditorViewModel.KEY_DRAFT_ID)
            assertNotNull(savedId)

            val vmAfterRecreate = OperationEditorViewModel(
                repo,
                draftStore,
                SavedStateHandle(mapOf(OperationEditorViewModel.KEY_DRAFT_ID to savedId)),
            ) { today }
            vmAfterRecreate.restoreIfNeeded(defaultAccountId = "mbank")
            advanceUntilIdle()
            assertNull(vmAfterRecreate.state.value.pendingDraftConflict)
            assertEquals("cash", vmAfterRecreate.state.value.accountId)
            assertEquals("120,50", vmAfterRecreate.state.value.amountRaw)
        }

    @Test
    fun accountDefaulting_transferSelfBlock_editCancel_andAnalyticsTd09Filter() = runTest(testDispatcher) {
        val today = LocalDate.of(2026, 4, 10)
        val gen = repo.getDatasetMeta().generation
        repo.createAccount("c_mbank", Account("mbank", "MBANK", AccountKind.MBANK, openingMinor = 100_000L, openingOn = LocalDate.of(2026, 4, 1), isPrimary = true), gen)
        repo.createAccount("c_cash", Account("cash", "Наличные", AccountKind.CASH, openingMinor = 50_000L, openingOn = LocalDate.of(2026, 4, 1), hiddenOnHome = true), gen)
        repo.createAccount("c_arch", Account("arch", "Старый", AccountKind.CARD, openingMinor = 10_000L, openingOn = LocalDate.of(2026, 4, 1), archived = true), gen)
        repo.setPrimaryAccount("c_prim", "mbank", gen)
        repo.recordExpense("e1", "e1", accountId = "mbank", amountMinor = 10_000L, occurredOn = today, expectedGeneration = gen)
        repo.recordExpense("e2", "e2", accountId = "cash", amountMinor = 4_000L, occurredOn = today, expectedGeneration = gen)

        val mainVm = SakutaViewModel(repo) { today }
        advanceUntilIdle()

        // "Все счета" defaults to primary active account.
        assertEquals("mbank", mainVm.uiState.value.resolveDefaultAccountIdForNewOperation())

        // Selected active account (even hidden) becomes default for new op / transfer source.
        mainVm.setHomeAccountFilter("cash")
        assertEquals("cash", mainVm.uiState.value.resolveDefaultAccountIdForNewOperation())

        // TD-09: Analytics exposes exact filtered account label & figures, and resets cleanly.
        val cashAnalytics = SakutaViewModel.computeAnalyticsSummary(mainVm.uiState.value)!!
        assertEquals("cash", cashAnalytics.filteredAccountId)
        assertEquals("Наличные", cashAnalytics.filteredAccountName)
        assertEquals(4_000L, cashAnalytics.summary.netExpenseMinor)

        mainVm.setHomeAccountFilter(null)
        val allAnalytics = SakutaViewModel.computeAnalyticsSummary(mainVm.uiState.value)!!
        assertNull(allAnalytics.filteredAccountId)
        assertNull(allAnalytics.filteredAccountName)
        assertEquals(14_000L, allAnalytics.summary.netExpenseMinor)

        // Archived account never selected; transfer to self is blocked; valid transfer has zero expense/income.
        val editorVm = OperationEditorViewModel(repo, draftStore, SavedStateHandle()) { today }
        editorVm.openNew("mbank", OperationKind.TRANSFER)
        advanceUntilIdle()
        editorVm.onAmountChange("250")
        editorVm.onTargetAccountChange("mbank")
        assertNull(editorVm.state.value.targetAccountId)
        assertNotNull(editorVm.state.value.error)

        editorVm.onTargetAccountChange("cash")
        editorVm.submit()
        advanceUntilIdle()
        assertNotNull(editorVm.state.value.savedOperationId)
        val snapAfterTransfer = repo.readLedgerSnapshot()
        val transferOp = snapAfterTransfer.operations.first { it.kind == OperationKind.TRANSFER }
        val transferPostings = snapAfterTransfer.postings.filter { it.operationId == transferOp.id }
        assertEquals(2, transferPostings.size)
        assertEquals(0L, transferPostings.sumOf { it.signedMinor })

        // Edit and cancel operation cleanly.
        val editVm = OperationEditorViewModel(repo, draftStore, SavedStateHandle()) { today }
        editVm.openForEdit("e1")
        advanceUntilIdle()
        assertEquals("mbank", editVm.state.value.accountId)
        editVm.onAmountChange("150")
        editVm.submit()
        advanceUntilIdle()
        assertEquals(-15_000L, repo.readLedgerSnapshot().postings.first { it.operationId == "e1" }.signedMinor)

        val cancelVm = OperationEditorViewModel(repo, draftStore, SavedStateHandle()) { today }
        cancelVm.openForEdit("e1")
        advanceUntilIdle()
        cancelVm.cancelEditingOperation()
        advanceUntilIdle()
        assertTrue(repo.readLedgerSnapshot().operations.first { it.id == "e1" }.cancelled)
    }

    @Test
    fun td05_amountInputEditor_cursorSelectionMiddleEditPasteAndStrictValidation() {
        // Middle insertion and cursor tracking.
        var v = AmountInputValue("1256", selectionStart = 2, selectionEnd = 2)
        v = AmountInputEditor.applyKey(v, "3")
        assertEquals("12356", v.text)
        assertEquals(3, v.selectionStart)

        v = AmountInputEditor.applyKey(v, ",")
        assertEquals("123,56", v.text)
        assertEquals(4, v.selectionStart)

        // Selection replacement.
        val selected = AmountInputValue("1250,50", selectionStart = 0, selectionEnd = 4)
        val replaced = AmountInputEditor.applyKey(selected, "9")
        assertEquals("9,50", replaced.text)
        assertEquals(1, replaced.selectionStart)

        // Explicit paste formats: spaces, dot, NBSP.
        val p1 = AmountInputEditor.applyPaste(AmountInputValue(""), " 1 234,56 \n")
        assertEquals("1 234,56", p1.text)
        assertEquals(AmountParseResult.Valid(123_456L), AmountInputEditor.validateForSubmit(p1.text))

        val p2 = AmountInputEditor.applyPaste(AmountInputValue(""), "1234.56")
        assertEquals(AmountParseResult.Valid(123_456L), AmountInputEditor.validateForSubmit(p2.text))

        val p3 = AmountInputEditor.applyPaste(AmountInputValue(""), "1\u00A0234,56")
        assertEquals(AmountParseResult.Valid(123_456L), AmountInputEditor.validateForSubmit(p3.text))

        // Intermediate input allowed while typing, rejected on submit without silent rounding.
        assertNull(AmountInputEditor.validateLiveHint("12,"))
        assertTrue(AmountInputEditor.validateForSubmit("12,") is AmountParseResult.Invalid)

        // Invalid / ambiguous / extra chars / overflow never silently altered.
        val ambiguous = AmountInputEditor.applyPaste(AmountInputValue(""), "17,001")
        assertEquals("17,001", ambiguous.text)
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.TOO_MANY_FRACTION_DIGITS),
            AmountInputEditor.validateForSubmit(ambiguous.text),
        )
        assertNotNull(AmountInputEditor.validateLiveHint("17,001"))
        assertNotNull(AmountInputEditor.validateLiveHint("1 2 3"))
        assertNotNull(AmountInputEditor.validateLiveHint("1,234.56"))
        assertNotNull(AmountInputEditor.validateLiveHint("-10"))
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.OVERFLOW),
            AmountInputEditor.validateForSubmit("99999999999999999999"),
        )
    }

    @Test
    fun td03_exactLongBalanceFormatting_precisionAndMaskedTalkBack() {
        // 200 000,00 - 0,01 = 199 999,99 (Float would round/lose precision above 167 772,16).
        val exactMinor = 20_000_000L - 1L
        assertEquals(19_999_999L, exactMinor)
        assertEquals("199\u00A0999,99", SakutaFormatters.formatBalanceNumberOnly(exactMinor))
        assertEquals("199\u00A0999,99 сом", MoneyParser.formatKgs(exactMinor))

        // Zero, negative, and Long boundary values format cleanly without Float or overflow.
        assertEquals("0,00", SakutaFormatters.formatBalanceNumberOnly(0L))
        assertEquals("−123,45", SakutaFormatters.formatBalanceNumberOnly(-12_345L))
        assertTrue(SakutaFormatters.formatBalanceNumberOnly(Long.MAX_VALUE).endsWith(",07"))
        assertTrue(SakutaFormatters.formatBalanceNumberOnly(Long.MIN_VALUE).startsWith("−"))

        // Masked TalkBack description never leaks digits of balance.
        val date = LocalDate.of(2026, 4, 10)
        val maskedTb = SakutaFormatters.balanceTalkBackDescription(exactMinor, date, hideBalances = true)
        assertTrue(maskedTb.contains("сумма скрыта"))
        assertFalse(maskedTb.contains("199"))
        assertFalse(maskedTb.contains("999"))
    }
}
