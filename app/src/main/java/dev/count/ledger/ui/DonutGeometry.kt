package dev.count.ledger.ui

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/** Angles increase clockwise from twelve o'clock. Drawing and tapping use these same arcs. */
internal data class DonutArc(
    val index: Int,
    val start: Float,
    val sweep: Float,
    val outerRadius: Float,
    val stroke: Float,
)

internal fun donutArcs(
    amounts: List<Long>,
    outerRadius: Float,
    stroke: Float,
    gap: Float,
    selectedIndex: Int?,
    emphasis: Float,
): List<DonutArc> {
    val visible = amounts.indices.filter { amounts[it] > 0L }
    if (visible.isEmpty() || outerRadius <= stroke) return emptyList()
    val radius = outerRadius - stroke / 2f
    val gapDegrees = if (visible.size == 1) 0.0 else Math.toDegrees((gap / radius).toDouble()).coerceAtLeast(0.5)
    val available = (360.0 - gapDegrees * visible.size).coerceAtLeast(1.0)
    val sweeps = computeDonutSweepAngles(visible.map { amounts[it] }, available)
    var start = 0f
    return visible.mapIndexed { position, index ->
        val width = if (index == selectedIndex) (stroke + emphasis).coerceAtMost(outerRadius) else stroke
        val arc = DonutArc(index, start, sweeps[position], outerRadius, width)
        start += arc.sweep + gapDegrees.toFloat()
        arc
    }
}

// Expand radially only: the angular gap must not select either neighbor.
internal fun List<DonutArc>.sliceAt(dx: Float, dy: Float, tolerance: Float = 0f): Int? {
    val distance = hypot(dx, dy)
    val angle = (Math.toDegrees(atan2(dx.toDouble(), -dy.toDouble())) + 360.0) % 360.0
    return firstOrNull { arc ->
        distance > 0f && distance in (arc.outerRadius - arc.stroke - tolerance)..(arc.outerRadius + tolerance) &&
            angle >= arc.start && angle < arc.start + arc.sweep
    }?.index
}

// Try the widest chord, then recalculate for the height of the wrapped text.
// Return null when the safe center cannot fit the content; use full card width below instead.
internal fun donutSummaryWidth(hole: Int, minWidth: Int, contentHeight: (Int) -> Int): Int? {
    var width = hole
    repeat(4) {
        if (width <= 0 || width < minWidth) return null
        val height = contentHeight(width)
        if (height >= hole) return null
        val chord = sqrt(hole.toDouble() * hole - height.toDouble() * height).toInt()
        if (width <= chord) return width
        width = chord
    }
    return null
}

internal fun computeDonutSweepAngles(
    amounts: List<Long>,
    availableDegrees: Double,
    minSweepDegrees: Double = 2.0,
): List<Float> {
    val positive = amounts.indices.filter { amounts[it] > 0L }
    if (positive.isEmpty()) return List(amounts.size) { 0f }
    val floor = minSweepDegrees.coerceAtMost(availableDegrees / positive.size)
    var remainingAmount = positive.fold(0L) { total, index -> Math.addExact(total, amounts[index]) }
    var remainingDegrees = availableDegrees
    val sweeps = FloatArray(amounts.size)
    // Reserving the minimum for a tiny slice can push the next one below the floor.
    // Allocate smallest first, recalculating each share without changing display order.
    for (index in positive.sortedBy { amounts[it] }) {
        val amount = amounts[index]
        val sweep = (remainingDegrees * (amount.toDouble() / remainingAmount)).coerceAtLeast(floor)
        sweeps[index] = sweep.toFloat()
        remainingDegrees -= sweep
        remainingAmount = Math.subtractExact(remainingAmount, amount)
    }
    return sweeps.toList()
}
