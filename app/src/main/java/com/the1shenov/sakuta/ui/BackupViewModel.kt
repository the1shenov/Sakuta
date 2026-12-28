package com.the1shenov.sakuta.ui

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.the1shenov.sakuta.backup.BackupErrorCode
import com.the1shenov.sakuta.backup.BackupException
import com.the1shenov.sakuta.backup.BackupExportResult
import com.the1shenov.sakuta.backup.BackupProgress
import com.the1shenov.sakuta.backup.FullLedgerBackupService
import com.the1shenov.sakuta.backup.RestorePreview
import com.the1shenov.sakuta.backup.RestoreResult
import com.the1shenov.sakuta.backup.SafetyBackupFailedException
import com.the1shenov.sakuta.domain.GenerationMismatchException
import com.the1shenov.sakuta.domain.StaleRevisionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val selectedRestoreFileName: String? = null,
    val restorePassword: String = "",
    val restorePasswordVisible: Boolean = false,
    val restoreValidationError: String? = null,
    val restorePreview: RestorePreview? = null,
    val restorePreviewStale: Boolean = false,
    val lastRestoreResult: RestoreResult? = null,
    val activeOperation: BackupOperationKind? = null,
    val progress: BackupProgress? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
) {
    val isBusy: Boolean get() = activeOperation != null
}

/**
 * Coordinates S4.1 encrypted export & two-phase restore flows over Android SAF streams.
 *
 * Security guarantees:
 * - Passwords are NEVER persisted, NEVER logged, and cleared from both `CharArray` and UI state
 *   immediately on completion, failure, cancellation, or leaving the screen.
 * - Heavy I/O and cryptography run off the main thread (`Dispatchers.IO`) with cooperative
 *   cancellation.
 */
class BackupViewModel(
    private val backupService: FullLedgerBackupService,
    private val openOutputStream: (Uri) -> OutputStream?,
    private val openInputStream: (Uri) -> InputStream?,
    private val resolveDisplayName: (Uri) -> String?,
) : ViewModel() {

    private val _state = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = _state.asStateFlow()

    private var activeJob: Job? = null
    private val cancelRequested = AtomicBoolean(false)

    fun defaultExportFileName(): String = backupService.defaultBackupFileName()

    fun setMode(mode: BackupMode) {
        if (_state.value.isBusy) return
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
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        statusMessage = "Создание резервной копии отменено.",
                        errorMessage = null,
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
                Arrays.fill(passwordChars, '\u0000')
                clearPasswordsInState()
                activeJob = null
            }
        }
    }

    fun onRestoreFileSelected(uri: Uri) {
        if (_state.value.isBusy) return
        val displayName = runCatching { resolveDisplayName(uri) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "Выбранный файл копии"
        _state.update {
            it.copy(
                selectedRestoreUri = uri,
                selectedRestoreFileName = displayName,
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
        if (uri == null) {
            _state.update { it.copy(restoreValidationError = "Сначала выберите файл резервной копии (.sktb).") }
            return
        }
        if (current.restorePassword.isEmpty()) {
            _state.update { it.copy(restoreValidationError = "Введите пароль от резервной копии.") }
            return
        }

        val passwordChars = current.restorePassword.toCharArray()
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
                    val input = openInputStream(uri)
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
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        statusMessage = "Проверка резервной копии отменена.",
                        errorMessage = null,
                    )
                }
            } catch (t: Throwable) {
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
                    onProgress = { p -> _state.update { it.copy(progress = p) } },
                    isCancelled = { cancelRequested.get() },
                )
                _state.update {
                    it.copy(
                        activeOperation = null,
                        progress = null,
                        restorePreview = null,
                        restorePreviewStale = false,
                        selectedRestoreUri = null,
                        selectedRestoreFileName = null,
                        lastRestoreResult = result,
                        statusMessage = "Данные успешно восстановлены.",
                        errorMessage = null,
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
                clearPasswordsInState()
                activeJob = null
            }
        }
    }

    fun cancelActiveOperation() {
        cancelRequested.set(true)
        activeJob?.cancel()
        clearPasswordsInState()
    }

    fun clearPreview() {
        if (_state.value.isBusy) return
        _state.update {
            it.copy(
                restorePreview = null,
                restorePreviewStale = false,
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    fun onScreenClosed() {
        cancelActiveOperation()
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
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    override fun onCleared() {
        cancelActiveOperation()
        super.onCleared()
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
