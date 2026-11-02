package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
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
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the browser's Shopping screen relies on from the server. */
class WebShoppingTest {
    private val device = "bw_shop_device"

    @Test
    fun linesNameTheirFoodSoTheyCanBeRoutedAndPutAway() {
        val dir = Files.createTempDirectory("bw-web-shop")
        val store = FileStore(dir)
        val service = BatchWiseService(store)
        val today = service.today()
        runBlocking {
            service.submit(Principal.admin("setup", "setup"), "seed", listOf(
                Change.UpsertFood(Food("beans", "Black beans", Nutrients(kcal = 130.0, proteinG = 8.0, carbsTotalG = 23.0), storeSection = "Canned")),
                Change.UpsertRecipe(Recipe("chili", "Bean chili", 4.0, listOf(RecipeIngredient("Black beans", "beans", 800.0, MeasureUnit.G, role = Role.PROTEIN)))),
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertPlanEntry(PlanEntry("d1", today, "dinner", MealSource.FromRecipe("chili"), listOf(Attendee("thomas")))),
            ))
            store.updateTokens { it + TokenRecord("dev", "Laptop", Tokens.hash(device), Tokens.parseScopes(listOf("all=direct")), admin = true, createdAt = "t") }
        }
        testApplication {
            application { batchWiseModule(service, Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString())), PageFetcher()) }
            val list = Json.parseToJsonElement(client.get("/api/shopping-list?from=$today&to=$today") { bearerAuth(device) }.bodyAsText()).jsonObject
            val beans = list["stores"]!!.jsonObject.values.flatMap { it.jsonObject.values.flatMap { s -> s.jsonArray } }.map { it.jsonObject }
                .single { it["name"]!!.jsonPrimitive.content == "Black beans" }
            assertEquals("beans", beans["foodId"]!!.jsonPrimitive.content)

            // "Have at home": routed home, so it leaves the list.
            val routed = client.post("/api/tools/route_food") { bearerAuth(device); setBody("""{"food_id":"beans","store_id":"home"}""") }
            assertEquals(HttpStatusCode.OK, routed.status, routed.bodyAsText())
            val after = client.get("/api/shopping-list?from=$today&to=$today") { bearerAuth(device) }.bodyAsText()
            assertTrue("Black beans" !in after.substringBefore("onHand"), after)

            // Checked lines are put away by name and food, without a count.
            val putAway = client.post("/api/inventory/purchases") { bearerAuth(device); setBody("""{"items":[{"name":"Black beans","foodId":"beans"}]}""") }
            assertEquals(HttpStatusCode.OK, putAway.status, putAway.bodyAsText())
            assertTrue(store.snapshot.data.inventory.any { it.foodId == "beans" })
        }
    }
}
