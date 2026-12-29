package com.the1shenov.sakuta.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.the1shenov.sakuta.backup.BackupExportResult
import com.the1shenov.sakuta.backup.FullLedgerSnapshot
import com.the1shenov.sakuta.backup.LedgerSummaryStats
import com.the1shenov.sakuta.backup.RestoreDiff
import com.the1shenov.sakuta.backup.RestorePreview
import com.the1shenov.sakuta.backup.RestoreResult
import com.the1shenov.sakuta.backup.SafetyBackupInfo
import com.the1shenov.sakuta.backup.SnapshotCounts
import com.the1shenov.sakuta.backup.SnapshotTotals
import com.the1shenov.sakuta.data.AppSettings
import com.the1shenov.sakuta.data.LedgerSnapshot
import com.the1shenov.sakuta.data.ThemeMode
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.DatasetMeta
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.domain.OperationKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class Sakuta011UiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val today = LocalDate.of(2026, 4, 15)
    private val sampleAccounts = listOf(
        Account("acc_mbank", "MBANK", AccountKind.MBANK, openingMinor = 12_200L, openingOn = LocalDate.of(2026, 4, 1), isPrimary = true),
        Account("acc_cash", "Наличные", AccountKind.CASH, openingMinor = 5_000L, openingOn = LocalDate.of(2026, 4, 1)),
    )
    private val sampleCategories = listOf(
        Category("cat_food", "Продукты", CategoryKind.EXPENSE),
        Category("cat_sal", "Зарплата", CategoryKind.INCOME),
    )

    @Test
    fun homeBalanceCardShowsOnlyTransferAndNavPlusHandlesShortAndLongPressExclusively() {
        var shortClicks = 0
        var longClicks = 0
        var quickActionKind: OperationKind? = null

        val homeState = SakutaUiState(
            isLoading = false,
            snapshot = LedgerSnapshot(
                dataset = DatasetMeta(generation = 1L, revision = 1L, updatedAtEpochMs = 0L),
                settings = AppSettings(themeMode = ThemeMode.DARK),
                accounts = sampleAccounts,
                categories = sampleCategories,
                operations = emptyList(),
                postings = emptyList(),
                batches = emptyList(),
                reconciliations = emptyList(),
            ),
            homeDate = today,
            homeSummaryMonth = YearMonth.from(today),
        )

        composeRule.setContent {
            SakutaTheme(themeMode = ThemeMode.DARK) {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    HomeScreen(
                        state = homeState,
                        onSelectAccountFilter = {},
                        onToggleHideBalances = {},
                        onStepMonth = {},
                        onQuickAction = { quickActionKind = it },
                        onOpenAllHistory = {},
                        onCreateFirstAccount = { _, _, _, _ -> },
                        onOpenSummaryHistory = { _, _ -> },
                        onOpenOperation = {},
                        onRetryLoad = {},
                    )
                    LiquidGlassBottomNavBar(
                        selectedTab = SakutaTab.HOME,
                        showAddButton = true,
                        onSelectTab = {},
                        onAddClick = { shortClicks += 1 },
                        onAddLongClick = { longClicks += 1 },
                    )
                }
            }
        }

        // Balance card has Transfer capsule, and NO "Расход"/"Доход" buttons inside the balance card
        // (while MonthSummary still shows "Доходы" / "Расходы").
        composeRule.onNodeWithText("Перевод").assertIsDisplayed().performClick()
        assertEquals(OperationKind.TRANSFER, quickActionKind)
        assertEquals(0, composeRule.onAllNodesWithText("Расход").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Доход").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Доходы").assertIsDisplayed()
        composeRule.onNodeWithText("Расходы").assertIsDisplayed()

        // Short tap on "+" fires only short click.
        composeRule.onNodeWithContentDescription("Добавить операцию").performClick()
        assertEquals(1, shortClicks)
        assertEquals(0, longClicks)

        // Long tap on "+" fires only long click (never both!).
        composeRule.onNodeWithContentDescription("Добавить операцию").performTouchInput { longClick() }
        assertEquals(1, shortClicks)
        assertEquals(1, longClicks)
    }

    @Test
    fun operationEditorRedesignedLayoutValidatesAmountSwitchesTypesAndWorksAcrossSizesAndThemes() {
        var editorState by mutableStateOf(
            OperationEditorState(
                loadPhase = EditorLoadPhase.READY,
                kind = OperationKind.EXPENSE,
                amountRaw = "",
                accountId = "acc_mbank",
                targetAccountId = "acc_cash",
                occurredOn = today,
                baselineOccurredOn = today,
            ),
        )
        var submittedCount = 0
        var closedCount = 0

        composeRule.setContent {
            SakutaTheme(themeMode = ThemeMode.DARK) {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    OperationEditorScreen(
                        state = editorState,
                        accounts = sampleAccounts,
                        categories = sampleCategories,
                        today = today,
                        onClose = { closedCount += 1 },
                        onAfterSaveClose = {},
                        onKindChange = { kind ->
                            editorState = editorState.copy(
                                kind = kind,
                                targetAccountId = if (kind == OperationKind.TRANSFER) "acc_cash" else null,
                            )
                        },
                        onAmountChange = { editorState = editorState.copy(amountRaw = it) },
                        onAccountChange = { editorState = editorState.copy(accountId = it) },
                        onTargetAccountChange = { editorState = editorState.copy(targetAccountId = it) },
                        onCategoryChange = { editorState = editorState.copy(categoryId = it) },
                        onDateChange = { editorState = editorState.copy(occurredOn = it) },
                        onNoteChange = { editorState = editorState.copy(note = it) },
                        onFeeChange = { editorState = editorState.copy(feeRaw = it) },
                        onSubmit = { submittedCount += 1 },
                        onReloadConflict = {},
                        onResumeDraftConflict = {},
                        onDiscardDraftConflict = {},
                        onCancelOperation = {},
                        onCreateRefund = { _, _, _, _, _, _ -> },
                    )
                }
            }
        }

        // No "Новая операция" title and no "Вставить из буфера" text button (icon button only).
        assertEquals(0, composeRule.onAllNodesWithText("Новая операция").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Вставить из буфера").fetchSemanticsNodes().size)
        composeRule.onNodeWithContentDescription("Вставить из буфера").assertIsDisplayed()

        // Zero / empty amount blocks Save.
        composeRule.onNodeWithText("Сохранить").assertIsNotEnabled()

        // Enter "85" on keypad -> Save becomes enabled and submits.
        composeRule.onNodeWithText("8").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("5").performClick()
        composeRule.waitForIdle()
        assertEquals("85", editorState.amountRaw)
        composeRule.onNodeWithText("Сохранить").assertIsEnabled().performClick()
        assertEquals(1, submittedCount)

        // Switch to Transfer -> shows both accounts & fee; same-account transfer blocks Save.
        composeRule.onNodeWithText("Перевод").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Со счёта").assertIsDisplayed()
        composeRule.onNodeWithText("На счёт").assertIsDisplayed()
        composeRule.onNodeWithText("Комиссия").assertIsDisplayed()

        editorState = editorState.copy(targetAccountId = editorState.accountId)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Сохранить").assertIsNotEnabled()

        // Close button triggers onClose.
        composeRule.onNodeWithContentDescription("Закрыть").performClick()
        assertEquals(1, closedCount)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp-xxhdpi")
    fun operationEditorSupportsNarrow320dpLargeFont13xLongAmountAndLightTheme() {
        val state = OperationEditorState(
            loadPhase = EditorLoadPhase.READY,
            kind = OperationKind.EXPENSE,
            amountRaw = "999999999,99",
            accountId = "acc_mbank",
            occurredOn = today,
            baselineOccurredOn = today,
            note = "Длинный комментарий для проверки переноса строк на узком экране",
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.3f)) {
                SakutaTheme(themeMode = ThemeMode.LIGHT) {
                    Box(modifier = Modifier.size(320.dp, 640.dp)) {
                        OperationEditorScreen(
                            state = state,
                            accounts = sampleAccounts,
                            categories = sampleCategories,
                            today = today,
                            onClose = {},
                            onAfterSaveClose = {},
                            onKindChange = {},
                            onAmountChange = {},
                            onAccountChange = {},
                            onTargetAccountChange = {},
                            onCategoryChange = {},
                            onDateChange = {},
                            onNoteChange = {},
                            onFeeChange = {},
                            onSubmit = {},
                            onReloadConflict = {},
                            onResumeDraftConflict = {},
                            onDiscardDraftConflict = {},
                            onCancelOperation = {},
                            onCreateRefund = { _, _, _, _, _, _ -> },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithContentDescription("Вставить из буфера").assertIsDisplayed()
        composeRule.onNodeWithText("Сохранить").assertIsEnabled()
    }

    @Test
    fun backupRestoreScreenUsesActiveOperationsCountShowsUnknownMetadataAndResponsiveBalancePreview() {
        val countsWithCancelled = SnapshotCounts(
            accounts = 1,
            categories = 0,
            operations = 4, // 3 cancelled + 1 active
            postings = 4,
            importBatches = 0,
            importRows = 0,
            allocations = 0,
            reconciliations = 0,
            hasSettings = true,
        )
        val totalsActive = SnapshotTotals(
            activeAccountsCount = 1,
            activeOperationsCount = 1,
            activeAccountsBalanceMinor = 12_200L,
            allAccountsBalanceMinor = 12_200L,
        )
        val dummySnapshot = FullLedgerSnapshot(
            snapshotFormatVersion = 2,
            exportedAtEpochMs = 1_700_000_000_000L,
            currency = "KGS",
            counts = countsWithCancelled,
            totals = totalsActive,
            accounts = emptyList(),
            categories = emptyList(),
            operations = emptyList(),
            postings = emptyList(),
            importBatches = emptyList(),
            importRows = emptyList(),
            allocations = emptyList(),
            reconciliations = emptyList(),
            settings = null,
        )
        val preview = RestorePreview(
            exportedAtEpochMs = 1_700_000_000_000L,
            currency = "KGS",
            snapshotFormatVersion = 2,
            capturedGeneration = 1L,
            capturedRevision = 1L,
            backupCounts = countsWithCancelled.copy(operations = 3),
            backupTotals = totalsActive.copy(activeOperationsCount = 0, activeAccountsBalanceMinor = -1_234_567_890L),
            diff = RestoreDiff(
                current = LedgerSummaryStats(1, 1, 0, 4, 1, 0, 0, 12_200L, 12_200L),
                backup = LedgerSummaryStats(1, 1, 0, 3, 0, 0, 0, -1_234_567_890L, -1_234_567_890L),
                differences = listOf("Итоговый остаток изменится"),
            ),
            snapshot = dummySnapshot,
        )

        var uiState by mutableStateOf(
            BackupUiState(
                mode = BackupMode.RESTORE,
                restorePreview = preview,
                lastExportResult = BackupExportResult(1_700_000_000_000L, 100L, 150L, countsWithCancelled, totalsActive),
                lastRestoreResult = RestoreResult(2L, 1L, 1_700_000_000_000L, countsWithCancelled.copy(operations = 3), totalsActive.copy(activeOperationsCount = 0)),
                latestSafetyBackup = SafetyBackupInfo(
                    file = File("/tmp/safety.sktb"),
                    createdAtEpochMs = 1_700_000_000_000L,
                    counts = countsWithCancelled,
                    totals = totalsActive,
                    metadataVerified = true,
                ),
            ),
        )
        var hideBalances by mutableStateOf(false)

        composeRule.setContent {
            SakutaTheme(themeMode = ThemeMode.DARK) {
                Box(modifier = Modifier.size(340.dp, 900.dp)) {
                    BackupRestoreScreen(
                        state = uiState,
                        hideBalances = hideBalances,
                        onClose = {},
                        onSelectMode = {},
                        onExportPasswordChange = {},
                        onExportPasswordConfirmChange = {},
                        onToggleExportPasswordVisible = {},
                        onToggleExportConfirmVisible = {},
                        onRequestCreateBackup = {},
                        onRequestPickRestoreFile = {},
                        onRestorePasswordChange = {},
                        onToggleRestorePasswordVisible = {},
                        onStartRestorePreview = {},
                        onConfirmRestore = {},
                        onClearPreview = {},
                        onCancelOperation = {},
                    )
                }
            }
        }

        // Balance preview renders separate label + full negative amount without truncation.
        val expectedNegative = MoneyParser.formatKgs(-1_234_567_890L)
        composeRule.onNodeWithText("Итоговый остаток").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(expectedNegative, substring = true).performScrollTo().assertIsDisplayed()

        // Never displays cancelled counts 3 or 4 as active operations in user summary strings!
        assertEquals(0, composeRule.onAllNodesWithText("Операций: 3", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Операций: 4", substring = true).fetchSemanticsNodes().size)

        // Unknown metadata shows "Нет данных" instead of fabricated zeros.
        uiState = uiState.copy(
            restorePreview = null,
            latestSafetyBackup = uiState.latestSafetyBackup!!.copy(metadataVerified = false),
        )
        composeRule.waitForIdle()
        assertTrue(
            composeRule.onAllNodesWithText("Нет данных", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )

        // hideBalances masks amounts cleanly.
        hideBalances = true
        uiState = uiState.copy(
            restorePreview = preview,
            latestSafetyBackup = uiState.latestSafetyBackup!!.copy(metadataVerified = true),
        )
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithText("12 345 678,90", substring = true).fetchSemanticsNodes().size)
    }
}
