package dev.count.ledger.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.count.ledger.automation.AutomationAlertMode
import dev.count.ledger.automation.AutomationDebugLog
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.WeChatCaptureSnapshot
import dev.count.ledger.backup.LedgerWriteGate
import dev.count.ledger.core.Money
import dev.count.ledger.data.*
import dev.count.ledger.spreadsheet.ImportPlan
import dev.count.ledger.spreadsheet.RefundTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.YearMonth

data class FoundationState(
    val accounts: List<Account> = emptyList(),
    val categories: List<Category> = emptyList(),
    val hidden: Boolean = false,
    val loading: Boolean = true,
    val totals: Long? = 0L,
    val groupTotals: Map<String, Long>? = emptyMap(),
    val balances: Map<Long, Long?>? = emptyMap(),
    val balanceError: String? = null,
    val accountsWithEntries: Set<Long> = emptySet(),
    val homeBillCount: Int = 5,
    val frequentExpenseCategoryIds: List<Long> = emptyList(),
    val frequentIncomeCategoryIds: List<Long> = emptyList(),
    val pinnedExpenseCategoryIds: Set<Long> = emptySet(),
    val pinnedIncomeCategoryIds: Set<Long> = emptySet(),
    val pinnedHomeBudgetId: Long? = null,
    val showHomeBudget: Boolean = true,
    val weChatAutoRecordEnabled: Boolean = false,
    val weChatHistoryDetailEnabled: Boolean = true,
    val automationMasterEnabled: Boolean = false,
    val selectedAutomationPlatforms: Set<AutomationPlatform> = emptySet(),
    val enabledAutomationPlatforms: Set<AutomationPlatform> = emptySet(),
    val automationAlertMode: AutomationAlertMode = AutomationAlertMode.OVERLAY,
    val tags: List<Tag> = emptyList(),
    val automationMemoryEnabled: Boolean = true,
    val builtinCategoryLexiconEnabled: Boolean = true,
    val autoChannelTagEnabled: Boolean = true,
    val categoryAccountPreferences: Map<Long, Long> = emptyMap(),
)

private data class AutomationUiSettingsSnapshot(
    val masterEnabled: Boolean,
    val selectedPlatforms: Set<AutomationPlatform>,
    val enabledPlatforms: Set<AutomationPlatform>,
    val historyDetailEnabled: Boolean,
    val alertMode: AutomationAlertMode,
    val memoryEnabled: Boolean,
    val builtinLexiconEnabled: Boolean,
    val autoChannelTagEnabled: Boolean,
)
enum class StatisticsGranularity {
    MONTH,
    YEAR,
}

data class BudgetReport(val values: List<BudgetProgress> = emptyList(), val error: String? = null, val loaded: Boolean = false)
data class BudgetPeriodsReport(val values: List<BudgetPeriod> = emptyList(), val error: String? = null)
data class StatisticsReport(
    val month: YearMonth? = null,
    val value: StatisticsSummary? = null,
    val error: String? = null,
    val period: StatisticsPeriod? = month?.let(StatisticsPeriod::Month),
)
data class StatisticsTrendReport(val endMonth: YearMonth? = null,
    val value: StatisticsTrend? = null, val error: String? = null)
data class StatisticsSixMonthTrendReport(
    val endMonth: YearMonth? = null,
    val value: StatisticsSixMonthTrend? = null,
    val error: String? = null,
    val period: StatisticsPeriod? = endMonth?.let(StatisticsPeriod::Month),
)
data class CategoryTrendReport(
    val endMonth: YearMonth? = null,
    val rootCategoryId: Long? = null,
    val loaded: Boolean = false,
    val value: CategorySixMonthTrend? = null,
    val error: String? = null,
    val period: StatisticsPeriod? = endMonth?.let(StatisticsPeriod::Month),
)
data class ExpenseCategoryDetailReport(
    val month: YearMonth? = null,
    val rootCategoryId: Long? = null,
    val loaded: Boolean = false,
    val details: MonthStatisticDetails? = null,
    val trend: CategorySixMonthTrend? = null,
    val error: String? = null,
    val period: StatisticsPeriod? = month?.let(StatisticsPeriod::Month),
)
data class MonthDetailsReport(
    val month: YearMonth? = null,
    val value: MonthStatisticDetails? = null,
    val error: String? = null,
    val period: StatisticsPeriod? = month?.let(StatisticsPeriod::Month),
)
data class HomeMonthlyReport(val month: YearMonth? = null,
    val value: MonthlyOverview? = null, val error: String? = null)
