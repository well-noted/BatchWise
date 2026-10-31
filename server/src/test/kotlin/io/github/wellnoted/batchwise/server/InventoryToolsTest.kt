package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.OpenFoodFacts
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.shopping.RoutingRules
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.foods.ProductLookup
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The inventory over MCP and REST. Foods, recipes and the barcode product are invented for the test. */
class InventoryToolsTest {
    private class Reply(val text: String, val isError: Boolean) {
        val json: JsonElement get() = Json.parseToJsonElement(text)
        val obj: JsonObject get() = json.jsonObject
    }

    private val dir = Files.createTempDirectory("bw-inventory")
    private val admin = Principal.admin("phone", "phone")
    private val today = "2026-10-25"
    private val clock = Clock.fixed(Instant.parse("${today}T12:00:00Z"), ZoneOffset.UTC)

    private val beans = Food("food:beans", "Black beans, cooked", Nutrients(kcal = 130.0, proteinG = 8.9, fatG = 0.5, carbsTotalG = 23.7), defaultRole = Role.PROTEIN, storeSection = "Canned & dry goods")
    private val rice = Food("food:rice", "Brown rice, cooked", Nutrients(kcal = 120.0, proteinG = 2.6, fatG = 1.0, carbsTotalG = 25.0), defaultRole = Role.CARB, storeSection = "Grains")
    private val spinach = Food("food:spinach", "Spinach", Nutrients(kcal = 23.0, proteinG = 2.9, fatG = 0.4, carbsTotalG = 3.6), defaultRole = Role.VEG, storeSection = "Produce")
    private val salt = Food("food:salt", "Salt", Nutrients(sodiumMg = 38758.0), densityGPerMl = 1.2)

    private val bowls = Recipe(
        "bowls", "Test bean and spinach bowls", 4.0,
        listOf(
            RecipeIngredient("Black beans", beans.id, 850.0, MeasureUnit.G, role = Role.PROTEIN),
            RecipeIngredient("Brown rice", rice.id, 600.0, MeasureUnit.G, role = Role.CARB),
            RecipeIngredient("Spinach", spinach.id, 200.0, MeasureUnit.G, role = Role.VEG),
            RecipeIngredient("Salt", salt.id, 1.0, MeasureUnit.TSP),
        ),
        tags = setOf("meal:main"), prepMinutes = 20, storage = Storage(freezable = true, fridgeDays = 3),
    )
    private val plan = listOf(
        PlanEntry("sun", "2026-10-25", "dinner", MealSource.FromRecipe("bowls"), listOf(Attendee("thomas"))),
        PlanEntry("mon", "2026-10-26", "lunch", MealSource.FromRecipe("bowls"), listOf(Attendee("thomas"))),
        PlanEntry("fri", "2026-10-30", "lunch", MealSource.FromRecipe("bowls"), listOf(Attendee("thomas"))),
    )

    private val productJson = """{"code":"0012345678905","status":1,"product":{"product_name":"Seasoned Black Beans","brands":"Testbrand",
        "quantity":"15 oz","categories_tags":["en:canned-foods","en:canned-black-beans"],"nutriments":{"energy-kcal_100g":91,"proteins_100g":6.1,"carbohydrates_100g":16.2,"fat_100g":0.4}}}"""
    private val lookup = ProductLookup { code -> if (code == "0012345678905") OpenFoodFacts.parse(productJson) else null }

