package dev.count.ledger.data

import androidx.room.withTransaction
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest

internal const val OTHER_SHARE_CATEGORY_ID = -1L

sealed interface StatisticsPeriod {
    val year: Int
    val routeKey: String
    val displayLabel: String
    val isYear: Boolean

    data class Month(val yearMonth: YearMonth) : StatisticsPeriod {
        init {
            require(!yearMonth.isBefore(MIN_MONTH) && !yearMonth.isAfter(MAX_MONTH)) { "统计月份超出范围" }
        }

        override val year: Int get() = yearMonth.year
        override val routeKey: String get() = yearMonth.toString()
        override val displayLabel: String get() = "${yearMonth.year}年${yearMonth.monthValue}月"
        override val isYear: Boolean get() = false
    }

    data class Year(override val year: Int) : StatisticsPeriod {
        init {
            require(year in MIN_STATISTICS_YEAR..MAX_STATISTICS_YEAR) { "统计年份超出范围" }
        }

        override val routeKey: String get() = year.toString()
        override val displayLabel: String get() = "${year}年"
        override val isYear: Boolean get() = true
    }

    companion object {
        const val MIN_STATISTICS_YEAR: Int = 1900
        const val MAX_STATISTICS_YEAR: Int = 2100
        val MIN_MONTH: YearMonth = YearMonth.of(MIN_STATISTICS_YEAR, 1)
        val MAX_MONTH: YearMonth = YearMonth.of(MAX_STATISTICS_YEAR, 12)

        fun parse(raw: String): StatisticsPeriod {
            val trimmed = raw.trim()
            return if (trimmed.length == 4 && trimmed.all(Char::isDigit)) {
                Year(trimmed.toInt())
            } else {
                Month(YearMonth.parse(trimmed))
            }
        }

        fun parseOrNull(raw: String?): StatisticsPeriod? =
            raw?.let { runCatching { parse(it) }.getOrNull() }
    }
}

data class CategoryRank(
    val categoryId: Long?,
    val name: String,
    val amountMinor: Long,
    val iconKey: String? = null,
    val shareBasisPoints: Long = 0L,
    val percentText: String = "0.0%",
    val billCount: Long = 0L,
)

data class SubcategoryRank(
    val categoryId: Long?,
    val name: String,
    val amountMinor: Long,
    val shareBasisPoints: Long,
    val percentText: String,
    val billCount: Long,
    val isRootDirect: Boolean = false,
)

data class ShareSlice(
    val categoryId: Long?,
    val name: String,
    val amountMinor: Long,
    val shareBasisPoints: Long,
    val percentText: String,
    val iconKey: String? = null,
)

data class TrendPoint(val month: YearMonth, val confirmedPersonalMinor: Long)
data class StatisticsTrend(val points: List<TrendPoint>)

data class MonthlyTrendPoint(
    val month: YearMonth,
    val expenseMinor: Long,
    val expenseBillCount: Long,
    val expensePendingCount: Long,
    val expenseConflictCount: Long,
    val expenseMomText: String,
    val expenseMomIncrease: Boolean?,
    val incomeMinor: Long,
    val incomeBillCount: Long,
    val incomeMomText: String,
    val incomeMomIncrease: Boolean?,
    val surplusMinor: Long,
)

data class StatisticsSixMonthTrend(
    val endMonth: YearMonth,
    val points: List<MonthlyTrendPoint>,
    val totalExpenseMinor: Long,
    val averageExpenseMinor: Long,
    val totalIncomeMinor: Long,
    val averageIncomeMinor: Long,
    val totalSurplusMinor: Long,
    val averageSurplusMinor: Long,
    val totalPendingCount: Long,
    val totalConflictCount: Long,
    val period: StatisticsPeriod = StatisticsPeriod.Month(endMonth),
)

data class CategoryMonthlyTrendPoint(
    val month: YearMonth,
    val expenseMinor: Long,
    val billCount: Long = 0L,
    val pendingCount: Long = 0L,
    val conflictCount: Long = 0L,
)

data class CategoryTrendSeries(
    val categoryId: Long?,
    val points: List<CategoryMonthlyTrendPoint>,
    val totalExpenseMinor: Long,
    val averageExpenseMinor: Long,
    val totalPendingCount: Long,
    val totalConflictCount: Long,
) {
    val endMonthExpenseMinor: Long get() = points.lastOrNull()?.expenseMinor ?: 0L
}

data class CategorySixMonthTrend(
    val endMonth: YearMonth,
    val rootCategoryId: Long?,
    val rootSeries: CategoryTrendSeries,
    val subcategorySeries: Map<Long, CategoryTrendSeries>,
    val period: StatisticsPeriod = StatisticsPeriod.Month(endMonth),
) {
    fun seriesFor(selectedSubcategoryId: Long?): CategoryTrendSeries =
        if (selectedSubcategoryId == null) rootSeries
        else subcategorySeries[selectedSubcategoryId]
            ?: emptyCategoryTrendSeries(selectedSubcategoryId, rootSeries.points.map { it.month })
}

data class ExpenseCategoryDetailSnapshot(
    val month: YearMonth,
    val rootCategoryId: Long?,
    val details: MonthStatisticDetails,
    val trend: CategorySixMonthTrend,
    val period: StatisticsPeriod = StatisticsPeriod.Month(month),
)

data class MonthlyOverview(
    val month: YearMonth,
    val ordinaryIncomeMinor: Long, val incomeCount: Long,
    val confirmedExpenseMinor: Long, val finalExpenseCount: Long,
    val pendingNetMinor: Long, val pendingCount: Long, val conflictCount: Long,
    val confirmedSurplusMinor: Long,
)

