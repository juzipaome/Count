package dev.count.ledger.ui

import dev.count.ledger.ai.safeLabel
import dev.count.ledger.core.Money
import dev.count.ledger.data.CategoryRank
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.StatisticsPeriod
import dev.count.ledger.data.statisticsDateOf
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class AiStatsData(
    val summary: String,
    val payload: JSONObject,
    val ids: List<Long>,
    val versions: List<Long>,
    val fingerprint: String,
    val signals: List<String>,
)

internal fun spendingSignals(rows: List<LocalBill>): Map<Long, List<String>> {
    val paid = rows.filter { it.direction == "EXPENSE" && !it.pending && it.amountMinor > 0 }
    val result = mutableMapOf<Long, MutableList<String>>()
    fun flag(row: LocalBill, text: String) { result.getOrPut(row.tx.id) { mutableListOf() }.add(text) }
    if (paid.size >= 5) {
        val amounts = LongArray(paid.size) { paid[it].amountMinor }.apply { sort() }
        // Average the two middle values exactly, including half a cent for even samples.
        val lower = amounts[(amounts.size - 1) / 2]
        val upper = amounts[amounts.size / 2]
        val median = (lower.toBigDecimal() + upper.toBigDecimal()).divide(BigDecimal.valueOf(2))
        val threshold = (median * BigDecimal.valueOf(3)).setScale(0, RoundingMode.CEILING)
        if (threshold <= amounts.last().toBigDecimal()) {
            val minimum = threshold.longValueExact()
            val reason = "异常消费候选 · 达范围支出中位数 ¥${median.movePointLeft(2).toPlainString()} 的 3 倍或以上"
            for (bill in paid) if (bill.amountMinor >= minimum) flag(bill, reason)
        }
    }
    paid.filter { !it.tx.merchant.isNullOrBlank() }.groupBy { it.tx.merchant!!.trim().lowercase() to it.amountMinor }
        .values.filter { it.size >= 3 }.forEach { group ->
            val months = group.groupBy { YearMonth.from(it.date) }
            for (start in months.keys) {
                if (start.minusMonths(1) in months) continue
                val run = generateSequence(start) { it.plusMonths(1) }.takeWhile { it in months }.toList()
                if (run.size >= 3) run.forEach { month ->
                    months.getValue(month).forEach { flag(it, "固定开销候选 · 同商户同额连续 ${run.size} 个月出现") }
                }
            }
        }
    return result
}

