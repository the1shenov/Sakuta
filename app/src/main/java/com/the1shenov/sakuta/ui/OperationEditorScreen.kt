package com.the1shenov.sakuta.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AmountParseResult
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.ui.design.GlassIntensity
import com.the1shenov.sakuta.ui.design.Graphite
import com.the1shenov.sakuta.ui.design.LiquidGlassKeySurface
import com.the1shenov.sakuta.ui.design.LiquidGlassSurface
import com.the1shenov.sakuta.ui.design.LocalSakutaPalette
import com.the1shenov.sakuta.ui.design.SakutaIcons
import com.the1shenov.sakuta.ui.design.SakutaRadii
import com.the1shenov.sakuta.ui.design.SakutaSpacing
import com.the1shenov.sakuta.ui.design.pressScaleClickable
import com.the1shenov.sakuta.ui.design.tabular
import kotlinx.coroutines.awaitCancellation
import java.time.LocalDate
import java.time.YearMonth

private enum class EditorSheetKind {
    NONE,
    ACCOUNT,
    TARGET_ACCOUNT,
    CATEGORY,
    DATE,
    NOTE,
    FEE,
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    var activeSheet by remember { mutableStateOf(EditorSheetKind.NONE) }
    var showRefundDialog by remember { mutableStateOf(false) }
    var revealMaskedEditAmount by remember(state.editingOperationId, hideBalances, state.isEditMode) {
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
    val sameAccountTransfer = !state.isEditMode &&
        state.kind == OperationKind.TRANSFER &&
        (state.targetAccountId == null || state.targetAccountId == state.accountId)

    val isAmountValidForSave = if (amountMasked) {
        true
    } else {
        val parsed = MoneyParser.parsePositiveTyiyn(state.amountRaw)
        parsed is AmountParseResult.Valid && parsed.minorUnits > 0L && state.liveAmountError == null
    }

    val invalidFee = !state.isEditMode && state.kind == OperationKind.TRANSFER && state.feeRaw.isNotBlank() &&
        AmountInputEditor.validateForSubmit(state.feeRaw, allowZero = true) is AmountParseResult.Invalid
    val saveBlocked = !state.isReady ||
        state.isSaving || state.savedOperationId != null || invalidFee || state.accountId == null ||
        state.pendingDraftConflict != null ||
        noAccountsAvailable ||
        insufficientAccountsForTransfer ||
        sameAccountTransfer ||
        !isAmountValidForSave ||
        state.conflict is EditorConflict.GenerationMismatch

    val selectedAccountName = accounts.firstOrNull { it.id == state.accountId }?.let { acc ->
        if (acc.hiddenOnHome) "${acc.name} (скрыт)" else acc.name
    } ?: if (accounts.isEmpty()) "Нет счетов" else "Выбрать"

    val selectedTargetAccountName = accounts.firstOrNull { it.id == state.targetAccountId && it.id != state.accountId }?.let { acc ->
        if (acc.hiddenOnHome) "${acc.name} (скрыт)" else acc.name
    } ?: if (accounts.size < 2) "Нужно 2 счёта" else "Выбрать"

    val selectedCategoryName = state.categoryId?.let { id ->
        categories.firstOrNull { it.id == id }?.name
    } ?: "Без категории"

    val dateDisplayValue = if (state.occurredOn == today) {
        "Сегодня"
    } else {
        SakutaFormatters.formatShortDate(state.occurredOn)
    }

    val noteDisplayValue = state.note.trim().ifEmpty { "Добавить" }
    val feeDisplayValue = state.feeRaw.trim().let { raw ->
        if (raw.isEmpty()) "Без комиссии" else "$raw сом"
    }

    val hideKeypadForTextInput = imeVisible ||
        activeSheet == EditorSheetKind.NOTE ||
        activeSheet == EditorSheetKind.FEE ||
        amountMasked ||
        state.pendingDraftConflict != null

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        val keyHeight = when {
            maxHeight < 670.dp -> 48.dp
            maxHeight < 760.dp -> 50.dp
            else -> 54.dp + ((maxHeight - 820.dp) / 10f).coerceIn(0.dp, 10.dp)
        }
        val keypadToSaveGap = if (maxHeight < 700.dp) 24.dp else 26.dp
        val scrollState = rememberScrollState()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = SakutaSpacing.lg),
        ) {
            // Top bar: left round close button + right unified glass segmented capsule (or edit badge).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LiquidGlassKeySurface(
                    onClick = onClose,
                    cornerRadius = 24.dp,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = "Закрыть" },
                ) {
                    Icon(
                        imageVector = SakutaIcons.Close,
                        contentDescription = null,
                        tint = palette.primaryText,
                        modifier = Modifier.size(20.dp),
                    )
                }

                if (!state.isEditMode) {
                    EditorKindSegmentedCapsule(
                        selected = state.kind,
                        onSelect = onKindChange,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    LiquidGlassSurface(
                        graphite = true,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        cornerRadius = 24.dp,
                        intensity = GlassIntensity.SUBTLE,
                    ) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Редактирование",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.primaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = SakutaFormatters.operationKindLabel(state.kind),
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.secondaryText,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            EditorMiddle(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
                keyHeight = keyHeight,
                ordinary = !state.isEditMode && state.kind != OperationKind.TRANSFER &&
                    !hideKeypadForTextInput && state.conflict == null && state.error == null &&
                    state.liveAmountError == null && !noAccountsAvailable,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Conflict banner if present
                    state.conflict?.let { conflict ->
                        Spacer(modifier = Modifier.height(6.dp))
                        LiquidGlassSurface(
                            graphite = true,
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = SakutaRadii.card,
                            intensity = GlassIntensity.MODERATE,
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = when (conflict) {
                                        is EditorConflict.VersionConflict -> conflict.message
                                        is EditorConflict.GenerationMismatch -> conflict.message
                                    },
                                    color = palette.primaryText,
                                    style = MaterialTheme.typography.bodyMedium,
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

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        EditorAmount(
                            value = amountFieldValue,
                            kind = state.kind,
                            masked = amountMasked,
                            onChange = { incoming ->
                                amountFieldValue = incoming
                                if (incoming.text != state.amountRaw) onAmountChange(incoming.text)
                            },
                            onPaste = applyExplicitPaste,
                        )
                        if (amountMasked) {
                            TextButton(onClick = { revealMaskedEditAmount = true }) {
                                Text("Показать и изменить сумму", color = palette.primaryText)
                            }
                        }

                        val displayedError = if (amountMasked) {
                            if (state.error != null) "Не удалось сохранить изменения" else null
                        } else state.error ?: state.liveAmountError ?: when {
                            invalidFee -> "Проверьте сумму комиссии."
                            noAccountsAvailable -> "Нет доступных активных счетов."
                            insufficientAccountsForTransfer -> "Для перевода нужно минимум два активных счёта."
                            else -> null
                        }
                        displayedError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.primaryText,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                    }

                }
                Column(Modifier.fillMaxWidth()) {
                    LiquidGlassSurface(
                        graphite = true,
                        modifier = Modifier.fillMaxWidth().testTag("parameters"),
                        cornerRadius = 24.dp,
                        intensity = GlassIntensity.SUBTLE,
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            EditorParameterRow(
                                icon = SakutaIcons.Wallet,
                                label = if (state.kind == OperationKind.TRANSFER) "Со счёта" else "Счёт",
                                value = selectedAccountName,
                                enabled = !state.isEditMode && accounts.isNotEmpty(),
                                showChevron = !state.isEditMode && accounts.isNotEmpty(),
                                onClick = { activeSheet = EditorSheetKind.ACCOUNT },
                            )

                            if (!state.isEditMode && state.kind == OperationKind.TRANSFER) {
                                HorizontalDivider(
                                    color = palette.secondaryText.copy(alpha = 0.34f),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                                EditorParameterRow(
                                    icon = SakutaIcons.Transfer,
                                    label = "На счёт",
                                    value = selectedTargetAccountName,
                                    enabled = accounts.size >= 2,
                                    showChevron = accounts.size >= 2,
                                    onClick = { activeSheet = EditorSheetKind.TARGET_ACCOUNT },
                                )
                            }

                            if (state.kind != OperationKind.TRANSFER && state.kind != OperationKind.REFUND) {
                                HorizontalDivider(
                                    color = palette.secondaryText.copy(alpha = 0.34f),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                                EditorParameterRow(
                                    icon = SakutaIcons.CategoryGrid,
                                    label = "Категория",
                                    value = selectedCategoryName,
                                    enabled = true,
                                    showChevron = true,
                                    onClick = { activeSheet = EditorSheetKind.CATEGORY },
                                )
                            }

                            HorizontalDivider(
                                color = palette.secondaryText.copy(alpha = 0.34f),
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                            EditorParameterRow(
                                icon = SakutaIcons.Calendar,
                                label = "Дата",
                                value = dateDisplayValue,
                                enabled = true,
                                showChevron = true,
                                onClick = { activeSheet = EditorSheetKind.DATE },
                            )

                            HorizontalDivider(
                                color = palette.secondaryText.copy(alpha = 0.34f),
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                            EditorParameterRow(
                                icon = SakutaIcons.Comment,
                                label = "Комментарий",
                                value = noteDisplayValue,
                                valueMuted = state.note.isBlank(),
                                enabled = true,
                                showChevron = true,
                                onClick = { activeSheet = EditorSheetKind.NOTE },
                            )

                            if (!state.isEditMode && state.kind == OperationKind.TRANSFER) {
                                HorizontalDivider(
                                    color = palette.secondaryText.copy(alpha = 0.34f),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                                EditorParameterRow(
                                    icon = SakutaIcons.ExpenseArrow,
                                    label = "Комиссия",
                                    value = feeDisplayValue,
                                    valueMuted = state.feeRaw.isBlank(),
                                    enabled = true,
                                    showChevron = true,
                                    onClick = { activeSheet = EditorSheetKind.FEE },
                                )
                            }
                        }
                    }

                    // Edit-mode actions (Refund / Cancel) remain explicitly accessible.
                    if (state.isEditMode && state.editingOperationId != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        EditorActions(
                            refund = state.kind == OperationKind.EXPENSE,
                            enabled = !state.isSaving && state.conflict !is EditorConflict.GenerationMismatch,
                            onRefund = { showRefundDialog = true },
                            onCancel = onCancelOperation,
                        )
                    }
                }
            }

            // Bottom-anchored numeric keypad + Save button with clear 24–28dp separation on standard screens.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
            ) {
                if (!hideKeypadForTextInput) {
                    MonochromeNumericKeypad(
                        keyHeight = keyHeight,
                        onKeyPress = applyKeypadKey,
                    )
                    Spacer(modifier = Modifier.height(keypadToSaveGap))
                }

                Button(
                    onClick = onSubmit,
                    enabled = !saveBlocked,
                    shape = RoundedCornerShape(27.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryAccent,
                        contentColor = palette.onPrimaryAccent,
                        disabledContainerColor = if (palette.isDark) Graphite.keyBottom else palette.glassKey,
                        disabledContentColor = palette.tertiaryText,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save")
                        .heightIn(min = 54.dp),
                ) {
                    Text(
                        text = if (state.isSaving) "Сохранение…" else "Сохранить",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }

    // ---- Modal Pickers for Account, Target Account, Category, Date, Note, Fee ----
    when (activeSheet) {
        EditorSheetKind.ACCOUNT -> {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = EditorSheetKind.NONE },
                containerColor = palette.glassCard,
                contentColor = palette.primaryText,
            ) {
                EditorOptionSheet(
                    title = if (state.kind == OperationKind.TRANSFER) "Со счёта" else "Выберите счёт",
                    options = accounts.map { acc ->
                        Triple(
                            acc.id,
                            if (acc.hiddenOnHome) "${acc.name} (скрыт)" else acc.name,
                            state.accountId == acc.id,
                        )
                    },
                    onSelect = { id ->
                        onAccountChange(id)
                        activeSheet = EditorSheetKind.NONE
                    },
                )
            }
        }

        EditorSheetKind.TARGET_ACCOUNT -> {
            val targets = accounts.filter { it.id != state.accountId }
            ModalBottomSheet(
                onDismissRequest = { activeSheet = EditorSheetKind.NONE },
                containerColor = palette.glassCard,
                contentColor = palette.primaryText,
            ) {
                EditorOptionSheet(
                    title = "На счёт",
                    options = targets.map { acc ->
                        Triple(
                            acc.id,
                            if (acc.hiddenOnHome) "${acc.name} (скрыт)" else acc.name,
                            state.targetAccountId == acc.id,
                        )
                    },
                    onSelect = { id ->
                        onTargetAccountChange(id)
                        activeSheet = EditorSheetKind.NONE
                    },
                )
            }
        }

        EditorSheetKind.CATEGORY -> {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = EditorSheetKind.NONE },
                containerColor = palette.glassCard,
                contentColor = palette.primaryText,
            ) {
                EditorOptionSheet(
                    title = "Категория",
                    options = buildList {
                        add(Triple("__none__", "Без категории", state.categoryId == null))
                        filteredCategories.forEach { cat ->
                            add(Triple(cat.id, cat.name, state.categoryId == cat.id))
                        }
                    },
                    onSelect = { id ->
                        onCategoryChange(if (id == "__none__") null else id)
                        activeSheet = EditorSheetKind.NONE
                    },
                )
            }
        }

        EditorSheetKind.DATE -> {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = EditorSheetKind.NONE },
                containerColor = palette.glassCard,
                contentColor = palette.primaryText,
            ) {
                EditorCalendarSheet(
                    selectedDate = state.occurredOn,
                    today = today,
                    onSelectDate = { picked ->
                        onDateChange(picked)
                        activeSheet = EditorSheetKind.NONE
                    },
                )
            }
        }

        EditorSheetKind.NOTE -> {
            var draftNote by remember(state.note) { mutableStateOf(state.note) }
            AlertDialog(
                onDismissRequest = { activeSheet = EditorSheetKind.NONE },
                containerColor = palette.glassCard,
                titleContentColor = palette.primaryText,
                textContentColor = palette.secondaryText,
                title = { Text("Комментарий") },
                text = {
                    OutlinedTextField(
                        value = draftNote,
                        onValueChange = { draftNote = it },
                        placeholder = { Text("Например: кофе, продукты") },
                        singleLine = true,
                        shape = RoundedCornerShape(SakutaRadii.field),
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            onNoteChange(draftNote)
                            activeSheet = EditorSheetKind.NONE
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primaryAccent,
                            contentColor = palette.onPrimaryAccent,
                        ),
                    ) {
                        Text("Готово")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { activeSheet = EditorSheetKind.NONE }) {
                        Text("Отмена", color = palette.secondaryText)
                    }
                },
            )
        }

        EditorSheetKind.FEE -> {
            var draftFee by remember(state.feeRaw) { mutableStateOf(state.feeRaw) }
            AlertDialog(
                onDismissRequest = { activeSheet = EditorSheetKind.NONE },
                containerColor = palette.glassCard,
                titleContentColor = palette.primaryText,
                textContentColor = palette.secondaryText,
                title = { Text("Комиссия (сом)") },
                text = {
                    OutlinedTextField(
                        value = draftFee,
                        onValueChange = { draftFee = it },
                        placeholder = { Text("0,00") },
                        singleLine = true,
                        shape = RoundedCornerShape(SakutaRadii.field),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            onFeeChange(draftFee)
                            activeSheet = EditorSheetKind.NONE
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primaryAccent,
                            contentColor = palette.onPrimaryAccent,
                        ),
                    ) {
                        Text("Готово")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            onFeeChange("")
                            activeSheet = EditorSheetKind.NONE
                        },
                    ) {
                        Text("Очистить", color = palette.secondaryText)
                    }
                },
            )
        }

        EditorSheetKind.NONE -> Unit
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
            containerColor = palette.glassCard,
            titleContentColor = palette.primaryText,
            textContentColor = palette.secondaryText,
            title = { Text("Незавершённый черновик") },
            text = {
                Text(
                    "Сохранён черновик: $existingLabel$detailsSuffix. Продолжить его или начать новую операцию «$requestedLabel»$requestedAccSuffix?",
                )
            },
            confirmButton = {
                Button(
                    onClick = onResumeDraftConflict,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryAccent,
                        contentColor = palette.onPrimaryAccent,
                    ),
                ) {
                    Text("Продолжить")
                }
            },
            dismissButton = {
                TextButton(onClick = onDiscardDraftConflict) {
                    Text("Начать новое", color = palette.primaryText)
                }
            },
        )
    }

    if (showRefundDialog && state.editingOperationId != null) {
        var refundAmount by remember(state.editingOperationId, amountMasked) { mutableStateOf(if (amountMasked) "" else state.amountRaw) }
        var refundNote by rememberSaveable { mutableStateOf("Возврат") }
        AlertDialog(
            onDismissRequest = { showRefundDialog = false },
            containerColor = palette.glassCard,
            titleContentColor = palette.primaryText,
            textContentColor = palette.secondaryText,
            title = { Text("Оформить возврат") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                Button(
                    onClick = {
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
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryAccent,
                        contentColor = palette.onPrimaryAccent,
                    ),
                ) { Text("Добавить возврат") }
            },
            dismissButton = {
                TextButton(onClick = { showRefundDialog = false }) {
                    Text("Отмена", color = palette.secondaryText)
                }
            },
        )
    }
}

