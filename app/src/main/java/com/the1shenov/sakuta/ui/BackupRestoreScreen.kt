package com.the1shenov.sakuta.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.the1shenov.sakuta.backup.BackupProgress
import com.the1shenov.sakuta.backup.BackupProgressPhase
import com.the1shenov.sakuta.backup.RestorePreview
import com.the1shenov.sakuta.backup.SafetyBackupInfo
import com.the1shenov.sakuta.domain.LedgerConstants
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.ui.design.GlassIntensity
import com.the1shenov.sakuta.ui.design.LiquidGlassSurface
import com.the1shenov.sakuta.ui.design.LocalSakutaPalette
import com.the1shenov.sakuta.ui.design.SakutaIcons
import com.the1shenov.sakuta.ui.design.SakutaRadii
import com.the1shenov.sakuta.ui.design.SakutaSpacing
import com.the1shenov.sakuta.ui.design.pressScaleClickable
import com.the1shenov.sakuta.ui.design.tabular
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val backupDateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", Locale("ru", "RU"))

@Composable
fun BackupRestoreScreen(
    state: BackupUiState,
    hideBalances: Boolean,
    onClose: () -> Unit,
    onSelectMode: (BackupMode) -> Unit,
    onExportPasswordChange: (String) -> Unit,
    onExportPasswordConfirmChange: (String) -> Unit,
    onToggleExportPasswordVisible: () -> Unit,
    onToggleExportConfirmVisible: () -> Unit,
    onRequestCreateBackup: () -> Unit,
    onRequestPickRestoreFile: () -> Unit,
    onRestorePasswordChange: (String) -> Unit,
    onToggleRestorePasswordVisible: () -> Unit,
    onStartRestorePreview: () -> Unit,
    onConfirmRestore: () -> Unit,
    onClearPreview: () -> Unit,
    onCancelOperation: () -> Unit,
    onSelectSafetyBackupForRestore: () -> Unit = {},
    onRequestExportSafetyBackup: () -> Unit = {},
    onDeleteSafetyBackup: () -> Unit = {},
) {
    val palette = LocalSakutaPalette.current
    var showConfirmReplaceDialog by remember { mutableStateOf(false) }
    var showConfirmDeleteSafetyDialog by remember { mutableStateOf(false) }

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
                        .size(48.dp)
                        .clip(CircleShape)
                        .pressScaleClickable(enabled = state.canCancelActiveOperation) { onClose() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = SakutaIcons.BackArrow,
                        contentDescription = "Назад",
                        tint = if (state.canCancelActiveOperation) palette.primaryText else palette.tertiaryText,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Text(
                    text = "Резервная копия",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.primaryText,
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(
                horizontal = SakutaSpacing.lg,
                vertical = SakutaSpacing.sm,
            ),
            verticalArrangement = Arrangement.spacedBy(SakutaSpacing.lg),
        ) {
            // Segmented mode switch: Экспорт / Восстановление
            item(key = "backup_mode_switch") {
                BackupModeSegmentedSwitch(
                    selected = state.mode,
                    enabled = !state.isBusy,
                    onSelect = onSelectMode,
                )
            }

            // Progress banner when an async IO/crypto operation is running
            if (state.isBusy) {
                item(key = "backup_progress") {
                    BackupProgressCard(
                        operation = state.activeOperation,
                        progress = state.progress,
                        canCancel = state.canCancelActiveOperation,
                        onCancel = onCancelOperation,
                    )
                }
            }

            // Status / error banners (strictly monochrome)
            state.errorMessage?.let { err ->
                item(key = "backup_error") {
                    MonochromeNoticeCard(
                        title = "Внимание",
                        body = err,
                        emphasized = true,
                    )
                }
            }

            state.statusMessage?.let { msg ->
                item(key = "backup_status") {
                    MonochromeNoticeCard(
                        title = "Готово",
                        body = msg,
                        emphasized = false,
                    )
                }
            }

            if (state.mode == BackupMode.EXPORT) {
                item(key = "export_card") {
                    ExportSection(
                        state = state,
                        onPasswordChange = onExportPasswordChange,
                        onPasswordConfirmChange = onExportPasswordConfirmChange,
                        onTogglePasswordVisible = onToggleExportPasswordVisible,
                        onToggleConfirmVisible = onToggleExportConfirmVisible,
                        onCreateBackup = onRequestCreateBackup,
                    )
                }
            } else {
                item(key = "restore_card") {
                    RestoreSection(
                        state = state,
                        hideBalances = hideBalances,
                        onPickFile = onRequestPickRestoreFile,
                        onPasswordChange = onRestorePasswordChange,
                        onTogglePasswordVisible = onToggleRestorePasswordVisible,
                        onStartPreview = onStartRestorePreview,
                        onSwitchToExport = { onSelectMode(BackupMode.EXPORT) },
                        onRequestConfirmRestore = { showConfirmReplaceDialog = true },
                        onClearPreview = onClearPreview,
                    )
                }
            }

            // Persistent safety backup rollback card (available after any restore)
            state.latestSafetyBackup?.let { safety ->
                item(key = "safety_backup_card") {
                    SafetyBackupCard(
                        safety = safety,
                        hideBalances = hideBalances,
                        isBusy = state.isBusy,
                        onRollback = onSelectSafetyBackupForRestore,
                        onExport = onRequestExportSafetyBackup,
                        onRequestDelete = { showConfirmDeleteSafetyDialog = true },
                    )
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (showConfirmReplaceDialog && state.restorePreview != null) {
        AlertDialog(
            onDismissRequest = { showConfirmReplaceDialog = false },
            containerColor = palette.surface,
            titleContentColor = palette.primaryText,
            textContentColor = palette.secondaryText,
            title = { Text("Заменить текущие данные?") },
            text = {
                Text(
                    "Текущие счета, операции, выписки, сверки и настройки будут полностью заменены данными из резервной копии. " +
                        "Текущие черновики будут удалены. Перед заменой Sakuta сохранит страховочную копию прежних данных с тем же паролем для возможного отката.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmReplaceDialog = false
                        onConfirmRestore()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryAccent,
                        contentColor = palette.onPrimaryAccent,
                    ),
                ) {
                    Text("Восстановить и заменить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmReplaceDialog = false }) {
                    Text("Отмена", color = palette.primaryText)
                }
            },
        )
    }

    if (showConfirmDeleteSafetyDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmDeleteSafetyDialog = false },
            containerColor = palette.surface,
            titleContentColor = palette.primaryText,
            textContentColor = palette.secondaryText,
            title = { Text("Удалить страховочную копию?") },
            text = {
                Text("После удаления откат к прежнему состоянию из внутренней страховочной копии станет недоступен. Текущая база данных не изменится.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmDeleteSafetyDialog = false
                        onDeleteSafetyBackup()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryAccent,
                        contentColor = palette.onPrimaryAccent,
                    ),
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDeleteSafetyDialog = false }) {
                    Text("Отмена", color = palette.primaryText)
                }
            },
        )
    }
}

