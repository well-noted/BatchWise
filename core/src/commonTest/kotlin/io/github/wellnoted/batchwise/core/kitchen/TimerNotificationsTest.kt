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
}
