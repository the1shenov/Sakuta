package com.the1shenov.sakuta.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.the1shenov.sakuta.data.ImportChoice
import com.the1shenov.sakuta.data.ImportPreview
import com.the1shenov.sakuta.data.ImportProblem
import com.the1shenov.sakuta.data.ImportSummary
import com.the1shenov.sakuta.data.MbankImportService
import com.the1shenov.sakuta.data.StatementImportOutcome
import com.the1shenov.sakuta.importing.ImportCancelledException
import com.the1shenov.sakuta.importing.ImportFailureException
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class ImportStep { SELECT, READING, PREVIEW, REVIEW, SAVING, DONE }

internal data class ImportUiState(
    val step: ImportStep = ImportStep.SELECT,
    val accountId: String? = null,
    val preview: ImportPreview? = null,
    val choices: Map<Int, ImportChoice> = emptyMap(),
    val summary: ImportSummary? = null,
    val accountConfirmed: Boolean = false,
    val datesConfirmed: Boolean = false,
    val error: String? = null,
    val outcome: StatementImportOutcome? = null,
) {
    val readyToReview: Boolean
        get() = preview != null && summary != null && summary.errors == 0 &&
            summary.unresolved == 0 && summary.problem == null

    val canConfirm: Boolean
        get() = step == ImportStep.REVIEW && readyToReview && accountConfirmed &&
            (preview?.needsDateConfirmation == false || datesConfirmed)
}

// Neither the URI nor statement data nor approval flags go into saved instance state.
// A fresh process always starts with file selection, even if the route was restored.
internal class ImportViewModel(
    private val service: MbankImportService,
    private val open: (Uri) -> InputStream,
) : ViewModel() {
    private val current = MutableStateFlow(ImportUiState())
    val state = current.asStateFlow()
    private var document: Uri? = null
    private var task: Job? = null

    fun selectAccount(id: String) {
        if (current.value.step == ImportStep.SELECT) current.value = ImportUiState(accountId = id)
    }

    fun pickerUnavailable() {
        if (current.value.step == ImportStep.SELECT) {
            current.value = current.value.copy(error = "Не удалось открыть системный выбор файла.")
        }
    }

    fun read(uri: Uri) {
        val id = current.value.accountId ?: return
        if (current.value.step != ImportStep.SELECT) return
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            current.value = ImportUiState(accountId = id, error = "Выберите файл через системный диалог.")
            return
        }
        current.value = ImportUiState(step = ImportStep.READING, accountId = id)
        task = viewModelScope.launch {
            try {
                val preview = service.preview(id) { open(uri) }
                val summary = withContext(Dispatchers.Default) { preview.summary(emptyMap()) }
                ensureActive()
                document = uri
                current.value = ImportUiState(ImportStep.PREVIEW, id, preview, summary = summary)
            } catch (error: Exception) {
                ensureActive()
                current.value = ImportUiState(accountId = id, error = problem(error))
            }
        }
    }

    fun choose(index: Int, choice: ImportChoice) {
        val before = current.value
        val preview = before.preview ?: return
        if (before.step != ImportStep.PREVIEW || choice !in (preview.rows.getOrNull(index)?.options ?: return)) return
        task?.cancel()
        val choices = before.choices + (index to choice)
        current.value = before.copy(choices = choices, summary = null, error = null)
        task = viewModelScope.launch {
            try {
                val summary = withContext(Dispatchers.Default) { preview.summary(choices) }
                ensureActive()
                current.value = current.value.copy(summary = summary)
            } catch (error: Exception) {
                ensureActive()
                current.value = current.value.copy(error = problem(error))
            }
        }
    }

    fun review() {
        val before = current.value
        if (before.step == ImportStep.PREVIEW && before.readyToReview) {
            current.value = before.copy(step = ImportStep.REVIEW)
        }
    }

    fun acknowledge(account: Boolean, dates: Boolean) {
        val before = current.value
        if (before.step == ImportStep.REVIEW) {
            current.value = before.copy(accountConfirmed = account, datesConfirmed = dates)
        }
    }

    fun confirm() {
        val before = current.value
        val preview = before.preview ?: return
        val uri = document ?: return
        // Claim the action before scheduling Room work. Back and another tap cannot
        // cancel or enqueue a second write after this transition.
        if (!before.canConfirm || !current.compareAndSet(before, before.copy(step = ImportStep.SAVING))) return
        document = null
        task = viewModelScope.launch {
            try {
                val outcome = service.confirm(
                    preview, before.choices, before.accountConfirmed, before.datesConfirmed,
                ) { open(uri) }
                current.value = ImportUiState(
                    step = ImportStep.DONE, accountId = before.accountId, summary = before.summary, outcome = outcome,
                )
            } catch (error: Exception) {
                ensureActive()
                current.value = ImportUiState(accountId = before.accountId, error = problem(error))
            }
        }
    }

    fun back(): Boolean {
        val before = current.value
        when (before.step) {
            ImportStep.SAVING -> return false
            ImportStep.REVIEW -> {
                current.value = before.copy(step = ImportStep.PREVIEW, accountConfirmed = false, datesConfirmed = false)
                return false
            }
            else -> {
                task?.cancel()
                task = null
                document = null
                val close = before.step == ImportStep.SELECT || before.step == ImportStep.DONE
                current.value = ImportUiState(accountId = if (close) null else before.accountId)
                return close
            }
        }
    }

    // Never display the provider's exception, file path or Room error details.
    private fun problem(error: Exception): String = when (error) {
        is ImportProblem -> error.message ?: "Проверьте выписку."
        is ImportFailureException -> error.message ?: "Не удалось прочитать выписку."
        is CancellationException, is ImportCancelledException -> "Импорт отменён."
        is SecurityException, is IOException -> "Файл недоступен. Выберите его заново в локальной папке."
        is ArithmeticException -> "Сумма выходит за допустимые пределы."
        else -> "Не удалось завершить импорт. Проверьте историю операций и выберите файл заново."
    }

    companion object {
        fun factory(service: MbankImportService, resolver: ContentResolver) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                ImportViewModel(service) { uri -> resolver.openInputStream(uri) ?: throw IOException() } as T
        }
    }
}