@Composable
private fun ExportSection(
    state: BackupUiState,
    onPasswordChange: (String) -> Unit,
    onPasswordConfirmChange: (String) -> Unit,
    onTogglePasswordVisible: () -> Unit,
    onToggleConfirmVisible: () -> Unit,
    onCreateBackup: () -> Unit,
) {
    val palette = LocalSakutaPalette.current

    Column(verticalArrangement = Arrangement.spacedBy(SakutaSpacing.md)) {
        LiquidGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = SakutaRadii.card,
            intensity = GlassIntensity.SUBTLE,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.secondarySurface),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = SakutaIcons.Upload,
                            contentDescription = null,
                            tint = palette.primaryText,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Экспорт зашифрованной копии",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.primaryText,
                        )
                        Text(
                            text = "Полный снимок счетов, операций, выписок, сверок и настроек в файл .sktb",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.secondaryText,
                        )
                    }
                }

                HorizontalDivider(color = palette.divider)

                PasswordInputField(
                    value = state.exportPassword,
                    onValueChange = onPasswordChange,
                    label = "Пароль (минимум ${BackupViewModel.MIN_PASSWORD_LENGTH} символов)",
                    visible = state.exportPasswordVisible,
                    onToggleVisible = onTogglePasswordVisible,
                    enabled = !state.isBusy,
                )

                PasswordInputField(
                    value = state.exportPasswordConfirm,
                    onValueChange = onPasswordConfirmChange,
                    label = "Подтвердите пароль",
                    visible = state.exportConfirmVisible,
                    onToggleVisible = onToggleConfirmVisible,
                    enabled = !state.isBusy,
                )

                state.exportValidationError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = palette.primaryText,
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.secondarySurface)
                        .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Без пароля восстановить копию невозможно.",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.primaryText,
                        )
                        Text(
                            text = "Пароль нигде не сохраняется. Поддерживаются длинные парольные фразы и вставка из менеджера паролей. " +
                                "Рекомендуем сохранить файл в локальную папку на устройстве (например, «Загрузки» или «Документы»).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.secondaryText,
                        )
                    }
                }

                Button(
                    onClick = onCreateBackup,
                    enabled = !state.isBusy,
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryAccent,
                        contentColor = palette.onPrimaryAccent,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                ) {
                    Icon(
                        imageVector = SakutaIcons.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text("Создать копию", style = MaterialTheme.typography.titleSmall)
                }
            }
        }

        state.lastExportResult?.let { result ->
            LiquidGlassSurface(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = SakutaRadii.card,
                intensity = GlassIntensity.MINIMAL,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Последняя созданная копия",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.primaryText,
                    )
                    Text(
                        text = "Время: ${formatEpochBishkek(result.exportedAtEpochMs)}",
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = palette.secondaryText,
                    )
                    Text(
                        text = "Счетов: ${result.counts.accounts} · Операций: ${result.totals.activeOperationsCount} · Выписок: ${result.counts.importBatches}",
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = palette.secondaryText,
                        modifier = Modifier.semantics {
                            contentDescription = "Счетов ${result.counts.accounts}, активных операций ${result.totals.activeOperationsCount}, выписок ${result.counts.importBatches}"
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun RestoreSection(
    state: BackupUiState,
    hideBalances: Boolean,
    onPickFile: () -> Unit,
    onPasswordChange: (String) -> Unit,
    onTogglePasswordVisible: () -> Unit,
    onStartPreview: () -> Unit,
    onSwitchToExport: () -> Unit,
    onRequestConfirmRestore: () -> Unit,
    onClearPreview: () -> Unit,
) {
    val palette = LocalSakutaPalette.current

    Column(verticalArrangement = Arrangement.spacedBy(SakutaSpacing.md)) {
        // Step 1: Select file & enter password
        LiquidGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = SakutaRadii.card,
            intensity = GlassIntensity.SUBTLE,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.secondarySurface),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = SakutaIcons.Download,
                            contentDescription = null,
                            tint = palette.primaryText,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Восстановление из копии",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.primaryText,
                        )
                        Text(
                            text = "Сначала проверяется файл и показывается предпросмотр; замена происходит только после подтверждения",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.secondaryText,
                        )
                    }
                }

                HorizontalDivider(color = palette.divider)

                OutlinedButton(
                    onClick = onPickFile,
                    enabled = !state.isBusy,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp),
                ) {
                    Icon(
                        imageVector = SakutaIcons.FileArchive,
                        contentDescription = null,
                        tint = palette.primaryText,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = state.selectedRestoreFileName ?: "Выбрать файл копии",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = palette.primaryText,
                    )
                }

                if (state.hasSelectedRestoreSource && state.restorePreview == null) {
                    PasswordInputField(
                        value = state.restorePassword,
                        onValueChange = onPasswordChange,
                        label = "Пароль резервной копии",
                        visible = state.restorePasswordVisible,
                        onToggleVisible = onTogglePasswordVisible,
                        enabled = !state.isBusy,
                    )

                    state.restoreValidationError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = palette.primaryText,
                        )
                    }

                    Button(
                        onClick = onStartPreview,
                        enabled = !state.isBusy,
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primaryAccent,
                            contentColor = palette.onPrimaryAccent,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                    ) {
                        Text(
                            text = if (state.restorePreviewStale) {
                                "Повторить предпросмотр"
                            } else {
                                "Проверить и показать предпросмотр"
                            },
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                }
            }
        }

        // Step 2: Restore preview & explicit confirmation
        state.restorePreview?.let { preview ->
            RestorePreviewCard(
                preview = preview,
                hideBalances = hideBalances,
                isBusy = state.isBusy,
                onSwitchToExport = onSwitchToExport,
                onConfirmRestore = onRequestConfirmRestore,
                onCancelPreview = onClearPreview,
            )
        }

        state.lastRestoreResult?.let { result ->
            LiquidGlassSurface(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = SakutaRadii.card,
                intensity = GlassIntensity.MINIMAL,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Восстановление завершено",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.primaryText,
                    )
                    Text(
                        text = "Счетов: ${result.counts.accounts} · Операций: ${result.totals.activeOperationsCount} · Выписок: ${result.counts.importBatches}",
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = palette.secondaryText,
                        modifier = Modifier.semantics {
                            contentDescription = "Счетов ${result.counts.accounts}, активных операций ${result.totals.activeOperationsCount}, выписок ${result.counts.importBatches}"
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SafetyBackupCard(
    safety: SafetyBackupInfo,
    hideBalances: Boolean,
    isBusy: Boolean,
    onRollback: () -> Unit,
    onExport: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val balanceText = if (hideBalances) {
        SakutaFormatters.MASKED_AMOUNT
    } else {
        MoneyParser.formatKgs(safety.totals.activeAccountsBalanceMinor)
    }
    val balanceDesc = if (hideBalances) "сумма скрыта" else balanceText

    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = SakutaRadii.card,
        intensity = GlassIntensity.SUBTLE,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.secondarySurface),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = SakutaIcons.Shield,
                        contentDescription = null,
                        tint = palette.primaryText,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Последняя страховочная копия",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.primaryText,
                    )
                    Text(
                        text = if (safety.metadataVerified) {
                            "Создана перед заменой: ${formatEpochBishkek(safety.createdAtEpochMs)}"
                        } else {
                            "Дата создания неизвестна"
                        },
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = palette.secondaryText,
                    )
                }
            }

            if (safety.metadataVerified) {
                Text(
                    text = "Счетов: ${safety.counts.accounts} · Операций: ${safety.totals.activeOperationsCount} · Остаток: $balanceText",
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    color = palette.secondaryText,
                    modifier = Modifier.semantics {
                        contentDescription = "Счетов ${safety.counts.accounts}, активных операций ${safety.totals.activeOperationsCount}, остаток $balanceDesc"
                    },
                )
            } else {
                Text(
                    text = "Счетов: Нет данных · Операций: Нет данных · Остаток: Нет данных",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.secondaryText,
                    modifier = Modifier.semantics {
                        contentDescription = "Метаданные страховочной копии недоступны: нет данных о счетах, операциях и остатке"
                    },
                )
                Text(
                    text = "Не удалось подтвердить целостность файла. Проверьте его с паролем в предпросмотре.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.tertiaryText,
                )
            }
            Text(
                text = if (!safety.metadataVerified) {
                    "Для проверки нужен пароль, который использовался при восстановлении."
                } else if (safety.isPendingPromotion) {
                    "Копия сохранена во временном слоте и доступна для отката или экспорта .sktb. Защищена тем же паролем, что использовался при восстановлении."
                } else {
                    "Защищена тем же паролем, что использовался при восстановлении. Можно откатиться или сохранить копию на устройство."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = palette.tertiaryText,
            )

            OutlinedButton(
                onClick = onRollback,
                enabled = !isBusy,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Откатиться к страховочной копии", color = palette.primaryText)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onExport,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Сохранить .sktb", color = palette.primaryText, maxLines = 1)
                }
                TextButton(
                    onClick = onRequestDelete,
                    enabled = !isBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Удалить", color = palette.secondaryText)
                }
            }
        }
    }
}

