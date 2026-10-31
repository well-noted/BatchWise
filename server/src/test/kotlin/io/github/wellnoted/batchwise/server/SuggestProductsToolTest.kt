package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.cart.PriceProvider
import io.github.wellnoted.batchwise.core.cart.ProductQuote
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodSource
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.shopping.Store
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.prices.PriceProviderException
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
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** list_unmapped_foods(store, include_variants, rank) and suggest_products with a fake store search. */
class SuggestProductsToolTest {
    private val admin = Principal.admin("phone", "phone")

    /** A store whose catalog is canned per query; "boom" throws, "limited" is rate-limited. */
    private class FakeStore(override val id: String, val catalog: Map<String, List<ProductQuote>>) : PriceProvider {
        val queries = mutableListOf<String>()
        override suspend fun search(query: String, limit: Int): List<ProductQuote> {
            queries += query
            if (query == "boom") throw PriceProviderException("store is down", 500)
            if (query == "limited") throw PriceProviderException("Too Many Requests", 429)
            return catalog[query].orEmpty()
        }
        override suspend fun quotes(skus: List<String>) = emptyList<ProductQuote>()
    }

    private fun q(sku: String, name: String, cents: Long, size: Quantity, store: Boolean = false, stock: Boolean = true, image: String? = null) =
        ProductQuote(sku, name, cents, stock, packageQuantity = size, storeBrand = store, imageUrl = image)

    private val kroger = FakeStore(
        "kroger",
        mapOf(
            "soy sauce" to listOf(
                q("1", "Kikkoman Soy Sauce 10 fl oz", 300, Quantity(10.0, MeasureUnit.FL_OZ), image = "https://img.example/1.jpg"),
                q("2", "Kroger Soy Sauce 15 fl oz", 250, Quantity(15.0, MeasureUnit.FL_OZ), store = true),
                q("3", "Lee Kum Kee Soy Sauce 64 fl oz", 900, Quantity(64.0, MeasureUnit.FL_OZ), stock = false),
            ),
            "rice noodles" to listOf(q("4", "Thai Kitchen Rice Noodles 14 oz", 350, Quantity(14.0, MeasureUnit.OZ))),
            "bananas" to listOf(q("5", "Bananas 3 lb", 200, Quantity(3.0, MeasureUnit.LB))),
        ),
    )

    private suspend fun seeded(): BatchWiseService {
        val s = BatchWiseService(FileStore(Files.createTempDirectory("bw-suggest")), priceProviders = mapOf("kroger" to kroger))
        fun food(id: String, name: String, kind: String = "usda") = Food(id, name, Nutrients(kcal = 100.0), source = FoodSource(kind))
        val today = s.today()
        s.submit(
            admin, "seed",
            listOf(
                Change.UpsertFood(food("soy1", "Soy sauce made from soy (tamari)")),
                Change.UpsertFood(food("soy2", "Soy sauce made from soy and wheat (shoyu)")),
                Change.UpsertFood(food("noodle-cooked", "Rice noodles, cooked")),
                Change.UpsertFood(food("noodle-dry", "Rice noodles, dry")),
                Change.UpsertFood(food("banana", "Bananas, raw")),
                Change.UpsertFood(food("kimchi-brand", "Kimchi, Seoul Market", kind = "off")),
                Change.UpsertFood(food("salt", "Salt")),
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertStore(Store("kroger", "Kroger")),
                // Library-popular recipe (not planned): soy sauce twice, cooked noodles.
                Change.UpsertRecipe(Recipe("stirfry", "Stir fry", 1.0, listOf(RecipeIngredient("Soy sauce", "soy1", 2.0, MeasureUnit.TBSP), RecipeIngredient("Noodles", "noodle-cooked", 100.0, MeasureUnit.G)))),
                Change.UpsertRecipe(Recipe("marinade", "Marinade", 1.0, listOf(RecipeIngredient("Soy sauce", "soy2", 2.0, MeasureUnit.TBSP), RecipeIngredient("Tamari", "soy1", 1.0, MeasureUnit.TBSP), RecipeIngredient("Salt", "salt", 1.0, MeasureUnit.TSP)))),
                Change.UpsertRecipe(Recipe("noodles", "Noodle bowl", 1.0, listOf(RecipeIngredient("Noodles", "noodle-dry", 100.0, MeasureUnit.G), RecipeIngredient("Kimchi", "kimchi-brand", 50.0, MeasureUnit.G)))),
                // The one recipe actually planned: bananas.
                Change.UpsertRecipe(Recipe("smoothie", "Smoothie", 1.0, listOf(RecipeIngredient("Banana", "banana", 2.0, MeasureUnit.ITEM)))),
                Change.UpsertPlanEntry(PlanEntry("p1", today, "breakfast", MealSource.FromRecipe("smoothie"), listOf(Attendee("thomas")))),
                Change.RouteFood("salt", "home"),
                Change.RouteFood("noodle-dry", "kroger"),
            ),
        )
        return s
    }

