package com.the1shenov.sakuta.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.the1shenov.sakuta.data.AppSettings
import com.the1shenov.sakuta.data.DraftStore
import com.the1shenov.sakuta.data.ImportChoice
import com.the1shenov.sakuta.data.ImportPreview
import com.the1shenov.sakuta.data.LedgerRepository
import com.the1shenov.sakuta.data.LedgerSnapshot
import com.the1shenov.sakuta.data.MbankImportService
import com.the1shenov.sakuta.data.PreviewLine
import com.the1shenov.sakuta.data.SakutaDatabase
import com.the1shenov.sakuta.data.ThemeMode
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.BalanceSource
import com.the1shenov.sakuta.domain.DatasetMeta
import com.the1shenov.sakuta.domain.ImportRowDecision
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.domain.Reconciliation
import com.the1shenov.sakuta.domain.ReconciliationStatus
import com.the1shenov.sakuta.importing.MbankStatement
import com.the1shenov.sakuta.importing.MbankStatementRow
import com.the1shenov.sakuta.importing.SpreadsheetFormat
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecCell.Empty
import com.the1shenov.sakuta.importing.SyntheticSpreadsheetBuilder.SpecCell.Str
import java.io.File
import java.time.LocalDate
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorWriteRaceTest {
    @Test
    fun closeOrCancelDuringSaveCannotRecreateDraftOrReplaceEditor() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val direct = Executor { it.run() }
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), SakutaDatabase::class.java)
            .allowMainThreadQueries().setTransactionExecutor(direct).setQueryExecutor(direct).build()
        try {
            runTest(dispatcher) {
                val repo = LedgerRepository(db)
                val store = DraftStore(db)
                val date = LocalDate.of(2026, 4, 1)
                val bank = Account("bank", "MBANK", AccountKind.MBANK, openingMinor = 0L, openingOn = date)
                repo.createAccount("create", bank, repo.getDatasetMeta().generation)
                val vm = OperationEditorViewModel(repo, store, SavedStateHandle()) { date }
                vm.openNew(bank.id)
                advanceUntilIdle()
                vm.onAmountChange("17")
                var closed = false
                vm.submit()
                vm.onExplicitClose { closed = true }
                vm.onAmountChange("19")
                assertTrue(vm.state.value.isSaving)
                advanceUntilIdle()
                assertNull(store.findLatestDraft())
                val id = requireNotNull(vm.state.value.savedOperationId)
                vm.openForEdit(id)
                advanceUntilIdle()
                vm.onNoteChange("Изменено")
                vm.submit()
                vm.onExplicitClose { closed = true }
                vm.cancelEditingOperation()
                vm.openNew(bank.id)
                assertTrue(vm.state.value.isSaving)
                advanceUntilIdle()
                assertFalse(closed)
                assertEquals(id, vm.state.value.savedOperationId)
                val snapshot = repo.readLedgerSnapshot()
                assertEquals("Изменено", snapshot.operations.single().note)
                assertFalse(snapshot.operations.single().cancelled)
                assertEquals(-1700L, snapshot.postings.single().signedMinor)
                assertNull(store.findLatestDraft())
            }
        } finally {
            db.close()
            Dispatchers.resetMain()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class S42UiTest {
    @get:Rule val compose = createComposeRule()

    private val date = LocalDate.of(2026, 4, 2)
    private val bank = Account("bank", "Основной", AccountKind.MBANK, openingMinor = 10000L, openingOn = date)
    private val ledger = LedgerSnapshot(
        DatasetMeta(1, 1, 0), AppSettings.DEFAULT,
        listOf(bank, bank.copy(id = "cash", name = "Наличные", kind = AccountKind.CASH),
            bank.copy(id = "archive", name = "Архив", archived = true)),
        emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
    )

    private fun syntheticPreview(): ImportPreview {
        val row = MbankStatementRow("Апрель", 4, date, "Город", -1700L, "Поездка", "KGS", null, null)
        val rows = listOf(row, row.copy(rowNumber1Based = 5))
        val statement = MbankStatement(SpreadsheetFormat.XLSX, null, "KGS", 10000L, 6600L, 3400L, 0L, true, rows, 500L)
        val link = ImportChoice("Связать с поездкой", ImportRowDecision.LINKED, allocations = listOf("manual" to -1700L))
        val add = ImportChoice("Оставить обе", ImportRowDecision.NEW, kind = OperationKind.EXPENSE)
        return ImportPreview(
            bank, statement, listOf(
                PreviewLine(rows[0], null, listOf(link, add), warning = "Есть похожая операция"),
                PreviewLine(rows[1], add, listOf(add)),
            ), true, date, date, 10000L, null,
        )
    }

    private fun screenshot(name: String) {
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val directory = File("build/reports/tests/testDebugUnitTest/screens").apply { mkdirs() }
        File(directory, "mbank-$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test
    fun balancedReportAt412() = reportPreview(mismatch = false, narrow = false)

    @Test
    fun mismatchReportAt412() = reportPreview(mismatch = true, narrow = false)

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp-xxhdpi")
    fun balancedReportAt320() = reportPreview(mismatch = false, narrow = true)

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp-xxhdpi")
    fun mismatchReportAt320() = reportPreview(mismatch = true, narrow = true)

    private fun reportPreview(mismatch: Boolean, narrow: Boolean) {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), SakutaDatabase::class.java)
            .allowMainThreadQueries().build()
        val fixture = if (mismatch) "02_mismatch.xls" else "01_balanced.xls"
        val preview = try {
            runBlocking {
                val account = bank.copy(openingOn = LocalDate.of(2025, 2, 1))
                LedgerRepository(db).createAccount("create", account)
                MbankImportService(db).preview(account.id) {
                    checkNotNull(S42UiTest::class.java.getResourceAsStream("/mbank/$fixture"))
                }
            }
        } finally {
            db.close()
        }
        assertEquals(33, preview.rows.size)
        assertTrue(preview.needsDateConfirmation)
        val choices = preview.rows.indices.associateWith { index ->
            val line = preview.rows[index]
            val kind = if (line.row.signedMinor > 0) OperationKind.INCOME else OperationKind.EXPENSE
            line.options.first { it.kind == kind }
        }
        val summary = preview.summary(choices)
        assertEquals(0, summary.unresolved)
        val current = ImportUiState(ImportStep.PREVIEW, bank.id, preview, choices, summary)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, if (narrow) 1.3f else 1f)) {
                SakutaTheme(if (narrow) ThemeMode.LIGHT else ThemeMode.DARK) {
                    ImportScreen(
                        state = current, ledger = null, hideBalances = false,
                        onBack = {}, onSelectAccount = {}, onPickFile = {}, onChoose = { _, _ -> },
                        onReview = {}, onAcknowledge = { _, _ -> }, onConfirm = {},
                    )
                }
            }
        }
        val action = compose.onNodeWithText("Проверить итог")
        if (mismatch) {
            action.assertIsNotEnabled()
            compose.onNodeWithText("Импорт заблокирован").assertIsDisplayed()
            val closing = hasAnyAncestor(hasTestTag("statementClosing"))
            compose.onNode(hasText("490,00 сом") and closing).assertIsDisplayed()
            compose.onNode(hasText("449,97 сом") and closing).assertIsDisplayed()
            compose.onNodeWithText("+40,03 сом").assertIsDisplayed()
        } else {
            action.assertIsEnabled()
            compose.onNodeWithText("0,00 сом").assertIsDisplayed()
        }
        compose.onNodeWithText("Сверено").assertDoesNotExist()
        val name = if (mismatch) "mismatch" else "balanced"
        screenshot("report-$name-${if (narrow) 320 else 412}")
        val list = compose.onNodeWithTag("statementList")
        list.performScrollToNode(hasText("Даты проведения не подтверждены", substring = true))
        compose.onNodeWithText("Даты проведения не подтверждены", substring = true).assertIsDisplayed()
        list.performScrollToNode(hasText("Текущий остаток", substring = true))
        compose.onNodeWithText("Текущий остаток", substring = true).assertIsDisplayed()
    }

    @Test
    fun selectOnlyActiveBankThenResolveAmbiguityAndRequireExplicitApproval() {
        val preview = syntheticPreview()
        var confirmed = 0
        var current by mutableStateOf(ImportUiState())
        compose.setContent {
            SakutaTheme(ThemeMode.DARK) {
                ImportScreen(
                    state = current, ledger = ledger, hideBalances = false, onBack = {},
                    onSelectAccount = { current = current.copy(accountId = it) },
                    onPickFile = {
                        current = current.copy(step = ImportStep.PREVIEW, preview = preview, summary = preview.summary(emptyMap()))
                    },
                    onChoose = { i, choice ->
                        val choices = current.choices + (i to choice)
                        current = current.copy(choices = choices, summary = preview.summary(choices))
                    },
                    onReview = { current = current.copy(step = ImportStep.REVIEW) },
                    onAcknowledge = { account, dates ->
                        current = current.copy(accountConfirmed = account, datesConfirmed = dates)
                    },
                    onConfirm = { confirmed++ },
                )
            }
        }
        compose.onNodeWithText("Выбрать файл").assertIsNotEnabled()
        compose.onNodeWithText("Наличные").assertDoesNotExist()
        compose.onNodeWithText("Архив").assertDoesNotExist()
        compose.onNodeWithText(bank.name).performClick()
        compose.onNodeWithText("Выбрать файл").assertIsEnabled()
        screenshot("select")
        compose.onNodeWithText("Выбрать файл").performClick()
        compose.onNodeWithText("Проверить итог").assertIsNotEnabled()
        screenshot("preview")
        val list = compose.onNodeWithTag("statementList")
        list.performScrollToNode(hasTestTag("choose-0"))
        compose.onNodeWithTag("choose-0").performClick()
        compose.onNodeWithText("Сопоставление").assertIsDisplayed()
        screenshot("decision")
        compose.onNodeWithText("Связать с поездкой").performClick()
        compose.onNodeWithText("Проверить итог").assertIsEnabled().performClick()
        assertEquals(1, current.summary?.created)
        assertEquals(1, current.summary?.linked)
        assertEquals(-1700L, current.summary?.deltaMinor)
        val confirm = compose.onNodeWithText("Подтвердить импорт")
        confirm.assertIsNotEnabled()
        list.performScrollToNode(hasText("относится к счёту", substring = true))
        compose.onNodeWithText("относится к счёту", substring = true).performClick()
        confirm.assertIsNotEnabled()
        list.performScrollToNode(hasText("дату проведения", substring = true))
        compose.onNodeWithText("дату проведения", substring = true).performClick()
        confirm.assertIsEnabled().performClick()
        assertEquals(1, confirmed)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp-xxhdpi")
    fun narrowLightLargeFontLocalRevealKeepsHiddenAmountsOutOfSemantics() {
        val preview = syntheticPreview()
        val current = ImportUiState(ImportStep.PREVIEW, bank.id, preview, summary = preview.summary(emptyMap()))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                SakutaTheme(ThemeMode.LIGHT) {
                    ImportScreen(
                        state = current, ledger = ledger, hideBalances = true,
                        onBack = {}, onSelectAccount = {}, onPickFile = {}, onChoose = { _, _ -> },
                        onReview = {}, onAcknowledge = { _, _ -> }, onConfirm = {},
                    )
                }
            }
        }
        val total = MoneyParser.formatKgs(6600L)
        compose.onNodeWithText(total, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Показать суммы").performClick()
        compose.onNodeWithTag("statementList").performScrollToNode(hasText(total))
        compose.onNodeWithText(total).assertIsDisplayed()
        screenshot("compact")
        compose.onNodeWithContentDescription("Скрыть суммы").performClick()
        compose.onNodeWithText(total, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Проверить итог").assertIsNotEnabled()
    }

    @Test
    fun homeUsesStatementFromActiveFilteredAccountOnly() {
        val check = Reconciliation(
            "r", bank.id, date, date, BalanceSource.STATEMENT, "batch", 0L, 0L, 0L,
            ReconciliationStatus.RECONCILED, 1L, "", 0L,
        )
        val home = SakutaUiState(
            snapshot = ledger.copy(reconciliations = listOf(
                check.copy(id = "manual", balanceSource = BalanceSource.MANUAL, batchId = null),
                check.copy(id = "old", accountId = "archive"),
                check,
            )), homeDate = date,
        )
        assertEquals(check, SakutaViewModel.computeHomeSummary(home)?.latestReconciliation)
        assertNull(SakutaViewModel.computeHomeSummary(home.copy(homeAccountFilterId = "cash"))?.latestReconciliation)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImportViewModelTest {
    @Test
    fun fileReadCancellationProviderErrorProcessRestartAndDoubleTap() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val direct = Executor { it.run() }
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), SakutaDatabase::class.java)
            .allowMainThreadQueries().setTransactionExecutor(direct).setQueryExecutor(direct).build()
        try {
            runTest(dispatcher) {
                val repo = LedgerRepository(db)
                val service = MbankImportService(db)
                val bank = Account("bank", "MBANK", AccountKind.MBANK, openingMinor = 10000L, openingOn = LocalDate.of(2026, 4, 1))
                repo.createAccount("create", bank, repo.getDatasetMeta().generation)
                val bytes = SyntheticSpreadsheetBuilder.buildXlsx(listOf(
                    SyntheticSpreadsheetBuilder.SpecSheet("Апрель", listOf(
                        listOf(Str("Валюта: KGS")),
                        listOf(Str("Входящий остаток"), Str("100,00")),
                        listOf(Str("Дата"), Str("Получатель/Плательщик"), Str("Дебет"), Str("Кредит"), Str("Операция")),
                        listOf(Str("02.04.2026"), Str("Город"), Str("17,00"), Empty, Str("Поездка")),
                        listOf(Str("Исходящий остаток"), Str("83,00")),
                    )),
                ))
                val opens = AtomicInteger()
                val uri = Uri.parse("content://example.test/synthetic")
                val vm = ImportViewModel(service) {
                    if (opens.incrementAndGet() == 1) throw SecurityException("do-not-display")
                    bytes.inputStream()
                }
                vm.selectAccount(bank.id)
                vm.read(uri)
                assertFalse(vm.back())
                advanceUntilIdle()
                assertEquals(0, opens.get())
                vm.read(uri)
                val failed = vm.state.first { it.step != ImportStep.READING }
                assertFalse(requireNotNull(failed.error).contains("do-not-display"))
                vm.read(uri)
                val loaded = vm.state.first { it.step != ImportStep.READING }
                assertEquals(ImportStep.PREVIEW, loaded.step)
                val expense = requireNotNull(loaded.preview).rows.single().options.first {
                    it.kind == OperationKind.EXPENSE && it.decision == ImportRowDecision.NEW
                }
                vm.choose(0, expense)
                vm.state.first { it.summary != null || it.error != null }
                vm.review()
                vm.confirm()
                assertEquals(ImportStep.REVIEW, vm.state.value.step)
                vm.acknowledge(account = true, dates = true)
                val recreated = ImportViewModel(service) { error("No automatic read") }
                recreated.confirm()
                assertEquals(ImportStep.SELECT, recreated.state.value.step)
                assertTrue(repo.readLedgerSnapshot().operations.isEmpty())
                vm.confirm()
                vm.confirm()
                assertEquals(ImportStep.SAVING, vm.state.value.step)
                assertFalse(vm.back())
                val finished = vm.state.first { it.step != ImportStep.SAVING }
                assertEquals(ImportStep.DONE, finished.step)
                assertEquals(1, requireNotNull(finished.outcome).createdOperationsCount)
                assertEquals(3, opens.get())
                assertEquals(1, repo.readLedgerSnapshot().batches.size)
                assertTrue(vm.back())
                assertEquals(ImportUiState(), vm.state.value)
            }
        } finally {
            db.close()
            Dispatchers.resetMain()
        }
    }
}
