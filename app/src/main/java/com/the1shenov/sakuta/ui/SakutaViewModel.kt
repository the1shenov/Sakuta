package com.the1shenov.sakuta.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.the1shenov.sakuta.data.AppSettings
import com.the1shenov.sakuta.data.HomeSection
import com.the1shenov.sakuta.data.InMemoryUiPreferences
import com.the1shenov.sakuta.data.LedgerRepository
import com.the1shenov.sakuta.data.LedgerSnapshot
import com.the1shenov.sakuta.data.ThemeMode
import com.the1shenov.sakuta.data.UiPreferences
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.AmountParseResult
import com.the1shenov.sakuta.domain.BalanceSource
import com.the1shenov.sakuta.domain.Category
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.CheckedMoneyMath
import com.the1shenov.sakuta.domain.LedgerCalculator
import com.the1shenov.sakuta.domain.LedgerConstants
import com.the1shenov.sakuta.domain.LedgerDomainException
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.domain.Operation
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.domain.PeriodSummary
import com.the1shenov.sakuta.domain.Posting
import com.the1shenov.sakuta.domain.PostingStatus
import com.the1shenov.sakuta.domain.Reconciliation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigInteger
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

enum class SakutaTab {
    HOME,
    HISTORY,
    ACCOUNTS,
    ANALYTICS,
}

enum class AnalyticsPeriod(val label: String) {
    WEEK("Неделя"),
    MONTH("Месяц"),
    QUARTER("Квартал"),
    YEAR("Год"),
}

data class CategoryBreakdownUi(
    val categoryId: String?,
    val name: String,
    val netExpenseMinor: Long,
    val sharePercent: Int,
)

data class AnalyticsSummaryUi(
    val periodLabel: String,
    val fromDate: LocalDate,
    val toDate: LocalDate,
    val filteredAccountId: String?,
    val filteredAccountName: String?,
    val summary: PeriodSummary,
    val operationCount: Int,
    val averageExpenseMinor: Long,
    val maxExpenseMinor: Long,
    val categories: List<CategoryBreakdownUi>,
)

sealed interface CategoryFilter {
    data object All : CategoryFilter
    data object Uncategorized : CategoryFilter
    data class ById(val categoryId: String) : CategoryFilter
}

data class HistoryFilter(
    val searchQuery: String = "",
    val accountId: String? = null,
    val kinds: Set<OperationKind> = emptySet(),
    val categoryFilter: CategoryFilter = CategoryFilter.All,
    val periodStart: LocalDate? = null,
    val periodEnd: LocalDate? = null,
    val includeCancelled: Boolean = false,
)

data class AccountBalanceUi(
    val account: Account,
    /** Null when selectedDate < account.openingOn (incomplete history, distinct from 0). */
    val balanceMinorOrNull: Long?,
    val latestReconciliation: Reconciliation?,
)

data class HomeUiSummary(
    val totalBalanceMinor: Long,
    val hasIncompleteHistory: Boolean,
    val hiddenAccountsCount: Int,
    val hiddenBalanceMinor: Long,
    val monthSummary: PeriodSummary,
    val accountBalances: List<AccountBalanceUi>,
    val recentOperations: List<OperationRowUi>,
    val latestReconciliation: Reconciliation?,
)

data class OperationRowUi(
    val operation: Operation,
    val postings: List<Posting>,
    val primaryAmountMinor: Long,
    /** True when displaying a transfer across all accounts (neutral sign, no leading +/-). */
    val isNeutralTransfer: Boolean = false,
    val accountLabel: String,
    val categoryName: String?,
)

