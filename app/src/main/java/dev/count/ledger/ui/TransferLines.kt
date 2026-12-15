package dev.count.ledger.ui

internal enum class TransferLines(val sourceBelowTime: Boolean, val targetBelowSource: Boolean) {
    INLINE(false, false),
    ROUTE_BELOW(true, false),
    TARGET_BELOW(false, true),
    STACKED(true, true),
}

// Widths include the gap after the clock and the arrow with its surrounding space.
internal fun transferLines(width: Int, time: Int, source: Int, target: Int): TransferLines = when {
    time + source + target <= width -> TransferLines.INLINE
    source + target <= width -> TransferLines.ROUTE_BELOW
    time + source <= width -> TransferLines.TARGET_BELOW
    else -> TransferLines.STACKED
}
