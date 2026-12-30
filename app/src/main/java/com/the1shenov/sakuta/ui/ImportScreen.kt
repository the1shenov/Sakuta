package com.the1shenov.sakuta.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.the1shenov.sakuta.data.ImportChoice
import com.the1shenov.sakuta.data.ImportPreview
import com.the1shenov.sakuta.data.ImportSummary
import com.the1shenov.sakuta.data.LedgerSnapshot
import com.the1shenov.sakuta.data.PreviewLine
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.LedgerConstants
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.ui.SakutaFormatters.formatShortDate
import com.the1shenov.sakuta.ui.design.LiquidGlassKeySurface
import com.the1shenov.sakuta.ui.design.LiquidGlassSurface
import com.the1shenov.sakuta.ui.design.LocalSakutaPalette
import com.the1shenov.sakuta.ui.design.SakutaIcons
import com.the1shenov.sakuta.ui.design.tabular

@Composable
internal fun ImportScreen(
    state: ImportUiState,
    ledger: LedgerSnapshot?,
    hideBalances: Boolean,
    onBack: () -> Unit,
    onSelectAccount: (String) -> Unit,
    onPickFile: () -> Unit,
    onChoose: (Int, ImportChoice) -> Unit,
    onReview: () -> Unit,
    onAcknowledge: (Boolean, Boolean) -> Unit,
    onConfirm: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    // A local reveal never changes the Home setting or survives a fresh file selection.
    var reveal by remember(hideBalances, state.accountId, state.step == ImportStep.SELECT) { mutableStateOf(false) }
    val masked = hideBalances && !reveal
    val preview = state.preview
    var detail by remember(preview) { mutableStateOf<Int?>(null) }
    var onlyPending by remember(preview) { mutableStateOf(false) }
    val index = detail
    val back: () -> Unit = {
        if (detail == null) onBack() else detail = null
    }
    BackHandler(enabled = index != null, onBack = back)
    val density = androidx.compose.ui.platform.LocalDensity.current
    val widthPx = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
    val compact = widthPx < with(density) { 360.dp.roundToPx() } || density.fontScale > 1.15f
    val title = when (state.step) {
        ImportStep.SELECT -> if (compact) "Выписки" else "Выписки MBANK"
        ImportStep.READING -> "Чтение файла"
        ImportStep.PREVIEW -> when {
            compact -> if (index == null) "Выписка" else "Связи"
            index == null -> "Предпросмотр"
            else -> "Сопоставление"
        }
        ImportStep.REVIEW -> "Проверка"
        ImportStep.SAVING -> "Импорт"
        ImportStep.DONE -> "Результат"
    }
    val previousList = key(preview?.periodStart, preview?.periodEnd, state.accountId, onlyPending) { rememberLazyListState() }
    val pendingIndices = remember(onlyPending, preview, state.choices) {
        if (onlyPending && preview != null) {
            preview.rows.indices.filter { i ->
                val line = preview.rows[i]
                line.problem != null || (state.choices[i] ?: line.defaultChoice) == null
            }
        } else null
    }
    Column(
        modifier = Modifier.fillMaxSize().background(palette.background)
            .statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.step != ImportStep.SAVING) {
                LiquidGlassKeySurface(modifier = Modifier.size(48.dp), cornerRadius = 24.dp, onClick = back) {
                    Icon(SakutaIcons.BackArrow, contentDescription = "Назад", tint = palette.primaryText)
                }
            }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = palette.primaryText)
            if (hideBalances && state.step != ImportStep.SAVING && state.step != ImportStep.READING) {
                LiquidGlassKeySurface(modifier = Modifier.size(48.dp), cornerRadius = 24.dp, onClick = { reveal = !reveal }) {
                    Icon(
                        imageVector = if (masked) SakutaIcons.EyeClosed else SakutaIcons.EyeOpen,
                        contentDescription = if (masked) "Показать суммы" else "Скрыть суммы",
                        tint = palette.primaryText,
                    )
                }
            }
        }

        val isPreview = state.step == ImportStep.PREVIEW && index == null
        val listState = if (isPreview) previousList else key(state.step, index) { rememberLazyListState() }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("statementList"),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 16.dp),
        ) {
            if (masked && preview != null) {
                item { Hint("Нажмите на глаз, чтобы проверить суммы и выбрать действия.") }
            }
            state.error?.let { error ->
                item {
                    StatementCard {
                        Heading("Не удалось обработать выписку")
                        Hint(if (masked) "Покажите суммы, чтобы увидеть подробности." else error)
                    }
                }
            }
            when (state.step) {
                ImportStep.SELECT -> selectStatement(state, ledger, masked, onSelectAccount, onPickFile)
                ImportStep.READING, ImportStep.SAVING -> item {
                    StatementCard {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (state.step == ImportStep.READING) {
                            Heading("Проверяем формат и строки")
                            Hint("До подтверждения журнал останется без изменений.")
                            StatementButton("Отменить", onClick = onBack)
                        } else {
                            Heading("Проверяем файл и сохраняем операции")
                            Hint("Дождитесь результата.")
                        }
                    }
                }

                ImportStep.PREVIEW, ImportStep.REVIEW -> if (preview != null) {
                    if (index != null) {
                        options(preview.rows[index], state.choices[index], masked) { choice ->
                            onChoose(index, choice)
                            detail = null
                        }
                    } else {
                        if (preview.statement.calculatedClosingMinor != null) {
                            item { StatementBalance(preview, masked, state.datesConfirmed) }
                        }
                        item { Totals(preview, state.summary, masked) }
                        if (state.step == ImportStep.REVIEW) {
                            item {
                                Approvals(state, preview, masked, onAcknowledge)
                            }
                        } else {
                            val pending = state.summary?.let { it.errors + it.unresolved }
                            item {
                                Heading("Строки выписки · ${preview.rows.size}")
                                if (onlyPending || pending != null && pending > 0) {
                                    TextButton(onClick = { onlyPending = !onlyPending }) {
                                        Text(if (onlyPending) "Показать все" else "Требуют решения · $pending")
                                    }
                                }
                            }
                            if (onlyPending && pending == 0) item { Hint("Все строки проверены.") }
                            items(pendingIndices?.size ?: preview.rows.size, key = { "line-${pendingIndices?.get(it) ?: it}" }) { offset ->
                                val i = pendingIndices?.get(offset) ?: offset
                                val line = preview.rows[i]
                                val choice = state.choices[i] ?: line.defaultChoice
                                StatementCard {
                                    LineDescription(line, masked)
                                    if (!masked && choice != null) Heading(choice.label)
                                    if ((line.options.size > 1 || choice == null && line.options.isNotEmpty()) && line.problem == null && !masked) {
                                        TextButton(
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("choose-$i"),
                                            onClick = { detail = i },
                                        ) {
                                            Text(if (choice == null) "Выбрать действие" else "Изменить действие")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                ImportStep.DONE -> item {
                    val outcome = requireNotNull(state.outcome)
                    val result = outcome.reconciliation
                    StatementCard {
                        Heading(if (outcome.commandOutcome.replayed) "Выписка уже обработана" else "Импорт завершён")
                        Hint("Добавлено операций · ${outcome.createdOperationsCount}")
                        state.summary?.let { Hint("Связано · ${it.linked}   Повторы · ${it.duplicates}") }
                        HorizontalDivider(color = palette.border)
                        Heading(SakutaFormatters.reconciliationStatusLabel(result.status))
                        MoneyLine("По записям", result.calculatedClosingMinor, masked)
                        MoneyLine("По банку", result.externalClosingMinor, masked)
                        MoneyLine("Разница", result.discrepancyMinor, masked, signed = true)
                        if (outcome.commandOutcome.replayed) {
                            Hint("Показан результат прошлой сверки. Данные не изменились.")
                        } else {
                            Hint("Строк без связи · ${result.unmatchedStatementRowIds.size}")
                            Hint("Движений без связи · ${result.unmatchedPostedPostingIds.size}")
                        }
                    }
                }
            }
        }
        if (isPreview) {
            StatementButton("Проверить итог", state.readyToReview && !masked, onReview)
        } else if (state.step == ImportStep.REVIEW) {
            StatementButton("Подтвердить импорт", state.canConfirm && !masked, onConfirm)
        } else if (state.step == ImportStep.DONE) {
            StatementButton("Готово", onClick = onBack)
        }
    }
}

private fun LazyListScope.selectStatement(
    state: ImportUiState,
    ledger: LedgerSnapshot?,
    masked: Boolean,
    onSelect: (String) -> Unit,
    onPick: () -> Unit,
) {
    val banks = ledger?.accounts.orEmpty().filter {
        !it.archived && it.kind == AccountKind.MBANK && it.currency == LedgerConstants.CURRENCY_KGS
    }
    item {
        StatementCard {
            Heading("Счёт для импорта")
            if (banks.isEmpty()) {
                Hint(if (ledger == null) "Загружаем счета…" else "Добавьте активный счёт MBANK в сомах на вкладке «Счета».")
            } else {
                banks.forEach { account ->
                    Option(account.name, state.accountId == account.id) { onSelect(account.id) }
                }
                HorizontalDivider(color = LocalSakutaPalette.current.border)
                Hint("Выберите локальную таблицу до 10 МБ. Формат определим по содержимому. PDF не поддерживается.")
                StatementButton("Выбрать файл", banks.any { it.id == state.accountId }, onPick)
            }
        }
    }
    if (ledger == null || state.accountId == null) return
    val batches = ledger.batches.filter { it.accountId == state.accountId }
    if (batches.isEmpty()) return
    val checks = ledger.reconciliations.filter { it.accountId == state.accountId }.groupBy { it.batchId }
    item { Heading("История выписок · ${batches.size}") }
    items(batches, key = { it.id }) { batch ->
        StatementCard {
            Heading("${formatShortDate(batch.periodStart)} — ${formatShortDate(batch.periodEnd)}")
            Hint("Строк · ${batch.rowCount}")
            MoneyLine("Конец периода", batch.closingMinor, masked)
            checks[batch.id].orEmpty().forEach { check ->
                Hint(SakutaFormatters.reconciliationStatusLabel(check.status))
                MoneyLine("Разница", check.discrepancyMinor, masked, signed = true)
            }
        }
    }
}

private fun LazyListScope.options(
    line: PreviewLine,
    selected: ImportChoice?,
    masked: Boolean,
    onSelect: (ImportChoice) -> Unit,
) {
    item { StatementCard { LineDescription(line, masked) } }
    if (masked) return
    item { Hint("Выберите действие для этой строки.") }
    items(line.options) { choice ->
        StatementCard {
            Option(choice.label, selected?.let { it == choice } ?: (line.defaultChoice == choice)) { onSelect(choice) }
        }
    }
}

@Composable
private fun LineDescription(line: PreviewLine, masked: Boolean) {
    val row = line.row
    val location = if (masked) "Строка ${row.rowNumber1Based}" else "${row.sheetName} · строка ${row.rowNumber1Based}"
    val time = row.time?.let { " $it" }.orEmpty()
    Hint("$location · ${formatShortDate(row.date)}$time")
    MoneyLine(if (row.signedMinor < 0) "Списание" else "Зачисление", row.signedMinor, masked, signed = true)
    if (masked) return
    row.postedOn?.let { Hint("Проведение · ${formatShortDate(it)}") }
    Heading(listOf(row.operationText, row.counterparty).filter { it.isNotBlank() }.joinToString(" · "))
    line.problem?.let { Heading("Ошибка. $it") }
    line.warning?.let { Hint(it) }
}

@Composable
private fun StatementBalance(preview: ImportPreview, masked: Boolean, datesConfirmed: Boolean) {
    val statement = preview.statement
    StatementCard {
        Heading(if (statement.arithmeticValid == false) "Импорт заблокирован" else "Остаток на конец периода")
        Hint("${formatShortDate(preview.periodStart)} — ${formatShortDate(preview.periodEnd)}")
        Column(
            modifier = Modifier.testTag("statementClosing"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MoneyLine("По расчёту", statement.calculatedClosingMinor, masked)
            MoneyLine("По банку", statement.closingBalanceMinor, masked)
        }
        HorizontalDivider(color = LocalSakutaPalette.current.border)
        MoneyLine("Разница", statement.discrepancyMinor, masked, signed = true)
        if (!masked) {
            val creditsMatch = statement.declaredCreditMinor == statement.totalCreditMinor
            val debitsMatch = statement.declaredDebitMinor == statement.totalDebitMinor
            if (creditsMatch && debitsMatch) {
                Hint("Зачисления и списания совпадают с итогами банка.")
            }
            if (statement.discrepancyMinor != null && statement.discrepancyMinor != 0L) {
                Hint("Разница — расчёт минус остаток банка. Проверьте выписку. Журнал не изменён.")
            }
        }
        if (preview.needsDateConfirmation && !datesConfirmed) {
            Hint("В выписке есть только «Дата». Даты проведения не подтверждены.")
        }
    }
}

@Composable
private fun Totals(preview: ImportPreview, summary: ImportSummary?, masked: Boolean) {
    val statement = preview.statement
    StatementCard {
        Hint("${statement.format.title} · ${statement.currency}")
        Heading(preview.account.name)
        if (statement.calculatedClosingMinor == null) {
            Hint("${formatShortDate(preview.periodStart)} — ${formatShortDate(preview.periodEnd)}")
        }
        HorizontalDivider(color = LocalSakutaPalette.current.border)
        MoneyLine("Начало по банку", statement.openingBalanceMinor, masked)
        MoneyLine("Начало по записям", preview.expectedOpeningMinor, masked)
        if (statement.openingBalanceMinor != null && preview.expectedOpeningMinor != null &&
            statement.openingBalanceMinor != preview.expectedOpeningMinor
        ) Hint("Остатки на начало различаются.")
        MoneyLine("Зачисления", statement.totalCreditMinor, masked)
        MoneyLine("Списания", statement.totalDebitMinor, masked)
        if (statement.calculatedClosingMinor == null) {
            MoneyLine("Конец по банку", statement.closingBalanceMinor, masked)
            Hint(
                when (statement.arithmeticValid) {
                    true -> if (statement.openingBalanceMinor != null && statement.closingBalanceMinor != null) {
                        "Обороты совпадают с изменением остатка."
                    } else "Итоги оборотов совпадают. Недостаточно данных для проверки остатков."
                    false -> "Обороты и остатки расходятся."
                    null -> "Для проверки оборотов не хватает данных."
                },
            )
        }
        statement.currentBalanceMinor?.let { current ->
            val asOf = statement.asOfDate?.let { " на ${formatShortDate(it)}" }.orEmpty()
            MoneyLine("Текущий остаток$asOf", current, masked)
            if (!masked && current != statement.closingBalanceMinor) {
                Hint("Эта сумма отличается от конечной. Для сверки взят остаток на конец периода.")
            }
        }
        HorizontalDivider(color = LocalSakutaPalette.current.border)
        if (summary != null) {
            Heading("Новые · ${summary.created}    Связи · ${summary.linked}")
            Hint("Повторы · ${summary.duplicates}    Спорные · ${summary.unresolved}    Ошибки · ${summary.errors}")
            if (summary.problem == null) {
                MoneyLine("Изменение по счёту", summary.deltaMinor, masked, signed = true)
            }
            if (!masked) summary.problem?.let { Heading(it) }
        } else Hint("Пересчёт итогов…")
    }
}

@Composable
private fun Approvals(
    state: ImportUiState,
    preview: ImportPreview,
    masked: Boolean,
    onAcknowledge: (Boolean, Boolean) -> Unit,
) {
    StatementCard {
        Heading("Перед записью")
        if (masked) {
            Hint("Сначала проверьте суммы.")
            return@StatementCard
        }
        val suffix = preview.accountSuffix?.let { " ($it)" }.orEmpty()
        Confirmation("Выписка$suffix относится к счёту «${preview.account.name}». Подтверждаю период сверки с ${formatShortDate(preview.periodStart)} по ${formatShortDate(preview.periodEnd)}", state.accountConfirmed) {
            onAcknowledge(it, state.datesConfirmed)
        }
        if (preview.needsDateConfirmation) {
            Confirmation("Проверены все даты. «Дата» означает дату проведения по счёту", state.datesConfirmed) {
                onAcknowledge(state.accountConfirmed, it)
            }
        }
        Hint("Файл и журнал проверим ещё раз. Во время записи отмена недоступна.")
    }
}

@Composable
private fun StatementCard(content: @Composable ColumnScope.() -> Unit) {
    LiquidGlassSurface(modifier = Modifier.fillMaxWidth(), graphite = true) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = LocalSakutaPalette.current.primaryText)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = LocalSakutaPalette.current.secondaryText)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoneyLine(label: String, minor: Long?, masked: Boolean, signed: Boolean = false) {
    val value = when {
        minor == null -> "Нет данных"
        masked -> SakutaFormatters.MASKED_AMOUNT
        signed -> SakutaFormatters.formatSignedKgs(minor)
        else -> MoneyParser.formatKgs(minor)
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium, color = LocalSakutaPalette.current.secondaryText)
        Text(value, style = MaterialTheme.typography.titleSmall.tabular(), color = LocalSakutaPalette.current.primaryText)
    }
}

@Composable
private fun Option(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Text(label, Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp), color = LocalSakutaPalette.current.primaryText)
    }
}

@Composable
private fun Confirmation(label: String, checked: Boolean, onCheck: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox, onValueChange = onCheck),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null)
        Text(label, Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp), color = LocalSakutaPalette.current.primaryText)
    }
}

@Composable
private fun StatementButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(26.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).heightIn(min = 52.dp),
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}