@Composable
private fun RestorePreviewCard(
    preview: RestorePreview,
    hideBalances: Boolean,
    isBusy: Boolean,
    onSwitchToExport: () -> Unit,
    onConfirmRestore: () -> Unit,
    onCancelPreview: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val current = preview.diff.current
    val backup = preview.diff.backup

    val currentBalanceText = if (hideBalances) {
        SakutaFormatters.MASKED_AMOUNT
    } else {
        MoneyParser.formatKgs(current.activeAccountsBalanceMinor)
    }
    val backupBalanceText = if (hideBalances) {
        SakutaFormatters.MASKED_AMOUNT
    } else {
        MoneyParser.formatKgs(backup.activeAccountsBalanceMinor)
    }
    val currentBalanceDesc = if (hideBalances) "сумма скрыта" else currentBalanceText
    val backupBalanceDesc = if (hideBalances) "сумма скрыта" else backupBalanceText

    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = SakutaRadii.card,
        intensity = GlassIntensity.MODERATE,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Предпросмотр восстановления",
                style = MaterialTheme.typography.titleMedium,
                color = palette.primaryText,
            )
            Text(
                text = "Дата копии: ${formatEpochBishkek(preview.exportedAtEpochMs)}",
                style = MaterialTheme.typography.bodyMedium.tabular(),
                color = palette.secondaryText,
            )

            HorizontalDivider(color = palette.divider)

            // Comparison header
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Показатель",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.tertiaryText,
                    modifier = Modifier.weight(1.1f),
                )
                Text(
                    text = "Сейчас",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.tertiaryText,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "В копии",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.primaryText,
                    modifier = Modifier.weight(1f),
                )
            }

            PreviewComparisonRow(
                label = "Счета",
                currentValue = "${current.activeAccountsCount} / ${current.accountsCount}",
                backupValue = "${backup.activeAccountsCount} / ${backup.accountsCount}",
            )
            PreviewComparisonRow(
                label = "Операции",
                currentValue = "${current.activeOperationsCount}",
                backupValue = "${backup.activeOperationsCount}",
            )
            PreviewComparisonRow(
                label = "Выписки",
                currentValue = "${current.importBatchesCount}",
                backupValue = "${backup.importBatchesCount}",
            )

            HorizontalDivider(color = palette.divider)

            PreviewBalanceComparisonBlock(
                currentValue = currentBalanceText,
                backupValue = backupBalanceText,
                contentDesc = "Итоговый остаток: сейчас $currentBalanceDesc, в копии $backupBalanceDesc",
            )

            HorizontalDivider(color = palette.divider)

            // Explicit drafts warning & recommendation to back up current data first
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.secondarySurface)
                    .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                    .padding(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Черновики в копию не входят; после успешного восстановления текущие черновики будут удалены.",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primaryText,
                    )
                    Text(
                        text = "Если текущие данные важны, сначала создайте их резервную копию.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.secondaryText,
                    )
                }
            }

            OutlinedButton(
                onClick = onSwitchToExport,
                enabled = !isBusy,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Сначала создать копию текущих данных", color = palette.primaryText)
            }

            Button(
                onClick = onConfirmRestore,
                enabled = !isBusy,
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.primaryAccent,
                    contentColor = palette.onPrimaryAccent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                Text("Восстановить и заменить данные", style = MaterialTheme.typography.titleSmall)
            }

            TextButton(
                onClick = onCancelPreview,
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Отменить предпросмотр", color = palette.secondaryText)
            }
        }
    }
}

