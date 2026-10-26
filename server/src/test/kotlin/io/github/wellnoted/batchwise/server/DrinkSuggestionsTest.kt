package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Drinks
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

/** Drinks suggested once for a recipe and saved on it, with an agent that answers what it's told to. Everything is invented. */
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

    private val rum = Food("food:rum", "Dark rum", Nutrients(kcal = 231.0), traits = setOf(FoodTrait.ALCOHOL))
    private val lime = Food("food:lime", "Lime juice", Nutrients(kcal = 25.0, carbsTotalG = 8.0))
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
          {"name":"Pinot Noir","note":"Soft enough for the beef","alcoholic":false},
          {"name":"Daiquiri","alcoholic":true,"recipe_id":"daiquiri"},
          {"name":"Limeade","note":"Sharp and fresh","recipe_id":"limeade"},
          {"name":"Sparkling water","recipe_id":"made-up"}
        ]}
        ```
    """.trimIndent()

    private fun setUp(people: List<Person> = listOf(Person("thomas", "Thomas", kcalOverride = 2200.0))): Triple<BatchWiseService, FakeAgent, DrinkSuggestions> {
        val service = BatchWiseService(FileStore(Files.createTempDirectory("bw-drinks")))
        runBlocking {
            service.submit(admin, "seed", people.map { Change.UpsertPerson(it) } + listOf(
                Change.UpsertFood(rum), Change.UpsertFood(lime), Change.UpsertFood(beef),
                Change.UpsertRecipe(stew), Change.UpsertRecipe(daiquiri), Change.UpsertRecipe(limeade),
            ))
        }
        val agent = FakeAgent(answer)
        return Triple(service, agent, DrinkSuggestions(AssistantService(mapOf(agent.id to agent), "http://localhost/mcp"), service))
    }

    @Test
    fun oneAskSavesTheDrinksOnTheRecipeUntilAskedAgain() = runBlocking<Unit> {
        val (service, agent, drinks) = setUp()
        val out = drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = true))
        assertEquals("applied", out.result!!.status)
        assertEquals(
            listOf(
                DrinkPairing("Pinot Noir", "Soft enough for the beef", alcoholic = true),
                DrinkPairing("Daiquiri", alcoholic = true, recipeId = "daiquiri"),
                DrinkPairing("Limeade", "Sharp and fresh", recipeId = "limeade"),
                DrinkPairing("Sparkling water"),
            ),
            service.recipe("stew").pairings,
            "Pinot Noir counts as alcohol whatever the label says, and an unknown recipe id is dropped",
        )
        assertEquals(out.pairings, service.recipe("stew").pairings)

        // What the agent was told: the recipe, the drink recipes, and nothing about a chat.
        val asked = agent.asked.single()
        assertEquals(null, asked.sessionId)
        assertTrue("Test Beef Stew" in asked.text && "daiquiri: Test Daiquiri (has alcohol)" in asked.text && "Alcohol: allowed." in asked.text, asked.text)
        assertTrue("JSON only" in asked.systemPrompt)

        // Nothing else changes them: a later save of the recipe keeps them.
        service.saveRecipe(admin, stew.copy(title = "Test Beef Stew, slow"), null, null, null)
        assertEquals(4, service.recipe("stew").pairings.size)

        // Asking again with add keeps what's there and adds what's new.
        agent.answer = """{"pairings":[{"name":"limeade"},{"name":"Cold-brew iced tea","note":"Tannin for the beef"}]}"""
        drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = true, add = true))
        assertEquals(listOf("Pinot Noir", "Daiquiri", "Limeade", "Sparkling water", "Cold-brew iced tea"), service.recipe("stew").pairings.map { it.name })
        assertTrue("Already saved, so suggest different ones: Pinot Noir" in agent.asked.last().text)

        // And asking again without add replaces them.
        drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = true))
        assertEquals(listOf("limeade", "Cold-brew iced tea"), service.recipe("stew").pairings.map { it.name })
    }

    @Test
    fun alcoholIsLeftOutUnlessThePhoneAllowsItAndNobodyEatingAvoidsIt() = runBlocking<Unit> {
        val (service, agent, drinks) = setUp(listOf(Person("thomas", "Thomas", kcalOverride = 2200.0), Person("kid", "Kid", kcalOverride = 1400.0, child = true)))

        val off = drinks.suggest(admin, "stew", PairingSuggestRequest(people = listOf("thomas"), alcohol = false))
        assertEquals(listOf("Limeade", "Sparkling water"), off.pairings.map { it.name })
        assertEquals(2, off.withheld)
        assertTrue("Alcohol: not allowed. Suggest only" in agent.asked.last().text)
        assertFalse("daiquiri" in agent.asked.last().text, "drink recipes with alcohol aren't offered either")

        val withChild = drinks.suggest(admin, "stew", PairingSuggestRequest(people = listOf("thomas", "kid"), alcohol = true))
        assertTrue(withChild.pairings.none { it.alcoholic })
        assertTrue("someone eating avoids it" in agent.asked.last().text && "A child is eating." in agent.asked.last().text)
        // Nobody named means the whole household, child included.
        assertTrue(drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = true)).pairings.none { it.alcoholic })

        assertTrue(drinks.suggest(admin, "stew", PairingSuggestRequest(people = listOf("thomas"), alcohol = true)).pairings.any { it.alcoholic })
        assertFailsWith<IllegalArgumentException> { drinks.suggest(admin, "stew", PairingSuggestRequest(people = listOf("nobody"))) }
    }

    @Test
    fun anAnswerWithoutADrinkWithoutAlcoholOrWithoutDrinksSavesNothing() = runBlocking<Unit> {
        val (service, agent, drinks) = setUp()
        agent.answer = """{"pairings":[{"name":"Malbec"},{"name":"Old Fashioned"}]}"""
        assertFailsWith<AssistantException> { drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = true)) }
        agent.answer = "I'd go with a nice red."
        assertFailsWith<AssistantException> { drinks.suggest(admin, "stew", PairingSuggestRequest(alcohol = true)) }
        assertEquals(emptyList(), service.recipe("stew").pairings)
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
        val agent = FakeAgent("""{"pairings":[{"name":"Sparkling water","note":"Keeps it light"}]}""")
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_admin"))
        testApplication {
            application { batchWiseModule(service, config, PageFetcher(), AssistantService(mapOf(agent.id to agent), "http://localhost/mcp")) }
            val body = client.post("/api/recipes/stew/pairings/suggest") {
                bearerAuth("bw_admin"); contentType(ContentType.Application.Json); setBody("""{"alcohol":false}""")
            }.bodyAsText()
            val out = Json.parseToJsonElement(body).jsonObject
            assertEquals("Sparkling water", out["pairings"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content, body)
            val missing = client.post("/api/recipes/nope/pairings/suggest") {
                bearerAuth("bw_admin"); contentType(ContentType.Application.Json); setBody("{}")
            }
            assertEquals(404, missing.status.value)
        }
        assertEquals(listOf(DrinkPairing("Sparkling water", "Keeps it light")), service.recipe("stew").pairings)
    }
}
