package dev.count.ledger.data

import androidx.room.withTransaction
import dev.count.ledger.core.Money
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

data class BudgetProgress(val plan: BudgetPlan, val period: BudgetPeriod, val confirmed: Long,
    val pending: Long, val pendingCount: Long, val conflictCount: Long, val remaining: Long,
    val unclassifiedConfirmed: Long, val evidence: Map<Long, ExpenseProjection> = emptyMap())

class BudgetRepository(private val database: LedgerDatabase) {
    private val dao = database.budget()
    private val currentDay = MutableStateFlow(LocalDate.now())
    val today = currentDay.asStateFlow()
    val plans = dao.plans()
    val periods = dao.periods()
    @OptIn(ExperimentalCoroutinesApi::class)
    val progress = currentDay.flatMapLatest { observeProgress(it) }

    fun progressForMonth(month: YearMonth) =
        progressForRange(month.atDay(1), month.plusMonths(1).atDay(1))

    internal fun progressForRange(from: LocalDate, until: LocalDate, includeEvidence: Boolean = false) =
        observeProgress(from, until, includeEvidence)

    // The live view uses entire active periods. Historical queries clip usage to the requested dates.
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeProgress(start: LocalDate, endExclusive: LocalDate? = null, includeEvidence: Boolean = false) =
        combine(plans, periods) { plans, periods ->
            val from = start.toString()
            val until = (endExclusive ?: start.plusDays(1)).toString()
            val byPlan = periods.asSequence().map { it.checked() }
                .filter { it.startDate < until && it.endDate > from }.groupBy { it.planId }
            plans.filterNot { it.archived }.flatMap { plan ->
                byPlan[plan.id].orEmpty().map { period -> plan to period }
            }
        }.distinctUntilChanged().flatMapLatest { active ->
            if (active.isEmpty()) return@flatMapLatest flowOf(emptyList<BudgetProgress>())
            val from = if (endExclusive == null) active.minOf { it.second.startDate } else start.toString()
            val until = endExclusive?.toString() ?: active.maxOf { it.second.endDate }
            val tags = if (active.any { it.first.scopeType == "TAG" }) database.ledger().observeLiveTransactionTags()
                else flowOf(emptyList())
            combine(dao.expenses(from, until), database.foundation().categories(), tags) { expenses, categories, links ->
                active.map { (plan, period) ->
                    val scoped = if (plan.scopeType == "TAG") {
                        val ids = links.filter { it.tagId == plan.tagId }.mapTo(hashSetOf()) { it.transactionId }
                        expenses.filter { it.expenseId in ids }
                    } else expenses
                    calculateProgress(plan, period, scoped, categories, includeEvidence)
                }
            }
        }

    private fun calculateProgress(plan: BudgetPlan, period: BudgetPeriod, expenses: List<ExpenseComponents>,
                                  categories: List<Category>, includeEvidence: Boolean): BudgetProgress {
        val evidence = if (includeEvidence) mutableMapOf<Long, ExpenseProjection>() else null
        val ids = if (plan.scopeType == "CATEGORY") categoryIds(plan.categoryId!!, categories) else null
        var confirmed = 0L
        var pending = 0L
        var pendingCount = 0L
        var conflictCount = 0L
        var unclassified = 0L
        for (component in expenses) {
            if (component.expenseDate < period.startDate || component.expenseDate >= period.endDate) continue
            if (ids != null && component.categoryId != null && component.categoryId !in ids) continue
            val value = component.project()
            if (ids != null && component.categoryId == null) {
                value.finalPersonalMinor?.let { unclassified = Money.add(unclassified, it) }
                continue
            }
            evidence?.put(component.expenseId, value)
            when (value.budgetStatus) {
                "FINAL" -> confirmed = Money.add(confirmed, requireNotNull(value.finalPersonalMinor))
                "PENDING" -> {
                    pending = Money.add(pending, value.temporaryNetMinor)
                    pendingCount = Math.addExact(pendingCount, 1)
                }
                else -> conflictCount = Math.addExact(conflictCount, 1)
            }
        }
        return BudgetProgress(plan, period, confirmed, pending, pendingCount, conflictCount,
            Money.subtract(period.limitMinor, confirmed), unclassified, evidence.orEmpty())
    }

