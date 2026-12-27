package dev.count.ledger.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.count.ledger.core.Money
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

enum class SearchDatePreset(val label: String) {
    ALL("全部时间"),
    THIS_MONTH("本月"),
    LAST_MONTH("上月"),
    LAST_3_MONTHS("近3个月"),
    THIS_YEAR("今年"),
    CUSTOM("自定义"),
}

data class TransactionSearchFilter(
    val query: String = "",
    val datePreset: SearchDatePreset = SearchDatePreset.ALL,
    val customStartDate: LocalDate? = null,
    val customEndDate: LocalDate? = null,
    val types: Set<String> = emptySet(),
    val accountIds: Set<Long> = emptySet(),
    val categoryIds: Set<Long> = emptySet(),
    val tagIds: Set<Long> = emptySet(),
    val minAmountMinor: Long? = null,
    val maxAmountMinor: Long? = null,
) {
    val hasDateFilter: Boolean
        get() = datePreset != SearchDatePreset.ALL &&
            (datePreset != SearchDatePreset.CUSTOM || customStartDate != null || customEndDate != null)

    val hasAmountFilter: Boolean
        get() = minAmountMinor != null || maxAmountMinor != null

    fun activeFilterCount(amountsHidden: Boolean = false): Int {
        var count = 0
        if (hasDateFilter) count++
        if (types.isNotEmpty()) count++
        if (accountIds.isNotEmpty()) count++
        if (categoryIds.isNotEmpty()) count++
        if (tagIds.isNotEmpty()) count++
        if (!amountsHidden && hasAmountFilter) count++
        return count
    }

    fun hasActiveFilters(amountsHidden: Boolean = false): Boolean = activeFilterCount(amountsHidden) > 0

    fun isActive(amountsHidden: Boolean = false): Boolean =
        query.isNotBlank() || hasActiveFilters(amountsHidden)

    fun tokenizeQuery(): List<String> =
        query.trim()
            .split(Regex("\\s+"))
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

    fun resolvedDateRange(today: LocalDate): Pair<LocalDate?, LocalDate?> = when (datePreset) {
        SearchDatePreset.ALL -> null to null
        SearchDatePreset.THIS_MONTH -> today.withDayOfMonth(1) to today.withDayOfMonth(today.lengthOfMonth())
        SearchDatePreset.LAST_MONTH -> {
            val previous = today.minusMonths(1)
            previous.withDayOfMonth(1) to previous.withDayOfMonth(previous.lengthOfMonth())
        }
        SearchDatePreset.LAST_3_MONTHS -> today.minusMonths(3).plusDays(1) to today
        SearchDatePreset.THIS_YEAR -> LocalDate.of(today.year, 1, 1) to LocalDate.of(today.year, 12, 31)
        SearchDatePreset.CUSTOM -> customStartDate to customEndDate
    }

    fun clearFiltersKeepingQuery(): TransactionSearchFilter = TransactionSearchFilter(query = query)
}

data class TransactionSearchableRecord(
    val summary: LedgerEntrySummary,
    val parentCategoryId: Long? = null,
    val parentCategoryName: String? = null,
    val itemNames: List<String> = emptyList(),
    val tagIds: Set<Long> = emptySet(),
    val tagNames: List<String> = emptyList(),
)

data class TransactionSearchSummary(
    val count: Int = 0,
    val expenseMinor: Long? = 0L,
    val incomeMinor: Long? = 0L,
    val hasExpense: Boolean = false,
    val hasIncome: Boolean = false,
)

data class TransactionSearchResult(
    val entries: List<LedgerEntrySummary> = emptyList(),
    val summary: TransactionSearchSummary = TransactionSearchSummary(),
    val error: String? = null,
)

internal fun localDateOf(transaction: BusinessTransaction): LocalDate =
    Instant.ofEpochMilli(transaction.occurredAt)
        .atOffset(ZoneOffset.ofTotalSeconds(transaction.utcOffsetMin * 60))
        .toLocalDate()

