package io.github.wellnoted.batchwise.core.kitchen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KitchenTimersTest {
    @Test
    fun severalTimersRunAtOnceWithOwnLabels() {
        val b = TimerBoard()
            .start("a", "Chili", "Simmer for 35 minutes", 35 * 60_000L, 0)
            .start("b", "Rice", "Cook for 15 minutes", 15 * 60_000L, 1000)
            .start("c", "Rice", "Cook for 15 minutes", 15 * 60_000L, 2000) // the same step twice is fine
        assertEquals(3, b.timers.size)
        assertEquals(15 * 60_000L + 1000, b.nextAlarmAtMs)
        assertEquals(listOf("b", "c", "a"), b.ordered(5000).map { it.id })
        assertTrue(b.due(5000).isEmpty())
        assertEquals(listOf("b"), b.due(15 * 60_000L + 1000).map { it.id })
    }

    @Test
    fun announcedOnceThenStaysListedUntilStopped() {
        var b = TimerBoard().start("a", "Chili", "Simmer", 1000, 0)
        b = b.markNotified("a")
        assertTrue(b.due(5000).isEmpty())
        assertNull(b.nextAlarmAtMs)
        assertTrue(b.get("a")!!.isRinging(5000))
        assertTrue(b.ordered(5000).single().isRinging(5000))
        assertTrue(b.stop("a").timers.isEmpty())
    }

    @Test
    fun addTimeExtendsARunningTimerAndRestartsARingingOne() {
        val b = TimerBoard().start("a", "Chili", "Simmer", 60_000, 0)
        assertEquals(60_000 + 300_000L, b.addTime("a", 300_000, 10_000).get("a")!!.endsAtMs)
        val ringing = b.markNotified("a").addTime("a", 300_000, 100_000).get("a")!!
        assertEquals(400_000L, ringing.endsAtMs)
        assertEquals(false, ringing.notified)
    }

    @Test
    fun survivesSavingAndBadData() {
        val b = TimerBoard().start("a", "Chili", "Simmer", 60_000, 5)
        assertEquals(b, TimerBoard.fromJson(b.toJson()))
        assertEquals(TimerBoard(), TimerBoard.fromJson("not json"))
        assertEquals(TimerBoard(), TimerBoard.fromJson(null))
    }

    @Test
    fun clockFormat() {
        assertEquals("0:01", TimerBoard.clock(1))
        assertEquals("12:05", TimerBoard.clock(725_000))
        assertEquals("1:02:03", TimerBoard.clock(3_723_000))
    }

    @Test
    fun findsDurationsWhereTheyAreWritten() {
        val t = "Cook for 35 minutes, then rest 10 to 12 minutes."
        val d = Durations.find(t)
        assertEquals(2, d.size)
        assertEquals("35 minutes", t.substring(d[0].start, d[0].end))
        assertEquals(35 * 60, d[0].seconds)
        assertEquals("10 to 12 minutes", t.substring(d[1].start, d[1].end))
        assertEquals(600, d[1].seconds) // the shorter time
        assertEquals(720, d[1].longSeconds)
        assertTrue(d[1].isRange)
    }

    @Test
    fun findsWordsHoursAndSkipsASecondTime() {
        assertEquals(listOf(3600), Durations.find("Bake for an hour.").map { it.seconds })
        assertEquals(listOf(1800), Durations.find("Rest for half an hour.").map { it.seconds })
        assertEquals(listOf(7200, 90), Durations.find("Slow cook 2 hours, then 90 sec more.").map { it.seconds })
        assertEquals(listOf(120), Durations.find("Stir for two minutes.").map { it.seconds })
        assertTrue(Durations.find("Fry a second time.").isEmpty())
        assertTrue(Durations.find("Preheat the oven to 400°F.").isEmpty())
        assertTrue(Durations.find("Add 2 tablespoons of oil.").isEmpty())
    }

    @Test
    fun labels() {
        assertEquals("35 min", Durations.label(2100))
        assertEquals("1 h 30 min", Durations.label(5400))
        assertEquals("45 s", Durations.label(45))
    }
}
