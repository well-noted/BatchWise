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
    fun openSessionShowsTitleAndStep() {
        val p = TimerNotifications.plan(TimerBoard(), 0, CookingSessions().begin(chili))
        assertEquals(listOf(SessionNotification("chili", "Chili", "Step 4 of 12", emptyList(), 0)), p.sessions)
    }

    @Test
    fun theSessionListsItsTimersAsRowsNamedByWhatTheyAreFor() {
        val board = TimerBoard()
            .start("t1", "Chili", "Simmer the beans for 30 minutes. Stir now and then.", 30 * min, 0, session = "chili")
            .start("t2", "Chili", "Rest the dough", 10 * min, 0, session = "chili")
        val p = TimerNotifications.plan(board, 0, CookingSessions().begin(chili))
        val s = p.sessions.single()
        assertEquals("Step 4 of 12 · 2 timers", s.text)
        assertEquals(listOf(SessionTimerRow("t2", "Rest the dough", 10 * min, false), SessionTimerRow("t1", "Simmer the beans for 30 minutes", 30 * min, false)), s.rows)
        // The timers are rows in the recipe's notification, not notifications of their own.
        assertTrue(p.running.isEmpty())
        assertEquals(mapOf("t1" to "chili", "t2" to "chili"), p.sessionOf)
    }

    @Test
    fun finishedRowsComeAfterRunningOnesAndSayDone() {
        val board = TimerBoard()
            .start("a", "Chili", "Boil", min, 0, session = "chili")
            .start("b", "Chili", "Bake", 20 * min, 0, session = "chili")
        val rows = TimerNotifications.plan(board.markNotified("a"), 5 * min, CookingSessions().begin(chili)).sessions.single().rows
        assertEquals(listOf("b" to false, "a" to true), rows.map { it.timerId to it.done })
    }

    @Test
    fun moreThanFourTimersShowFourRowsAndACount() {
        var board = TimerBoard()
        for (i in 1..6) board = board.start("t$i", "Chili", "Step $i", i * min, 0, session = "chili")
        val s = TimerNotifications.plan(board, 0, CookingSessions().begin(chili)).sessions.single()
        assertEquals(4, s.rows.size)
        assertEquals(2, s.more)
        assertEquals("Step 4 of 12 · 6 timers", s.text)
    }

    @Test
    fun leavingKeepsTheSessionWhileItsTimersRun() {
        val board = TimerBoard().start("t", "Chili", "Simmer", 30 * min, 0, session = "chili")
        val s = CookingSessions().begin(chili).leave("chili")
        val p = TimerNotifications.plan(board, 0, s)
        assertEquals("Step 4 of 12 · 1 timer", p.sessions.single().text)
        // Once the timer is cancelled or dismissed the session goes.
        assertTrue(TimerNotifications.plan(board.stop("t"), 0, s).sessions.isEmpty())
    }

    @Test
    fun aFinishedTimerHoldsTheSessionUntilItIsDismissed() {
        val board = TimerBoard().start("t", "Chili", "Simmer", min, 0, session = "chili").markNotified("t")
        val s = CookingSessions().begin(chili).leave("chili")
        val p = TimerNotifications.plan(board, 5 * min, s)
        assertEquals(1, p.sessions.size)
        assertEquals("chili", p.sessionOf["t"])
    }

    @Test
    fun timersWithoutASessionStayLooseUnderTheGeneralGroup() {
        val board = TimerBoard()
            .start("old", "Soup", "Heat", 5 * min, 0)
            .start("old2", "Tea", "Steep", 3 * min, 0)
            .start("new", "Chili", "Simmer", 9 * min, 0, session = "chili")
        val p = TimerNotifications.plan(board, 0, CookingSessions().begin(chili))
        assertEquals(listOf("old2", "old"), p.running.map { it.timerId })
        assertEquals(TimerNotifications.KITCHEN_GROUP, p.running.first().group)
        assertEquals(TimerGroupSummary("2 timers", "Tea, Soup"), p.summary)
        assertNull(p.sessionOf["old"])
    }

    @Test
    fun aTimerWhoseSessionIsGoneFallsBackToALooseTimer() {
        val board = TimerBoard().start("t", "Chili", "Simmer", 9 * min, 0, session = "gone")
        val p = TimerNotifications.plan(board, 0, CookingSessions())
        assertEquals("t", p.running.single().timerId)
        assertTrue(p.sessionOf.isEmpty())
    }

    @Test
    fun whatATimerIsForIsTheShortFirstSentence() {
        fun t(d: String) = KitchenTimer("a", "Pizza", d, 0, 1)
        assertEquals("Knead the dough for 10 minutes", TimerNotifications.what(t("Knead the dough for 10 minutes. Add flour if sticky.")))
        assertEquals("Pizza", TimerNotifications.what(t("  ")))
        assertEquals(40, TimerNotifications.what(t("a".repeat(100))).length)
    }

    @Test
    fun twoRecipesGetTwoSessionsAndKeepTheirOwnTimers() {
        val rice = CookingSession("rice", listOf("rice"), title = "Rice", pageCount = 5)
        val board = TimerBoard().start("a", "Chili", "Simmer", 9 * min, 0, session = "chili").start("b", "Rice", "Steam", 5 * min, 0, session = "rice")
        val p = TimerNotifications.plan(board, 0, CookingSessions().begin(chili).begin(rice))
        assertEquals(setOf("chili", "rice"), p.keepSessionKeys)
        assertEquals("rice", p.sessionOf["b"])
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