internal fun expandSelectedCategoryIds(
    selectedCategoryIds: Set<Long>,
    categories: List<Category>,
): Set<Long> {
    if (selectedCategoryIds.isEmpty()) return emptySet()
    val expanded = selectedCategoryIds.toMutableSet()
    val childrenByParent = categories.filter { it.parentId != null }.groupBy { it.parentId!! }
    selectedCategoryIds.forEach { selected ->
        childrenByParent[selected]?.forEach { child -> expanded.add(child.id) }
    }
    return expanded
}

internal fun matchingTransactions(
    records: List<TransactionSearchableRecord>,
    filter: TransactionSearchFilter,
    categories: List<Category>,
    returnedExpenses: Map<Long, ExpenseProjection>,
    receiptIncomes: Map<Long, ReceiptIncome>,
    today: LocalDate,
    amountsHidden: Boolean,
): List<TransactionSearchableRecord> {
    val tokens = filter.tokenizeQuery()
    val (startDate, endDate) = filter.resolvedDateRange(today)
    val expandedCategories = expandSelectedCategoryIds(filter.categoryIds, categories)
    val minAmount = if (amountsHidden) null else filter.minAmountMinor
    val maxAmount = if (amountsHidden) null else filter.maxAmountMinor

    return records.filter { record ->
        val summary = record.summary
        val tx = summary.transaction

        if (filter.types.isNotEmpty() && tx.type !in filter.types) {
            return@filter false
        }

        if (startDate != null || endDate != null) {
            val txDate = localDateOf(tx)
            if (startDate != null && txDate.isBefore(startDate)) return@filter false
            if (endDate != null && txDate.isAfter(endDate)) return@filter false
        }

        if (filter.accountIds.isNotEmpty()) {
            val touched = buildSet {
                summary.singleAccountId?.let(::add)
                summary.transferFromAccountId?.let(::add)
                summary.transferToAccountId?.let(::add)
            }
            if (touched.none { it in filter.accountIds }) return@filter false
        }

        if (expandedCategories.isNotEmpty()) {
            val categoryId = tx.categoryId
            val receiptIncomeCategoryId = receiptIncomes[tx.id]?.categoryId
            val matchedCategory = (categoryId != null && categoryId in expandedCategories) ||
                (receiptIncomeCategoryId != null && receiptIncomeCategoryId in expandedCategories)
            if (!matchedCategory) return@filter false
        }

        if (filter.tagIds.isNotEmpty()) {
            if (record.tagIds.none { it in filter.tagIds }) return@filter false
        }

        if (minAmount != null && tx.settlementMinor < minAmount) {
            return@filter false
        }
        if (maxAmount != null && tx.settlementMinor > maxAmount) {
            return@filter false
        }

        if (tokens.isNotEmpty()) {
            val haystack = buildList {
                tx.note?.takeIf { it.isNotBlank() }?.let(::add)
                tx.merchant?.takeIf { it.isNotBlank() }?.let(::add)
                summary.categoryName?.takeIf { it.isNotBlank() }?.let(::add)
                record.parentCategoryName?.takeIf { it.isNotBlank() }?.let(::add)
                summary.accountName?.takeIf { it.isNotBlank() }?.let(::add)
                summary.targetAccountName?.takeIf { it.isNotBlank() }?.let(::add)
                tx.locationName?.takeIf { it.isNotBlank() }?.let(::add)
                tx.locationAddress?.takeIf { it.isNotBlank() }?.let(::add)
                record.itemNames.forEach { if (it.isNotBlank()) add(it) }
                record.tagNames.forEach { if (it.isNotBlank()) add(it) }
                if (!amountsHidden) {
                    add(Money.format(tx.settlementMinor))
                    returnedExpenses[tx.id]
                        ?.takeIf { it.budgetStatus != "CONFLICT" && it.returnedMinor > 0L }
                        ?.let { add(Money.format(it.temporaryNetMinor)) }
                    receiptIncomes[tx.id]?.let { add(Money.format(it.amountMinor)) }
                }
            }.map { it.lowercase() }

            if (tokens.any { token -> haystack.none { field -> field.contains(token) } }) {
                return@filter false
            }
        }

        true
    }
}

