package com.the1shenov.sakuta.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.the1shenov.sakuta.data.DraftEntity
import com.the1shenov.sakuta.data.DraftStore
import com.the1shenov.sakuta.data.LedgerRepository
import com.the1shenov.sakuta.domain.AmountParseResult
import com.the1shenov.sakuta.domain.GenerationMismatchException
import com.the1shenov.sakuta.domain.LedgerConstants
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.domain.VersionConflictException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.util.UUID

sealed interface EditorConflict {
    data class VersionConflict(val message: String) : EditorConflict
    data class GenerationMismatch(val message: String) : EditorConflict
}

data class OperationEditorState(
    val isReady: Boolean = false,
    val isEditMode: Boolean = false,
    val draftId: String? = null,
    val editingOperationId: String? = null,
    val capturedGeneration: Long = 1L,
    val capturedVersion: Long = 1L,
    val kind: OperationKind = OperationKind.EXPENSE,
    val amountRaw: String = "",
    val accountId: String? = null,
    val targetAccountId: String? = null,
    val categoryId: String? = null,
    val occurredOn: LocalDate = LocalDate.now(LedgerConstants.BISHKEK_ZONE),
    val note: String = "",
    val feeRaw: String = "",
    val isSaving: Boolean = false,
    val error: String? = null,
    val conflict: EditorConflict? = null,
    val savedOperationId: String? = null,
    val wasReplayed: Boolean = false,
)

/**
 * ViewModel for «+ Операция» and operation editing (AGENTS.md §5, T11, T12).
 *
 * - SavedStateHandle stores ONLY IDs (`draftId`, `editingOperationId`), never full ledger payloads.
 * - T11: Drafts live in Room `drafts` (outside ledger). Deterministic `commandId`/`operationId`
 *   derived from `draftId` guarantee double-taps and crash-after-commit retries never duplicate.
 * - T12: Edit mode captures `expectedVersion` and `expectedGeneration` once on open; stale forms
 *   never silently overwrite newer versions or a restored dataset generation.
 */
