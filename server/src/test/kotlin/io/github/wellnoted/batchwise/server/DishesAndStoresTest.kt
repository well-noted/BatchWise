package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DishesAndStoresTest {
    private class Reply(val text: String, val warning: String?, val isError: Boolean) {
        val json get() = Json.parseToJsonElement(text)
    }

    private fun r(id: String, title: String, vararg ing: String, parent: String? = null, tags: Set<String> = emptySet(), foodId: String? = null) =
        Recipe(id, title, 4.0, ing.map { RecipeIngredient(it, foodId = foodId, quantity = 2.0, unit = MeasureUnit.CUP) }, parentId = parent, tags = tags)

    private val dir = Files.createTempDirectory("bw-dishes")

    private fun seeded(): BatchWiseService {
        val store = FileStore(dir)
        runBlocking {
            store.updateTokens {
                it + TokenRecord("agent", "claude", Tokens.hash("bw_agent"), Tokens.parseScopes(listOf("all=direct")), createdAt = "t")
            }
        }
        val s = BatchWiseService(store, foodsDbPath = dir.resolve("foods.sqlite"))
        runBlocking {
            s.submit(Principal.admin("x", "x"), "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertRecipe(r("lib-1", "Lentil Soup", "Lentils", "Carrot", foodId = "usda:172420")),
                Change.UpsertRecipe(r("lib-2", "lentil soup", "Lentils", "Carrot", "Cream")),
                Change.UpsertRecipe(r("lib-3", "Peanut Butter Bites", "Peanut butter", "Oats")),
                Change.UpsertRecipe(r("lib-4", "Green Smoothie", "Spinach", tags = setOf("meal:snack"))),
            ))
        }
        return s
    }

    private fun withMcp(s: BatchWiseService, block: suspend (call: suspend (tool: String, args: String) -> Reply, get: suspend (String) -> String) -> Unit) {
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_admin"))
        testApplication {
            application { batchWiseModule(s, config, PageFetcher()) }
            block({ tool, args ->
                val res = client.post("/mcp") {
                    bearerAuth("bw_agent")
                    contentType(ContentType.Application.Json)
                    header("Accept", "application/json, text/event-stream")
                    header("Host", "localhost")
                    setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$tool","arguments":$args}}""")
                }.bodyAsText().let { Json.parseToJsonElement(it).jsonObject["result"]!!.jsonObject }
                val content = res["content"]!!.jsonArray.map { it.jsonObject["text"]!!.jsonPrimitive.content }
                Reply(content.first(), content.getOrNull(1), res["isError"]?.jsonPrimitive?.content == "true")
            }, { path -> client.get(path).bodyAsText() })
        }
    }

    @Test
    fun searchShowsDishesWithVersionsAndCategories() = withMcp(seeded()) { call, _ ->
        val found = call("search_recipes", """{"query":"lentil"}""").json.jsonArray
        assertEquals(1, found.size, "two lentil soups are one dish")
        val dish = found.single().jsonObject
        assertEquals("main", dish["category"]!!.jsonPrimitive.content)
        assertEquals("true", dish["categoryGuessed"]!!.jsonPrimitive.content)
        assertEquals(listOf("lib-1", "lib-2"), dish["versions"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })

        assertEquals(setOf("Peanut Butter Bites", "Green Smoothie"),
            call("search_recipes", """{"category":"snack"}""").json.jsonArray.map { it.jsonObject["title"]!!.jsonPrimitive.content }.toSet())
        assertTrue(call("search_recipes", """{"category":"dessert"}""").isError)

        val open = call("list_uncategorized", """{"limit":10}""").json.jsonObject
        assertEquals(2, open["total"]!!.jsonPrimitive.content.toInt(), "the smoothie is tagged")
        assertEquals("snack", open["dishes"]!!.jsonArray.first { it.jsonObject["id"]!!.jsonPrimitive.content == "lib-3" }.jsonObject["guess"]!!.jsonPrimitive.content)
    }

    @Test
    fun categorizeAndVariationsCoverTheWholeDish() {
        val s = seeded()
        withMcp(s) { call, _ ->
            val filed = call("categorize_recipes", """{"recipe_ids":["lib-2"],"category":"lunch"}""")
            assertTrue(filed.text.contains("applied"), filed.text)
            assertTrue(s.snapshot.library.recipes.filter { it.id in setOf("lib-1", "lib-2") }.all { "meal:main" in it.tags })
            assertTrue(call("categorize_recipes", """{"recipe_ids":["lib-1"],"category":"main"}""").text.contains("unchanged"))

            val variant = """{"id":"mine-1","title":"Lentil soup, no cream","servings":4,"ingredients":[{"name":"Lentils","quantity":2,"unit":"CUP"}]}"""
            val saved = call("save_recipe", """{"recipe":$variant,"variant_of":"lib-2","variant_label":"Dairy-free"}""")
            assertTrue(saved.text.contains("applied"), saved.text)
            val mine = s.snapshot.library.recipes.first { it.id == "mine-1" }
            assertEquals("lib-2", mine.parentId)
            assertEquals(setOf("variant:Dairy-free", "meal:main"), mine.tags, "a variation joins its original's category")
            val versions = call("search_recipes", """{"query":"lentil"}""").json.jsonArray.single().jsonObject["versions"]!!.jsonArray
            assertTrue(versions.any { it.jsonObject["label"]!!.jsonPrimitive.content == "Dairy-free" }, versions.toString())
            assertTrue(call("save_recipe", """{"recipe":${variant.replace("mine-1", "lib-2")},"variant_of":"lib-2"}""").isError, "a variation needs its own id")

            val cleared = call("categorize_recipes", """{"recipe_ids":["mine-1"],"category":"none"}""")
            assertTrue(cleared.text.contains("applied"))
            assertTrue(s.snapshot.library.recipes.none { r -> r.tags.any { it.startsWith("meal:") } && r.id != "lib-4" })
        }
    }

    @Test
    fun storesAreSyncedAndRoutingIsChecked() {
        val s = seeded()
        withMcp(s) { call, _ ->
            assertTrue(call("route_food", """{"food_id":"usda:1","store_id":"costco"}""").isError, "unknown store")

            val added = call("add_store", """{"name":"H Mart"}""").json.jsonObject
            assertEquals("h-mart", added["store_id"]!!.jsonPrimitive.content)
            assertEquals("H Mart", s.snapshot.data.household.stores.first { it.id == "h-mart" }.name)
            assertEquals("unchanged", call("add_store", """{"name":"H Mart"}""").json.jsonObject["status"]!!.jsonPrimitive.content)

            assertTrue(call("route_food", """{"food_id":"gochujang","store_id":"h-mart"}""").text.contains("applied"))
            assertTrue(call("route_food", """{"food_id":"basil","store_id":"home"}""").text.contains("applied"))
            val stores = call("list_stores", "{}").json.jsonObject
            assertEquals("walmart", stores["default_store_id"]!!.jsonPrimitive.content)
            val byId = stores["stores"]!!.jsonArray.associate { it.jsonObject["store_id"]!!.jsonPrimitive.content to it.jsonObject }
            assertEquals(setOf("walmart", "h-mart", "home"), byId.keys)
            assertEquals("gochujang", byId["h-mart"]!!["foods"]!!.jsonArray.single().jsonObject["food_id"]!!.jsonPrimitive.content)

            assertTrue(call("route_food", """{"food_id":"gochujang"}""").text.contains("applied"))
            assertNull(s.snapshot.data.household.routing.byFood["gochujang"], "back to the default store")
        }
    }

    @Test
    fun missingFoodDatabaseIsReportedEverywhere() {
        val s = seeded()
        withMcp(s) { call, get ->
            val search = call("search_foods", """{"query":"lentils"}""")
            assertTrue(search.warning!!.contains("no food database") && search.warning.contains("2 recipe ingredients"), search.warning)
            assertNull(call("search_recipes", """{"query":"lentil"}""").warning, "recipe search doesn't need foods")

            val health = Json.parseToJsonElement(get("/api/health")).jsonObject
            assertEquals(0, health["usdaFoods"]!!.jsonPrimitive.content.toInt())
            assertTrue((health["warnings"] as JsonArray).single().jsonPrimitive.content.contains("foods.sqlite"))

            // Without nutrition the soup is scaled by servings, not dropped.
            val recipe = call("get_recipe", """{"id":"lib-2","people":["thomas"]}""").json.jsonObject
            val portion = recipe["portions"]!!.jsonArray.single().jsonObject
            assertEquals("servings", portion["mode"]!!.jsonPrimitive.content)
            assertTrue(portion["ingredients"]!!.jsonArray.first().jsonPrimitive.content.startsWith("½ cup"), portion.toString())
            assertTrue(recipe["problems"]!!.jsonPrimitive.content.contains("scaled by servings"))
        }
    }

    @Test
    fun agentsCanAddFoodsTheDatabaseLacksAndRouteThem() {
        val s = seeded()
        runBlocking {
            s.submit(Principal.admin("x", "x"), "seed", listOf(Change.UpsertRecipe(
                Recipe("curry", "Red curry", 4.0, listOf(
                    RecipeIngredient("red curry paste", quantity = 4.0, unit = MeasureUnit.TBSP),
                    RecipeIngredient("Coconut milk", quantity = 1.0, unit = MeasureUnit.CAN),
                )),
            )))
        }
        withMcp(s) { call, _ ->
            call("add_store", """{"name":"Mekong"}""")
            val added = call("add_food", """{"name":"Mae Ploy red curry paste","kcal":100,"protein_g":3,"carbs_g":13,"fat_g":4,
                "role":"FLAVOR","allergens":["SHELLFISH"],"store_section":"International","density_g_per_ml":1.1,
                "match_names":["red curry paste"],"store_id":"mekong"}""")
            assertTrue(added.text.contains("applied"), added.text)
            val id = added.json.jsonObject["food_id"]!!.jsonPrimitive.content
            assertEquals("food:mae-ploy-red-curry-paste", id)

            val food = s.snapshot.library.foods.single { it.id == id }
            assertTrue(!food.traitsVerified, "an agent's allergen info is shown as unconfirmed")
            assertEquals(id, s.snapshot.library.recipes.first { it.id == "curry" }.ingredients[0].foodId, "linked in the same change")
            assertEquals("mekong", s.snapshot.data.household.routing.byFood[id])
            assertTrue(call("search_foods", """{"query":"red curry paste"}""").text.contains(id), "findable afterwards")

            // Unknown nutrition is allowed, and it's said what that means.
            val noLabel = call("add_food", """{"name":"Mekong green curry paste","store_id":"mekong"}""")
            assertTrue(noLabel.text.contains("No calories given"), noLabel.text)
            assertEquals("mekong", s.snapshot.data.household.routing.byFood["food:mekong-green-curry-paste"])
            assertTrue(call("add_food", """{"name":"x","store_id":"nowhere"}""").isError)
            assertTrue(call("add_food", """{"name":"x","food_id":"usda:1"}""").isError)

            // Updating keeps what wasn't given.
            call("add_food", """{"name":"Mae Ploy red curry paste","food_id":"$id","kcal":110}""")
            val updated = s.snapshot.library.foods.single { it.id == id }
            assertEquals(110.0, updated.per100g.kcal)
            assertEquals(1.1, updated.densityGPerMl)
        }
    }

    @Test
    fun thingsNoRecipeNeedsCanGoOnTheList() {
        val s = seeded()
        withMcp(s) { call, _ ->
            call("add_food", """{"name":"Decaf coffee","store_section":"Coffee","match_names":["decaf coffee"]}""")
            val added = call("add_to_list", """{"items":[
                {"name":"Toilet paper","quantity":1,"section":"Household","note":"the 12-pack"},
                {"name":"decaf coffee","quantity":2,"unit":"LB","keep":true},
                {"name":"Party snacks","for_date":"2026-11-02"}]}""")
            assertTrue(added.text.contains("applied"), added.text)
            val coffee = s.snapshot.data.extras.single { it.name == "decaf coffee" }
            assertEquals("food:decaf-coffee", coffee.foodId, "linked through the remembered name")
            assertTrue(coffee.keep)

            val list = Json.parseToJsonElement(call("build_shopping_list", """{"from":"2026-10-19","to":"2026-10-25"}""").text).jsonObject
            val walmart = list["stores"]!!.jsonObject["walmart"]!!.jsonObject
            val paper = walmart["Household"]!!.jsonArray.single().jsonObject
            assertEquals("1", paper["need"]!!.jsonPrimitive.content)
            assertEquals("the 12-pack", paper["notes"]!!.jsonArray.single().jsonPrimitive.content)
            assertEquals("2 lb", walmart["Coffee"]!!.jsonArray.single().jsonObject["need"]!!.jsonPrimitive.content)
            assertTrue(!list.toString().contains("Party snacks"), "only on lists covering its date")

            assertTrue(call("add_to_list", """{"items":[{"name":"Bread","store_id":"nowhere"}]}""").isError)
            assertTrue(call("add_to_list", """{"items":[{"name":"Bread","food_id":"food:nope"}]}""").isError)

            val paperId = paper["extraIds"]!!.jsonArray.single().jsonPrimitive.content
            assertTrue(call("remove_from_list", """{"ids":["$paperId"]}""").text.contains("applied"))
            assertEquals(2, call("list_extra_items", "{}").json.jsonArray.size)
            assertTrue(call("remove_from_list", """{"ids":["x-missing"]}""").isError)
        }
    }

    @Test
    fun agentsCanVerifyMatchesFixAislesAndRecordReceiptPrices() {
        val s = seeded()
        runBlocking {
            s.submit(Principal.admin("x", "x"), "seed", listOf(
                Change.UpsertFood(io.github.wellnoted.batchwise.core.food.Food(
                    "usda:170172", "Nuts, coconut milk, raw (liquid expressed from grated meat and water)",
                    io.github.wellnoted.batchwise.core.nutrition.Nutrients(kcal = 230.0, fatG = 24.0), storeSection = "Nuts & seeds",
                )),
                Change.UpsertRecipe(Recipe("foil", "Foil packet fish", 2.0, listOf(
                    RecipeIngredient("Aluminum foil"), RecipeIngredient("Garnish of choice"), RecipeIngredient("Coconut milk", quantity = 1.0, unit = MeasureUnit.CUP),
                ))),
            ))
        }
        withMcp(s) { call, _ ->
            // Verify before saving.
            val foods = call("get_foods", """{"ids":["usda:170172","usda:1"]}""").json.jsonArray
            assertEquals("Nuts & seeds", foods[0].jsonObject["aisle"]!!.jsonPrimitive.content)
            assertEquals("no such food", foods[1].jsonObject["error"]!!.jsonPrimitive.content)
            val dry = call("confirm_ingredient_matches", """{"matches":[{"name":"Coconut milk","food_id":"usda:170172"}],"dry_run":true}""")
            assertTrue(dry.text.contains("Nuts, coconut milk") && s.snapshot.data.ingredientMatches.isEmpty(), dry.text)
            val bad = call("confirm_ingredient_matches", """{"matches":[{"name":"Coconut milk","food_id":"usda:1"}]}""")
            assertTrue(bad.isError && bad.text.contains("usda:1 (for 'Coconut milk')"), bad.text)
            assertTrue(call("confirm_ingredient_matches", """{"matches":[{"name":"Coconut milk","food_id":"usda:170172"}]}""").text.contains("applied"))

            // Equipment never reaches the queue; other non-foods can be marked.
            val pending = call("list_pending_matches", "{}").text
            assertTrue(!pending.contains("Aluminum foil"), pending)
            assertTrue(call("mark_not_food", """{"names":["Garnish of choice"]}""").text.contains("applied"))
            assertTrue(!call("list_pending_matches", "{}").text.contains("Garnish"))

            // Fix an aisle.
            val moved = call("set_food_details", """{"food_id":"usda:170172","aisle":"International"}""")
            assertTrue(moved.text.contains("applied"), moved.text)
            assertEquals("International", s.catalog().food("usda:170172")!!.storeSection)

            // Prices from a receipt always wait for a person.
            call("add_store", """{"name":"Mekong"}""")
            val priced = call("record_prices", """{"store_id":"mekong","date":"2026-10-24","items":[
                {"food_id":"usda:170172","name":"Aroy-D Coconut Milk 13.5 fl oz","price_cents":189,"package_amount":13.5,"package_unit":"FL_OZ"}]}""")
            assertTrue(priced.text.contains("proposed"), "a direct token still gets a proposal: ${priced.text}")
            assertTrue(s.snapshot.data.household.products.isEmpty())
            val proposal = s.store.proposals.single()
            s.decide(Principal.admin("phone", "phone"), proposal.id, approve = true)
            val product = s.snapshot.data.household.products.single()
            assertEquals(189L, product.priceCents)
            assertEquals("2026-10-24", product.priceSeen)
            assertEquals("receipt", product.priceSource)
            assertTrue(call("record_prices", """{"store_id":"nowhere","items":[{"food_id":"usda:170172","name":"x","price_cents":1}]}""").isError)
        }
    }
}

