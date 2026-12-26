package dev.count.ledger.ui

import dev.count.ledger.data.*

internal data class ReviewClue(val id: Long, val title: String, val reason: String)

// These observations never enter a model prompt or the list of editable suggestions.
internal fun reviewClues(rows: List<TransactionSearchableRecord>, projections: Map<Long, ExpenseProjection>,
                         unassigned: Set<Long>): List<ReviewClue> {
    val hints = linkedMapOf<Long, MutableSet<String>>()
    fun flag(id: Long, reason: String) { hints.getOrPut(id) { linkedSetOf() }.add(reason) }
    val last = mutableMapOf<Pair<String, Long>, BusinessTransaction>()
    val habits = mutableMapOf<String, MutableList<LedgerEntrySummary>>()
    for (row in rows) {
        val tx = row.summary.transaction
        if (tx.id in unassigned) flag(tx.id, when (tx.type) {
            "REFUND" -> "退款尚有未分配金额，请核对原消费"
            "REBATE" -> "返利尚有未分配金额"
            "REIMBURSEMENT" -> "报销到账尚未分配完"
            else -> "AA 到账尚未分配完"
        })
        if (projections[tx.id]?.budgetStatus == "CONFLICT") flag(tx.id, "退款、报销或 AA 分配存在异常")
        if (tx.type != "EXPENSE" && tx.type != "INCOME") continue
        val label = listOfNotNull(tx.merchant, tx.note).joinToString(" ")
        if (listOf("本人转账","提现","转入余额","余额转出","银行卡互转").any { it in label })
            flag(tx.id, "文字提示可能是本人账户划转，请核对是否应为转账")
        if (tx.type == "INCOME" && listOf("退款","返利","报销","AA收款").any { it in label })
            flag(tx.id, "普通收入可能属于返还，请核对与原消费的关联")
        val merchant = MemoryRuleMatcher.merchantKey(tx.merchant) ?: continue
        habits.getOrPut(merchant) { mutableListOf() }.add(row.summary)
        if (tx.timePrecision != "EXACT") continue
        val other = last.put(merchant to tx.settlementMinor, tx) ?: continue
        if (other.id == tx.id || java.time.Duration.between(java.time.Instant.ofEpochMilli(tx.occurredAt),
                java.time.Instant.ofEpochMilli(other.occurredAt)).abs().toMillis() > 120_000L) continue
        val reason = if (other.type != tx.type) "同商户两分钟内有同额反向收支，请核对方向或退款"
            else "同商户两分钟内有同额同方向账单，请核对是否重复"
        flag(tx.id, reason)
        flag(other.id, reason)
    }
    for (group in habits.values) {
        if (group.size < 5) continue
        fun deviations(value: (LedgerEntrySummary) -> Any?, reason: String) {
            val common = group.mapNotNull(value).groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return
            if (common.value * 5L < group.size * 4L) return
            group.filter { value(it) != null && value(it) != common.key }.forEach {
                flag(it.transaction.id, "$reason（同商户 ${group.size} 笔中有 ${common.value} 笔一致）")
            }
        }
        deviations({ it.singleAccountId }, "账户与多数记录不同")
        deviations({ it.transaction.type }, "收支方向与多数记录不同")
    }
    return rows.mapNotNull { row ->
        val tx = row.summary.transaction
        val reasons = hints.remove(tx.id) ?: return@mapNotNull null
        ReviewClue(tx.id, "${localDateOf(tx)} · " + (tx.merchant ?: tx.note ?: typeName(tx.type)).take(32),
            reasons.joinToString("；"))
    }
}