@Composable
private fun PreviewBalanceComparisonBlock(
    currentValue: String,
    backupValue: String,
    contentDesc: String,
) {
    val palette = LocalSakutaPalette.current
    val fontScale = LocalDensity.current.fontScale

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = contentDesc },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Итоговый остаток",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.secondaryText,
        )
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackVertically = maxWidth < 300.dp ||
                fontScale >= 1.2f ||
                currentValue.length > 15 ||
                backupValue.length > 15

            if (stackVertically) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BalanceComparisonValueCell(
                        caption = "Сейчас",
                        value = currentValue,
                        emphasized = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    BalanceComparisonValueCell(
                        caption = "В копии",
                        value = backupValue,
                        emphasized = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BalanceComparisonValueCell(
                        caption = "Сейчас",
                        value = currentValue,
                        emphasized = false,
                        modifier = Modifier.weight(1f),
                    )
                    BalanceComparisonValueCell(
                        caption = "В копии",
                        value = backupValue,
                        emphasized = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun BalanceComparisonValueCell(
    caption: String,
    value: String,
    emphasized: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalSakutaPalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(palette.secondarySurface)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = caption,
            style = MaterialTheme.typography.labelMedium,
            color = if (emphasized) palette.primaryText else palette.tertiaryText,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.tabular(),
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium,
            color = if (emphasized) palette.primaryText else palette.secondaryText,
            softWrap = true,
        )
    }
}

@Composable
private fun PreviewComparisonRow(
    label: String,
    currentValue: String,
    backupValue: String,
    contentDesc: String? = null,
) {
    val palette = LocalSakutaPalette.current
    val rowModifier = if (contentDesc != null) {
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = contentDesc }
    } else {
        Modifier.fillMaxWidth()
    }
    Row(
        modifier = rowModifier.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.secondaryText,
            modifier = Modifier.weight(1.1f),
        )
        Text(
            text = currentValue,
            style = MaterialTheme.typography.bodyMedium.tabular(),
            color = palette.secondaryText,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = backupValue,
            style = MaterialTheme.typography.bodyMedium.tabular(),
            fontWeight = FontWeight.SemiBold,
            color = palette.primaryText,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun PasswordInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    visible: Boolean,
    onToggleVisible: () -> Unit,
    enabled: Boolean,
) {
    val palette = LocalSakutaPalette.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(SakutaRadii.field),
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
        ),
        trailingIcon = {
            IconButton(
                onClick = onToggleVisible,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (visible) SakutaIcons.EyeOpen else SakutaIcons.EyeClosed,
                    contentDescription = if (visible) "Скрыть пароль" else "Показать пароль",
                    tint = palette.secondaryText,
                    modifier = Modifier.size(20.dp),
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun BackupProgressCard(
    operation: BackupOperationKind?,
    progress: BackupProgress?,
    canCancel: Boolean,
    onCancel: () -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val title = when (operation) {
        BackupOperationKind.EXPORT -> "Создание резервной копии"
        BackupOperationKind.EXPORT_SAFETY_BACKUP -> "Сохранение страховочной копии"
        BackupOperationKind.DELETE_SAFETY_BACKUP -> "Удаление страховочной копии"
        BackupOperationKind.PREVIEW_RESTORE -> "Проверка резервной копии"
        BackupOperationKind.CONFIRM_RESTORE -> "Восстановление данных"
        null -> "Выполняется операция"
    }
    val phaseLabel = progressPhaseLabel(progress?.phase)

    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = SakutaRadii.card,
        intensity = GlassIntensity.MODERATE,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = palette.primaryText)
            Text(text = phaseLabel, style = MaterialTheme.typography.bodyMedium, color = palette.secondaryText)

            val total = progress?.totalBytes ?: 0L
            val processed = progress?.bytesProcessed ?: 0L
            if (total > 0L && processed > 0L) {
                val fraction = (processed.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { fraction },
                    color = palette.primaryAccent,
                    trackColor = palette.secondarySurface,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(
                    color = palette.primaryAccent,
                    trackColor = palette.secondarySurface,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (canCancel) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("Отменить", color = palette.primaryText)
                }
            } else {
                Text(
                    text = when (progress?.phase) {
                        BackupProgressPhase.CANCELLING_RESTORE -> "Дождитесь завершения отмены."
                        BackupProgressPhase.APPLYING_RESTORE -> "Идёт замена данных. Отмена недоступна."
                        else -> "Дождитесь завершения операции."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.tertiaryText,
                )
            }
        }
    }
}

@Composable
private fun MonochromeNoticeCard(
    title: String,
    body: String,
    emphasized: Boolean,
) {
    val palette = LocalSakutaPalette.current
    LiquidGlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (emphasized) {
                    Modifier.border(1.dp, palette.primaryAccent.copy(alpha = 0.45f), RoundedCornerShape(SakutaRadii.card))
                } else {
                    Modifier
                },
            ),
        cornerRadius = SakutaRadii.card,
        intensity = if (emphasized) GlassIntensity.MODERATE else GlassIntensity.SUBTLE,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = palette.primaryText,
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.secondaryText,
            )
        }
    }
}