data class StatisticsSummary(
    val month: YearMonth,
    val ordinaryIncome: Long,
    val originalExpense: Long,
    val currentNet: Long,
    val confirmedPersonal: Long,
    val externalIn: Long,
    val externalOut: Long,
    val refundRebate: Long,
    val reimbursement: Long,
    val aa: Long,
    val pendingCount: Long,
    val conflictCount: Long,
    val ranks: List<CategoryRank>,
    val budgetUsages: List<BudgetProgress>,
    val shares: List<ShareSlice> = emptyList(),
    val surplusMinor: Long = Math.subtractExact(ordinaryIncome, confirmedPersonal),
    val incomeRanks: List<CategoryRank> = emptyList(),
    val incomeShares: List<ShareSlice> = emptyList(),
    val expenseBillCount: Long = 0L,
    val incomeBillCount: Long = 0L,
    val period: StatisticsPeriod = StatisticsPeriod.Month(month),
    val pendingNetMinor: Long = 0L,
)

data class IncomeDetailEntry(
    val summary: LedgerEntrySummary,
    val contributionMinor: Long,
    val categoryId: Long?,
    val categoryName: String?,
    val fromReceipt: Boolean,
)

data class MonthStatisticDetails(
    val month: YearMonth,
    val categories: List<Category>,
    val expenseMinor: Long,
    val expenseBillCount: Long,
    val pendingCount: Long,
    val conflictCount: Long,
    val expenseRanks: List<CategoryRank>,
    val expenseShares: List<ShareSlice>,
    val expenseEntries: List<LedgerEntrySummary>,
    val expenseProjections: Map<Long, ExpenseProjection>,
    val incomeMinor: Long,
    val incomeBillCount: Long,
    val incomeRanks: List<CategoryRank>,
    val incomeShares: List<ShareSlice>,
    val incomeEntries: List<IncomeDetailEntry>,
    val period: StatisticsPeriod = StatisticsPeriod.Month(month),
    val pendingNetMinor: Long = 0L,
)

internal data class RangeStatisticDetails(
    val total: MonthStatisticDetails,
    val monthly: List<MonthStatisticDetails>,
)

class StatisticsRepository(private val database: LedgerDatabase, private val budget: BudgetRepository) {
    private val dao = database.statistics()

    fun monthlyOverview(month: YearMonth) = statisticsMonthRange(month).let { (start, end) ->
        combine(
            dao.expenses(start.toString(), end.toString()),
            dao.incomes(start.toString(), end.toString()),
        ) { expenses, incomes ->
            val projections = expenses.map { it.project() }
            computeMonthlyOverview(month, projections, incomes)
        }
    }

    fun trend(endMonth: YearMonth) = trendMonths(endMonth).let { months ->
        dao.expenses(months.first().atDay(1).toString(), endMonth.plusMonths(1).atDay(1).toString())
            .map { rows ->
                val projections = rows.map { it.project() }
                StatisticsTrend(trendPoints(months, projections))
            }
    }

    fun sixMonthTrend(endMonth: YearMonth): Flow<StatisticsSixMonthTrend> =
        periodTrend(StatisticsPeriod.Month(endMonth))

    fun periodTrend(period: StatisticsPeriod): Flow<StatisticsSixMonthTrend> {
        val months = periodTrendMonths(period)
        val baselineMonth = months.first().minusMonths(1)
        val start = baselineMonth.atDay(1).toString()
        val end = months.last().plusMonths(1).atDay(1).toString()
        return combine(
            dao.expenses(start, end),
            dao.incomeRows(start, end),
        ) { expenses, incomes ->
            val projections = expenses.map { it.project() }
            val checkedIncomes = incomes.map { it.checked() }
            computeSixMonthTrend(months, projections, checkedIncomes, baselineMonth, period = period)
        }
    }

    fun categorySixMonthTrend(endMonth: YearMonth, rootCategoryId: Long?): Flow<CategorySixMonthTrend> =
        categoryPeriodTrend(StatisticsPeriod.Month(endMonth), rootCategoryId)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun categoryPeriodTrend(period: StatisticsPeriod, rootCategoryId: Long?): Flow<CategorySixMonthTrend> {
        val months = periodTrendMonths(period)
        val start = months.first().atDay(1).toString()
        val end = months.last().plusMonths(1).atDay(1).toString()
        return database.invalidationTracker.createFlow(
            "business_transaction", "consumption_allocation", "settlement_case", "category",
        ).mapLatest {
            database.withTransaction {
                val expenses = dao.expensesNow(start, end)
                val categories = database.foundation().allCategoriesList()
                computeCategorySixMonthTrend(months, rootCategoryId, expenses, categories, period = period) { it.project() }
            }
        }
    }

    fun expenseCategoryDetail(endMonth: YearMonth, rootCategoryId: Long?): Flow<ExpenseCategoryDetailSnapshot> =
        expenseCategoryDetail(StatisticsPeriod.Month(endMonth), rootCategoryId)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun expenseCategoryDetail(period: StatisticsPeriod, rootCategoryId: Long?): Flow<ExpenseCategoryDetailSnapshot> {
        val months = periodTrendMonths(period)
        val start = months.first().atDay(1).toString()
        val end = months.last().plusMonths(1).atDay(1).toString()
        return database.invalidationTracker.createFlow(
            "business_transaction", "account_entry", "account", "category",
            "consumption_allocation", "settlement_case", "receipt_income",
        ).mapLatest {
            database.withTransaction {
                val rows = dao.periodDetailRowsNow(start, end)
                val categories = database.foundation().allCategoriesList()
                computeExpenseCategoryDetailSnapshot(period, rootCategoryId, rows, categories) { it.project() }
            }
        }
    }

    fun summary(month: YearMonth) = summary(StatisticsPeriod.Month(month))

    @OptIn(ExperimentalCoroutinesApi::class)
    fun summary(period: StatisticsPeriod): Flow<StatisticsSummary> = statisticsPeriodRange(period).let { (start, end) ->
        val snapshotFlow = database.invalidationTracker.createFlow(
            "business_transaction", "account_entry", "consumption_allocation",
            "settlement_case", "receipt_income", "category",
        ).mapLatest {
            database.withTransaction {
                computeStatisticsSummary(
                    period = period,
                    expenses = dao.expensesNow(start.toString(), end.toString()),
                    incomeRows = dao.incomeRowsNow(start.toString(), end.toString()),
                    entries = dao.externalEntriesNow(start.toString(), end.toString()),
                    categories = database.foundation().allCategoriesList(),
                    budgetUsages = emptyList(),
                    projectExpense = ExpenseComponents::project,
                )
            }
        }
        when (period) {
            is StatisticsPeriod.Month -> combine(snapshotFlow, budget.progressForMonth(period.yearMonth)) { base, usages ->
                base.copy(budgetUsages = usages)
            }
            is StatisticsPeriod.Year -> snapshotFlow
        }
    }