internal fun filterAndSummarizeTransactions(
    records: List<TransactionSearchableRecord>,
    filter: TransactionSearchFilter,
    categories: List<Category>,
    returnedExpenses: Map<Long, ExpenseProjection>,
    receiptIncomes: Map<Long, ReceiptIncome>,
    today: LocalDate,
    amountsHidden: Boolean,
): TransactionSearchResult {
    val matched = matchingTransactions(records, filter, categories, returnedExpenses, receiptIncomes, today, amountsHidden)
        .map { it.summary }

    var expenseMinor: Long? = 0L
    var incomeMinor: Long? = 0L
    var hasExpense = false
    var hasIncome = false

    matched.forEach { entry ->
        val tx = entry.transaction
        val incomeContribution = receiptIncomes[tx.id]?.amountMinor
        if (incomeContribution != null) {
            hasIncome = true
            incomeMinor = incomeMinor?.let { runCatching { Math.addExact(it, incomeContribution) }.getOrNull() }
        } else when (tx.type) {
            "EXPENSE" -> {
                hasExpense = true
                val projection = returnedExpenses[tx.id]
                val displayAmount = if (projection != null && projection.budgetStatus != "CONFLICT" && projection.returnedMinor > 0L) {
                    projection.temporaryNetMinor
                } else {
                    tx.settlementMinor
                }
                expenseMinor = expenseMinor?.let { runCatching { Math.addExact(it, displayAmount) }.getOrNull() }
            }
            "INCOME" -> {
                hasIncome = true
                incomeMinor = incomeMinor?.let { runCatching { Math.addExact(it, tx.settlementMinor) }.getOrNull() }
            }
        }
    }

    return TransactionSearchResult(
        entries = matched,
        summary = TransactionSearchSummary(
            count = matched.size,
            expenseMinor = if (hasExpense) expenseMinor else 0L,
            incomeMinor = if (hasIncome) incomeMinor else 0L,
            hasExpense = hasExpense,
            hasIncome = hasIncome,
        ),
    )
}

internal const val MAX_SEARCH_HISTORY_ITEMS = 10

internal fun updateSearchHistory(
    current: List<String>,
    rawQuery: String,
    maxSize: Int = MAX_SEARCH_HISTORY_ITEMS,
): List<String> {
    val normalized = rawQuery.trim()
    if (normalized.isEmpty()) return current
    return buildList {
        add(normalized)
        current.forEach { existing ->
            if (!existing.equals(normalized, ignoreCase = true) && size < maxSize) {
                add(existing)
            }
        }
    }
}

internal fun removeSearchHistory(
    current: List<String>,
    target: String,
): List<String> = current.filterNot { it == target }

class SearchHistoryPrefs internal constructor(
    private val prefs: SharedPreferences,
) {
    constructor(
        context: Context,
        prefsName: String = PREFS_NAME,
    ) : this((context.applicationContext ?: context).getSharedPreferences(prefsName, Context.MODE_PRIVATE))

    private val lock = Any()
    private val _history = MutableStateFlow(readLocked())
    val history: StateFlow<List<String>> = _history.asStateFlow()

    fun record(query: String) {
        synchronized(lock) {
            val next = updateSearchHistory(_history.value, query)
            if (next != _history.value) {
                writeLocked(next)
                _history.value = next
            }
        }
    }

    fun remove(query: String) {
        synchronized(lock) {
            val next = removeSearchHistory(_history.value, query)
            if (next != _history.value) {
                writeLocked(next)
                _history.value = next
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            if (_history.value.isNotEmpty()) {
                prefs.edit { remove(KEY_HISTORY) }
                _history.value = emptyList()
            }
        }
    }

    private fun readLocked(): List<String> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList<String> {
                for (index in 0 until array.length()) {
                    val value = array.optString(index, "").trim()
                    if (value.isNotEmpty() && none { it.equals(value, ignoreCase = true) }) {
                        add(value)
                        if (size >= MAX_SEARCH_HISTORY_ITEMS) break
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeLocked(values: List<String>) {
        val array = JSONArray()
        values.take(MAX_SEARCH_HISTORY_ITEMS).forEach(array::put)
        prefs.edit { putString(KEY_HISTORY, array.toString()) }
    }

    companion object {
        private const val PREFS_NAME = "count_search_history_prefs"
        private const val KEY_HISTORY = "recent_queries_v1"
    }
}
