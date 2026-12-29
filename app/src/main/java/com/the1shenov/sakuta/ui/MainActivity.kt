package com.the1shenov.sakuta.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.the1shenov.sakuta.SakutaApp
import com.the1shenov.sakuta.data.MbankImportService
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.ui.design.GlassIntensity
import com.the1shenov.sakuta.ui.design.LiquidGlassSurface
import com.the1shenov.sakuta.ui.design.LocalSakutaPalette
import com.the1shenov.sakuta.ui.design.SakutaIcons
import com.the1shenov.sakuta.ui.design.SakutaMotion
import com.the1shenov.sakuta.ui.design.SakutaRadii
import com.the1shenov.sakuta.ui.design.SakutaSpacing
import com.the1shenov.sakuta.ui.design.pressScaleClickable
import com.the1shenov.sakuta.ui.design.pressScaleCombinedClickable
import com.the1shenov.sakuta.ui.design.rememberAnimationsEnabled

private enum class OverlayRoute {
    NONE,
    EDITOR,
    SETTINGS,
    BACKUP,
    IMPORT,
}

private class LocalStatementPicker : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as SakutaApp
        val versionDisplay = runCatching {
            val info = packageManager.getPackageInfo(packageName, 0)
            val code = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            "${info.versionName ?: "unknown"} ($code)"
        }.getOrDefault("unknown")

        setContent {
            val mainVm: SakutaViewModel = viewModel(
                factory = SakutaViewModel.factory(app.repository, app.uiPreferences),
            )
            val editorVm: OperationEditorViewModel = viewModel(
                factory = OperationEditorViewModel.factory(app.repository, app.draftStore),
            )
            val backupVm: BackupViewModel = viewModel(
                factory = BackupViewModel.factory(app.backupService, app.contentResolver),
            )
            val importVm: ImportViewModel = viewModel(
                factory = remember(app) { ImportViewModel.factory(MbankImportService(app.database), app.contentResolver) },
            )
            val state by mainVm.uiState.collectAsStateWithLifecycle()
            val editorState by editorVm.state.collectAsStateWithLifecycle()
            val backupState by backupVm.state.collectAsStateWithLifecycle()

            SakutaTheme(themeMode = state.settings.themeMode) {
                SakutaRoot(
                    state = state,
                    editorState = editorState,
                    backupState = backupState,
                    versionDisplay = versionDisplay,
                    mainVm = mainVm,
                    editorVm = editorVm,
                    backupVm = backupVm,
                    importVm = importVm,
                )
            }
        }
    }
}

