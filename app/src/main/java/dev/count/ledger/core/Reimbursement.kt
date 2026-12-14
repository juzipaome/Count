package dev.count.ledger.core

// Round once to the nearest cent, without multiplying the entire Long by 100.
internal fun reimbursementMinor(total: Long, percent: Int): Long {
    require(total >= 0 && percent in 1..100)
    val whole = Math.multiplyExact(total / 100, percent.toLong())
    return Money.add(whole, (total % 100 * percent + 50) / 100)
}