internal suspend fun loadAiStats(
    repo: FoundationRepository,
    scope: AiStatsScope,
    details: Boolean,
): AiStatsData = withContext(Dispatchers.Default) {
    val start = LocalDate.parse(scope.start)
    val end = LocalDate.parse(scope.end)
    val yearRange = StatisticsPeriod.MIN_STATISTICS_YEAR..StatisticsPeriod.MAX_STATISTICS_YEAR
    require(start <= end && start.year in yearRange && end.year in yearRange)
    require(scope.direction == null || scope.direction == "EXPENSE" || scope.direction == "INCOME")
    require(scope.categoryId == null || scope.categoryId >= 0L)

    val month = YearMonth.from(start)
    val range = repo.statistics.rangeDetails(start, end.plusDays(1), scope.direction, scope.categoryId,
        scope.categoryExact, includeMonthly = true).first()
    val stats = range.total
    val hasExpense = scope.direction != "INCOME"
    val hasIncome = scope.direction != "EXPENSE"
    val category = when (scope.categoryId) {
        null -> null
        AI_STATS_UNCLASSIFIED_CATEGORY_ID -> "未分类"
        else -> safeLabel(stats.categories.firstOrNull { it.id == scope.categoryId }?.name) ?: "所选分类"
    }
    val payload = JSONObject().put("start", scope.start).put("end", scope.end)
        .put("direction", scope.direction).put("category", category)
    if (scope.categoryId != null) payload.put("categoryExact", scope.categoryExact)
    val summary = mutableListOf("${scope.start} 至 ${scope.end}${category?.let { " · $it" }.orEmpty()}")
    if (hasExpense) {
        payload.put("expense", JSONObject()
            .put("confirmedMinor", stats.expenseMinor).put("count", stats.expenseBillCount)
            .put("pendingMinor", stats.pendingNetMinor).put("pendingCount", stats.pendingCount)
            .put("conflictCount", stats.conflictCount).put("categories", stats.expenseRanks.forAnalysis()))
        summary += "已确定支出 ¥${Money.format(stats.expenseMinor)}（${stats.expenseBillCount} 笔）"
        if (stats.pendingCount > 0L) {
            summary += "待结算净额 ¥${Money.format(stats.pendingNetMinor)}（${stats.pendingCount} 笔）"
        }
        if (stats.conflictCount > 0L) summary += "结算异常 ${stats.conflictCount} 笔"
    }
    if (hasIncome) {
        payload.put("income", JSONObject().put("amountMinor", stats.incomeMinor)
            .put("count", stats.incomeBillCount).put("categories", stats.incomeRanks.forAnalysis()))
        summary += "收入 ¥${Money.format(stats.incomeMinor)}（${stats.incomeBillCount} 笔）"
    }
    if (hasExpense && hasIncome) {
        val surplus = Math.subtractExact(stats.incomeMinor, stats.expenseMinor)
        payload.put("surplusMinor", surplus)
        summary += "结余 ¥${Money.format(surplus)}"
    }
    if (range.monthly.isNotEmpty()) {
        val monthly = range.monthly.map { point ->
            JSONObject().put("month", point.month.toString()).apply {
                if (hasExpense) {
                    put("confirmedMinor", point.expenseMinor).put("expenseCount", point.expenseBillCount)
                        .put("pendingMinor", point.pendingNetMinor).put("pendingCount", point.pendingCount)
                        .put("conflictCount", point.conflictCount)
                }
                if (hasIncome) put("incomeMinor", point.incomeMinor).put("incomeCount", point.incomeBillCount)
            }
        }
        payload.put("monthly", JSONArray(monthly))
            .put("monthlyMonthsTotal", ChronoUnit.MONTHS.between(month, YearMonth.from(end)) + 1)
    }

    // Budget progress for a month clips usage to that month but retains the plan period's limit.
    val budgetMatchesScope = !scope.categoryExact || scope.categoryId == null ||
        stats.categories.none { it.parentId == scope.categoryId }
    if (hasExpense && budgetMatchesScope && start == month.atDay(1) && end == month.atEndOfMonth()) {
        val budgets = repo.budget.progressForMonth(month).first()
            .asSequence().filter { scope.categoryId == null || it.plan.categoryId == scope.categoryId }
            .take(6).map { progress ->
                JSONObject().put("name", safeLabel(progress.plan.name)).put("scope", progress.plan.scopeType)
                    .put("periodStart", progress.period.startDate)
                    .put("periodEnd", LocalDate.parse(progress.period.endDate).minusDays(1).toString())
                    .put("limitMinor", progress.period.limitMinor)
                    .put("confirmedInScopeMinor", progress.confirmed)
                    .put("pendingInScopeMinor", progress.pending)
                    .put("pendingCount", progress.pendingCount)
                    .put("conflictCount", progress.conflictCount)
            }.toList()
        if (budgets.isNotEmpty()) payload.put("budgets", JSONArray(budgets))
    }

    val ids = mutableListOf<Long>()
    val versions = mutableListOf<Long>()
    val rows = stats.localBills()
    val observations = spendingSignals(rows).values.flatten()
    val signals = listOf("固定开销", "异常消费").filter { label -> observations.any { it.startsWith(label) } }
    // The digest stays on the device. Replacements and note edits can leave every aggregate unchanged.
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    digest.update(payload.toString().toByteArray())
    for (row in rows.sortedBy { it.tx.id }) {
        val tx = row.tx
        digest.update("${tx.id}/${tx.version}/${row.categoryId}/${row.categoryName}/${row.amountMinor}/${row.settlementStatus};".toByteArray())
    }
    val fingerprint = android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
    if (details) {
        val samples = JSONArray()
        rows.sortedWith(compareByDescending<LocalBill> { it.entry.transaction.occurredAt }
            .thenByDescending { it.entry.transaction.id }).take(20).forEach { row ->
            val tx = row.entry.transaction
            val current = repo.ledger.detail(tx.id)?.takeIf { it.transaction.version == tx.version }
                ?: return@forEach
            ids += tx.id
            versions += tx.version
            val products = current.items.asSequence().mapNotNull { safeLabel(it.productName) }.distinct().take(3).toList()
            samples.put(JSONObject().put("index", ids.size).put("date", statisticsDateOf(tx).toString())
                .put("direction", row.direction).put("amountMinor", row.amountMinor)
                .put("settlementStatus", row.settlementStatus).put("category", safeLabel(row.categoryName))
                .put("merchant", safeLabel(tx.merchant)).put("products", JSONArray(products)))
        }
        payload.put("details", samples).put("detailsTotal", rows.size)
        val repeatedMerchants = stats.expenseEntries.mapNotNull { safeLabel(it.transaction.merchant) }
            .groupBy { it.lowercase() }.values.filter { it.size >= 2 }
            .sortedWith(compareByDescending<List<String>> { it.size }.thenBy { it.first() })
            .take(6).map { JSONObject().put("name", it.first()).put("count", it.size) }
        if (repeatedMerchants.isNotEmpty()) payload.put("repeatExpenseMerchants", JSONArray(repeatedMerchants))
    }
    AiStatsData(summary.joinToString("\n"), payload, ids, versions, fingerprint, signals)
}

private fun List<CategoryRank>.forAnalysis() = JSONArray(take(8).map { rank ->
    JSONObject().put("name", safeLabel(rank.name) ?: "分类")
        .put("amountMinor", rank.amountMinor).put("count", rank.billCount)
})