data class SakutaUiState(
    val isLoading: Boolean = true,
    val loadError: String? = null,
    val actionError: String? = null,
    val actionMessage: String? = null,
    val snapshot: LedgerSnapshot? = null,
    val selectedTab: SakutaTab = SakutaTab.HOME,
    /** Balance "as of" date (never mutated by month-summary arrows — TD-06). */
    val homeDate: LocalDate = LocalDate.now(LedgerConstants.BISHKEK_ZONE),
    /** Independent month for the «За месяц» summary card on Home (TD-06). */
    val homeSummaryMonth: YearMonth = YearMonth.from(homeDate),
    val homeAccountFilterId: String? = null,
    val historyFilter: HistoryFilter = HistoryFilter(),
    /** Eye-icon privacy toggle persisted across app restarts. */
    val hideBalances: Boolean = false,
    val analyticsPeriod: AnalyticsPeriod = AnalyticsPeriod.MONTH,
    val analyticsAnchorDate: LocalDate = LocalDate.now(LedgerConstants.BISHKEK_ZONE),
    /** When archiving the primary account, prompts the user to pick a new primary account. */
    val promptPrimaryAfterArchive: Boolean = false,
) {
    val activeAccounts: List<Account>
        get() = snapshot?.accounts?.filter { !it.archived }.orEmpty()

    val needsOnboarding: Boolean
        get() = snapshot != null && activeAccounts.isEmpty()

    val settings: AppSettings
        get() = snapshot?.settings ?: AppSettings.DEFAULT

    /**
     * Resolves default account for a new operation opened from Home:
     * 1. Selected active account filter on Home (source account for transfers).
     * 2. Primary active account when «Все счета» is selected.
     * 3. First visible active account, or first active account if all are hidden.
     * Never selects archived accounts; returns null when no active accounts exist.
     */
    fun resolveDefaultAccountIdForNewOperation(): String? {
        val active = activeAccounts
        if (active.isEmpty()) return null
        val selected = homeAccountFilterId?.takeIf { id -> active.any { it.id == id } }
        if (selected != null) return selected
        val primary = settings.primaryAccountId?.takeIf { id -> active.any { it.id == id } }
        if (primary != null) return primary
        return active.firstOrNull { !it.hiddenOnHome }?.id ?: active.first().id
    }
}

