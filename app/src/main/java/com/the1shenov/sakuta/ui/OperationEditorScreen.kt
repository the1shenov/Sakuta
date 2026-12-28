package com.the1shenov.sakuta.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.OperationKind
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OperationEditorScreen(
    state: OperationEditorState,
    accounts: List<Account>,
    categories: List<Category>,
    today: LocalDate,
    onClose: () -> Unit,
    onKindChange: (OperationKind) -> Unit,
    onAmountChange: (String) -> Unit,
    onAccountChange: (String) -> Unit,
    onTargetAccountChange: (String) -> Unit,
    onCategoryChange: (String?) -> Unit,
    onDateChange: (LocalDate) -> Unit,
    onNoteChange: (String) -> Unit,
    onFeeChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onReloadConflict: () -> Unit,
    onCancelOperation: () -> Unit,
    onCreateRefund: (
        originalPurchaseId: String,
        amountRaw: String,
        occurredOn: LocalDate,
        note: String,
        expectedGeneration: Long,
        expectedOriginalVersion: Long,
    ) -> Unit,
) {
    val amountFocus = remember { FocusRequester() }
    var showRefundDialog by remember { mutableStateOf(false) }

    LaunchedEffect(state.isReady, state.isEditMode) {
        if (state.isReady && !state.isEditMode) {
            runCatching { amountFocus.requestFocus() }
        }
    }

    LaunchedEffect(state.savedOperationId) {
        if (state.savedOperationId != null) {
            onClose()
        }
    }

    val filteredCategories = when (state.kind) {
        OperationKind.INCOME -> categories.filter { !it.archived && it.kind == CategoryKind.INCOME }
        OperationKind.EXPENSE, OperationKind.FEE -> categories.filter { !it.archived && it.kind == CategoryKind.EXPENSE }
        else -> emptyList()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
                title = { Text(if (state.isEditMode) "Редактирование" else "Новая операция") },
                navigationIcon = {
                    TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Закрыть", color = MaterialTheme.colorScheme.onBackground)
                    }
                },
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxWidth().imePadding(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val saveBlocked = !state.isReady || state.isSaving || state.conflict is EditorConflict.GenerationMismatch
                    Button(
                        onClick = onSubmit,
                        enabled = !saveBlocked,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Text(
                            text = if (state.isSaving) "Сохранение…" else "Сохранить",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.conflict?.let { conflict ->
                item(key = "conflict_banner") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = when (conflict) {
                                    is EditorConflict.VersionConflict -> conflict.message
                                    is EditorConflict.GenerationMismatch -> conflict.message
                                },
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            if (conflict is EditorConflict.VersionConflict) {
                                OutlinedButton(
                                    onClick = onReloadConflict,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Перечитать запись")
                                }
                            }
                        }
                    }
                }
            }

            if (!state.isEditMode) {
                item(key = "kind_selector") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            OperationKind.EXPENSE to "Расход",
                            OperationKind.INCOME to "Доход",
                            OperationKind.TRANSFER to "Перевод",
                        ).forEach { (kind, label) ->
                            FilterChip(
                                selected = state.kind == kind,
                                onClick = { onKindChange(kind) },
                                label = { Text(label) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                }
            }

            item(key = "amount_field") {
                OutlinedTextField(
                    value = state.amountRaw,
                    onValueChange = onAmountChange,
                    label = { Text("Сумма (сом)") },
                    placeholder = { Text("17,00") },
                    isError = state.error != null,
                    supportingText = state.error?.let { err -> { Text(err) } },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.headlineLarge,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(amountFocus),
                )
            }

            if (!state.isEditMode) {
                item(key = "account_selector") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = if (state.kind == OperationKind.TRANSFER) "Со счёта" else "Счёт",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            accounts.forEach { acc ->
                                FilterChip(
                                    selected = state.accountId == acc.id,
                                    onClick = { onAccountChange(acc.id) },
                                    label = { Text(acc.name) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                }

                if (state.kind == OperationKind.TRANSFER) {
                    item(key = "target_account_selector") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "На счёт",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                accounts.filter { it.id != state.accountId }.forEach { acc ->
                                    FilterChip(
                                        selected = state.targetAccountId == acc.id,
                                        onClick = { onTargetAccountChange(acc.id) },
                                        label = { Text(acc.name) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                        }
                    }

                    item(key = "fee_field") {
                        OutlinedTextField(
                            value = state.feeRaw,
                            onValueChange = onFeeChange,
                            label = { Text("Комиссия (необязательно)") },
                            placeholder = { Text("0,00") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            item(key = "date_selector") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Дата: ${SakutaFormatters.formatFullDate(state.occurredOn)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = state.occurredOn == today,
                            onClick = { onDateChange(today) },
                            label = { Text("Сегодня") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        FilterChip(
                            selected = state.occurredOn == today.minusDays(1),
                            onClick = { onDateChange(today.minusDays(1)) },
                            label = { Text("Вчера") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        OutlinedButton(
                            onClick = { onDateChange(state.occurredOn.minusDays(1)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("−1 день") }
                        OutlinedButton(
                            onClick = { onDateChange(state.occurredOn.plusDays(1)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("+1 день") }
                    }
                }
            }

            if (state.kind != OperationKind.TRANSFER && state.kind != OperationKind.REFUND) {
                item(key = "category_selector") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Категория",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = state.categoryId == null,
                                onClick = { onCategoryChange(null) },
                                label = { Text("Без категории") },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                            filteredCategories.forEach { cat ->
                                FilterChip(
                                    selected = state.categoryId == cat.id,
                                    onClick = { onCategoryChange(cat.id) },
                                    label = { Text(cat.name) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                }
            }

            item(key = "note_field") {
                OutlinedTextField(
                    value = state.note,
                    onValueChange = onNoteChange,
                    label = { Text("Комментарий") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (state.isEditMode && state.editingOperationId != null) {
                item(key = "edit_actions") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.kind == OperationKind.EXPENSE) {
                            OutlinedButton(
                                onClick = { showRefundDialog = true },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text("Оформить возврат") }
                        }
                        OutlinedButton(
                            onClick = onCancelOperation,
                            enabled = !state.isSaving && state.conflict !is EditorConflict.GenerationMismatch,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = "Отменить операцию",
                                color = LocalSakutaColors.current.accentText,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showRefundDialog && state.editingOperationId != null) {
        var refundAmount by rememberSaveable { mutableStateOf(state.amountRaw) }
        var refundNote by rememberSaveable { mutableStateOf("Возврат") }
        AlertDialog(
            onDismissRequest = { showRefundDialog = false },
            title = { Text("Оформить возврат") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = refundAmount,
                        onValueChange = { refundAmount = it },
                        label = { Text("Сумма возврата (сом)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    OutlinedTextField(
                        value = refundNote,
                        onValueChange = { refundNote = it },
                        label = { Text("Комментарий") },
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onCreateRefund(
                        state.editingOperationId,
                        refundAmount,
                        today,
                        refundNote,
                        state.capturedGeneration,
                        state.capturedVersion,
                    )
                    showRefundDialog = false
                    onClose()
                }) { Text("Добавить возврат") }
            },
            dismissButton = {
                TextButton(onClick = { showRefundDialog = false }) { Text("Отмена") }
            },
        )
    }
}