    fun monthDetails(month: YearMonth): Flow<MonthStatisticDetails> =
        periodDetails(StatisticsPeriod.Month(month))

    @OptIn(ExperimentalCoroutinesApi::class)
    fun periodDetails(period: StatisticsPeriod): Flow<MonthStatisticDetails> = statisticsPeriodRange(period).let { (start, end) ->
        database.invalidationTracker.createFlow(
            "business_transaction", "account_entry", "account", "category",
            "consumption_allocation", "settlement_case", "receipt_income",
        ).mapLatest {
            database.withTransaction {
                val rows = dao.periodDetailRowsNow(start.toString(), end.toString())
                val categories = database.foundation().allCategoriesList()
                computePeriodStatisticDetails(period, rows, categories) { it.project() }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun rangeDetails(
        start: LocalDate,
        endExclusive: LocalDate,
        direction: String?,
        categoryId: Long?,
        categoryExact: Boolean,
        includeMonthly: Boolean = false,
    ) =
        database.invalidationTracker.createFlow(
            "business_transaction", "account_entry", "account", "category",
            "consumption_allocation", "settlement_case", "receipt_income",
        ).mapLatest {
            val (rows, categories) = database.withTransaction {
                dao.periodDetailRowsNow(start.toString(), endExclusive.toString()) to database.foundation().allCategoriesList()
            }
            val selectedIds = categoryId?.takeUnless { it == 0L }
                ?.let { if (categoryExact) setOf(it) else categoryIds(it, categories) }.orEmpty()
            val selectedRows = if (direction == null && categoryId == null) rows else rows.filter { row ->
                val transaction = row.entry.transaction
                val isExpense = transaction.type == "EXPENSE"
                val rowDirection = if (isExpense) "EXPENSE" else "INCOME"
                val rowCategory = when (transaction.type) {
                    "EXPENSE", "INCOME" -> transaction.categoryId
                    else -> row.receiptIncomeCategoryId
                }
                (direction == null || direction == rowDirection) && when (categoryId) {
                    null -> true
                    0L -> rowCategory == null
                    else -> rowCategory != null && rowCategory in selectedIds
                }
            }
            fun aggregate(month: YearMonth, periodRows: List<PeriodDetailRow>) =
                computePeriodStatisticDetails(StatisticsPeriod.Month(month), periodRows, categories, ExpenseComponents::project)

            val firstMonth = YearMonth.from(start)
            val lastMonth = YearMonth.from(endExclusive.minusDays(1))
            val monthly = if (!includeMonthly || firstMonth == lastMonth) emptyList() else {
                val recentStart = maxOf(firstMonth, lastMonth.minusMonths(23))
                val rowsByMonth = selectedRows.groupBy { YearMonth.from(statisticsDateOf(it.entry.transaction)) }
                generateSequence(recentStart) { it.plusMonths(1) }.takeWhile { it <= lastMonth }
                    .map { aggregate(it, rowsByMonth[it].orEmpty()) }.toList()
            }
            // The month in the total aggregate is display metadata only.
            RangeStatisticDetails(aggregate(firstMonth, selectedRows), monthly)
        }
}

// Match the statistics DAO's integer epoch-second conversion.
internal fun statisticsDateOf(transaction: BusinessTransaction): LocalDate =
    Instant.ofEpochSecond(transaction.occurredAt / 1000)
        .atOffset(ZoneOffset.ofTotalSeconds(transaction.utcOffsetMin * 60)).toLocalDate()

internal fun computeStatisticsSummary(
    period: StatisticsPeriod,
    expenses: List<ExpenseComponents>,
    incomeRows: List<StatisticsIncomeRow>,
    entries: List<CheckedStatisticsEntry>,
    categories: List<Category>,
    budgetUsages: List<BudgetProgress>,
    projectExpense: (ExpenseComponents) -> ExpenseProjection,
): StatisticsSummary {
    var gross = 0L
    var currentNet = 0L
    var confirmed = 0L
    var pendingNet = 0L
    var refunds = 0L
    var reimbursement = 0L
    var aa = 0L
    var pending = 0L
    var conflict = 0L
    var expenseCount = 0L
    val rankedExpenses = mutableListOf<Pair<Long?, Long>>()
    expenses.forEach { component ->
        if (component.excludeFromStats) return@forEach
        val value = projectExpense(component)
        gross = Math.addExact(gross, value.grossMinor)
        refunds = Math.addExact(refunds, value.refundRebateMinor)
        reimbursement = Math.addExact(reimbursement, component.reimbursementMinor)
        aa = Math.addExact(aa, component.aaMinor)
        if (value.budgetStatus != "CONFLICT") {
            currentNet = Math.addExact(currentNet, value.temporaryNetMinor)
        }
        when (value.budgetStatus) {
            "FINAL" -> {
                val finalMinor = requireNotNull(value.finalPersonalMinor)
                confirmed = Math.addExact(confirmed, finalMinor)
                expenseCount = Math.addExact(expenseCount, 1L)
                rankedExpenses += component.categoryId to finalMinor
            }
            "PENDING" -> {
                pending = Math.addExact(pending, 1)
                pendingNet = Math.addExact(pendingNet, value.temporaryNetMinor)
            }
            else -> conflict = Math.addExact(conflict, 1)
        }
    }
    val checkedIncomes = incomeRows.map { it.checked() }
    val income = checkedIncomes.fold(0L) { total, row -> Math.addExact(total, row.amountMinor) }
    val rankedIncomes = checkedIncomes.map { it.categoryId to it.amountMinor }
    val (inflow, outflow) = externalFlows(entries)
    val expenseRanks = fullCategoryRanking(rankedExpenses, categories)
    val incomeRanks = fullCategoryRanking(rankedIncomes, categories)
    val anchorMonth = when (period) {
        is StatisticsPeriod.Month -> period.yearMonth
        is StatisticsPeriod.Year -> YearMonth.of(period.year, 12)
    }
    return StatisticsSummary(
        month = anchorMonth,
        ordinaryIncome = income,
        originalExpense = gross,
        currentNet = currentNet,
        confirmedPersonal = confirmed,
        externalIn = inflow,
        externalOut = outflow,
        refundRebate = refunds,
        reimbursement = reimbursement,
        aa = aa,
        pendingCount = pending,
        conflictCount = conflict,
        ranks = expenseRanks,
        budgetUsages = budgetUsages,
        shares = buildShareSlices(expenseRanks),
        surplusMinor = Math.subtractExact(income, confirmed),
        incomeRanks = incomeRanks,
        incomeShares = buildShareSlices(incomeRanks),
        expenseBillCount = expenseCount,
        incomeBillCount = checkedIncomes.size.toLong(),
        period = period,
        pendingNetMinor = pendingNet,
    )
}

internal fun computeMonthStatisticDetails(
    month: YearMonth,
    rows: List<PeriodDetailRow>,
    categories: List<Category>,
    projectExpense: (ExpenseComponents) -> ExpenseProjection,
): MonthStatisticDetails = computePeriodStatisticDetails(
    period = StatisticsPeriod.Month(month),
    rows = rows,
    categories = categories,
    projectExpense = projectExpense,
)

internal fun computePeriodStatisticDetails(
    period: StatisticsPeriod,
    rows: List<PeriodDetailRow>,
    categories: List<Category>,
    projectExpense: (ExpenseComponents) -> ExpenseProjection,
): MonthStatisticDetails {
    val categoriesById = categories.associateBy { it.id }
    var expenseMinor = 0L
    var finalExpenseCount = 0L
    var pendingNetMinor = 0L
    var pendingCount = 0L
    var conflictCount = 0L
    val expenseEntries = mutableListOf<LedgerEntrySummary>()
    val rankedExpenses = mutableListOf<Pair<Long?, Long>>()
    val expenseProjections = mutableMapOf<Long, ExpenseProjection>()
    var incomeMinor = 0L
    val rankedIncomes = mutableListOf<Pair<Long?, Long>>()
    val incomeEntries = mutableListOf<IncomeDetailEntry>()

    rows.forEach { row ->
        val entry = row.checkedEntry()
        val tx = entry.transaction
        if ((tx.type == "EXPENSE" || tx.type == "INCOME") && tx.excludeFromStats) return@forEach
        when (tx.type) {
            "EXPENSE" -> {
                val proj = projectExpense(row.checkedExpenseComponents())
                when (proj.budgetStatus) {
                    "CONFLICT" -> conflictCount = Math.addExact(conflictCount, 1L)
                    "PENDING" -> {
                        pendingCount = Math.addExact(pendingCount, 1L)
                        pendingNetMinor = Math.addExact(pendingNetMinor, proj.temporaryNetMinor)
                        expenseEntries += entry
                        expenseProjections[tx.id] = proj
                    }
                    else -> {
                        val finalMinor = requireNotNull(proj.finalPersonalMinor)
                        expenseMinor = Math.addExact(expenseMinor, finalMinor)
                        finalExpenseCount = Math.addExact(finalExpenseCount, 1L)
                        expenseEntries += entry
                        rankedExpenses += tx.categoryId to finalMinor
                        expenseProjections[tx.id] = proj
                    }
                }
            }
            "INCOME" -> {
                check(tx.settlementMinor > 0L) { "收入统计金额存储类型异常" }
                incomeMinor = Math.addExact(incomeMinor, tx.settlementMinor)
                rankedIncomes += tx.categoryId to tx.settlementMinor
                incomeEntries += IncomeDetailEntry(
                    summary = entry,
                    contributionMinor = tx.settlementMinor,
                    categoryId = tx.categoryId,
                    categoryName = tx.categoryId?.let { categoriesById[it]?.name },
                    fromReceipt = false,
                )
            }
            else -> {
                val receiptIncome = row.checkedReceiptIncome()
                if (receiptIncome != null) {
                    incomeMinor = Math.addExact(incomeMinor, receiptIncome.amountMinor)
                    rankedIncomes += receiptIncome.categoryId to receiptIncome.amountMinor
                    incomeEntries += IncomeDetailEntry(
                        summary = entry,
                        contributionMinor = receiptIncome.amountMinor,
                        categoryId = receiptIncome.categoryId,
                        categoryName = receiptIncome.categoryId?.let { categoriesById[it]?.name },
                        fromReceipt = true,
                    )
                }
            }
        }
    }
    val expenseRanks = fullCategoryRanking(rankedExpenses, categories)
    val incomeRanks = fullCategoryRanking(rankedIncomes, categories)
    val anchorMonth = when (period) {
        is StatisticsPeriod.Month -> period.yearMonth
        is StatisticsPeriod.Year -> YearMonth.of(period.year, 12)
    }
    return MonthStatisticDetails(
        month = anchorMonth,
        categories = categories,
        expenseMinor = expenseMinor,
        expenseBillCount = finalExpenseCount,
        pendingCount = pendingCount,
        conflictCount = conflictCount,
        expenseRanks = expenseRanks,
        expenseShares = buildShareSlices(expenseRanks),
        expenseEntries = expenseEntries,
        expenseProjections = expenseProjections,
        incomeMinor = incomeMinor,
        incomeBillCount = incomeEntries.size.toLong(),
        incomeRanks = incomeRanks,
        incomeShares = buildShareSlices(incomeRanks),
        incomeEntries = incomeEntries,
        period = period,
        pendingNetMinor = pendingNetMinor,
    )
}

internal fun computeMonthlyOverview(
    month: YearMonth,
    expenses: List<ExpenseProjection>,
    incomes: List<CheckedStatisticsAmount>,
): MonthlyOverview {
    val start = month.atDay(1).toString()
    val end = month.plusMonths(1).atDay(1).toString()
    var ordinaryIncome = 0L
    var incomeCount = 0L
    incomes.forEach { row ->
        ordinaryIncome = Math.addExact(ordinaryIncome, row.checked())
        incomeCount = Math.addExact(incomeCount, 1L)
    }
    var confirmedExpense = 0L
    var finalExpenseCount = 0L
    var pendingNet = 0L
    var pendingCount = 0L
    var conflictCount = 0L
    expenses.forEach { expense ->
        if (expense.expenseDate >= start && expense.expenseDate < end) {
            when (expense.budgetStatus) {
                "FINAL" -> {
                    confirmedExpense = Math.addExact(confirmedExpense, requireNotNull(expense.finalPersonalMinor))
                    finalExpenseCount = Math.addExact(finalExpenseCount, 1L)
                }
                "PENDING" -> {
                    pendingNet = Math.addExact(pendingNet, expense.temporaryNetMinor)
                    pendingCount = Math.addExact(pendingCount, 1L)
                }
                else -> conflictCount = Math.addExact(conflictCount, 1L)
            }
        }
    }
    return MonthlyOverview(
        month = month,
        ordinaryIncomeMinor = ordinaryIncome,
        incomeCount = incomeCount,
        confirmedExpenseMinor = confirmedExpense,
        finalExpenseCount = finalExpenseCount,
        pendingNetMinor = pendingNet,
        pendingCount = pendingCount,
        conflictCount = conflictCount,
        confirmedSurplusMinor = Math.subtractExact(ordinaryIncome, confirmedExpense),
    )
}

internal fun sixTrendMonths(endMonth: YearMonth): List<YearMonth> =
    (5 downTo 0).map { endMonth.minusMonths(it.toLong()) }

internal fun yearTrendMonths(year: Int): List<YearMonth> {
    require(year in StatisticsPeriod.MIN_STATISTICS_YEAR..StatisticsPeriod.MAX_STATISTICS_YEAR) { "统计年份超出范围" }
    return (1..12).map { YearMonth.of(year, it) }
}

internal fun periodTrendMonths(period: StatisticsPeriod): List<YearMonth> = when (period) {
    is StatisticsPeriod.Month -> sixTrendMonths(period.yearMonth)
    is StatisticsPeriod.Year -> yearTrendMonths(period.year)
}

internal fun trendMonths(endMonth: YearMonth): List<YearMonth> =
    (11 downTo 0).map { endMonth.minusMonths(it.toLong()) }

internal fun trendPoints(months: List<YearMonth>, expenses: List<ExpenseProjection>): List<TrendPoint> {
    val totals = months.associateWith { 0L }.toMutableMap()
    expenses.forEach { expense ->
        if (expense.budgetStatus == "FINAL") {
            val month = YearMonth.from(LocalDate.parse(expense.expenseDate))
            if (month in totals) {
                totals[month] = Math.addExact(totals.getValue(month), requireNotNull(expense.finalPersonalMinor))
            }
        }
    }
    return months.map { TrendPoint(it, totals.getValue(it)) }
}

internal fun computeSixMonthTrend(
    months: List<YearMonth>,
    expenses: List<ExpenseProjection>,
    incomes: List<StatisticsIncomeRow>,
    baselineMonth: YearMonth? = months.firstOrNull()?.minusMonths(1),
    period: StatisticsPeriod = StatisticsPeriod.Month(months.last()),
): StatisticsSixMonthTrend {
    require(months.isNotEmpty()) { "趋势区间不能为空" }
    val allMonths = if (baselineMonth != null) listOf(baselineMonth) + months else months
    val expenseTotals = allMonths.associateWith { 0L }.toMutableMap()
    val expenseCounts = allMonths.associateWith { 0L }.toMutableMap()
    val pendingCounts = allMonths.associateWith { 0L }.toMutableMap()
    val conflictCounts = allMonths.associateWith { 0L }.toMutableMap()
    expenses.forEach { expense ->
        val month = YearMonth.from(LocalDate.parse(expense.expenseDate))
        if (month in expenseTotals) {
            when (expense.budgetStatus) {
                "CONFLICT" -> conflictCounts[month] = Math.addExact(conflictCounts.getValue(month), 1L)
                "PENDING" -> pendingCounts[month] = Math.addExact(pendingCounts.getValue(month), 1L)
                else -> {
                    val finalMinor = requireNotNull(expense.finalPersonalMinor)
                    expenseTotals[month] = Math.addExact(expenseTotals.getValue(month), finalMinor)
                    expenseCounts[month] = Math.addExact(expenseCounts.getValue(month), 1L)
                }
            }
        }
    }
    val incomeTotals = allMonths.associateWith { 0L }.toMutableMap()
    val incomeCounts = allMonths.associateWith { 0L }.toMutableMap()
    incomes.forEach { row ->
        val checked = row.checked()
        val month = YearMonth.from(LocalDate.parse(checked.incomeDate))
        if (month in incomeTotals) {
            incomeTotals[month] = Math.addExact(incomeTotals.getValue(month), checked.amountMinor)
            incomeCounts[month] = Math.addExact(incomeCounts.getValue(month), 1L)
        }
    }
    val points = months.mapIndexed { index, month ->
        val prevMonth = if (index == 0) baselineMonth else months[index - 1]
        val exp = expenseTotals.getValue(month)
        val prevExp = prevMonth?.let { expenseTotals[it] }
        val expMom = formatMom(exp, prevExp)
        val inc = incomeTotals.getValue(month)
        val prevInc = prevMonth?.let { incomeTotals[it] }
        val incMom = formatMom(inc, prevInc)
        MonthlyTrendPoint(
            month = month,
            expenseMinor = exp,
            expenseBillCount = expenseCounts.getValue(month),
            expensePendingCount = pendingCounts.getValue(month),
            expenseConflictCount = conflictCounts.getValue(month),
            expenseMomText = expMom.first,
            expenseMomIncrease = expMom.second,
            incomeMinor = inc,
            incomeBillCount = incomeCounts.getValue(month),
            incomeMomText = incMom.first,
            incomeMomIncrease = incMom.second,
            surplusMinor = Math.subtractExact(inc, exp),
        )
    }
    val totalExpense = points.fold(0L) { acc, point -> Math.addExact(acc, point.expenseMinor) }
    val totalIncome = points.fold(0L) { acc, point -> Math.addExact(acc, point.incomeMinor) }
    val totalSurplus = Math.subtractExact(totalIncome, totalExpense)
    val count = months.size.toLong()
    val totalPending = points.fold(0L) { acc, point -> Math.addExact(acc, point.expensePendingCount) }
    val totalConflict = points.fold(0L) { acc, point -> Math.addExact(acc, point.expenseConflictCount) }
    return StatisticsSixMonthTrend(
        endMonth = months.last(),
        points = points,
        totalExpenseMinor = totalExpense,
        averageExpenseMinor = divideRoundHalfUpSigned(totalExpense, count),
        totalIncomeMinor = totalIncome,
        averageIncomeMinor = divideRoundHalfUpSigned(totalIncome, count),
        totalSurplusMinor = totalSurplus,
        averageSurplusMinor = divideRoundHalfUpSigned(totalSurplus, count),
        totalPendingCount = totalPending,
        totalConflictCount = totalConflict,
        period = period,
    )
}

private class CategorySeriesAccumulator(
    private val categoryId: Long?,
    private val months: List<YearMonth>,
) {
    private val totals = months.associateWith { 0L }.toMutableMap()
    private val counts = months.associateWith { 0L }.toMutableMap()
    private val pendingCounts = months.associateWith { 0L }.toMutableMap()
    private val conflictCounts = months.associateWith { 0L }.toMutableMap()

    fun record(month: YearMonth, projection: ExpenseProjection) {
        if (month !in totals) return
        when (projection.budgetStatus) {
            "CONFLICT" -> conflictCounts[month] = Math.addExact(conflictCounts.getValue(month), 1L)
            "PENDING" -> pendingCounts[month] = Math.addExact(pendingCounts.getValue(month), 1L)
            else -> {
                val finalMinor = requireNotNull(projection.finalPersonalMinor)
                totals[month] = Math.addExact(totals.getValue(month), finalMinor)
                counts[month] = Math.addExact(counts.getValue(month), 1L)
            }
        }
    }

    fun build(): CategoryTrendSeries {
        val points = months.map { month ->
            CategoryMonthlyTrendPoint(
                month = month,
                expenseMinor = totals.getValue(month),
                billCount = counts.getValue(month),
                pendingCount = pendingCounts.getValue(month),
                conflictCount = conflictCounts.getValue(month),
            )
        }
        val totalExpense = points.fold(0L) { acc, point -> Math.addExact(acc, point.expenseMinor) }
        val totalPending = points.fold(0L) { acc, point -> Math.addExact(acc, point.pendingCount) }
        val totalConflict = points.fold(0L) { acc, point -> Math.addExact(acc, point.conflictCount) }
        return CategoryTrendSeries(
            categoryId = categoryId,
            points = points,
            totalExpenseMinor = totalExpense,
            averageExpenseMinor = divideRoundHalfUpSigned(totalExpense, months.size.toLong()),
            totalPendingCount = totalPending,
            totalConflictCount = totalConflict,
        )
    }
}

internal fun emptyCategoryTrendSeries(categoryId: Long?, months: List<YearMonth>): CategoryTrendSeries =
    CategorySeriesAccumulator(categoryId, months).build()

internal fun computeCategorySixMonthTrend(
    months: List<YearMonth>,
    rootCategoryId: Long?,
    expenses: List<ExpenseComponents>,
    categories: List<Category>,
    projectExpense: (ExpenseComponents) -> ExpenseProjection,
): CategorySixMonthTrend = computeCategorySixMonthTrend(
    months = months,
    rootCategoryId = rootCategoryId,
    expenses = expenses,
    categories = categories,
    period = StatisticsPeriod.Month(months.last()),
    projectExpense = projectExpense,
)

internal fun computeCategorySixMonthTrend(
    months: List<YearMonth>,
    rootCategoryId: Long?,
    expenses: List<ExpenseComponents>,
    categories: List<Category>,
    period: StatisticsPeriod,
    projectExpense: (ExpenseComponents) -> ExpenseProjection,
): CategorySixMonthTrend {
    require(months.isNotEmpty()) { "趋势区间不能为空" }
    val monthSet = months.toSet()
    val categoriesById = categories.associateBy { it.id }
    val seenExpenseIds = HashSet<Long>(expenses.size)
    val rootAccumulator = CategorySeriesAccumulator(rootCategoryId, months)
    val subAccumulators = mutableMapOf<Long, CategorySeriesAccumulator>()

    expenses.forEach { component ->
        check(seenExpenseIds.add(component.expenseId)) { "重复消费记录: ${component.expenseId}" }
        if (component.excludeFromStats) return@forEach
        val projection = projectExpense(component)
        val month = YearMonth.from(LocalDate.parse(projection.expenseDate))
        if (month !in monthSet) return@forEach
        val resolvedRoot = rootCategoryIdFor(component.categoryId, categoriesById)
        if (resolvedRoot != rootCategoryId) return@forEach
        rootAccumulator.record(month, projection)
        if (rootCategoryId != null && component.categoryId != null) {
            subAccumulators.getOrPut(component.categoryId) {
                CategorySeriesAccumulator(component.categoryId, months)
            }.record(month, projection)
        }
    }

    return CategorySixMonthTrend(
        endMonth = months.last(),
        rootCategoryId = rootCategoryId,
        rootSeries = rootAccumulator.build(),
        subcategorySeries = subAccumulators.mapValues { (_, acc) -> acc.build() },
        period = period,
    )
}

internal fun computeExpenseCategoryDetailSnapshot(
    endMonth: YearMonth,
    rootCategoryId: Long?,
    rows: List<PeriodDetailRow>,
    categories: List<Category>,
    projectExpense: (ExpenseComponents) -> ExpenseProjection,
): ExpenseCategoryDetailSnapshot = computeExpenseCategoryDetailSnapshot(
    period = StatisticsPeriod.Month(endMonth),
    rootCategoryId = rootCategoryId,
    rows = rows,
    categories = categories,
    projectExpense = projectExpense,
)

internal fun computeExpenseCategoryDetailSnapshot(
    period: StatisticsPeriod,
    rootCategoryId: Long?,
    rows: List<PeriodDetailRow>,
    categories: List<Category>,
    projectExpense: (ExpenseComponents) -> ExpenseProjection,
): ExpenseCategoryDetailSnapshot {
    val months = periodTrendMonths(period)
    val (periodStart, periodEnd) = statisticsPeriodRange(period)
    val startText = periodStart.toString()
    val endText = periodEnd.toString()
    val projectedById = HashMap<Long, ExpenseProjection>(rows.size)
    fun cachedProject(component: ExpenseComponents): ExpenseProjection =
        projectedById.getOrPut(component.expenseId) { projectExpense(component) }

    val periodExpenseRows = ArrayList<PeriodDetailRow>(rows.size)
    val expenseComponents = ArrayList<ExpenseComponents>(rows.size)
    rows.forEach { row ->
        val rawTx = row.entry.transaction
        if (rawTx.type != "EXPENSE" || rawTx.excludeFromStats) return@forEach
        val checkedTx = row.checkedEntry().transaction
        if (checkedTx.excludeFromStats) return@forEach
        val components = row.checkedExpenseComponents()
        if (components.excludeFromStats) return@forEach
        expenseComponents += components
        if (components.expenseDate >= startText && components.expenseDate < endText) {
            periodExpenseRows += row
        }
    }
    val details = computePeriodStatisticDetails(period, periodExpenseRows, categories, ::cachedProject)
    val trend = computeCategorySixMonthTrend(
        months = months,
        rootCategoryId = rootCategoryId,
        expenses = expenseComponents,
        categories = categories,
        period = period,
        projectExpense = ::cachedProject,
    )
    return ExpenseCategoryDetailSnapshot(
        month = details.month,
        rootCategoryId = rootCategoryId,
        details = details,
        trend = trend,
        period = period,
    )
}

internal fun formatMom(current: Long, previous: Long?): Pair<String, Boolean?> {
    if (previous == null || previous <= 0L) return "—" to null
    val diff = BigInteger.valueOf(current).subtract(BigInteger.valueOf(previous))
    if (diff.signum() == 0) return "0.00%" to null
    val absDiff = diff.abs()
    val den = BigInteger.valueOf(previous)
    val two = BigInteger.valueOf(2L)
    val bps = absDiff.multiply(BigInteger.valueOf(10_000L)).multiply(two)
        .add(den)
        .divide(den.multiply(two))
    val percent = bps.toBigDecimal(2).toPlainString()
    val isIncrease = diff.signum() > 0
    return "${if (isIncrease) "↑" else "↓"} $percent%" to isIncrease
}

internal fun divideRoundHalfUpSigned(numerator: Long, divisor: Long): Long {
    require(divisor > 0L)
    if (numerator == 0L) return 0L
    val num = BigInteger.valueOf(numerator)
    val den = BigInteger.valueOf(divisor)
    val two = BigInteger.valueOf(2L)
    val absResult = num.abs().multiply(two).add(den).divide(den.multiply(two))
    return if (num.signum() < 0) absResult.negate().longValueExact() else absResult.longValueExact()
}

internal fun statisticsMonthRange(month: YearMonth): Pair<LocalDate, LocalDate> =
    month.atDay(1) to month.plusMonths(1).atDay(1)

internal fun statisticsYearRange(year: Int): Pair<LocalDate, LocalDate> {
    require(year in StatisticsPeriod.MIN_STATISTICS_YEAR..StatisticsPeriod.MAX_STATISTICS_YEAR) { "统计年份超出范围" }
    return LocalDate.of(year, 1, 1) to LocalDate.of(year + 1, 1, 1)
}

internal fun statisticsPeriodRange(period: StatisticsPeriod): Pair<LocalDate, LocalDate> = when (period) {
    is StatisticsPeriod.Month -> statisticsMonthRange(period.yearMonth)
    is StatisticsPeriod.Year -> statisticsYearRange(period.year)
}

internal fun externalFlows(entries: List<CheckedStatisticsEntry>): Pair<Long, Long> {
    var inflow = 0L
    var outflow = 0L
    entries.filter { it.businessType in setOf("INCOME", "EXPENSE", "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT") }
        .forEach { row ->
            check(row.storageType == "integer") { "流水金额存储类型异常" }
            if (row.amountMinor > 0) inflow = Math.addExact(inflow, row.amountMinor)
            if (row.amountMinor < 0) outflow = Math.addExact(outflow, Math.negateExact(row.amountMinor))
        }
    return inflow to outflow
}

internal fun rootCategoryIdFor(categoryId: Long?, byId: Map<Long, Category>): Long? {
    var root = categoryId
    val seen = mutableSetOf<Long>()
    while (root != null) {
        check(seen.add(root)) { "分类层级异常" }
        root = requireNotNull(byId[root]) { "分类不存在" }.parentId ?: break
    }
    return root
}

internal fun fullCategoryRanking(
    items: List<Pair<Long?, Long>>,
    categories: List<Category>,
): List<CategoryRank> {
    val byId = categories.associateBy { it.id }
    val amounts = mutableMapOf<Long?, Long>()
    val counts = mutableMapOf<Long?, Long>()
    var total = 0L
    items.forEach { (categoryId, amount) ->
        if (amount == 0L) return@forEach
        require(amount > 0L) { "分类统计金额不能为负" }
        val root = rootCategoryIdFor(categoryId, byId)
        amounts[root] = Math.addExact(amounts[root] ?: 0L, amount)
        counts[root] = Math.addExact(counts[root] ?: 0L, 1L)
        total = Math.addExact(total, amount)
    }
    if (amounts.isEmpty() || total == 0L) return emptyList()
    return amounts.map { (id, amount) ->
        val category = id?.let { byId.getValue(it) }
        val bps = roundRatioHalfUp(amount, total, 10_000L)
        val tenths = roundRatioHalfUp(amount, total, 1_000L)
        CategoryRank(
            categoryId = id,
            name = category?.name ?: "未分类",
            amountMinor = amount,
            iconKey = category?.iconKey,
            shareBasisPoints = bps,
            percentText = "${tenths / 10}.${tenths % 10}%",
            billCount = counts[id] ?: 0L,
        )
    }.sortedWith(compareByDescending<CategoryRank> { it.amountMinor }.thenBy { it.categoryId ?: Long.MIN_VALUE })
}

internal fun subcategoryRanking(
    rootCategoryId: Long?,
    items: List<Pair<Long?, Long>>,
    categories: List<Category>,
): List<SubcategoryRank> {
    if (rootCategoryId == null) return emptyList()
    val byId = categories.associateBy { it.id }
    val amounts = mutableMapOf<Long?, Long>()
    val counts = mutableMapOf<Long?, Long>()
    var total = 0L
    items.forEach { (categoryId, amount) ->
        if (amount <= 0L) return@forEach
        val root = rootCategoryIdFor(categoryId, byId)
        if (root == rootCategoryId) {
            amounts[categoryId] = Math.addExact(amounts[categoryId] ?: 0L, amount)
            counts[categoryId] = Math.addExact(counts[categoryId] ?: 0L, 1L)
            total = Math.addExact(total, amount)
        }
    }
    if (total == 0L || amounts.isEmpty()) return emptyList()
    val hasChildren = amounts.keys.any { it != null && it != rootCategoryId }
    val rootName = byId[rootCategoryId]?.name ?: "未分类"
    return amounts.map { (id, amount) ->
        val isDirect = id == rootCategoryId
        val label = if (isDirect) {
            if (hasChildren) "$rootName（直属）" else rootName
        } else {
            byId[id]?.name ?: rootName
        }
        val bps = roundRatioHalfUp(amount, total, 10_000L)
        val tenths = roundRatioHalfUp(amount, total, 1_000L)
        SubcategoryRank(
            categoryId = id,
            name = label,
            amountMinor = amount,
            shareBasisPoints = bps,
            percentText = "${tenths / 10}.${tenths % 10}%",
            billCount = counts[id] ?: 0L,
            isRootDirect = isDirect,
        )
    }.sortedWith(compareByDescending<SubcategoryRank> { it.amountMinor }.thenBy { it.categoryId ?: Long.MIN_VALUE })
}

internal fun categoryRanking(expenses: List<Pair<Long?, Long>>, categories: List<Category>): List<CategoryRank> {
    val rows = fullCategoryRanking(expenses, categories)
    if (rows.size <= 10) return rows
    val unclassified = rows.firstOrNull { it.categoryId == null }
    val visible = if (unclassified != null && unclassified !in rows.take(10))
        (rows.filter { it.categoryId != null }.take(9) + unclassified)
            .sortedWith(compareByDescending<CategoryRank> { it.amountMinor }.thenBy { it.categoryId ?: Long.MIN_VALUE })
    else rows.take(10)
    val total = rows.fold(0L) { acc, row -> Math.addExact(acc, row.amountMinor) }
    val other = rows.filterNot { it in visible }.fold(0L) { sum, row -> Math.addExact(sum, row.amountMinor) }
    val otherCount = rows.filterNot { it in visible }.fold(0L) { sum, row -> Math.addExact(sum, row.billCount) }
    val bps = if (total > 0L) roundRatioHalfUp(other, total, 10_000L) else 0L
    val tenths = if (total > 0L) roundRatioHalfUp(other, total, 1_000L) else 0L
    return visible + CategoryRank(
        categoryId = -1,
        name = "其他",
        amountMinor = other,
        shareBasisPoints = bps,
        percentText = "${tenths / 10}.${tenths % 10}%",
        billCount = otherCount,
    )
}

internal fun roundRatioHalfUp(numerator: Long, denominator: Long, scale: Long): Long {
    require(numerator >= 0L && denominator > 0L && scale > 0L)
    val num = BigInteger.valueOf(numerator)
    val den = BigInteger.valueOf(denominator)
    val scl = BigInteger.valueOf(scale)
    val two = BigInteger.valueOf(2L)
    return num.multiply(scl).multiply(two).add(den).divide(den.multiply(two)).longValueExact()
}

internal fun buildShareSlices(ranks: List<CategoryRank>, maxSlices: Int = 6): List<ShareSlice> {
    require(maxSlices >= 2) { "最大扇区数不能小于 2" }
    if (ranks.isEmpty()) return emptyList()
    var totalMinor = 0L
    var existingOtherMinor = 0L
    val regular = mutableListOf<CategoryRank>()
    ranks.forEach { rank ->
        require(rank.amountMinor >= 0L) { "分类支出金额不能为负" }
        totalMinor = Math.addExact(totalMinor, rank.amountMinor)
        if (rank.amountMinor > 0L) {
            if (rank.categoryId == OTHER_SHARE_CATEGORY_ID) {
                existingOtherMinor = Math.addExact(existingOtherMinor, rank.amountMinor)
            } else {
                regular += rank
            }
        }
    }
    if (totalMinor == 0L) return emptyList()
    val sorted = regular.sortedWith(
        compareByDescending<CategoryRank> { it.amountMinor }.thenBy { it.categoryId ?: Long.MIN_VALUE },
    )
    val keepCount = if (sorted.size + (if (existingOtherMinor > 0L) 1 else 0) <= maxSlices) sorted.size else maxSlices - 1
    val visible = sorted.take(keepCount)
    val overflowOther = sorted.drop(keepCount).fold(existingOtherMinor) { total, row ->
        Math.addExact(total, row.amountMinor)
    }
    val combined = if (overflowOther > 0L) {
        visible + CategoryRank(OTHER_SHARE_CATEGORY_ID, "其他", overflowOther, "other")
    } else {
        visible
    }
    return combined.map { row ->
        val basisPoints = roundRatioHalfUp(row.amountMinor, totalMinor, 10_000L)
        val tenths = roundRatioHalfUp(row.amountMinor, totalMinor, 1_000L)
        ShareSlice(
            categoryId = row.categoryId,
            name = row.name,
            amountMinor = row.amountMinor,
            shareBasisPoints = basisPoints,
            percentText = "${tenths / 10}.${tenths % 10}%",
            iconKey = row.iconKey,
        )
    }
}
