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
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.domain.VersionConflictException
import kotlinx.coroutines.Job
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

/**
 * Shown when the user explicitly opens a new operation (e.g. «Доход» or «Перевод» or with a
 * different account) while an unfinished non-empty draft already exists in Room (TD-04/12).
 * Prevents silent data loss and lets the user choose to resume or start fresh.
 */
data class PendingDraftConflict(
    val existingDraft: DraftEntity,
    val existingKind: OperationKind,
    val requestedKind: OperationKind,
    val requestedAccountId: String?,
)

enum class EditorLoadPhase {
    IDLE,
    LOADING,
    READY,
}

data class OperationEditorState(
    val loadPhase: EditorLoadPhase = EditorLoadPhase.IDLE,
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
    val hasUserEdits: Boolean = false,
    val baselineAccountId: String? = null,
    val baselineOccurredOn: LocalDate = LocalDate.now(LedgerConstants.BISHKEK_ZONE),
    val pendingDraftConflict: PendingDraftConflict? = null,
    val liveAmountError: String? = null,
    val isSaving: Boolean = false,
    val isClosing: Boolean = false,
    val draftSaveFailedOnClose: Boolean = false,
    val error: String? = null,
    val conflict: EditorConflict? = null,
    val savedOperationId: String? = null,
    val wasReplayed: Boolean = false,
) {
    val isReady: Boolean
        get() = loadPhase == EditorLoadPhase.READY
}

/**
 * ViewModel for «+ Операция» and operation editing (AGENTS.md §5, T11, T12, TD-04/12).
 *
 * - SavedStateHandle stores ONLY IDs (`draftId`, `editingOperationId`), never full ledger payloads.
 * - T11: Drafts live in Room `drafts` (outside ledger). Deterministic `commandId`/`operationId`
 *   derived from `draftId` guarantee double-taps and crash-after-commit retries never duplicate.
 * - T12: Edit mode captures `expectedVersion` and `expectedGeneration` once on open; stale forms
 *   never silently overwrite newer versions or a restored dataset generation.
 * - TD-04/12: Explicit close discards untouched empty drafts, preserves drafts with any user input
 *   (amount, note, date, category, fee, or changed account), and offers an explicit choice on
 *   conflict instead of silently overwriting or ignoring requested kind. Activity recreation
 *   keeps `KEY_DRAFT_ID`/`KEY_EDIT_OP_ID` and restores seamlessly without swapping accounts.
 */