    private fun withMcp(s: BatchWiseService, block: suspend (call: suspend (tool: String, args: String) -> JsonElement) -> Unit) {
        val dir = Files.createTempDirectory("bw-mcp")
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_admin"))
        runBlocking {
            s.store.updateTokens {
                it + io.github.wellnoted.batchwise.server.auth.TokenRecord("agent", "claude", Tokens.hash("bw_agent"), Tokens.parseScopes(listOf("all=propose")), createdAt = "t")
            }
        }
        io.ktor.server.testing.testApplication {
            application { batchWiseModule(s, config, PageFetcher()) }
            block { tool, args ->
                val r = client.post("/mcp") {
                    bearerAuth("bw_agent")
                    contentType(ContentType.Application.Json)
                    header("Accept", "application/json, text/event-stream")
                    header("Host", "localhost")
                    setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$tool","arguments":$args}}""")
                }
                val res = Json.parseToJsonElement(r.bodyAsText()).jsonObject["result"]!!.jsonObject
                val text = res["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content
                if (res["isError"]?.jsonPrimitive?.content == "true") JsonObject(mapOf("error" to kotlinx.serialization.json.JsonPrimitive(text)))
                else Json.parseToJsonElement(text)
            }
        }
    }

    private fun JsonElement.ids() = jsonArray.map { it.jsonObject["foodId"]!!.jsonPrimitive.content }
    private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content

    @Test
    fun unmappedFoodsAreRankedByThePlanByDefaultAndByTheLibraryOnRequest() {
        val s = runBlocking { seeded() }
        withMcp(s) { call ->
            val plan = call("list_unmapped_foods", "{}")
            assertEquals("banana", plan.ids().first(), "the planned smoothie comes first")
            assertEquals(1, plan.jsonArray.first().jsonObject["plannedRecipes"]!!.jsonPrimitive.content.toInt())
            val library = call("list_unmapped_foods", """{"rank":"library"}""")
            assertEquals("soy1", library.ids().first(), "used by two recipes in the library: ${library.ids()}")
            assertTrue(call("list_unmapped_foods", """{"rank":"nope"}""").jsonObject.containsKey("error"))
        }
    }

    @Test
    fun theStoreParameterAsksWhatIsUnmappedThereAndHomeFoodsNeverAppear() {
        val s = runBlocking { seeded() }
        withMcp(s) { call ->
            val today = call("list_unmapped_foods", "{}")
            assertTrue("salt" !in today.ids(), "salt is at home")
            val atKroger = call("list_unmapped_foods", """{"store":"kroger"}""")
            assertEquals(today.ids().toSet(), atKroger.ids().toSet(), "every bought food lacks a Kroger product")
            val routed = atKroger.jsonArray.associate { it.jsonObject.str("foodId") to it.jsonObject["routedHere"]?.jsonPrimitive?.content }
            assertEquals("true", routed["noodle-dry"], "routed to Kroger")
            assertEquals("false", routed["banana"])
            val only = call("list_unmapped_foods", """{"store":"kroger","routed_only":true}""")
            assertEquals(listOf("noodle-dry"), only.ids())
            assertTrue(call("list_unmapped_foods", """{"store":"costco"}""").jsonObject.containsKey("error"))
            assertTrue(call("list_unmapped_foods", """{"store":"home"}""").jsonObject.containsKey("error"))
        }
    }

