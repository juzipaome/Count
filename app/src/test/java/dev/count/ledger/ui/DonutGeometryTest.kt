package dev.count.ledger.ui

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DonutGeometryTest {
    private fun arcs(vararg amounts: Long, selected: Int? = null) =
        donutArcs(amounts.toList(), 94f, 14f, 2f, selected, 5f)

    private fun List<DonutArc>.hit(angle: Double, distance: Float = 87f): Int? {
        val radians = Math.toRadians(angle)
        return sliceAt((sin(radians) * distance).toFloat(), (-cos(radians) * distance).toFloat())
    }

    @Test fun radialToleranceScalesWithDensityButExcludesCenterAndGaps() {
        for (scale in listOf(1f, 2.625f, 3f)) {
            val chart = donutArcs(listOf(1, 1, 1, 1), 100f * scale, 18f * scale, 2f * scale, 0, 5f * scale)
            fun tap(x: Float, y: Float) = chart.sliceAt(x * scale, y * scale, 8f * scale)
            assertEquals(0, tap(0f, -108f))
            assertEquals(0, tap(0f, -69f))
            assertNull(tap(0f, -68f))
            assertNull(tap(0f, -109f))
            assertNull(tap(0f, 0f))
            assertNull(tap(0f, 72f))
            assertEquals(0, tap(60f, -60f))
            assertEquals(1, tap(60f, 60f))
            assertEquals(2, tap(-60f, 60f))
            assertEquals(3, tap(-60f, -60f))
            assertNull(tap(-1f, -103f))
        }
    }

    @Test fun wrappedSummaryFitsChordWithoutOverlappingRingTouchArea() {
        // A 155px one-line title wraps first, so a 90px-high summary fits a 130px clear circle.
        assertEquals(93, donutSummaryWidth(130, 75) { if (it >= 155) 70 else 90 })
        assertEquals(93, donutSummaryWidth(130, 75) { if (it >= 110) 70 else 90 })
        assertNull(donutSummaryWidth(130, 95) { 90 })
        assertNull(donutSummaryWidth(130, 60) { 150 })
        assertNull(donutSummaryWidth(0, 0) { error("empty center") })
    }

    @Test fun sweepsPreserveTheAvailableAngleAndKeepSmallCategoriesVisible() {
        assertTrue(computeDonutSweepAngles(emptyList(), 340.0).isEmpty())
        assertEquals(listOf(85f, 255f), computeDonutSweepAngles(listOf(1, 3), 340.0))
        val sweeps = computeDonutSweepAngles(listOf(1, 1, 10_000), 356.0)
        assertEquals(listOf(2f, 2f, 352f), sweeps)
        assertEquals(356f, sweeps.sum(), 0f)
        // After giving the smallest slice 2°, the initial 2.01° slice would shrink to 1.999°.
        assertEquals(listOf(356f, 2f, 2f), computeDonutSweepAngles(listOf(35_798, 201, 1), 360.0))
        assertEquals(listOf(0f, 360f, 0f), computeDonutSweepAngles(listOf(0, 1, 0), 360.0))
        assertEquals(listOf(1f, 1f, 1f), computeDonutSweepAngles(listOf(1, 100, 1), 3.0))
    }

    @Test fun topStartsFirstSliceAndLastGapDoesNotWrap() {
        val chart = arcs(50, 50)
        assertEquals(0, chart.sliceAt(0f, -87f))
        assertEquals(0, chart.hit(0.1))
        assertEquals(0, chart.hit(90.0))
        assertNull(chart.hit(179.5))
        assertEquals(1, chart.hit(180.2))
        assertEquals(1, chart.hit(270.0))
        assertNull(chart.hit(359.9))
    }

    @Test fun holeAndOutsideNeverSelect() {
        val chart = arcs(3, 1)
        assertNull(chart.sliceAt(0f, 0f))
        assertNull(chart.sliceAt(79f, 0f))
        assertNull(chart.sliceAt(95f, 0f))
        assertNull(chart.sliceAt(80f, 80f))
        assertEquals(0, chart.sliceAt(80f, 0f))
        assertEquals(0, chart.sliceAt(94f, 0f))
    }

    @Test fun singleSliceIsAFullCircleWithoutAnyGap() {
        val chart = arcs(123)
        assertEquals(360f, chart.single().sweep, 0f)
        for (angle in listOf(0.0, 89.0, 179.0, 270.0, 359.99)) assertEquals(0, chart.hit(angle))
        assertNull(chart.hit(180.0, 30f))
    }

    @Test fun noPhantomSlicesForEmptyOrZeroAmounts() {
        assertTrue(arcs().isEmpty())
        assertTrue(arcs(0).isEmpty())
        assertTrue(arcs(0, 0).isEmpty())
        assertEquals(1, arcs(0, 500, 0).hit(45.0))
    }

    @Test fun minimumSweepAndAllGapsMatchDrawnSectors() {
        val chart = arcs(1, 1_000_000, 25, 20_000, 3, 5)
        assertEquals(2f, chart.first().sweep, 0f)
        assertEquals(0, chart.hit(1.5))
        chart.forEachIndexed { index, arc ->
            val end = arc.start + arc.sweep
            val next = chart.getOrNull(index + 1)?.start ?: 360f
            assertEquals(index, chart.hit((arc.start + end) / 2.0))
            assertNull(chart.hit((end + next) / 2.0))
        }
    }

    @Test fun emphasisExpandsOnlyTheSelectedHitAreaInwards() {
        val plain = arcs(2, 2)
        val selected = arcs(2, 2, selected = 0)
        assertNull(plain.hit(90.0, 77f))
        assertEquals(0, selected.hit(90.0, 77f))
        assertNull(selected.hit(270.0, 77f))
        assertNull(selected.hit(90.0, 95f))
        assertEquals(plain.map { it.sweep }, selected.map { it.sweep })
        assertEquals(plain.map { it.start }, selected.map { it.start })
    }
}
