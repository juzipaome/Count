package dev.count.ledger.core

/** Participants include the payer, who absorbs any remainder in cents. */
internal class AaSplit(totalMinor: Long, val participants: Int) {
    init {
        require(participants >= 2) { "平摊至少需要两人" }
        require(totalMinor >= participants) { "每人不足 0.01，请改用手动金额" }
    }

    val shareMinor = totalMinor / participants
    val expectedMinor = Math.multiplyExact(shareMinor, participants - 1L)
    val payerMinor = Math.subtractExact(totalMinor, expectedMinor)

    fun nextShareMinor(receivedMinor: Long): Long {
        require(receivedMinor >= 0)
        return minOf(shareMinor, Math.subtractExact(expectedMinor, receivedMinor).coerceAtLeast(0))
    }
}
