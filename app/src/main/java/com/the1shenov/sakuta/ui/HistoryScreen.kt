package com.the1shenov.sakuta.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.the1shenov.sakuta.domain.OperationKind

@Composable
fun HistoryScreen(
    state: SakutaUiState,
    listState: LazyListState,
    onUpdateFilter: ((HistoryFilter) -> HistoryFilter) -> Unit,
    onResetFilter: () -> Unit,
    onOpenOperation: (String) -> Unit,
) {
    val snap = state.snapshot
    val filter = state.historyFilter
    val rows = SakutaViewModel.computeHistoryRows(state)
    val activeAccounts = state.activeAccounts
    val activeCategories = snap?.categories?.filter { !it.archived }.orEmpty()
    val hasActiveFilters = filter != HistoryFilter()
    val cardBorder = LocalSakutaColors.current.cardBorder

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "history_search") {
            OutlinedTextField(
                value = filter.searchQuery,
                onValueChange = { q -> onUpdateFilter { it.copy(searchQuery = q) } },
                label = { Text("Поиск по заметке, категории, счёту") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        item(key = "history_kind_filters") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "kind_all") {
                    FilterChip(
                        selected = filter.kinds.isEmpty(),
                        onClick = { onUpdateFilter { it.copy(kinds = emptySet()) } },
                        label = { Text("Все типы") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
                items(OperationKind.entries, key = { it.name }) { kind ->
                    val selected = kind in filter.kinds
                    FilterChip(
                        selected = selected,
                        onClick = {
                            onUpdateFilter {
                                val next = if (selected) it.kinds - kind else it.kinds + kind
                                it.copy(kinds = next)
                            }
                        },
                        label = { Text(SakutaFormatters.operationKindLabel(kind)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        if (activeAccounts.isNotEmpty()) {
            item(key = "history_account_filters") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "acc_all") {
                        FilterChip(
                            selected = filter.accountId == null,
                            onClick = { onUpdateFilter { it.copy(accountId = null) } },
                            label = { Text("Все счета") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                    items(activeAccounts, key = { it.id }) { acc ->
                        FilterChip(
                            selected = filter.accountId == acc.id,
                            onClick = {
                                onUpdateFilter { it.copy(accountId = if (it.accountId == acc.id) null else acc.id) }
                            },
                            label = { Text(acc.name) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }
        }

        item(key = "history_category_filters") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "cat_all") {
                    FilterChip(
                        selected = filter.categoryFilter == CategoryFilter.All,
                        onClick = { onUpdateFilter { it.copy(categoryFilter = CategoryFilter.All) } },
                        label = { Text("Все категории") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
                item(key = "cat_none") {
                    FilterChip(
                        selected = filter.categoryFilter == CategoryFilter.Uncategorized,
                        onClick = { onUpdateFilter { it.copy(categoryFilter = CategoryFilter.Uncategorized) } },
                        label = { Text("Без категории") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
                items(activeCategories, key = { it.id }) { cat ->
                    val selected = filter.categoryFilter == CategoryFilter.ById(cat.id)
                    FilterChip(
                        selected = selected,
                        onClick = {
                            onUpdateFilter {
                                it.copy(
                                    categoryFilter = if (selected) CategoryFilter.All else CategoryFilter.ById(cat.id),
                                )
                            }
                        },
                        label = { Text(cat.name) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        if (hasActiveFilters) {
            item(key = "history_reset") {
                OutlinedButton(
                    onClick = onResetFilter,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Сбросить фильтры")
                }
            }
        }

        if (rows.isEmpty()) {
            item(key = "history_empty") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val hasAnyOps = snap?.operations?.isNotEmpty() == true
                    Text(
                        text = when {
                            !hasAnyOps -> "В журнале пока нет операций"
                            hasActiveFilters -> "По выбранным фильтрам ничего не найдено"
                            else -> "Операций нет"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            items(rows, key = { it.operation.id }) { row ->
                OperationListRow(row = row, onClick = { onOpenOperation(row.operation.id) })
                HorizontalDivider(color = cardBorder)
            }
        }
    }
}
