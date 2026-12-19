package dev.count.ledger.data

import java.time.LocalDate
import java.time.YearMonth

internal enum class CalendarDisplayMode(val label: String) {
    BOTH("收支"),
    EXPENSE("支出"),
    INCOME("收入"),
    SURPLUS("结余"),
}

internal enum class CalendarDaySortOrder(val label: String) {
    TIME_DESC("时间倒序"),
    TIME_ASC("时间正序"),
    AMOUNT_DESC("金额从高到低"),
}

internal data class DailyLedgerSummary(
    val date: LocalDate,
    val incomeMinor: Long? = 0L,
    val expenseMinor: Long? = 0L,
    val surplusMinor: Long? = 0L,
    val hasIncome: Boolean = false,
    val hasExpense: Boolean = false,
    val hasConflictExpense: Boolean = false,
    val pendingCount: Int = 0,
    val pendingNetMinor: Long? = 0L,
    val billCount: Int = 0,
) {
    val hasAnyCashflow: Boolean get() = hasIncome || hasExpense
    val hasPendingExpense: Boolean get() = pendingCount > 0
}

internal data class CalendarMonthSnapshot(
    val month: YearMonth,
    val incomeMinor: Long? = 0L,
    val expenseMinor: Long? = 0L,
    val surplusMinor: Long? = 0L,
    val hasIncome: Boolean = false,
    val hasExpense: Boolean = false,
    val hasConflictExpense: Boolean = false,
    val pendingCount: Int = 0,
    val pendingNetMinor: Long? = 0L,
    val daySummaries: Map<LocalDate, DailyLedgerSummary> = emptyMap(),
    val entriesByDate: Map<LocalDate, List<LedgerEntrySummary>> = emptyMap(),
)

/**
 * Aggregates daily income/expense summaries from live [LedgerEntrySummary] entries using Count's
 * exact integer arithmetic rules and statistics exclusions:
 * - Transactions with `excludeFromStats = true` are omitted from income/expense sums.
 * - `ReceiptIncome` contributes ordinary income on the receipt's local date.
 * - Expenses use `ExpenseProjection.temporaryNetMinor` when non-CONFLICT; CONFLICT expenses mark
 *   [DailyLedgerSummary.hasConflictExpense] without inventing confirmed expense totals.
 * - Transfers, balance adjustments, and un-classified receipts do not contribute to income/expense.
 */
internal fun summarizeDailyEntries(
    entries: List<LedgerEntrySummary>,
    returnedExpenses: Map<Long, ExpenseProjection> = emptyMap(),
    incomeContributions: Map<Long, Pair<Long, String?>> = emptyMap(),
): Map<LocalDate, DailyLedgerSummary> {
    if (entries.isEmpty()) return emptyMap()
    val grouped = entries.groupBy { localDateOf(it.transaction) }
    val result = LinkedHashMap<LocalDate, DailyLedgerSummary>(grouped.size)
    grouped.forEach { (date, dayEntries) ->
        result[date] = summarizeSingleDay(date, dayEntries, returnedExpenses, incomeContributions)
    }
    return result
}

internal fun summarizeSingleDay(
    date: LocalDate,
    entries: List<LedgerEntrySummary>,
    returnedExpenses: Map<Long, ExpenseProjection> = emptyMap(),
    incomeContributions: Map<Long, Pair<Long, String?>> = emptyMap(),
): DailyLedgerSummary {
    var incomeMinor: Long? = 0L
    var expenseMinor: Long? = 0L
    var pendingNetMinor: Long? = 0L
    var pendingCount = 0
    var hasIncome = false
    var hasExpense = false
    var hasConflictExpense = false

    entries.forEach { entry ->
        val tx = entry.transaction
        val incomeContribution = incomeContributions[tx.id]?.first
        if (incomeContribution != null) {
            hasIncome = true
            incomeMinor = incomeMinor?.let { acc -> runCatching { Math.addExact(acc, incomeContribution) }.getOrNull() }
        } else {
            when (tx.type) {
                "INCOME" -> if (!tx.excludeFromStats) {
                    hasIncome = true
                    incomeMinor = incomeMinor?.let { acc -> runCatching { Math.addExact(acc, tx.settlementMinor) }.getOrNull() }
                }
                "EXPENSE" -> if (!tx.excludeFromStats) {
                    val projection = returnedExpenses[tx.id]
                    when (projection?.budgetStatus) {
                        "CONFLICT" -> hasConflictExpense = true
                        "PENDING" -> {
                            pendingCount += 1
                            pendingNetMinor = pendingNetMinor?.let { acc ->
                                runCatching { Math.addExact(acc, projection.temporaryNetMinor) }.getOrNull()
                            }
                        }
                        else -> {
                            hasExpense = true
                            val netMinor = projection?.finalPersonalMinor
                                ?: projection?.temporaryNetMinor
                                ?: tx.settlementMinor
                            expenseMinor = expenseMinor?.let { acc -> runCatching { Math.addExact(acc, netMinor) }.getOrNull() }
                        }
                    }
                }
            }
        }
    }

    val surplusMinor = if (incomeMinor != null && expenseMinor != null) {
        runCatching { Math.subtractExact(incomeMinor, expenseMinor) }.getOrNull()
    } else null

    return DailyLedgerSummary(
        date = date,
        incomeMinor = incomeMinor,
        expenseMinor = expenseMinor,
        surplusMinor = surplusMinor,
        hasIncome = hasIncome,
        hasExpense = hasExpense,
        hasConflictExpense = hasConflictExpense,
        pendingCount = pendingCount,
        pendingNetMinor = pendingNetMinor,
        billCount = entries.size,
    )
}