@OptIn(ExperimentalCoroutinesApi::class)
class FoundationViewModel(
    internal val repository: FoundationRepository,
    private val writeGate: LedgerWriteGate? = null,
) : ViewModel() {
    private val _ready = MutableStateFlow(false)
    val ready = _ready.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val budget = repository.budget
    val budgetToday = budget.today
    val homeMonth = budgetToday.map(YearMonth::from)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), YearMonth.from(budgetToday.value))
    val homeOverview = homeMonth
        .flatMapLatest { month -> repository.statistics.monthlyOverview(month)
            .map { HomeMonthlyReport(month, it) }
            .retryWhen { error, _ ->
                emit(HomeMonthlyReport(month, error = if (error is ArithmeticException) "概览金额超出整数范围" else
                    error.message ?: "概览读取失败"))
                kotlinx.coroutines.delay(5000)
                true
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeMonthlyReport())
    private val _statisticsGranularity = MutableStateFlow(StatisticsGranularity.MONTH)
    private val selectedStatisticsMonth = MutableStateFlow<YearMonth?>(null)
    private val selectedStatisticsYear = MutableStateFlow<Int?>(null)
    val statisticsMonth = combine(selectedStatisticsMonth, budgetToday) { selected, day -> selected ?: YearMonth.from(day) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), YearMonth.from(budgetToday.value))
    val statisticsPeriod = combine(
        _statisticsGranularity,
        statisticsMonth,
        selectedStatisticsYear,
    ) { granularity, month, selectedYear ->
        when (granularity) {
            StatisticsGranularity.MONTH -> StatisticsPeriod.Month(month)
            StatisticsGranularity.YEAR -> StatisticsPeriod.Year(selectedYear ?: month.year)
        }
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        StatisticsPeriod.Month(YearMonth.from(budgetToday.value)),
    )
    val statisticsReport = statisticsPeriod
        .flatMapLatest { period -> statisticsSummaryFor(period) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), StatisticsReport())
    val statisticsTrend = statisticsMonth
        .flatMapLatest { month -> repository.statistics.trend(month)
            .map { StatisticsTrendReport(month, it) }
            .retryWhen { error, _ ->
                emit(StatisticsTrendReport(month, error = if (error is ArithmeticException) "趋势金额超出整数范围" else
                    error.message ?: "趋势读取失败"))
                kotlinx.coroutines.delay(5000)
                true
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), StatisticsTrendReport())
    val statisticsSixMonthTrend = statisticsPeriod
        .flatMapLatest { period -> periodTrendFor(period) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), StatisticsSixMonthTrendReport())

    private fun statisticsAnchorMonth(period: StatisticsPeriod): YearMonth = when (period) {
        is StatisticsPeriod.Month -> period.yearMonth
        is StatisticsPeriod.Year -> YearMonth.of(period.year, 12)
    }

    private fun currentStatisticsMonth(): YearMonth =
        selectedStatisticsMonth.value ?: YearMonth.from(budgetToday.value)

    fun statisticsSummaryFor(month: YearMonth): Flow<StatisticsReport> =
        statisticsSummaryFor(StatisticsPeriod.Month(month))

    fun statisticsSummaryFor(period: StatisticsPeriod): Flow<StatisticsReport> {
        val anchor = statisticsAnchorMonth(period)
        return repository.statistics.summary(period)
            .map { StatisticsReport(anchor, value = it, period = period) }
            .retryWhen { error, _ ->
                emit(
                    StatisticsReport(
                        month = anchor,
                        error = if (error is ArithmeticException) "统计金额超出整数范围" else error.message ?: "统计读取失败",
                        period = period,
                    ),
                )
                kotlinx.coroutines.delay(5000)
                true
            }
    }

    fun sixMonthTrendFor(endMonth: YearMonth): Flow<StatisticsSixMonthTrendReport> =
        periodTrendFor(StatisticsPeriod.Month(endMonth))

    fun periodTrendFor(period: StatisticsPeriod): Flow<StatisticsSixMonthTrendReport> {
        val anchor = statisticsAnchorMonth(period)
        return repository.statistics.periodTrend(period)
            .map { StatisticsSixMonthTrendReport(anchor, value = it, period = period) }
            .retryWhen { error, _ ->
                emit(
                    StatisticsSixMonthTrendReport(
                        endMonth = anchor,
                        error = if (error is ArithmeticException) "趋势金额超出整数范围" else error.message ?: "趋势读取失败",
                        period = period,
                    ),
                )
                kotlinx.coroutines.delay(5000)
                true
            }
    }

    fun expenseCategoryDetailFor(endMonth: YearMonth, rootCategoryId: Long?): Flow<ExpenseCategoryDetailReport> =
        expenseCategoryDetailFor(StatisticsPeriod.Month(endMonth), rootCategoryId)

    fun expenseCategoryDetailFor(period: StatisticsPeriod, rootCategoryId: Long?): Flow<ExpenseCategoryDetailReport> {
        val anchor = statisticsAnchorMonth(period)
        return repository.statistics.expenseCategoryDetail(period, rootCategoryId)
            .map { snapshot ->
                ExpenseCategoryDetailReport(
                    month = anchor,
                    rootCategoryId = rootCategoryId,
                    loaded = true,
                    details = snapshot.details,
                    trend = snapshot.trend,
                    period = period,
                )
            }
            .retryWhen { error, _ ->
                emit(
                    ExpenseCategoryDetailReport(
                        month = anchor,
                        rootCategoryId = rootCategoryId,
                        loaded = true,
                        error = if (error is ArithmeticException) "明细金额超出整数范围" else error.message ?: "明细读取失败",
                        period = period,
                    ),
                )
                kotlinx.coroutines.delay(5000)
                true
            }
    }

    fun monthDetailsFor(month: YearMonth): Flow<MonthDetailsReport> =
        periodDetailsFor(StatisticsPeriod.Month(month))

    fun periodDetailsFor(period: StatisticsPeriod): Flow<MonthDetailsReport> {
        val anchor = statisticsAnchorMonth(period)
        return repository.statistics.periodDetails(period)
            .map { MonthDetailsReport(anchor, value = it, period = period) }
            .retryWhen { error, _ ->
                emit(
                    MonthDetailsReport(
                        month = anchor,
                        error = if (error is ArithmeticException) "明细金额超出整数范围" else error.message ?: "明细读取失败",
                        period = period,
                    ),
                )
                kotlinx.coroutines.delay(5000)
                true
            }
    }

    fun setStatisticsGranularity(granularity: StatisticsGranularity) {
        if (granularity == StatisticsGranularity.YEAR && selectedStatisticsYear.value == null) {
            selectedStatisticsYear.value = currentStatisticsMonth().year
        }
        _statisticsGranularity.value = granularity
    }

    fun selectStatisticsPeriod(period: StatisticsPeriod) {
        when (period) {
            is StatisticsPeriod.Month -> {
                selectedStatisticsMonth.value = period.yearMonth
                _statisticsGranularity.value = StatisticsGranularity.MONTH
            }
            is StatisticsPeriod.Year -> {
                selectedStatisticsYear.value = period.year
                _statisticsGranularity.value = StatisticsGranularity.YEAR
            }
        }
    }

    fun selectStatisticsMonth(month: YearMonth) {
        selectStatisticsPeriod(StatisticsPeriod.Month(month))
    }
    fun toggleCategoryPinned(direction: String, categoryId: Long) = action {
        repository.toggleCategoryPinned(direction, categoryId)
    }
    val budgetPlans = budget.plans.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val budgetPeriods = budget.periods.map { BudgetPeriodsReport(it.map { period -> period.checked() }) }
        .retryWhen { error, _ ->
            emit(BudgetPeriodsReport(error = error.message ?: "预算期间读取失败"))
            kotlinx.coroutines.delay(5000)
            true
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BudgetPeriodsReport())
    val budgetProgress = budget.progress.map { BudgetReport(it, loaded = true) }
        .retryWhen { error, _ ->
            emit(BudgetReport(error = if (error is ArithmeticException) "预算金额超出整数范围" else
                error.message ?: "预算读取失败", loaded = true))
            kotlinx.coroutines.delay(5000)
            true
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BudgetReport())
    fun refreshBudget() { viewModelScope.launch {
        if (writeGate != null && !writeGate.tryEnterWrite()) return@launch
        try { budget.ensureMonthlyPeriods(java.time.LocalDate.now()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { _error.value = error.message ?: "预算刷新失败" }
        finally { writeGate?.exitWrite() }
    } }
    fun saveBudget(original: BudgetPlan?, name: String, scope: String, categoryId: Long?,
                   cycle: String, start: java.time.LocalDate, end: java.time.LocalDate, amount: String,
                   onError: (String) -> Unit, done: () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                if (writeGate != null) {
                    writeGate.withWriteAccess { budget.save(original, name, scope, categoryId, cycle, start, end, amount) }
                } else {
                    budget.save(original, name, scope, categoryId, cycle, start, end, amount)
                }
                done()
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { onError(failure.message ?: "预算保存失败") }
            finally { _busy.value = false }
        }
    }
    fun archiveBudget(plan: BudgetPlan, archived: Boolean, done: () -> Unit = {}) = action(done) {
        budget.archive(plan, archived)
    }
    fun restoreArchivedBudget(plan: BudgetPlan, restoreHomePin: Boolean, done: () -> Unit = {}) = action(done) {
        budget.archive(plan, false)
        if (restoreHomePin) repository.togglePinnedHomeBudget(plan.id)
    }
    fun togglePinnedHomeBudget(planId: Long) = action { repository.togglePinnedHomeBudget(planId) }
    private val historyLimits = mutableMapOf<Long?, MutableStateFlow<Int>>()
    private val historyFlows = mutableMapOf<Long?, StateFlow<List<LedgerEntrySummary>>>()
    private val accountHistoryFlows = mutableMapOf<Long, StateFlow<AccountHistoryResult>>()
    private val historyScroll = mutableMapOf<Long?, Pair<Int, Int>>()
    fun historyLimit(accountId: Long?): StateFlow<Int> = historyLimits.getOrPut(accountId) { MutableStateFlow(50) }
    fun history(accountId: Long?): StateFlow<List<LedgerEntrySummary>> = historyFlows.getOrPut(accountId) {
        // The home card already has the first rows of the unfiltered history during expansion.
        val initialRows = if (accountId == null) recentTransactions.value else emptyList()
        historyLimit(accountId).flatMapLatest { limit -> repository.ledger.entrySummaries(accountId, limit + 1) }
            .catch { error -> _error.value = error.message ?: "历史账单读取失败"; emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initialRows)
    }
    fun accountHistory(accountId: Long): StateFlow<AccountHistoryResult> = accountHistoryFlows.getOrPut(accountId) {
        repository.ledger.accountHistory(accountId)
            .catch { error -> emit(AccountHistoryResult(error = error.message ?: "账户流水读取失败")) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AccountHistoryResult())
    }
    fun historyScroll(accountId: Long?): Pair<Int, Int> = historyScroll[accountId] ?: (0 to 0)
    fun saveHistoryScroll(accountId: Long?, index: Int, offset: Int) { historyScroll[accountId] = index to offset }
    val recentTransactions = repository.homeBillCount.flatMapLatest { repository.ledger.entrySummaries(null, it) }
        .catch { error -> _error.value = error.message ?: "最近账单读取失败"; emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val transferSummaries = repository.ledger.transferSummaries.catch { error ->
        _error.value = error.message ?: "转账账户读取失败"
        emit(emptyMap())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val trash = repository.ledger.trash.catch { error ->
        _error.value = error.message ?: "回收站读取失败"
        emit(emptyList())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val recurringRules = repository.recurringRules.catch { failure ->
        _error.value = failure.message ?: "周期规则读取失败"
    }

    val recurringRows = repository.recurring.rows.catch { failure ->
        _error.value = failure.message ?: "周期记录读取失败"
    }

    fun saveRecurringRule(rule: RecurringRule, done: () -> Unit = {}) =
        action({ checkRecurring(); done() }) { repository.saveRecurringRule(rule) }

    fun checkRecurring() {
        viewModelScope.launch {
            try {
                if (writeGate == null) repository.recurring.checkDue()
                else writeGate.withWriteAccess { repository.recurring.checkDue() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _error.value = "周期记账检查未完成，稍后会重试"
            }
        }
    }

    val classificationRules: StateFlow<List<ClassificationRule>> = repository.memoryRules.classificationRules
        .catch { failure ->
            _error.value = failure.message ?: "分类记忆规则读取失败"
            emit(emptyList())
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val categoryAccountPreferenceList: StateFlow<List<CategoryAccountPreference>> =
        repository.memoryRules.categoryAccountPreferences
            .catch { failure ->
                _error.value = failure.message ?: "常用账户记忆读取失败"
                emit(emptyList())
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val state = combine(
        repository.ledger.accountBalances,
        combine(
            repository.categories,
            repository.tags,
            repository.memoryRules.categoryAccountSuggestions,
        ) { categories, tags, prefs -> Triple(categories, tags, prefs) },
        combine(
            combine(
                combine(repository.amountsHidden, repository.homeBillCount, repository.showHomeBudget) { hidden, count, showBudget ->
                    Triple(hidden, count, showBudget)
                },
                combine(
                    combine(
                        repository.automationMasterEnabled,
                        repository.selectedAutomationPlatforms,
                        repository.enabledAutomationPlatforms,
                    ) { master, selected, enabled -> Triple(master, selected, enabled) },
                    repository.weChatHistoryDetailEnabled,
                    repository.automationAlertMode,
                    combine(
                        repository.automationMemoryEnabled,
                        repository.builtinCategoryLexiconEnabled,
                    ) { mem, lex -> mem to lex },
                    repository.autoChannelTagEnabled,
                ) { platformTriple, history, alertMode, memoryPair, autoChannelTag ->
                    AutomationUiSettingsSnapshot(
                        masterEnabled = platformTriple.first,
                        selectedPlatforms = platformTriple.second,
                        enabledPlatforms = platformTriple.third,
                        historyDetailEnabled = history,
                        alertMode = alertMode,
                        memoryEnabled = memoryPair.first,
                        builtinLexiconEnabled = memoryPair.second,
                        autoChannelTagEnabled = autoChannelTag,
                    )
                },
            ) { display, automation -> display to automation },
            combine(
                combine(repository.frequentExpenseCategories, repository.frequentIncomeCategories) { expense, income -> expense to income },
                combine(repository.pinnedExpenseCategories, repository.pinnedIncomeCategories) { expense, income -> expense to income },
            ) { frequent, pinned -> frequent to pinned },
            repository.pinnedHomeBudgetId,
        ) { preferences, categoryState, pinnedHomeBudgetId -> Triple(preferences, categoryState, pinnedHomeBudgetId) },
        ready,
    ) { balances, categoriesTagsPrefs, combined, initialized ->
        val categories = categoriesTagsPrefs.first
        val tags = categoriesTagsPrefs.second
        val rawPreferences = categoriesTagsPrefs.third
        val display = combined.first.first
        val automation = combined.first.second
        val frequent = combined.second.first
        val pinned = combined.second.second
        val pinnedHomeBudgetId = combined.third
        val accounts = balances.accounts
        val totals = try {
            balances.amounts?.let { amounts ->
                accountTotal(accounts, amounts) to accounts.groupBy { it.accountType }.mapValues { accountTotal(it.value, amounts) }
            }
        } catch (_: ArithmeticException) { null }
          catch (_: IllegalArgumentException) { null }
        val activeAssetAccountIds = accounts
            .filter { !it.archived && it.nature == "ASSET" }
            .mapTo(HashSet()) { it.id }
        val selectableCategoryIds = MemoryRuleMatcher.buildSelectableCategoryIds(categories, "EXPENSE") +
            MemoryRuleMatcher.buildSelectableCategoryIds(categories, "INCOME")
        val resolvedPreferences = if (activeAssetAccountIds.isEmpty()) {
            emptyMap()
        } else {
            rawPreferences
                .filter { (categoryId, accountId) ->
                    categoryId in selectableCategoryIds && accountId in activeAssetAccountIds
                }
        }
        val enabledPlatforms = automation.enabledPlatforms
        FoundationState(
            accounts = accounts,
            categories = categories,
            hidden = display.first,
            loading = !initialized,
            totals = totals?.first,
            groupTotals = totals?.second,
            balances = balances.amounts,
            balanceError = balances.error,
            accountsWithEntries = balances.accountsWithEntries,
            homeBillCount = display.second,
            frequentExpenseCategoryIds = frequent.first,
            frequentIncomeCategoryIds = frequent.second,
            pinnedExpenseCategoryIds = pinned.first,
            pinnedIncomeCategoryIds = pinned.second,
            pinnedHomeBudgetId = pinnedHomeBudgetId,
            showHomeBudget = display.third,
            weChatAutoRecordEnabled = AutomationPlatform.WECHAT in enabledPlatforms,
            weChatHistoryDetailEnabled = automation.historyDetailEnabled,
            automationMasterEnabled = automation.masterEnabled,
            selectedAutomationPlatforms = automation.selectedPlatforms,
            enabledAutomationPlatforms = enabledPlatforms,
            automationAlertMode = automation.alertMode,
            tags = tags,
            automationMemoryEnabled = automation.memoryEnabled,
            builtinCategoryLexiconEnabled = automation.builtinLexiconEnabled,
            autoChannelTagEnabled = automation.autoChannelTagEnabled,
            categoryAccountPreferences = resolvedPreferences,
        )
    }.catch { error -> _error.value = error.message ?: "读取数据失败" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FoundationState())

    private val _searchFilter = MutableStateFlow(TransactionSearchFilter())
    val searchFilter: StateFlow<TransactionSearchFilter> = _searchFilter.asStateFlow()
    private val _searchLimit = MutableStateFlow(50)
    val searchLimit: StateFlow<Int> = _searchLimit.asStateFlow()
    private val _calendarFilter = MutableStateFlow(TransactionSearchFilter())
    val calendarFilter: StateFlow<TransactionSearchFilter> = _calendarFilter.asStateFlow()
    private val _activeImportPlan = MutableStateFlow<ImportPlan?>(null)
    val activeImportPlan: StateFlow<ImportPlan?> = _activeImportPlan.asStateFlow()
    private val _activeImportDbExpenses = MutableStateFlow<List<RefundTarget.ExistingExpense>>(emptyList())
    val activeImportDbExpenses: StateFlow<List<RefundTarget.ExistingExpense>> = _activeImportDbExpenses.asStateFlow()

    fun setActiveImportPlan(plan: ImportPlan, dbExpenses: List<RefundTarget.ExistingExpense>) {
        _activeImportDbExpenses.value = dbExpenses
        _activeImportPlan.value = plan
    }

    fun updateActiveImportPlan(plan: ImportPlan) {
        _activeImportPlan.value = plan
    }

    fun clearActiveImportPlan() {
        _activeImportPlan.value = null
        _activeImportDbExpenses.value = emptyList()
    }

    fun updateSearchFilter(transform: (TransactionSearchFilter) -> TransactionSearchFilter) {
        val next = transform(_searchFilter.value)
        if (next != _searchFilter.value) {
            _searchFilter.value = next
            _searchLimit.value = 50
            historyScroll[null] = 0 to 0
        }
    }

    fun resetSearchFilter() {
        _searchFilter.value = TransactionSearchFilter()
        _searchLimit.value = 50
        historyScroll[null] = 0 to 0
    }

    fun updateCalendarFilter(transform: (TransactionSearchFilter) -> TransactionSearchFilter) {
        _calendarFilter.value = transform(_calendarFilter.value)
            .copy(datePreset = SearchDatePreset.ALL, customStartDate = null, customEndDate = null)
    }

    fun resetCalendarFilter() {
        _calendarFilter.value = TransactionSearchFilter()
    }

    fun loadMoreSearchResults(totalMatched: Int) {
        if (totalMatched > _searchLimit.value) {
            _searchLimit.value += 50
        }
    }

    val liveReceiptIncomes = repository.ledger.liveReceiptIncomes.catch { failure ->
        _error.value = failure.message ?: "收入归类读取失败"
        emit(emptyMap())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val incomeContributions: StateFlow<Map<Long, Pair<Long, String?>>> = combine(
        liveReceiptIncomes,
        repository.categories,
    ) { incomes, categories ->
        val categoryNames = categories.associate { it.id to it.name }
        incomes.mapValues { (_, income) -> income.amountMinor to categoryNames[income.categoryId] }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    internal val allLedgerDailySummaries: StateFlow<Map<java.time.LocalDate, DailyLedgerSummary>> = combine(
        repository.ledger.allSearchableRecords,
        repository.ledger.returnedExpenses,
        incomeContributions,
    ) { records, returned, incomes ->
        summarizeDailyEntries(
            entries = records.map { it.summary },
            returnedExpenses = returned,
            incomeContributions = incomes,
        )
    }.catch { emit(emptyMap()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    internal fun calendarMonthFor(month: YearMonth, filter: TransactionSearchFilter): Flow<CalendarMonthSnapshot> = combine(
        repository.ledger.allSearchableRecords,
        repository.categories,
        repository.ledger.returnedExpenses,
        combine(liveReceiptIncomes, incomeContributions) { raw, contrib -> raw to contrib },
        budgetToday,
    ) { records, categories, returned, incomes, today ->
        val effectiveFilter = filter.copy(datePreset = SearchDatePreset.ALL, customStartDate = null, customEndDate = null)
        val entries = if (effectiveFilter.isActive(amountsHidden = false)) {
            filterAndSummarizeTransactions(
                records = records,
                filter = effectiveFilter,
                categories = categories,
                returnedExpenses = returned,
                receiptIncomes = incomes.first,
                today = today,
                amountsHidden = false,
            ).entries
        } else {
            records.map { it.summary }
        }
        buildCalendarMonthSnapshot(
            month = month,
            entries = entries,
            returnedExpenses = returned,
            incomeContributions = incomes.second,
        )
    }

    val searchResult: StateFlow<TransactionSearchResult> = combine(
        repository.ledger.allSearchableRecords,
        _searchFilter,
        combine(
            repository.categories,
            repository.ledger.returnedExpenses,
            liveReceiptIncomes,
        ) { categories, returned, incomes -> Triple(categories, returned, incomes) },
        combine(budgetToday, repository.amountsHidden) { today, hidden -> today to hidden },
    ) { records, filter, meta, display ->
        filterAndSummarizeTransactions(
            records = records,
            filter = filter,
            categories = meta.first,
            returnedExpenses = meta.second,
            receiptIncomes = meta.third,
            today = display.first,
            amountsHidden = false,
        )
    }.catch { failure ->
        emit(TransactionSearchResult(error = failure.message ?: "搜索账单失败"))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TransactionSearchResult())

    val recentBackups: StateFlow<List<BackupMetadata>> = repository.observeRecentBackups(20)
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init { initialize() }
    fun initialize() = action(requiresWrite = false) {
        _error.value = null
        repository.openLedger()
        _ready.value = true
    }
    fun clearError() { _error.value = null }

    fun action(onSuccess: () -> Unit = {}, requiresWrite: Boolean = true, work: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                if (requiresWrite && writeGate != null) {
                    writeGate.withWriteAccess { work() }
                } else {
                    work()
                }
                onSuccess()
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                _error.value = when (error) {
                    is ArithmeticException -> "金额计算超出整数范围，操作未保存"
                    is android.database.sqlite.SQLiteConstraintException -> "数据不符合约束，请检查账户或分类层级"
                    else -> error.message ?: "操作失败，请重试"
                }
            } finally { _busy.value = false }
        }
    }

    fun saveAccount(original: Account?, name: String, type: String, amount: String,
                    date: String, icon: String?, sort: Int, preserveOpening: Boolean = false,
                    onSavedId: ((Long) -> Unit)? = null,
                    done: () -> Unit) {
        var savedId: Long? = null
        action(onSuccess = {
            savedId?.let { id -> onSavedId?.invoke(id) }
            done()
        }) {
            savedId = repository.saveAccount(original, name, type, amount, date, icon, sort, preserveOpening)
        }
    }
    suspend fun categoryDirectionLockReason(categoryId: Long): String? =
        repository.categoryDirectionLockReason(categoryId)

    fun saveCategory(original: Category?, name: String, direction: String, parent: Long?,
                     icon: String?, sort: Int, done: () -> Unit) = action(done) {
        repository.saveCategory(original, name, direction, parent, icon, sort)
    }
    fun archive(value: Account, done: () -> Unit) = action(done) { repository.setAccountArchived(value, !value.archived) }
    fun archive(value: Category, done: () -> Unit) = action(done) { repository.setCategoryArchived(value, !value.archived) }
    fun toggleHidden(hidden: Boolean) = action { repository.setAmountsHidden(hidden) }
    fun setHomeBillCount(count: Int) = action { repository.setHomeBillCount(count) }
    fun setShowHomeBudget(enabled: Boolean) = action { repository.setShowHomeBudget(enabled) }
    fun setAutomationMasterEnabled(enabled: Boolean) = action {
        repository.setAutomationMasterEnabled(enabled)
    }
    fun setPlatformAutoRecordEnabled(platform: AutomationPlatform, enabled: Boolean) = action {
        repository.setPlatformAutoRecordEnabled(platform, enabled)
    }
    fun setWeChatAutoRecordEnabled(enabled: Boolean) = setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, enabled)
    fun setWeChatHistoryDetailEnabled(enabled: Boolean) = action { repository.setWeChatHistoryDetailEnabled(enabled) }
    fun setAutomationAlertMode(mode: AutomationAlertMode) = action { repository.setAutomationAlertMode(mode) }
    val habitSettings = repository.memoryRules.habitSettings

    fun setHabitCategoryRecommendations(enabled: Boolean) = action {
        repository.memoryRules.updateHabitSettings { it.copy(categories = enabled) }
    }

    fun setHabitAccountRecommendations(enabled: Boolean) = action {
        repository.memoryRules.updateHabitSettings { it.copy(accounts = enabled) }
    }

    fun setMerchantExcluded(merchant: String, excluded: Boolean, done: () -> Unit) = action(done) {
        repository.memoryRules.updateHabitSettings { settings ->
            settings.copy(excluded = if (excluded) settings.excluded + merchant else settings.excluded - merchant)
        }
    }

    fun forgetMerchantHabit(merchant: String, done: () -> Unit) = action(done) {
        repository.memoryRules.forgetMerchant(merchant)
    }

    suspend fun learnedHabits() = repository.memoryRules.learnedHabits()

    fun setAutomationMemoryEnabled(enabled: Boolean) = action { repository.setAutomationMemoryEnabled(enabled) }
    fun setBuiltinCategoryLexiconEnabled(enabled: Boolean) = action { repository.setBuiltinCategoryLexiconEnabled(enabled) }
    fun setAutoChannelTagEnabled(enabled: Boolean) = action { repository.setAutoChannelTagEnabled(enabled) }
    fun saveManualClassificationRule(
        editingId: Long?,
        direction: String,
        sourcePlatform: String?,
        matchType: String,
        matchPattern: String,
        categoryId: Long,
        recommendedNote: String?,
        onError: (String) -> Unit,
        done: () -> Unit,
    ) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                if (writeGate != null) {
                    writeGate.withWriteAccess {
                        repository.memoryRules.saveManualClassificationRule(
                            editingId = editingId,
                            direction = direction,
                            sourcePlatform = sourcePlatform,
                            matchType = matchType,
                            matchPattern = matchPattern,
                            categoryId = categoryId,
                            recommendedNote = recommendedNote,
                        )
                    }
                } else {
                    repository.memoryRules.saveManualClassificationRule(
                        editingId = editingId,
                        direction = direction,
                        sourcePlatform = sourcePlatform,
                        matchType = matchType,
                        matchPattern = matchPattern,
                        categoryId = categoryId,
                        recommendedNote = recommendedNote,
                    )
                }
                done()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onError(failure.message ?: "保存规则失败")
            } finally {
                _busy.value = false
            }
        }
    }
    fun deleteClassificationRule(id: Long, done: () -> Unit = {}) = action(done) {
        repository.memoryRules.deleteClassificationRule(id)
    }
    fun restoreClassificationRule(rule: ClassificationRule, done: () -> Unit = {}) = action(done) {
        repository.memoryRules.restoreClassificationRule(rule)
    }
    fun saveManualCategoryAccountPreference(
        categoryId: Long,
        accountId: Long,
        onError: (String) -> Unit,
        done: () -> Unit,
    ) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                if (writeGate != null) {
                    writeGate.withWriteAccess {
                        repository.memoryRules.saveManualCategoryAccountPreference(categoryId, accountId)
                    }
                } else {
                    repository.memoryRules.saveManualCategoryAccountPreference(categoryId, accountId)
                }
                done()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onError(failure.message ?: "保存常用账户失败")
            } finally {
                _busy.value = false
            }
        }
    }
    fun deleteCategoryAccountPreference(categoryId: Long, done: () -> Unit = {}) = action(done) {
        repository.memoryRules.deleteCategoryAccountPreference(categoryId)
    }
    fun restoreCategoryAccountPreference(preference: CategoryAccountPreference, done: () -> Unit = {}) = action(done) {
        repository.memoryRules.restoreCategoryAccountPreference(preference)
    }
    fun clearMemoryRules(includeManual: Boolean, done: () -> Unit = {}) = action(done) {
        repository.memoryRules.clearRules(includeManual)
    }
    fun debugSimulateHistoryDetail(onResult: (IngestResult) -> Unit = {}) = action {
        val enabled = repository.enabledAutomationPlatformsNow()
        require(enabled.isNotEmpty()) { "请先开启任一平台的自动记账开关" }
        val target = if (AutomationPlatform.WECHAT in enabled) AutomationPlatform.WECHAT else enabled.first()
        val now = System.currentTimeMillis()
        val (rootClassName, sampleLines) = when (target) {
            AutomationPlatform.WECHAT -> "com.tencent.mm.plugin.remittance.ui.DebugMockHistoryUI" to listOf(
                "账单详情",
                "星巴克咖啡(调试样例)",
                "-28.50",
                "当前状态：支付成功",
                "支付时间：2026-11-22 14:30:00",
                "付款方式：招商银行储蓄卡(7619)",
                "交易单号：4200009999$now",
                "在此商户的交易记录",
            )
            AutomationPlatform.ALIPAY -> "com.alipay.mobile.bill.detail.ui.DebugMockBillDetailUI" to listOf(
                "账单详情",
                "瑞幸咖啡(调试样例)",
                "-18.50",
                "当前状态：交易成功",
                "创建时间：2026-11-22 14:30:00",
                "付款方式：余额宝",
                "支付宝交易号：202611220000$now",
            )
            AutomationPlatform.MEITUAN -> "com.meituan.android.order.DebugMockOrderDetailUI" to listOf(
                "订单详情",
                "喜茶(调试样例)",
                "实付 ¥29.00",
                "已完成",
                "下单时间：2026-11-22 14:30:00",
                "订单编号：MT$now",
            )
            AutomationPlatform.TAOBAO -> "com.taobao.android.order.DebugMockOrderDetailUI" to listOf(
                "订单详情",
                "旗舰店(调试样例)",
                "实付款 ¥59.00",
                "买家已付款",
                "付款时间：2026-11-22 14:30:00",
                "订单编号：TB$now",
            )
            AutomationPlatform.DOUYIN -> "com.ss.android.ugc.aweme.commerce.DebugMockOrderDetailUI" to listOf(
                "订单详情",
                "抖音优选(调试样例)",
                "实付 ¥39.90",
                "已支付",
                "付款方式：抖音零钱",
                "下单时间：2026-11-22 14:30:00",
                "订单编号：DY$now",
            )
            AutomationPlatform.PINDUODUO -> "com.xunmeng.pinduoduo.activity.NewPageActivity" to listOf(
                "支付凭据",
                "拼多多优选店铺(调试样例)",
                "-29.90",
                "交易状态：支付成功",
                "付款方式：多多钱包余额",
                "交易时间：2026-11-22 14:30:00",
                "交易单号：PDD$now",
            )
            AutomationPlatform.JD -> "com.jd.lib.cashier.CashierPaySuccessActivity" to listOf(
                "账单详情",
                "京东平台商户(调试样例)",
                "-11.72",
                "交易成功",
                "支付方式",
                "工商银行储蓄卡 (6384)",
                "创建时间",
                "2026-12-09 10:35:36",
                "总订单编号",
                "JD$now",
            )
        }
        val result = repository.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = target.primaryPackage,
                capturedAtEpochMs = now,
                rootClassName = rootClassName,
                lines = sampleLines,
                contentFingerprint = sampleLines.joinToString("\n"),
            ),
        )
        val summary = when (result) {
            is IngestResult.CreatedDraft ->
                "模拟成功 [${result.pageType}] · ${result.merchant ?: "商户未知"} · ${result.amountMinor?.let { "¥${Money.format(it)}" } ?: result.amountStatus.name} · 账户:${result.matchedAccountName ?: "待选"}"
            is IngestResult.MergedDuplicate -> when (result.existingState) {
                RecognitionRepository.STATE_SAVED -> "模拟已跳过·该笔已入账 (task=${result.taskId.take(8)})"
                RecognitionRepository.STATE_DISMISSED -> "模拟已跳过·草稿已忽略 (task=${result.taskId.take(8)})"
                else -> "模拟去重合并·待确认草稿 (task=${result.taskId.take(8)})"
            }
            is IngestResult.Ignored -> "模拟被忽略: ${result.reason}"
        }
        AutomationDebugLog.record(
            rootClassName = rootClassName.substringAfterLast('.'),
            rawLines = sampleLines,
            outcomeSummary = summary,
            timestampMs = now,
            packageName = target.primaryPackage,
        )
        onResult(result)
    }
    val pendingAutomationDrafts = repository.recognition.pendingTasks.catch { failure ->
        _error.value = failure.message ?: "待确认草稿读取失败"
        emit(emptyList())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun observeAutomationDraft(taskId: String): Flow<RecognitionTask?> = repository.recognition.observeTask(taskId)
    suspend fun saveAutomationDraftEdits(taskId: String, version: Long, payload: AutomationDraftPayload): Boolean {
        if (writeGate != null && !writeGate.tryEnterWrite()) {
            _error.value = "正在恢复账本备份，草稿修改未保存"
            return false
        }
        return try {
            repository.recognition.updateDraftEdits(taskId, version, payload)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _error.value = error.message ?: "草稿修改保存失败"
            false
        } finally {
            writeGate?.exitWrite()
        }
    }
    fun dismissAutomationDraft(taskId: String, version: Long, done: () -> Unit = {}) = action(done) {
        repository.recognition.dismissDraft(taskId, version)
    }
    fun resolveSuspectedDuplicateDraft(taskId: String, done: () -> Unit = {}) = action(done) {
        repository.recognition.resolveSuspectedDuplicateAsSame(taskId)
    }
    fun dismissAutomationDraftBatch(items: List<Pair<String, Long>>, done: () -> Unit = {}) = action(done) {
        repository.recognition.dismissDraftBatch(items)
    }
    private fun saveWithOverlapCheck(
        done: () -> Unit,
        warn: ((String, () -> Unit) -> Unit)?,
        work: suspend (RecurringOverlap?) -> Unit,
    ) {
        fun submit(accepted: RecurringOverlap?) {
            var conflict: RecurringOverlap? = null
            action({
                val pending = conflict
                if (pending != null && warn != null) {
                    warn(pending.reason) { submit(pending) }
                } else {
                    _detailRevision.value = Math.addExact(_detailRevision.value, 1)
                    done()
                }
            }) {
                try {
                    work(accepted)
                } catch (error: RecurringOverlapException) {
                    if (warn == null) throw error
                    conflict = error.overlap
                }
            }
        }
        submit(null)
    }

    fun resolveRecurring(
        selected: List<RecurringOccurrence>, skip: Boolean, edit: RecurringEdit? = null,
        warn: ((String, () -> Unit) -> Unit)? = null, done: () -> Unit,
    ) = saveWithOverlapCheck(done, warn) { accepted ->
        repository.recurring.resolve(selected, skip, edit, accepted)
    }

    fun confirmAutomationDraft(
        taskId: String,
        version: Long,
        payload: AutomationDraftPayload,
        opening: OpeningConfirmation? = null,
        openings: Map<Long, OpeningConfirmation> = emptyMap(),
        warn: ((String, () -> Unit) -> Unit)? = null,
        done: () -> Unit,
    ) = saveWithOverlapCheck(done, warn) { accepted ->
        repository.recognition.confirmDraft(taskId, version, payload, opening, openings, accepted)
    }
    fun loadMoreHistory(accountId: Long?) {
        val limit = historyLimits[accountId] ?: return
        val size = if (accountId == null) history(null).value.size else accountHistory(accountId).value.entries.size
        if (size > limit.value) limit.value += 50
    }
    val billLocationSettings = repository.billLocationSettings
    suspend fun billLocationEnabled(setting: dev.count.ledger.data.BillLocationSetting) =
        repository.billLocationEnabled(setting)
    fun setBillLocationEnabled(setting: dev.count.ledger.data.BillLocationSetting, enabled: Boolean) = action {
        repository.setBillLocationEnabled(setting, enabled)
    }
    suspend fun recentBillLocations() = repository.ledger.recentBillLocations()

    suspend fun transactionDetail(id: Long) = repository.ledger.detail(id)
    suspend fun eligibleExpenses(receiptType: String? = null) =
        repository.ledger.eligibleExpenses(receiptType)
    suspend fun receiptExpenseOptions(receiptType: String? = null) =
        repository.ledger.receiptExpenseOptions(receiptType)
    suspend fun receiptImpact(expenseId: Long) = repository.ledger.receiptImpact(expenseId)
    suspend fun batchPermanentDeleteImpact(ids: List<Long>) = repository.ledger.batchPermanentDeleteImpact(ids)
    fun softDelete(id: Long, version: Long, done: () -> Unit) = action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
        repository.ledger.softDelete(id, version)
    }
    fun softDeleteBatch(items: List<Pair<Long, Long>>, done: () -> Unit) = action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
        repository.ledger.softDeleteBatch(items)
    }
    fun updateCategoryBatch(
        items: List<Pair<Long, Long>>,
        direction: String,
        categoryId: Long?,
        done: () -> Unit,
    ) = action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
        repository.ledger.updateCategoryBatch(items, direction, categoryId)
    }
    fun updateExclusionFlagsBatch(
        items: List<Pair<Long, Long>>,
        excludeFromStats: Boolean?,
        excludeFromBudget: Boolean?,
        done: () -> Unit,
    ) = action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
        repository.ledger.updateExclusionFlagsBatch(items, excludeFromStats, excludeFromBudget)
    }
    fun restore(id: Long, version: Long, openings: Map<Long, OpeningConfirmation>, done: () -> Unit = {}) = action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
        repository.ledger.restore(id, version, openings)
    }
    fun restoreBatch(
        items: List<Pair<Long, Long>>,
        openings: Map<Long, OpeningConfirmation>,
        done: () -> Unit = {},
    ) = action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
        repository.ledger.restoreBatch(items, openings)
    }
    fun permanentlyDelete(id: Long, version: Long, done: () -> Unit) = action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
        repository.ledger.permanentlyDelete(id, version)
    }
    fun permanentlyDeleteBatch(items: List<Pair<Long, Long>>, done: () -> Unit) = action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
        repository.ledger.permanentlyDeleteBatch(items)
    }
    private var review: AiReviewModel? = null
    internal fun reviewModel(app: dev.count.ledger.LedgerApplication, route: CountRoute.AiReview): AiReviewModel {
        val filter = if (route.filtered) searchFilter.value else TransactionSearchFilter()
        review?.let {
            if (it.taskKey == route.taskKey && it.filter == filter && it.single == route.transactionId && it.reusable()) return it
            it.pause()
        }
        return AiReviewModel(app, repository, viewModelScope, filter, route.transactionId, taskKey = route.taskKey) {
            _detailRevision.value = Math.addExact(_detailRevision.value, 1)
        }.also { review = it }
    }

    private val _detailRevision = MutableStateFlow(0L)
    val detailRevision = _detailRevision.asStateFlow()
    val pendingExpenses = repository.ledger.pendingExpenses.catch { failure ->
        _error.value = failure.message ?: "待回款读取失败"
        emit(emptyList())
    }
    val unallocatedReceipts = repository.ledger.unallocatedReceipts.catch { failure ->
        _error.value = failure.message ?: "待分配读取失败"
        emit(emptyList())
    }
    val returnedExpenses = repository.ledger.returnedExpenses.catch { failure ->
        _error.value = failure.message ?: "返还金额读取失败"
        emit(emptyMap())
    }
    fun editManual(id: Long, version: Long, draft: ExpenseDraft, opening: OpeningConfirmation?, done: () -> Unit,
                   settlements: SettlementFlags = SettlementFlags(), targetType: String? = null) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
            repository.ledger.editManual(id, version, draft, opening, settlements, targetType)
        }
    suspend fun adjustmentBeforeBalance(accountId: Long, at: Long, transactionId: Long, excludedEntryId: Long,
                                        opening: OpeningConfirmation? = null) =
        repository.ledger.adjustmentBeforeBalance(accountId, at, transactionId, excludedEntryId, opening)
    fun editTransfer(id: Long, version: Long, draft: TransferDraft, openings: Map<Long, OpeningConfirmation>, done: () -> Unit) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
            repository.ledger.editTransfer(id, version, draft, openings)
        }
    fun editAdjustment(id: Long, version: Long, draft: AdjustmentEditDraft, opening: OpeningConfirmation?, done: () -> Unit) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
            repository.ledger.editAdjustment(id, version, draft, opening)
        }
    fun saveExpense(draft: ExpenseDraft, opening: OpeningConfirmation?, done: () -> Unit,
                    settlements: SettlementFlags = SettlementFlags()) = action(done) {
        repository.ledger.saveExpense(draft, opening, settlements)
    }
    fun saveIncome(draft: ExpenseDraft, opening: OpeningConfirmation?, done: () -> Unit) = action(done) {
        repository.ledger.saveIncome(draft, opening)
    }
    fun saveReceipt(draft: ReceiptDraft, opening: OpeningConfirmation?, done: () -> Unit) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
            repository.ledger.saveReceipt(draft, opening)
        }
    fun editReceipt(id: Long, version: Long, draft: ReceiptDraft, opening: OpeningConfirmation?, done: () -> Unit) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
            repository.ledger.editReceipt(id, version, draft, opening)
        }
    fun replaceAllocations(id: Long, version: Long, baseline: List<ReceiptPart>, parts: List<ReceiptPart>, done: () -> Unit) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
            repository.ledger.replaceAllocations(id, version, baseline, parts)
        }

    fun upsertAllocation(receiptId: Long, receiptVersion: Long, expenseId: Long, expenseVersion: Long,
                         amountMinor: Long, fromExpenseId: Long? = null, fromExpenseVersion: Long? = null) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1) }) {
        repository.ledger.upsertAllocation(receiptId, receiptVersion, expenseId, expenseVersion, amountMinor,
            fromExpenseId, fromExpenseVersion)
    }
    fun removeAllocation(receiptId: Long, receiptVersion: Long, expenseId: Long, expenseVersion: Long) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1) }) {
            repository.ledger.removeAllocation(receiptId, receiptVersion, expenseId, expenseVersion)
        }
    fun retryCandidates(receiptId: Long, receiptVersion: Long) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1) }) {
            repository.ledger.retryCandidates(receiptId, receiptVersion)
        }
    fun abandonCandidate(receiptId: Long, receiptVersion: Long, expenseId: Long, expenseVersion: Long) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1) }) {
            repository.ledger.abandonCandidate(receiptId, receiptVersion, expenseId, expenseVersion)
        }
    fun reassignCandidate(receiptId: Long, receiptVersion: Long, fromId: Long, fromVersion: Long,
                          targetId: Long, targetVersion: Long, amount: Long) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1) }) {
            repository.ledger.reassignCandidate(receiptId, receiptVersion, fromId, fromVersion, targetId, targetVersion, amount)
        }
    fun openSettlementCase(expenseId: Long, expenseVersion: Long, kind: String, expectedMinor: Long?) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1) }) {
            repository.ledger.openSettlementCase(expenseId, expenseVersion, kind, expectedMinor)
        }
    fun updateSettlementExpected(expenseId: Long, kind: String, version: Long, expectedMinor: Long?) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1) }) {
            repository.ledger.updateSettlementExpected(expenseId, kind, version, expectedMinor)
        }
    fun closePending(type: String, selected: List<ReceiptExpenseOption>, done: () -> Unit) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
            repository.ledger.closePending(type, selected)
        }

    fun setSettlementClosed(expenseId: Long, kind: String, version: Long, closed: Boolean, done: () -> Unit = {}) =
        action({
            _detailRevision.value = Math.addExact(_detailRevision.value, 1)
            done()
        }) {
            repository.ledger.setSettlementClosed(expenseId, kind, version, closed)
        }
    fun removeSettlementCase(expenseId: Long, kind: String, version: Long) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1) }) {
            repository.ledger.removeSettlementCase(expenseId, kind, version)
        }
    fun setReceiptIncome(id: Long, version: Long, categoryId: Long?, amount: Long?, done: () -> Unit) =
        action({ _detailRevision.value = Math.addExact(_detailRevision.value, 1); done() }) {
            repository.ledger.setReceiptIncome(id, version, categoryId, amount)
        }
    fun saveAdjustment(draft: AdjustmentDraft, opening: OpeningConfirmation?, done: () -> Unit) = action(done) {
        repository.ledger.saveAdjustment(draft, opening)
    }
    fun saveTransfer(draft: TransferDraft, openings: Map<Long, OpeningConfirmation>, done: () -> Unit) = action(done) {
        repository.ledger.saveTransfer(draft, openings)
    }

    companion object {
        private fun accountTotal(accounts: List<Account>, balances: Map<Long, Long?>): Long =
            accounts.fold(0L) { total, account ->
                Money.add(total, requireNotNull(balances[account.id]) { "该期初前余额未知" })
            }

        fun factory(
            repository: FoundationRepository,
            writeGate: LedgerWriteGate? = null,
        ) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(FoundationViewModel::class.java))
                return FoundationViewModel(repository, writeGate) as T
            }
        }
    }
}
