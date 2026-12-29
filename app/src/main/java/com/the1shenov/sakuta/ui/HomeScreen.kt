package com.the1shenov.sakuta.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.the1shenov.sakuta.data.HomeSection
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.ui.design.GlassIntensity
import com.the1shenov.sakuta.ui.design.LiquidGlassSurface
import com.the1shenov.sakuta.ui.design.LocalSakutaPalette
import com.the1shenov.sakuta.ui.design.SakutaIcons
import com.the1shenov.sakuta.ui.design.SakutaMotion
import com.the1shenov.sakuta.ui.design.SakutaRadii
import com.the1shenov.sakuta.ui.design.SakutaSpacing
import com.the1shenov.sakuta.ui.design.pressScaleClickable
import com.the1shenov.sakuta.ui.design.rememberAnimationsEnabled
import com.the1shenov.sakuta.ui.design.tabular
import java.time.LocalDate

@Composable
fun HomeScreen(
    state: SakutaUiState,
    onSelectAccountFilter: (String?) -> Unit,
    onToggleHideBalances: () -> Unit,
    onStepMonth: (Int) -> Unit,
    onQuickAction: (OperationKind) -> Unit,
    onOpenAllHistory: () -> Unit,
    onCreateFirstAccount: (name: String, kind: AccountKind, openingRaw: String, openingOn: LocalDate) -> Unit,
    onOpenSummaryHistory: (Set<OperationKind>, CategoryFilter) -> Unit,
    onOpenOperation: (String) -> Unit,
    onRetryLoad: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    when {
        state.isLoading -> {
            Column(modifier = Modifier.fillMaxSize().padding(SakutaSpacing.lg)) {
                Text("Загрузка журнала…", style = MaterialTheme.typography.bodyLarge, color = palette.secondaryText)
            }
        }
        state.loadError != null -> {
            Column(
                modifier = Modifier.fillMaxSize().padding(SakutaSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(SakutaSpacing.md),
            ) {
                Text(
                    text = state.loadError,
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.primaryText,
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
            val summary = runCatching { SakutaViewModel.computeHomeSummary(state) }.getOrElse {
                Column(modifier = Modifier.fillMaxSize().padding(SakutaSpacing.lg)) {
                    Text(
                        text = "Ошибка расчёта итогов",
                        style = MaterialTheme.typography.bodyLarge,
                        color = palette.primaryText,
                    )
                }
                return
            } ?: return

            val visibleAccounts = state.activeAccounts.filter { !it.hiddenOnHome }
            val selectedHiddenAccount = state.homeAccountFilterId?.let { id ->
                state.activeAccounts.firstOrNull { it.id == id && it.hiddenOnHome }
            }
            val heroAccounts = if (selectedHiddenAccount != null) {
                visibleAccounts + selectedHiddenAccount
            } else {
                visibleAccounts
            }
            val hidden = state.hideBalances

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = SakutaSpacing.lg,
                    end = SakutaSpacing.lg,
                    top = SakutaSpacing.xs,
                    bottom = SakutaSpacing.listBottomPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(SakutaSpacing.md),
            ) {
                for (section in state.settings.homeSectionOrder) {
                    when (section) {
                        HomeSection.BALANCE -> item(key = "sec_balance") {
                            IosHeroBalanceCard(
                                homeDate = state.homeDate,
                                visibleAccounts = heroAccounts,
                                selectedAccountId = state.homeAccountFilterId,
                                summary = summary,
                                hideBalances = hidden,
                                onSelectAccountFilter = onSelectAccountFilter,
                                onToggleHideBalances = onToggleHideBalances,
                                onQuickTransfer = { onQuickAction(OperationKind.TRANSFER) },
                            )
                        }
                        HomeSection.LAST_STATEMENT -> {
                            // S3.1 §6: Automatically hide when no statements exist; keep order & infrastructure intact.
                            if (summary.latestReconciliation != null) {
                                item(key = "sec_statement") {
                                    LastStatementCard(summary = summary, hideBalances = hidden)
                                }
                            }
                        }
                        HomeSection.MONTH_SUMMARY -> item(key = "sec_month") {
                            MonthSummaryCard(
                                monthLabel = SakutaFormatters.formatMonth(state.homeSummaryMonth),
                                summary = summary,
                                hideBalances = hidden,
                                onStepMonth = onStepMonth,
                                onOpenSummaryHistory = onOpenSummaryHistory,
                            )
                        }
                        HomeSection.RECENT_OPERATIONS -> item(key = "sec_recent") {
                            RecentOperationsCard(
                                rows = summary.recentOperations,
                                hideBalances = hidden,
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

@Composable
private fun IosHeroBalanceCard(
    homeDate: LocalDate,
    visibleAccounts: List<Account>,
    selectedAccountId: String?,
    summary: HomeUiSummary,
    hideBalances: Boolean,
    onSelectAccountFilter: (String?) -> Unit,
    onToggleHideBalances: () -> Unit,
    onQuickTransfer: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val animationsEnabled = rememberAnimationsEnabled()

    // Exact string display without Long -> Float conversion (TD-03).
    // When hiding balances, snap immediately so old unmasked digits never linger in a fade transition.
    val exactBalanceText = if (hideBalances) {
        SakutaFormatters.MASKED_AMOUNT
    } else {
        SakutaFormatters.formatBalanceNumberOnly(summary.totalBalanceMinor)
    }
    val balanceTalkBack = SakutaFormatters.balanceTalkBackDescription(
        minor = summary.totalBalanceMinor,
        date = homeDate,
        hideBalances = hideBalances,
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(SakutaRadii.heroCard),
        color = palette.balanceCard,
        contentColor = palette.balanceCardText,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Compact account pill switcher
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "hero_all") {
                    HeroPillChip(
                        label = "Все счета",
                        selected = selectedAccountId == null,
                        onClick = { onSelectAccountFilter(null) },
                    )
                }
                items(visibleAccounts, key = { it.id }) { acc ->
                    HeroPillChip(
                        label = if (acc.hiddenOnHome) "${acc.name} (скрыт)" else acc.name,
                        selected = selectedAccountId == acc.id,
                        onClick = { onSelectAccountFilter(acc.id) },
                    )
                }
            }

            // Balance + Eye privacy toggle
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "ПО ЗАПИСЯМ · ${SakutaFormatters.formatShortDate(homeDate)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.balanceCardMuted,
                    letterSpacing = 0.5.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                            .semantics(mergeDescendants = true) { contentDescription = balanceTalkBack },
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        AnimatedContent(
                            targetState = exactBalanceText,
                            transitionSpec = {
                                val masking = targetState == SakutaFormatters.MASKED_AMOUNT ||
                                    initialState == SakutaFormatters.MASKED_AMOUNT
                                if (animationsEnabled && !masking) {
                                    fadeIn(tween(SakutaMotion.FAST_MS)) togetherWith
                                        fadeOut(tween(SakutaMotion.FAST_MS))
                                } else {
                                    EnterTransition.None togetherWith ExitTransition.None
                                }
                            },
                            modifier = Modifier.weight(1f, fill = false),
                            label = "exactBalanceTextTransition",
                        ) { balanceStr ->
                            Text(
                                text = balanceStr,
                                style = MaterialTheme.typography.headlineLarge,
                                color = palette.balanceCardText,
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "сом",
                            style = MaterialTheme.typography.headlineSmall,
                            color = palette.balanceCardMuted,
                            modifier = Modifier.padding(bottom = 3.dp),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(palette.balanceCardChipBg)
                            .pressScaleClickable { onToggleHideBalances() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (hideBalances) SakutaIcons.EyeClosed else SakutaIcons.EyeOpen,
                            contentDescription = if (hideBalances) "Показать суммы" else "Скрыть суммы",
                            tint = palette.balanceCardText,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                if (summary.hiddenAccountsCount > 0) {
                    val hiddenText = if (hideBalances) {
                        "Скрытые счета (${summary.hiddenAccountsCount}) включены в итог"
                    } else {
                        "Скрытые счета (${summary.hiddenAccountsCount}) включены: ${MoneyParser.formatKgs(summary.hiddenBalanceMinor)}"
                    }
                    Text(
                        text = hiddenText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.balanceCardMuted,
                    )
                }
                if (summary.hasIncompleteHistory) {
                    Text(
                        text = "Неполная история на выбранную дату",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.balanceCardText,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // Compact action slot designed to hold Transfer now and [Transfer | Import] in S4.2.
            HeroBalanceActionRow(
                actions = listOf(
                    HeroActionSpec(
                        icon = SakutaIcons.Transfer,
                        label = "Перевод",
                        onClick = onQuickTransfer,
                    ),
                ),
            )
        }
    }
}

private data class HeroActionSpec(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val label: String,
    val onClick: () -> Unit,
)

@Composable
private fun HeroBalanceActionRow(
    actions: List<HeroActionSpec>,
) {
    val palette = LocalSakutaPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        actions.forEach { action ->
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(palette.balanceCardText)
                    .pressScaleClickable(scaleOnPress = 0.97f) { action.onClick() }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = action.icon,
                    contentDescription = null,
                    tint = palette.balanceCard,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = action.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.balanceCard,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
    val palette = LocalSakutaPalette.current
    val bg = if (selected) palette.balanceCardText else palette.balanceCardChipBg
    val fg = if (selected) palette.balanceCard else palette.balanceCardText
    Box(
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .pressScaleClickable { onClick() }
            .padding(horizontal = 13.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LastStatementCard(summary: HomeUiSummary, hideBalances: Boolean) {
    val rec = summary.latestReconciliation ?: return
    val palette = LocalSakutaPalette.current
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = SakutaRadii.card,
        intensity = GlassIntensity.SUBTLE,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Последняя выписка · до ${SakutaFormatters.formatShortDate(rec.periodEnd)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.secondaryText,
                )
                Text(
                    text = SakutaFormatters.reconciliationStatusLabel(rec.status),
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.primaryText,
                )
            }
            Text(
                text = if (hideBalances) SakutaFormatters.MASKED_AMOUNT else MoneyParser.formatKgs(rec.externalClosingMinor),
                style = MaterialTheme.typography.titleSmall.tabular(),
                color = palette.primaryText,
                modifier = Modifier.semantics {
                    contentDescription = if (hideBalances) "Сумма скрыта" else MoneyParser.formatKgs(rec.externalClosingMinor)
                },
            )
        }
    }
}

@Composable
private fun MonthSummaryCard(
    monthLabel: String,
    summary: HomeUiSummary,
    hideBalances: Boolean,
    onStepMonth: (Int) -> Unit,
    onOpenSummaryHistory: (Set<OperationKind>, CategoryFilter) -> Unit,
) {
    val m = summary.monthSummary
    val palette = LocalSakutaPalette.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = SakutaMotion.standardTween(),
        label = "chevronRotation",
    )
    val masked = SakutaFormatters.MASKED_AMOUNT

    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = SakutaRadii.card,
        intensity = GlassIntensity.SUBTLE,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Compact header: "За месяц" + "< Декабрь 2026 >"
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "За месяц",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.primaryText,
                )
                LiquidGlassSurface(
                    cornerRadius = 18.dp,
                    intensity = GlassIntensity.MINIMAL,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 2.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .pressScaleClickable { onStepMonth(-1) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(SakutaIcons.ChevronLeft, contentDescription = "Предыдущий месяц", tint = palette.primaryText, modifier = Modifier.size(16.dp))
                        }
                        Text(
                            text = monthLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = palette.primaryText,
                            maxLines = 1,
                        )
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .pressScaleClickable { onStepMonth(+1) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(SakutaIcons.ChevronRight, contentDescription = "Следующий месяц", tint = palette.primaryText, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Compact 3-column horizontal KPI row: Доходы | Расходы | Разница
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MonthColumnStat(
                    label = "Доходы",
                    value = if (hideBalances) masked else SakutaFormatters.formatCompactSigned(m.incomeMinor),
                    hideBalances = hideBalances,
                    modifier = Modifier.weight(1f),
                    onClick = { onOpenSummaryHistory(setOf(OperationKind.INCOME), CategoryFilter.All) },
                )
                MonthColumnStat(
                    label = "Расходы",
                    value = if (hideBalances) masked else SakutaFormatters.formatCompactUnsigned(m.netExpenseMinor),
                    hideBalances = hideBalances,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onOpenSummaryHistory(
                            setOf(OperationKind.EXPENSE, OperationKind.FEE, OperationKind.REFUND),
                            CategoryFilter.All,
                        )
                    },
                )
                MonthColumnStat(
                    label = "Разница",
                    value = if (hideBalances) masked else SakutaFormatters.formatCompactSigned(m.balanceDeltaMinor),
                    hideBalances = hideBalances,
                    modifier = Modifier.weight(1f),
                    onClick = { onOpenSummaryHistory(emptySet(), CategoryFilter.All) },
                )
            }

            // Expandable "Подробнее" details
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .pressScaleClickable { expanded = !expanded }
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (expanded) "Скрыть подробности" else "Подробнее",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.tertiaryText,
                )
                Icon(
                    imageVector = SakutaIcons.ChevronDown,
                    contentDescription = if (expanded) "Свернуть" else "Развернуть",
                    tint = palette.tertiaryText,
                    modifier = Modifier.size(16.dp).rotate(chevronRotation),
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(SakutaMotion.standardTween()) + fadeIn(SakutaMotion.standardTween()),
                exit = shrinkVertically(SakutaMotion.standardTween()) + fadeOut(SakutaMotion.standardTween()),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    HorizontalDivider(color = palette.divider)
                    Spacer(modifier = Modifier.height(4.dp))
                    SummaryDetailRow(
                        label = "Покупки с комиссиями",
                        value = if (hideBalances) masked else MoneyParser.formatKgs(m.grossExpenseMinor),
                        hideBalances = hideBalances,
                    ) { onOpenSummaryHistory(setOf(OperationKind.EXPENSE, OperationKind.FEE), CategoryFilter.All) }
                    SummaryDetailRow(
                        label = "Возвраты",
                        value = if (hideBalances) masked else MoneyParser.formatKgs(m.refundMinor),
                        hideBalances = hideBalances,
                    ) { onOpenSummaryHistory(setOf(OperationKind.REFUND), CategoryFilter.All) }
                    SummaryDetailRow(
                        label = "Чистые расходы",
                        value = if (hideBalances) masked else MoneyParser.formatKgs(m.netExpenseMinor),
                        hideBalances = hideBalances,
                    ) {
                        onOpenSummaryHistory(
                            setOf(OperationKind.EXPENSE, OperationKind.FEE, OperationKind.REFUND),
                            CategoryFilter.All,
                        )
                    }
                    SummaryDetailRow(
                        label = "Изменение остатка",
                        value = if (hideBalances) masked else SakutaFormatters.formatSignedKgs(m.balanceDeltaMinor),
                        hideBalances = hideBalances,
                    ) { onOpenSummaryHistory(emptySet(), CategoryFilter.All) }

                    if (m.netExpenseMinor < 0L) {
                        Text(
                            text = if (hideBalances) {
                                "Возвраты превысили покупки в этом месяце."
                            } else {
                                "Чистые расходы отрицательны: возвраты (${MoneyParser.formatKgs(m.refundMinor)}) превысили покупки (${MoneyParser.formatKgs(m.grossExpenseMinor)})."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.secondaryText,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthColumnStat(
    label: String,
    value: String,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    Column(
        modifier = modifier
            .semantics(mergeDescendants = true) {
                contentDescription = if (hideBalances) "$label, сумма скрыта" else "$label, $value"
            }
            .clip(RoundedCornerShape(12.dp))
            .pressScaleClickable { onClick() }
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = palette.tertiaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.tabular(),
            fontWeight = FontWeight.SemiBold,
            color = palette.primaryText,
        )
    }
}

@Composable
private fun SummaryDetailRow(
    label: String,
    value: String,
    hideBalances: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = if (hideBalances) "$label, сумма скрыта" else "$label, $value"
            }
            .clip(RoundedCornerShape(10.dp))
            .pressScaleClickable { onClick() }
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.secondaryText,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.tabular(),
            color = palette.primaryText,
        )
    }
}

@Composable
private fun RecentOperationsCard(
    rows: List<OperationRowUi>,
    hideBalances: Boolean,
    onOpenAllHistory: () -> Unit,
    onOpenOperation: (String) -> Unit,
) {
    val palette = LocalSakutaPalette.current
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = SakutaRadii.card,
        intensity = GlassIntensity.SUBTLE,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Операции",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.primaryText,
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .pressScaleClickable { onOpenAllHistory() }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Все", style = MaterialTheme.typography.bodyMedium, color = palette.secondaryText)
                    Icon(SakutaIcons.ArrowRight, contentDescription = "Все операции", tint = palette.secondaryText, modifier = Modifier.size(14.dp))
                }
            }

            if (rows.isEmpty()) {
                Text(
                    text = "Операций пока нет",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.tertiaryText,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            } else {
                val grouped = rows.groupBy { it.operation.occurredOn }
                grouped.entries.forEachIndexed { groupIdx, (date, dayRows) ->
                    if (groupIdx > 0) Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = SakutaFormatters.formatDateSectionHeader(date),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.tertiaryText,
                        letterSpacing = 0.6.sp,
                    )
                    dayRows.forEachIndexed { idx, row ->
                        if (idx > 0) HorizontalDivider(color = palette.divider)
                        OperationListRow(
                            row = row,
                            hideBalances = hideBalances,
                            onClick = { onOpenOperation(row.operation.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun OperationListRow(
    row: OperationRowUi,
    hideBalances: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val talkBack = SakutaFormatters.operationTalkBackDescription(row, hideBalances)
    val opIcon = when (row.operation.kind) {
        OperationKind.INCOME -> SakutaIcons.IncomeArrow
        OperationKind.EXPENSE, OperationKind.FEE -> SakutaIcons.ExpenseArrow
        OperationKind.TRANSFER -> SakutaIcons.Transfer
        OperationKind.REFUND -> SakutaIcons.Refund
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .semantics(mergeDescendants = true) { contentDescription = talkBack }
            .clip(RoundedCornerShape(12.dp))
            .pressScaleClickable { onClick() }
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.secondarySurface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = opIcon,
                contentDescription = null,
                tint = palette.primaryText,
                modifier = Modifier.size(18.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = row.categoryName ?: if (row.operation.kind == OperationKind.TRANSFER) "Перевод" else "Без категории",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = palette.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = buildString {
                append(row.accountLabel)
                if (row.operation.note.isNotBlank()) append(" · ").append(row.operation.note)
                if (row.operation.cancelled) append(" · Отменена")
            }
            Text(
                text = sub,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.tertiaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val amountText = if (hideBalances) {
            SakutaFormatters.MASKED_AMOUNT
        } else if (row.isNeutralTransfer) {
            MoneyParser.formatKgs(row.primaryAmountMinor)
        } else {
            SakutaFormatters.formatSignedKgs(row.primaryAmountMinor)
        }
        Text(
            text = amountText,
            style = MaterialTheme.typography.titleSmall.tabular(),
            fontWeight = if (row.operation.kind == OperationKind.INCOME) FontWeight.SemiBold else FontWeight.Medium,
            color = palette.primaryText,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OnboardingScreen(
    today: LocalDate,
    onCreateAccount: (name: String, kind: AccountKind, openingRaw: String, openingOn: LocalDate) -> Unit,
) {
    val palette = LocalSakutaPalette.current
    var selectedKind by rememberSaveable { mutableStateOf(AccountKind.MBANK) }
    var name by rememberSaveable { mutableStateOf("MBANK") }
    var openingRaw by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(SakutaSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(SakutaSpacing.lg),
    ) {
        item {
            Text("Начало работы", style = MaterialTheme.typography.titleLarge, color = palette.primaryText)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Создай первый счёт (MBANK или наличные) и укажи остаток на сегодня. Демоданных нет.",
                style = MaterialTheme.typography.bodyLarge,
                color = palette.secondaryText,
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
                shape = RoundedCornerShape(SakutaRadii.field),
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
                shape = RoundedCornerShape(SakutaRadii.field),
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
                Text("Создать счёт", style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}
