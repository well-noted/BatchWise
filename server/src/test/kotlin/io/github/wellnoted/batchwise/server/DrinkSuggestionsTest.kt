package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Drinks
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.assistant.AssistantAgent
import io.github.wellnoted.batchwise.server.assistant.AssistantException
import io.github.wellnoted.batchwise.server.assistant.AssistantService
import io.github.wellnoted.batchwise.server.assistant.DrinkSuggestions
import io.github.wellnoted.batchwise.server.assistant.PairingSuggestRequest
import io.github.wellnoted.batchwise.server.assistant.TurnInput
import io.github.wellnoted.batchwise.server.assistant.TurnOutput
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Drinks with alcohol suggested once for a recipe and saved on it, with an agent that answers what it's told to. Everything is invented. */
class DrinkSuggestionsTest {
    private val admin = Principal.admin("phone", "Phone")

    /** Answers every question with [answer], and remembers what it was asked. */
    private class FakeAgent(var answer: String) : AssistantAgent {
        override val id = "claude-code"
        override val displayName = "Fake"
        val asked = mutableListOf<TurnInput>()
        override suspend fun turn(input: TurnInput): TurnOutput {
            asked += input
            return TurnOutput("s-${asked.size}", answer, emptyList())
        }
    }

    private val rum = Food("food:rum", "Dark rum", Nutrients(kcal = 231.0), densityGPerMl = 0.95, traits = setOf(FoodTrait.ALCOHOL))
    private val vodka = Food("food:vodka", "Vodka", Nutrients(kcal = 231.0), densityGPerMl = 0.95, traits = setOf(FoodTrait.ALCOHOL))
    private val tomato = Food("food:tomato-juice", "Tomato juice", Nutrients(kcal = 17.0, carbsTotalG = 4.0), densityGPerMl = 1.0)
    private val bacon = Food("food:bacon", "Bacon", Nutrients(kcal = 540.0, proteinG = 37.0, fatG = 42.0), traits = setOf(FoodTrait.PORK), defaultRole = Role.PROTEIN)
    private val lime = Food("food:lime", "Lime juice", Nutrients(kcal = 25.0, carbsTotalG = 8.0), densityGPerMl = 1.0)
    private val beef = Food("food:beef", "Beef chuck", Nutrients(kcal = 250.0, proteinG = 26.0, fatG = 15.0), traits = setOf(FoodTrait.RED_MEAT), defaultRole = Role.PROTEIN)
    private val stew = Recipe("stew", "Test Beef Stew", 4.0, listOf(RecipeIngredient("Beef chuck", beef.id, 800.0, MeasureUnit.G, role = Role.PROTEIN)), tags = setOf("meal:main"))
    private val daiquiri = Recipe(
        "daiquiri", "Test Daiquiri", 1.0,
        listOf(RecipeIngredient("Rum", rum.id, 50.0, MeasureUnit.ML), RecipeIngredient("Lime", lime.id, 25.0, MeasureUnit.ML)), tags = setOf("meal:drink"),
    )
    private val limeade = Recipe("limeade", "Test Limeade", 1.0, listOf(RecipeIngredient("Lime", lime.id, 50.0, MeasureUnit.ML)), tags = setOf("meal:drink"))

    private val answer = """
        Here you go:
        ```json
        {"pairings":[
          {"name":"Pinot Noir","note":"Soft enough for the beef","serving_ml":150,"abv":13,"kcal":125},
          {"name":"Daiquiri","recipe_id":"daiquiri","serving_ml":120,"abv":15,"kcal":180},
          {"name":"Bloody Mary with bacon","serving_ml":250,"abv":8,"kcal":200,"recipe":{
            "title":"Bloody Mary with bacon","servings":1,
            "ingredients":[{"name":"vodka","quantity":45,"unit":"ML"},{"name":"tomato juice","quantity":150,"unit":"ml"},{"name":"bacon","quantity":15,"unit":"G"},{"name":"celery salt"}],
            "steps":["Stir with ice","Strain into a glass","Add the bacon"]}},
          {"name":"Limeade","recipe_id":"limeade"},
          {"name":"Iced tea","kcal":5}
        ]}
        ```
    """.trimIndent()

