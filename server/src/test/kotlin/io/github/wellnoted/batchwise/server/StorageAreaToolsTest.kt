package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** User-defined storage areas over MCP: the area tools, the area argument of the inventory tools, and the applied and proposed paths. */
class StorageAreaToolsTest {
    private class Reply(val text: String, val isError: Boolean) {
        val json: JsonElement get() = Json.parseToJsonElement(text)
        val obj: JsonObject get() = json.jsonObject
    }

    private val dir = Files.createTempDirectory("bw-areas")
    private val admin = Principal.admin("phone", "phone")
    private val today = "2026-10-25"
    private val clock = Clock.fixed(Instant.parse("${today}T12:00:00Z"), ZoneOffset.UTC)

    private val beans = Food("food:beans", "Black beans, cooked", Nutrients(kcal = 130.0, proteinG = 8.9, fatG = 0.5, carbsTotalG = 23.7), defaultRole = Role.PROTEIN)
    private val stewRecipe = Recipe(
        "stew", "Test stew", 4.0, listOf(RecipeIngredient("Black beans", beans.id, 400.0, MeasureUnit.G, role = Role.PROTEIN)),
        tags = setOf("meal:main"), storage = Storage(freezable = true, fridgeDays = 3),
    )

    private fun seeded(scopes: List<String> = listOf("all=direct")): BatchWiseService {
        val store = FileStore(dir)
        runBlocking { store.updateTokens { listOf(TokenRecord("agent", "claude", Tokens.hash("bw_agent"), Tokens.parseScopes(scopes), createdAt = "t")) } }
        val s = BatchWiseService(store, clock = clock)
        runBlocking {
            s.submit(admin, "seed", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertFood(beans), Change.UpsertRecipe(stewRecipe)))
        }
        return s
    }

    private fun withServer(s: BatchWiseService, block: suspend (call: suspend (tool: String, args: String) -> Reply) -> Unit) {
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_admin"))
        testApplication {
            application { batchWiseModule(s, config, PageFetcher(), assistant = null) }
            block { tool, args ->
                val body = client.post("/mcp") {
                    bearerAuth("bw_agent")
                    contentType(ContentType.Application.Json)
                    header("Accept", "application/json, text/event-stream")
                    header("Host", "localhost")
                    setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$tool","arguments":$args}}""")
                }.bodyAsText().let { Json.parseToJsonElement(it).jsonObject }
                val res = body["result"]?.jsonObject
                if (res == null) Reply(body["error"].toString(), true)
                else Reply(res["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content, res["isError"]?.jsonPrimitive?.content == "true")
            }
        }
    }

    private fun BatchWiseService.item(id: String) = snapshot.data.inventory.first { it.id == id }
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content
    private fun Reply.areaIds() = json.jsonArray.map { it.jsonObject.str("id") }

    private fun stock(s: BatchWiseService, vararg items: InventoryItem) = runBlocking {
        s.submit(admin, "stock", items.map { Change.UpsertInventoryItem(it) })
    }

    @Test
    fun aHouseholdStartsWithTheFourDefaultAreasAndCountsItsItems() {
        val s = seeded()
        stock(s, InventoryItem("ice", "Ice cream", location = StorageLocation.FREEZER, added = today), InventoryItem("jam", "Jam", added = today))
        withServer(s) { call ->
            val list = call("list_areas", "{}").json.jsonArray.map { it.jsonObject }
            assertEquals(listOf("area-fridge", "area-freezer", "area-pantry", "area-other"), list.map { it.str("id") })
            assertEquals(listOf("0", "1", "1", "0"), list.map { it.str("items") })
            val inv = call("get_inventory", "{}").json.jsonArray.map { it.jsonObject }
            val ice = inv.first { it.str("id") == "ice" }
            assertEquals("area-freezer", ice["area"]!!.jsonObject.str("id"))
            assertEquals("Freezer", ice["area"]!!.jsonObject.str("name"))
        }
        // Reading wrote nothing: the household still uses the built-in list.
        assertEquals(emptyList(), s.snapshot.data.household.storageAreas)
    }

    @Test
    fun addRenameAndRemoveAreasWithUniqueNames() {
        val s = seeded()
        withServer(s) { call ->
            val added = call("add_area", """{"name":"Garage freezer","type":"freezer"}""")
            assertEquals("applied", added.obj["result"]!!.jsonObject.str("status"), added.text)
            val id = added.obj["area"]!!.jsonObject.str("id")!!
            assertEquals(5, call("list_areas", "{}").json.jsonArray.size)
            assertTrue(call("add_area", """{"name":"garage FREEZER","type":"freezer"}""").isError)
            assertTrue(call("add_area", """{"name":"Cellar","type":"cellar"}""").isError)

            val renamed = call("rename_area", """{"area":"garage freezer","name":"Basement freezer"}""")
            assertEquals(id, renamed.obj["area"]!!.jsonObject.str("id"))
            assertEquals("Basement freezer", s.snapshot.data.household.storageAreas.first { it.id == id }.name)
            assertTrue(call("rename_area", """{"area":"$id","name":"fridge"}""").isError) // taken by the default Fridge
            assertEquals("Basement freezer", call("list_areas", "{}").json.jsonArray.map { it.jsonObject }.first { it.str("id") == id }.str("name"))

            val removed = call("remove_area", """{"area":"Basement freezer"}""")
            assertEquals("applied", removed.obj["result"]!!.jsonObject.str("status"), removed.text)
            assertEquals(4, call("list_areas", "{}").json.jsonArray.size)
        }
    }

    @Test
    fun withFourFreezersAnItemIsTrackedInTheOneItIsIn() {
        val s = seeded()
        withServer(s) { call ->
            for (n in listOf("Freezer A", "Freezer B", "Freezer C")) call("add_area", """{"name":"$n","type":"freezer"}""")
            // Several freezers: a bare location is a question, not a guess.
            val ask = call("update_inventory", """{"items":[{"id":"peas","name":"Peas","location":"freezer"}]}""")
            assertTrue(ask.isError && "Freezer A" in ask.text && "area" in ask.text, ask.text)
            assertTrue(call("update_inventory", """{"items":[{"id":"peas","name":"Peas","area":"freezer b"}]}""").let { !it.isError })
            assertEquals(StorageLocation.FREEZER, s.item("peas").location)
            assertEquals("area-freezer-b", s.item("peas").areaId)
            assertTrue(call("update_inventory", """{"items":[{"id":"corn","name":"Corn","area":"Freezer C"}]}""").let { !it.isError })

            val inB = call("get_inventory", """{"area":"Freezer B"}""").json.jsonArray.map { it.jsonObject.str("id") }
            assertEquals(listOf("peas"), inB)
            assertEquals(2, call("get_inventory", """{"location":"freezer"}""").json.jsonArray.size)
            val unknown = call("get_inventory", """{"area":"cellar"}""")
            assertTrue(unknown.isError && "area-freezer-c" in unknown.text, unknown.text)
            // An area and a location that disagree are refused.
            assertTrue(call("update_inventory", """{"items":[{"id":"x","name":"X","area":"Freezer A","location":"pantry"}]}""").isError)
            // Editing another field keeps the area.
            call("update_inventory", """{"items":[{"id":"peas","note":"bag"}]}""")
            assertEquals("area-freezer-b", s.item("peas").areaId)
        }
    }

    @Test
    fun movingBetweenAreasAcrossTypesAndWithACount() {
        val s = seeded()
        stock(s, InventoryItem("stew", "Stew", recipeId = "stew", personId = "thomas", quantity = Quantity(4.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = today))
        withServer(s) { call ->
            call("add_area", """{"name":"Freezer A","type":"freezer"}""")
            call("add_area", """{"name":"Freezer B","type":"freezer"}""")
            assertTrue(call("move_inventory", """{"id":"stew","to":"freezer"}""").isError) // which freezer?
            assertTrue(call("move_inventory", """{"id":"stew","to":"pantry","area":"Freezer A"}""").isError)
            val part = call("move_inventory", """{"id":"stew","area":"Freezer A","count":2}""")
            assertEquals("applied", part.obj["status"]?.jsonPrimitive?.content, part.text)
            assertEquals(2.0, s.item("stew").quantity!!.amount)
            val frozen = s.snapshot.data.inventory.first { it.areaId == "area-freezer-a" }
            assertEquals(StorageLocation.FREEZER, frozen.location)
            assertEquals(today, frozen.storedOn)
            // Between two freezers: moves as it is, keeping its freezing date; moving where it already is is refused.
            call("move_inventory", """{"id":"${frozen.id}","area":"Freezer B"}""")
            assertEquals("area-freezer-b", s.item(frozen.id).areaId)
            assertTrue(call("move_inventory", """{"id":"${frozen.id}","area":"Freezer B"}""").isError)
            // The rest thaws into the fridge: the default area of its type.
            call("move_inventory", """{"id":"${frozen.id}","to":"fridge"}""")
            assertEquals(StorageLocation.FRIDGE, s.item(frozen.id).location)
        }
    }

    @Test
    fun removingAnAreaWithItemsRefusesThenMovesThemInOneWrite() {
        val s = seeded()
        stock(s, InventoryItem("peas", "Peas", location = StorageLocation.FREEZER, areaId = null, added = today))
        withServer(s) { call ->
            call("add_area", """{"name":"Garage freezer","type":"freezer"}""")
            call("move_inventory", """{"id":"peas","area":"Garage freezer"}""")
            val refused = call("remove_area", """{"area":"Garage freezer"}""")
            assertTrue(refused.isError && "1 item" in refused.text && "area-fridge" in refused.text, refused.text)
            assertEquals("area-garage-freezer", s.item("peas").areaId)

            val moved = call("remove_area", """{"area":"Garage freezer","move_items_to":"Fridge"}""")
            assertEquals("applied", moved.obj["result"]!!.jsonObject.str("status"), moved.text)
            assertEquals(1, moved.obj["moved_items"]!!.jsonPrimitive.content.toInt())
            assertEquals(StorageLocation.FRIDGE, s.item("peas").location) // thawed
            assertEquals(today, s.item("peas").storedOn)
            // Both the item and the area change reach the sync feed.
            val kinds = s.syncChanges(admin, 0, 500).events.last().changes.map { it::class.simpleName }
            assertTrue("UpsertInventoryItem" in kinds && "DeleteStorageArea" in kinds, kinds.toString())
        }
        // The default Freezer is now the only freezer area and holds nothing, so it may go too; with an item in it, it may not.
        stock(s, InventoryItem("fish", "Fish", location = StorageLocation.FREEZER, added = today))
        withServer(s) { call ->
            val last = call("remove_area", """{"area":"Freezer"}""")
            assertTrue(last.isError && "last freezer area" in last.text, last.text)
        }
    }

    @Test
    fun boughtThingsAndBoxedLeftoversGoToTheNamedArea() {
        val s = seeded()
        withServer(s) { call ->
            call("add_area", """{"name":"Garage freezer","type":"freezer"}""")
            call("add_area", """{"name":"Shed freezer","type":"freezer"}""")
            assertTrue(call("add_purchase", """{"items":[{"name":"Frozen peas","location":"freezer"}]}""").isError)
            val bought = call("add_purchase", """{"items":[{"name":"Frozen peas","area":"Shed freezer"}]}""")
            assertTrue(!bought.isError, bought.text)
            assertEquals("area-shed-freezer", s.snapshot.data.inventory.first { it.name == "Frozen peas" }.areaId)
            assertEquals(StorageLocation.FREEZER, s.snapshot.data.inventory.first { it.name == "Frozen peas" }.location)

            val cooked = call("record_cooking", """{"recipe_id":"stew","servings":4,"leftovers":2,"leftover_area":"Garage freezer"}""")
            assertTrue(!cooked.isError, cooked.text)
            val box = s.snapshot.data.inventory.first { it.recipeId == "stew" }
            assertEquals(StorageLocation.FREEZER, box.location)
            assertEquals("area-garage-freezer", box.areaId)
            // With no area given, boxed leftovers go in the default area of their type.
            call("record_cooking", """{"recipe_id":"stew","servings":4,"leftovers":1,"date":"2026-10-26"}""")
            val fridgeBox = s.snapshot.data.inventory.first { it.recipeId == "stew" && it.location == StorageLocation.FRIDGE }
            assertTrue(fridgeBox.areaId == null || fridgeBox.areaId == "area-fridge", "boxed in ${fridgeBox.areaId}")
        }
    }

    @Test
    fun areaWritesFromAnAgentWithoutDirectRightsAreProposedAndAPendingAreaCantBeUsedYet() = runBlocking<Unit> {
        val s = seeded(listOf("all=propose"))
        stock(s, InventoryItem("peas", "Peas", location = StorageLocation.FREEZER, added = today))
        withServer(s) { call ->
            val add = call("add_area", """{"name":"Garage freezer","type":"freezer"}""")
            assertEquals("proposed", add.obj["result"]!!.jsonObject.str("status"), add.text)
            assertEquals(emptyList(), s.snapshot.data.household.storageAreas)
            // Nothing can use it before it is approved, and the error says why.
            val early = call("move_inventory", """{"id":"peas","area":"Garage freezer"}""")
            assertTrue(early.isError && "waiting for approval" in early.text, early.text)
            s.decide(admin, add.obj["result"]!!.jsonObject.str("proposalId")!!, approve = true)
            assertEquals(5, s.snapshot.data.household.storageAreas.size)

            val move = call("move_inventory", """{"id":"peas","area":"Garage freezer"}""")
            assertEquals("proposed", move.obj["status"]!!.jsonPrimitive.content, move.text)
            val remove = call("remove_area", """{"area":"Garage freezer","move_items_to":"Freezer"}""")
            assertEquals("proposed", remove.obj["result"]!!.jsonObject.str("status"), remove.text)
            // Approving the move first, then the removal, leaves the item in the default freezer; the proposals are independent.
            s.decide(admin, move.obj["proposalId"]!!.jsonPrimitive.content, approve = true)
            s.decide(admin, remove.obj["result"]!!.jsonObject.str("proposalId")!!, approve = true)
            assertEquals("area-freezer", s.snapshot.data.household.let { h -> io.github.wellnoted.batchwise.core.household.StorageAreas.areaOf(h, s.item("peas")).id })
            assertTrue(s.snapshot.data.household.storageAreas.none { it.id == "area-garage-freezer" })
        }
    }

    @Test
    fun anItemLeftInARemovedAreaFallsBackToTheDefaultAreaOfItsType() {
        val s = seeded()
        val garage = io.github.wellnoted.batchwise.core.household.StorageArea("area-garage", "Garage", StorageLocation.FREEZER)
        runBlocking {
            s.submit(admin, "area", listOf(Change.UpsertStorageArea(garage)))
            s.submit(admin, "stock", listOf(Change.UpsertInventoryItem(InventoryItem("a", "A", location = StorageLocation.FREEZER, areaId = garage.id, added = today))))
            // A removal approved after something else landed in the area: no move, the item is not lost.
            s.submit(admin, "remove", listOf(Change.DeleteStorageArea(garage.id)))
        }
        withServer(s) { call ->
            val item = call("get_inventory", "{}").json.jsonArray.single().jsonObject
            assertEquals("area-freezer", item["area"]!!.jsonObject.str("id"))
        }
    }
}
