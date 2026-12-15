package dev.count.ledger.ui

import kotlin.math.atan2
import kotlin.math.hypot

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

internal fun List<DonutArc>.sliceAt(dx: Float, dy: Float): Int? {
    val distance = hypot(dx, dy)
    val angle = (Math.toDegrees(atan2(dx.toDouble(), -dy.toDouble())) + 360.0) % 360.0
    return firstOrNull { arc ->
        distance > 0f && distance in (arc.outerRadius - arc.stroke)..arc.outerRadius &&
            angle >= arc.start && angle < arc.start + arc.sweep
    }?.index
}

internal fun computeDonutSweepAngles(
    amounts: List<Long>,
    availableDegrees: Double,
    minSweepDegrees: Double = 2.0,
): List<Float> {
    if (amounts.isEmpty()) return emptyList()
    if (amounts.size == 1) return listOf(availableDegrees.toFloat())
    val total = amounts.fold(0L) { acc, value -> Math.addExact(acc, value) }.toDouble()
    if (total <= 0.0) return List(amounts.size) { 0f }
    val floor = minSweepDegrees.coerceAtMost(availableDegrees / amounts.size)
    val raw = amounts.map { amount -> availableDegrees * (amount.toDouble() / total) }
    val small = raw.map { it < floor }
    val smallCount = small.count { it }
    if (smallCount == 0) return raw.map { it.toFloat() }
    val largeTotal = amounts.zip(small)
        .filterNot { it.second }
        .fold(0L) { acc, pair -> Math.addExact(acc, pair.first) }
        .toDouble()
    val remaining = (availableDegrees - smallCount * floor).coerceAtLeast(0.0)
    return amounts.mapIndexed { index, amount ->
        if (small[index]) floor.toFloat()
        else (remaining * (amount.toDouble() / largeTotal)).toFloat()
    }
}
