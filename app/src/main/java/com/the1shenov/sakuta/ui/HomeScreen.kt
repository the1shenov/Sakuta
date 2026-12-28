package com.the1shenov.sakuta.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.the1shenov.sakuta.data.HomeSection
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.domain.OperationKind
import java.time.LocalDate

@Composable
fun HomeScreen(
    state: SakutaUiState,
    onSelectAccountFilter: (String?) -> Unit,
    onStepMonth: (Int) -> Unit,
    onQuickAction: (OperationKind) -> Unit,
    onOpenAccountsTab: () -> Unit,
    onOpenAllHistory: () -> Unit,
    onCreateFirstAccount: (name: String, kind: AccountKind, openingRaw: String, openingOn: LocalDate) -> Unit,
    onOpenSummaryHistory: (Set<OperationKind>, CategoryFilter) -> Unit,
    onOpenOperation: (String) -> Unit,
    onRetryLoad: () -> Unit,
) {
    when {
        state.isLoading -> {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                Text("Загрузка журнала…", style = MaterialTheme.typography.bodyLarge)
            }
        }
        state.loadError != null -> {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = state.loadError,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                OutlinedButton(onClick = onRetryLoad, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Повторить")
                }
            }
        }
        state.needsOnboarding -> {
            OnboardingScreen(
                today = state.homeDate,
                onCreateAccount = onCreateFirstAccount,
            )
        }
        else -> {
            val summary = runCatching { SakutaViewModel.computeHomeSummary(state) }.getOrElse { err ->
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    Text(
                        text = err.message ?: "Ошибка расчёта итогов",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                return
            } ?: return
            val semantic = LocalSakutaColors.current
            val visibleAccounts = state.activeAccounts.filter { !it.hiddenOnHome }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                for (section in state.settings.homeSectionOrder) {
                    when (section) {
                        HomeSection.BALANCE -> item(key = "sec_balance") {
                            IosHeroBalanceCard(
                                homeDate = state.homeDate,
                                visibleAccounts = visibleAccounts,
                                selectedAccountId = state.homeAccountFilterId,
                                summary = summary,
                                onSelectAccountFilter = onSelectAccountFilter,
                                onQuickExpense = { onQuickAction(OperationKind.EXPENSE) },
                                onQuickTransfer = { onQuickAction(OperationKind.TRANSFER) },
                                onOpenAccountsTab = onOpenAccountsTab,
                            )
                        }
                        HomeSection.LAST_STATEMENT -> item(key = "sec_statement") {
                            LastStatementCard(summary = summary, cardBorder = semantic.cardBorder)
                        }
                        HomeSection.MONTH_SUMMARY -> item(key = "sec_month") {
                            MonthSummaryCard(
                                monthLabel = SakutaFormatters.formatMonth(state.homeDate),
                                summary = summary,
                                cardBorder = semantic.cardBorder,
                                onStepMonth = onStepMonth,
                                onOpenSummaryHistory = onOpenSummaryHistory,
                            )
                        }
                        HomeSection.RECENT_OPERATIONS -> item(key = "sec_recent") {
                            RecentOperationsCard(
                                rows = summary.recentOperations,
                                cardBorder = semantic.cardBorder,
                                onOpenAllHistory = onOpenAllHistory,
                                onOpenOperation = onOpenOperation,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * iOS-inspired pure white (or pure black in Light theme) Hero balance card
 * with pill account selector and 3 circular monochrome quick-action buttons.
 */
@Composable
private fun IosHeroBalanceCard(
    homeDate: LocalDate,
    visibleAccounts: List<Account>,
    selectedAccountId: String?,
    summary: HomeUiSummary,
    onSelectAccountFilter: (String?) -> Unit,
    onQuickExpense: () -> Unit,
    onQuickTransfer: () -> Unit,
    onOpenAccountsTab: () -> Unit,
) {
    val semantic = LocalSakutaColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = semantic.heroBackground,
        contentColor = semantic.heroContent,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "hero_all") {
                    HeroPillChip(
                        label = "Все счета",
                        selected = selectedAccountId == null,
                        onClick = { onSelectAccountFilter(null) },
                    )
                }
                items(visibleAccounts, key = { it.id }) { acc ->
                    HeroPillChip(
                        label = acc.name,
                        selected = selectedAccountId == acc.id,
                        onClick = { onSelectAccountFilter(acc.id) },
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "ПО ЗАПИСЯМ · ${SakutaFormatters.formatShortDate(homeDate)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = semantic.heroMuted,
                    letterSpacing = 0.6.sp,
                )
                Text(
                    text = MoneyParser.formatKgs(summary.totalBalanceMinor),
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                    color = semantic.heroContent,
                )
                if (summary.hiddenAccountsCount > 0) {
                    Text(
                        text = "Скрытые счета (${summary.hiddenAccountsCount}) включены: ${MoneyParser.formatKgs(summary.hiddenBalanceMinor)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = semantic.heroMuted,
                    )
                }
                if (summary.hasIncompleteHistory) {
                    Text(
                        text = "Неполная история на выбранную дату",
                        style = MaterialTheme.typography.bodyMedium,
                        color = semantic.heroContent,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            HorizontalDivider(color = semantic.heroChipSurface)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                HeroCircleAction(symbol = "⇄", label = "Перевод", onClick = onQuickTransfer)
                HeroCircleAction(symbol = "−", label = "Расход", onClick = onQuickExpense)
                HeroCircleAction(symbol = "•••", label = "Счета", onClick = onOpenAccountsTab)
            }
        }
    }
}

@Composable
private fun HeroPillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val semantic = LocalSakutaColors.current
    val bg = if (selected) semantic.heroContent else semantic.heroChipSurface
    val fg = if (selected) semantic.heroBackground else semantic.heroContent
    Box(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = fg,
        )
    }
}

@Composable
private fun HeroCircleAction(
    symbol: String,
    label: String,
    onClick: () -> Unit,
) {
    val semantic = LocalSakutaColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(semantic.heroContent),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = symbol,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                color = semantic.heroBackground,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = semantic.heroContent,
            fontWeight = FontWeight.Medium,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OnboardingScreen(
    today: LocalDate,
    onCreateAccount: (name: String, kind: AccountKind, openingRaw: String, openingOn: LocalDate) -> Unit,
) {
    var selectedKind by rememberSaveable { mutableStateOf(AccountKind.MBANK) }
    var name by rememberSaveable { mutableStateOf("MBANK") }
    var openingRaw by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Text("Начало работы", style = MaterialTheme.typography.headlineLarge)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Создай первый счёт (MBANK или наличные) и укажи остаток на сегодня. Демоданных нет.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(AccountKind.MBANK to "MBANK", AccountKind.CASH to "Наличные").forEach { (kind, label) ->
                    FilterChip(
                        selected = selectedKind == kind,
                        onClick = {
                            selectedKind = kind
                            if (name == "MBANK" || name == "Наличные") name = label
                        },
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }
        item {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Название счёта") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            OutlinedTextField(
                value = openingRaw,
                onValueChange = { openingRaw = it },
                label = { Text("Остаток на ${SakutaFormatters.formatShortDate(today)} (сом)") },
                placeholder = { Text("0,00") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                textStyle = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            Button(
                onClick = { onCreateAccount(name, selectedKind, openingRaw, today) },
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Text("Создать счёт", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun LastStatementCard(summary: HomeUiSummary, cardBorder: androidx.compose.ui.graphics.Color) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, cardBorder),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Последняя выписка",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val rec = summary.latestReconciliation
            if (rec == null) {
                Text(
                    text = "Нет выписок",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
            } else {
                Text(
                    text = "${SakutaFormatters.reconciliationStatusLabel(rec.status)} · до ${SakutaFormatters.formatShortDate(rec.periodEnd)}",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Остаток по выписке: ${MoneyParser.formatKgs(rec.externalClosingMinor)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MonthSummaryCard(
    monthLabel: String,
    summary: HomeUiSummary,
    cardBorder: androidx.compose.ui.graphics.Color,
    onStepMonth: (Int) -> Unit,
    onOpenSummaryHistory: (Set<OperationKind>, CategoryFilter) -> Unit,
) {
    val m = summary.monthSummary
    val semantic = LocalSakutaColors.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, cardBorder),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "За месяц",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, cardBorder),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { onStepMonth(-1) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("‹") }
                        Text(
                            text = monthLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        TextButton(
                            onClick = { onStepMonth(+1) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("›") }
                    }
                }
            }

            SummaryRow("Доходы", SakutaFormatters.formatSignedKgs(m.incomeMinor), semantic.positiveText) {
                onOpenSummaryHistory(setOf(OperationKind.INCOME), CategoryFilter.All)
            }
            SummaryRow("Покупки с комиссиями", MoneyParser.formatKgs(m.grossExpenseMinor), semantic.accentText) {
                onOpenSummaryHistory(setOf(OperationKind.EXPENSE, OperationKind.FEE), CategoryFilter.All)
            }
            SummaryRow("Возвраты", MoneyParser.formatKgs(m.refundMinor), semantic.positiveText) {
                onOpenSummaryHistory(setOf(OperationKind.REFUND), CategoryFilter.All)
            }
            SummaryRow("Чистые расходы", MoneyParser.formatKgs(m.netExpenseMinor), semantic.accentText) {
                onOpenSummaryHistory(setOf(OperationKind.EXPENSE, OperationKind.FEE, OperationKind.REFUND), CategoryFilter.All)
            }
            SummaryRow("Изменение остатка", SakutaFormatters.formatSignedKgs(m.balanceDeltaMinor), semantic.positiveText) {
                onOpenSummaryHistory(emptySet(), CategoryFilter.All)
            }
            if (m.netExpenseMinor < 0L) {
                Text(
                    text = "Чистые расходы отрицательны: возвраты (${MoneyParser.formatKgs(m.refundMinor)}) превысили покупки (${MoneyParser.formatKgs(m.grossExpenseMinor)}) в этом месяце.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SummaryRow(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
        )
    }
}

@Composable
private fun RecentOperationsCard(
    rows: List<OperationRowUi>,
    cardBorder: androidx.compose.ui.graphics.Color,
    onOpenAllHistory: () -> Unit,
    onOpenOperation: (String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, cardBorder),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Операции",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton(
                    onClick = onOpenAllHistory,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Все →", color = MaterialTheme.colorScheme.onSurface)
                }
            }
            if (rows.isEmpty()) {
                Text(
                    text = "Операций пока нет",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                rows.forEachIndexed { idx, row ->
                    if (idx > 0) HorizontalDivider(color = cardBorder)
                    OperationListRow(row = row, onClick = { onOpenOperation(row.operation.id) })
                }
            }
        }
    }
}

@Composable
fun OperationListRow(
    row: OperationRowUi,
    onClick: () -> Unit,
) {
    val semantic = LocalSakutaColors.current
    val talkBack = SakutaFormatters.operationTalkBackDescription(row)
    val badgeSymbol = when (row.operation.kind) {
        OperationKind.INCOME -> "+"
        OperationKind.EXPENSE, OperationKind.FEE -> "−"
        OperationKind.TRANSFER -> "⇄"
        OperationKind.REFUND -> "↺"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .semantics(mergeDescendants = true) { contentDescription = talkBack }
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, semantic.cardBorder),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = badgeSymbol,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = row.categoryName ?: if (row.operation.kind == OperationKind.TRANSFER) "Перевод" else "Без категории",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                val amountText = if (row.isNeutralTransfer) {
                    MoneyParser.formatKgs(row.primaryAmountMinor)
                } else {
                    SakutaFormatters.formatSignedKgs(row.primaryAmountMinor)
                }
                Text(
                    text = amountText,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = "${row.accountLabel} · ${SakutaFormatters.formatShortDate(row.operation.occurredOn)}" +
                    if (row.operation.note.isNotBlank()) " · ${row.operation.note}" else "" +
                    if (row.operation.cancelled) " · Отменена" else "",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