class OperationEditorViewModel(
    private val repository: LedgerRepository,
    private val draftStore: DraftStore,
    private val savedStateHandle: SavedStateHandle,
    private val todayProvider: () -> LocalDate = { LocalDate.now(LedgerConstants.BISHKEK_ZONE) },
) : ViewModel() {

    private val _state = MutableStateFlow(OperationEditorState(occurredOn = todayProvider()))
    val state: StateFlow<OperationEditorState> = _state.asStateFlow()

    private val saveMutex = Mutex()
    private val draftPersistMutex = Mutex()

    /**
     * Restores editor state after process death if overlay == EDITOR and state is not yet ready.
     */
    fun restoreIfNeeded(defaultAccountId: String?) {
        if (_state.value.isReady) return
        val editOpId = savedStateHandle.get<String>(KEY_EDIT_OP_ID)
        if (editOpId != null) {
            openForEdit(editOpId)
        } else {
            openNew(defaultAccountId)
        }
    }

    fun openNew(defaultAccountId: String?, initialKind: OperationKind = OperationKind.EXPENSE) {
        // Synchronously reset state so a previous savedOperationId never triggers immediate close.
        _state.value = OperationEditorState(isReady = false, kind = initialKind, occurredOn = todayProvider())
        viewModelScope.launch {
            runCatching {
                val meta = repository.getDatasetMeta()
                val savedDraftId = savedStateHandle.get<String>(KEY_DRAFT_ID)

                // T11: Check if a previously submitted draft already committed before a crash.
                if (savedDraftId != null) {
                    val existingOutcome = repository.findCommandOutcome(
                        generation = meta.generation,
                        commandId = DraftStore.commandIdFor(savedDraftId),
                    )
                    if (existingOutcome != null) {
                        savedStateHandle.remove<String>(KEY_DRAFT_ID)
                        _state.value = OperationEditorState(
                            isReady = true,
                            capturedGeneration = meta.generation,
                            savedOperationId = existingOutcome.resultId,
                            wasReplayed = true,
                        )
                        return@launch
                    }
                }

                // Restore draft from SavedStateHandle ID or latest persisted draft in Room.
                val existingDraft = savedDraftId?.let { draftStore.loadDraft(it) }
                    ?: draftStore.findLatestDraft()

                val draft = existingDraft ?: draftStore.createDraft(
                    expectedGeneration = meta.generation,
                    defaultAccountId = defaultAccountId,
                    occurredOn = todayProvider(),
                    kind = initialKind,
                )
                savedStateHandle[KEY_DRAFT_ID] = draft.id
                savedStateHandle.remove<String>(KEY_EDIT_OP_ID)

                _state.value = OperationEditorState(
                    isReady = true,
                    isEditMode = false,
                    draftId = draft.id,
                    capturedGeneration = meta.generation,
                    kind = runCatching { OperationKind.valueOf(draft.kind) }.getOrDefault(OperationKind.EXPENSE),
                    amountRaw = draft.amountRaw,
                    accountId = draft.accountId ?: defaultAccountId,
                    targetAccountId = draft.targetAccountId,
                    categoryId = draft.categoryId,
                    occurredOn = runCatching { LocalDate.parse(draft.occurredOn) }.getOrDefault(todayProvider()),
                    note = draft.note,
                    feeRaw = draft.feeRaw,
                )
            }.onFailure { e ->
                _state.value = OperationEditorState(
                    isReady = true,
                    occurredOn = todayProvider(),
                    error = e.message ?: "Ошибка открытия черновика",
                )
            }
        }
    }

    fun openForEdit(operationId: String) {
        _state.value = OperationEditorState(isReady = false, isEditMode = true, editingOperationId = operationId)
        viewModelScope.launch {
            runCatching {
                val snap = repository.readLedgerSnapshot()
                val op = snap.operations.firstOrNull { it.id == operationId }
                if (op == null) {
                    _state.update { it.copy(isReady = true, error = "Операция не найдена") }
                    return@launch
                }
                val postings = snap.postings.filter { it.operationId == operationId }
                val absMinor = postings.firstOrNull()?.signedMinor?.let { kotlin.math.abs(it) } ?: 0L
                val amountRaw = if (absMinor > 0L) formatMinorForInput(absMinor) else ""
                val outAcc = postings.firstOrNull { it.signedMinor < 0L }?.accountId ?: postings.firstOrNull()?.accountId
                val inAcc = postings.firstOrNull { it.signedMinor > 0L }?.accountId

                savedStateHandle[KEY_EDIT_OP_ID] = operationId
                savedStateHandle.remove<String>(KEY_DRAFT_ID)

                _state.value = OperationEditorState(
                    isReady = true,
                    isEditMode = true,
                    editingOperationId = op.id,
                    capturedGeneration = snap.dataset.generation,
                    capturedVersion = op.version,
                    kind = op.kind,
                    amountRaw = amountRaw,
                    accountId = outAcc,
                    targetAccountId = if (op.kind == OperationKind.TRANSFER) inAcc else null,
                    categoryId = op.categoryId,
                    occurredOn = op.occurredOn,
                    note = op.note,
                )
            }.onFailure { e ->
                _state.update { it.copy(isReady = true, error = e.message ?: "Ошибка загрузки операции") }
            }
        }
    }

    fun reloadForEditAfterConflict() {
        val opId = _state.value.editingOperationId ?: return
        openForEdit(opId)
    }

    fun onKindChange(kind: OperationKind) {
        if (_state.value.isEditMode) return
        updateField {
            it.copy(
                kind = kind,
                categoryId = if (kind == OperationKind.TRANSFER) null else it.categoryId,
                error = null,
            )
        }
    }

    fun onAmountChange(value: String) = updateField { it.copy(amountRaw = value, error = null) }
    fun onAccountChange(accountId: String) = updateField { it.copy(accountId = accountId, error = null) }
    fun onTargetAccountChange(accountId: String) = updateField { it.copy(targetAccountId = accountId, error = null) }
    fun onCategoryChange(categoryId: String?) = updateField { it.copy(categoryId = categoryId, error = null) }
    fun onDateChange(date: LocalDate) = updateField { it.copy(occurredOn = date, error = null) }
    fun onNoteChange(note: String) = updateField { it.copy(note = note, error = null) }
    fun onFeeChange(feeRaw: String) = updateField { it.copy(feeRaw = feeRaw, error = null) }

    private fun updateField(transform: (OperationEditorState) -> OperationEditorState) {
        _state.update(transform)
        val current = _state.value
        if (!current.isEditMode && current.draftId != null && !current.isSaving) {
            val draftSnapshot = current.toDraftEntity() ?: return
            val gen = current.capturedGeneration
            viewModelScope.launch {
                draftPersistMutex.withLock {
                    runCatching { draftStore.saveDraft(draftSnapshot, expectedGeneration = gen) }
                }
            }
        }
    }

    fun submit() {
        viewModelScope.launch {
            saveMutex.withLock {
                val current = _state.value
                if (current.isSaving || current.savedOperationId != null) return@withLock
                if (current.conflict is EditorConflict.GenerationMismatch) return@withLock

                _state.update { it.copy(isSaving = true, error = null, conflict = null) }

                if (current.isEditMode) {
                    submitEditLocked(current)
                } else {
                    submitDraftLocked(current)
                }
            }
        }
    }

    private suspend fun submitDraftLocked(current: OperationEditorState) {
        val draft = current.toDraftEntity()
        if (draft == null) {
            _state.update { it.copy(isSaving = false, error = "Черновик не инициализирован") }
            return
        }
        // Flush latest field values into Room before commit (storage errors don't crash UI).
        draftPersistMutex.withLock {
            runCatching { draftStore.saveDraft(draft, expectedGeneration = current.capturedGeneration) }
        }
        runCatching {
            repository.commitDraft(draft, expectedGeneration = current.capturedGeneration)
        }.onSuccess { outcome ->
            savedStateHandle.remove<String>(KEY_DRAFT_ID)
            _state.update {
                it.copy(
                    isSaving = false,
                    savedOperationId = outcome.resultId,
                    wasReplayed = outcome.replayed,
                )
            }
        }.onFailure { e ->
            when (e) {
                is GenerationMismatchException -> {
                    _state.update {
                        it.copy(
                            isSaving = false,
                            conflict = EditorConflict.GenerationMismatch(e.message ?: "База была восстановлена"),
                        )
                    }
                }
                else -> {
                    _state.update { it.copy(isSaving = false, error = e.message ?: "Не удалось сохранить операцию") }
                }
            }
        }
    }

    private suspend fun submitEditLocked(current: OperationEditorState) {
        val opId = current.editingOperationId ?: return
        val amountMinor = when (val parsed = MoneyParser.parseTyiyn(current.amountRaw)) {
            is AmountParseResult.Valid -> parsed.minorUnits
            is AmountParseResult.Invalid -> {
                _state.update { it.copy(isSaving = false, error = "Некорректная сумма") }
                return
            }
        }
        val updateCat = current.kind == OperationKind.EXPENSE ||
            current.kind == OperationKind.INCOME ||
            current.kind == OperationKind.FEE
        runCatching {
            repository.editOperation(
                commandId = "edit_${opId}_v${current.capturedVersion}_${UUID.randomUUID()}",
                operationId = opId,
                expectedVersion = current.capturedVersion,
                expectedGeneration = current.capturedGeneration,
                newAmountMinor = amountMinor,
                newOccurredOn = current.occurredOn,
                newCategoryId = current.categoryId,
                updateCategory = updateCat,
                newNote = current.note.trim(),
            )
        }.onSuccess { outcome ->
            savedStateHandle.remove<String>(KEY_EDIT_OP_ID)
            _state.update {
                it.copy(
                    isSaving = false,
                    savedOperationId = outcome.resultId,
                    wasReplayed = outcome.replayed,
                )
            }
        }.onFailure { e ->
            when (e) {
                is VersionConflictException -> {
                    _state.update {
                        it.copy(
                            isSaving = false,
                            conflict = EditorConflict.VersionConflict(
                                e.message ?: "Запись была изменена в другой форме. Перечитайте данные.",
                            ),
                        )
                    }
                }
                is GenerationMismatchException -> {
                    _state.update {
                        it.copy(
                            isSaving = false,
                            conflict = EditorConflict.GenerationMismatch(
                                e.message ?: "База была восстановлена. Закройте эту форму.",
                            ),
                        )
                    }
                }
                else -> {
                    _state.update { it.copy(isSaving = false, error = e.message ?: "Ошибка сохранения") }
                }
            }
        }
    }

    fun cancelEditingOperation() {
        viewModelScope.launch {
            saveMutex.withLock {
                val current = _state.value
                val opId = current.editingOperationId ?: return@withLock
                if (!current.isEditMode || current.isSaving) return@withLock
                _state.update { it.copy(isSaving = true, error = null, conflict = null) }
                runCatching {
                    repository.cancelOperation(
                        commandId = "cancel_${opId}_v${current.capturedVersion}_${UUID.randomUUID()}",
                        operationId = opId,
                        expectedVersion = current.capturedVersion,
                        expectedGeneration = current.capturedGeneration,
                    )
                }.onSuccess { outcome ->
                    savedStateHandle.remove<String>(KEY_EDIT_OP_ID)
                    _state.update { it.copy(isSaving = false, savedOperationId = outcome.resultId) }
                }.onFailure { e ->
                    when (e) {
                        is VersionConflictException -> {
                            _state.update {
                                it.copy(
                                    isSaving = false,
                                    conflict = EditorConflict.VersionConflict(e.message ?: "Конфликт версий"),
                                )
                            }
                        }
                        is GenerationMismatchException -> {
                            _state.update {
                                it.copy(
                                    isSaving = false,
                                    conflict = EditorConflict.GenerationMismatch(e.message ?: "Поколение базы изменилось"),
                                )
                            }
                        }
                        else -> {
                            _state.update { it.copy(isSaving = false, error = e.message ?: "Не удалось отменить операцию") }
                        }
                    }
                }
            }
        }
    }

    fun discardDraft() {
        val draftId = _state.value.draftId ?: return
        savedStateHandle.remove<String>(KEY_DRAFT_ID)
        viewModelScope.launch {
            draftPersistMutex.withLock {
                draftStore.discardDraft(draftId)
            }
        }
    }

    private fun OperationEditorState.toDraftEntity(): DraftEntity? {
        val id = draftId ?: return null
        return DraftEntity(
            id = id,
            kind = kind.name,
            amountRaw = amountRaw,
            accountId = accountId,
            targetAccountId = targetAccountId,
            categoryId = categoryId,
            occurredOn = occurredOn.toString(),
            note = note,
            feeRaw = feeRaw,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
    }

    private fun formatMinorForInput(minor: Long): String {
        val whole = minor / 100L
        val frac = minor % 100L
        return if (frac == 0L) whole.toString() else "$whole,${frac.toString().padStart(2, '0')}"
    }

    companion object {
        const val KEY_DRAFT_ID = "sakuta_draft_id"
        const val KEY_EDIT_OP_ID = "sakuta_edit_op_id"

        fun factory(
            repository: LedgerRepository,
            draftStore: DraftStore,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                return OperationEditorViewModel(
                    repository = repository,
                    draftStore = draftStore,
                    savedStateHandle = extras.createSavedStateHandle(),
                ) as T
            }
        }
    }
}
