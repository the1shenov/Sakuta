package com.the1shenov.sakuta.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.ui.design.GlassIntensity
import com.the1shenov.sakuta.ui.design.LiquidGlassSurface
import com.the1shenov.sakuta.ui.design.LocalSakutaPalette
import com.the1shenov.sakuta.ui.design.SakutaIcons
import com.the1shenov.sakuta.ui.design.SakutaRadii
import com.the1shenov.sakuta.ui.design.SakutaSpacing
import com.the1shenov.sakuta.ui.design.pressScaleClickable

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(
    state: SakutaUiState,
    listState: LazyListState,
    onUpdateFilter: ((HistoryFilter) -> HistoryFilter) -> Unit,
    onResetFilter: () -> Unit,
    onOpenOperation: (String) -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val snap = state.snapshot
    val filter = state.historyFilter
    val rows = SakutaViewModel.computeHistoryRows(state)
    val activeAccounts = state.activeAccounts
    val activeCategories = snap?.categories?.filter { !it.archived }.orEmpty()

    var showFilterSheet by remember { mutableStateOf(false) }

    val activeFilterCount = buildList {
        if (filter.kinds.isNotEmpty()) add("kinds")
        if (filter.accountId != null) add("account")
        if (filter.categoryFilter != CategoryFilter.All) add("category")
        if (filter.periodStart != null || filter.periodEnd != null) add("period")
        if (filter.includeCancelled) add("cancelled")
    }.size

    val activeFilterLabels = buildList {
        if (filter.kinds.isNotEmpty()) {
            add(filter.kinds.joinToString(", ") { SakutaFormatters.operationKindLabel(it) })
        }
        filter.accountId?.let { id ->
            activeAccounts.firstOrNull { it.id == id }?.name?.let { add(it) }
        }
        when (val cf = filter.categoryFilter) {
            CategoryFilter.All -> Unit
            CategoryFilter.Uncategorized -> add("Без категории")
            is CategoryFilter.ById -> activeCategories.firstOrNull { it.id == cf.categoryId }?.name?.let { add(it) }
        }
        if (filter.periodStart != null && filter.periodEnd != null) {
            add("${SakutaFormatters.formatShortDate(filter.periodStart)}–${SakutaFormatters.formatShortDate(filter.periodEnd)}")
        }
        if (filter.includeCancelled) add("С отменёнными")
    }

    val groupedRows = remember(rows) { rows.groupBy { it.operation.occurredOn } }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = SakutaSpacing.lg,
            end = SakutaSpacing.lg,
            top = SakutaSpacing.xs,
            bottom = SakutaSpacing.listBottomPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(SakutaSpacing.md),
    ) {
        // Compact search bar + Sliders filter button with active count badge
        item(key = "history_search_row") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiquidGlassSurface(
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    cornerRadius = SakutaRadii.field,
                    intensity = GlassIntensity.MINIMAL,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = SakutaIcons.Search,
                            contentDescription = "Поиск",
                            tint = palette.tertiaryText,
                            modifier = Modifier.size(18.dp),
                        )
                        Box(modifier = Modifier.weight(1f)) {
                            if (filter.searchQuery.isEmpty()) {
                                Text(
                                    text = "Поиск по заметке, категории, счёту",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = palette.tertiaryText,
                                    maxLines = 1,
                                )
                            }
                            BasicTextField(
                                value = filter.searchQuery,
                                onValueChange = { q -> onUpdateFilter { it.copy(searchQuery = q) } },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.primaryText),
                                cursorBrush = SolidColor(palette.primaryText),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (filter.searchQuery.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .pressScaleClickable { onUpdateFilter { it.copy(searchQuery = "") } },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(SakutaIcons.Close, contentDescription = "Очистить поиск", tint = palette.secondaryText, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }

                // Sliders filter trigger button with badge
                LiquidGlassSurface(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .pressScaleClickable { showFilterSheet = true },
                    cornerRadius = SakutaRadii.field,
                    intensity = GlassIntensity.MINIMAL,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = SakutaIcons.Sliders,
                            contentDescription = "Фильтры",
                            tint = palette.primaryText,
                            modifier = Modifier.size(18.dp),
                        )
                        if (activeFilterCount > 0) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(palette.primaryAccent),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = activeFilterCount.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.onPrimaryAccent,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Compact active filter chips (only shown when filters are active)
        if (activeFilterLabels.isNotEmpty()) {
            item(key = "history_active_chips") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(activeFilterLabels) { label ->
                        LiquidGlassSurface(
                            cornerRadius = 14.dp,
                            intensity = GlassIntensity.MINIMAL,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.primaryText,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                    item(key = "chip_clear") {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.primaryAccent)
                                .pressScaleClickable { onResetFilter() }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "Сбросить",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.onPrimaryAccent,
                            )
                        }
                    }
                }
            }
        }

        if (rows.isEmpty()) {
            item(key = "history_empty") {
                LiquidGlassSurface(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = SakutaRadii.card,
                    intensity = GlassIntensity.SUBTLE,
                ) {
                    Column(
                        modifier = Modifier.padding(SakutaSpacing.xl),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val hasAnyOps = snap?.operations?.isNotEmpty() == true
                        Text(
                            text = when {
                                !hasAnyOps -> "В журнале пока нет операций"
                                activeFilterCount > 0 || filter.searchQuery.isNotBlank() -> "По выбранным фильтрам ничего не найдено"
                                else -> "Операций нет"
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.secondaryText,
                        )
                    }
                }
            }
        } else {
            groupedRows.forEach { (date, dayRows) ->
                item(key = "header_$date") {
                    Text(
                        text = SakutaFormatters.formatDateSectionHeader(date),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.tertiaryText,
                        letterSpacing = 0.6.sp,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                    )
                }
                item(key = "card_$date") {
                    LiquidGlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = SakutaRadii.card,
                        intensity = GlassIntensity.SUBTLE,
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                            dayRows.forEachIndexed { idx, row ->
                                if (idx > 0) HorizontalDivider(color = palette.divider)
                                OperationListRow(
                                    row = row,
                                    hideBalances = state.hideBalances,
                                    onClick = { onOpenOperation(row.operation.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFilterSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var draftFilter by remember(filter) { mutableStateOf(filter) }

        ModalBottomSheet(
            onDismissRequest = { showFilterSheet = false },
            sheetState = sheetState,
            containerColor = palette.surface,
            contentColor = palette.primaryText,
            shape = RoundedCornerShape(topStart = SakutaRadii.sheet, topEnd = SakutaRadii.sheet),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = SakutaSpacing.lg, vertical = SakutaSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(SakutaSpacing.md),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Фильтры", style = MaterialTheme.typography.titleMedium, color = palette.primaryText)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .pressScaleClickable {
                                draftFilter = HistoryFilter(searchQuery = filter.searchQuery)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Text("Сбросить", style = MaterialTheme.typography.bodyMedium, color = palette.secondaryText)
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(SakutaSpacing.md),
                ) {
                    Text("Тип операции", style = MaterialTheme.typography.bodyMedium, color = palette.secondaryText)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OperationKind.entries.forEach { kind ->
                            val selected = kind in draftFilter.kinds
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val next = if (selected) draftFilter.kinds - kind else draftFilter.kinds + kind
                                    draftFilter = draftFilter.copy(kinds = next)
                                },
                                label = { Text(SakutaFormatters.operationKindLabel(kind)) },
                            )
                        }
                    }

                    if (activeAccounts.isNotEmpty()) {
                        Text("Счёт", style = MaterialTheme.typography.bodyMedium, color = palette.secondaryText)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilterChip(
                                selected = draftFilter.accountId == null,
                                onClick = { draftFilter = draftFilter.copy(accountId = null) },
                                label = { Text("Все счета") },
                            )
                            activeAccounts.forEach { acc ->
                                FilterChip(
                                    selected = draftFilter.accountId == acc.id,
                                    onClick = {
                                        draftFilter = draftFilter.copy(
                                            accountId = if (draftFilter.accountId == acc.id) null else acc.id,
                                        )
                                    },
                                    label = { Text(acc.name) },
                                )
                            }
                        }
                    }

                    Text("Категория", style = MaterialTheme.typography.bodyMedium, color = palette.secondaryText)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(
                            selected = draftFilter.categoryFilter == CategoryFilter.All,
                            onClick = { draftFilter = draftFilter.copy(categoryFilter = CategoryFilter.All) },
                            label = { Text("Все") },
                        )
                        FilterChip(
                            selected = draftFilter.categoryFilter == CategoryFilter.Uncategorized,
                            onClick = { draftFilter = draftFilter.copy(categoryFilter = CategoryFilter.Uncategorized) },
                            label = { Text("Без категории") },
                        )
                        activeCategories.forEach { cat ->
                            val selected = draftFilter.categoryFilter == CategoryFilter.ById(cat.id)
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    draftFilter = draftFilter.copy(
                                        categoryFilter = if (selected) CategoryFilter.All else CategoryFilter.ById(cat.id),
                                    )
                                },
                                label = { Text(cat.name) },
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Показывать отменённые", style = MaterialTheme.typography.bodyLarge, color = palette.primaryText)
                        Switch(
                            checked = draftFilter.includeCancelled,
                            onCheckedChange = { draftFilter = draftFilter.copy(includeCancelled = it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = palette.onPrimaryAccent,
                                checkedTrackColor = palette.primaryAccent,
                                uncheckedThumbColor = palette.secondaryText,
                                uncheckedTrackColor = palette.secondarySurface,
                            ),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            onResetFilter()
                            showFilterSheet = false
                        },
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) { Text("Сбросить") }
                    Button(
                        onClick = {
                            onUpdateFilter { draftFilter.copy(searchQuery = it.searchQuery) }
                            showFilterSheet = false
                        },
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) { Text("Применить") }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}
