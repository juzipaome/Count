package dev.count.ledger

import dev.count.ledger.core.BalanceEntry
import dev.count.ledger.core.ExactBalance
import org.junit.Assert.*
import org.junit.Test

class ExactBalanceTest {
    @Test fun openingBoundaryStableOrderAndFutureExclusion() {
        val entries = listOf(BalanceEntry(4, 4, 20, 10), BalanceEntry(3, 3, 10, -30),
            BalanceEntry(1, 1, 9, -100), BalanceEntry(2, 2, 10, -20), BalanceEntry(5, 5, 21, 99))
        assertNull(ExactBalance.current(1000, 10, 9, entries))
        assertEquals(950L, ExactBalance.current(1000, 10, 10, entries))
        assertEquals(listOf(980L, 950L, 960L), ExactBalance.timeline(1000, 10, 20, entries).map { it.balance })
        assertEquals(listOf(2L, 3L, 4L), ExactBalance.timeline(1000, 10, 20, entries).map { it.entry.id })
    }

    @Test fun accumulationStartsFromOpeningWithoutDeltaSubtotal() {
        val entries = listOf(BalanceEntry(1, 1, 10, Long.MAX_VALUE), BalanceEntry(2, 2, 11, 1))
        assertEquals(0L, ExactBalance.current(Long.MIN_VALUE, 10, 11, entries))
        assertThrows(ArithmeticException::class.java) { ExactBalance.current(0, 10, 11, entries) }
    }

    @Test fun intermediateOverflowCannotBeHiddenByLaterEntry() {
        val entries = listOf(BalanceEntry(1, 1, 10, 1), BalanceEntry(2, 2, 11, -1))
        assertThrows(ArithmeticException::class.java) { ExactBalance.current(Long.MAX_VALUE, 10, 11, entries) }
    }

    @Test fun adjustmentDifferenceUsesExactSubtraction() {
        assertEquals(25L, Math.subtractExact(1025L, 1000L))
        assertEquals(-25L, Math.subtractExact(975L, 1000L))
        assertThrows(ArithmeticException::class.java) { Math.subtractExact(Long.MAX_VALUE, Long.MIN_VALUE) }
    }
}
