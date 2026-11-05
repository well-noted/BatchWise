package io.github.wellnoted.batchwise.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class DragReorderTest {
    @Test
    fun aDragLandsOnTheRowItsCentreIsOver() {
        assertEquals(2, dropIndex(0, 200f, 100f, 5))
        assertEquals(0, dropIndex(1, -500f, 100f, 5), "stays inside the list")
        assertEquals(4, dropIndex(3, 900f, 100f, 5))
        assertEquals(3, dropIndex(3, 40f, 100f, 5), "a small drag changes nothing")
    }
}