    suspend fun save(original: BudgetPlan?, name: String, scope: String,
        categoryId: Long?, cycle: String, start: LocalDate, end: LocalDate, amount: String) = database.withTransaction {
        require(name.isNotBlank()) { "请填写预算名称" }
        // Existing tag budgets keep their tag. Creation stays limited to total and category.
        require(scope == "TOTAL" || scope == "CATEGORY" || (scope == "TAG" && original?.tagId != null)) { "预算范围无效" }
        require(cycle == "MONTH" || cycle == "CUSTOM") { "预算周期无效" }
        require((scope == "CATEGORY") == (categoryId != null)) { "请选择支出分类" }
        if (categoryId != null) require(database.foundation().category(categoryId)?.direction == "EXPENSE") { "请选择支出分类" }
        val limit = Money.parse(amount)
        require(limit >= 0) { "预算额度不能为负" }
        require(start < end) { "结束日期须晚于开始日期" }
        if (cycle == "MONTH") require(start.dayOfMonth == 1 && end == start.plusMonths(1)) { "每月预算必须是完整自然月" }
        val current = original?.let { dao.allPlans().firstOrNull { plan -> plan.id == it.id } ?: error("预算不存在") }
        if (current != null) require(!current.archived) { "请先恢复预算" }
        if (current != null) require(current.scopeType == scope &&
            current.categoryId == categoryId && current.cycle == cycle) { "范围和周期已锁定，请归档后新建" }
        if (current != null && cycle == "MONTH") require(start == currentDay.value.withDayOfMonth(1)) { "只可编辑当前月额度" }
        val planId = if (current == null) dao.insert(BudgetPlan(name = name.trim(),
            scopeType = scope, categoryId = categoryId, cycle = cycle)) else { dao.update(current.copy(name = name.trim())); current.id }
        val old = dao.planPeriods(planId).map { it.checked() }.let { values ->
            if (cycle == "MONTH") values.firstOrNull { it.startDate == start.toString() } else values.firstOrNull()
        }
        if (current != null && cycle == "CUSTOM") require(old != null) { "自定义预算缺少期间" }
        require(dao.overlaps(planId, start.toString(), end.toString(), old?.id ?: 0) == 0) { "预算期间重叠" }
        val period = BudgetPeriod(old?.id ?: 0, planId, start.toString(), end.toString(), limit)
        if (old == null) dao.insert(period) else dao.update(period)
    }

    suspend fun archive(plan: BudgetPlan, archived: Boolean) = database.withTransaction {
        val current = requireNotNull(dao.allPlans().firstOrNull { it.id == plan.id }) { "预算不存在" }
        if (!archived && current.cycle == "MONTH") ensureMonth(current, currentDay.value)
        dao.update(current.copy(archived = archived))
        if (archived) {
            FoundationRepository.clearPinnedHomeBudgetInTransaction(database.foundation(), current.id)
        }
    }

    suspend fun ensureMonthlyPeriods(today: LocalDate) {
        currentDay.value = today
        database.withTransaction {
            dao.allPlans().filter { !it.archived && it.cycle == "MONTH" }.forEach { plan ->
                ensureMonth(plan, today)
            }
        }
    }

    private suspend fun ensureMonth(plan: BudgetPlan, today: LocalDate) {
        val (start, end) = monthRange(today)
        val periods = dao.planPeriods(plan.id).map { it.checked() }
        if (periods.none { it.startDate == start.toString() }) {
            val latest = requireNotNull(periods.firstOrNull()) { "预算「${plan.name}」缺少历史额度" }
            dao.insert(BudgetPeriod(planId = plan.id, startDate = start.toString(),
                endDate = end.toString(), limitMinor = latest.limitMinor))
        }
    }
}

internal fun categoryIds(id: Long, categories: List<Category>): Set<Long> {
    val ids = mutableSetOf(id)
    while (true) {
        val added = categories.filter { it.parentId in ids }.map { it.id }.filter { ids.add(it) }
        if (added.isEmpty()) return ids
    }
}

internal fun monthRange(today: LocalDate): Pair<LocalDate, LocalDate> {
    val start = today.withDayOfMonth(1)
    return start to start.plusMonths(1)
}
