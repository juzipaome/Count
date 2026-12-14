package dev.count.ledger.data

import dev.count.ledger.core.AaSplit
import dev.count.ledger.core.Money

/** Zero is an unfinished amount in the editor only. */
@kotlinx.serialization.Serializable
data class ReceiptPart(
    val expenseId: Long,
    val amountMinor: Long,
    val expenseVersion: Long,
    val endSettlement: Boolean = false,
) : java.io.Serializable

internal fun List<ReceiptPart>.checkedTotal(capacity: Long): Long {
    val ids = mutableSetOf<Long>()
    return fold(0L) { sum, part ->
        require(ids.add(part.expenseId)) { "同一笔消费不能重复分配" }
        require(part.amountMinor > 0) { "请填写每笔分配金额" }
        require(part.amountMinor <= Money.subtract(capacity, sum)) { "分配总额超过可用到账余额" }
        Money.add(sum, part.amountMinor)
    }
}

internal fun ReceiptExpenseOption.remaining(type: String, existing: Long = 0): Long {
    if (type == "AA_RECEIPT" && aaRemaining == null) return 0L
    val available = Money.add(availableMinor, existing)
    val expected = when (type) {
        "AA_RECEIPT" -> aaRemaining
        "REIMBURSEMENT" -> reimbursementRemaining
        else -> null
    } ?: return available
    val left = Money.add(expected, existing).coerceAtLeast(0)
    return if (type == "REIMBURSEMENT") minOf(left, available) else left
}

internal fun ReceiptExpenseOption.suggested(type: String, existing: Long = 0): Long {
    val left = remaining(type, existing)
    if (type != "AA_RECEIPT") return left
    val count = aaParticipants ?: return if (aaRemaining == null) 0 else left
    return minOf(left, AaSplit(transaction.settlementMinor, count).shareMinor)
}

/** Only crossing a known, positive outstanding amount suggests closing AA. */
internal fun ReceiptExpenseOption.suggestEnd(type: String, amount: Long, prior: Long = 0): Boolean =
    type == "AA_RECEIPT" && aaStatus == "OPEN" && aaRemaining != null && aaRemaining > 0 &&
        amount > prior && Money.subtract(amount, prior) >= aaRemaining
