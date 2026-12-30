package com.the1shenov.sakuta.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.the1shenov.sakuta.data.HomeSection
import com.the1shenov.sakuta.data.ThemeMode
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.ui.design.GlassIntensity
import com.the1shenov.sakuta.ui.design.LiquidGlassSurface
import com.the1shenov.sakuta.ui.design.LocalSakutaPalette
import com.the1shenov.sakuta.ui.design.SakutaIcons
import com.the1shenov.sakuta.ui.design.SakutaRadii
import com.the1shenov.sakuta.ui.design.SakutaSpacing
import com.the1shenov.sakuta.ui.design.pressScaleClickable
import com.the1shenov.sakuta.ui.design.tabular
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountsScreen(
    state: SakutaUiState,
    onCreateAccount: (name: String, kind: AccountKind, openingRaw: String, openingOn: LocalDate) -> Unit,
    onRenameAccount: (String, String) -> Unit,
    onToggleHidden: (String, Boolean) -> Unit,
    onSetPrimary: (String) -> Unit,
    onArchiveOrDelete: (String) -> Unit,
    onOpenImport: (String?) -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val snap = state.snapshot ?: return
    val summary = runCatching { SakutaViewModel.computeHomeSummary(state) }.getOrNull()
    val balancesById = summary?.accountBalances?.associateBy { it.account.id }.orEmpty()

    var showCreateDialog by remember { mutableStateOf(false) }
    var menuAccount by remember { mutableStateOf<Account?>(null) }
    var renameTarget by remember { mutableStateOf<Account?>(null) }
    var renameValue by remember { mutableStateOf("") }
    var confirmArchiveAccount by remember { mutableStateOf<Account?>(null) }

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
        item(key = "add_account_btn") {
            LiquidGlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .pressScaleClickable { showCreateDialog = true },
                cornerRadius = SakutaRadii.field,
                intensity = GlassIntensity.MINIMAL,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(SakutaIcons.Plus, contentDescription = null, tint = palette.primaryText, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Добавить счёт", style = MaterialTheme.typography.titleSmall, color = palette.primaryText)
                }
            }
        }

        item(key = "mbank_import") {
            LiquidGlassSurface(
                modifier = Modifier.fillMaxWidth().pressScaleClickable { onOpenImport(null) },
                graphite = true,
                cornerRadius = SakutaRadii.field,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(SakutaIcons.Download, contentDescription = null, tint = palette.primaryText)
                    Text("Выписки MBANK", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = palette.primaryText)
                    Icon(SakutaIcons.ChevronRight, contentDescription = null, tint = palette.secondaryText)
                }
            }
        }

        items(snap.accounts, key = { it.id }) { acc ->
            val balUi = balancesById[acc.id]
            val batchesCount = snap.batches.count { it.accountId == acc.id }
            val recs = snap.reconciliations.filter { it.accountId == acc.id }
            val isPrimary = snap.settings.primaryAccountId == acc.id || acc.isPrimary
            val accIcon = when (acc.kind) {
                AccountKind.MBANK -> SakutaIcons.Bank
                AccountKind.CASH -> SakutaIcons.Cash
                AccountKind.CARD -> SakutaIcons.Card
                AccountKind.TRANSIT, AccountKind.OTHER -> SakutaIcons.Wallet
            }

            LiquidGlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .pressScaleClickable { if (!acc.archived) menuAccount = acc },
                cornerRadius = SakutaRadii.card,
                intensity = GlassIntensity.SUBTLE,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.secondarySurface),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(accIcon, contentDescription = null, tint = palette.primaryText, modifier = Modifier.size(20.dp))
                    }

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = acc.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.primaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val meta = buildList {
                            add(SakutaFormatters.accountKindLabel(acc.kind))
                            if (isPrimary) add("Основной")
                            if (acc.hiddenOnHome) add("Скрыт")
                            if (acc.archived) add("Архив")
                        }.joinToString(" · ")
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.secondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (batchesCount > 0 || recs.isNotEmpty()) {
                            Text(
                                text = "Выписок: $batchesCount · Сверок: ${recs.size}",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.tertiaryText,
                            )
                        }
                    }

                    val balText = when {
                        acc.archived -> "Архив"
                        state.hideBalances -> SakutaFormatters.MASKED_AMOUNT
                        balUi?.balanceMinorOrNull == null -> "Неполн."
                        else -> MoneyParser.formatKgs(balUi.balanceMinorOrNull)
                    }
                    Text(
                        text = balText,
                        style = MaterialTheme.typography.titleSmall.tabular(),
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primaryText,
                    )

                    if (!acc.archived) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .pressScaleClickable { menuAccount = acc },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = SakutaIcons.MoreHorizontal,
                                contentDescription = "Действия со счётом ${acc.name}",
                                tint = palette.secondaryText,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    // iOS-style Liquid Glass Bottom Sheet for account actions (•••)
    menuAccount?.let { acc ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val isPrimary = snap.settings.primaryAccountId == acc.id || acc.isPrimary
        val batchesCount = snap.batches.count { it.accountId == acc.id }
        val latestRec = snap.reconciliations.firstOrNull { it.accountId == acc.id }

        ModalBottomSheet(
            onDismissRequest = { menuAccount = null },
            sheetState = sheetState,
            containerColor = palette.surface,
            contentColor = palette.primaryText,
            shape = RoundedCornerShape(topStart = SakutaRadii.sheet, topEnd = SakutaRadii.sheet),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = SakutaSpacing.lg, vertical = SakutaSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(acc.name, style = MaterialTheme.typography.titleMedium, color = palette.primaryText)
                val details = if (latestRec != null) {
                    "Выписок: $batchesCount · Последняя сверка: ${SakutaFormatters.reconciliationStatusLabel(latestRec.status)} до ${SakutaFormatters.formatShortDate(latestRec.periodEnd)}"
                } else {
                    "${SakutaFormatters.accountKindLabel(acc.kind)} · Выписок: $batchesCount"
                }
                Text(details, style = MaterialTheme.typography.bodyMedium, color = palette.tertiaryText)
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = palette.divider)

                if (acc.kind == AccountKind.MBANK) {
                    SheetActionRow("Выписки и сверки") {
                        menuAccount = null
                        onOpenImport(acc.id)
                    }
                    HorizontalDivider(color = palette.divider)
                }
                SheetActionRow("Переименовать") {
                    renameTarget = acc
                    renameValue = acc.name
                    menuAccount = null
                }
                HorizontalDivider(color = palette.divider)
                SheetActionRow(if (acc.hiddenOnHome) "Показать на Главной" else "Скрыть на Главной") {
                    onToggleHidden(acc.id, !acc.hiddenOnHome)
                    menuAccount = null
                }
                if (!isPrimary) {
                    HorizontalDivider(color = palette.divider)
                    SheetActionRow("Сделать основным") {
                        onSetPrimary(acc.id)
                        menuAccount = null
                    }
                }
                HorizontalDivider(color = palette.divider)
                SheetActionRow("Архивировать / удалить") {
                    confirmArchiveAccount = acc
                    menuAccount = null
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    confirmArchiveAccount?.let { acc ->
        AlertDialog(
            onDismissRequest = { confirmArchiveAccount = null },
            title = { Text("Архивировать или удалить счёт?") },
            text = {
                Text("Если по счёту «${acc.name}» уже есть операции или выписки, он будет бережно перенесён в архив без потери истории. Неиспользуемый счёт будет удалён.")
            },
            confirmButton = {
                Button(onClick = {
                    onArchiveOrDelete(acc.id)
                    confirmArchiveAccount = null
                }) { Text("Подтвердить") }
            },
            dismissButton = {
                TextButton(onClick = { confirmArchiveAccount = null }) { Text("Отмена") }
            },
        )
    }

    if (showCreateDialog) {
        CreateAccountDialog(
            today = state.homeDate,
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, kind, openingRaw ->
                onCreateAccount(name, kind, openingRaw, state.homeDate)
                showCreateDialog = false
            },
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Переименовать счёт") },
            text = {
                OutlinedTextField(
                    value = renameValue,
                    onValueChange = { renameValue = it },
                    label = { Text("Новое название") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    onRenameAccount(target.id, renameValue)
                    renameTarget = null
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Отмена") }
            },
        )
    }
}

@Composable
private fun SheetActionRow(label: String, onClick: () -> Unit) {
    val palette = LocalSakutaPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(12.dp))
            .pressScaleClickable { onClick() }
            .padding(horizontal = 4.dp, vertical = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = palette.primaryText)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreateAccountDialog(
    today: LocalDate,
    onDismiss: () -> Unit,
    onConfirm: (name: String, kind: AccountKind, openingRaw: String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(AccountKind.CASH) }
    var openingRaw by rememberSaveable { mutableStateOf("0") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новый счёт") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccountKind.entries.forEach { k ->
                        FilterChip(
                            selected = kind == k,
                            onClick = { kind = k },
                            label = { Text(SakutaFormatters.accountKindLabel(k)) },
                        )
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = openingRaw,
                    onValueChange = { openingRaw = it },
                    label = { Text("Начальный остаток на ${SakutaFormatters.formatShortDate(today)}") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(name, kind, openingRaw) }) { Text("Создать") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}

@Composable
fun SettingsScreen(
    state: SakutaUiState,
    versionDisplay: String,
    onClose: () -> Unit,
    onOpenBackup: () -> Unit = {},
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetRecentLimit: (Int) -> Unit,
    onMoveSection: (HomeSection, Int) -> Unit,
    onReorderSections: (Int, Int) -> Unit,
    onResetHomeView: () -> Unit,
    onCreateCategory: (String, CategoryKind) -> Unit,
    onRenameCategory: (String, String) -> Unit,
    onArchiveOrDeleteCategory: (String) -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val settings = state.settings
    val categories = state.snapshot?.categories.orEmpty()

    var newCatName by rememberSaveable { mutableStateOf("") }
    var newCatKind by rememberSaveable { mutableStateOf(CategoryKind.EXPENSE) }
    var renameCatId by remember { mutableStateOf<String?>(null) }
    var renameCatValue by remember { mutableStateOf("") }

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
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .pressScaleClickable { onClose() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = SakutaIcons.BackArrow,
                        contentDescription = "Назад",
                        tint = palette.primaryText,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Text("Настройки", style = MaterialTheme.typography.titleLarge, color = palette.primaryText)
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(horizontal = SakutaSpacing.lg, vertical = SakutaSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(SakutaSpacing.lg),
        ) {
            // Section 1: Theme segmented picker
            item(key = "sec_theme") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionTitle("Оформление")
                    LiquidGlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = SakutaRadii.card,
                        intensity = GlassIntensity.SUBTLE,
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("Тема", style = MaterialTheme.typography.bodyLarge, color = palette.primaryText)
                            MonochromeSegmentedRow(
                                items = ThemeMode.entries,
                                selected = settings.themeMode,
                                labelOf = SakutaFormatters::themeModeLabel,
                                onSelect = onSetThemeMode,
                            )
                        }
                    }
                }
            }

            // Section 2: Encrypted Backup & Restore (S4.1)
            item(key = "sec_backup") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionTitle("Резервная копия")
                    LiquidGlassSurface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pressScaleClickable { onOpenBackup() },
                        cornerRadius = SakutaRadii.card,
                        intensity = GlassIntensity.SUBTLE,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 60.dp)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(palette.secondarySurface),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = SakutaIcons.Shield,
                                    contentDescription = null,
                                    tint = palette.primaryText,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "Зашифрованная копия",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = palette.primaryText,
                                )
                                Text(
                                    text = "Экспорт и восстановление полной базы (.sktb)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.secondaryText,
                                )
                            }
                            Icon(
                                imageVector = SakutaIcons.ChevronRight,
                                contentDescription = "Открыть резервное копирование",
                                tint = palette.tertiaryText,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }

            // Section 3: Home view (recent limit, drag-and-drop + accessible arrows, reset)
            item(key = "sec_home_view") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionTitle("Вид «Главной»")
                    LiquidGlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = SakutaRadii.card,
                        intensity = GlassIntensity.SUBTLE,
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text("Недавних операций", style = MaterialTheme.typography.bodyLarge, color = palette.primaryText)
                            MonochromeSegmentedRow(
                                items = listOf(3, 5, 10, 20),
                                selected = settings.recentLimit,
                                labelOf = { it.toString() },
                                onSelect = onSetRecentLimit,
                            )

                            HorizontalDivider(color = palette.divider)
                            Text("Порядок блоков (перетяни или стрелками)", style = MaterialTheme.typography.bodyMedium, color = palette.secondaryText)

                            settings.homeSectionOrder.forEachIndexed { idx, sec ->
                                var dragAccum by remember(sec, idx) { mutableFloatStateOf(0f) }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .pointerInput(sec, idx, settings.homeSectionOrder.size) {
                                            detectVerticalDragGestures(
                                                onDragEnd = { dragAccum = 0f },
                                                onDragCancel = { dragAccum = 0f },
                                            ) { _, dragAmount ->
                                                dragAccum += dragAmount
                                                if (dragAccum > 48f && idx < settings.homeSectionOrder.lastIndex) {
                                                    dragAccum = 0f
                                                    onReorderSections(idx, idx + 1)
                                                } else if (dragAccum < -48f && idx > 0) {
                                                    dragAccum = 0f
                                                    onReorderSections(idx, idx - 1)
                                                }
                                            }
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = SakutaIcons.DragHandle,
                                        contentDescription = "Перетащить ${SakutaFormatters.homeSectionLabel(sec)}",
                                        tint = palette.tertiaryText,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = SakutaFormatters.homeSectionLabel(sec),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = palette.primaryText,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = { onMoveSection(sec, -1) },
                                        enabled = idx > 0,
                                        modifier = Modifier.heightIn(min = 44.dp),
                                    ) { Text("↑") }
                                    TextButton(
                                        onClick = { onMoveSection(sec, +1) },
                                        enabled = idx < settings.homeSectionOrder.lastIndex,
                                        modifier = Modifier.heightIn(min = 44.dp),
                                    ) { Text("↓") }
                                }
                                if (idx < settings.homeSectionOrder.lastIndex) {
                                    HorizontalDivider(color = palette.divider)
                                }
                            }

                            OutlinedButton(
                                onClick = onResetHomeView,
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text("Сбросить вид (журнал не меняется)")
                            }
                        }
                    }
                }
            }

            // Section 3: Categories grouped iOS list
            item(key = "sec_categories") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionTitle("Категории")
                    LiquidGlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = SakutaRadii.card,
                        intensity = GlassIntensity.SUBTLE,
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            MonochromeSegmentedRow(
                                items = listOf(CategoryKind.EXPENSE, CategoryKind.INCOME),
                                selected = newCatKind,
                                labelOf = { if (it == CategoryKind.EXPENSE) "Расход" else "Доход" },
                                onSelect = { newCatKind = it },
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = newCatName,
                                    onValueChange = { newCatName = it },
                                    placeholder = { Text("Новая категория") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(1f),
                                )
                                Button(
                                    onClick = {
                                        if (newCatName.isNotBlank()) {
                                            onCreateCategory(newCatName, newCatKind)
                                            newCatName = ""
                                        }
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.heightIn(min = 52.dp),
                                ) {
                                    Icon(SakutaIcons.Plus, contentDescription = "Добавить категорию", modifier = Modifier.size(18.dp))
                                }
                            }

                            if (categories.isNotEmpty()) {
                                HorizontalDivider(color = palette.divider)
                                categories.forEachIndexed { idx, cat ->
                                    if (idx > 0) HorizontalDivider(color = palette.divider)
                                    Row(
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = cat.name + if (cat.archived) " (Архив)" else "",
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = palette.primaryText,
                                            )
                                            Text(
                                                text = if (cat.kind == CategoryKind.EXPENSE) "Расход" else "Доход",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = palette.tertiaryText,
                                            )
                                        }
                                        if (!cat.archived) {
                                            Row {
                                                TextButton(
                                                    onClick = {
                                                        renameCatId = cat.id
                                                        renameCatValue = cat.name
                                                    },
                                                    modifier = Modifier.heightIn(min = 44.dp),
                                                ) { Text("Изм.") }
                                                TextButton(
                                                    onClick = { onArchiveOrDeleteCategory(cat.id) },
                                                    modifier = Modifier.heightIn(min = 44.dp),
                                                ) { Text("Архив") }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Section 4: App Version info (S3.1 §14)
            item(key = "sec_about") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionTitle("О приложении")
                    LiquidGlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = SakutaRadii.card,
                        intensity = GlassIntensity.SUBTLE,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Версия Sakuta", style = MaterialTheme.typography.bodyLarge, color = palette.secondaryText)
                            Text(versionDisplay, style = MaterialTheme.typography.titleSmall.tabular(), color = palette.primaryText)
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }

    renameCatId?.let { id ->
        AlertDialog(
            onDismissRequest = { renameCatId = null },
            title = { Text("Переименовать категорию") },
            text = {
                OutlinedTextField(
                    value = renameCatValue,
                    onValueChange = { renameCatValue = it },
                    label = { Text("Название") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    onRenameCategory(id, renameCatValue)
                    renameCatId = null
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { renameCatId = null }) { Text("Отмена") }
            },
        )
    }
}

@Composable
private fun SettingsSectionTitle(title: String) {
    val palette = LocalSakutaPalette.current
    Text(
        text = title.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = palette.tertiaryText,
        modifier = Modifier.padding(start = 6.dp),
    )
}

@Composable
private fun <T> MonochromeSegmentedRow(
    items: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
) {
    val palette = LocalSakutaPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.secondarySurface)
            .padding(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            items.forEach { item ->
                val isSelected = item == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (isSelected) palette.primaryAccent else Color.Transparent)
                        .pressScaleClickable { onSelect(item) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = labelOf(item),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isSelected) palette.onPrimaryAccent else palette.secondaryText,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
