package com.the1shenov.sakuta.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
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
import kotlinx.coroutines.awaitCancellation
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
fun OperationEditorScreen(
    state: OperationEditorState,
    accounts: List<Account>,
    categories: List<Category>,
    today: LocalDate,
    hideBalances: Boolean = false,
    onClose: () -> Unit,
    onAfterSaveClose: () -> Unit,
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
    onResumeDraftConflict: () -> Unit,
    onDiscardDraftConflict: () -> Unit,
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
    val context = LocalContext.current
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var showRefundDialog by remember { mutableStateOf(false) }
    var revealMaskedEditAmount by rememberSaveable(state.editingOperationId, hideBalances) {
        mutableStateOf(!hideBalances || !state.isEditMode)
    }
    val amountMasked = state.isEditMode && hideBalances && !revealMaskedEditAmount

    // Track cursor & selection for the amount BasicTextField (TD-05).
    var amountFieldValue by remember(state.draftId, state.editingOperationId) {
        mutableStateOf(TextFieldValue(state.amountRaw, TextRange(state.amountRaw.length)))
    }
    LaunchedEffect(state.amountRaw) {
        if (amountFieldValue.text != state.amountRaw) {
            val newLen = state.amountRaw.length
            val start = amountFieldValue.selection.start.coerceIn(0, newLen)
            val end = amountFieldValue.selection.end.coerceIn(0, newLen)
            amountFieldValue = TextFieldValue(
                text = state.amountRaw,
                selection = if (amountFieldValue.text.isEmpty()) TextRange(newLen) else TextRange(start, end),
            )
        }
    }

    LaunchedEffect(state.savedOperationId) {
        if (state.savedOperationId != null) {
            onAfterSaveClose()
        }
    }

    val filteredCategories = when (state.kind) {
        OperationKind.INCOME -> categories.filter { !it.archived && it.kind == CategoryKind.INCOME }
        OperationKind.EXPENSE, OperationKind.FEE -> categories.filter { !it.archived && it.kind == CategoryKind.EXPENSE }
        else -> emptyList()
    }

    val applyKeypadKey: (String) -> Unit = { key ->
        if (!amountMasked && state.pendingDraftConflict == null) {
            val current = AmountInputValue(
                text = amountFieldValue.text,
                selectionStart = amountFieldValue.selection.start,
                selectionEnd = amountFieldValue.selection.end,
            )
            val updated = AmountInputEditor.applyKey(current, key)
            amountFieldValue = TextFieldValue(
                text = updated.text,
                selection = TextRange(updated.selectionStart, updated.selectionEnd),
            )
            if (updated.text != state.amountRaw) {
                onAmountChange(updated.text)
            }
        }
    }

    // Explicit user-initiated paste only — never reads clipboard in background (TD-05).
    val applyExplicitPaste: () -> Unit = {
        if (!amountMasked && state.pendingDraftConflict == null) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val rawClip = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
            if (!rawClip.isNullOrBlank()) {
                val current = AmountInputValue(
                    text = amountFieldValue.text,
                    selectionStart = amountFieldValue.selection.start,
                    selectionEnd = amountFieldValue.selection.end,
                )
                val updated = AmountInputEditor.applyPaste(current, rawClip)
                amountFieldValue = TextFieldValue(
                    text = updated.text,
                    selection = TextRange(updated.selectionStart, updated.selectionEnd),
                )
                if (updated.text != state.amountRaw) {
                    onAmountChange(updated.text)
                }
            }
        }
    }

    val noAccountsAvailable = !state.isEditMode && accounts.isEmpty()
    val insufficientAccountsForTransfer = !state.isEditMode && state.kind == OperationKind.TRANSFER && accounts.size < 2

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
                    // Hide built-in numeric keypad when system IME is active (e.g. fee/note) or amount is masked.
                    if (!imeVisible && !amountMasked && state.pendingDraftConflict == null) {
                        MonochromeNumericKeypad(onKeyPress = applyKeypadKey)
                    }

                    val saveBlocked = !state.isReady ||
                        state.isSaving ||
                        state.pendingDraftConflict != null ||
                        noAccountsAvailable ||
                        insufficientAccountsForTransfer ||
                        state.conflict is EditorConflict.GenerationMismatch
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

            // Large centered editable amount field with cursor, selection, in-place edits, and explicit paste (TD-05)
            item(key = "amount_hero") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val signPrefix = when (state.kind) {
                        OperationKind.EXPENSE, OperationKind.FEE -> "−"
                        OperationKind.INCOME, OperationKind.REFUND -> "+"
                        OperationKind.TRANSFER -> ""
                    }
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (amountMasked) {
                            Text(
                                text = SakutaFormatters.MASKED_AMOUNT,
                                style = MaterialTheme.typography.headlineLarge.copy(fontSize = 36.sp, lineHeight = 42.sp).tabular(),
                                color = palette.primaryText,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { contentDescription = "Сумма скрыта" },
                            )
                        } else {
                            if (signPrefix.isNotEmpty() && amountFieldValue.text.isNotEmpty()) {
                                Text(
                                    text = signPrefix,
                                    style = MaterialTheme.typography.headlineLarge.copy(fontSize = 36.sp, lineHeight = 42.sp).tabular(),
                                    color = palette.primaryText,
                                )
                            }
                            // Suppress platform IME while keeping native cursor, selection handles, and Copy/Paste menu.
                            InterceptPlatformTextInput(
                                interceptor = { _, _ -> awaitCancellation() },
                            ) {
                                BasicTextField(
                                    value = amountFieldValue,
                                    onValueChange = { incoming ->
                                        amountFieldValue = incoming
                                        if (incoming.text != state.amountRaw) {
                                            onAmountChange(incoming.text)
                                        }
                                    },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.headlineLarge
                                        .copy(
                                            fontSize = 36.sp,
                                            lineHeight = 42.sp,
                                            color = palette.primaryText,
                                            textAlign = TextAlign.Center,
                                        )
                                        .tabular(),
                                    cursorBrush = SolidColor(palette.primaryText),
                                    modifier = Modifier
                                        .width(IntrinsicSize.Min)
                                        .widthIn(min = 92.dp, max = 260.dp)
                                        .semantics { contentDescription = "Сумма операции в сомах" },
                                    decorationBox = { innerTextField ->
                                        Box(contentAlignment = Alignment.Center) {
                                            if (amountFieldValue.text.isEmpty()) {
                                                Text(
                                                    text = "0,00",
                                                    style = MaterialTheme.typography.headlineLarge
                                                        .copy(fontSize = 36.sp, lineHeight = 42.sp)
                                                        .tabular(),
                                                    color = palette.tertiaryText,
                                                    textAlign = TextAlign.Center,
                                                )
                                            }
                                            innerTextField()
                                        }
                                    },
                                )
                            }
                        }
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
                    } else {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.secondarySurface)
                                .pressScaleClickable { applyExplicitPaste() }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = "Вставить из буфера",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.secondaryText,
                            )
                        }
                    }

                    val displayedError = state.error ?: state.liveAmountError
                    displayedError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.primaryText,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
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
                        if (accounts.isEmpty()) {
                            Text(
                                text = "Нет доступных активных счетов. Создайте счёт на вкладке «Счета».",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.primaryText,
                            )
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                accounts.forEach { acc ->
                                    FilterChip(
                                        selected = state.accountId == acc.id,
                                        onClick = { onAccountChange(acc.id) },
                                        label = { Text(if (acc.hiddenOnHome) "${acc.name} (скрыт)" else acc.name) },
                                    )
                                }
                            }
                        }
                    }
                }

                if (state.kind == OperationKind.TRANSFER) {
                    item(key = "target_account_selector") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("На счёт", style = MaterialTheme.typography.bodyMedium, color = palette.secondaryText)
                            val targetCandidates = accounts.filter { it.id != state.accountId }
                            if (targetCandidates.isEmpty()) {
                                Text(
                                    text = "Для перевода между счетами нужно минимум два активных счёта.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.secondaryText,
                                )
                            } else {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    targetCandidates.forEach { acc ->
                                        FilterChip(
                                            selected = state.targetAccountId == acc.id,
                                            onClick = { onTargetAccountChange(acc.id) },
                                            label = { Text(if (acc.hiddenOnHome) "${acc.name} (скрыт)" else acc.name) },
                                        )
                                    }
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

    // Draft conflict dialog (TD-04/12): never silently discard unfinished draft or ignore requested kind.
    state.pendingDraftConflict?.let { conflict ->
        val existingLabel = SakutaFormatters.operationKindLabel(conflict.existingKind)
        val requestedLabel = SakutaFormatters.operationKindLabel(conflict.requestedKind)
        val existingAccName = conflict.existingDraft.accountId?.let { id ->
            accounts.firstOrNull { it.id == id }?.name
        }
        val requestedAccName = conflict.requestedAccountId?.let { id ->
            accounts.firstOrNull { it.id == id }?.name
        }
        val detailParts = buildList {
            if (existingAccName != null) {
                add("счёт $existingAccName")
            }
            if (conflict.existingDraft.amountRaw.isNotBlank()) {
                add(if (hideBalances) "сумма скрыта" else "${conflict.existingDraft.amountRaw} сом")
            }
            if (conflict.existingDraft.note.isNotBlank()) {
                add("«${conflict.existingDraft.note.trim()}»")
            }
        }
        val detailsSuffix = if (detailParts.isNotEmpty()) " (${detailParts.joinToString(", ")})" else ""
        val requestedAccSuffix = if (requestedAccName != null && requestedAccName != existingAccName) {
            " со счёта «$requestedAccName»"
        } else {
            ""
        }
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text("Незавершённый черновик") },
            text = {
                Text(
                    "Сохранён черновик: $existingLabel$detailsSuffix. Продолжить его или начать новую операцию «$requestedLabel»$requestedAccSuffix?",
                )
            },
            confirmButton = {
                Button(onClick = onResumeDraftConflict) {
                    Text("Продолжить")
                }
            },
            dismissButton = {
                TextButton(onClick = onDiscardDraftConflict) {
                    Text("Начать новое")
                }
            },
        )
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
                    onAfterSaveClose()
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