    private fun seeded(scopes: List<String> = listOf("all=direct"), withLookup: Boolean = true): BatchWiseService {
        val store = FileStore(dir)
        runBlocking { store.updateTokens { listOf(TokenRecord("agent", "claude", Tokens.hash("bw_agent"), Tokens.parseScopes(scopes), createdAt = "t")) } }
        val s = BatchWiseService(store, clock = clock, products = if (withLookup) lookup else null)
        runBlocking {
            s.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertFood(beans), Change.UpsertFood(rice), Change.UpsertFood(spinach), Change.UpsertFood(salt),
                Change.UpsertRecipe(bowls), Change.RouteFood(salt.id, "home"),
            ) + plan.map { Change.UpsertPlanEntry(it) })
        }
        return s
    }

    private fun withServer(
        s: BatchWiseService,
        block: suspend (
            call: suspend (tool: String, args: String) -> Reply,
            get: suspend (path: String) -> String,
            post: suspend (path: String, body: String) -> String,
        ) -> Unit,
    ) {
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_admin"))
        testApplication {
            application { batchWiseModule(s, config, PageFetcher(), assistant = null) }
            block({ tool, args ->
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
            }, { path -> client.get(path) { bearerAuth("bw_admin") }.bodyAsText() }, { path, body ->
                client.post(path) { bearerAuth("bw_admin"); contentType(ContentType.Application.Json); setBody(body) }.bodyAsText()
            })
        }
    }

    private fun BatchWiseService.item(id: String) = snapshot.data.inventory.first { it.id == id }
    private fun BatchWiseService.itemNamed(name: String) = snapshot.data.inventory.first { it.name == name }
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content

    @Test
    fun savingItemsDatesLinksAndKeepsWhatWasntSaid() {
        val s = seeded()
        withServer(s) { call, _, _ ->
            val saved = call("update_inventory", """{"items":[{"name":"Black beans","amount":3,"unit":"can","unit_size":15,"unit_size_unit":"oz","restock":true}]}""")
            assertTrue(!saved.isError, saved.text)
            val id = saved.obj["ids"]!!.jsonArray.single().jsonPrimitive.content
            val item = s.item(id)
            assertEquals(today, item.added)
            assertEquals(beans.id, item.foodId) // "Black beans" clearly means the bean food
            assertEquals(Quantity(15.0, MeasureUnit.OZ), item.unitSize)
            // Editing one field keeps the rest.
            call("update_inventory", """{"items":[{"id":"$id","note":"top shelf"}]}""")
            val edited = s.item(id)
            assertEquals("top shelf", edited.note)
            assertEquals(3.0, edited.quantity!!.amount)
            assertTrue(edited.restock)
            assertEquals(today, edited.added)
            // Food ids must exist.
            assertTrue(call("update_inventory", """{"items":[{"name":"Mystery","food_id":"food:nope"}]}""").isError)
        }
    }

    @Test
    fun targetedEditsAndTheView() {
        val s = seeded()
        runBlocking {
            s.submit(admin, "stock", listOf(
                Change.UpsertInventoryItem(InventoryItem("beans", "Black beans", beans.id, Quantity(3.0, MeasureUnit.CAN), added = today)),
                Change.UpsertInventoryItem(InventoryItem("spinach", "Spinach", spinach.id, Quantity(300.0, MeasureUnit.G), location = StorageLocation.FRIDGE, added = "2026-10-22")),
                Change.UpsertInventoryItem(InventoryItem("stew", "Lentil stew", recipeId = "bowls", personId = "thomas", quantity = Quantity(4.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = today)),
            ))
        }
        withServer(s) { call, get, post ->
            val view = call("get_inventory", "{}").json.jsonArray.map { it.jsonObject }
            assertEquals("spinach", view.first().str("id")) // soonest first: the 27th
            assertEquals("2026-10-27", view.first().str("useBy"))
            assertEquals("soon", view.first().str("freshness"))
            assertEquals("leafy greens", view.first().str("kind"))
            assertEquals("true", view.first().str("canFreeze"))
            assertEquals(listOf("spinach"), call("get_inventory", """{"expiring_within_days":2}""").json.jsonArray.map { it.jsonObject.str("id") })

            assertTrue(!call("adjust_inventory", """{"items":[{"id":"beans","by":-1},{"id":"spinach","by":-100}]}""").isError)
            assertEquals(2.0, s.item("beans").quantity!!.amount)
            assertEquals(200.0, s.item("spinach").quantity!!.amount)
            assertTrue(call("adjust_inventory", """{"items":[{"id":"nope","by":-1}]}""").text.contains("inventory item nope"))

            call("set_inventory_level", """{"items":[{"id":"beans","level":"opened"}]}""")
            assertEquals(StockLevel.OPENED, s.item("beans").level)
            assertEquals(today, s.item("beans").opened)
            assertTrue(call("set_inventory_level", """{"items":[{"id":"beans","level":"half"}]}""").text.contains("in_stock, opened, low or out"))

            // Freeze two of the four stew containers: they become their own item in the freezer.
            call("move_inventory", """{"id":"stew","to":"freezer","count":2}""")
            assertEquals(2.0, s.item("stew").quantity!!.amount)
            val frozen = s.item("stew-freezer")
            assertEquals(StorageLocation.FREEZER, frozen.location)
            assertEquals("thomas", frozen.personId)
            // Freezing one more joins them.
            call("move_inventory", """{"id":"stew","to":"freezer","count":1}""")
            assertEquals(3.0, s.item("stew-freezer").quantity!!.amount)
            assertTrue(call("move_inventory", """{"id":"stew","to":"freezer","count":5}""").isError)

            call("set_use_by", """{"id":"spinach","date":"2026-10-29"}""")
            assertEquals("2026-10-29", s.item("spinach").expires)
            call("set_use_by", """{"id":"spinach"}""")
            assertNull(s.item("spinach").expires)

            call("mark_inventory_checked", """{"ids":["beans","spinach"]}""")
            assertEquals(today, s.item("beans").checked)

            // REST does the same, and every edit undoes.
            val r = Json.parseToJsonElement(post("/api/inventory/beans/adjust", """{"by": 4}""")).jsonObject
            assertEquals(6.0, s.item("beans").quantity!!.amount)
            post("/api/audit/${r.str("auditId")}/undo", "{}")
            assertEquals(2.0, s.item("beans").quantity!!.amount)
            post("/api/inventory/beans/level", """{"level":"low"}""")
            assertEquals(StockLevel.LOW, s.item("beans").level)
            post("/api/inventory/spinach/move", """{"to":"freezer"}""")
            assertEquals(StorageLocation.FREEZER, s.item("spinach").location)
            assertEquals(today, s.item("spinach").storedOn)
            post("/api/inventory/spinach/expiry", """{"expires":"2027-01-01","estimated":true}""")
            assertTrue(s.item("spinach").expiresEstimated)
            post("/api/inventory/checked", """{"ids":["stew"]}""")
            assertEquals(today, s.item("stew").checked)
            val rest = Json.parseToJsonElement(get("/api/inventory/view?location=freezer")).jsonArray.map { it.jsonObject.str("id") }
            assertEquals(setOf("spinach", "stew-freezer"), rest.toSet())
        }
    }

    @Test
    fun canFreezeOnlyWhereFreezingIsSensible() {
        val s = seeded()
        fun status(name: String, location: StorageLocation = StorageLocation.FRIDGE) =
            s.itemStatus(InventoryItem(name.lowercase().replace(' ', '-'), name, location = location, added = "2026-10-22"))
        for (name in listOf("Eggs", "Sour cream", "Bread flour", "Active dry yeast", "Baking powder", "Brown beech mushrooms", "Planet Oat oat milk", "Baby carrots", "Kimchi", "Sam Adams Lager")) {
            assertEquals(false, status(name).canFreeze, name)
        }
        for (name in listOf("Chicken thighs", "Ground turkey", "Salmon fillet", "Sliced bread", "Fresh blueberries", "Unsalted butter")) {
            assertEquals(true, status(name).canFreeze, name)
        }
        // Already frozen: nothing to suggest.
        assertEquals(false, status("Chicken thighs", StorageLocation.FREEZER).canFreeze)
        // Honey and gin don't spoil: no date, but "ok" rather than "unknown".
        for (name in listOf("Honey", "Bombay Sapphire gin")) {
            val st = status(name, StorageLocation.PANTRY)
            assertNull(st.useBy, name)
            assertEquals("keeps", st.basis, name)
            assertEquals("ok", st.freshness, name)
            assertEquals(false, st.canFreeze, name)
        }
    }

    @Test
    fun purchasesAndBarcodes() {
        val s = seeded()
        withServer(s) { call, get, post ->
            val found = call("lookup_barcode", """{"barcode":"0012345678905"}""").obj
            assertEquals("true", found.str("found"))
            assertEquals("Seasoned Black Beans", found["product"]!!.jsonObject.str("name"))
            assertEquals("Testbrand", found["product"]!!.jsonObject.str("brand"))

            // Scanning it makes a household food and an item one can in size; scanning again adds a can.
            val bought = call("add_purchase", """{"items":[{"barcode":"0012345678905"},{"name":"Spinach"},{"name":"Brown rice","count":2,"unit_size":2,"unit_size_unit":"lb"}]}""")
            assertTrue(!bought.isError, bought.text)
            val food = s.snapshot.library.foods.single { it.source?.barcode == "0012345678905" }
            val can = s.snapshot.data.inventory.single { it.barcode == "0012345678905" }
            assertEquals(food.id, can.foodId)
            assertEquals(Quantity(15.0, MeasureUnit.OZ), can.unitSize)
            assertEquals(StorageLocation.PANTRY, can.location)
            assertEquals(today, can.added)
            assertEquals(spinach.id, s.itemNamed("Spinach").foodId)
            assertEquals(StorageLocation.FRIDGE, s.itemNamed("Spinach").location)
            assertEquals(2.0, s.itemNamed("Brown rice").quantity!!.amount)

            call("add_purchase", """{"items":[{"barcode":"0012345678905"}]}""")
            assertEquals(2.0, s.snapshot.data.inventory.single { it.barcode == "0012345678905" }.quantity!!.amount)
            assertEquals(1, s.snapshot.library.foods.count { it.source?.barcode == "0012345678905" })

            val unknown = call("add_purchase", """{"items":[{"barcode":"00000000"}]}""")
            assertTrue(unknown.isError && unknown.text.contains("needs a name"), unknown.text)
            assertTrue(Json.parseToJsonElement(get("/api/barcode/00000000")).jsonObject.str("found") == "false")
            assertTrue(get("/api/barcode/123").contains("8 to 14 digits"))
            assertTrue(post("/api/inventory/purchases", """{"items":[{"name":"Oats","quantity":{"amount":1,"unit":"ITEM"}}]}""").contains("applied"))
        }
    }

    @Test
    fun barcodeLookupsCanBeOff() {
        val s = seeded(withLookup = false)
        withServer(s) { call, _, _ ->
            assertTrue(call("lookup_barcode", """{"barcode":"0012345678905"}""").text.contains("lookups are off"))
        }
    }

    @Test
    fun cookingEatingAndTheShoppingList() {
        val s = seeded()
        runBlocking {
            s.submit(admin, "stock", listOf(
                Change.UpsertInventoryItem(InventoryItem("beans", "Black beans", beans.id, Quantity(8.0, MeasureUnit.CAN), unitSize = Quantity(425.0, MeasureUnit.G), added = today)),
                Change.UpsertInventoryItem(InventoryItem("rice", "Brown rice", rice.id, Quantity(3000.0, MeasureUnit.G), added = today)),
                Change.UpsertInventoryItem(InventoryItem("spinach", "Spinach", spinach.id, Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = "2026-10-23")),
            ))
        }
        withServer(s) { call, get, post ->
            // Ready to cook: beans and rice are there, the spinach bag is (amount unknown), salt is a staple.
            val ready = call("what_can_i_cook", """{"people":["thomas"]}""").json.jsonArray.single().jsonObject
            assertEquals("READY", ready.str("readiness"))
            assertEquals("bowls", ready.str("recipeId"))
            val soon = call("expiring_soon", """{"days":3}""").obj
            assertEquals("spinach", soon["items"]!!.jsonArray.single().jsonObject.str("id"))
            assertEquals("bowls", soon["recipes"]!!.jsonArray.single().jsonObject.str("recipeId"))
            assertTrue(soon["suggestions"]!!.jsonArray.any { it.jsonPrimitive.content.contains("Freeze the spinach") })

            // A preview changes nothing.
            val preview = call("record_cooking", """{"recipe_ids":["bowls"],"from":"2026-10-25","to":"2026-10-31","apply":false}""").obj
            assertEquals("preview", preview.str("status"))
            assertTrue(s.snapshot.data.plan.all { it.cookedOn == null })

            val cooked = call("record_cooking", """{"recipe_ids":["bowls"],"from":"2026-10-25","to":"2026-10-31"}""").obj
            assertEquals("applied", cooked["result"]!!.jsonObject.str("status"))
            assertTrue(s.snapshot.data.plan.all { it.cookedOn == today })
            assertTrue(s.item("beans").quantity!!.amount < 8.0)
            assertEquals(StockLevel.OPENED, s.item("spinach").level)
            // Monday's box in the fridge, Friday's (past three days) in the freezer.
            assertEquals(StorageLocation.FRIDGE, s.item("leftover-bowls-thomas-$today").location)
            assertEquals(StorageLocation.FREEZER, s.item("leftover-bowls-thomas-$today-freezer").location)
            // Cooking again does nothing.
            assertEquals("nothing to do", call("record_cooking", """{"entry_ids":["mon"]}""").obj.str("status"))

            // The week's list leaves cooked meals out (and says so); ignoring inventory lists them again.
            val list = Json.parseToJsonElement(get("/api/shopping-list?from=2026-10-25&to=2026-10-31")).jsonObject
            assertTrue(list["notes"]!!.jsonArray.single().jsonPrimitive.content.contains("3 meals are already cooked"))
            val everything = Json.parseToJsonElement(get("/api/shopping-list?from=2026-10-25&to=2026-10-31&subtractInventory=false")).jsonObject
            assertTrue(everything["stores"]!!.jsonObject.isNotEmpty())

            // Eating Monday's lunch takes its box; the last box removes the item.
            call("mark_eaten", """{"entry_id":"mon"}""")
            assertTrue(s.snapshot.data.inventory.none { it.id == "leftover-bowls-thomas-$today" })
            assertTrue(s.snapshot.data.eaten.any { it.entryId == "mon" && it.personId == "thomas" })
            post("/api/plan/fri/eaten", """{"people":["thomas"]}""")
            assertTrue(s.snapshot.data.inventory.none { it.id == "leftover-bowls-thomas-$today-freezer" })
        }
    }

    @Test
    fun aWholeDishSaysEachPortionAsAShareAndGramsOnceWeighed() {
        val s = seeded()
        runBlocking {
            s.submit(admin, "stock", listOf(
                Change.UpsertInventoryItem(InventoryItem("beans", "Black beans", beans.id, Quantity(8.0, MeasureUnit.CAN), unitSize = Quantity(425.0, MeasureUnit.G), added = today)),
                Change.UpsertInventoryItem(InventoryItem("rice", "Brown rice", rice.id, Quantity(3000.0, MeasureUnit.G), added = today)),
            ))
        }
        withServer(s) { call, _, _ ->
            // Nothing is weighed unless somebody says: one container, no grams.
            val cooked = call("record_cooking", """{"entry_ids":["sun","mon","fri"],"whole_dish":["bowls"]}""").obj
            assertEquals("applied", cooked["result"]!!.jsonObject.str("status"))
            val id = "leftover-bowls-whole-$today-freezer" // Friday is past the fridge life, so the one container goes in the freezer
            val box = s.item(id)
            assertTrue(box.batch!!.single)
            assertNull(box.batch!!.grams)
            assertTrue(s.snapshot.data.inventory.none { it.id.startsWith("leftover-bowls-thomas") })

            suspend fun mondayShare(): JsonObject = call("get_recipe", """{"id":"bowls","people":["thomas"],"date":"2026-10-26","occasion":"lunch"}""").obj["portions"]!!
                .jsonArray.single().jsonObject["ofBatch"]!!.jsonObject
            val unweighed = mondayShare()
            assertEquals(id, unweighed.str("itemId"))
            assertNull(unweighed["grams"]?.takeIf { it !is kotlinx.serialization.json.JsonNull })
            assertTrue(unweighed.str("text")!!.startsWith("about "))
            val pct = unweighed["percent"]!!.jsonPrimitive.content.toInt()
            assertTrue(pct in 1..99)

            // Weighing is the user's to give; the estimate flag is carried into the wording.
            val weighed = call("weigh_batch", """{"item_id":"$id","total_grams":2400,"estimated":true}""").obj
            assertEquals("applied", weighed.str("status"))
            val withGrams = mondayShare()
            val grams = withGrams["grams"]!!.jsonPrimitive.content.toDouble()
            assertTrue(grams > 0 && grams < 2400)
            assertTrue(withGrams.str("text")!!.contains("take about") && withGrams.str("text")!!.contains("estimate"))
            assertEquals(true, withGrams["estimated"]!!.jsonPrimitive.content.toBoolean())

            // get_inventory lists the item's planned shares and what's left.
            val inv = call("get_inventory", "{}").json.jsonArray.map { it.jsonObject }.first { it.str("id") == id }
            assertTrue(inv["batchLeftGrams"]!!.jsonPrimitive.content.toDouble() > 0)
            val planned = inv["plannedShares"]!!.jsonArray.map { it.jsonObject }
            assertEquals(listOf("mon", "fri"), planned.map { it.str("entryId") })

            // Eating Monday's lunch takes its share off, and Friday's share of what's left is the same size.
            val before = s.item(id).quantity!!.amount
            call("mark_eaten", """{"entry_id":"mon"}""")
            val after = s.item(id).quantity!!.amount
            assertTrue(after < before)
            val invAfter = call("get_inventory", "{}").json.jsonArray.map { it.jsonObject }.first { it.str("id") == id }
            assertTrue(invAfter["batchLeftGrams"]!!.jsonPrimitive.content.toDouble() < inv["batchLeftGrams"]!!.jsonPrimitive.content.toDouble())
            assertEquals(listOf("fri"), invAfter["plannedShares"]!!.jsonArray.map { it.jsonObject.str("entryId") })

            // A scale reading of what's left sets the container; asking nothing of it is an error.
            call("weigh_batch", """{"item_id":"$id","left_grams":300}""")
            assertEquals(0.125, s.item(id).quantity!!.amount, 1e-6)
            assertTrue(call("weigh_batch", """{"item_id":"$id"}""").isError)
        }
    }

    @Test
    fun aRecipeMealEatenBeforeItWasCookedCountsAsMadeThatDay() {
        val s = seeded()
        withServer(s) { call, get, _ ->
            // Sunday's dinner was made on the spot; marking it eaten marks it cooked that day.
            assertEquals("applied", call("mark_eaten", """{"entry_id":"sun"}""").obj.str("status"))
            assertEquals("2026-10-25", s.snapshot.data.plan.first { it.id == "sun" }.cookedOn)
            assertTrue(s.snapshot.data.inventory.isEmpty())
            val list = Json.parseToJsonElement(get("/api/shopping-list?from=2026-10-25&to=2026-10-25")).jsonObject
            assertTrue(list["notes"]!!.jsonArray.single().jsonPrimitive.content.contains("already cooked"))
            // Unmarking it keeps the cook date.
            call("mark_eaten", """{"entry_id":"sun","eaten":false}""")
            assertEquals("2026-10-25", s.snapshot.data.plan.first { it.id == "sun" }.cookedOn)

            // A meal logged after it was had, with eaten: marked eaten and cooked in one change.
            val logged = call("set_meal", """{"date":"2026-10-24","occasion":"lunch","people":["thomas"],"recipe_id":"bowls","eaten":true}""").obj
            val id = logged.str("entryId")
            assertEquals("applied", logged["result"]!!.jsonObject.str("status"))
            assertEquals("2026-10-24", s.snapshot.data.plan.first { it.id == id }.cookedOn)
            assertTrue(s.snapshot.data.eaten.any { it.entryId == id && it.personId == "thomas" })

            // Without eaten, set_meal only plans it.
            val planned = call("set_meal", """{"date":"2026-10-28","occasion":"lunch","people":["thomas"],"recipe_id":"bowls"}""").obj.str("entryId")
            assertNull(s.snapshot.data.plan.first { it.id == planned }.cookedOn)
            assertTrue(s.snapshot.data.eaten.none { it.entryId == planned })

            // An outside meal is only marked eaten; a skipped one can't be.
            val out = call("set_meal", """{"date":"2026-10-24","occasion":"dinner","people":["thomas"],"external_name":"Dinner at a friend's","eaten":true}""").obj.str("entryId")
            assertNull(s.snapshot.data.plan.first { it.id == out }.cookedOn)
            assertTrue(s.snapshot.data.eaten.any { it.entryId == out })
            assertTrue(call("set_meal", """{"date":"2026-10-24","occasion":"snack1","people":["thomas"],"skip":true,"eaten":true}""").isError)
        }
    }

    @Test
    fun theCheckAndDecisions() {
        val s = seeded()
        runBlocking {
            s.submit(admin, "stock", listOf(
                Change.UpsertInventoryItem(InventoryItem("old", "Brown rice", rice.id, Quantity(500.0, MeasureUnit.G), added = "2026-08-01")),
                Change.UpsertInventoryItem(InventoryItem("pb", "PB2", quantity = Quantity(1.0, MeasureUnit.ITEM), added = today)),
                Change.UpsertInventoryItem(InventoryItem("greens", "Greens mix", quantity = Quantity(1.0, MeasureUnit.ITEM), added = today)),
            ))
        }
        withServer(s) { call, get, post ->
            val qs = call("inventory_check", "{}").json.jsonArray.map { it.jsonObject }
            assertEquals("old", qs.single().str("itemId"))
            assertEquals("NOT_SEEN", qs.single().str("reason"))
            call("mark_inventory_checked", """{"ids":["old"]}""")
            assertTrue(call("inventory_check", "{}").json.jsonArray.isEmpty())

            // Inventory names nothing could settle are decisions, alongside recipe names.
            val decisions = Json.parseToJsonElement(get("/api/decisions")).jsonObject
            val names = decisions["decisions"]!!.jsonArray.map { it.jsonObject.str("name") }
            assertTrue("PB2" in names, names.toString())
            assertTrue(call("list_pending_matches", "{}").text.contains("PB2"))
            // Settling one remembers it and links the item; "none" says it isn't food.
            val settled = post("/api/decisions", """{"answers":[{"name":"PB2","foodId":"${beans.id}"},{"name":"Greens mix","foodId":"none"}]}""")
            assertTrue(settled.contains("applied"), settled)
            assertEquals(beans.id, s.item("pb").foodId)
            assertEquals("none", s.snapshot.data.ingredientMatches["greens mix"])
            assertTrue(Json.parseToJsonElement(get("/api/decisions")).jsonObject["total"]!!.jsonPrimitive.content == "0")

            // confirm_ingredient_matches links inventory items with the name too.
            runBlocking { s.submit(admin, "more", listOf(Change.UpsertInventoryItem(InventoryItem("sp", "Baby spinach leaves", added = today)))) }
            call("confirm_ingredient_matches", """{"matches":[{"name":"Baby spinach leaves","food_id":"${spinach.id}"}]}""")
            assertEquals(spinach.id, s.item("sp").foodId)

            // link_inventory settles what it clearly can.
            runBlocking { s.submit(admin, "more", listOf(Change.UpsertInventoryItem(InventoryItem("bb", "black beans", added = today)))) }
            val linked = call("link_inventory", "{}").obj
            assertEquals("1", linked.str("linked"))
            assertEquals(beans.id, s.item("bb").foodId)
        }
    }

    @Test
    fun scopesAndProposalsApplyToTheStateAtApproval() {
        val s = seeded(scopes = listOf("all=propose"))
        runBlocking { s.submit(admin, "stock", listOf(Change.UpsertInventoryItem(InventoryItem("beans", "Black beans", beans.id, Quantity(3.0, MeasureUnit.CAN), added = today)))) }
        withServer(s) { call, _, post ->
            val proposed = call("adjust_inventory", """{"items":[{"id":"beans","by":-1}]}""").obj
            assertEquals("proposed", proposed.str("status"))
            // Meanwhile someone uses a can on the phone; approving later still only takes the agent's one.
            runBlocking { s.submit(admin, "phone", listOf(Change.AdjustInventory("beans", -1.0))) }
            post("/api/proposals/${proposed.str("proposalId")}/approve", "{}")
            assertEquals(1.0, s.item("beans").quantity!!.amount)
        }
        // Read-only tokens don't see the write tools.
        val reader = seeded(scopes = listOf("all=read"))
        withServer(reader) { call, _, _ ->
            assertTrue(call("adjust_inventory", """{"items":[{"id":"beans","by":-1}]}""").isError)
            assertTrue(!call("get_inventory", "{}").isError)
        }
    }

    @Test
    fun createPlanUsesLeftoversAndWhatsGoingOff() {
        val s = seeded()
        val spinachBowls = bowls.copy(id = "green", title = "Test green bowls")
        val plainBowls = bowls.copy(id = "plain", title = "Test plain bowls", ingredients = bowls.ingredients.filter { it.foodId != spinach.id })
        runBlocking {
            s.submit(admin, "stock", listOf(
                Change.UpsertRecipe(spinachBowls), Change.UpsertRecipe(plainBowls),
                Change.UpsertInventoryItem(InventoryItem("box", "Test bean and spinach bowls", recipeId = "bowls", personId = "thomas", quantity = Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = today)),
            ))
        }
        withServer(s) { call, _, _ ->
            val preview = call("create_plan", """{"from":"2026-11-02","to":"2026-11-03","occasions":["lunch"],"people":{"thomas":["lunch"]},"portions_per_cook":3}""").obj
            // The box keeps until the 28th (the recipe's three fridge days), so it doesn't cover November.
            assertTrue(preview["leftovers"]!!.jsonArray.isEmpty())
            // Monday's lunch is already planned; Tuesday comes from the box and Wednesday is cooked.
            val soon = call("create_plan", """{"from":"2026-10-27","to":"2026-10-28","occasions":["lunch"],"people":{"thomas":["lunch"]},"portions_per_cook":3}""").obj
            assertEquals("2026-10-27", soon["leftovers"]!!.jsonArray.single().jsonObject.str("date"))
            assertEquals(listOf("2026-10-28"), soon["chunks"]!!.jsonArray.single().jsonObject["days"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertEquals("2", soon.str("entries"))
        }
    }

    @Test
    fun syncMergesCountsAndTheFeedCarriesWholeRecords() = runBlocking<Unit> {
        val s = seeded()
        s.submit(admin, "stock", listOf(Change.UpsertInventoryItem(InventoryItem("beans", "Black beans", beans.id, Quantity(4.0, MeasureUnit.CAN), added = today))))
        val base = s.store.lastSeq
        // Two phones each use a can while offline: both count, and neither is a conflict.
        val a = s.syncPush(admin, io.github.wellnoted.batchwise.core.state.SyncPush("ande-phone", base, listOf(
            io.github.wellnoted.batchwise.core.state.SyncBatch("Used a can", "2026-10-25T10:00:00Z", listOf(Change.AdjustInventory("beans", -1.0))),
        )))
        val b = s.syncPush(admin, io.github.wellnoted.batchwise.core.state.SyncPush("thomas-phone", base, listOf(
            io.github.wellnoted.batchwise.core.state.SyncBatch("Used a can", "2026-10-25T09:00:00Z", listOf(Change.AdjustInventory("beans", -1.0), Change.SetInventoryLevel("beans", StockLevel.OPENED, today))),
        )))
        assertTrue(a.conflicts.isEmpty() && b.conflicts.isEmpty())
        assertEquals(2.0, s.item("beans").quantity!!.amount)
        assertEquals(StockLevel.OPENED, s.item("beans").level)

        // The feed sends what the changes made, as whole items every app version knows.
        val feed = s.syncChanges(admin, base, 10).events.flatMap { it.changes }
        assertTrue(feed.all { it is Change.UpsertInventoryItem }, feed.toString())
        assertEquals(2.0, (feed.last() as Change.UpsertInventoryItem).item.quantity!!.amount)
        // The audit still says what was asked for.
        assertEquals(listOf("Use 1 of beans", "Opened: beans"), s.store.readAudit(1).single().changes)

        // A whole-item edit still conflicts with another phone's newer edit of the same item.
        val older = s.syncPush(admin, io.github.wellnoted.batchwise.core.state.SyncPush("ande-phone", base, listOf(
            io.github.wellnoted.batchwise.core.state.SyncBatch("Rename", "2026-10-25T08:00:00Z", listOf(Change.UpsertInventoryItem(s.item("beans").copy(name = "Beans")))),
        )))
        assertEquals("server", older.conflicts.single().winner)
    }

    @Test
    fun oldInventoryIsMigratedOnceAtStart() = runBlocking<Unit> {
        // A data folder as an earlier version left it: items without dates or levels, and their history.
        val old = Files.createTempDirectory("bw-old")
        Files.writeString(old.resolve("household.json"), """{"inventory":[
            {"id":"i1","name":"Rice","quantity":{"amount":500.0,"unit":"G"},"location":"PANTRY"},
            {"id":"i2","name":"Tomatoes","quantity":{"amount":0.0,"unit":"CAN"},"location":"PANTRY"},
            {"id":"i3","name":"Oats"}]}""")
        Files.writeString(old.resolve("audit.jsonl"),
            """{"at":"2026-09-01T08:00:00Z","actorId":"p","actorName":"phone","summary":"Add rice","changes":["Inventory: Rice"],"id":"e1","seq":1,"applied":[{"kind":"upsert_inventory_item","item":{"id":"i1","name":"Rice"}}],"inverse":[{"kind":"delete_inventory_item","id":"i1"}],"keys":["inventory:i1"]}""" + "\n" +
                """{"at":"2026-09-05T08:00:00Z","actorId":"p","actorName":"phone","summary":"Add tomatoes","changes":["Inventory: Tomatoes"],"id":"e2","seq":2,"applied":[],"inverse":[],"keys":["inventory:i2"]}""" + "\n")
        val s = BatchWiseService(FileStore(old), clock = clock)
        val event = s.migrateInventory()!!
        assertEquals("2026-09-01", s.item("i1").added)
        assertEquals("2026-09-05", s.item("i2").added)
        assertEquals(StockLevel.OUT, s.item("i2").level)
        assertNull(s.item("i3").added)
        assertEquals(StockLevel.IN_STOCK, s.item("i1").level)
        assertNull(s.migrateInventory()) // nothing left to do
        // It's an ordinary event: phones get it, and it can be undone.
        assertEquals(3, s.store.lastSeq)
        s.undo(admin, event.id)
        assertNull(s.item("i1").added)
        // And a restart loads everything as saved.
        assertEquals(s.snapshot, BatchWiseService(FileStore(old), clock = clock).snapshot)
    }

    @Test
    fun restForCookingChecksAndLinks() {
        val s = seeded()
        runBlocking {
            s.submit(admin, "stock", listOf(
                Change.UpsertInventoryItem(InventoryItem("beans", "black beans", quantity = Quantity(8.0, MeasureUnit.CAN), unitSize = Quantity(425.0, MeasureUnit.G), added = "2026-08-01")),
                Change.UpsertInventoryItem(InventoryItem("rice", "Brown rice", rice.id, Quantity(3000.0, MeasureUnit.G), added = today)),
                Change.UpsertInventoryItem(InventoryItem("spinach", "Spinach", spinach.id, Quantity(300.0, MeasureUnit.G), location = StorageLocation.FRIDGE, added = "2026-10-24")),
            ))
        }
        withServer(s) { _, get, post ->
            // The beans aren't linked to a food yet, but their name matches the recipe line.
            val cookable = Json.parseToJsonElement(get("/api/cookable?people=thomas")).jsonArray.single().jsonObject
            assertEquals("READY", cookable.str("readiness"))
            assertTrue(get("/api/cookable?people=nobody").contains("no person"))

            val link = Json.parseToJsonElement(post("/api/inventory/link?apply=false", "{}")).jsonObject
            assertEquals("preview", link.str("status"))
            assertNull(s.item("beans").foodId)
            post("/api/inventory/link", "{}")
            assertEquals(beans.id, s.item("beans").foodId)

            val check = Json.parseToJsonElement(get("/api/inventory/check")).jsonArray
            assertEquals("beans", check.single().jsonObject.str("itemId")) // not seen since August
            val expiring = Json.parseToJsonElement(get("/api/inventory/expiring?days=5")).jsonObject
            assertEquals("spinach", expiring["items"]!!.jsonArray.single().jsonObject.str("id"))

            // Cooking something unplanned, with two portions boxed for the freezer.
            val cooked = Json.parseToJsonElement(post("/api/cook", """{"recipe_id":"bowls","servings":4,"leftovers":2,"leftover_location":"freezer"}""")).jsonObject
            assertEquals("applied", cooked["result"]!!.jsonObject.str("status"))
            assertEquals(2.0, s.item("leftover-bowls-$today-freezer").quantity!!.amount)
            assertEquals(6.0, s.item("beans").quantity!!.amount) // 850 g is two 425 g cans
            assertEquals(2400.0, s.item("rice").quantity!!.amount)
            assertTrue(post("/api/cook", "{}").contains("give entry_ids"))
        }
    }

    @Test
    fun theAssistantKeepsTheInventory() {
        val principal = io.github.wellnoted.batchwise.server.assistant.AssistantService(emptyMap(), "http://127.0.0.1:1/mcp").principal
        assertTrue(principal.can(io.github.wellnoted.batchwise.core.state.Domain.INVENTORY, io.github.wellnoted.batchwise.server.auth.Access.DIRECT))
        assertTrue(!principal.can(io.github.wellnoted.batchwise.core.state.Domain.HOUSEHOLD, io.github.wellnoted.batchwise.server.auth.Access.PROPOSE))
    }

    @Test
    fun theListSaysWhatsAtHomeAndBuysRegulars() {
        val s = seeded()
        runBlocking {
            s.submit(admin, "stock", listOf(
                Change.UpsertInventoryItem(InventoryItem("rice", "Brown rice", rice.id, Quantity(2000.0, MeasureUnit.G), level = StockLevel.LOW, added = today, restock = true)),
                Change.SetCooked(listOf("sun"), today),
            ))
        }
        withServer(s) { _, get, _ ->
            val list = Json.parseToJsonElement(get("/api/shopping-list?from=2026-10-26&to=2026-10-31")).jsonObject
            val lines = list["stores"]!!.jsonObject.values.flatMap { it.jsonObject.values.flatMap { l -> l.jsonArray.map { x -> x.jsonObject } } }
            val riceLine = lines.single { it.str("key") == rice.id }
            assertEquals("running low at home", riceLine["atHome"]!!.jsonArray.single().jsonPrimitive.content)
            assertTrue(riceLine["notes"]!!.jsonArray.any { it.jsonPrimitive.content == "running low at home" })
        }
    }
}
