package io.github.wellnoted.batchwise.core.state

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

/** A newer server or app can send change kinds this build doesn't know. Reading them must never throw. */
class ChangeJsonTest {
    /** Configured like the app's own Json, plus the module under test. */
    private val tolerant = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        classDiscriminator = "kind"
        serializersModule = ChangeJson.module
    }
    private val strict = Json { ignoreUnknownKeys = true; classDiscriminator = "kind" }
    private val changes = ListSerializer(Change.serializer())

    @Test
    fun theKindFromTheFieldReportDecodesInsteadOfThrowing() {
        val text = """[{"kind":"set_kitchen_equipment","ovens":1,"burners":3}]"""
        // What the phone did before: the whole list fails on the one unknown kind.
        val e = assertFailsWith<SerializationException> { strict.decodeFromString(changes, text) }
        assertTrue("set_kitchen_equipment" in e.message.orEmpty(), e.message)

        val c = tolerant.decodeFromString(changes, text).single()
        assertIs<Change.Unknown>(c)
        assertEquals("set_kitchen_equipment", c.kind)
        assertEquals(1, c.raw.getValue("ovens").jsonPrimitive.int)
        assertEquals(3, c.raw.getValue("burners").jsonPrimitive.int)
    }

    @Test
    fun anUnknownChangeIsWrittenBackExactlyAsItCame() {
        // It sits in a stored batch and goes out again on push: nothing may be lost or renamed.
        val text = """[{"kind":"from_the_future","n":1,"words":["a","b"],"nested":{"x":null,"y":2.5},"flag":true}]"""
        val back = tolerant.encodeToString(changes, tolerant.decodeFromString(changes, text))
        assertEquals(Json.parseToJsonElement(text), Json.parseToJsonElement(back))
        assertEquals(1, Regex(""""kind"""").findAll(back).count(), "one kind, not a second one for the placeholder: $back")
    }

    @Test
    fun anUnknownKindBetweenTwoKnownOnesLeavesTheKnownOnesWorking() {
        val text = """
            [{"kind":"set_dislikes","words":["olives"]},
             {"kind":"from_the_future","anything":1},
             {"kind":"set_homemade_beans","on":true}]
        """.trimIndent()
        val list = tolerant.decodeFromString(changes, text)
        assertEquals(3, list.size)
        assertIs<Change.SetDislikes>(list[0])
        assertIs<Change.Unknown>(list[1])
        assertIs<Change.SetHomemadeBeans>(list[2])

        val after = list.fold(Snapshot()) { s, c -> c.apply(s) }
        assertEquals(listOf("olives"), after.data.household.dislikes)
        assertTrue(after.data.household.homemadeBeans)
        // The unknown one changed nothing of its own.
        assertEquals(Snapshot(), Change.Unknown("x", JsonObject(emptyMap())).apply(Snapshot()))
    }

    @Test
    fun aSyncPageWithAnUnknownKindDecodesWholeAndKeepsItsPosition() {
        val page = """
            {"events":[
              {"seq":5,"id":"e5","at":"2026-12-01T20:00:00Z","actorName":"server","deviceId":null,"summary":"Kitchen",
               "changes":[{"kind":"set_kitchen_equipment","ovens":1,"burners":3}]},
              {"seq":6,"id":"e6","at":"2026-12-01T20:01:00Z","actorName":"server","deviceId":"d1","summary":"Beans",
               "changes":[{"kind":"set_homemade_beans","on":true}]}
            ],"lastSeq":6}
        """.trimIndent()
        val decoded = tolerant.decodeFromString(SyncChanges.serializer(), page)
        assertEquals(listOf(5L, 6L), decoded.events.map { it.seq })
        assertEquals(6L, decoded.lastSeq)
        assertIs<Change.Unknown>(decoded.events[0].changes.single())
        assertIs<Change.SetHomemadeBeans>(decoded.events[1].changes.single())
    }

    @Test
    fun unknownChangesNeverTouchTheStateOrUndo() {
        val u = Change.Unknown("from_the_future", JsonObject(mapOf("n" to JsonPrimitive(1))))
        assertEquals(emptySet(), u.keys(Snapshot()))
        assertEquals(emptyList(), u.inverse(Snapshot()))
        assertEquals(listOf<Change>(u), u.wholeRecords(Snapshot()))
        assertTrue("from_the_future" in u.describe())
    }

    @Test
    fun onlyAnUnknownKindIsTolerated() {
        // A kind this build knows, with a field missing, is a real mistake: it still fails loudly.
        assertFailsWith<SerializationException> { tolerant.decodeFromString(changes, """[{"kind":"set_homemade_beans"}]""") }
        // And a change with no kind at all is not "newer", just malformed.
        assertFailsWith<SerializationException> { tolerant.decodeFromString(changes, """[{"on":true}]""") }
        // A known kind decodes to its own class, never to Unknown.
        assertIs<Change.SetHomemadeBeans>(tolerant.decodeFromString(changes, """[{"kind":"set_homemade_beans","on":false}]""").single())
    }

    /**
     * The server and the app share this one `Change` class, so within a build they can't disagree. They disagree
     * when a phone runs an older build than the server, and then the kinds the server added are the ones the phone
     * can't read. This list is that vocabulary written down: adding or renaming a kind fails here until it is listed,
     * which is the moment to check the phone side (Store.narrowSnapshot), docs/SYNC.md and the app's version.
     */
    @Test
    fun theWireVocabularyIsTheListedKinds() {
        val known = ChangeJson.knownKinds()
        assertEquals(
            KINDS, known,
            "Change kinds changed. Added: ${known - KINDS}. Removed: ${KINDS - known}. " +
                "Update KINDS, then make sure the app handles each new kind and bump its version, because a phone on an older build skips it.",
        )
    }

    @Test
    fun everyListedKindIsRecognisedNeverReadAsUnknown() {
        for (kind in KINDS) {
            // With its fields missing a known kind either decodes or fails on the missing field; it is never "unknown".
            val read = runCatching { tolerant.decodeFromString(Change.serializer(), """{"kind":"$kind"}""") }.getOrNull()
            assertTrue(read !is Change.Unknown, "$kind was read as unknown")
        }
        assertIs<Change.Unknown>(tolerant.decodeFromString(Change.serializer(), """{"kind":"not_a_kind"}"""))
    }

    private companion object {
        val KINDS = setOf(
            "add_water", "adjust_inventory", "advance_process", "delete_extra_item", "delete_food", "delete_inventory_item",
            "delete_person", "delete_plan_entry", "delete_planned_drink", "delete_product", "delete_recipe", "delete_storage_area",
            "delete_store", "delete_store_category", "discard_process", "finish_process", "log_process", "mark_inventory_checked",
            "move_inventory", "remember_match", "remove_substitution_feedback", "remove_water", "route_food", "set_appliance",
            "set_attendee_amounts", "set_auto_approve", "set_cooked", "set_default_store", "set_dislikes", "set_drink_count",
            "set_eaten", "set_homemade_beans", "set_instant_pot_beans", "set_inventory_expiry", "set_inventory_image",
            "set_inventory_level", "set_item_category", "set_match_memory", "set_recipe_image", "set_recipe_pairings",
            "set_recipe_prep", "set_schedule", "set_storage_areas", "set_store_categories", "set_time_zone", "set_water",
            "start_process", "substitution_feedback", "upsert_extra_item", "upsert_food", "upsert_inventory_item", "upsert_person",
            "upsert_plan_entry", "upsert_planned_drink", "upsert_product", "upsert_recipe", "upsert_storage_area", "upsert_store",
            "upsert_store_category",
        )
    }
}