    @Test
    fun includeVariantsGroupsFamiliesAndFlagsCookedAndBrandLockedMembers() {
        val s = runBlocking { seeded() }
        withMcp(s) { call ->
            val families = call("list_unmapped_foods", """{"include_variants":true,"store":"kroger"}""").jsonObject["families"]!!.jsonArray.map { it.jsonObject }
            val soy = families.single { it.str("family") == "soy sauce" }
            assertEquals(setOf("soy1", "soy2"), soy["members"]!!.jsonArray.map { it.jsonObject.str("foodId") }.toSet())
            assertEquals("soy sauce", soy.str("searchQuery"))
            assertEquals(2, soy["recipes"]!!.jsonPrimitive.content.toInt())
            val noodles = families.single { it.str("family") == "rice noodle" }
            assertEquals("noodle-dry", noodles.str("buyableFoodId"), "the cooked variant is not what a store sells")
            assertEquals("noodle-dry", noodles["members"]!!.jsonArray.first().jsonObject.str("foodId"), "buyable member first")
            assertEquals("rice noodles", noodles.str("searchQuery"))
            val kimchi = families.single { it.str("family").startsWith("kimchi") }
            assertEquals(null, kimchi["buyableFoodId"], "brand-locked only")
            assertEquals("true", kimchi["members"]!!.jsonArray.first().jsonObject["brandLocked"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun suggestProductsRanksNeutrallyByDefaultAndShowsWhyAndReadyItems() {
        val s = runBlocking { seeded() }
        withMcp(s) { call ->
            val r = call("suggest_products", """{"food_ids":["soy1"],"store":"kroger"}""").jsonObject
            assertEquals("true", r["rule"]!!.jsonObject["neutral"]!!.jsonPrimitive.content)
            assertEquals("true", r["dry_run"]!!.jsonPrimitive.content)
            val food = r["results"]!!.jsonArray.single().jsonObject
            assertEquals("soy sauce", food.str("query"))
            val cands = food["candidates"]!!.jsonArray.map { it.jsonObject }
            assertEquals(listOf("1", "2", "3"), cands.map { it.str("sku") }, "search order; the out-of-stock one stays last")
            assertEquals("https://img.example/1.jpg", cands[0].str("imageUrl"))
            assertTrue(cands[2]["why"]!!.jsonArray.any { it.jsonPrimitive.content == "out of stock" })
            assertEquals("soy1", cands[0]["map_item"]!!.jsonObject.str("food_id"))
            assertEquals("FL_OZ", cands[0]["map_item"]!!.jsonObject.str("package_unit"))
            assertEquals(listOf("1"), r["ready_items"]!!.jsonArray.map { it.jsonObject.str("product") })
            assertEquals(0, s.snapshot.data.household.products.size, "read-only by default")
        }
    }

    @Test
    fun theCallersRuleDecidesAndNothingIsMappedUntilItsApplied() {
        val s = runBlocking { seeded() }
        withMcp(s) { call ->
            val store = call("suggest_products", """{"food_ids":["soy1"],"store":"kroger","prefer":{"brand":"store","sort":"unit_price"}}""").jsonObject
            assertEquals("false", store["rule"]!!.jsonObject["neutral"]!!.jsonPrimitive.content)
            assertEquals(listOf("2", "1", "3"), store["results"]!!.jsonArray.single().jsonObject["candidates"]!!.jsonArray.map { it.jsonObject.str("sku") })
            val small = call("suggest_products", """{"food_ids":["soy1"],"store":"kroger","prefer":{"max_package":"12 fl oz","in_stock":true}}""").jsonObject
            assertEquals(listOf("1"), small["results"]!!.jsonArray.single().jsonObject["candidates"]!!.jsonArray.map { it.jsonObject.str("sku") })

            assertTrue(call("suggest_products", """{"food_ids":["soy1"],"store":"kroger","prefer":{"colour":"red"}}""").jsonObject.containsKey("error"))
            assertTrue(call("suggest_products", """{"food_ids":["soy1"],"store":"kroger","apply":true}""").jsonObject["error"]!!.jsonPrimitive.content.contains("prefer"), "apply without a rule is refused")
            assertEquals(0, s.snapshot.data.household.products.size)

            val applied = call("suggest_products", """{"food_ids":["soy1","soy2"],"store":"kroger","prefer":{"brand":"store"},"apply":true,"fetch_image":false}""").jsonObject
            assertEquals("proposed", applied["applied"]!!.jsonObject["status"]!!.jsonPrimitive.content)
            assertEquals(1, s.store.proposals.size, "both foods in one change set")
            runBlocking { s.decide(admin, s.store.proposals.single().id, true) }
            val products = s.snapshot.data.household.products
            assertEquals(setOf("soy1", "soy2"), products.map { it.foodId }.toSet())
            assertTrue(products.all { it.storeId == "kroger" && it.sku == "2" })
        }
    }

    @Test
    fun automaticFoodChoiceIsPlanRankedLimitedAndOnePerFamily() {
        val s = runBlocking { seeded() }
        withMcp(s) { call ->
            val r = call("suggest_products", """{"store":"kroger","max_foods":2}""").jsonObject
            val foods = r["results"]!!.jsonArray.map { it.jsonObject.str("food_id") }
            assertEquals("banana", foods.first(), "planned foods first")
            assertEquals(2, foods.size)
            assertTrue(r["notes"]!!.jsonArray.any { it.jsonPrimitive.content.contains("more unmapped foods") })

            val families = call("suggest_products", """{"store":"kroger","one_per_family":true}""").jsonObject
            val ids = families["results"]!!.jsonArray.map { it.jsonObject.str("food_id") }
            assertTrue("noodle-cooked" !in ids && "noodle-dry" in ids, "$ids")
            assertTrue("kimchi-brand" !in ids)
            assertTrue(families["notes"]!!.jsonArray.any { it.jsonPrimitive.content.contains("kimchi") })
        }
    }

    @Test
    fun aStoreErrorOrRateLimitGivesClearPartialResults() {
        val limited = FakeStore("kroger", kroger.catalog + ("limited" to emptyList()))
        val s2 = runBlocking { BatchWiseService(FileStore(Files.createTempDirectory("bw-suggest2")), priceProviders = mapOf("kroger" to limited)) }
        runBlocking {
            s2.submit(admin, "seed", listOf(
                Change.UpsertFood(Food("a", "Bananas, raw", Nutrients())), Change.UpsertFood(Food("lim", "Limited", Nutrients())), Change.UpsertFood(Food("b", "Rice noodles, dry", Nutrients())),
                Change.UpsertStore(Store("kroger", "Kroger")),
            ))
        }
        withMcp(s2) { call ->
            val r = call("suggest_products", """{"food_ids":["a","lim","b"],"store":"kroger"}""").jsonObject
            assertEquals("true", r["partial"]!!.jsonPrimitive.content)
            val byFood = r["results"]!!.jsonArray.associate { it.jsonObject.str("food_id") to it.jsonObject }
            assertEquals("ok", byFood.getValue("a").str("status"))
            assertEquals("error", byFood.getValue("lim").str("status"))
            assertEquals("not_searched", byFood.getValue("b").str("status"))
            assertTrue(byFood.getValue("b").str("message").contains("rate-limited"))
            assertEquals(listOf("bananas", "limited"), limited.queries, "stopped searching after the rate limit")
        }
    }
}
