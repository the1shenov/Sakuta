package com.the1shenov.sakuta.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.the1shenov.sakuta.SakutaApp
import com.the1shenov.sakuta.domain.OperationKind

private enum class OverlayRoute {
    NONE,
    EDITOR,
    SETTINGS,
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as SakutaApp
        setContent {
            val mainVm: SakutaViewModel = viewModel(factory = SakutaViewModel.factory(app.repository))
            val editorVm: OperationEditorViewModel = viewModel(
                factory = OperationEditorViewModel.factory(app.repository, app.draftStore),
            )
            val state by mainVm.uiState.collectAsStateWithLifecycle()
            val editorState by editorVm.state.collectAsStateWithLifecycle()

            SakutaTheme(themeMode = state.settings.themeMode) {
                SakutaRoot(
                    state = state,
                    editorState = editorState,
                    mainVm = mainVm,
                    editorVm = editorVm,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SakutaRoot(
    state: SakutaUiState,
    editorState: OperationEditorState,
    mainVm: SakutaViewModel,
    editorVm: OperationEditorViewModel,
) {
    var overlay by rememberSaveable { mutableStateOf(OverlayRoute.NONE) }
    val historyListState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }

    val openNewOperation: (OperationKind) -> Unit = { initialKind ->
        val defaultAcc = state.settings.primaryAccountId
            ?.takeIf { id -> state.activeAccounts.any { it.id == id } }
            ?: state.activeAccounts.firstOrNull()?.id
        editorVm.openNew(defaultAcc, initialKind)
        overlay = OverlayRoute.EDITOR
    }

    BackHandler(enabled = overlay != OverlayRoute.NONE) {
        overlay = OverlayRoute.NONE
    }

    LaunchedEffect(overlay, state.activeAccounts) {
        mainVm.refreshToday()
        if (overlay == OverlayRoute.EDITOR) {
            val defaultAcc = state.settings.primaryAccountId
                ?.takeIf { id -> state.activeAccounts.any { it.id == id } }
                ?: state.activeAccounts.firstOrNull()?.id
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
                onClose = { overlay = OverlayRoute.NONE },
                onSetThemeMode = mainVm::setThemeMode,
                onSetRecentLimit = mainVm::setRecentLimit,
                onMoveSection = mainVm::moveHomeSection,
                onResetHomeView = mainVm::resetHomeView,
                onCreateCategory = mainVm::createCategory,
                onRenameCategory = mainVm::renameCategory,
                onArchiveOrDeleteCategory = mainVm::archiveOrDeleteCategory,
            )
        }

        OverlayRoute.EDITOR -> {
            OperationEditorScreen(
                state = editorState,
                accounts = state.activeAccounts,
                categories = state.snapshot?.categories.orEmpty(),
                today = state.homeDate,
                onClose = { overlay = OverlayRoute.NONE },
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
                onCancelOperation = editorVm::cancelEditingOperation,
                onCreateRefund = mainVm::createRefund,
            )
        }

        OverlayRoute.NONE -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            ) {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    topBar = {
                        TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background,
                                titleContentColor = MaterialTheme.colorScheme.onBackground,
                            ),
                            title = {
                                Text(
                                    text = when (state.selectedTab) {
                                        SakutaTab.HOME -> "Sakuta"
                                        SakutaTab.HISTORY -> "История"
                                        SakutaTab.ACCOUNTS -> "Счета"
                                    },
                                    fontWeight = FontWeight.Bold,
                                )
                            },
                            actions = {
                                TextButton(
                                    onClick = { overlay = OverlayRoute.SETTINGS },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Настройки", color = MaterialTheme.colorScheme.onBackground)
                                }
                            },
                        )
                    },
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier.padding(bottom = 84.dp),
                        )
                    },
                ) { innerPadding ->
                    Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                        when (state.selectedTab) {
                            SakutaTab.HOME -> HomeScreen(
                                state = state,
                                onSelectAccountFilter = mainVm::setHomeAccountFilter,
                                onStepMonth = { delta -> mainVm.setHomeDate(state.homeDate.plusMonths(delta.toLong())) },
                                onQuickAction = openNewOperation,
                                onOpenAccountsTab = { mainVm.selectTab(SakutaTab.ACCOUNTS) },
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
                            )
                        }
                    }
                }

                // iOS-style floating monochrome pill navigation bar with centered "+" button.
                IosFloatingNavBar(
                    selectedTab = state.selectedTab,
                    showAddButton = !state.needsOnboarding && state.snapshot != null,
                    onSelectTab = mainVm::selectTab,
                    onAddClick = { openNewOperation(OperationKind.EXPENSE) },
                    onSettingsClick = { overlay = OverlayRoute.SETTINGS },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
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
private fun IosFloatingNavBar(
    selectedTab: SakutaTab,
    showAddButton: Boolean,
    onSelectTab: (SakutaTab) -> Unit,
    onAddClick: () -> Unit,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = LocalSakutaColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(34.dp),
        color = semantic.navPillBackground,
        border = BorderStroke(1.dp, semantic.cardBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IosNavPillItem(
                label = "Главная",
                selected = selectedTab == SakutaTab.HOME,
                onClick = { onSelectTab(SakutaTab.HOME) },
                modifier = Modifier.weight(1f),
            )
            IosNavPillItem(
                label = "История",
                selected = selectedTab == SakutaTab.HISTORY,
                onClick = { onSelectTab(SakutaTab.HISTORY) },
                modifier = Modifier.weight(1f),
            )
            if (showAddButton) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .semantics { contentDescription = "Добавить операцию" }
                        .clickable(onClick = onAddClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "+",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
            IosNavPillItem(
                label = "Счета",
                selected = selectedTab == SakutaTab.ACCOUNTS,
                onClick = { onSelectTab(SakutaTab.ACCOUNTS) },
                modifier = Modifier.weight(1f),
            )
            IosNavPillItem(
                label = "Опции",
                selected = false,
                onClick = onSettingsClick,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun IosNavPillItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = fg,
            maxLines = 1,
        )
    }
}
