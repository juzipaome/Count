package dev.count.ledger.data

import androidx.room.withTransaction
import dev.count.ledger.core.Money
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine

data class BudgetProgress(val plan: BudgetPlan, val period: BudgetPeriod, val confirmed: Long,
    val pending: Long, val pendingCount: Long, val conflictCount: Long, val remaining: Long,
    val unclassifiedConfirmed: Long, val evidence: Map<Long, ExpenseProjection> = emptyMap())

class BudgetRepository(private val database: LedgerDatabase) {
    private val dao = database.budget()
    private val ledger = LedgerRepository(database)
    private val currentDay = MutableStateFlow(LocalDate.now())
    val today = currentDay.asStateFlow()
    val plans = dao.plans()
    val periods = dao.periods()
    val progress = combine(dao.plans(), dao.periods(), dao.expenses(), database.foundation().categories(), currentDay) {
            plans, periods, expenses, categories, currentDate ->
        val date = currentDate.toString()
        plans.filterNot { it.archived }.mapNotNull { plan ->
            val period = periods.map { it.checked() }.firstOrNull {
                it.planId == plan.id && it.startDate <= date && date < it.endDate
            } ?: return@mapNotNull null
            calculateProgress(plan, period, expenses, categories)
        }
    }

    fun progressForMonth(month: YearMonth) =
        progressForRange(month.atDay(1), month.plusMonths(1).atDay(1))

    internal fun progressForRange(from: LocalDate, until: LocalDate, includeEvidence: Boolean = false) =
        combine(dao.plans(), dao.periods(), dao.expenses(), database.foundation().categories()) {
                plans, periods, expenses, categories ->
            val start = from.toString()
            val end = until.toString()
            plans.filter { !it.archived }.flatMap { plan ->
                periods.map { it.checked() }.filter { it.planId == plan.id && it.startDate < end && it.endDate > start }
                    .map { calculateProgress(plan, it, expenses, categories,
                        maxOf(it.startDate, start), minOf(it.endDate, end), includeEvidence) }
            }
        }

    private fun calculateProgress(plan: BudgetPlan, period: BudgetPeriod, expenses: List<ExpenseComponents>,
                                  categories: List<Category>, from: String = period.startDate,
                                  until: String = period.endDate, includeEvidence: Boolean = false): BudgetProgress {
        val evidence = if (includeEvidence) mutableMapOf<Long, ExpenseProjection>() else null
        val budgetExpenses = expenses.filterNot { it.excludeFromBudget }
        val ids = if (plan.scopeType == "CATEGORY") categoryIds(plan.categoryId!!, categories) else emptySet()
        var confirmed = 0L
        var pending = 0L
        var pendingCount = 0L
        var conflictCount = 0L
        budgetExpenses.filter { it.expenseDate >= from &&
            it.expenseDate < until && (plan.scopeType == "TOTAL" || it.categoryId in ids) }
            .forEach { component ->
                val value = with(ledger) { component.project() }
                evidence?.put(component.expenseId, value)
                when (value.budgetStatus) {
                    "FINAL" -> confirmed = Math.addExact(confirmed, value.finalPersonalMinor!!)
                    "PENDING" -> { pending = Math.addExact(pending, value.temporaryNetMinor); pendingCount = Math.addExact(pendingCount, 1) }
                    else -> conflictCount = Math.addExact(conflictCount, 1)
                }
            }
        var unclassified = 0L
        if (plan.scopeType == "CATEGORY") budgetExpenses.filter { it.expenseDate >= from && it.expenseDate < until && it.categoryId == null }
            .forEach { component ->
                val value = with(ledger) { component.project() }
                if (value.budgetStatus == "FINAL") unclassified = Math.addExact(unclassified, value.finalPersonalMinor!!)
            }
        return BudgetProgress(plan, period, confirmed, pending, pendingCount, conflictCount,
            Math.subtractExact(period.limitMinor, confirmed), unclassified, evidence.orEmpty())
    }

    suspend fun save(original: BudgetPlan?, name: String, scope: String,
        categoryId: Long?, cycle: String, start: LocalDate, end: LocalDate, amount: String) = database.withTransaction {
        require(name.isNotBlank()) { "请填写预算名称" }
        require(scope == "TOTAL" || scope == "CATEGORY") { "预算范围无效" }
        require(cycle == "MONTH" || cycle == "CUSTOM") { "预算周期无效" }
        require((scope == "TOTAL" && categoryId == null) || (scope == "CATEGORY" && categoryId != null)) { "请选择支出分类" }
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