class OperationEditorViewModel(
    private val repository: LedgerRepository,
    private val draftStore: DraftStore,
    private val savedStateHandle: SavedStateHandle,
    private val todayProvider: () -> LocalDate = { LocalDate.now(LedgerConstants.BISHKEK_ZONE) },
) : ViewModel() {

    private val _state = MutableStateFlow(
        todayProvider().let { today ->
            OperationEditorState(occurredOn = today, baselineOccurredOn = today)
        },
    )
    val state: StateFlow<OperationEditorState> = _state.asStateFlow()

    private val draftPersistMutex = Mutex()
    private var loadToken: Long = 0L
    private var activeLoadJob: Job? = null
    private var lastExplicitlySavedDraftId: String? = null

    private fun nextLoadToken(): Long {
        activeLoadJob?.cancel()
        activeLoadJob = null
        loadToken += 1L
        return loadToken
    }

    /**
     * Restores editor state after Activity recreation / process death while overlay == EDITOR.
     * Never swaps saved accounts or discards user input, and never races an active openNew/openForEdit.
     */
    fun restoreIfNeeded(defaultAccountId: String?) {
        val cur = _state.value
        if (cur.loadPhase != EditorLoadPhase.IDLE || cur.pendingDraftConflict != null || cur.isClosing) return
        val editOpId = savedStateHandle.get<String>(KEY_EDIT_OP_ID)
        if (editOpId != null) {
            openForEdit(editOpId)
        } else {
            openNew(defaultAccountId = defaultAccountId, isRestore = true)
        }
    }

    fun openNew(
        defaultAccountId: String?,
        initialKind: OperationKind = OperationKind.EXPENSE,
        isRestore: Boolean = false,
    ) {
        if (_state.value.isSaving || _state.value.isClosing) return
        val today = todayProvider()
        val token = nextLoadToken()
        // Synchronously transition to LOADING so restoreIfNeeded cannot race this open call.
        _state.value = OperationEditorState(
            loadPhase = EditorLoadPhase.LOADING,
            kind = initialKind,
            occurredOn = today,
            baselineAccountId = defaultAccountId,
            baselineOccurredOn = today,
        )
        activeLoadJob = viewModelScope.launch {
            runCatching {
                val meta = repository.getDatasetMeta()
                if (token != loadToken) return@launch
                val savedDraftId = savedStateHandle.get<String>(KEY_DRAFT_ID)

                // T11: Check if a previously submitted draft already committed before a crash.
                if (savedDraftId != null) {
                    val existingOutcome = repository.findCommandOutcome(
                        generation = meta.generation,
                        commandId = DraftStore.commandIdFor(savedDraftId),
                    )
                    if (token != loadToken) return@launch
                    if (existingOutcome != null) {
                        savedStateHandle.remove<String>(KEY_DRAFT_ID)
                        draftStore.discardDraft(savedDraftId)
                        if (token != loadToken) return@launch
                        _state.value = OperationEditorState(
                            loadPhase = EditorLoadPhase.READY,
                            capturedGeneration = meta.generation,
                            savedOperationId = existingOutcome.resultId,
                            wasReplayed = true,
                        )
                        return@launch
                    }

                    // Restore exact draft from SavedStateHandle (process death / config change).
                    val savedDraft = draftStore.loadDraft(savedDraftId)
                    if (token != loadToken) return@launch
                    if (savedDraft != null) {
                        applyLoadedDraft(
                            draft = savedDraft,
                            generation = meta.generation,
                            fallbackAccountId = null, // Never override persisted draft account on restore
                            baselineAccountId = defaultAccountId,
                            today = today,
                        )
                        return@launch
                    }
                    // Stale ID no longer in DB; clear before proceeding.
                    savedStateHandle.remove<String>(KEY_DRAFT_ID)
                }

                // Fresh open (not a SavedStateHandle restore): inspect latest draft in Room.
                val latestDraft = draftStore.findLatestDraft()
                if (token != loadToken) return@launch
                if (latestDraft != null) {
                    val alreadyCommitted = repository.findCommandOutcome(
                        generation = meta.generation,
                        commandId = DraftStore.commandIdFor(latestDraft.id),
                    )
                    if (token != loadToken) return@launch
                    val isMeaningful = latestDraft.id == lastExplicitlySavedDraftId ||
                        hasMeaningfulDraftInput(latestDraft, defaultAccountId, today)
                    if (alreadyCommitted != null) {
                        draftStore.discardDraft(latestDraft.id)
                    } else if (!isMeaningful) {
                        // Untouched empty draft left behind -> discard cleanly and honor requested kind.
                        draftStore.discardDraft(latestDraft.id)
                    } else {
                        val latestKind = runCatching { OperationKind.valueOf(latestDraft.kind) }
                            .getOrDefault(OperationKind.EXPENSE)
                        val hasIntentConflict = !isRestore && (
                            latestKind != initialKind ||
                                (defaultAccountId != null && latestDraft.accountId != null && latestDraft.accountId != defaultAccountId)
                            )
                        if (hasIntentConflict) {
                            _state.value = OperationEditorState(
                                loadPhase = EditorLoadPhase.READY,
                                isEditMode = false,
                                capturedGeneration = meta.generation,
                                kind = initialKind,
                                accountId = defaultAccountId,
                                occurredOn = today,
                                baselineAccountId = defaultAccountId,
                                baselineOccurredOn = today,
                                pendingDraftConflict = PendingDraftConflict(
                                    existingDraft = latestDraft,
                                    existingKind = latestKind,
                                    requestedKind = initialKind,
                                    requestedAccountId = defaultAccountId,
                                ),
                            )
                            return@launch
                        } else {
                            // Same intent or crash restore: resume without silently losing data.
                            savedStateHandle[KEY_DRAFT_ID] = latestDraft.id
                            savedStateHandle.remove<String>(KEY_EDIT_OP_ID)
                            applyLoadedDraft(
                                draft = latestDraft,
                                generation = meta.generation,
                                fallbackAccountId = null,
                                baselineAccountId = defaultAccountId,
                                today = today,
                                forceHasUserEdits = latestDraft.id == lastExplicitlySavedDraftId,
                            )
                            return@launch
                        }
                    }
                }

                if (token != loadToken) return@launch
                createAndActivateNewDraft(
                    generation = meta.generation,
                    defaultAccountId = defaultAccountId,
                    initialKind = initialKind,
                    today = today,
                    token = token,
                )
            }.onFailure { e ->
                if (token != loadToken) return@onFailure
                _state.value = OperationEditorState(
                    loadPhase = EditorLoadPhase.READY,
                    occurredOn = today,
                    baselineOccurredOn = today,
                    error = e.message ?: "Ошибка открытия черновика",
                )
            }
        }
    }

    /** User chose «Продолжить сохранённое» in the draft conflict dialog. */
    fun resumeConflictingDraft() {
        val conflict = _state.value.pendingDraftConflict ?: return
        val today = todayProvider()
        val generation = _state.value.capturedGeneration
        savedStateHandle[KEY_DRAFT_ID] = conflict.existingDraft.id
        savedStateHandle.remove<String>(KEY_EDIT_OP_ID)
        applyLoadedDraft(
            draft = conflict.existingDraft,
            generation = generation,
            fallbackAccountId = null,
            baselineAccountId = conflict.requestedAccountId,
            today = today,
            forceHasUserEdits = true,
        )
    }

    /** User chose «Начать новое» in the draft conflict dialog. */
    fun discardConflictingDraftAndStartNew() {
        val conflict = _state.value.pendingDraftConflict ?: return
        val today = todayProvider()
        val generation = _state.value.capturedGeneration
        val token = nextLoadToken()
        lastExplicitlySavedDraftId = null
        _state.update { it.copy(loadPhase = EditorLoadPhase.LOADING, pendingDraftConflict = null) }
        activeLoadJob = viewModelScope.launch {
            runCatching {
                draftPersistMutex.withLock {
                    draftStore.discardDraft(conflict.existingDraft.id)
                }
                if (token != loadToken) return@launch
                createAndActivateNewDraft(
                    generation = generation,
                    defaultAccountId = conflict.requestedAccountId,
                    initialKind = conflict.requestedKind,
                    today = today,
                    token = token,
                )
            }.onFailure { e ->
                if (token != loadToken) return@onFailure
                _state.update {
                    it.copy(
                        loadPhase = EditorLoadPhase.READY,
                        error = e.message ?: "Не удалось создать новый черновик",
                    )
                }
            }
        }
    }

    /**
     * Explicit user close (Close icon or Back press) — distinct from Activity recreation!
     * - Untouched empty new draft is discarded cleanly (TD-04/12).
     * - Draft with any user input waits for confirmed Room persistence before closing; on storage
     *   failure, keeps the editor open with an error and allows retry or a second-tap force close.
     */
    fun onExplicitClose(onClosed: () -> Unit = {}) {
        val current = _state.value
        if (current.isClosing || current.isSaving) return
        if (current.isEditMode) {
            nextLoadToken()
            savedStateHandle.remove<String>(KEY_EDIT_OP_ID)
            _state.value = OperationEditorState(occurredOn = todayProvider(), baselineOccurredOn = todayProvider())
            onClosed()
            return
        }
        if (current.pendingDraftConflict != null) {
            // Keep existing draft untouched in Room; just dismiss dialog state.
            nextLoadToken()
            _state.value = OperationEditorState(occurredOn = todayProvider(), baselineOccurredOn = todayProvider())
            onClosed()
            return
        }
        val draftId = current.draftId
        if (draftId == null || current.savedOperationId != null || current.draftSaveFailedOnClose) {
            nextLoadToken()
            savedStateHandle.remove<String>(KEY_DRAFT_ID)
            _state.value = OperationEditorState(occurredOn = todayProvider(), baselineOccurredOn = todayProvider())
            onClosed()
            return
        }
        val draftSnapshot = current.toDraftEntity()
        val hasInput = current.hasUserEdits ||
            (draftSnapshot != null && hasMeaningfulDraftInput(draftSnapshot, current.baselineAccountId, current.baselineOccurredOn))
        if (!hasInput || draftSnapshot == null) {
            nextLoadToken()
            savedStateHandle.remove<String>(KEY_DRAFT_ID)
            _state.value = OperationEditorState(occurredOn = todayProvider(), baselineOccurredOn = todayProvider())
            viewModelScope.launch {
                draftPersistMutex.withLock {
                    runCatching { draftStore.discardDraft(draftId) }
                }
            }
            onClosed()
            return
        }

        val gen = current.capturedGeneration
        _state.update { it.copy(isClosing = true, error = null) }
        viewModelScope.launch {
            val saved = draftPersistMutex.withLock {
                runCatching { draftStore.saveDraft(draftSnapshot, expectedGeneration = gen) }
                    .getOrDefault(false)
            }
            if (saved) {
                lastExplicitlySavedDraftId = draftId
                nextLoadToken()
                savedStateHandle.remove<String>(KEY_DRAFT_ID)
                _state.value = OperationEditorState(occurredOn = todayProvider(), baselineOccurredOn = todayProvider())
                onClosed()
            } else {
                _state.update {
                    it.copy(
                        isClosing = false,
                        draftSaveFailedOnClose = true,
                        error = "Не удалось сохранить черновик. Повторите попытку или нажмите «Назад» ещё раз для закрытия.",
                    )
                }
            }
        }
    }

    private suspend fun createAndActivateNewDraft(
        generation: Long,
        defaultAccountId: String?,
        initialKind: OperationKind,
        today: LocalDate,
        token: Long,
    ) {
        val draft = draftStore.createDraft(
            expectedGeneration = generation,
            defaultAccountId = defaultAccountId,
            occurredOn = today,
            kind = initialKind,
        )
        if (token != loadToken) return
        savedStateHandle[KEY_DRAFT_ID] = draft.id
        savedStateHandle.remove<String>(KEY_EDIT_OP_ID)
        _state.value = OperationEditorState(
            loadPhase = EditorLoadPhase.READY,
            isEditMode = false,
            draftId = draft.id,
            capturedGeneration = generation,
            kind = initialKind,
            amountRaw = "",
            accountId = defaultAccountId,
            targetAccountId = null,
            categoryId = null,
            occurredOn = today,
            note = "",
            feeRaw = "",
            hasUserEdits = false,
            baselineAccountId = defaultAccountId,
            baselineOccurredOn = today,
            pendingDraftConflict = null,
        )
    }

    private fun applyLoadedDraft(
        draft: DraftEntity,
        generation: Long,
        fallbackAccountId: String?,
        baselineAccountId: String?,
        today: LocalDate,
        forceHasUserEdits: Boolean = false,
    ) {
        val parsedKind = runCatching { OperationKind.valueOf(draft.kind) }.getOrDefault(OperationKind.EXPENSE)
        val parsedDate = runCatching { LocalDate.parse(draft.occurredOn) }.getOrDefault(today)
        val meaningful = forceHasUserEdits || hasMeaningfulDraftInput(draft, baselineAccountId, today)
        _state.value = OperationEditorState(
            loadPhase = EditorLoadPhase.READY,
            isEditMode = false,
            draftId = draft.id,
            capturedGeneration = generation,
            kind = parsedKind,
            amountRaw = draft.amountRaw,
            accountId = draft.accountId ?: fallbackAccountId,
            targetAccountId = draft.targetAccountId,
            categoryId = draft.categoryId,
            occurredOn = parsedDate,
            note = draft.note,
            feeRaw = draft.feeRaw,
            hasUserEdits = meaningful,
            baselineAccountId = baselineAccountId ?: draft.accountId,
            baselineOccurredOn = today,
            pendingDraftConflict = null,
            liveAmountError = AmountInputEditor.validateLiveHint(draft.amountRaw),
        )
    }

    fun openForEdit(operationId: String) {
        if (_state.value.isSaving || _state.value.isClosing) return
        val token = nextLoadToken()
        _state.value = OperationEditorState(
            loadPhase = EditorLoadPhase.LOADING,
            isEditMode = true,
            editingOperationId = operationId,
        )
        activeLoadJob = viewModelScope.launch {
            runCatching {
                val snap = repository.readLedgerSnapshot()
                if (token != loadToken) return@launch
                val op = snap.operations.firstOrNull { it.id == operationId }
                if (op == null) {
                    _state.update { it.copy(loadPhase = EditorLoadPhase.READY, error = "Операция не найдена") }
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
                    loadPhase = EditorLoadPhase.READY,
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
                    liveAmountError = AmountInputEditor.validateLiveHint(amountRaw),
                )
            }.onFailure { e ->
                if (token != loadToken) return@onFailure
                _state.update {
                    it.copy(
                        loadPhase = EditorLoadPhase.READY,
                        error = e.message ?: "Ошибка загрузки операции",
                    )
                }
            }
        }
    }

    fun reloadForEditAfterConflict() {
        val opId = _state.value.editingOperationId ?: return
        openForEdit(opId)
    }

    fun onKindChange(kind: OperationKind) {
        if (_state.value.isEditMode) return
        updateField { current ->
            val sanitizedTarget = if (kind == OperationKind.TRANSFER && current.targetAccountId == current.accountId) {
                null
            } else {
                current.targetAccountId
            }
            val kindChanged = current.kind != kind
            current.copy(
                kind = kind,
                targetAccountId = sanitizedTarget,
                categoryId = if (kind == OperationKind.TRANSFER || kindChanged) null else current.categoryId,
                hasUserEdits = current.hasUserEdits || kindChanged,
                draftSaveFailedOnClose = false,
                error = null,
            )
        }
    }

    fun onAmountChange(value: String) = updateField {
        it.copy(
            amountRaw = value,
            liveAmountError = AmountInputEditor.validateLiveHint(value),
            hasUserEdits = true,
            error = null,
        )
    }

    fun onAccountChange(accountId: String) = updateField { current ->
        val sanitizedTarget = if (current.kind == OperationKind.TRANSFER && current.targetAccountId == accountId) {
            null
        } else {
            current.targetAccountId
        }
        current.copy(
            accountId = accountId,
            targetAccountId = sanitizedTarget,
            hasUserEdits = true,
            error = null,
        )
    }

    fun onTargetAccountChange(accountId: String) {
        if (accountId == _state.value.accountId) {
            _state.update { it.copy(error = "Нельзя перевести на тот же счёт") }
            return
        }
        updateField { it.copy(targetAccountId = accountId, hasUserEdits = true, error = null) }
    }

    fun onCategoryChange(categoryId: String?) = updateField {
        it.copy(categoryId = categoryId, hasUserEdits = true, error = null)
    }

    fun onDateChange(date: LocalDate) = updateField {
        it.copy(occurredOn = date, hasUserEdits = true, error = null)
    }

    fun onNoteChange(note: String) = updateField {
        it.copy(note = note, hasUserEdits = true, error = null)
    }

    fun onFeeChange(feeRaw: String) = updateField {
        it.copy(feeRaw = feeRaw, hasUserEdits = true, error = null)
    }

    private fun updateField(transform: (OperationEditorState) -> OperationEditorState) {
        val before = _state.value
        if (before.isClosing || before.isSaving || before.savedOperationId != null) return
        _state.update { current ->
            transform(current).copy(draftSaveFailedOnClose = false)
        }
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

    // Reserve the form synchronously. A queued cancel or Back must never race a commit,
    // recreate its deleted draft, or allow a delayed result to close another editor.
    private fun beginWrite(current: OperationEditorState): Boolean {
        if (!current.isReady || current.isClosing || current.isSaving ||
            current.savedOperationId != null || current.pendingDraftConflict != null ||
            current.conflict is EditorConflict.GenerationMismatch
        ) return false
        return _state.compareAndSet(current, current.copy(isSaving = true, error = null, conflict = null))
    }

    fun submit() {
        val current = _state.value
        if (current.isEditMode && current.editingOperationId == null) return
        if (!beginWrite(current)) return
        viewModelScope.launch {
            if (current.isEditMode) submitEditLocked(current) else submitDraftLocked(current)
        }
    }

    private suspend fun submitDraftLocked(current: OperationEditorState) {
        val draft = current.toDraftEntity()
        if (draft == null) {
            _state.update { it.copy(isSaving = false, error = "Черновик не инициализирован") }
            return
        }

        // Unified MoneyParser validation before hitting DB (never rounds or alters ambiguous input).
        when (val parsedAmount = AmountInputEditor.validateForSubmit(current.amountRaw, allowZero = false)) {
            is AmountParseResult.Invalid -> {
                _state.update {
                    it.copy(
                        isSaving = false,
                        error = AmountInputEditor.errorMessage(parsedAmount.reason, current.amountRaw),
                    )
                }
                return
            }
            is AmountParseResult.Valid -> Unit
        }

        if (current.accountId == null) {
            _state.update { it.copy(isSaving = false, error = "Выберите активный счёт") }
            return
        }
        var normalizedFeeRaw = current.feeRaw
        if (current.kind == OperationKind.TRANSFER) {
            if (current.targetAccountId == null) {
                _state.update { it.copy(isSaving = false, error = "Выберите счёт зачисления") }
                return
            }
            if (current.targetAccountId == current.accountId) {
                _state.update { it.copy(isSaving = false, error = "Нельзя перевести на тот же счёт") }
                return
            }
            if (current.feeRaw.isNotBlank()) {
                when (val parsedFee = AmountInputEditor.validateForSubmit(current.feeRaw, allowZero = true)) {
                    is AmountParseResult.Invalid -> {
                        _state.update {
                            it.copy(
                                isSaving = false,
                                error = "Комиссия: ${AmountInputEditor.errorMessage(parsedFee.reason, current.feeRaw)}",
                            )
                        }
                        return
                    }
                    is AmountParseResult.Valid -> {
                        // Normalize zero fee to no fee so LedgerRepository.commitDraft accepts it cleanly.
                        if (parsedFee.minorUnits == 0L) {
                            normalizedFeeRaw = ""
                        }
                    }
                }
            }
        }

        val draftToCommit = if (normalizedFeeRaw != draft.feeRaw) draft.copy(feeRaw = normalizedFeeRaw) else draft

        // Flush latest field values into Room before commit (storage errors don't crash UI).
        draftPersistMutex.withLock {
            runCatching { draftStore.saveDraft(draftToCommit, expectedGeneration = current.capturedGeneration) }
        }
        runCatching {
            repository.commitDraft(draftToCommit, expectedGeneration = current.capturedGeneration)
        }.onSuccess { outcome ->
            lastExplicitlySavedDraftId = null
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
        val amountMinor = when (val parsed = AmountInputEditor.validateForSubmit(current.amountRaw, allowZero = false)) {
            is AmountParseResult.Valid -> parsed.minorUnits
            is AmountParseResult.Invalid -> {
                _state.update {
                    it.copy(
                        isSaving = false,
                        error = AmountInputEditor.errorMessage(parsed.reason, current.amountRaw),
                    )
                }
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
        val current = _state.value
        val opId = current.editingOperationId ?: return
        if (!current.isEditMode || !beginWrite(current)) return
        viewModelScope.launch {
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

        internal fun hasMeaningfulDraftInput(
            draft: DraftEntity,
            baselineAccountId: String?,
            today: LocalDate,
        ): Boolean {
            if (draft.amountRaw.isNotBlank()) return true
            if (draft.note.isNotBlank()) return true
            if (draft.feeRaw.isNotBlank()) return true
            if (draft.categoryId != null) return true
            if (draft.targetAccountId != null) return true
            if (draft.occurredOn != today.toString()) return true
            if (baselineAccountId != null && draft.accountId != null && draft.accountId != baselineAccountId) {
                return true
            }
            return false
        }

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