class SakutaViewModel(
    private val repository: LedgerRepository,
    private val uiPreferences: UiPreferences = InMemoryUiPreferences(),
    private val todayProvider: () -> LocalDate = { LocalDate.now(LedgerConstants.BISHKEK_ZONE) },
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        todayProvider().let { today ->
            SakutaUiState(
                homeDate = today,
                homeSummaryMonth = YearMonth.from(today),
                analyticsAnchorDate = today,
                hideBalances = uiPreferences.isBalanceHidden(),
            )
        },
    )
    val uiState: StateFlow<SakutaUiState> = _uiState.asStateFlow()

    init {
        observeSnapshot()
    }

    private fun observeSnapshot() {
        viewModelScope.launch {
            repository.observeLedgerSnapshot()
                .catch { e ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadError = e.message ?: "Ошибка чтения базы данных",
                        )
                    }
                }
                .collect { snap ->
                    _uiState.update { current ->
                        // If the currently filtered account was archived/deleted, fall back to All.
                        val validFilter = current.homeAccountFilterId?.takeIf { id ->
                            snap.accounts.any { it.id == id && !it.archived }
                        }
                        current.copy(
                            isLoading = false,
                            loadError = null,
                            snapshot = snap,
                            homeAccountFilterId = validFilter,
                        )
                    }
                }
        }
    }

    fun retryLoad() {
        _uiState.update { it.copy(isLoading = true, loadError = null) }
        observeSnapshot()
    }

    fun clearBanner() {
        _uiState.update { it.copy(actionError = null, actionMessage = null) }
    }

    fun dismissPrimaryPrompt() {
        _uiState.update { it.copy(promptPrimaryAfterArchive = false) }
    }

    fun selectTab(tab: SakutaTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun setHomeAccountFilter(accountId: String?) {
        _uiState.update { it.copy(homeAccountFilterId = accountId) }
    }

    fun setHomeDate(date: LocalDate) {
        _uiState.update { it.copy(homeDate = date) }
    }

    /** Steps ONLY the «За месяц» summary month without mutating balance date or account (TD-06). */
    fun stepHomeSummaryMonth(deltaMonths: Long) {
        _uiState.update { current ->
            current.copy(homeSummaryMonth = current.homeSummaryMonth.plusMonths(deltaMonths))
        }
    }

    fun setHomeSummaryMonth(yearMonth: YearMonth) {
        _uiState.update { it.copy(homeSummaryMonth = yearMonth) }
    }

    fun toggleHideBalances() {
        val next = !_uiState.value.hideBalances
        uiPreferences.setBalanceHidden(next)
        _uiState.update { it.copy(hideBalances = next) }
    }

    fun setAnalyticsPeriod(period: AnalyticsPeriod) {
        _uiState.update { it.copy(analyticsPeriod = period) }
    }

    fun stepAnalyticsPeriod(delta: Int) {
        _uiState.update { current ->
            val nextDate = when (current.analyticsPeriod) {
                AnalyticsPeriod.WEEK -> current.analyticsAnchorDate.plusWeeks(delta.toLong())
                AnalyticsPeriod.MONTH -> current.analyticsAnchorDate.plusMonths(delta.toLong())
                AnalyticsPeriod.QUARTER -> current.analyticsAnchorDate.plusMonths(delta.toLong() * 3L)
                AnalyticsPeriod.YEAR -> current.analyticsAnchorDate.plusYears(delta.toLong())
            }
            current.copy(analyticsAnchorDate = nextDate)
        }
    }

    fun refreshToday() {
        val nowDate = todayProvider()
        _uiState.update { current ->
            if (current.homeDate < nowDate) current.copy(homeDate = nowDate) else current
        }
    }

    fun updateHistoryFilter(transform: (HistoryFilter) -> HistoryFilter) {
        _uiState.update { it.copy(historyFilter = transform(it.historyFilter)) }
    }

    fun resetHistoryFilter() {
        _uiState.update { it.copy(historyFilter = HistoryFilter()) }
    }

    /**
     * Opens «История» pre-filtered to match a clicked summary total from «Главная».
     */
    fun openHistoryFromSummary(
        kinds: Set<OperationKind> = emptySet(),
        categoryFilter: CategoryFilter = CategoryFilter.All,
    ) {
        val state = _uiState.value
        val ym = state.homeSummaryMonth
        openHistoryForPeriod(
            fromDate = ym.atDay(1),
            toDate = ym.atEndOfMonth(),
            kinds = kinds,
            categoryFilter = categoryFilter,
        )
    }

    fun openHistoryForPeriod(
        fromDate: LocalDate,
        toDate: LocalDate,
        kinds: Set<OperationKind> = emptySet(),
        categoryFilter: CategoryFilter = CategoryFilter.All,
    ) {
        val state = _uiState.value
        _uiState.update {
            it.copy(
                selectedTab = SakutaTab.HISTORY,
                historyFilter = HistoryFilter(
                    accountId = state.homeAccountFilterId,
                    kinds = kinds,
                    categoryFilter = categoryFilter,
                    periodStart = fromDate,
                    periodEnd = toDate,
                ),
            )
        }
    }

    fun createAccount(
        name: String,
        kind: AccountKind,
        openingRaw: String,
        openingOn: LocalDate,
        makePrimary: Boolean = false,
    ) {
        val snap = _uiState.value.snapshot ?: return
        val openingMinor = if (openingRaw.isBlank()) {
            0L
        } else {
            when (val parsed = MoneyParser.parseTyiyn(openingRaw, allowZero = true)) {
                is AmountParseResult.Valid -> parsed.minorUnits
                is AmountParseResult.Invalid -> {
                    _uiState.update { it.copy(actionError = "Некорректный начальный остаток") }
                    return
                }
            }
        }
        val trimmed = name.trim()
        if (trimmed.isBlank()) {
            _uiState.update { it.copy(actionError = "Введите название счёта") }
            return
        }
        val accountId = "acc_${UUID.randomUUID()}"
        val shouldBePrimary = makePrimary || snap.accounts.none { !it.archived }
        viewModelScope.launch {
            runCatching {
                repository.createAccount(
                    commandId = "create_acc_$accountId",
                    account = Account(
                        id = accountId,
                        name = trimmed,
                        kind = kind,
                        openingMinor = openingMinor,
                        openingOn = openingOn,
                        sortOrder = snap.accounts.size,
                        isPrimary = shouldBePrimary,
                    ),
                    expectedGeneration = snap.dataset.generation,
                )
                if (shouldBePrimary) {
                    repository.setPrimaryAccount(
                        commandId = "primary_acc_$accountId",
                        accountId = accountId,
                        expectedGeneration = snap.dataset.generation,
                    )
                }
            }.onSuccess {
                _uiState.update { it.copy(actionError = null, actionMessage = "Счёт «$trimmed» создан") }
            }.onFailure { e ->
                _uiState.update { it.copy(actionError = e.message ?: "Не удалось создать счёт") }
            }
        }
    }

    fun renameAccount(accountId: String, newName: String) {
        val gen = _uiState.value.snapshot?.dataset?.generation ?: return
        viewModelScope.launch {
            runCatching {
                repository.renameAccount(
                    commandId = "rename_acc_${UUID.randomUUID()}",
                    accountId = accountId,
                    newName = newName,
                    expectedGeneration = gen,
                )
            }.onSuccess {
                _uiState.update { it.copy(actionError = null, actionMessage = "Счёт переименован") }
            }.onFailure { e ->
                _uiState.update { it.copy(actionError = e.message ?: "Ошибка переименования") }
            }
        }
    }

    fun toggleAccountHidden(accountId: String, hidden: Boolean) {
        val gen = _uiState.value.snapshot?.dataset?.generation ?: return
        viewModelScope.launch {
            runCatching {
                repository.updateAccountDisplay(
                    commandId = "hide_acc_${UUID.randomUUID()}",
                    accountId = accountId,
                    hiddenOnHome = hidden,
                    expectedGeneration = gen,
                )
            }.onFailure { e ->
                _uiState.update { it.copy(actionError = e.message ?: "Ошибка обновления видимости") }
            }
        }
    }

    fun setPrimaryAccount(accountId: String?) {
        val gen = _uiState.value.snapshot?.dataset?.generation ?: return
        viewModelScope.launch {
            runCatching {
                repository.setPrimaryAccount(
                    commandId = "set_primary_${UUID.randomUUID()}",
                    accountId = accountId,
                    expectedGeneration = gen,
                )
            }.onSuccess {
                _uiState.update { it.copy(actionError = null, promptPrimaryAfterArchive = false) }
            }.onFailure { e ->
                _uiState.update { it.copy(actionError = e.message ?: "Ошибка выбора основного счёта") }
            }
        }
    }

    fun archiveOrDeleteAccount(accountId: String) {
        val snap = _uiState.value.snapshot ?: return
        val wasPrimary = snap.settings.primaryAccountId == accountId ||
            snap.accounts.any { it.id == accountId && it.isPrimary }
        val otherActiveExists = snap.accounts.any { !it.archived && it.id != accountId }
        viewModelScope.launch {
            runCatching {
                repository.archiveOrDeleteAccount(
                    commandId = "arch_acc_${UUID.randomUUID()}",
                    accountId = accountId,
                    expectedGeneration = snap.dataset.generation,
                )
            }.onSuccess { outcome ->
                val msg = if (outcome.resultId.startsWith("archived:")) "Счёт отправлен в архив" else "Счёт удалён"
                _uiState.update {
                    it.copy(
                        actionError = null,
                        actionMessage = msg,
                        promptPrimaryAfterArchive = wasPrimary && otherActiveExists,
                    )
                }
            }.onFailure { e ->
                _uiState.update { it.copy(actionError = e.message ?: "Ошибка архивации счёта") }
            }
        }
    }

    fun createCategory(name: String, kind: CategoryKind) {
        val snap = _uiState.value.snapshot ?: return
        val trimmed = name.trim()
        if (trimmed.isBlank()) {
            _uiState.update { it.copy(actionError = "Введите название категории") }
            return
        }
        val catId = "cat_${UUID.randomUUID()}"
        viewModelScope.launch {
            runCatching {
                repository.createCategory(
                    commandId = "create_cat_$catId",
                    category = Category(
                        id = catId,
                        name = trimmed,
                        kind = kind,
                        sortOrder = snap.categories.size,
                    ),
                    expectedGeneration = snap.dataset.generation,
                )
            }.onSuccess {
                _uiState.update { it.copy(actionError = null, actionMessage = "Категория «$trimmed» создана") }
            }.onFailure { e ->
                _uiState.update { it.copy(actionError = e.message ?: "Ошибка создания категории") }
            }
        }
    }

    fun renameCategory(categoryId: String, newName: String) {
        val gen = _uiState.value.snapshot?.dataset?.generation ?: return
        viewModelScope.launch {
            runCatching {
                repository.renameCategory(
                    commandId = "rename_cat_${UUID.randomUUID()}",
                    categoryId = categoryId,
                    newName = newName,
                    expectedGeneration = gen,
                )
            }.onSuccess {
                _uiState.update { it.copy(actionError = null, actionMessage = "Категория переименована") }
            }.onFailure { e ->
                _uiState.update { it.copy(actionError = e.message ?: "Ошибка переименования категории") }
            }
        }
    }

    fun archiveOrDeleteCategory(categoryId: String) {
        val gen = _uiState.value.snapshot?.dataset?.generation ?: return
        viewModelScope.launch {
            runCatching {
                repository.archiveOrDeleteCategory(
                    commandId = "arch_cat_${UUID.randomUUID()}",
                    categoryId = categoryId,
                    expectedGeneration = gen,
                )
            }.onSuccess { outcome ->
                val msg = if (outcome.resultId.startsWith("archived:")) "Категория в архиве" else "Категория удалена"
                _uiState.update { it.copy(actionError = null, actionMessage = msg) }
            }.onFailure { e ->
                _uiState.update { it.copy(actionError = e.message ?: "Ошибка удаления категории") }
            }
        }
    }

    fun createRefund(
        originalPurchaseId: String,
        amountRaw: String,
        occurredOn: LocalDate,
        note: String,
        expectedGeneration: Long? = null,
        expectedOriginalVersion: Long? = null,
    ) {
        val snap = _uiState.value.snapshot ?: return
        val amountMinor = when (val parsed = MoneyParser.parseTyiyn(amountRaw)) {
            is AmountParseResult.Valid -> parsed.minorUnits
            is AmountParseResult.Invalid -> {
                _uiState.update { it.copy(actionError = "Некорректная сумма возврата") }
                return
            }
        }
        val refundId = "op_ref_${UUID.randomUUID()}"
        val originalPosting = snap.postings.firstOrNull { it.operationId == originalPurchaseId }
        val accKind = snap.accounts.firstOrNull { it.id == originalPosting?.accountId }?.kind
        val isMbank = accKind == AccountKind.MBANK
        val targetGeneration = expectedGeneration ?: snap.dataset.generation
        viewModelScope.launch {
            runCatching {
                repository.recordRefund(
                    commandId = "cmd_ref_$refundId",
                    refundOperationId = refundId,
                    originalPurchaseId = originalPurchaseId,
                    amountMinor = amountMinor,
                    occurredOn = occurredOn,
                    note = note.trim(),
                    postedOn = if (isMbank) null else occurredOn,
                    status = if (isMbank) PostingStatus.PENDING else PostingStatus.POSTED,
                    expectedGeneration = targetGeneration,
                    expectedOriginalVersion = expectedOriginalVersion,
                )
            }.onSuccess {
                _uiState.update { it.copy(actionError = null, actionMessage = "Возврат добавлен") }
            }.onFailure { e ->
                val msg = sanitizeRefundErrorMessage(e, hideBalances = _uiState.value.hideBalances)
                _uiState.update { it.copy(actionError = msg) }
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            runCatching { repository.updateViewSettings(themeMode = mode) }
                .onFailure { e -> _uiState.update { it.copy(actionError = e.message ?: "Ошибка сохранения темы") } }
        }
    }

    fun setRecentLimit(limit: Int) {
        viewModelScope.launch {
            runCatching { repository.updateViewSettings(recentLimit = limit) }
                .onFailure { e -> _uiState.update { it.copy(actionError = e.message ?: "Ошибка сохранения настроек") } }
        }
    }

    fun moveHomeSection(section: HomeSection, direction: Int) {
        val current = _uiState.value.settings.homeSectionOrder.toMutableList()
        val idx = current.indexOf(section)
        val target = idx + direction
        if (idx < 0 || target !in current.indices) return
        val item = current.removeAt(idx)
        current.add(target, item)
        viewModelScope.launch {
            runCatching { repository.updateViewSettings(homeSectionOrder = current) }
                .onFailure { e -> _uiState.update { it.copy(actionError = e.message ?: "Ошибка сохранения порядка") } }
        }
    }

    fun reorderHomeSections(fromIndex: Int, toIndex: Int) {
        val current = _uiState.value.settings.homeSectionOrder.toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        val item = current.removeAt(fromIndex)
        current.add(toIndex, item)
        viewModelScope.launch {
            runCatching { repository.updateViewSettings(homeSectionOrder = current) }
                .onFailure { e -> _uiState.update { it.copy(actionError = e.message ?: "Ошибка сохранения порядка") } }
        }
    }

    fun resetHomeView() {
        viewModelScope.launch {
            runCatching { repository.resetHomeViewSettings() }
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            homeAccountFilterId = null,
                            actionMessage = "Вид «Главной» сброшен (журнал не изменён)",
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.update { it.copy(actionError = e.message ?: "Ошибка сброса вида") }
                }
        }
    }

    companion object {
        internal fun sanitizeRefundErrorMessage(e: Throwable, hideBalances: Boolean): String {
            if (e !is LedgerDomainException) return "Не удалось добавить возврат"
            val raw = e.message.orEmpty()
            if (raw.contains("Сумма возвратов", ignoreCase = true) && raw.contains("превышает", ignoreCase = true)) {
                return "Сумма возвратов превышает сумму покупки"
            }
            if (hideBalances && raw.any { it.isDigit() }) {
                return "Не удалось оформить возврат"
            }
            return raw.ifBlank { "Не удалось добавить возврат" }
        }
        fun computeHomeSummary(state: SakutaUiState): HomeUiSummary? {
            val snap = state.snapshot ?: return null
            val activeAccounts = snap.accounts.filter { !it.archived }
            val accountsById = snap.accounts.associateBy { it.id }
            val opsById = snap.operations.associateBy { it.id }
            val categoriesById = snap.categories.associateBy { it.id }
            val postingsByOp = snap.postings.groupBy { it.operationId }

            val filterSet = state.homeAccountFilterId?.let { setOf(it) }
            val targetAccounts = if (filterSet != null) {
                activeAccounts.filter { it.id in filterSet }
            } else {
                activeAccounts
            }

            var hasIncomplete = false
            var hiddenCount = 0
            var hiddenBalance = 0L
            val accountBalances = activeAccounts.map { acc ->
                val bal = LedgerCalculator.accountBalanceThroughOrNull(
                    account = acc,
                    operationsById = opsById,
                    postings = snap.postings,
                    throughDate = state.homeDate,
                    usePostedDate = false,
                )
                if (acc in targetAccounts && bal == null) {
                    hasIncomplete = true
                }
                if (filterSet == null && acc.hiddenOnHome) {
                    hiddenCount++
                    if (bal != null) hiddenBalance = CheckedMoneyMath.addExact(hiddenBalance, bal)
                }
                val latestRec = snap.reconciliations.firstOrNull { it.accountId == acc.id }
                AccountBalanceUi(acc, bal, latestRec)
            }

            // Hidden accounts STAY in the total when filter is "All" (AGENTS.md §5, T13).
            val totalBalance = LedgerCalculator.totalBalanceThrough(
                accounts = targetAccounts,
                operationsById = opsById,
                postings = snap.postings,
                throughDate = state.homeDate,
                usePostedDate = false,
            )

            val ym = state.homeSummaryMonth
            val monthSummary = LedgerCalculator.periodSummary(
                accountsById = accountsById,
                operationsById = opsById,
                postings = snap.postings,
                fromDate = ym.atDay(1),
                toDate = ym.atEndOfMonth(),
                accountIdsFilter = filterSet,
            )

            val recentOps = snap.operations
                .asSequence()
                .filter { !it.cancelled }
                .filter { op ->
                    val opPostings = postingsByOp[op.id].orEmpty()
                    filterSet == null || opPostings.any { it.accountId in filterSet }
                }
                .take(snap.settings.recentLimit)
                .map { op ->
                    toOperationRowUi(op, postingsByOp[op.id].orEmpty(), accountsById, categoriesById, opsById, state.homeAccountFilterId)
                }
                .toList()

            // A manual balance check is not a bank statement. Exclude archived
            // accounts from this card just as we do from the balance above it.
            val latestRec = snap.reconciliations.firstOrNull {
                it.balanceSource == BalanceSource.STATEMENT &&
                    accountsById[it.accountId]?.archived == false &&
                    (filterSet == null || it.accountId in filterSet)
            }

            return HomeUiSummary(
                totalBalanceMinor = totalBalance,
                hasIncompleteHistory = hasIncomplete,
                hiddenAccountsCount = hiddenCount,
                hiddenBalanceMinor = hiddenBalance,
                monthSummary = monthSummary,
                accountBalances = accountBalances,
                recentOperations = recentOps,
                latestReconciliation = latestRec,
            )
        }

        fun computeHistoryRows(state: SakutaUiState): List<OperationRowUi> {
            val snap = state.snapshot ?: return emptyList()
            val filter = state.historyFilter
            val accountsById = snap.accounts.associateBy { it.id }
            val categoriesById = snap.categories.associateBy { it.id }
            val opsById = snap.operations.associateBy { it.id }
            val postingsByOp = snap.postings.groupBy { it.operationId }
            val query = filter.searchQuery.trim().lowercase()

            return snap.operations
                .asSequence()
                .filter { filter.includeCancelled || !it.cancelled }
                .filter { op -> filter.kinds.isEmpty() || op.kind in filter.kinds }
                .filter { op -> filter.periodStart == null || op.occurredOn >= filter.periodStart }
                .filter { op -> filter.periodEnd == null || op.occurredOn <= filter.periodEnd }
                .filter { op ->
                    val effectiveCatId = effectiveCategoryId(op, opsById)
                    when (val cf = filter.categoryFilter) {
                        CategoryFilter.All -> true
                        CategoryFilter.Uncategorized -> effectiveCatId == null
                        is CategoryFilter.ById -> effectiveCatId == cf.categoryId
                    }
                }
                .filter { op ->
                    if (filter.accountId == null) return@filter true
                    postingsByOp[op.id].orEmpty().any { it.accountId == filter.accountId }
                }
                .map { op ->
                    toOperationRowUi(op, postingsByOp[op.id].orEmpty(), accountsById, categoriesById, opsById, filter.accountId)
                }
                .filter { row ->
                    if (query.isEmpty()) return@filter true
                    row.operation.note.lowercase().contains(query) ||
                        (row.categoryName?.lowercase()?.contains(query) == true) ||
                        row.accountLabel.lowercase().contains(query)
                }
                .toList()
        }

        private fun effectiveCategoryId(op: Operation, opsById: Map<String, Operation>): String? =
            if (op.kind == OperationKind.REFUND && op.originalId != null && opsById.containsKey(op.originalId)) {
                opsById.getValue(op.originalId).categoryId
            } else {
                op.categoryId
            }

        private fun toOperationRowUi(
            op: Operation,
            postings: List<Posting>,
            accountsById: Map<String, Account>,
            categoriesById: Map<String, Category>,
            opsById: Map<String, Operation>,
            scopedAccountId: String?,
        ): OperationRowUi {
            val categoryName = effectiveCategoryId(op, opsById)?.let { categoriesById[it]?.name }
            val accountLabel = when (op.kind) {
                OperationKind.TRANSFER -> {
                    val outAcc = postings.firstOrNull { it.signedMinor < 0L }?.let { accountsById[it.accountId]?.name }
                    val inAcc = postings.firstOrNull { it.signedMinor > 0L }?.let { accountsById[it.accountId]?.name }
                    "${outAcc ?: "?"} → ${inAcc ?: "?"}"
                }
                else -> postings.firstOrNull()?.let { accountsById[it.accountId]?.name } ?: "—"
            }
            val (primaryAmount, isNeutralTransfer) = when (op.kind) {
                OperationKind.TRANSFER -> {
                    if (scopedAccountId != null) {
                        (postings.firstOrNull { it.accountId == scopedAccountId }?.signedMinor ?: 0L) to false
                    } else {
                        (postings.firstOrNull { it.signedMinor > 0L }?.signedMinor ?: 0L) to true
                    }
                }
                else -> (postings.firstOrNull()?.signedMinor ?: 0L) to false
            }
            return OperationRowUi(
                operation = op,
                postings = postings,
                primaryAmountMinor = primaryAmount,
                isNeutralTransfer = isNeutralTransfer,
                accountLabel = accountLabel,
                categoryName = categoryName,
            )
        }

        fun computeAnalyticsSummary(state: SakutaUiState): AnalyticsSummaryUi? {
            val snap = state.snapshot ?: return null
            val anchor = state.analyticsAnchorDate
            val (fromDate, toDate, label) = when (state.analyticsPeriod) {
                AnalyticsPeriod.WEEK -> {
                    val dow = anchor.dayOfWeek.value.toLong()
                    val start = anchor.minusDays(dow - 1L)
                    val end = start.plusDays(6L)
                    Triple(start, end, "${SakutaFormatters.formatShortDate(start)} – ${SakutaFormatters.formatShortDate(end)}")
                }
                AnalyticsPeriod.MONTH -> {
                    val ym = YearMonth.from(anchor)
                    Triple(ym.atDay(1), ym.atEndOfMonth(), SakutaFormatters.formatMonth(anchor))
                }
                AnalyticsPeriod.QUARTER -> {
                    val qStartMonth = ((anchor.monthValue - 1) / 3) * 3 + 1
                    val start = LocalDate.of(anchor.year, qStartMonth, 1)
                    val end = YearMonth.of(anchor.year, qStartMonth + 2).atEndOfMonth()
                    val qNum = (qStartMonth - 1) / 3 + 1
                    Triple(start, end, "$qNum кв. ${anchor.year}")
                }
                AnalyticsPeriod.YEAR -> {
                    Triple(LocalDate.of(anchor.year, 1, 1), LocalDate.of(anchor.year, 12, 31), "${anchor.year} год")
                }
            }

            val accountsById = snap.accounts.associateBy { it.id }
            val opsById = snap.operations.associateBy { it.id }
            val categoriesById = snap.categories.associateBy { it.id }
            val filteredAccount = state.homeAccountFilterId?.let { id ->
                snap.accounts.firstOrNull { it.id == id && !it.archived }
            }
            val filterSet = filteredAccount?.id?.let { setOf(it) }

            val periodSummary = LedgerCalculator.periodSummary(
                accountsById = accountsById,
                operationsById = opsById,
                postings = snap.postings,
                fromDate = fromDate,
                toDate = toDate,
                accountIdsFilter = filterSet,
            )

            val seenOpIds = HashSet<String>()
            var expenseCount = 0L
            var maxExpense = 0L
            for (posting in snap.postings) {
                if (posting.status == PostingStatus.CANCELLED) continue
                if (filterSet != null && posting.accountId !in filterSet) continue
                val acc = accountsById[posting.accountId] ?: continue
                val op = opsById[posting.operationId] ?: continue
                if (op.cancelled) continue
                if (op.occurredOn < acc.openingOn || op.occurredOn < fromDate || op.occurredOn > toDate) continue
                seenOpIds.add(op.id)
                if ((op.kind == OperationKind.EXPENSE || op.kind == OperationKind.FEE) && posting.signedMinor < 0L) {
                    val absVal = CheckedMoneyMath.negateExact(posting.signedMinor)
                    expenseCount++
                    if (absVal > maxExpense) maxExpense = absVal
                }
            }
            val opCount = seenOpIds.size
            val avgExpense = if (expenseCount > 0L) periodSummary.grossExpenseMinor / expenseCount else 0L

            val positiveTotalBig = periodSummary.categoryNetExpenses.values
                .filter { it > 0L }
                .fold(BigInteger.ZERO) { acc, v -> acc.add(BigInteger.valueOf(v)) }
            val breakdown = periodSummary.categoryNetExpenses.entries
                .sortedByDescending { it.value }
                .map { (catId, amount) ->
                    val name = catId?.let { categoriesById[it]?.name } ?: "Без категории"
                    val share = if (positiveTotalBig > BigInteger.ZERO && amount > 0L) {
                        BigInteger.valueOf(amount)
                            .multiply(BigInteger.valueOf(100L))
                            .divide(positiveTotalBig)
                            .toInt()
                            .coerceIn(0, 100)
                    } else {
                        0
                    }
                    CategoryBreakdownUi(
                        categoryId = catId,
                        name = name,
                        netExpenseMinor = amount,
                        sharePercent = share,
                    )
                }

            return AnalyticsSummaryUi(
                periodLabel = label,
                fromDate = fromDate,
                toDate = toDate,
                filteredAccountId = filteredAccount?.id,
                filteredAccountName = filteredAccount?.name,
                summary = periodSummary,
                operationCount = opCount,
                averageExpenseMinor = avgExpense,
                maxExpenseMinor = maxExpense,
                categories = breakdown,
            )
        }

        fun factory(
            repository: LedgerRepository,
            uiPreferences: UiPreferences = InMemoryUiPreferences(),
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SakutaViewModel(repository, uiPreferences) as T
            }
    }
}