// verticalScroll preserves the viewport minimum and lets the two children grow past it.
// Measure the actual rows (including error text and actions) before allocating any free space.
@Composable
private fun EditorMiddle(
    modifier: Modifier,
    keyHeight: Dp,
    ordinary: Boolean,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { children, constraints ->
        val loose = constraints.copy(minHeight = 0)
        val amount = children[0].measure(loose)
        val parameters = children[1].measure(loose)
        val spacing = 8.dp.roundToPx()
        val natural = amount.height + parameters.height + spacing * 3
        val height = maxOf(natural, constraints.minHeight)
        val extra = height - natural
        val footer = if (ordinary) (keyHeight * 0.73f).roundToPx() else 18.dp.roundToPx()
        val bottom = spacing + minOf(footer - spacing, extra / 3)
        val aroundAmount = height - amount.height - parameters.height - bottom
        val top = if (ordinary) aroundAmount * 56 / 100 else aroundAmount * 2 / 5
        layout(constraints.maxWidth, height) {
            amount.placeRelative(0, top)
            parameters.placeRelative(0, height - bottom - parameters.height)
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun EditorAmount(
    value: TextFieldValue,
    kind: OperationKind,
    masked: Boolean,
    onChange: (TextFieldValue) -> Unit,
    onPaste: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    if (masked) {
        Text(SakutaFormatters.MASKED_AMOUNT, style = MaterialTheme.typography.headlineLarge,
            color = palette.primaryText, modifier = Modifier.semantics { contentDescription = "Сумма скрыта" })
        return
    }
    val sign = when (kind) {
        OperationKind.EXPENSE, OperationKind.FEE -> "−"
        OperationKind.INCOME, OperationKind.REFUND -> "+"
        OperationKind.TRANSFER -> ""
    }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val digits = MaterialTheme.typography.headlineLarge.tabular().copy(color = palette.primaryText)
    val currency = MaterialTheme.typography.headlineSmall.copy(color = palette.primaryText)
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        // Budget the full cluster, including the caret. Only the native single-line field
        // may scroll when even the smallest style cannot display the entire input.
        val budget = constraints.maxWidth - with(density) { 68.dp.roundToPx() }
        fun digitStyle(size: Int) = digits.copy(fontSize = size.sp, lineHeight = (size + 8).sp)
        fun unitStyle(size: Int) = currency.copy(fontSize = (size / 2).coerceAtLeast(15).sp)
        val text = value.text.ifEmpty { "0" }
        val caret = with(density) { 2.dp.roundToPx() }
        val (size, width) = remember(budget, text, sign, measurer, digits, currency, density) {
            var selected = 14
            var field = 0
            var low = 14
            var high = 50
            while (low <= high) {
                val candidate = (low + high) / 2
                val style = digitStyle(candidate)
                val prefix = if (sign.isEmpty()) 0 else measurer.measure(sign, style, softWrap = false).size.width
                val suffix = measurer.measure("сом", unitStyle(candidate), softWrap = false).size.width
                val required = measurer.measure(text, style, softWrap = false).size.width + caret
                val room = (budget - prefix - suffix).coerceAtLeast(1)
                if (required <= room || candidate == 14) {
                    selected = candidate
                    field = minOf(room, required)
                    low = candidate + 1
                } else high = candidate - 1
            }
            selected to with(density) { field.toDp() }
        }
        val style = digitStyle(size)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("amountGroup")) {
            if (sign.isNotEmpty()) Text(sign, style = style, modifier = Modifier.alignByBaseline())
            InterceptPlatformTextInput(interceptor = { _, _ -> awaitCancellation() }) {
                BasicTextField(
                    value = value,
                    onValueChange = onChange,
                    singleLine = true,
                    textStyle = style,
                    cursorBrush = SolidColor(palette.primaryText),
                    modifier = Modifier.width(width).alignByBaseline().testTag("digits")
                        .semantics { contentDescription = "Сумма операции в сомах" },
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (value.text.isEmpty()) Text("0", style = style)
                            inner()
                        }
                    },
                )
            }
            Spacer(Modifier.width(6.dp))
            Text("сом", style = unitStyle(size), maxLines = 1,
                modifier = Modifier.alignByBaseline().testTag("currency"))
            Spacer(Modifier.width(14.dp))
            LiquidGlassKeySurface(
                onClick = onPaste,
                cornerRadius = 24.dp,
                modifier = Modifier.size(48.dp).semantics { contentDescription = "Вставить из буфера" },
            ) {
                Icon(SakutaIcons.Clipboard, contentDescription = null, tint = palette.primaryText,
                    modifier = Modifier.size(26.dp))
            }
        }
    }
}

