package dev.count.ledger

import dev.count.ledger.core.Money
import org.junit.Assert.*
import org.junit.Test

class MoneyTest {
    @Test fun usesIntegerCentsAndDisplaysTwoDecimals() {
        assertEquals(7235L, Money.parse("72.35"))
        assertEquals(10000L, Money.parse("100"))
        assertEquals(1L, Money.parse(".01"))
        assertEquals("87.66", Money.format(8766))
        assertEquals("1.00", Money.format(100))
    }
    @Test fun longBoundariesRoundTripExactly() {
        assertEquals(Long.MAX_VALUE, Money.parse("92233720368547758.07"))
        assertEquals(Long.MIN_VALUE, Money.parse("-92233720368547758.08"))
        assertEquals("-92233720368547758.08", Money.format(Long.MIN_VALUE))
    }
    @Test fun invalidMoneyNeverRoundsOrWraps() {
        for (value in listOf("1.001", "92233720368547758.08", "-92233720368547758.09", "NaN", "1e3", "", "1,000")) {
            assertThrows(IllegalArgumentException::class.java) { Money.parse(value) }
        }
    }
    @Test fun exactArithmeticRejectsOverflow() {
        assertEquals(Long.MAX_VALUE, Money.add(Long.MAX_VALUE - 1, 1))
        assertEquals(Long.MIN_VALUE, Money.subtract(Long.MIN_VALUE + 1, 1))
        assertThrows(ArithmeticException::class.java) { Money.add(Long.MAX_VALUE, 1) }
        assertThrows(ArithmeticException::class.java) { Money.subtract(Long.MIN_VALUE, 1) }
        assertThrows(ArithmeticException::class.java) { Money.negate(Long.MIN_VALUE) }
    }
}
