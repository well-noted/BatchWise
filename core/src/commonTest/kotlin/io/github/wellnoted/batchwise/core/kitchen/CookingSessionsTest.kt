package io.github.wellnoted.batchwise.core.kitchen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CookingSessionsTest {
    private val min = 60_000L
    private val chili = CookingSession("chili", listOf("chili"), title = "Chili", page = 3, pageCount = 12)

    @Test
    fun sessionKeyIgnoresRecipeOrder() {
        assertEquals(CookingSession.keyOf(listOf("b", "a"), "2026-01-05"), CookingSession.keyOf(listOf("a", "b"), "2026-01-05"))
        assertEquals("a", CookingSession.keyOf(listOf("a"), null))
    }

    @Test
    fun openSessionShowsTitleAndStep() {
        val p = TimerNotifications.plan(TimerBoard(), 0, CookingSessions().begin(chili))
        assertEquals(listOf(SessionNotification("chili", "Chili", "Step 4 of 12", "cook:chili")), p.sessions)
    }

    @Test
    fun movingStepsUpdatesTheText() {
        val s = CookingSessions().begin(chili).step("chili", 4, 12)
        assertEquals("Step 5 of 12", TimerNotifications.plan(TimerBoard(), 0, s).sessions.single().text)
    }

    @Test
    fun leavingRemovesTheSessionWhenNoTimersAreLeft() {
        val s = CookingSessions().begin(chili).leave("chili")
        assertTrue(TimerNotifications.plan(TimerBoard(), 0, s).sessions.isEmpty())
        assertTrue(s.pruned(TimerBoard()).sessions.isEmpty())
    }

    @Test
    fun leavingKeepsTheSessionWhileItsTimersRun() {
        val board = TimerBoard().start("t", "Chili", "Simmer", 30 * min, 0, session = "chili")
        val s = CookingSessions().begin(chili).leave("chili")
        val p = TimerNotifications.plan(board, 0, s)
        assertEquals("Step 4 of 12 · 1 timer", p.sessions.single().text)
        assertEquals("cook:chili", p.running.single().group)
        assertEquals("chili", p.running.single().sessionKey)
        // Once the timer is cancelled or dismissed the session goes.
        assertTrue(TimerNotifications.plan(board.stop("t"), 0, s).sessions.isEmpty())
    }

    @Test
    fun aFinishedTimerHoldsTheSessionUntilItIsDismissed() {
        val board = TimerBoard().start("t", "Chili", "Simmer", min, 0, session = "chili").markNotified("t")
        val s = CookingSessions().begin(chili).leave("chili")
        val p = TimerNotifications.plan(board, 5 * min, s)
        assertEquals(1, p.sessions.size)
        assertEquals("cook:chili", p.groupOf["t"])
    }

    @Test
    fun timersWithoutASessionStayInTheGeneralGroup() {
        val board = TimerBoard()
            .start("old", "Soup", "Heat", 5 * min, 0)
            .start("old2", "Tea", "Steep", 3 * min, 0)
            .start("new", "Chili", "Simmer", 9 * min, 0, session = "chili")
        val p = TimerNotifications.plan(board, 0, CookingSessions().begin(chili))
        assertEquals(TimerNotifications.KITCHEN_GROUP, p.groupOf["old"])
        assertEquals("cook:chili", p.groupOf["new"])
        // The general header counts only the loose timers.
        assertEquals(TimerGroupSummary("2 timers", "Tea, Soup"), p.summary)
    }

    @Test
    fun aTimerWhoseSessionIsGoneFallsBackToTheGeneralGroup() {
        val board = TimerBoard().start("t", "Chili", "Simmer", 9 * min, 0, session = "gone")
        val p = TimerNotifications.plan(board, 0, CookingSessions())
        assertEquals(TimerNotifications.KITCHEN_GROUP, p.running.single().group)
        assertNull(p.running.single().sessionKey)
    }

    @Test
    fun twoRecipesGetTwoSessionsAndKeepTheirOwnTimers() {
        val rice = CookingSession("rice", listOf("rice"), title = "Rice", pageCount = 5)
        val board = TimerBoard().start("a", "Chili", "Simmer", 9 * min, 0, session = "chili").start("b", "Rice", "Steam", 5 * min, 0, session = "rice")
        val p = TimerNotifications.plan(board, 0, CookingSessions().begin(chili).begin(rice))
        assertEquals(setOf("chili", "rice"), p.keepSessionKeys)
        assertEquals("cook:rice", p.groupOf["b"])
        assertNull(p.summary)
    }

    @Test
    fun reenteringResumesTheSameSession() {
        val s = CookingSessions().begin(chili).leave("chili").begin(chili.copy(page = 7))
        assertEquals(1, s.sessions.size)
        assertTrue(s.get("chili")!!.inScreen)
    }

    @Test
    fun oldSavedTimersAndSessionsStillLoad() {
        val old = """{"timers":[{"id":"a","label":"Soup","detail":"Heat","startedAtMs":0,"endsAtMs":1000}]}"""
        assertNull(TimerBoard.fromJson(old).get("a")!!.session)
        val b = TimerBoard().start("t", "Chili", "Simmer", min, 0, session = "chili")
        assertEquals(b, TimerBoard.fromJson(b.toJson()))
        val s = CookingSessions().begin(chili)
        assertEquals(s, CookingSessions.fromJson(s.toJson()))
        assertEquals(CookingSessions(), CookingSessions.fromJson("junk"))
    }
}
