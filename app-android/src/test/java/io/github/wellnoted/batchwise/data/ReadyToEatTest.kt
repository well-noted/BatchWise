package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.ui.ServingSteps
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Things eaten straight from the pack on the phone: the assistant's tools, eating, the week's cooking grid. Recipes invented. */
class ReadyToEatTest {
    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

    /** A bought yogurt, eaten from the tub. */
    private val yogurt = Recipe(
        "yogurt-snack", "Test Greek yogurt", 1.0,
        listOf(RecipeIngredient("Greek yogurt", "usda:5", 150.0, MeasureUnit.G, role = Role.FIXED)),
        steps = listOf(Step("Spoon the yogurt from the tub")), tags = setOf("meal:snack"),
    )
    private val stew = Recipe(
        "stew", "Test chicken stew", 2.0,
        listOf(RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN)),
        steps = listOf(Step("Simmer the chicken in a pot for 30 minutes."), Step("Divide between 2 containers."), Step("When you're ready to eat, reheat for 2 minutes.")),
    )
    private val had = mapOf("0" to Quantity(150.0, MeasureUnit.G))

    private fun setUp(): Triple<Store, AppCatalog, AgentTools> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("Seed", listOf(
            Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)),
            Change.UpsertRecipe(yogurt), Change.UpsertRecipe(stew),
            Change.UpsertInventoryItem(InventoryItem("tub", "Greek yogurt", "usda:5", Quantity(500.0, MeasureUnit.G))),
        ))
        return Triple(store, catalog, AgentTools(store, catalog, Matching(store, catalog)))
    }

    @Test
    fun theAssistantSetsItAndSavingKeepsIt() {
        val (store, _, tools) = setUp()
        assertTrue(tools.specs.any { it.name == "set_recipe_prep" && "ready_to_eat" in it.description })
        val set = tools.execute("set_recipe_prep", obj("""{"recipe_id":"yogurt-snack","prep":"ready_to_eat"}"""))
        assertFalse(set.isError, set.result.toString())
        assertEquals("ready_to_eat", set.result.jsonObject["prep"]!!.jsonPrimitive.content)
        assertEquals(PrepStyle.READY_TO_EAT, store.recipe("yogurt-snack")!!.prep)
        assertEquals("unchanged", tools.execute("set_recipe_prep", obj("""{"recipe_id":"yogurt-snack","prep":"Ready to eat"}""")).result.jsonObject["status"]!!.jsonPrimitive.content)
        assertTrue(tools.execute("set_recipe_prep", obj("""{"recipe_id":"yogurt-snack","prep":"sometimes"}""")).isError)

        // Saved again without prep: it keeps what it had. With prep, it changes.
        val again = """{"id":"yogurt-snack","title":"Test Greek yogurt","servings":1,"ingredients":[{"name":"Greek yogurt","foodId":"usda:5","quantity":150,"unit":"G","role":"FIXED"}]}"""
        assertFalse(tools.execute("save_recipe", obj("""{"recipe":$again}""")).isError)
        assertEquals(PrepStyle.READY_TO_EAT, store.recipe("yogurt-snack")!!.prep)
        assertFalse(tools.execute("save_recipe", obj("""{"recipe":$again,"prep":"fresh"}""")).isError)
        assertEquals(PrepStyle.FRESH, store.recipe("yogurt-snack")!!.prep)
        val fresh = """{"id":"banana","title":"Test banana","servings":1,"ingredients":[{"name":"Banana","foodId":"usda:7","quantity":1,"unit":"ITEM","role":"FIXED"}]}"""
        assertFalse(tools.execute("save_recipe", obj("""{"recipe":$fresh,"prep":"ready_to_eat"}""")).isError)
        assertEquals(PrepStyle.READY_TO_EAT, store.recipe("banana")!!.prep)
        assertTrue("prep" in tools.specs.single { it.name == "save_recipe" }.schema.toString())
    }

    @Test
    fun tickingItEatenTakesItOutOfTheKitchen() {
        val (store, catalog, _) = setUp()
        store.commit("Ready", listOf(Change.SetRecipePrep(yogurt.id, PrepStyle.READY_TO_EAT)))
        val entry = Planning.entry("2026-10-26", "snack1", yogurt.id, listOf(Attendee("a", amounts = had)))
        Planning.saveAll(store, listOf(entry), "Snack")
        store.setEaten(entry, "a", true, catalog)
        assertEquals(350.0, store.inventory().single { it.id == "tub" }.quantity!!.amount, 0.01)
        assertEquals("2026-10-26", store.planEntry(entry.id)!!.cookedOn)
        // A bulk recipe ticked eaten without a catalog is only marked, as before.
        store.commit("Bulk", listOf(Change.SetRecipePrep(yogurt.id, PrepStyle.BULK)))
        val tomorrow = Planning.entry("2026-10-27", "snack1", yogurt.id, listOf(Attendee("a", amounts = had)))
        Planning.saveAll(store, listOf(tomorrow), "Snack")
        store.setEaten(tomorrow, "a", true, catalog)
        assertEquals(350.0, store.inventory().single { it.id == "tub" }.quantity!!.amount, 0.01)
    }

    @Test
    fun loggingItThroughTheAssistantTakesItOutToo() {
        val (store, _, tools) = setUp()
        store.commit("Ready", listOf(Change.SetRecipePrep(yogurt.id, PrepStyle.READY_TO_EAT)))
        val logged = tools.execute("set_meal", obj("""{"date":"2026-10-26","occasion":"snack1","people":["a"],"recipe_id":"yogurt-snack","eaten":true}"""))
        assertFalse(logged.isError, logged.result.toString())
        assertTrue((store.inventory().firstOrNull { it.id == "tub" }?.quantity?.amount ?: 0.0) < 500.0)
        assertTrue(store.planEntries("2026-10-26", "2026-10-26").single().cookedOn != null)
    }

    @Test
    fun theWeekLeavesItOffTheCookingGrid() {
        val (store, catalog, _) = setUp()
        store.commit("Ready", listOf(Change.SetRecipePrep(yogurt.id, PrepStyle.READY_TO_EAT)))
        Planning.saveAll(store, listOf("2026-10-19", "2026-10-20").flatMap { d ->
            listOf(Planning.entry(d, "snack1", yogurt.id, listOf(Attendee("a"))), Planning.entry(d, "dinner", stew.id, listOf(Attendee("a"))))
        }, "Week")
        val view = PlanView.build(store, catalog, "2026-10-19", "2026-10-25")
        val snacks = view.entries.filter { it.recipeId == yogurt.id }
        assertTrue(snacks.all { it.readyToEat && it.cookDay }, "never a leftover, never on the grid")
        assertTrue(view.entries.filter { it.recipeId == stew.id }.none { it.readyToEat })
    }

    @Test
    fun servingStepsBelongToTheMealOfABulkRecipe() {
        assertEquals(listOf(0, 1) to listOf(2), ServingSteps.split(stew))
        // Made fresh, it's all done at the meal anyway.
        assertEquals(listOf(0, 1, 2) to emptyList<Int>(), ServingSteps.split(stew.copy(prep = PrepStyle.FRESH)))
        assertEquals(listOf(0) to emptyList<Int>(), ServingSteps.split(yogurt.copy(prep = PrepStyle.READY_TO_EAT)))
    }
}
