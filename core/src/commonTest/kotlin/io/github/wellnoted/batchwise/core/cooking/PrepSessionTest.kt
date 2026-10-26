package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Recipes and foods invented for the test. */
class PrepSessionTest {
    private val chicken = Food("t:chicken", "Chicken breast", Nutrients(kcal = 120.0, proteinG = 22.5, fatG = 2.6), defaultRole = Role.PROTEIN, storeSection = "Meat")
    private val rice = Food("t:rice", "White rice, cooked", Nutrients(kcal = 130.0, proteinG = 2.7, fatG = 0.3, carbsTotalG = 28.2), defaultRole = Role.CARB, storeSection = "Grains")
    private val catalog = MapFoodCatalog(listOf(chicken, rice))
    private val household = Household(people = listOf(Person("a", "A", kcalOverride = 2200.0), Person("b", "B", kcalOverride = 1200.0)))

    private val bake = Recipe(
        "bake", "Chicken traybake", 2.0,
        listOf(
            RecipeIngredient("Chicken breast", chicken.id, 400.0, MeasureUnit.G, prep = "cubed", role = Role.PROTEIN),
            RecipeIngredient("Onion", null, 1.0, MeasureUnit.ITEM, prep = "sliced"),
        ),
        steps = listOf(Step("Slice the onion and cube the chicken."), Step("Bake at 400°F for 40 minutes.")),
    )
    private val pilaf = Recipe(
        "rice", "Rice pilaf", 2.0,
        listOf(
            RecipeIngredient("White rice, cooked", rice.id, 400.0, MeasureUnit.G, role = Role.CARB),
            RecipeIngredient("Onion", null, 1.0, MeasureUnit.ITEM, prep = "diced"),
        ),
        steps = listOf(Step("Dice the onion."), Step("Fry the onion in a pan for 5 minutes, then stir in the rice.")),
    )
    private val byId = listOf(bake, pilaf).associateBy { it.id }

    private val plan = listOf("2026-10-26", "2026-10-27").map { PlanEntry.ofRecipe(it, "dinner", "bake", listOf(Attendee("a"), Attendee("b"))) } +
        PlanEntry.ofRecipe("2026-10-26", "lunch", "rice", listOf(Attendee("a"))) +
        PlanEntry.ofRecipe("2026-11-05", "lunch", "rice", listOf(Attendee("b")))

    private fun build(ids: List<String>, from: String = "2026-10-26", to: String = "2026-11-01") =
        PrepSession.build(ids, from, to, plan, byId::get, household, catalog)

    @Test
    fun aSessionMergesPrepAndStartsTheOvenFirst() {
        val s = build(listOf("bake", "rice"))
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
        assertTrue(!s.recipes.first().sharesByTarget)
        assertTrue(s.gather.any { it.foodId == chicken.id })
    }

    @Test
    fun onlyEntriesInTheRangeCountAndUnplannedRecipesAreLeftOut() {
        val s = build(listOf("rice", "bake", "nope"), to = "2026-10-26")
        assertEquals(listOf("rice", "bake"), s.recipes.map { it.recipe.id })
        assertEquals(1, s.recipes.first { it.recipe.id == "bake" }.entries.size)
        // The pilaf's later lunch for B is outside the range.
        assertEquals(listOf("a"), s.recipes.first { it.recipe.id == "rice" }.shares.map { it.personId })

        // Scaled lines add up both eaters' portions; the unlinked onion stays a count.
        val onion = s.recipes.first { it.recipe.id == "bake" }.lines.first { it.name == "Onion" }
        assertEquals(MeasureUnit.ITEM, onion.quantity!!.unit)
        assertEquals("sliced", onion.prep)

        assertTrue(build(listOf("bake"), from = "2026-12-01", to = "2026-12-07").recipes.isEmpty())
    }

    @Test
    fun cookedSplitSharesABatchByWeight() {
        val portions = CookedSplit.split(1800.0, listOf(CookedSplit.Share("a", 2, 600.0), CookedSplit.Share("b", 2, 300.0)))
        assertEquals(listOf(1200.0, 600.0), portions.map { it.totalGrams })
        assertEquals(600.0, portions.first().perPortionGrams)
        assertTrue(CookedSplit.split(0.0, listOf(CookedSplit.Share("a", 1, 1.0))).isEmpty())
    }
}
