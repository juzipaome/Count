package dev.count.ledger.ui

import dev.count.ledger.core.Money
import dev.count.ledger.data.ReceiptExpenseOption

internal fun paidShares(total: Long, participants: Int?, paid: Long, expected: Long?): String? {
    if (participants == null || participants < 2 || total < participants) return null
    val share = total / participants
    if (expected != share * (participants - 1L) || paid !in 0..expected || paid % share != 0L) return null
    return "已收 ${paid / share}/${participants - 1} 份"
}

internal fun ReceiptExpenseOption.progress(
    type: String,
    amount: Long? = null,
    prior: Long = 0,
    compact: Boolean = false,
): String? {
    val aa = type == "AA_RECEIPT"
    if (!aa && type != "REIMBURSEMENT") return null
    val received = if (aa) aaReceived else reimbursementReceived
    val left = if (aa) aaRemaining else reimbursementRemaining
    val expected = left?.let { Money.add(received, it) }
    val paid = try {
        if (amount == null) received else Money.add(Money.subtract(received, prior), amount)
    } catch (_: ArithmeticException) {
        return "累计回款超出范围"
    }
    val prefix = if (amount != null && amount != prior) "本次后" else ""
    val shares = if (aa) paidShares(transaction.settlementMinor, aaParticipants, paid, expected) else null
    val status = when {
        expected == null -> "预计未填"
        paid > expected -> "超出预计 ${Money.formatDisplay(Money.subtract(paid, expected))}"
        expected == 0L -> "预计 0.00"
        paid == expected -> "已收齐"
        else -> "还差 ${Money.formatDisplay(Money.subtract(expected, paid))}"
    }
    val collected = when {
        shares == null -> "已收 ${Money.formatDisplay(paid)}"
        compact -> shares
        else -> "$shares（${Money.formatDisplay(paid)}）"
    }
    return "$prefix$collected · $status"
}