@Composable
private fun SakutaRoot(
    state: SakutaUiState,
    editorState: OperationEditorState,
    backupState: BackupUiState,
    versionDisplay: String,
    mainVm: SakutaViewModel,
    editorVm: OperationEditorViewModel,
    backupVm: BackupViewModel,
    importVm: ImportViewModel,
) {
    val palette = LocalSakutaPalette.current
    var overlay by rememberSaveable { mutableStateOf(OverlayRoute.NONE) }
    val historyListState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri != null) {
            backupVm.startExport(uri)
        }
    }

    val exportSafetyBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri != null) {
            backupVm.exportSafetyBackup(uri)
        }
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            backupVm.onRestoreFileSelected(uri)
        }
    }

    val openStatement = rememberLauncherForActivityResult(remember { LocalStatementPicker() }) { uri ->
        if (uri != null && overlay == OverlayRoute.IMPORT) importVm.read(uri)
    }
    val backFromImport: () -> Unit = {
        if (importVm.back()) overlay = OverlayRoute.NONE
    }

    val openNewOperation: (OperationKind) -> Unit = { initialKind ->
        val defaultAcc = state.resolveDefaultAccountIdForNewOperation()
        editorVm.openNew(defaultAcc, initialKind)
        overlay = OverlayRoute.EDITOR
    }

    val closeEditorExplicitly: () -> Unit = {
        editorVm.onExplicitClose {
            overlay = OverlayRoute.NONE
        }
    }

    val closeBackupScreen: () -> Unit = {
        if (backupVm.onScreenClosed()) {
            overlay = OverlayRoute.SETTINGS
        }
    }

    BackHandler(enabled = overlay != OverlayRoute.NONE) {
        when (overlay) {
            OverlayRoute.EDITOR -> closeEditorExplicitly()
            OverlayRoute.BACKUP -> closeBackupScreen()
            OverlayRoute.IMPORT -> backFromImport()
            OverlayRoute.SETTINGS -> overlay = OverlayRoute.NONE
            OverlayRoute.NONE -> Unit
        }
    }

    LaunchedEffect(overlay) {
        mainVm.refreshToday()
        if (overlay == OverlayRoute.EDITOR) {
            val defaultAcc = state.resolveDefaultAccountIdForNewOperation()
            editorVm.restoreIfNeeded(defaultAcc)
        }
    }

    LaunchedEffect(state.actionError, state.actionMessage) {
        val msg = state.actionError ?: state.actionMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            mainVm.clearBanner()
        }
    }

    when (overlay) {
        OverlayRoute.SETTINGS -> {
            SettingsScreen(
                state = state,
                versionDisplay = versionDisplay,
                onClose = { overlay = OverlayRoute.NONE },
                onOpenBackup = { overlay = OverlayRoute.BACKUP },
                onSetThemeMode = mainVm::setThemeMode,
                onSetRecentLimit = mainVm::setRecentLimit,
                onMoveSection = mainVm::moveHomeSection,
                onReorderSections = mainVm::reorderHomeSections,
                onResetHomeView = mainVm::resetHomeView,
                onCreateCategory = mainVm::createCategory,
                onRenameCategory = mainVm::renameCategory,
                onArchiveOrDeleteCategory = mainVm::archiveOrDeleteCategory,
            )
        }

        OverlayRoute.BACKUP -> {
            BackupRestoreScreen(
                state = backupState,
                hideBalances = state.hideBalances,
                onClose = closeBackupScreen,
                onSelectMode = backupVm::setMode,
                onExportPasswordChange = backupVm::onExportPasswordChange,
                onExportPasswordConfirmChange = backupVm::onExportPasswordConfirmChange,
                onToggleExportPasswordVisible = backupVm::toggleExportPasswordVisible,
                onToggleExportConfirmVisible = backupVm::toggleExportConfirmVisible,
                onRequestCreateBackup = {
                    if (backupVm.validateExportBeforePicker()) {
                        createBackupLauncher.launch(backupVm.defaultExportFileName())
                    }
                },
                onRequestPickRestoreFile = {
                    openBackupLauncher.launch(arrayOf("application/octet-stream", "*/*"))
                },
                onRestorePasswordChange = backupVm::onRestorePasswordChange,
                onToggleRestorePasswordVisible = backupVm::toggleRestorePasswordVisible,
                onStartRestorePreview = backupVm::startRestorePreview,
                onConfirmRestore = backupVm::confirmRestore,
                onClearPreview = backupVm::clearPreview,
                onCancelOperation = { backupVm.cancelActiveOperation() },
                onSelectSafetyBackupForRestore = backupVm::selectSafetyBackupForRestore,
                onRequestExportSafetyBackup = {
                    exportSafetyBackupLauncher.launch(backupVm.defaultSafetyExportFileName())
                },
                onDeleteSafetyBackup = backupVm::deleteLatestSafetyBackup,
            )
        }

        OverlayRoute.IMPORT -> {
            val importState by importVm.state.collectAsStateWithLifecycle()
            ImportScreen(
                state = importState,
                ledger = state.snapshot,
                hideBalances = state.hideBalances,
                onBack = backFromImport,
                onSelectAccount = importVm::selectAccount,
                onPickFile = {
                    try {
                        // A provider may assign any MIME type to an XLS file.
                        openStatement.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        importVm.pickerUnavailable()
                    } catch (_: SecurityException) {
                        importVm.pickerUnavailable()
                    }
                },
                onChoose = importVm::choose,
                onReview = importVm::review,
                onAcknowledge = importVm::acknowledge,
                onConfirm = importVm::confirm,
            )
        }

        OverlayRoute.EDITOR -> {
            OperationEditorScreen(
                state = editorState,
                accounts = state.activeAccounts,
                categories = state.snapshot?.categories.orEmpty(),
                today = state.homeDate,
                hideBalances = state.hideBalances,
                onClose = closeEditorExplicitly,
                onAfterSaveClose = { overlay = OverlayRoute.NONE },
                onKindChange = editorVm::onKindChange,
                onAmountChange = editorVm::onAmountChange,
                onAccountChange = editorVm::onAccountChange,
                onTargetAccountChange = editorVm::onTargetAccountChange,
                onCategoryChange = editorVm::onCategoryChange,
                onDateChange = editorVm::onDateChange,
                onNoteChange = editorVm::onNoteChange,
                onFeeChange = editorVm::onFeeChange,
                onSubmit = editorVm::submit,
                onReloadConflict = editorVm::reloadForEditAfterConflict,
                onResumeDraftConflict = editorVm::resumeConflictingDraft,
                onDiscardDraftConflict = editorVm::discardConflictingDraftAndStartNew,
                onCancelOperation = editorVm::cancelEditingOperation,
                onCreateRefund = mainVm::createRefund,
            )
        }

        OverlayRoute.NONE -> {
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            var showQuickAddMenu by remember { mutableStateOf(false) }
            BackHandler(enabled = showQuickAddMenu) {
                showQuickAddMenu = false
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.background),
            ) {
                Scaffold(
                    containerColor = palette.background,
                    topBar = {
                        SakutaCompactTopBar(
                            title = when (state.selectedTab) {
                                SakutaTab.HOME -> "Sakuta"
                                SakutaTab.HISTORY -> "История"
                                SakutaTab.ACCOUNTS -> "Счета"
                                SakutaTab.ANALYTICS -> "Аналитика"
                            },
                            onOpenSettings = {
                                showQuickAddMenu = false
                                overlay = OverlayRoute.SETTINGS
                            },
                        )
                    },
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier.padding(bottom = 100.dp),
                        )
                    },
                ) { innerPadding ->
                    Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                        AnimatedContent(
                            targetState = state.selectedTab,
                            transitionSpec = {
                                fadeIn(SakutaMotion.standardTween()) togetherWith fadeOut(SakutaMotion.standardTween())
                            },
                            label = "tabTransition",
                        ) { tab ->
                            when (tab) {
                                SakutaTab.HOME -> HomeScreen(
                                    state = state,
                                    onSelectAccountFilter = mainVm::setHomeAccountFilter,
                                    onToggleHideBalances = mainVm::toggleHideBalances,
                                    onStepMonth = { delta -> mainVm.stepHomeSummaryMonth(delta.toLong()) },
                                    onQuickAction = openNewOperation,
                                    onOpenAllHistory = { mainVm.selectTab(SakutaTab.HISTORY) },
                                    onCreateFirstAccount = { name, kind, openingRaw, date ->
                                        mainVm.createAccount(name, kind, openingRaw, date, makePrimary = true)
                                    },
                                    onOpenSummaryHistory = mainVm::openHistoryFromSummary,
                                    onOpenOperation = { opId ->
                                        editorVm.openForEdit(opId)
                                        overlay = OverlayRoute.EDITOR
                                    },
                                    onRetryLoad = mainVm::retryLoad,
                                )

                                SakutaTab.HISTORY -> HistoryScreen(
                                    state = state,
                                    listState = historyListState,
                                    onUpdateFilter = mainVm::updateHistoryFilter,
                                    onResetFilter = mainVm::resetHistoryFilter,
                                    onOpenOperation = { opId ->
                                        editorVm.openForEdit(opId)
                                        overlay = OverlayRoute.EDITOR
                                    },
                                )

                                SakutaTab.ACCOUNTS -> AccountsScreen(
                                    state = state,
                                    onCreateAccount = { name, kind, openingRaw, date ->
                                        mainVm.createAccount(name, kind, openingRaw, date)
                                    },
                                    onRenameAccount = mainVm::renameAccount,
                                    onToggleHidden = mainVm::toggleAccountHidden,
                                    onSetPrimary = mainVm::setPrimaryAccount,
                                    onArchiveOrDelete = mainVm::archiveOrDeleteAccount,
                                    onOpenImport = { id ->
                                        if (id != null) importVm.selectAccount(id)
                                        overlay = OverlayRoute.IMPORT
                                    },
                                )

                                SakutaTab.ANALYTICS -> AnalyticsScreen(
                                    state = state,
                                    onSelectPeriod = mainVm::setAnalyticsPeriod,
                                    onStepPeriod = mainVm::stepAnalyticsPeriod,
                                    onSelectAccountFilter = mainVm::setHomeAccountFilter,
                                    onOpenCategoryHistory = { fromDate, toDate, catFilter ->
                                        mainVm.openHistoryForPeriod(
                                            fromDate = fromDate,
                                            toDate = toDate,
                                            kinds = setOf(OperationKind.EXPENSE, OperationKind.FEE, OperationKind.REFUND),
                                            categoryFilter = catFilter,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }

                // Compact quick-add choice popup on long press of "+".
                if (showQuickAddMenu && !imeVisible) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = if (palette.isDark) 0.45f else 0.20f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { showQuickAddMenu = false },
                            ),
                    )
                    QuickAddKindMenu(
                        onSelectKind = { kind ->
                            showQuickAddMenu = false
                            openNewOperation(kind)
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 96.dp, start = 24.dp, end = 24.dp),
                    )
                }

                // Hide floating Liquid Glass nav bar cleanly when keyboard is open (e.g. searching in History).
                if (!imeVisible) {
                    LiquidGlassBottomNavBar(
                        selectedTab = state.selectedTab,
                        showAddButton = !state.needsOnboarding && state.snapshot != null,
                        onSelectTab = { tab ->
                            showQuickAddMenu = false
                            mainVm.selectTab(tab)
                        },
                        onAddClick = {
                            showQuickAddMenu = false
                            openNewOperation(OperationKind.EXPENSE)
                        },
                        onAddLongClick = {
                            showQuickAddMenu = true
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(horizontal = SakutaSpacing.navEdgePadding, vertical = 10.dp),
                    )
                }
            }
        }
    }

    if (state.promptPrimaryAfterArchive && state.activeAccounts.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = mainVm::dismissPrimaryPrompt,
            title = { Text("Выберите основной счёт") },
            text = {
                Column {
                    Text("Прежний основной счёт отправлен в архив. Выберите новый основной счёт:")
                    state.activeAccounts.forEach { acc ->
                        TextButton(
                            onClick = { mainVm.setPrimaryAccount(acc.id) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(acc.name)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = mainVm::dismissPrimaryPrompt) { Text("Позже") }
            },
        )
    }
}

@Composable
private fun SakutaCompactTopBar(
    title: String,
    onOpenSettings: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.background)
            .statusBarsPadding()
            .padding(horizontal = SakutaSpacing.lg, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = palette.primaryText,
        )
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .pressScaleClickable { onOpenSettings() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = SakutaIcons.Settings,
                contentDescription = "Настройки",
                tint = palette.primaryText,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
internal fun QuickAddKindMenu(
    onSelectKind: (OperationKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalSakutaPalette.current
    LiquidGlassSurface(
        modifier = modifier.width(236.dp),
        cornerRadius = 22.dp,
        intensity = GlassIntensity.PROMINENT,
    ) {
        Column(
            modifier = Modifier.padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            listOf(
                Triple(OperationKind.EXPENSE, "Расход", SakutaIcons.ExpenseArrow),
                Triple(OperationKind.INCOME, "Доход", SakutaIcons.IncomeArrow),
                Triple(OperationKind.TRANSFER, "Перевод", SakutaIcons.Transfer),
            ).forEach { (kind, label, icon) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .pressScaleClickable { onSelectKind(kind) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = palette.primaryText,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.primaryText,
                    )
                }
            }
        }
    }
}

/**
 * Floating iOS Liquid Glass capsule bottom navigation:
 * Главная | История | (+) | Счета | Аналитика
 *
 * - Smooth spring-animated active pill indicator.
 * - Guaranteed visual gap between active pill and centered elevated 58dp "+" button.
 * - Short press on "+" opens Expense editor; long press opens quick kind picker without firing both.
 */
@Composable
internal fun LiquidGlassBottomNavBar(
    selectedTab: SakutaTab,
    showAddButton: Boolean,
    onSelectTab: (SakutaTab) -> Unit,
    onAddClick: () -> Unit,
    onAddLongClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = LocalSakutaPalette.current
    val animationsEnabled = rememberAnimationsEnabled()

    // 5 slots: [0: Home, 1: History, 2: Plus, 3: Accounts, 4: Analytics]
    val activeSlotIndex = when (selectedTab) {
        SakutaTab.HOME -> 0
        SakutaTab.HISTORY -> 1
        SakutaTab.ACCOUNTS -> 3
        SakutaTab.ANALYTICS -> 4
    }

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        LiquidGlassSurface(
            modifier = Modifier.fillMaxWidth().testTag("navigation"),
            graphite = true,
            cornerRadius = SakutaRadii.navCapsule,
            intensity = GlassIntensity.PROMINENT,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
            ) {
                val slotWidth = maxWidth / 5f
                // Horizontal inset inside each slot guarantees a clean gap from the central "+" button.
                val pillHorizontalInset = if (slotWidth < 64.dp) 2.dp else 5.dp
                val pillWidth = (slotWidth - pillHorizontalInset * 2).coerceAtLeast(36.dp)
                val targetOffset = slotWidth * activeSlotIndex + pillHorizontalInset
                val indicatorOffset by animateDpAsState(
                    targetValue = targetOffset,
                    animationSpec = if (animationsEnabled) SakutaMotion.tabSpring() else androidx.compose.animation.core.snap(),
                    label = "navPillOffset",
                )

                // Animated floating active light capsule behind the selected tab
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(pillWidth)
                        .height(52.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(palette.primaryAccent),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NavSlotItem(
                        icon = SakutaIcons.House,
                        label = "Главная",
                        selected = selectedTab == SakutaTab.HOME,
                        onClick = { onSelectTab(SakutaTab.HOME) },
                        modifier = Modifier.weight(1f),
                    )
                    NavSlotItem(
                        icon = SakutaIcons.History,
                        label = "История",
                        selected = selectedTab == SakutaTab.HISTORY,
                        onClick = { onSelectTab(SakutaTab.HISTORY) },
                        modifier = Modifier.weight(1f),
                    )

                    // Dedicated slot for the "+" button.
                    Spacer(modifier = Modifier.weight(1f).height(52.dp))

                    NavSlotItem(
                        icon = SakutaIcons.Wallet,
                        label = "Счета",
                        selected = selectedTab == SakutaTab.ACCOUNTS,
                        onClick = { onSelectTab(SakutaTab.ACCOUNTS) },
                        modifier = Modifier.weight(1f),
                    )
                    NavSlotItem(
                        icon = SakutaIcons.Chart,
                        label = "Аналитика",
                        selected = selectedTab == SakutaTab.ANALYTICS,
                        onClick = { onSelectTab(SakutaTab.ANALYTICS) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        if (showAddButton) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(palette.primaryAccent)
                    .semantics { contentDescription = "Добавить операцию" }
                    .pressScaleCombinedClickable(
                        scaleOnPress = 0.94f,
                        onLongClick = onAddLongClick,
                        onClick = onAddClick,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = SakutaIcons.Plus,
                    contentDescription = null,
                    tint = palette.onPrimaryAccent,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

@Composable
private fun NavSlotItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalSakutaPalette.current
    val tint = if (selected) palette.onPrimaryAccent else palette.secondaryText
    Column(
        modifier = modifier
            .height(52.dp)
            .clip(RoundedCornerShape(24.dp))
            .pressScaleClickable(scaleOnPress = 0.96f) { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
