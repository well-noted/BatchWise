package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.cooking.PrepSession
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The phone builds a session from its own store with core's builder. Recipes invented for the test. */
class PrepSessionTest {
    @Test
    fun aSessionMergesPrepAndStartsTheOvenFirst() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 1200.0))))
        val bake = Recipe(
            "bake", "Chicken traybake", 2.0,
            listOf(
                RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, prep = "cubed", role = Role.PROTEIN),
                RecipeIngredient("Onion", null, 1.0, MeasureUnit.ITEM, prep = "sliced"),
            ),
            steps = listOf(Step("Slice the onion and cube the chicken."), Step("Bake at 400°F for 40 minutes.")),
        )
        val rice = Recipe(
            "rice", "Rice pilaf", 2.0,
            listOf(
                RecipeIngredient("White rice, cooked", "usda:2", 400.0, MeasureUnit.G, role = Role.CARB),
                RecipeIngredient("Onion", null, 1.0, MeasureUnit.ITEM, prep = "diced"),
            ),
            steps = listOf(Step("Dice the onion."), Step("Fry the onion in a pan for 5 minutes, then stir in the rice.")),
        )
        store.commit("Recipes", listOf(Change.UpsertRecipe(bake), Change.UpsertRecipe(rice)))
        Planning.saveAll(store, listOf("2026-10-26", "2026-10-27").map { Planning.entry(it, "dinner", "bake", listOf(Attendee("a"), Attendee("b"))) }, "Traybake")
        Planning.saveAll(store, listOf(Planning.entry("2026-10-26", "lunch", "rice", listOf(Attendee("a")))), "Pilaf")

        val s = PrepSession.build(listOf("bake", "rice"), "2026-10-26", "2026-11-01", store.planEntries("2026-10-26", "2026-11-01"), store::recipe, store.household() ?: Household(), catalog)
        assertEquals(listOf("bake", "rice"), s.recipes.map { it.recipe.id })

        // The onion is prepped once, for both recipes.
        val onion = s.prep.first()
        assertEquals("Onion", onion.name)
        assertEquals(setOf("sliced", "diced"), onion.uses.map { it.prep }.toSet())

        // One timeline; the long oven step starts before the pilaf's frying.
        val bakeStart = s.schedule.tasks.first { it.task.text.startsWith("Bake") }.start
        val fryStart = s.schedule.tasks.first { it.task.text.startsWith("Fry") }.start
        assertTrue(bakeStart <= fryStart, s.schedule.tasks.joinToString { "${it.start} ${it.task.text}" })
        assertTrue(s.schedule.totalMinutes < s.schedule.sequentialMinutes, "interleaving saves time")

        // Portions: A eats the traybake twice, B twice; shares weigh by calories.
        val shares = s.recipes.first().shares.associateBy { it.personId }
        assertEquals(2, shares.getValue("a").containers)
        assertTrue(shares.getValue("a").weight > shares.getValue("b").weight)
        assertTrue(s.gather.any { it.foodId == "usda:1" })
    }
}
