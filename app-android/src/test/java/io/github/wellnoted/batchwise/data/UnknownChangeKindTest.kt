package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.state.Change
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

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

    @Test
    fun anUnknownKindBetweenTwoKnownOnesAppliesTheKnownOnesAndMovesThePositionPast() {
        val store = memoryStore()
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0))))
        store.markPushed(store.outbox(10).map { it.localId to 1L })
        store.setMeta(SyncClient.META_LAST_SEQ, "1")
        // The kind from the field report, between two known changes, then an event that is nothing but an unknown kind.
        val page = """
            {"lastSeq": 3, "events": [
              {"seq": 2, "id": "e2", "at": "2026-12-01T20:25:00Z", "actorName": "server", "deviceId": null, "summary": "Mixed",
               "changes": [
                 {"kind": "set_dislikes", "words": ["olives"]},
                 {"kind": "set_kitchen_equipment", "ovens": 1, "burners": 3},
                 {"kind": "set_homemade_beans", "on": true}
               ]},
              {"seq": 3, "id": "e3", "at": "2026-12-01T20:26:00Z", "actorName": "server", "deviceId": null, "summary": "Only new",
               "changes": [{"kind": "set_kitchen_equipment", "ovens": 2, "burners": 4}]}
            ]}
        """.trimIndent()
        val pages = ArrayDeque(listOf(page))
        val transport = object : SyncTransport {
            override fun get(path: String) = if (path.startsWith("/sync/changes")) pages.removeFirstOrNull() ?: """{"lastSeq": 3, "events": []}""" else "{}"
            override fun post(path: String, body: String) = error("nothing to push: $path")
        }
        val report = SyncClient(store, transport, "phone-1").sync()
        val household = store.household()!!
        assertEquals(listOf("olives"), household.dislikes, "the known change before it applies")
        assertTrue(household.homemadeBeans, "and so does the known change after it")
        assertEquals("3", store.meta(SyncClient.META_LAST_SEQ), "the position moves past both events, including the one that was only unknown")
        assertEquals(3L, report.lastSeq)
        assertEquals(2, report.pulledEvents)
        assertTrue(report.conflicts.any { "2 change(s)" in it && "newer version" in it && "set_kitchen_equipment" in it }, report.conflicts.toString())
    }

    @Test
    fun aStoredBatchWithAnUnknownKindStillGoesOutOnceAndNothingIsDroppedOrSentTwice() {
        val store = memoryStore()
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0))))
        store.markPushed(store.outbox(10).map { it.localId to 1L })
        store.setMeta(SyncClient.META_LAST_SEQ, "1")
        // Six waiting batches in the field; here three: a known one, one holding a kind this build can't read, a known one.
        store.commit("Dislikes", listOf(Change.SetDislikes(listOf("olives"))))
        val unknown = """[{"kind":"set_kitchen_equipment","ovens":1,"burners":3}]"""
        store.db.appQueries.appendChange(at = "2026-12-01T20:00:00Z", summary = "Kitchen", changes_json = unknown, inverse_json = "[]", keys = "[]", undo_of = null)
        store.commit("Beans", listOf(Change.SetHomemadeBeans(true)))
        assertEquals(3, store.outbox(10).size, "reading the outbox no longer throws on the unknown kind")

        val pushes = mutableListOf<String>()
        val transport = object : SyncTransport {
            override fun get(path: String) = if (path.startsWith("/sync/changes")) """{"lastSeq": 4, "events": []}""" else "{}"
            override fun post(path: String, body: String): String {
                assertEquals("/sync/push", path)
                pushes += body
                return """{"applied": [2, 3, 4], "conflicts": [], "lastSeq": 4}"""
            }
        }
        val client = SyncClient(store, transport, "phone-1")
        val first = client.sync()
        assertEquals(1, pushes.size)
        assertEquals(3, first.pushedBatches)
        val sent = AppJson.parseToJsonElement(pushes.single()).jsonObject["batches"]!!.jsonArray
        assertEquals(listOf("Dislikes", "Kitchen", "Beans"), sent.map { it.jsonObject["summary"]!!.jsonPrimitive.content }, "in the order they were made")
        // The unknown change goes to the server exactly as it was stored: same kind, same fields, nothing added.
        assertEquals(
            AppJson.parseToJsonElement(unknown),
            sent[1].jsonObject["changes"]!!,
        )
        assertEquals(0L, store.outboxSize(), "all three are marked as sent")

        client.sync()
        assertEquals(1, pushes.size, "nothing is sent a second time")
    }

    @Test
    fun aServerThatRefusesAKindHoldsOnlyThatBatchAndEverythingElseGoesOutOnce() {
        val store = memoryStore()
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0))))
        store.markPushed(store.outbox(10).map { it.localId to 1L })
        store.setMeta(SyncClient.META_LAST_SEQ, "1")
        store.commit("Dislikes", listOf(Change.SetDislikes(listOf("olives"))))
        val unknown = """[{"kind":"set_kitchen_equipment","ovens":1,"burners":3}]"""
        store.db.appQueries.appendChange(at = "2026-12-01T20:00:00Z", summary = "Kitchen", changes_json = unknown, inverse_json = "[]", keys = "[]", undo_of = null)
        store.commit("Beans", listOf(Change.SetHomemadeBeans(true)))

        var serverKnowsTheKind = false
        var nextSeq = 2
        var refused = 0
        val accepted = mutableListOf<List<String>>()
        val transport = object : SyncTransport {
            override fun get(path: String) = if (path.startsWith("/sync/changes")) """{"lastSeq": 9, "events": []}""" else "{}"
            override fun post(path: String, body: String): String {
                if (!serverKnowsTheKind && "set_kitchen_equipment" in body) {
                    refused++
                    throw SyncHttpException(400, "HTTP 400 from /sync/push: Serializer for subclass 'set_kitchen_equipment' is not found in the polymorphic scope of 'Change'")
                }
                val batches = AppJson.parseToJsonElement(body).jsonObject["batches"]!!.jsonArray
                accepted += batches.map { it.jsonObject["summary"]!!.jsonPrimitive.content }
                val applied = batches.indices.map { nextSeq++ }
                return """{"applied": $applied, "conflicts": [], "lastSeq": ${nextSeq - 1}}"""
            }
        }
        val client = SyncClient(store, transport, "phone-1")

        val first = client.sync()
        assertEquals(listOf(listOf("Dislikes", "Beans")), accepted, "the two it can send go out, in one push")
        assertEquals(2, first.pushedBatches)
        assertEquals(1L, store.outboxSize(), "the batch with the kind the server refused stays queued")
        assertEquals("Kitchen", store.outbox(10).single().summary)
        val kept = AppJson.encodeToString(kotlinx.serialization.builtins.ListSerializer(Change.serializer()), store.outbox(10).single().changes)
        assertEquals(AppJson.parseToJsonElement(unknown), AppJson.parseToJsonElement(kept), "and is kept exactly as stored")
        assertTrue(first.conflicts.any { "waiting" in it }, first.conflicts.toString())

        client.sync()
        assertEquals(listOf(listOf("Dislikes", "Beans")), accepted, "the two that went out are never sent again")
        assertEquals(1L, store.outboxSize())

        // The server is updated and now knows the kind: the held batch goes out, once.
        serverKnowsTheKind = true
        client.sync()
        assertEquals(listOf(listOf("Dislikes", "Beans"), listOf("Kitchen")), accepted)
        assertEquals(0L, store.outboxSize())
        client.sync()
        assertEquals(2, accepted.size, "and nothing is sent after that")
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
