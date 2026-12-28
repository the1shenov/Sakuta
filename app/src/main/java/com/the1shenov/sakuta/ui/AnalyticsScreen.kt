package com.the1shenov.sakuta.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.ui.design.GlassIntensity
import com.the1shenov.sakuta.ui.design.LiquidGlassSurface
import com.the1shenov.sakuta.ui.design.LocalSakutaPalette
import com.the1shenov.sakuta.ui.design.SakutaIcons
import com.the1shenov.sakuta.ui.design.SakutaRadii
import com.the1shenov.sakuta.ui.design.SakutaSpacing
import com.the1shenov.sakuta.ui.design.pressScaleClickable
import com.the1shenov.sakuta.ui.design.tabular

@Composable
fun AnalyticsScreen(
    state: SakutaUiState,
    onSelectPeriod: (AnalyticsPeriod) -> Unit,
    onStepPeriod: (Int) -> Unit,
    onSelectAccountFilter: (String?) -> Unit,
    onOpenCategoryHistory: (java.time.LocalDate, java.time.LocalDate, CategoryFilter) -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val analyticsResult = runCatching { SakutaViewModel.computeAnalyticsSummary(state) }
    val hidden = state.hideBalances

    if (analyticsResult.isFailure) {
        Box(modifier = Modifier.fillMaxSize().padding(SakutaSpacing.lg)) {
            Text("Ошибка расчёта аналитики", style = MaterialTheme.typography.bodyLarge, color = palette.primaryText)
        }
        return
    }
    val analytics = analyticsResult.getOrNull()
    if (analytics == null) {
        Box(modifier = Modifier.fillMaxSize().padding(SakutaSpacing.lg)) {
            Text("Нет данных для аналитики", style = MaterialTheme.typography.bodyLarge, color = palette.secondaryText)
        }
        return
    }

    val s = analytics.summary
    val masked = SakutaFormatters.MASKED_AMOUNT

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
        // Account scope indicator & quick reset (TD-09: figures and label always match)
        item(key = "analytics_account_filter") {
            val activeAccounts = state.activeAccounts
            val activeAccountLabel = analytics.filteredAccountName?.let { "Счёт: $it" } ?: "Счета: Все счета"
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = activeAccountLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = palette.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (analytics.filteredAccountId != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.primaryAccent)
                                .pressScaleClickable { onSelectAccountFilter(null) }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = "Сбросить",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.onPrimaryAccent,
                            )
                        }
                    }
                }
                if (activeAccounts.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item(key = "analytics_acc_all") {
                            val selected = analytics.filteredAccountId == null
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 34.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (selected) palette.primaryAccent else palette.surface)
                                    .pressScaleClickable { onSelectAccountFilter(null) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Все счета",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) palette.onPrimaryAccent else palette.secondaryText,
                                )
                            }
                        }
                        items(activeAccounts, key = { it.id }) { acc ->
                            val selected = analytics.filteredAccountId == acc.id
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 34.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (selected) palette.primaryAccent else palette.surface)
                                    .pressScaleClickable { onSelectAccountFilter(acc.id) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (acc.hiddenOnHome) "${acc.name} (скрыт)" else acc.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) palette.onPrimaryAccent else palette.secondaryText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Segmented period switcher
        item(key = "analytics_period_tabs") {
            LiquidGlassSurface(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = SakutaRadii.chip,
                intensity = GlassIntensity.MINIMAL,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AnalyticsPeriod.entries.forEach { period ->
                        val selected = state.analyticsPeriod == period
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) palette.primaryAccent else androidx.compose.ui.graphics.Color.Transparent)
                                .pressScaleClickable { onSelectPeriod(period) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = period.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) palette.onPrimaryAccent else palette.secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        // Period navigator (< Декабрь 2026 >)
        item(key = "analytics_period_nav") {
            LiquidGlassSurface(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = SakutaRadii.chip,
                intensity = GlassIntensity.MINIMAL,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .pressScaleClickable { onStepPeriod(-1) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(SakutaIcons.ChevronLeft, contentDescription = "Предыдущий период", tint = palette.primaryText, modifier = Modifier.size(18.dp))
                    }
                    Text(
                        text = analytics.periodLabel,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.primaryText,
                    )
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .pressScaleClickable { onStepPeriod(+1) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(SakutaIcons.ChevronRight, contentDescription = "Следующий период", tint = palette.primaryText, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        // 2x2 Primary KPI Grid
        item(key = "analytics_kpi_row1") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(SakutaSpacing.md),
            ) {
                AnalyticsMetricCard(
                    title = "Доходы",
                    value = if (hidden) masked else SakutaFormatters.formatSignedKgs(s.incomeMinor),
                    hideBalances = hidden,
                    icon = SakutaIcons.IncomeArrow,
                    modifier = Modifier.weight(1f),
                )
                AnalyticsMetricCard(
                    title = "Чистые расходы",
                    value = if (hidden) masked else MoneyParser.formatKgs(s.netExpenseMinor),
                    hideBalances = hidden,
                    icon = SakutaIcons.ExpenseArrow,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        item(key = "analytics_kpi_row2") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(SakutaSpacing.md),
            ) {
                AnalyticsMetricCard(
                    title = "Изменение остатка",
                    value = if (hidden) masked else SakutaFormatters.formatSignedKgs(s.balanceDeltaMinor),
                    hideBalances = hidden,
                    icon = SakutaIcons.Transfer,
                    modifier = Modifier.weight(1f),
                )
                AnalyticsMetricCard(
                    title = "Средний расход",
                    value = if (hidden) masked else MoneyParser.formatKgs(analytics.averageExpenseMinor),
                    hideBalances = hidden,
                    subtitle = "Операций: ${analytics.operationCount}",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Negative net expense note (AGENTS.md §5: no pie chart, explain cleanly)
        if (s.netExpenseMinor < 0L) {
            item(key = "analytics_negative_note") {
                LiquidGlassSurface(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = SakutaRadii.card,
                    intensity = GlassIntensity.SUBTLE,
                ) {
                    Text(
                        text = if (hidden) {
                            "Чистые расходы отрицательны: возвраты превысили покупки в этом периоде."
                        } else {
                            "Чистые расходы отрицательны: возвраты (${MoneyParser.formatKgs(s.refundMinor)}) превысили покупки (${MoneyParser.formatKgs(s.grossExpenseMinor)})."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.secondaryText,
                        modifier = Modifier.padding(SakutaSpacing.lg),
                    )
                }
            }
        }

        // Monochrome Category Breakdown with distinct bar hatch patterns
        item(key = "analytics_categories") {
            LiquidGlassSurface(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = SakutaRadii.card,
                intensity = GlassIntensity.SUBTLE,
            ) {
                Column(
                    modifier = Modifier.padding(SakutaSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(SakutaSpacing.md),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Структура расходов",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.primaryText,
                        )
                        Text(
                            text = if (hidden) masked else MoneyParser.formatKgs(s.netExpenseMinor),
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            color = palette.secondaryText,
                        )
                    }

                    if (analytics.categories.isEmpty()) {
                        Text(
                            text = "Нет расходов за выбранный период",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.tertiaryText,
                        )
                    } else {
                        analytics.categories.forEachIndexed { index, cat ->
                            val filter = if (cat.categoryId == null) {
                                CategoryFilter.Uncategorized
                            } else {
                                CategoryFilter.ById(cat.categoryId)
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .pressScaleClickable { onOpenCategoryHistory(analytics.fromDate, analytics.toDate, filter) }
                                    .padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${index + 1}. ${cat.name}",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = palette.primaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                    )
                                    Text(
                                        text = if (hidden) "$masked · ${cat.sharePercent}%" else "${MoneyParser.formatKgs(cat.netExpenseMinor)} · ${cat.sharePercent}%",
                                        style = MaterialTheme.typography.titleSmall.tabular(),
                                        color = palette.primaryText,
                                    )
                                }
                                MonochromeCategoryBar(
                                    fraction = (cat.sharePercent / 100f).coerceIn(0f, 1f),
                                    patternIndex = index,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalyticsMetricCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    hideBalances: Boolean = false,
    subtitle: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    val palette = LocalSakutaPalette.current
    val metricTalkBack = if (hideBalances) {
        buildString {
            append("$title, сумма скрыта")
            if (subtitle != null) append(", $subtitle")
        }
    } else {
        buildString {
            append("$title, $value")
            if (subtitle != null) append(", $subtitle")
        }
    }
    LiquidGlassSurface(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = metricTalkBack },
        cornerRadius = SakutaRadii.card,
        intensity = GlassIntensity.SUBTLE,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = palette.tertiaryText,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.tabular(),
                fontWeight = FontWeight.SemiBold,
                color = palette.primaryText,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.tertiaryText,
                )
            } else {
                Spacer(modifier = Modifier.height(2.dp))
            }
        }
    }
}

/**
 * Monochrome bar with distinct opacity + diagonal hatch patterns so categories
 * remain visually distinguishable without any color accents.
 */
@Composable
private fun MonochromeCategoryBar(
    fraction: Float,
    patternIndex: Int,
) {
    val palette = LocalSakutaPalette.current
    val trackColor = palette.secondarySurface
    val fillAlpha = when (patternIndex % 4) {
        0 -> 1.0f
        1 -> 0.72f
        2 -> 0.48f
        else -> 0.32f
    }
    val fillColor = palette.primaryText.copy(alpha = fillAlpha)
    val hatchColor = palette.background.copy(alpha = 0.45f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(trackColor),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceAtLeast(if (fraction > 0f) 0.04f else 0f))
                .height(8.dp),
        ) {
            drawRect(color = fillColor)
            if (patternIndex % 2 == 1) {
                val step = 10f
                var x = -size.height
                while (x < size.width + size.height) {
                    drawLine(
                        color = hatchColor,
                        start = Offset(x, size.height),
                        end = Offset(x + size.height, 0f),
                        strokeWidth = 2f,
                        cap = StrokeCap.Round,
                    )
                    x += step
                }
            }
        }
    }
}
