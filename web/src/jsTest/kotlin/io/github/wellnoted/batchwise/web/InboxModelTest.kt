package io.github.wellnoted.batchwise.web

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InboxModelTest {
    private class MemoryReads : ReadStore {
        var saved = emptySet<String>()
        override fun read() = saved
        override fun write(ids: Set<String>) { saved = ids }
    }

    private class Server : Transport {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val answers = mutableMapOf<String, MutableList<HttpResult>>()
        fun on(route: String, status: Int, body: String) { answers.getOrPut(route) { mutableListOf() } += HttpResult(status, body) }
        override suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult {
            calls += Triple(method, path, body)
            // The most specific matching route wins; a route's answers are used in turn, the last one repeating.
            val list = answers.entries.filter { "$method $path".startsWith(it.key) }.maxByOrNull { it.key.length }?.value
                ?: return HttpResult(404, """{"error":"no route $method $path"}""")
            return if (list.size > 1) list.removeAt(0) else list.single()
        }
    }

    private val notices = """[
        {"id":"thaw:soup:2026-11-01","kind":"thaw","title":"Take out tonight: Soup","body":"Into the fridge by 8 pm","itemId":"soup","to":"fridge","count":2},
        {"id":"check:milk:PAST_USE_BY","kind":"check","title":"Quick check: Milk","body":"Still have it?","itemId":"milk"},
        {"id":"proposal:p1","kind":"proposal","title":"Waiting for your approval","body":"Add Ada · from Claude","proposalId":"p1"}]"""

    @Test
    fun readMarksAreThisBrowsersAndDropNoticesThatAreGone() = runTest {
        val s = Server().apply { on("GET /api/inbox", 200, notices) }
        val reads = MemoryReads().apply { saved = setOf("name:old") }
        val model = InboxModel(BatchWiseApi(s), reads)
        model.load()
        assertEquals(3, model.unread)
        model.markRead("proposal:p1")
        assertEquals(2, model.unread)
        assertEquals(setOf("proposal:p1"), reads.saved, "the old mark is gone with its notice")
        model.markAllRead()
        assertEquals(0, model.unread)
    }

    @Test
    fun actingOnANotice() = runTest {
        val s = Server().apply {
            on("GET /api/inbox", 200, notices)
            on("POST /api/tools/move_inventory", 200, """{"result":{"status":"applied","changes":[]}}""")
            on("POST /api/inventory/", 200, """{"status":"applied","changes":[]}""")
        }
        val model = InboxModel(BatchWiseApi(s), MemoryReads())
        model.load()
        val thaw = model.notices!!.first()
        assertTrue(model.takeOut(thaw))
        val moved = Json.parseToJsonElement(s.calls.single { it.second == "/api/tools/move_inventory" }.third!!).jsonObject
        assertEquals("soup", moved["id"]!!.jsonPrimitive.content)
        assertEquals("fridge", moved["to"]!!.jsonPrimitive.content)
        assertEquals("2", moved["count"]!!.jsonPrimitive.content)

        val check = model.notices!![1]
        model.stillHave(check)
        assertEquals("""{"ids":["milk"]}""", s.calls.single { it.second == "/api/inventory/checked" }.third)
        model.gone(check)
        assertTrue(s.calls.any { it.second == "/api/inventory/milk/level" && it.third == """{"level":"out"}""" })
    }

    private val waiting = """[{"id":"p1","actorName":"Claude","summary":"Rename the jar","status":"pending","createdAt":"2026-11-01T10:00:00Z","changes":["Rename Mystery jar to Kimchi"]}]"""

    @Test
    fun approvingAfterAnEditAsksFirstThenCanForceIt() = runTest {
        val s = Server().apply {
            on("GET /api/proposals", 200, waiting)
            on("POST /api/proposals/p1/approve", 409, """{"error":"changed since it was proposed: Set Mystery jar low (Laptop)"}""")
            on("POST /api/proposals/p1/approve?force=true", 200, "{}")
        }
        val model = ProposalsModel(BatchWiseApi(s))
        model.load()
        assertEquals("/api/proposals?status=pending", s.calls.first().second)
        val p = model.proposals!!.single()
        assertNull(p.decidedAt)
        assertFalse(model.approve(p))
        assertEquals("p1", model.conflict?.id)
        assertNull(model.error, "a conflict is a question, not an error")
        assertTrue(model.approve(p, force = true))
        assertNull(model.conflict)
        assertEquals("Approved: Rename the jar", model.note)
    }

    @Test
    fun decidedProposalsLeaveOutTheWaitingOnesAndReopen() = runTest {
        val s = Server().apply {
            on("GET /api/proposals", 200, """[
                {"id":"a","actorName":"Claude","summary":"A","status":"approved","createdAt":"2026-10-30T10:00:00Z","decidedAt":"2026-10-30T11:00:00Z","decidedBy":"Laptop","changes":[]},
                {"id":"b","actorName":"Claude","summary":"B","status":"pending","createdAt":"2026-10-31T10:00:00Z","changes":[]},
                {"id":"c","actorName":"Gemini","summary":"C","status":"rejected","createdAt":"2026-10-29T10:00:00Z","decidedAt":"2026-10-31T09:00:00Z","decidedBy":"Phone","changes":[]}]""")
            on("POST /api/proposals/a/reopen", 200, "{}")
        }
        val model = ProposalsModel(BatchWiseApi(s))
        model.show(waitingOnes = false)
        assertEquals("/api/proposals", s.calls.last().second)
        assertEquals(listOf("c", "a"), model.proposals!!.map { it.id }, "newest decision first")
        assertTrue(model.reopen(model.proposals!!.last()))
    }

    // Oldest first, as the server sends them.
    private val audit = """[
        {"id":"e1","seq":1,"at":"2026-11-01T10:00:00Z","actorName":"Pixel","summary":"Bought eggs","changes":["Eggs +12"],"undone":true,"undoable":false},
        {"id":"e2","seq":2,"at":"2026-11-01T11:00:00Z","actorName":"Pixel","summary":"Used 2 eggs","changes":["Eggs -2"],"undone":false,"undoable":true,"byAssistant":false},
        {"id":"e3","seq":3,"at":"2026-11-01T12:00:00Z","actorName":"Claude","summary":"Plan dinner","changes":["Plan Chili on 2026-11-02 dinner"],"undone":false,"undoable":true,"byAssistant":true}]"""

    @Test
    fun historyFiltersAndUndoAsksWhenLaterChangesTouchedIt() = runTest {
        val s = Server().apply {
            on("GET /api/audit", 200, audit)
            on("POST /api/audit/e2/undo", 409, """{"error":"later changes touched the same records: Bought eggs (Pixel, 2026-11-01). Undo those first, or pass force=true."}""")
            on("POST /api/audit/e2/undo?force=true", 200, """{"status":"applied","changes":[]}""")
            on("POST /api/audit/e1/undo", 409, """{"error":"already undone"}""")
        }
        val model = HistoryModel(BatchWiseApi(s))
        model.load()
        assertEquals("/api/audit?limit=100", s.calls.first().second)
        model.onlyAssistants = true
        assertEquals(listOf("e3"), model.shown.map { it.id })
        model.onlyAssistants = false
        model.filter = "eggs"
        assertEquals(listOf("e2", "e1"), model.shown.map { it.id })

        val e2 = model.shown.first()
        assertFalse(model.undo(e2))
        assertEquals("e2", model.conflict?.id)
        assertTrue(model.undo(e2, force = true))
        assertEquals("Undone: Used 2 eggs", model.note)

        assertFalse(model.undo(model.shown.last()))
        assertNull(model.conflict, "already undone isn't something to force")
        assertEquals("already undone", model.error)
    }
}
