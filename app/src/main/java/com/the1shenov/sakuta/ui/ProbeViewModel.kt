package com.the1shenov.sakuta.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.the1shenov.sakuta.data.ProbeEntryDao
import com.the1shenov.sakuta.data.ProbeEntryEntity
import com.the1shenov.sakuta.domain.AmountParseError
import com.the1shenov.sakuta.domain.AmountParseResult
import com.the1shenov.sakuta.domain.MoneyParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface ProbeInputError {
    data class Parse(val error: AmountParseError) : ProbeInputError
    data object SaveFailed : ProbeInputError
}

sealed interface EntriesLoadState {
    data object Loading : EntriesLoadState
    data class Loaded(val entries: List<ProbeEntryEntity>) : EntriesLoadState
    data object ReadError : EntriesLoadState
}

data class ProbeUiState(
    val input: String = "",
    val error: ProbeInputError? = null,
    val isSaving: Boolean = false,
    val entriesState: EntriesLoadState = EntriesLoadState.Loading,
) {
    val entries: List<ProbeEntryEntity>
        get() = (entriesState as? EntriesLoadState.Loaded)?.entries.orEmpty()
}

@OptIn(ExperimentalCoroutinesApi::class)
class ProbeViewModel(
    private val dao: ProbeEntryDao,
    private val clockEpochMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val input = MutableStateFlow("")
    private var inputVersion: Long = 0L
    private val error = MutableStateFlow<ProbeInputError?>(null)
    private val isSaving = MutableStateFlow(false)
    private val retryTrigger = MutableStateFlow(0)

    private val entriesFlow: Flow<EntriesLoadState> = retryTrigger.flatMapLatest {
        dao.observeAll()
            .map<List<ProbeEntryEntity>, EntriesLoadState> { EntriesLoadState.Loaded(it) }
            .onStart { emit(EntriesLoadState.Loading) }
            .catch { emit(EntriesLoadState.ReadError) }
    }

    val uiState: StateFlow<ProbeUiState> = combine(
        input,
        error,
        isSaving,
        entriesFlow,
    ) { currentInput, currentError, saving, loadState ->
        ProbeUiState(
            input = currentInput,
            error = currentError,
            isSaving = saving,
            entriesState = loadState,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ProbeUiState(),
    )

    fun onInputChange(value: String) {
        inputVersion += 1L
        input.value = value
        if (error.value != null) {
            error.value = null
        }
    }

    fun onRetryReadClick() {
        retryTrigger.value += 1
    }

    fun onSaveClick() {
        if (isSaving.value) return
        val submittedVersion = inputVersion
        when (val parsed = MoneyParser.parsePositiveTyiyn(input.value)) {
            is AmountParseResult.Invalid -> {
                error.value = ProbeInputError.Parse(parsed.reason)
            }
            is AmountParseResult.Valid -> {
                isSaving.value = true
                error.value = null
                viewModelScope.launch {
                    try {
                        dao.insert(
                            ProbeEntryEntity(
                                amountMinor = parsed.minorUnits,
                                createdAtEpochMs = clockEpochMs(),
                            ),
                        )
                        if (inputVersion == submittedVersion) {
                            input.value = ""
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        error.value = ProbeInputError.SaveFailed
                    } finally {
                        isSaving.value = false
                    }
                }
            }
        }
    }

    companion object {
        fun factory(dao: ProbeEntryDao): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ProbeViewModel(dao) as T
                }
            }
    }
}
