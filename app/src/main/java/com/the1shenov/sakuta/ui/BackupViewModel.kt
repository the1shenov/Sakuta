package com.the1shenov.sakuta.ui

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.the1shenov.sakuta.backup.BackupErrorCode
import com.the1shenov.sakuta.backup.BackupException
import com.the1shenov.sakuta.backup.BackupExportResult
import com.the1shenov.sakuta.backup.BackupProgress
import com.the1shenov.sakuta.backup.BackupProgressPhase
import com.the1shenov.sakuta.backup.FullLedgerBackupService
import com.the1shenov.sakuta.backup.RestorePreview
import com.the1shenov.sakuta.backup.RestoreResult
import com.the1shenov.sakuta.backup.SafetyBackupFailedException
import com.the1shenov.sakuta.backup.SafetyBackupInfo
import com.the1shenov.sakuta.backup.SafetyBackupPromotionStatus
import com.the1shenov.sakuta.domain.GenerationMismatchException
import com.the1shenov.sakuta.domain.StaleRevisionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Arrays
import java.util.concurrent.atomic.AtomicBoolean

enum class BackupMode {
    EXPORT,
    RESTORE,
}

enum class BackupOperationKind {
    EXPORT,
    EXPORT_SAFETY_BACKUP,
    DELETE_SAFETY_BACKUP,
    PREVIEW_RESTORE,
    CONFIRM_RESTORE,
}

data class BackupUiState(
    val mode: BackupMode = BackupMode.EXPORT,
    val exportPassword: String = "",
    val exportPasswordConfirm: String = "",
    val exportPasswordVisible: Boolean = false,
    val exportConfirmVisible: Boolean = false,
    val exportValidationError: String? = null,
    val lastExportResult: BackupExportResult? = null,
    val selectedRestoreUri: Uri? = null,
    val selectedSafetyFile: File? = null,
    val selectedRestoreFileName: String? = null,
    val restorePassword: String = "",
    val restorePasswordVisible: Boolean = false,
    val restoreValidationError: String? = null,
    val restorePreview: RestorePreview? = null,
    val restorePreviewStale: Boolean = false,
    val lastRestoreResult: RestoreResult? = null,
    val latestSafetyBackup: SafetyBackupInfo? = null,
    val activeOperation: BackupOperationKind? = null,
    val progress: BackupProgress? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
) {
    val isBusy: Boolean get() = activeOperation != null
    val hasSelectedRestoreSource: Boolean get() = selectedRestoreUri != null || selectedSafetyFile != null
    val canCancelActiveOperation: Boolean get() =
        activeOperation != BackupOperationKind.DELETE_SAFETY_BACKUP && (progress?.phase?.isCancellable ?: true)
}

/**
 * Coordinates S4.1 encrypted export, two-phase restore, and persistent safety backup rollback over
 * Android SAF streams.
 *
 * Security guarantees:
 * - Passwords are NEVER persisted, NEVER logged, and cleared from both `CharArray` and UI state
 *   immediately on completion, failure, cancellation, or leaving the screen.
 * - Between preview and `confirmRestore`, the restore password is kept solely in a private
 *   in-memory `CharArray` (never in Compose state or SavedStateHandle) to encrypt the persistent
 *   safety backup and is wiped immediately after `confirmRestore`, cancellation, or screen close.
 * - Heavy I/O and cryptography run off the main thread (`Dispatchers.IO`) with cooperative
 *   cancellation; once `APPLYING_RESTORE` begins, cancellation is blocked so the atomic Room
 *   transaction completes cleanly.
 */
