package dev.count.ledger.core

data class BalanceEntry(val id: Long, val transactionId: Long, val occurredAt: Long, val delta: Long)
data class BalanceAfter(val entry: BalanceEntry, val balance: Long)

object ExactBalance {
    fun timeline(opening: Long, openingAt: Long, asOf: Long, entries: List<BalanceEntry>): List<BalanceAfter> {
        var balance = opening
        return entries.asSequence().filter { it.occurredAt in openingAt..asOf }
            .sortedWith(compareBy(BalanceEntry::occurredAt, BalanceEntry::transactionId, BalanceEntry::id))
            .map { entry ->
                balance = Money.add(balance, entry.delta)
                BalanceAfter(entry, balance)
            }.toList()
    }

    fun current(opening: Long, openingAt: Long, asOf: Long, entries: List<BalanceEntry>): Long? =
        if (asOf < openingAt) null else timeline(opening, openingAt, asOf, entries).lastOrNull()?.balance ?: opening
}
