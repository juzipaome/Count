package dev.count.ledger.ui

import dev.count.ledger.data.SearchDatePreset
import dev.count.ledger.data.TransactionSearchFilter
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal data class ReviewScope(val single: Long?, val filter: TransactionSearchFilter) {
    fun encode(): String = with(filter) {
        JSONArray().put(single).put(query).put(datePreset.name)
            .put(customStartDate?.toString()).put(customEndDate?.toString())
            .put(JSONArray(types.sorted())).put(JSONArray(accountIds.sorted()))
            .put(JSONArray(categoryIds.sorted())).put(JSONArray(tagIds.sorted()))
            .put(minAmountMinor).put(maxAmountMinor).toString()
    }

    fun title() = when {
        single != null -> "单笔收支"
        !filter.isActive() -> "全账本"
        else -> listOfNotNull(filter.query.takeIf { it.isNotBlank() }?.take(24),
            filter.customStartDate?.toString(), filter.customEndDate?.toString(),
            if (filter.hasActiveFilters()) "${filter.activeFilterCount()} 项筛选" else null).joinToString(" · ")
    }

    companion object {
        fun frozen(single: Long?, filter: TransactionSearchFilter, day: LocalDate): ReviewScope {
            val (start, end) = filter.resolvedDateRange(day)
            return ReviewScope(single, if (!filter.hasDateFilter) filter else filter.copy(
                datePreset = SearchDatePreset.CUSTOM, customStartDate = start, customEndDate = end))
        }

        fun decode(meta: JSONObject): ReviewScope {
            val fields = JSONArray(meta.getString("filter"))
            require(fields.length() == 11)
            fun number(i: Int) = if (fields.isNull(i)) null else fields.getLong(i)
            fun ids(i: Int) = fields.getJSONArray(i).let { a -> (0 until a.length()).map { a.getLong(it) }.toSet() }
            fun date(key: String) = if (meta.isNull(key)) null else LocalDate.parse(meta.getString(key))
            val types = fields.getJSONArray(5)
            val preset = SearchDatePreset.valueOf(fields.getString(2))
            val start = date("from")
            val end = date("to")
            require(preset == SearchDatePreset.ALL || start != null || end != null)
            return ReviewScope(number(0), TransactionSearchFilter(fields.getString(1),
                if (preset == SearchDatePreset.ALL) preset else SearchDatePreset.CUSTOM, start, end,
                (0 until types.length()).map { types.getString(it) }.toSet(), ids(6), ids(7), ids(8), number(9), number(10)))
        }
    }
}

internal data class ReviewShortcut(val key: String, val title: String, val summary: String)