internal fun buildCalendarMonthSnapshot(
    month: YearMonth,
    entries: List<LedgerEntrySummary>,
    returnedExpenses: Map<Long, ExpenseProjection> = emptyMap(),
    incomeContributions: Map<Long, Pair<Long, String?>> = emptyMap(),
): CalendarMonthSnapshot {
    val monthEntries = entries.filter { YearMonth.from(localDateOf(it.transaction)) == month }
    val entriesByDate = monthEntries.groupBy { localDateOf(it.transaction) }
    val daySummaries = LinkedHashMap<LocalDate, DailyLedgerSummary>(entriesByDate.size)
    var totalIncome: Long? = 0L
    var totalExpense: Long? = 0L
    var totalPendingNet: Long? = 0L
    var totalPendingCount = 0
    var hasIncome = false
    var hasExpense = false
    var hasConflict = false

    for ((date, dayList) in entriesByDate) {
        val day = summarizeSingleDay(date, dayList, returnedExpenses, incomeContributions)
        daySummaries[date] = day
        if (day.hasIncome) {
            hasIncome = true
            val curIncome = totalIncome
            val dayIncome = day.incomeMinor
            totalIncome = if (curIncome != null && dayIncome != null) {
                runCatching { Math.addExact(curIncome, dayIncome) }.getOrNull()
            } else null
        }
        if (day.hasExpense) {
            hasExpense = true
            val curExpense = totalExpense
            val dayExpense = day.expenseMinor
            totalExpense = if (curExpense != null && dayExpense != null) {
                runCatching { Math.addExact(curExpense, dayExpense) }.getOrNull()
            } else null
        }
        if (day.pendingCount > 0) {
            totalPendingCount += day.pendingCount
            val curPending = totalPendingNet
            val dayPending = day.pendingNetMinor
            totalPendingNet = if (curPending != null && dayPending != null) {
                runCatching { Math.addExact(curPending, dayPending) }.getOrNull()
            } else null
        }
        if (day.hasConflictExpense) hasConflict = true
    }

    val surplus = if (totalIncome != null && totalExpense != null) {
        runCatching { Math.subtractExact(totalIncome, totalExpense) }.getOrNull()
    } else null

    return CalendarMonthSnapshot(
        month = month,
        incomeMinor = totalIncome,
        expenseMinor = totalExpense,
        surplusMinor = surplus,
        hasIncome = hasIncome,
        hasExpense = hasExpense,
        hasConflictExpense = hasConflict,
        pendingCount = totalPendingCount,
        pendingNetMinor = totalPendingNet,
        daySummaries = daySummaries,
        entriesByDate = entriesByDate,
    )
}

internal fun sortCalendarDayEntries(
    entries: List<LedgerEntrySummary>,
    sortOrder: CalendarDaySortOrder,
    returnedExpenses: Map<Long, ExpenseProjection> = emptyMap(),
    incomeContributions: Map<Long, Pair<Long, String?>> = emptyMap(),
): List<LedgerEntrySummary> {
    if (entries.size <= 1) return entries
    fun effectiveDisplayAmount(entry: LedgerEntrySummary): Long {
        val tx = entry.transaction
        incomeContributions[tx.id]?.first?.let { return it }
        if (tx.type == "EXPENSE") {
            val proj = returnedExpenses[tx.id]
            if (proj != null && proj.budgetStatus != "CONFLICT" && proj.returnedMinor > 0L) {
                return proj.temporaryNetMinor
            }
        }
        return tx.settlementMinor
    }
    return when (sortOrder) {
        CalendarDaySortOrder.TIME_DESC -> entries.sortedWith(
            compareByDescending<LedgerEntrySummary> { it.transaction.occurredAt }
                .thenByDescending { it.transaction.id },
        )
        CalendarDaySortOrder.TIME_ASC -> entries.sortedWith(
            compareBy<LedgerEntrySummary> { it.transaction.occurredAt }
                .thenBy { it.transaction.id },
        )
        CalendarDaySortOrder.AMOUNT_DESC -> entries.sortedWith(
            compareByDescending<LedgerEntrySummary> { effectiveDisplayAmount(it) }
                .thenByDescending { it.transaction.occurredAt }
                .thenByDescending { it.transaction.id },
        )
    }
}
