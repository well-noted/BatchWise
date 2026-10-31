package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.ProcessSpec
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.SyncBatch
import io.github.wellnoted.batchwise.core.state.SyncPush
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.web.ApiJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Things being made, over MCP and REST, and what older apps see of them. Recipes, foods and batches are invented. */
class ProcessToolsTest {
    private val admin = Principal.admin("phone", "phone")
    private val today = "2026-10-25"
    private val cabbage = Food("food:cabbage", "Green cabbage", Nutrients(kcal = 25.0, proteinG = 1.3, carbsTotalG = 5.8), unitWeightsG = mapOf("item" to 900.0))
    private val kraut = Recipe(
        "kraut", "Test caraway sauerkraut", 1.0,
        listOf(RecipeIngredient("Cabbage", cabbage.id, 1.0, MeasureUnit.ITEM), RecipeIngredient("Caraway seeds", null, 1.0, MeasureUnit.TSP)),
        process = ProcessSpec(template = "sauerkraut"),
    )

    private fun seeded(scopes: List<String> = listOf("all=direct")): ToolHarness {
        val h = ToolHarness("${today}T12:00:00", scopes)
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertFood(cabbage), Change.UpsertRecipe(kraut),
                Change.UpsertInventoryItem(InventoryItem("cabbage", "Green cabbage", cabbage.id, Quantity(2.0, MeasureUnit.ITEM), StorageLocation.FRIDGE, added = "2026-10-20")),
            ))
        }
        return h
    }

    private fun ToolHarness.item(id: String) = service.snapshot.data.inventory.first { it.id == id }
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content

    @Test
    fun aKombuchaBatchThroughTheTools() {
        val h = seeded()
        h.run { call, _, _ ->
            assertEquals(listOf("kombucha", "sauerkraut", "sourdough-starter", "cook-dried-beans"), call("process_templates", "{}").json.jsonArray.map { it.jsonObject.str("template") })

            // Started eight days ago: it should have been tasted yesterday.
            val started = call("start_process", """{"template":"kombucha","name":"Ginger kombucha","amount":1,"vessel":"3 L jar","started":"2026-10-17"}""")
            assertTrue(!started.isError, started.text)
            val id = started.obj["item"]!!.jsonObject.str("id")!!
            assertEquals("applied", started.obj["result"]!!.jsonObject.str("status"))
            assertEquals(StorageLocation.OTHER, h.item(id).location)

            val due = call("process_attention", "{}").json.jsonArray.single().jsonObject
            assertEquals(id, due.str("itemId"))
            assertEquals("CHECK", due["next"]!!.jsonObject.str("step"))
            assertEquals("1", due.str("overdueDays"))
            assertEquals("true", due.str("readyToMoveOn"))

            // Tasted: not yet. Try again tomorrow.
            assertTrue(!call("log_process", """{"id":"$id","taste":"still sweet","ph":3.6,"next_in_days":1}""").isError)
            assertTrue(call("process_attention", "{}").json.jsonArray.isEmpty())
            assertEquals(1, call("process_attention", """{"within_days":1}""").json.jsonArray.size)
            assertEquals("still sweet", h.item(id).process!!.log.single().taste)

            // Bottled into six: the second ferment.
            assertTrue(!call("advance_process", """{"id":"$id","amount":6}""").isError)
            val listed = call("list_processes", "{}").json.jsonArray.single().jsonObject
            assertEquals("Second ferment", listed.str("stage"))
            assertEquals(6.0, h.item(id).quantity!!.amount)
            assertTrue(call("advance_process", """{"id":"$id"}""").text.contains("last stage"))
            assertTrue(call("advance_process", """{"id":"$id","stage":"Third ferment"}""").text.contains("no stage 'Third ferment'"))

            // Into the fridge: ordinary stock with a use-by.
            assertTrue(!call("finish_process", """{"id":"$id"}""").isError)
            val done = h.item(id)
            assertEquals(StorageLocation.FRIDGE, done.location)
            assertEquals(today, done.added)
            assertEquals("2026-11-24", done.expires)
            val view = call("get_inventory", """{"location":"fridge"}""").json.jsonArray.map { it.jsonObject }.first { it.str("id") == id }
            assertEquals("ok", view.str("freshness"))
            assertEquals("estimate", view.str("basis"))
            assertTrue(call("list_processes", "{}").json.jsonArray.isEmpty())
            assertEquals(1, call("list_processes", """{"include_finished":true}""").json.jsonArray.size)
            assertTrue(call("finish_process", """{"id":"$id"}""").text.contains("was finished on $today"))
            assertTrue(call("log_process", """{"id":"cabbage"}""").text.contains("isn't something being made"))
            assertTrue(call("log_process", """{"id":"$id","type":"stage"}""").text.contains("check, feed or note"))
            assertTrue(call("start_process", "{}").text.contains("give template, recipe_id, or kind and stages"))
        }
    }

    @Test
    fun aRecipeStartsABatchAndUsesItsIngredients() {
        val h = seeded()
        h.run { _, get, post ->
            // In progress, it has no use-by and isn't stock, so it doesn't show as going off.
            val started = Json.parseToJsonElement(post("/api/processes", """{"recipe_id":"kraut","vessel":"1 L crock"}""")).jsonObject
            val item = started["item"]!!.jsonObject
            val id = item.str("id")!!
            assertEquals("Test caraway sauerkraut", item.str("name"))
            assertEquals("kraut", h.item(id).process!!.recipeId)
            assertEquals(1.0, h.item("cabbage").quantity!!.amount) // one cabbage went in
            assertEquals(listOf("Caraway seeds"), started["notTracked"]!!.jsonArray.map { it.jsonPrimitive.content })
            val view = Json.parseToJsonElement(get("/api/inventory/view")).jsonArray.map { it.jsonObject }.first { it.str("id") == id }
            assertEquals("in_progress", view.str("freshness"))
            assertEquals("in progress", view.str("basis"))
            assertTrue(Json.parseToJsonElement(get("/api/inventory/expiring?days=400")).jsonObject["items"]!!.jsonArray.none { it.jsonObject.str("id") == id })

            // A custom ferment, logged and discarded over REST.
            val sauce = Json.parseToJsonElement(post("/api/processes", """{"kind":"hot sauce","stages":[{"name":"Ferment","minDays":7,"maxDays":21,"checkEveryDays":3}]}""")).jsonObject
            val sauceId = sauce["item"]!!.jsonObject.str("id")!!
            assertEquals("Hot sauce", sauce["item"]!!.jsonObject.str("name"))
            assertTrue(post("/api/processes/$sauceId/log", """{"type":"note","notes":"added garlic"}""").contains("applied"))
            assertTrue(post("/api/processes/$sauceId/discard", "").contains("applied"))
            assertTrue(h.service.snapshot.data.inventory.none { it.id == sauceId })
            assertEquals(1, Json.parseToJsonElement(get("/api/processes")).jsonArray.size)
            assertEquals(4, Json.parseToJsonElement(get("/api/processes/templates")).jsonArray.size)

            // Starting from the recipe is one change: undo takes the batch away and puts the cabbage back.
            val audit = started["result"]!!.jsonObject.str("auditId")!!
            assertTrue(post("/api/audit/$audit/undo", "").contains("applied"))
            assertTrue(h.service.snapshot.data.inventory.none { it.id == id })
            assertEquals(2.0, h.item("cabbage").quantity!!.amount)
        }
    }

    @Test
    fun olderAppsSeeWholeItemsAndDontDropTheProcess() {
        val h = seeded()
        h.run { call, get, post ->
            val id = call("start_process", """{"template":"sourdough-starter","name":"Rye starter"}""").obj["item"]!!.jsonObject.str("id")!!
            call("log_process", """{"id":"$id","type":"feed"}""")
            call("advance_process", """{"id":"$id","stage":"On the counter"}""")
            call("finish_process", """{"id":"$id","location":"fridge"}""")
            val sauce = call("start_process", """{"kind":"yogurt","stages":[{"name":"Incubate","minDays":1,"maxDays":1}]}""").obj["item"]!!.jsonObject.str("id")!!
            call("discard_process", """{"id":"$sauce","reason":"didn't set"}""")

            // The feed carries only item upserts and deletes, which every app version knows.
            val events = Json.parseToJsonElement(get("/api/sync/changes?after=0")).jsonObject["events"]!!.jsonArray
            val kinds = events.flatMap { e -> e.jsonObject["changes"]!!.jsonArray.map { it.jsonObject.str("kind") } }.toSet()
            assertTrue(kinds.none { it!!.endsWith("_process") }, kinds.toString())
            assertTrue("upsert_inventory_item" in kinds && "delete_inventory_item" in kinds, kinds.toString())

            // An older app renames the starter and pushes the whole item, without the field it doesn't know.
            val seen = h.item(id)
            val push = SyncPush("old-phone", events.size.toLong(), listOf(SyncBatch("Rename", "2026-10-25T12:30:00Z", listOf(Change.UpsertInventoryItem(seen.copy(name = "Rye", process = null))))))
            val body = ApiJson.encodeToString(SyncPush.serializer(), push)
            assertTrue(!body.contains("\"process\""))
            assertTrue(post("/api/sync/push", body).contains("\"applied\""))
            assertEquals("Rye", h.item(id).name)
            assertEquals(seen.process, h.item(id).process)
            // The same through update_inventory.
            call("update_inventory", """{"items":[{"id":"$id","note":"top shelf"}]}""")
            assertEquals(seen.process, h.item(id).process)
            assertNull(h.item(id).process!!.next) // finished
        }
    }

    @Test
    fun aProposingAgentsBatchWaitsForApproval() {
        val h = seeded(listOf("all=propose"))
        h.run { call, _, _ ->
            val r = call("start_process", """{"template":"sauerkraut"}""")
            assertEquals("proposed", r.obj["result"]!!.jsonObject.str("status"))
            assertTrue(h.service.snapshot.data.inventory.none { it.process != null })
        }
    }
}
