package io.github.wellnoted.batchwise.core.kitchen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimerNotificationsTest {
    private val min = 60_000L

    @Test
    fun emptyBoardShowsNothing() {
        val p = TimerNotifications.plan(TimerBoard(), 0)
        assertTrue(p.running.isEmpty())
        assertTrue(p.keepIds.isEmpty())
        assertNull(p.summary)
    }

    @Test
    fun runningTimerGetsACountdownToItsEnd() {
        val b = TimerBoard().start("a", "Chili", "Simmer", 35 * min, 0)
        val p = TimerNotifications.plan(b, 1000)
        assertEquals(listOf(RunningNotification("a", "Simmer", "Chili", 35 * min)), p.running)
        assertNull(p.summary)
    }

    @Test
    fun severalTimersAreGroupedSoonestFirst() {
        val b = TimerBoard()
            .start("a", "Chili", "Simmer", 35 * min, 0)
            .start("b", "Rice", "Cook", 15 * min, 0)
            .start("c", "Rice", "Rest", 20 * min, 0)
        val p = TimerNotifications.plan(b, 0)
        assertEquals(listOf("b", "c", "a"), p.running.map { it.timerId })
        assertEquals(TimerGroupSummary("3 timers", "Rice, Chili"), p.summary)
    }

    @Test
    fun aTimerThatHasRunOutIsNoLongerCountingDownButIsKept() {
        val b = TimerBoard().start("a", "Chili", "Simmer", min, 0).start("b", "Rice", "Cook", 10 * min, 0)
        val before = TimerNotifications.plan(b, 2 * min)
        assertEquals(listOf("b"), before.running.map { it.timerId })
        assertEquals(setOf("a", "b"), before.keepIds)
        val after = TimerNotifications.plan(b.markNotified("a"), 2 * min)
        assertEquals(listOf("b"), after.running.map { it.timerId })
        assertEquals(setOf("a", "b"), after.keepIds)
    }

    @Test
    fun stoppedTimerDropsOutSoItsNotificationIsCleared() {
        val b = TimerBoard().start("a", "Chili", "Simmer", min, 0).start("b", "Rice", "Cook", 10 * min, 0).stop("a")
        val p = TimerNotifications.plan(b, 0)
        assertEquals(setOf("b"), p.keepIds)
        assertNull(p.summary)
    }

    @Test
    fun addingTimeToARingingTimerCountsDownAgain() {
        val b = TimerBoard().start("a", "Chili", "Simmer", min, 0).markNotified("a").addTime("a", 5 * min, 2 * min)
        assertEquals(listOf("a"), TimerNotifications.plan(b, 2 * min).running.map { it.timerId })
    }

    @Test
    fun extendingARunningTimerMovesItsEndAndTheAlarm() {
        val b = TimerBoard().start("a", "Chili", "Simmer", 10 * min, 0).addTime("a", min, 3 * min)
        assertEquals(11 * min, b.get("a")!!.endsAtMs)
        assertEquals(11 * min, b.nextAlarmAtMs)
        assertEquals(11 * min, TimerNotifications.plan(b, 3 * min).running.single().endsAtMs)
    }

    @Test
    fun extendingAFinishedTimerRestartsItFromNowAndArmsTheAlarmAgain() {
        val done = TimerBoard().start("a", "Chili", "Simmer", min, 0).markNotified("a")
        assertNull(done.nextAlarmAtMs)
        val b = done.addTime("a", min, 10 * min)
        assertEquals(11 * min, b.get("a")!!.endsAtMs)
        assertEquals(false, b.get("a")!!.notified)
        assertEquals(11 * min, b.nextAlarmAtMs)
    }

    @Test
    fun cancellingOneTimerLeavesTheOthersAndMovesTheAlarm() {
        val b = TimerBoard().start("a", "Chili", "Simmer", 5 * min, 0).start("b", "Rice", "Cook", 9 * min, 0).stop("a")
        assertEquals(9 * min, b.nextAlarmAtMs)
        assertNull(b.stop("b").nextAlarmAtMs)
    }

    @Test
    fun aPrepSessionGivesEachRecipeItsOwnNotification() {
        val key = CookingSession.keyOf(listOf("a", "b"), "2026-11-03")
        val sessions = CookingSessions().begin(CookingSession(key, listOf("a", "b"), "2026-11-03", "2026-11-04", "Chicken, Meatballs", page = 17, pageCount = 22))
        val b = TimerBoard()
            .start("t1", "Chicken", "Roast the chicken for 25 minutes", 25 * min, 0, key)
            .start("t2", "Meatballs", "Bring to a boil", 19 * min, 0, key)
            .start("t3", "Meatballs", "Bake the meatballs", 15 * min, 0, key)
        val p = TimerNotifications.plan(b, 0, sessions)
        assertEquals(listOf("Meatballs", "Chicken"), p.recipes.map { it.recipe })
        assertEquals(listOf("t3", "t2"), p.recipes.first().rows.map { it.timerId }, "soonest first within a recipe")
        assertEquals("2 timers", p.recipes.first().text)
        assertTrue(p.sessions.single().rows.isEmpty(), "the session's own notification only says where the cook is")
        assertEquals("Step 18 of 22 · 3 timers", p.sessions.single().text)
        assertEquals(setOf("$key|Chicken", "$key|Meatballs"), p.keepRecipeIds)
    }

    @Test
    fun aSessionOfOneRecipeKeepsItsTimersInOneNotification() {
        val key = CookingSession.keyOf(listOf("a"), null)
        val sessions = CookingSessions().begin(CookingSession(key, listOf("a"), null, null, "Chicken"))
        val b = TimerBoard().start("t1", "Chicken", "Roast", 25 * min, 0, key).start("t2", "Chicken", "Rest", 30 * min, 0, key)
        val p = TimerNotifications.plan(b, 0, sessions)
        assertTrue(p.recipes.isEmpty())
        assertEquals(2, p.sessions.single().rows.size)
    }
}