class BackupViewModel(
    private val backupService: FullLedgerBackupService,
    private val openOutputStream: (Uri) -> OutputStream?,
    private val openInputStream: (Uri) -> InputStream?,
    private val resolveDisplayName: (Uri) -> String?,
    private val deleteDocument: (Uri) -> Boolean = { false },
) : ViewModel() {

    private val _state = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = _state.asStateFlow()

    private var activeJob: Job? = null
    private var refreshJob: Job? = null
    private val cancelRequested = AtomicBoolean(false)

    /**
     * Private in-memory password copy retained only between a successful `prepareRestorePreview`
     * and `confirmRestore` so the persistent safety backup is encrypted with the same password.
     */
    private var pendingRestorePassword: CharArray? = null

    init {
        refreshSafetyBackupInfo()
    }

    fun defaultExportFileName(): String = backupService.defaultBackupFileName()

    fun defaultSafetyExportFileName(): String =
        backupService.defaultBackupFileName().replace("sakuta-backup-", "sakuta-safety-backup-")

    fun refreshSafetyBackupInfo() {
        if (_state.value.isBusy) return
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching { backupService.getLatestSafetyBackup() }.getOrNull()
            }
            _state.update { it.copy(latestSafetyBackup = info) }
        }
    }

    fun setMode(mode: BackupMode) {
        if (_state.value.isBusy) return
        clearPendingRestorePassword()
        _state.update {
            it.copy(
                mode = mode,
                exportPassword = "",
                exportPasswordConfirm = "",
                exportPasswordVisible = false,
                exportConfirmVisible = false,
                exportValidationError = null,
                restorePassword = "",
                restorePasswordVisible = false,
                restoreValidationError = null,
                restorePreview = null,
                restorePreviewStale = false,
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    fun onExportPasswordChange(value: String) {
        if (_state.value.isBusy) return
        _state.update {
            it.copy(
                exportPassword = value,
                exportValidationError = null,
                errorMessage = null,
            )
        }
    }

    fun onExportPasswordConfirmChange(value: String) {
        if (_state.value.isBusy) return
        _state.update {
            it.copy(
                exportPasswordConfirm = value,
                exportValidationError = null,
                errorMessage = null,
            )
        }
    }

    fun toggleExportPasswordVisible() {
        _state.update { it.copy(exportPasswordVisible = !it.exportPasswordVisible) }
    }

    fun toggleExportConfirmVisible() {
        _state.update { it.copy(exportConfirmVisible = !it.exportConfirmVisible) }
    }

    /**
     * Validates export password inputs before opening the SAF `CreateDocument` picker.
     * Supports long passphrases and clipboard pasting; enforces >= 8 characters and double-entry match.
     */
    fun validateExportBeforePicker(): Boolean {
        val current = _state.value
        if (current.isBusy) return false
        val pw = current.exportPassword
        val confirm = current.exportPasswordConfirm
        val error = when {
            pw.isEmpty() -> "Введите пароль для шифрования копии."
            pw.length < MIN_PASSWORD_LENGTH -> "Пароль должен содержать минимум $MIN_PASSWORD_LENGTH символов."
            confirm.isEmpty() -> "Повторите пароль для подтверждения."
            pw != confirm -> "Пароли не совпадают."
            else -> null
        }
        if (error != null) {
            _state.update { it.copy(exportValidationError = error, errorMessage = null) }
            return false
        }
        _state.update { it.copy(exportValidationError = null, errorMessage = null, statusMessage = null) }
        return true
    }

    fun startExport(destinationUri: Uri) {
        if (!validateExportBeforePicker()) return
        val passwordChars = _state.value.exportPassword.toCharArray()
        cancelRequested.set(false)
        _state.update {
            it.copy(
                activeOperation = BackupOperationKind.EXPORT,
                progress = null,
                errorMessage = null,
                statusMessage = null,
                lastExportResult = null,
            )
        }

        activeJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val out = openOutputStream(destinationUri)
                        ?: throw IllegalStateException("Не удалось открыть выбранный файл для записи.")
                    out.use { stream ->
                        backupService.exportToStream(
                            outputStream = stream,
                            password = passwordChars,
                            onProgress = { p -> _state.update { it.copy(progress = p) } },
                            isCancelled = { cancelRequested.get() },
                        )
                    }
                }
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        lastExportResult = result,
                        statusMessage = "Резервная копия успешно сохранена.",
                        errorMessage = null,
                    )
                }
            } catch (_: CancellationException) {
                val deleted = withContext(Dispatchers.IO + NonCancellable) {
                    runCatching { deleteDocument(destinationUri) }.getOrDefault(false)
                }
                val msg = formatExportCancelledMessage(
                    deletedIncompleteFile = deleted,
                    isSafetyBackup = false,
                )
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        statusMessage = if (deleted) msg else null,
                        errorMessage = if (deleted) null else msg,
                    )
                }
            } catch (t: Throwable) {
                val deleted = withContext(Dispatchers.IO + NonCancellable) {
                    runCatching { deleteDocument(destinationUri) }.getOrDefault(false)
                }
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        errorMessage = formatExportErrorMessage(mapError(t), deleted),
                        statusMessage = null,
                    )
                }
            } finally {
                Arrays.fill(passwordChars, '\u0000')
                clearPasswordsInState()
                activeJob = null
            }
        }
    }

    fun exportSafetyBackup(destinationUri: Uri) {
        if (_state.value.isBusy) return
        val sourceFile = _state.value.latestSafetyBackup?.file
        cancelRequested.set(false)
        _state.update {
            it.copy(
                activeOperation = BackupOperationKind.EXPORT_SAFETY_BACKUP,
                progress = null,
                errorMessage = null,
                statusMessage = null,
            )
        }

        activeJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val out = openOutputStream(destinationUri)
                        ?: throw IllegalStateException("Не удалось открыть выбранный файл для записи.")
                    out.use { stream ->
                        backupService.exportSafetyBackupToStream(
                            outputStream = stream,
                            sourceFile = sourceFile,
                            isCancelled = { cancelRequested.get() },
                        )
                    }
                }
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        statusMessage = "Страховочная копия сохранена в выбранную папку.",
                        errorMessage = null,
                    )
                }
            } catch (_: CancellationException) {
                val deleted = withContext(Dispatchers.IO + NonCancellable) {
                    runCatching { deleteDocument(destinationUri) }.getOrDefault(false)
                }
                val msg = formatExportCancelledMessage(
                    deletedIncompleteFile = deleted,
                    isSafetyBackup = true,
                )
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        statusMessage = if (deleted) msg else null,
                        errorMessage = if (deleted) null else msg,
                    )
                }
            } catch (t: Throwable) {
                val deleted = withContext(Dispatchers.IO + NonCancellable) {
                    runCatching { deleteDocument(destinationUri) }.getOrDefault(false)
                }
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        errorMessage = formatExportErrorMessage(mapError(t), deleted),
                        statusMessage = null,
                    )
                }
            } finally {
                activeJob = null
            }
        }
    }

    fun deleteLatestSafetyBackup() {
        if (_state.value.isBusy) return
        refreshJob?.cancel()
        _state.update {
            it.copy(
                activeOperation = BackupOperationKind.DELETE_SAFETY_BACKUP,
                statusMessage = null,
                errorMessage = null,
            )
        }
        viewModelScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                runCatching { backupService.deleteLatestSafetyBackup() }.getOrDefault(false)
            }
            val latest = withContext(Dispatchers.IO) {
                runCatching { backupService.getLatestSafetyBackup() }
            }
            val complete = deleted && latest.isSuccess && latest.getOrNull() == null
            val clearedSafetySelection = _state.value.selectedSafetyFile != null
            if (clearedSafetySelection) clearPendingRestorePassword()
            _state.update {
                it.copy(
                    activeOperation = null,
                    latestSafetyBackup = latest.getOrElse { _ -> it.latestSafetyBackup },
                    selectedSafetyFile = if (clearedSafetySelection) null else it.selectedSafetyFile,
                    selectedRestoreFileName = if (clearedSafetySelection) null else it.selectedRestoreFileName,
                    restorePassword = if (clearedSafetySelection) "" else it.restorePassword,
                    restorePasswordVisible = !clearedSafetySelection && it.restorePasswordVisible,
                    restorePreview = if (clearedSafetySelection) null else it.restorePreview,
                    statusMessage = if (complete) "Страховочная копия удалена." else null,
                    errorMessage = if (complete) null else
                        "Не удалось подтвердить полное удаление страховочной копии. Повторите попытку.",
                )
            }
        }
    }

    fun selectSafetyBackupForRestore() {
        val current = _state.value
        if (current.isBusy) return
        val safety = current.latestSafetyBackup ?: return
        clearPendingRestorePassword()
        _state.update {
            it.copy(
                mode = BackupMode.RESTORE,
                selectedRestoreUri = null,
                selectedSafetyFile = safety.file,
                selectedRestoreFileName = "Страховочная копия (откат)",
                restorePassword = "",
                restorePasswordVisible = false,
                restoreValidationError = null,
                restorePreview = null,
                restorePreviewStale = false,
                lastRestoreResult = null,
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    fun onRestoreFileSelected(uri: Uri) {
        if (_state.value.isBusy) return
        clearPendingRestorePassword()
        _state.update {
            it.copy(
                selectedRestoreUri = uri,
                selectedSafetyFile = null,
                selectedRestoreFileName = "Выбранный файл копии",
                restorePassword = "",
                restorePasswordVisible = false,
                restoreValidationError = null,
                restorePreview = null,
                restorePreviewStale = false,
                lastRestoreResult = null,
                errorMessage = null,
                statusMessage = null,
            )
        }
        // A document provider can block even when only querying DISPLAY_NAME.
        viewModelScope.launch {
            val name = withContext(Dispatchers.IO) {
                runCatching { resolveDisplayName(uri) }.getOrNull()
            }?.takeIf { it.isNotBlank() } ?: return@launch
            _state.update { if (it.selectedRestoreUri == uri) it.copy(selectedRestoreFileName = name) else it }
        }
    }

    fun onRestorePasswordChange(value: String) {
        if (_state.value.isBusy) return
        _state.update {
            it.copy(
                restorePassword = value,
                restoreValidationError = null,
                errorMessage = null,
            )
        }
    }

    fun toggleRestorePasswordVisible() {
        _state.update { it.copy(restorePasswordVisible = !it.restorePasswordVisible) }
    }

    fun startRestorePreview() {
        val current = _state.value
        if (current.isBusy) return
        val uri = current.selectedRestoreUri
        val safetyFile = current.selectedSafetyFile
        if (uri == null && safetyFile == null) {
            _state.update { it.copy(restoreValidationError = "Сначала выберите файл резервной копии (.sktb).") }
            return
        }
        if (current.restorePassword.isEmpty()) {
            _state.update { it.copy(restoreValidationError = "Введите пароль от резервной копии.") }
            return
        }

        val passwordChars = current.restorePassword.toCharArray()
        clearPendingRestorePassword()
        cancelRequested.set(false)
        _state.update {
            it.copy(
                activeOperation = BackupOperationKind.PREVIEW_RESTORE,
                progress = null,
                restoreValidationError = null,
                restorePreview = null,
                restorePreviewStale = false,
                lastRestoreResult = null,
                errorMessage = null,
                statusMessage = null,
            )
        }

        activeJob = viewModelScope.launch {
            try {
                val preview = withContext(Dispatchers.IO) {
                    if (safetyFile != null) {
                        backupService.prepareRestorePreview(
                            sourceFile = safetyFile,
                            password = passwordChars,
                            onProgress = { p -> _state.update { it.copy(progress = p) } },
                            isCancelled = { cancelRequested.get() },
                        )
                    } else {
                        val input = openInputStream(uri!!)
                            ?: throw IllegalStateException("Не удалось открыть выбранный файл для чтения.")
                        input.use { stream ->
                            backupService.prepareRestorePreview(
                                inputStream = stream,
                                password = passwordChars,
                                onProgress = { p -> _state.update { it.copy(progress = p) } },
                                isCancelled = { cancelRequested.get() },
                            )
                        }
                    }
                }
                pendingRestorePassword = passwordChars.copyOf()
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        restorePreview = preview,
                        restorePreviewStale = false,
                        errorMessage = null,
                        statusMessage = null,
                    )
                }
            } catch (_: CancellationException) {
                clearPendingRestorePassword()
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        statusMessage = "Проверка резервной копии отменена.",
                        errorMessage = null,
                    )
                }
            } catch (t: Throwable) {
                clearPendingRestorePassword()
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        restorePreview = null,
                        errorMessage = mapError(t),
                        statusMessage = null,
                    )
                }
            } finally {
                Arrays.fill(passwordChars, '\u0000')
                clearPasswordsInState()
                activeJob = null
            }
        }
    }

    fun confirmRestore() {
        val current = _state.value
        if (current.isBusy) return
        val preview = current.restorePreview ?: return
        refreshJob?.cancel()
        val safetyPassword = pendingRestorePassword?.copyOf()
        if (safetyPassword == null || safetyPassword.isEmpty()) {
            _state.update {
                it.copy(
                    restorePreview = null,
                    restorePreviewStale = true,
                    errorMessage = "Сессия предпросмотра завершена. Введите пароль и повторите предпросмотр.",
                )
            }
            return
        }

        cancelRequested.set(false)
        _state.update {
            it.copy(
                activeOperation = BackupOperationKind.CONFIRM_RESTORE,
                progress = null,
                errorMessage = null,
                statusMessage = null,
            )
        }

        activeJob = viewModelScope.launch {
            try {
                val result = backupService.confirmRestore(
                    preview = preview,
                    safetyBackupPassword = safetyPassword,
                    onProgress = { p ->
                        _state.update {
                            if (it.progress?.phase == BackupProgressPhase.CANCELLING_RESTORE) it
                            else it.copy(progress = p)
                        }
                    },
                    isCancelled = { cancelRequested.get() },
                    tryBeginApply = { decideRestore(BackupProgressPhase.APPLYING_RESTORE) },
                )
                clearPendingRestorePassword()
                // Do NOT call any cancellable suspending function here: confirmRestore already
                // resolved safetyBackup inside its NonCancellable block.
                val promotedOk = result.safetyBackupStatus == SafetyBackupPromotionStatus.PROMOTED
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        restorePreview = null,
                        restorePreviewStale = false,
                        selectedRestoreUri = null,
                        selectedSafetyFile = null,
                        selectedRestoreFileName = null,
                        lastRestoreResult = result,
                        latestSafetyBackup = result.safetyBackup,
                        statusMessage = if (promotedOk) {
                            "Данные успешно восстановлены. Страховочная копия прежних данных сохранена."
                        } else {
                            null
                        },
                        errorMessage = if (promotedOk) {
                            null
                        } else {
                            result.safetyBackupWarning
                                ?: "Данные восстановлены, но не удалось подтвердить сохранение страховочной копии."
                        },
                    )
                }
            } catch (_: CancellationException) {
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        statusMessage = "Восстановление отменено. Текущие данные не изменены.",
                        errorMessage = null,
                    )
                }
            } catch (t: GenerationMismatchException) {
                clearPendingRestorePassword()
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        restorePreview = null,
                        restorePreviewStale = true,
                        errorMessage = mapError(t),
                        statusMessage = null,
                    )
                }
            } catch (t: StaleRevisionException) {
                clearPendingRestorePassword()
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        restorePreview = null,
                        restorePreviewStale = true,
                        errorMessage = mapError(t),
                        statusMessage = null,
                    )
                }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        errorMessage = mapError(t),
                        statusMessage = null,
                    )
                }
            } finally {
                Arrays.fill(safetyPassword, '\u0000')
                clearPasswordsInState()
                activeJob = null
            }
        }
    }

    // Both the IO worker and navigation compete for the same immutable UI state.
    // Once a decision wins, neither a stale click nor a second confirmation can reverse it.
    private fun decideRestore(phase: BackupProgressPhase): Boolean {
        while (true) {
            val current = _state.value
            if (current.activeOperation != BackupOperationKind.CONFIRM_RESTORE ||
                !current.canCancelActiveOperation
            ) return false
            if (_state.compareAndSet(current, current.copy(progress = BackupProgress(phase)))) return true
        }
    }

    fun cancelActiveOperation(): Boolean {
        val current = _state.value
        if (!current.isBusy) return true
        if (!current.canCancelActiveOperation) return false
        if (current.activeOperation == BackupOperationKind.CONFIRM_RESTORE &&
            !decideRestore(BackupProgressPhase.CANCELLING_RESTORE)
        ) return false
        cancelRequested.set(true)
        activeJob?.cancel()
        clearPasswordsInState()
        return true
    }

    fun clearPreview() {
        if (_state.value.isBusy) return
        clearPendingRestorePassword()
        _state.update {
            it.copy(
                restorePreview = null,
                restorePreviewStale = false,
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    fun onScreenClosed(): Boolean {
        if (!cancelActiveOperation()) return false
        clearPendingRestorePassword()
        _state.update {
            it.copy(
                exportPassword = "",
                exportPasswordConfirm = "",
                exportPasswordVisible = false,
                exportConfirmVisible = false,
                exportValidationError = null,
                restorePassword = "",
                restorePasswordVisible = false,
                restoreValidationError = null,
                restorePreview = null,
                errorMessage = null,
                statusMessage = null,
            )
        }
        return true
    }

    override fun onCleared() {
        clearPendingRestorePassword()
        cancelActiveOperation()
        super.onCleared()
    }

    private fun clearPendingRestorePassword() {
        pendingRestorePassword?.let { Arrays.fill(it, '\u0000') }
        pendingRestorePassword = null
    }

    private fun clearPasswordsInState() {
        _state.update {
            it.copy(
                exportPassword = "",
                exportPasswordConfirm = "",
                exportPasswordVisible = false,
                exportConfirmVisible = false,
                restorePassword = "",
                restorePasswordVisible = false,
            )
        }
    }

    private fun mapError(t: Throwable): String = when (t) {
        is BackupException -> when (t.code) {
            BackupErrorCode.EMPTY_PASSWORD -> "Введите пароль."
            BackupErrorCode.INVALID_FORMAT -> "Файл не является корректной резервной копией Sakuta (.sktb) или повреждён."
            BackupErrorCode.UNSUPPORTED_VERSION -> "Неподдерживаемая версия формата резервной копии."
            BackupErrorCode.WRONG_PASSWORD_OR_CORRUPTED -> "Неверный пароль или повреждённый файл копии."
            BackupErrorCode.LIMIT_EXCEEDED -> "Превышен допустимый размер резервной копии (32 МиБ)."
            BackupErrorCode.INSUFFICIENT_SPACE -> "Недостаточно свободного места на устройстве. Текущие данные не изменены."
        }
        is GenerationMismatchException, is StaleRevisionException ->
            "Рабочая база изменилась после предпросмотра. Повторите проверку копии перед восстановлением."
        is SafetyBackupFailedException ->
            "Не удалось создать страховочную копию текущих данных. Восстановление остановлено, текущие данные не изменены."
        else ->
            "Не удалось выполнить операцию. Текущие данные не изменены."
    }

    companion object {
        const val MIN_PASSWORD_LENGTH = 8

        private const val INCOMPLETE_FILE_DELETED_SUFFIX = "Незавершённый файл удалён."
        private const val INCOMPLETE_FILE_MANUAL_DELETE_WARNING =
            "Android не позволил удалить незавершённый файл. Удалите его вручную, чтобы не спутать с рабочей копией."

        fun formatExportCancelledMessage(
            deletedIncompleteFile: Boolean,
            isSafetyBackup: Boolean = false,
        ): String {
            val prefix = if (isSafetyBackup) {
                "Сохранение страховочной копии отменено."
            } else {
                "Создание резервной копии отменено."
            }
            val suffix = if (deletedIncompleteFile) {
                INCOMPLETE_FILE_DELETED_SUFFIX
            } else {
                INCOMPLETE_FILE_MANUAL_DELETE_WARNING
            }
            return "$prefix $suffix"
        }

        fun formatExportErrorMessage(
            baseError: String,
            deletedIncompleteFile: Boolean,
        ): String {
            val suffix = if (deletedIncompleteFile) {
                INCOMPLETE_FILE_DELETED_SUFFIX
            } else {
                INCOMPLETE_FILE_MANUAL_DELETE_WARNING
            }
            return "$baseError $suffix"
        }

        fun factory(
            backupService: FullLedgerBackupService,
            contentResolver: ContentResolver,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return BackupViewModel(
                    backupService = backupService,
                    openOutputStream = { uri -> contentResolver.openOutputStream(uri, "w") },
                    openInputStream = { uri -> contentResolver.openInputStream(uri) },
                    resolveDisplayName = { uri -> queryDisplayName(contentResolver, uri) },
                    deleteDocument = { uri ->
                        runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
                            .getOrDefault(false)
                    },
                ) as T
            }
        }

        private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
            return runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
            }.getOrNull()
        }
    }
}
