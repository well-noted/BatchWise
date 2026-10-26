package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.state.Change
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A newer server or app can send change kinds this build doesn't know. Sync must move past them, not stall. */
class UnknownChangeKindTest {
    @Test
    fun anUnknownKindIsSkippedAndSyncMovesOn() {
        val store = memoryStore()
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0))))
        store.markPushed(store.outbox(10).map { it.localId to 1L })
        store.setMeta(SyncClient.META_LAST_SEQ, "1")
        val page = """
            {"lastSeq": 2, "events": [{
              "seq": 2, "id": "e2", "at": "2026-10-25T12:00:00Z", "actorName": "server", "deviceId": "other", "summary": "Mixed",
              "changes": [
                {"kind": "set_dislikes", "words": ["olives"]},
                {"kind": "from_the_future", "anything": 1}
              ]
            }]}
        """.trimIndent()
        var calls = 0
        val transport = object : SyncTransport {
            override fun get(path: String) = if (calls++ == 0) page else """{"lastSeq": 2, "events": []}"""
            override fun post(path: String, body: String) = error("nothing to push: $path")
        }
        val report = SyncClient(store, transport, "phone-1").sync()
        assertEquals(listOf("olives"), store.household()!!.dislikes, "the known change still applies")
        assertEquals("2", store.meta(SyncClient.META_LAST_SEQ), "the event counts as seen, so the next pull starts after it")
        assertTrue(report.conflicts.any { "newer version" in it }, report.conflicts.toString())
    }
}

/** A phone that joins by snapshot already has the household's Eaten marks; it mustn't send them all back. */
class SnapshotEatenTest {
    @Test
    fun aSnapshotLeavesNoEatenMarksToShare() {
        val store = memoryStore()
        store.replaceWith(io.github.wellnoted.batchwise.core.state.Snapshot())
        kotlin.test.assertNull(store.shareLocalEaten())
    }
}