@Composable
private fun EditorActions(refund: Boolean, enabled: Boolean, onRefund: () -> Unit, onCancel: () -> Unit) {
    val label = MaterialTheme.typography.labelLarge
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val action: @Composable (String, Modifier, () -> Unit) -> Unit = { text, modifier, click ->
        OutlinedButton(onClick = click, enabled = enabled, modifier = modifier.heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            shape = RoundedCornerShape(18.dp)) { Text(text, style = label) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cancel = "Отменить операцию"
        val required = with(density) { measure.measure(cancel, label).size.width.toDp() } + 32.dp
        val compact = maxWidth < 320.dp || density.fontScale >= 1.25f
        if (refund && !compact && maxWidth >= required * 2 + 8.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                action("Возврат", Modifier.weight(1f), onRefund)
                action(cancel, Modifier.weight(1f), onCancel)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (refund) action("Возврат", Modifier.fillMaxWidth(), onRefund)
                action(cancel, Modifier.fillMaxWidth(), onCancel)
            }
        }
    }
}

@Composable
private fun EditorKindSegmentedCapsule(
    selected: OperationKind,
    onSelect: (OperationKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalSakutaPalette.current
    LiquidGlassSurface(
        graphite = true,
        modifier = modifier,
        cornerRadius = 24.dp,
        intensity = GlassIntensity.SUBTLE,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            listOf(
                OperationKind.EXPENSE to "Расход",
                OperationKind.INCOME to "Доход",
                OperationKind.TRANSFER to "Перевод",
            ).forEach { (kind, label) ->
                val isSelected = selected == kind
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(21.dp))
                        .background(if (isSelected) palette.primaryAccent else Color.Transparent)
                        .pressScaleClickable(scaleOnPress = 0.97f) { onSelect(kind) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) palette.onPrimaryAccent else palette.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorParameterRow(
    icon: ImageVector,
    label: String,
    value: String,
    enabled: Boolean,
    showChevron: Boolean,
    valueMuted: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val fontScale = LocalDensity.current.fontScale
    val rowModifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 54.dp)
        .then(
            if (enabled) {
                Modifier.pressScaleClickable(scaleOnPress = 0.985f) { onClick() }
            } else {
                Modifier
            },
        )
        .padding(horizontal = 16.dp, vertical = 10.dp)
        .semantics(mergeDescendants = true) {
            contentDescription = "$label: $value"
        }

    if (fontScale >= 1.25f) {
        Column(
            modifier = rowModifier,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = palette.primaryText,
                    modifier = Modifier.size(28.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.secondaryText,
                    modifier = Modifier.weight(1f),
                )
                if (showChevron && enabled) {
                    Icon(
                        imageVector = SakutaIcons.ChevronRight,
                        contentDescription = null,
                        tint = palette.secondaryText,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                fontWeight = if (valueMuted) FontWeight.Normal else FontWeight.Medium,
                color = if (valueMuted) palette.secondaryText else palette.primaryText,
                modifier = Modifier.padding(start = 36.dp),
            )
        }
    } else {
        Row(
            modifier = rowModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.primaryText,
                modifier = Modifier.size(28.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                color = palette.secondaryText,
                maxLines = 1,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                fontWeight = if (valueMuted) FontWeight.Normal else FontWeight.Medium,
                color = if (valueMuted) palette.secondaryText else palette.primaryText,
                textAlign = TextAlign.End,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (showChevron && enabled) {
                Icon(
                    imageVector = SakutaIcons.ChevronRight,
                    contentDescription = null,
                    tint = palette.secondaryText,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@Composable
private fun EditorOptionSheet(
    title: String,
    options: List<Triple<String, String, Boolean>>,
    onSelect: (String) -> Unit,
) {
    val palette = LocalSakutaPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = palette.primaryText,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        options.forEachIndexed { idx, (id, label, selected) ->
            if (idx > 0) HorizontalDivider(color = palette.divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .pressScaleClickable { onSelect(id) }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = palette.primaryText,
                    modifier = Modifier.weight(1f),
                )
                if (selected) {
                    Icon(
                        imageVector = SakutaIcons.Check,
                        contentDescription = "Выбрано",
                        tint = palette.primaryText,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun EditorCalendarSheet(
    selectedDate: LocalDate,
    today: LocalDate,
    onSelectDate: (LocalDate) -> Unit,
) {
    val palette = LocalSakutaPalette.current
    var visibleMonth by remember(selectedDate) { mutableStateOf(YearMonth.from(selectedDate)) }
    val daysOfWeek = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Дата операции",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                color = palette.primaryText,
            )
            OutlinedButton(
                onClick = { onSelectDate(today) },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Сегодня", color = palette.primaryText)
            }
        }

        // Quick day step controls + current selected full date
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiquidGlassKeySurface(
                onClick = { onSelectDate(selectedDate.minusDays(1)) },
                cornerRadius = 24.dp,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = "Предыдущий день" },
            ) {
                Icon(SakutaIcons.ChevronLeft, contentDescription = null, tint = palette.primaryText, modifier = Modifier.size(18.dp))
            }
            Text(
                text = SakutaFormatters.formatFullDate(selectedDate),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleSmall,
                color = palette.primaryText,
            )
            LiquidGlassKeySurface(
                onClick = { onSelectDate(selectedDate.plusDays(1)) },
                cornerRadius = 24.dp,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = "Следующий день" },
            ) {
                Icon(SakutaIcons.ChevronRight, contentDescription = null, tint = palette.primaryText, modifier = Modifier.size(18.dp))
            }
        }

        HorizontalDivider(color = palette.divider)

        // Month header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiquidGlassKeySurface(
                onClick = { visibleMonth = visibleMonth.minusMonths(1) },
                cornerRadius = 24.dp,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = "Предыдущий месяц" },
            ) {
                Icon(SakutaIcons.ChevronLeft, contentDescription = null, tint = palette.primaryText, modifier = Modifier.size(16.dp))
            }
            Text(
                text = SakutaFormatters.formatMonth(visibleMonth),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleSmall,
                color = palette.primaryText,
            )
            LiquidGlassKeySurface(
                onClick = { visibleMonth = visibleMonth.plusMonths(1) },
                cornerRadius = 24.dp,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = "Следующий месяц" },
            ) {
                Icon(SakutaIcons.ChevronRight, contentDescription = null, tint = palette.primaryText, modifier = Modifier.size(16.dp))
            }
        }

        // Weekday labels
        Row(modifier = Modifier.fillMaxWidth()) {
            daysOfWeek.forEach { dayName ->
                Text(
                    text = dayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.tertiaryText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Calendar grid
        val firstOfMonth = visibleMonth.atDay(1)
        val leadingEmpty = firstOfMonth.dayOfWeek.value - 1 // Monday = 1 -> 0 leading
        val totalDays = visibleMonth.lengthOfMonth()
        val cells = leadingEmpty + totalDays
        val weeks = (cells + 6) / 7

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (week in 0 until weeks) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    for (dow in 0 until 7) {
                        val cellIndex = week * 7 + dow
                        val dayNum = cellIndex - leadingEmpty + 1
                        if (dayNum in 1..totalDays) {
                            val date = visibleMonth.atDay(dayNum)
                            val isSelected = date == selectedDate
                            val isToday = date == today
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            isSelected -> palette.primaryAccent
                                            isToday -> palette.glassKey
                                            else -> Color.Transparent
                                        },
                                    )
                                    .pressScaleClickable { onSelectDate(date) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = dayNum.toString(),
                                    style = MaterialTheme.typography.bodyMedium.tabular(),
                                    fontWeight = if (isSelected || isToday) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) palette.onPrimaryAccent else palette.primaryText,
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.weight(1f).height(40.dp))
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
    }
}

@Composable
private fun MonochromeNumericKeypad(
    keyHeight: Dp,
    onKeyPress: (String) -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val rows = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        listOf(",", "0", "⌫"),
    )
    Column(Modifier.testTag("keypad"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { key ->
                    LiquidGlassKeySurface(
                        onClick = { onKeyPress(key) },
                        cornerRadius = 16.dp,
                        modifier = Modifier
                            .weight(1f)
                            .height(keyHeight),
                    ) {
                        if (key == "⌫") {
                            Icon(
                                imageVector = SakutaIcons.Backspace,
                                contentDescription = "Удалить символ",
                                tint = palette.primaryText,
                                modifier = Modifier.size(27.dp),
                            )
                        } else {
                            Text(
                                text = key,
                                style = MaterialTheme.typography.titleLarge.copy(fontSize = 27.sp, lineHeight = 30.sp).tabular(),
                                fontWeight = FontWeight.SemiBold,
                                color = palette.primaryText,
                            )
                        }
                    }
                }
            }
        }
    }
}
