package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.planning.DayTemplate
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PlanCalculatorTest {
    private val thomas = Person("thomas", "Thomas", kcalOverride = 2200.0, macroProfile = MacroProfile.HIGH_PROTEIN)
    private val ande = Person("ande", "Ande", kcalOverride = 1800.0)
    private val household = Household(
        people = listOf(thomas, ande),
        schedules = mapOf("ande" to Schedule(byDate = mapOf("2026-10-21" to DayTemplate.FAST.id))),
    )
    /** Nothing matched to a food yet, so there's no nutrition to portion by. */
    private val stew = Recipe(
        "stew", "Mystery stew", 4.0,
        listOf(RecipeIngredient("Lentils", quantity = 2.0, unit = MeasureUnit.CUP), RecipeIngredient("Salt")),
    )
    private val calc = PlanCalculator(household, { mapOf("bowl" to Fixtures.bowl, "stew" to stew)[it] }, Fixtures.catalog)

    private fun dinner(date: String, vararg who: String) =
        PlanEntry("e-$date", date, "dinner", MealSource.FromRecipe("bowl"), who.map { Attendee(it) })

    @Test
    fun portionsFollowEachPersonsTemplate() {
        val ep = calc.portions(dinner("2026-10-19", "thomas", "ande"))!!
        assertEquals(2200.0 * 0.30, ep.portions[0].solution.nutrients.kcal, 2200 * 0.30 * 0.03)
        assertEquals(1800.0 * 0.30, ep.portions[1].target.kcal, 1e-9)
    }

    @Test
    fun adHocOccasionGetsAnEvenShareAndFastDayIsZero() {
        val extra = PlanEntry("x", "2026-10-19", "second-dinner", MealSource.FromRecipe("bowl"), listOf(Attendee("thomas")))
        assertEquals(2200.0 / 5, calc.portions(extra)!!.portions.single().target.kcal, 1e-9)
        assertEquals(0.0, calc.targetFor("ande", "2026-10-21", "dinner")!!.kcal)
    }

    @Test
    fun demandsCoverPastDaysAndReportProblems() {
        val problems = mutableListOf<PlanProblem>()
        val entries = listOf(
            dinner("2026-10-12", "thomas"), // last week is fine
            dinner("2026-10-19", "thomas", "nobody"),
            PlanEntry("m", "2026-10-19", "lunch", MealSource.FromRecipe("missing"), listOf(Attendee("thomas"))),
            PlanEntry("out", "2026-10-19", "lunch", MealSource.External("Burger place"), listOf(Attendee("thomas"))),
        )
        val demands = calc.demands(entries, problems)
        assertTrue(problems.any { it is PlanProblem.MissingPerson })
        assertTrue(problems.any { it is PlanProblem.MissingRecipe })
        assertEquals(setOf("e-2026-10-12", "e-2026-10-19"), demands.mapNotNull { it.sourceRef }.toSet())

        val list = ShoppingListBuilder(Fixtures.catalog).build(demands, household.routing)
        val chicken = list.items.first { it.foodId == "chicken" }
        assertTrue(chicken.neededGrams!! > 300, "two of Thomas's high-protein dinners need a fair bit of chicken")
        assertTrue(list.items.first { it.name == "Black pepper" }.pantryCheck)
    }

    @Test
    fun recipesWithoutNutritionAreScaledByServings() {
        val problems = mutableListOf<PlanProblem>()
        val entry = PlanEntry("s", "2026-10-19", "dinner", MealSource.FromRecipe("stew"), listOf(Attendee("thomas", 2.0), Attendee("ande")))
        val ep = calc.portions(entry, problems)!!
        assertTrue(ep.portions.isEmpty())
        assertEquals(listOf("thomas", "ande"), ep.byServings.map { it.personId })
        val problem = problems.single() as PlanProblem.ScaledByServings
        assertEquals("s", problem.entryId)
        assertTrue(problem.describe().contains("Mystery stew"))

        // 3 servings of a 4-serving recipe: 3/4 of the 2 cups of lentils.
        val demands = calc.demands(listOf(entry))
        assertEquals(1.5, demands.filter { it.name == "Lentils" }.sumOf { it.quantity!!.amount }, 1e-9)
        assertTrue(demands.filter { it.name == "Salt" }.all { it.quantity == null })
    }

    @Test
    fun rejectsBadDates() {
        assertFailsWith<IllegalArgumentException> { dinner("10/19/2026", "thomas") }
    }
}
