package io.github.wellnoted.batchwise.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PortionRingModelTest {
    private val m = PortionRingModel

    @Test
    fun turnIsClockwiseFromTheTop() {
        assertEquals(0.0, m.turnOf(0f, -10f), 1e-9)
        assertEquals(0.25, m.turnOf(10f, 0f), 1e-9)
        assertEquals(0.5, m.turnOf(0f, 10f), 1e-9)
        assertEquals(0.75, m.turnOf(-10f, 0f), 1e-9)
    }

    @Test
    fun draggingPastTheTopLoopsIntoTheSecondLapAndBack() {
        assertEquals(1.03, m.valueAt(0.03, 0.95), 1e-9)
        assertEquals(0.97, m.valueAt(0.97, 1.03), 1e-9)
        assertEquals(1.5, m.valueAt(0.5, 1.45), 1e-9)
    }

    @Test
    fun theHandleStopsAtTheEndsInsteadOfJumping() {
        assertEquals(m.MIN, m.valueAt(0.95, 0.12), 1e-9)
        assertEquals(m.MAX, m.valueAt(0.02, 1.97), 1e-9)
        assertEquals(1.02, m.valueAt(0.02, 1.0), 1e-9)
        assertEquals(0.98, m.valueAt(0.98, 1.0), 1e-9)
    }

    @Test
    fun snapsToFiveStepsAndSticksToAHundred() {
        assertEquals(1.0, m.snap(1.02))
        assertEquals(1.0, m.snap(0.975))
        assertEquals(0.75, m.snap(0.76))
        assertEquals(1.25, m.snap(1.27))
        assertEquals(m.MAX, m.snap(2.4))
        assertEquals(m.MIN, m.snap(0.0))
        assertTrue(m.crossedHundred(0.95, 1.0))
        assertTrue(!m.crossedHundred(1.0, 1.0))
    }

    @Test
    fun lapsAndHandle() {
        assertEquals(0.4, m.firstLap(0.4), 1e-9)
        assertEquals(0.0, m.secondLap(0.4), 1e-9)
        assertEquals(1.0, m.firstLap(1.4), 1e-9)
        assertEquals(0.4, m.secondLap(1.4), 1e-9)
        assertEquals(1.0, m.secondLap(2.0), 1e-9)
        assertEquals(0.4, m.handleTurn(1.4), 1e-9)
        assertEquals("140%", m.percentText(1.4))
        assertEquals(1.05, m.nudge(1.0, true))
        assertEquals(0.95, m.nudge(1.0, false))
        assertEquals(m.MAX, m.nudge(m.MAX, true))
    }

    @Test
    fun ingredientStepsAreRoundNumbers() {
        assertEquals(1.0, m.stepFor(4.0, counted = true))
        assertEquals(25.0, m.stepFor(240.0, counted = false))
        assertEquals(0.25, m.stepFor(2.0, counted = false))
        assertEquals(10.0, m.stepFor(100.0, counted = false))
    }

    // Eggs 4 (280 kcal) and toast 2 slices (160 kcal), with 60 kcal not in a line.
    private val mix = PortionMix(listOf(PortionMix.Line(4.0, 280.0), PortionMix.Line(2.0, 160.0)), restKcal = 60.0)

    @Test
    fun noChangesIsTheScaleItself() {
        assertEquals(500.0, mix.baseKcal, 1e-9)
        assertEquals(1.0, mix.value(1.0, emptyMap()), 1e-9)
        assertEquals(1.5, mix.value(1.5, emptyMap()), 1e-9)
    }

    @Test
    fun anIngredientChangeMovesTheRingAndTheScaleLeavesItAlone() {
        val eggs3 = mapOf(0 to 3.0)
        assertEquals(430.0 / 500.0, mix.value(1.0, eggs3), 1e-9)
        assertEquals(3.0, mix.amount(0, 1.5, eggs3))
        assertEquals(3.0, mix.amount(1, 1.5, eggs3))
        // Scale 1.5 with the eggs held at 3: 210 + 240 + 90.
        assertEquals(540.0 / 500.0, mix.value(1.5, eggs3), 1e-9)
    }

    @Test
    fun draggingTheRingSolvesTheScaleAroundChangedLines() {
        val eggs3 = mapOf(0 to 3.0)
        val s = mix.scaleFor(1.0, eggs3)!!
        assertEquals(1.0, mix.value(s, eggs3), 1e-9)
        assertEquals(1.0, mix.scaleFor(1.0, emptyMap())!!, 1e-9)
        val all = PortionMix(listOf(PortionMix.Line(4.0, 280.0)))
        assertNull(all.scaleFor(0.5, mapOf(0 to 2.0)))
    }
}
