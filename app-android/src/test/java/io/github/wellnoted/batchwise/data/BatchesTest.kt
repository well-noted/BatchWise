package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.ProcessStep
import io.github.wellnoted.batchwise.core.inventory.ProcessTemplates
import io.github.wellnoted.batchwise.core.inventory.Processes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Things in progress on the phone: start, the attention card's one tap, move on, finish, and the assistant's tools. */
class BatchesTest {
    private val today = "2026-10-26"

    @Test
    fun kombuchaFromStartToTheFridge() {
        val store = memoryStore()
        // Started twelve days ago: in its first ferment, due a taste.
        val start = Batches.startChange(ProcessTemplates.KOMBUCHA, "Ginger kombucha", "2026-10-14", vessel = "3 L jar")
        store.commit("Start", listOf(start))
        val due = Batches.attention(store, today).single()
        assertEquals("First ferment", due.stage)
        assertEquals(ProcessStep.CHECK, due.next?.step)
        assertEquals("Checked", Batches.doNextLabel(due))

        // One tap on the card logs the check, and it's not due again today.
        val item = Batches.item(store, start.item.id)!!
        store.commit("Check", listOf(Batches.doNext(item, due, today)!!))
        assertTrue(Batches.attention(store, today).isEmpty())

        // Bottled for its second ferment, then finished into the fridge with a use-by.
        store.commit("Bottle", listOf(Batches.advanceChange(Batches.item(store, item.id)!!, 1, today)))
        assertEquals("Second ferment", Processes.status(Batches.item(store, item.id)!!, today)!!.stage)
        store.commit("Finish", listOf(Batches.finishChange(Batches.item(store, item.id)!!, today)))
        val done = store.inventory().single()
        assertEquals(StorageLocation.FRIDGE, done.location)
        assertEquals("2026-11-25", done.expires)
        assertTrue(Batches.list(store, today).isEmpty())
        assertEquals(1, Batches.list(store, today, includeFinished = true).size)
    }

    @Test
    fun somethingWithoutATemplateGetsItsOwnDays() {
        val spec = Batches.custom("Kimchi", minDays = 3, maxDays = 7, checkEveryDays = 1, keepDays = 60)
        val item = Batches.startChange(spec, "", "2026-10-22").item
        assertEquals("Kimchi", item.name)
        val s = Processes.status(item, today)!!
        assertEquals(4, s.day)
        assertTrue(s.readyToMoveOn)
        assertEquals(StorageLocation.OTHER, item.location)
    }

    @Test
    fun theAssistantCanRunABatch() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        fun call(name: String, json: String) = tools.execute(name, Json.parseToJsonElement(json).jsonObject)

        val started = call("start_process", """{"template":"sauerkraut","vessel":"1 L jar"}""")
        assertFalse(started.isError, started.result.toString())
        val id = started.result.jsonObject["id"]!!.jsonPrimitive.content
        assertNotNull(started.undoId)
        assertFalse(call("log_process", """{"id":"$id","taste":"salty, not sour yet","next_in_days":3}""").isError)
        assertTrue(call("advance_process", """{"id":"$id"}""").isError, "sauerkraut has one stage: it's finished, not moved on")
        assertFalse(call("finish_process", """{"id":"$id","amount":1}""").isError)
        assertNull(Batches.item(store, id)!!.process!!.next)
        assertTrue(call("start_process", """{"recipe_id":"nope"}""").isError)
    }

    @Test
    fun theDailyReminderTellsOnceAndAgainOnlyForSomethingNew() {
        val store = memoryStore()
        var told = 0
        assertFalse(ThawWorker.remind(store, "t", today, emptyList()) { told++ }, "nothing due, nothing said")
        assertTrue(ThawWorker.remind(store, "t", today, listOf("kimchi")) { told++ })
        assertFalse(ThawWorker.remind(store, "t", today, listOf("kimchi")) { told++ }, "the next hour stays quiet")
        assertTrue(ThawWorker.remind(store, "t", today, listOf("kimchi", "starter")) { told++ }, "the starter joined")
        assertTrue(ThawWorker.remind(store, "t", "2026-10-27", listOf("kimchi")) { told++ }, "a new day")
        assertEquals(3, told)
    }
}