    private fun setUp(people: List<Person> = listOf(Person("thomas", "Thomas", kcalOverride = 2200.0))): Triple<BatchWiseService, FakeAgent, DrinkSuggestions> {
        val service = BatchWiseService(FileStore(Files.createTempDirectory("bw-drinks")))
        runBlocking {
            service.submit(admin, "seed", people.map { Change.UpsertPerson(it) } + listOf(
                Change.UpsertFood(rum), Change.UpsertFood(vodka), Change.UpsertFood(tomato), Change.UpsertFood(bacon), Change.UpsertFood(lime), Change.UpsertFood(beef),
                Change.UpsertRecipe(stew), Change.UpsertRecipe(daiquiri), Change.UpsertRecipe(limeade),
            ))
        }
        val agent = FakeAgent(answer)
        return Triple(service, agent, DrinkSuggestions(AssistantService(mapOf(agent.id to agent), "http://localhost/mcp"), service))
    }

    @Test
    fun oneAskSavesDrinksWithAlcoholWithTheirCaloriesAndAlcohol() = runBlocking<Unit> {
        val (service, agent, drinks) = setUp()
        val out = drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = true))
        assertEquals("applied", out.result!!.status)
        val saved = service.recipe("stew").pairings
        assertEquals(listOf("Pinot Noir", "Daiquiri", "Bloody Mary with bacon"), saved.map { it.name }, "limeade and iced tea aren't pairings")
        assertEquals(2, out.withheld)
        assertTrue(saved.all { it.alcoholic })
        assertEquals(DrinkPairing("Pinot Noir", "Soft enough for the beef", alcoholic = true, servingMl = 150.0, abv = 13.0, kcal = 125.0), saved[0])
        assertEquals("daiquiri", saved[1].recipeId, "a drink recipe the household has is used")

        // A mixed drink the household didn't have gets a drink recipe, made fresh, with its foods linked.
        val mary = service.recipe(saved[2].recipeId!!)
        assertEquals(listOf(mary.id), out.newRecipes)
        assertEquals(MealCategory.DRINK, MealCategory.tagged(mary.tags))
        assertEquals(PrepStyle.FRESH, mary.prep)
        assertEquals(listOf(vodka.id, tomato.id, bacon.id), mary.ingredients.take(3).map { it.foodId })
        assertEquals(null, mary.ingredients[3].quantity, "an ingredient without an amount stays unmeasured")
        val per = Drinks.perDrink(saved[2], mary, service.catalog())
        assertTrue(per.proteinG > 4, "the bacon's protein counts: $per")

        // What the agent was told: the recipe and the drink recipes with alcohol, with no chat around it.
        val asked = agent.asked.single()
        assertEquals(null, asked.sessionId)
        assertTrue("Test Beef Stew" in asked.text && "daiquiri: Test Daiquiri" in asked.text, asked.text)
        assertFalse("limeade" in asked.text, "a drink recipe without alcohol isn't offered")
        assertTrue("JSON only" in asked.systemPrompt && "Never tea, coffee" in asked.systemPrompt)

        // Asked again with add, new ones join; the bloody mary isn't written a second time.
        agent.answer = """{"pairings":[{"name":"Malbec","abv":14},{"name":"Bloody Mary with bacon","recipe":{"title":"Bloody Mary with bacon","ingredients":[{"name":"vodka"}]}}]}"""
        val again = drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = true, add = true))
        assertEquals(emptyList(), again.newRecipes)
        assertEquals(listOf("Pinot Noir", "Daiquiri", "Bloody Mary with bacon", "Malbec"), service.recipe("stew").pairings.map { it.name })
        assertTrue("Already saved, so suggest different ones: Pinot Noir" in agent.asked.last().text)
        assertTrue("- ${mary.id}: Bloody Mary with bacon" in agent.asked.last().text)
    }

    @Test
    fun nothingIsSuggestedWithoutAlcoholOrWithoutSomeoneWhoHasIt() = runBlocking<Unit> {
        val (service, agent, drinks) = setUp(listOf(Person("thomas", "Thomas", kcalOverride = 2200.0), Person("kid", "Kid", kcalOverride = 1400.0, child = true)))
        val off = assertFailsWith<IllegalArgumentException> { drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = false)) }
        assertTrue("switched off" in off.message!!)
        val child = assertFailsWith<IllegalArgumentException> { drinks.suggest(admin, "stew", PairingSuggestRequest(people = listOf("kid"), alcohol = true)) }
        assertTrue("nobody eating" in child.message!!)
        assertEquals(0, agent.asked.size, "the agent isn't even asked")

        // With an adult at the table there are drinks for the adult; the child is never counted for one (see PlannedDrinkToolsTest).
        assertEquals(3, drinks.suggest(admin, "stew", PairingSuggestRequest(people = listOf("thomas", "kid"), alcohol = true)).pairings.size)
        assertTrue("Drinks for 1 adult." in agent.asked.last().text)
        assertFailsWith<IllegalArgumentException> { drinks.suggest(admin, "stew", PairingSuggestRequest(people = listOf("nobody"), alcohol = true)) }
        assertEquals(3, service.recipe("stew").pairings.size)
    }

    @Test
    fun anAnswerWithoutDrinksWithAlcoholSavesNothing() = runBlocking<Unit> {
        val (service, agent, drinks) = setUp()
        agent.answer = """{"pairings":[{"name":"Iced tea"},{"name":"Sparkling water","abv":0}]}"""
        assertFailsWith<AssistantException> { drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = true)) }
        agent.answer = "I'd go with a nice red."
        assertFailsWith<AssistantException> { drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = true)) }
        // Estimates out of range are dropped, not trusted.
        agent.answer = """{"pairings":[{"name":"Barolo","serving_ml":-5,"abv":250,"kcal":130}]}"""
        drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = true))
        assertEquals(listOf(DrinkPairing("Barolo", alcoholic = true, kcal = 130.0)), service.recipe("stew").pairings)
    }

    @Test
    fun namesWithAlcoholAreCaught() {
        for (n in listOf("Pinot Noir", "Côtes du Rhône rosé", "Crémant de Loire", "Dry riesling", "Pale ale", "Gin and tonic", "Espresso martini", "Margarita")) {
            assertTrue(Drinks.looksAlcoholic(n), n)
        }
        for (n in listOf("Virgin mojito", "Non-alcoholic IPA", "Ginger beer", "Sparkling water", "Rose lemonade", "Iced green tea", "Ginger lime soda", "0% lager")) {
            assertFalse(Drinks.looksAlcoholic(n), n)
        }
    }

    @Test
    fun thePhoneAsksOverHttp() {
        val dir = Files.createTempDirectory("bw-drinks-http")
        val service = BatchWiseService(FileStore(dir))
        runBlocking {
            service.submit(admin, "seed", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertRecipe(stew)))
        }
        val agent = FakeAgent("""{"pairings":[{"name":"Côtes du Rhône","note":"Peppery, like the stew","serving_ml":150,"abv":14,"kcal":125}]}""")
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_admin"))
        testApplication {
            application { batchWiseModule(service, config, PageFetcher(), AssistantService(mapOf(agent.id to agent), "http://localhost/mcp")) }
            val body = client.post("/api/recipes/stew/pairings/suggest") {
                bearerAuth("bw_admin"); contentType(ContentType.Application.Json); setBody("""{"alcohol":true}""")
            }.bodyAsText()
            val out = Json.parseToJsonElement(body).jsonObject
            assertEquals("Côtes du Rhône", out["pairings"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content, body)
            val off = client.post("/api/recipes/stew/pairings/suggest") {
                bearerAuth("bw_admin"); contentType(ContentType.Application.Json); setBody("{}")
            }
            assertEquals(400, off.status.value, "alcohol is off unless the phone says so")
            val missing = client.post("/api/recipes/nope/pairings/suggest") {
                bearerAuth("bw_admin"); contentType(ContentType.Application.Json); setBody("""{"alcohol":true}""")
            }
            assertEquals(404, missing.status.value)
        }
        assertEquals(listOf(DrinkPairing("Côtes du Rhône", "Peppery, like the stew", true, null, 150.0, 14.0, 125.0)), service.recipe("stew").pairings)
    }
}
