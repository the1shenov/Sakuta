package com.the1shenov.sakuta.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.ui.design.GlassIntensity
import com.the1shenov.sakuta.ui.design.LiquidGlassSurface
import com.the1shenov.sakuta.ui.design.LocalSakutaPalette
import com.the1shenov.sakuta.ui.design.SakutaIcons
import com.the1shenov.sakuta.ui.design.SakutaRadii
import com.the1shenov.sakuta.ui.design.SakutaSpacing
import com.the1shenov.sakuta.ui.design.pressScaleClickable
import com.the1shenov.sakuta.ui.design.tabular
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OperationEditorScreen(
    state: OperationEditorState,
    accounts: List<Account>,
    categories: List<Category>,
    today: LocalDate,
    hideBalances: Boolean = false,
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
    val palette = LocalSakutaPalette.current
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var showRefundDialog by remember { mutableStateOf(false) }
    var revealMaskedEditAmount by rememberSaveable(state.editingOperationId, hideBalances) {
        mutableStateOf(!hideBalances || !state.isEditMode)
    }
    val amountMasked = state.isEditMode && hideBalances && !revealMaskedEditAmount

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

    val appendKey: (String) -> Unit = { key ->
        if (!amountMasked) {
            val cur = state.amountRaw
            val next = when (key) {
                "⌫" -> if (cur.isNotEmpty()) cur.dropLast(1) else ""
                "," -> if (cur.contains(',') || cur.contains('.')) cur else if (cur.isEmpty()) "0," else "$cur,"
                else -> {
                    val sepIdx = cur.indexOfFirst { it == ',' || it == '.' }
                    if (sepIdx >= 0 && cur.length - sepIdx - 1 >= 2) cur else cur + key
                }
            }
            onAmountChange(next)
        }
    }

    Scaffold(
        containerColor = palette.background,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.background)
                    .statusBarsPadding()
                    .padding(horizontal = SakutaSpacing.sm, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .pressScaleClickable { onClose() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SakutaIcons.Close, contentDescription = "Закрыть", tint = palette.primaryText, modifier = Modifier.size(20.dp))
                }
                Text(
                    text = if (state.isEditMode) "Редактирование" else "Новая операция",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.primaryText,
                )
            }
        },
        bottomBar = {
            Surface(
                color = palette.background,
                modifier = Modifier.fillMaxWidth().imePadding().navigationBarsPadding(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = SakutaSpacing.lg, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Hide built-in numeric keypad when system IME is active (e.g. editing fee or note) or amount is masked.
                    if (!imeVisible && !amountMasked) {
                        MonochromeNumericKeypad(onKeyPress = appendKey)
                    }

                    val saveBlocked = !state.isReady || state.isSaving || state.conflict is EditorConflict.GenerationMismatch
                    Button(
                        onClick = onSubmit,
                        enabled = !saveBlocked,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Text(
                            text = if (state.isSaving) "Сохранение…" else "Сохранить",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(horizontal = SakutaSpacing.lg, vertical = SakutaSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(SakutaSpacing.md),
        ) {
            state.conflict?.let { conflict ->
                item(key = "conflict_banner") {
                    LiquidGlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = SakutaRadii.card,
                        intensity = GlassIntensity.MODERATE,
                    ) {
                        Column(
                            modifier = Modifier.padding(SakutaSpacing.lg),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = when (conflict) {
                                    is EditorConflict.VersionConflict -> conflict.message
                                    is EditorConflict.GenerationMismatch -> conflict.message
                                },
                                color = palette.primaryText,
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

            // Segmented operation type switcher
            if (!state.isEditMode) {
                item(key = "kind_selector") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(palette.secondarySurface)
                            .padding(3.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            listOf(
                                OperationKind.EXPENSE to "Расход",
                                OperationKind.INCOME to "Доход",
                                OperationKind.TRANSFER to "Перевод",
                            ).forEach { (kind, label) ->
                                val selected = state.kind == kind
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 42.dp)
                                        .clip(RoundedCornerShape(13.dp))
                                        .background(if (selected) palette.primaryAccent else Color.Transparent)
                                        .pressScaleClickable { onKindChange(kind) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) palette.onPrimaryAccent else palette.secondaryText,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Large centered amount display
            item(key = "amount_hero") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val signPrefix = when (state.kind) {
                        OperationKind.EXPENSE, OperationKind.FEE -> "−"
                        OperationKind.INCOME, OperationKind.REFUND -> "+"
                        OperationKind.TRANSFER -> ""
                    }
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        val displayAmount = when {
                            amountMasked -> SakutaFormatters.MASKED_AMOUNT
                            state.amountRaw.isEmpty() -> "0,00"
                            else -> "$signPrefix${state.amountRaw}"
                        }
                        Text(
                            text = displayAmount,
                            style = MaterialTheme.typography.headlineLarge.copy(fontSize = 36.sp, lineHeight = 42.sp).tabular(),
                            color = if (state.amountRaw.isEmpty() && !amountMasked) palette.tertiaryText else palette.primaryText,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(
                            text = "сом",
                            style = MaterialTheme.typography.headlineSmall,
                            color = palette.secondaryText,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    if (amountMasked) {
                        TextButton(onClick = { revealMaskedEditAmount = true }) {
                            Text("Показать и изменить сумму")
                        }
                    }
                    state.error?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.primaryText,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            // Account selector
            if (!state.isEditMode) {
                item(key = "account_selector") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = if (state.kind == OperationKind.TRANSFER) "Со счёта" else "Счёт",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.secondaryText,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            accounts.forEach { acc ->
                                FilterChip(
                                    selected = state.accountId == acc.id,
                                    onClick = { onAccountChange(acc.id) },
                                    label = { Text(acc.name) },
                                )
                            }
                        }
                    }
                }

                if (state.kind == OperationKind.TRANSFER) {
                    item(key = "target_account_selector") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("На счёт", style = MaterialTheme.typography.bodyMedium, color = palette.secondaryText)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                accounts.filter { it.id != state.accountId }.forEach { acc ->
                                    FilterChip(
                                        selected = state.targetAccountId == acc.id,
                                        onClick = { onTargetAccountChange(acc.id) },
                                        label = { Text(acc.name) },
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
                            shape = RoundedCornerShape(SakutaRadii.field),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // Compact Date row
            item(key = "date_selector") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = SakutaFormatters.formatFullDate(state.occurredOn),
                        style = MaterialTheme.typography.bodyLarge,
                        color = palette.primaryText,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = state.occurredOn == today,
                            onClick = { onDateChange(today) },
                            label = { Text("Сегодня") },
                        )
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(palette.secondarySurface)
                                .pressScaleClickable { onDateChange(state.occurredOn.minusDays(1)) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(SakutaIcons.ChevronLeft, contentDescription = "Предыдущий день", tint = palette.primaryText, modifier = Modifier.size(16.dp))
                        }
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(palette.secondarySurface)
                                .pressScaleClickable { onDateChange(state.occurredOn.plusDays(1)) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(SakutaIcons.ChevronRight, contentDescription = "Следующий день", tint = palette.primaryText, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Categories
            if (state.kind != OperationKind.TRANSFER && state.kind != OperationKind.REFUND) {
                item(key = "category_selector") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Категория", style = MaterialTheme.typography.bodyMedium, color = palette.secondaryText)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = state.categoryId == null,
                                onClick = { onCategoryChange(null) },
                                label = { Text("Без категории") },
                            )
                            filteredCategories.forEach { cat ->
                                FilterChip(
                                    selected = state.categoryId == cat.id,
                                    onClick = { onCategoryChange(cat.id) },
                                    label = { Text(cat.name) },
                                )
                            }
                        }
                    }
                }
            }

            // Note
            item(key = "note_field") {
                OutlinedTextField(
                    value = state.note,
                    onValueChange = onNoteChange,
                    placeholder = { Text("Комментарий") },
                    singleLine = true,
                    shape = RoundedCornerShape(SakutaRadii.field),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (state.isEditMode && state.editingOperationId != null) {
                item(key = "edit_actions") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (state.kind == OperationKind.EXPENSE) {
                            OutlinedButton(
                                onClick = { showRefundDialog = true },
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) { Text("Возврат") }
                        }
                        OutlinedButton(
                            onClick = onCancelOperation,
                            enabled = !state.isSaving && state.conflict !is EditorConflict.GenerationMismatch,
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) { Text("Отменить") }
                    }
                }
            }
        }
    }

    if (showRefundDialog && state.editingOperationId != null) {
        var refundAmount by rememberSaveable { mutableStateOf(if (amountMasked) "" else state.amountRaw) }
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

@Composable
private fun MonochromeNumericKeypad(
    onKeyPress: (String) -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val rows = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        listOf(",", "0", "⌫"),
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { key ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.surface)
                            .pressScaleClickable(scaleOnPress = 0.95f) { onKeyPress(key) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (key == "⌫") {
                            Icon(
                                imageVector = SakutaIcons.Backspace,
                                contentDescription = "Удалить символ",
                                tint = palette.primaryText,
                                modifier = Modifier.size(20.dp),
                            )
                        } else {
                            Text(
                                text = key,
                                style = MaterialTheme.typography.titleLarge.tabular(),
                                fontWeight = FontWeight.Medium,
                                color = palette.primaryText,
                            )
                        }
                    }
                }
            }
        }
    }
}
