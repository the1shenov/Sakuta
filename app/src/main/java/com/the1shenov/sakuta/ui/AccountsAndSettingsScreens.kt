package com.the1shenov.sakuta.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.the1shenov.sakuta.data.HomeSection
import com.the1shenov.sakuta.data.ThemeMode
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.MoneyParser
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountsScreen(
    state: SakutaUiState,
    onCreateAccount: (name: String, kind: AccountKind, openingRaw: String, openingOn: LocalDate) -> Unit,
    onRenameAccount: (String, String) -> Unit,
    onToggleHidden: (String, Boolean) -> Unit,
    onSetPrimary: (String) -> Unit,
    onArchiveOrDelete: (String) -> Unit,
) {
    val snap = state.snapshot ?: return
    val summary = SakutaViewModel.computeHomeSummary(state)
    val balancesById = summary?.accountBalances?.associateBy { it.account.id }.orEmpty()
    val cardBorder = LocalSakutaColors.current.cardBorder

    var showCreateDialog by remember { mutableStateOf(false) }
    var renameTargetId by remember { mutableStateOf<String?>(null) }
    var renameValue by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "add_account_btn") {
            OutlinedButton(
                onClick = { showCreateDialog = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text("Добавить счёт")
            }
        }

        items(snap.accounts, key = { it.id }) { acc ->
            val balUi = balancesById[acc.id]
            val batches = snap.batches.filter { it.accountId == acc.id }
            val recs = snap.reconciliations.filter { it.accountId == acc.id }
            val isPrimary = snap.settings.primaryAccountId == acc.id || acc.isPrimary

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, cardBorder),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = acc.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        val balText = when {
                            acc.archived -> "В архиве"
                            balUi?.balanceMinorOrNull == null -> "Неполная история"
                            else -> MoneyParser.formatKgs(balUi.balanceMinorOrNull)
                        }
                        Text(
                            text = balText,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    val badges = buildList {
                        add(SakutaFormatters.accountKindLabel(acc.kind))
                        if (isPrimary) add("Основной")
                        if (acc.hiddenOnHome) add("Скрыт на Главной")
                        if (acc.archived) add("Архив")
                    }.joinToString(" · ")
                    Text(
                        text = badges,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Text(
                        text = "Импортов: ${batches.size} · Сверок: ${recs.size}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    recs.firstOrNull()?.let { latest ->
                        Text(
                            text = "Последняя сверка: ${SakutaFormatters.reconciliationStatusLabel(latest.status)} до ${SakutaFormatters.formatShortDate(latest.periodEnd)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (!acc.archived) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    renameTargetId = acc.id
                                    renameValue = acc.name
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Переименовать") }

                            OutlinedButton(
                                onClick = { onToggleHidden(acc.id, !acc.hiddenOnHome) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(if (acc.hiddenOnHome) "Показать" else "Скрыть") }

                            if (!isPrimary) {
                                OutlinedButton(
                                    onClick = { onSetPrimary(acc.id) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("Сделать основным") }
                            }

                            OutlinedButton(
                                onClick = { onArchiveOrDelete(acc.id) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("В архив / удалить") }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateAccountDialog(
            today = state.homeDate,
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, kind, openingRaw ->
                onCreateAccount(name, kind, openingRaw, state.homeDate)
                showCreateDialog = false
            },
        )
    }

    renameTargetId?.let { targetId ->
        AlertDialog(
            onDismissRequest = { renameTargetId = null },
            title = { Text("Переименовать счёт") },
            text = {
                OutlinedTextField(
                    value = renameValue,
                    onValueChange = { renameValue = it },
                    label = { Text("Новое название") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    onRenameAccount(targetId, renameValue)
                    renameTargetId = null
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { renameTargetId = null }) { Text("Отмена") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreateAccountDialog(
    today: LocalDate,
    onDismiss: () -> Unit,
    onConfirm: (name: String, kind: AccountKind, openingRaw: String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(AccountKind.CASH) }
    var openingRaw by rememberSaveable { mutableStateOf("0") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новый счёт") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccountKind.entries.forEach { k ->
                        FilterChip(
                            selected = kind == k,
                            onClick = { kind = k },
                            label = { Text(SakutaFormatters.accountKindLabel(k)) },
                        )
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = openingRaw,
                    onValueChange = { openingRaw = it },
                    label = { Text("Начальный остаток на ${SakutaFormatters.formatShortDate(today)}") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(name, kind, openingRaw) }) { Text("Создать") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: SakutaUiState,
    onClose: () -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetRecentLimit: (Int) -> Unit,
    onMoveSection: (HomeSection, Int) -> Unit,
    onResetHomeView: () -> Unit,
    onCreateCategory: (String, CategoryKind) -> Unit,
    onRenameCategory: (String, String) -> Unit,
    onArchiveOrDeleteCategory: (String) -> Unit,
) {
    val settings = state.settings
    val categories = state.snapshot?.categories.orEmpty()
    val cardBorder = LocalSakutaColors.current.cardBorder

    var newCatName by rememberSaveable { mutableStateOf("") }
    var newCatKind by rememberSaveable { mutableStateOf(CategoryKind.EXPENSE) }
    var renameCatId by remember { mutableStateOf<String?>(null) }
    var renameCatValue by remember { mutableStateOf("") }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
                title = { Text("Настройки") },
                navigationIcon = {
                    TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Назад", color = MaterialTheme.colorScheme.onBackground)
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "theme_section") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, cardBorder),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Тема оформления", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ThemeMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = settings.themeMode == mode,
                                    onClick = { onSetThemeMode(mode) },
                                    label = { Text(SakutaFormatters.themeModeLabel(mode)) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                }
            }

            item(key = "home_view_section") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, cardBorder),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Вид «Главной»", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        Text("Число недавних операций", style = MaterialTheme.typography.bodyMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(3, 5, 10, 20).forEach { limit ->
                                FilterChip(
                                    selected = settings.recentLimit == limit,
                                    onClick = { onSetRecentLimit(limit) },
                                    label = { Text("$limit") },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        Text("Порядок блоков", style = MaterialTheme.typography.bodyMedium)
                        settings.homeSectionOrder.forEachIndexed { idx, sec ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = SakutaFormatters.homeSectionLabel(sec),
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.weight(1f),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(
                                        onClick = { onMoveSection(sec, -1) },
                                        enabled = idx > 0,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text("↑") }
                                    TextButton(
                                        onClick = { onMoveSection(sec, +1) },
                                        enabled = idx < settings.homeSectionOrder.lastIndex,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text("↓") }
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = onResetHomeView,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text("Сбросить вид (журнал не меняется)")
                        }
                    }
                }
            }

            item(key = "categories_create") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, cardBorder),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Категории", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = newCatKind == CategoryKind.EXPENSE,
                                onClick = { newCatKind = CategoryKind.EXPENSE },
                                label = { Text("Расход") },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                            FilterChip(
                                selected = newCatKind == CategoryKind.INCOME,
                                onClick = { newCatKind = CategoryKind.INCOME },
                                label = { Text("Доход") },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                        OutlinedTextField(
                            value = newCatName,
                            onValueChange = { newCatName = it },
                            label = { Text("Новая категория") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                onCreateCategory(newCatName, newCatKind)
                                newCatName = ""
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text("Добавить категорию") }
                    }
                }
            }

            items(categories, key = { it.id }) { cat ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, cardBorder),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = cat.name + if (cat.archived) " (Архив)" else "",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        if (!cat.archived) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        renameCatId = cat.id
                                        renameCatValue = cat.name
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("Переименовать") }
                                OutlinedButton(
                                    onClick = { onArchiveOrDeleteCategory(cat.id) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("В архив / удалить") }
                            }
                        }
                    }
                }
            }
        }
    }

    renameCatId?.let { id ->
        AlertDialog(
            onDismissRequest = { renameCatId = null },
            title = { Text("Переименовать категорию") },
            text = {
                OutlinedTextField(
                    value = renameCatValue,
                    onValueChange = { renameCatValue = it },
                    label = { Text("Название") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    onRenameCategory(id, renameCatValue)
                    renameCatId = null
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { renameCatId = null }) { Text("Отмена") }
            },
        )
    }
}