@Composable
private fun BackupModeSegmentedSwitch(
    selected: BackupMode,
    enabled: Boolean,
    onSelect: (BackupMode) -> Unit,
) {
    val palette = LocalSakutaPalette.current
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
            BackupMode.entries.forEach { mode ->
                val isSelected = mode == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(if (isSelected) palette.primaryAccent else Color.Transparent)
                        .pressScaleClickable(enabled = enabled) { onSelect(mode) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (mode == BackupMode.EXPORT) "Экспорт" else "Восстановление",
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

private fun progressPhaseLabel(phase: BackupProgressPhase?): String = when (phase) {
    BackupProgressPhase.READING_DATABASE -> "Чтение базы данных…"
    BackupProgressPhase.SERIALIZING -> "Подготовка снимка данных…"
    BackupProgressPhase.ENCRYPTING -> "Шифрование контейнера…"
    BackupProgressPhase.DECRYPTING -> "Расшифровка и проверка подлинности…"
    BackupProgressPhase.PARSING -> "Разбор и валидация снимка…"
    BackupProgressPhase.VERIFYING_TEMP_DB -> "Проверка целостности во временной базе…"
    BackupProgressPhase.CREATING_SAFETY_BACKUP -> "Создание страховочной копии…"
    BackupProgressPhase.VERIFYING_SAFETY_BACKUP -> "Проверка страховочной копии…"
    BackupProgressPhase.CANCELLING_RESTORE -> "Отмена восстановления…"
    BackupProgressPhase.APPLYING_RESTORE -> "Атомарная замена данных…"
    BackupProgressPhase.COMPLETED -> "Завершено"
    null -> "Подготовка…"
}

private fun formatEpochBishkek(epochMs: Long): String {
    return Instant.ofEpochMilli(epochMs)
        .atZone(LedgerConstants.BISHKEK_ZONE)
        .format(backupDateTimeFormatter)
}
