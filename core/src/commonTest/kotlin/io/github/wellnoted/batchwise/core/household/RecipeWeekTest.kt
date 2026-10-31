package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.planning.BalanceDay
import io.github.wellnoted.batchwise.core.planning.BalanceSettings
import io.github.wellnoted.batchwise.core.planning.Balancing
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The calories at the top of a recipe, the "eats N cal" line and the ingredient list all come from the same portion. */
class RecipeWeekTest {
    private val toast = Food(
        "toast", "Toast", Nutrients(kcal = 265.0, proteinG = 9.0, fatG = 3.2, carbsTotalG = 49.0),
        unitWeightsG = mapOf("slice" to 30.0), defaultRole = Role.CARB,
    )
    private val catalog = MapFoodCatalog(listOf(Fixtures.egg, toast))
    private val breakfast = Recipe(
        "eggs-toast", "Test Eggs on Toast", 2.0,
        listOf(
            RecipeIngredient("Eggs", "egg", 6.0, MeasureUnit.ITEM, role = Role.PROTEIN),
            RecipeIngredient("Toast", "toast", 4.0, MeasureUnit.SLICE, role = Role.CARB),
        ),
    )
    private val household = Household(people = listOf(Person("thomas", "Thomas", kcalOverride = 2200.0)))
    private val recipes = { id: String -> breakfast.takeIf { it.id == id } }
    private val plain = PlanCalculator(household, recipes, catalog)

    private fun day(i: Int, a: Attendee = Attendee("thomas"), id: String = "b$i") =
        PlanEntry(id, IsoDates.plusDays("2026-10-26", i), "breakfast", MealSource.FromRecipe(breakfast.id), listOf(a))

    private fun week(planned: List<PlanEntry>, viewed: PlanEntry?, fresh: Boolean = true, plate: PlanCalculator = plain) =
        RecipeWeek.of(planned, listOf("thomas"), viewed, fresh, plate, plain).single()

    private fun kcal(p: AttendeePortion) = p.rounded().nutrients.kcal
    private fun eggs(p: AttendeePortion) = p.quantities()[0]!!.amount

    @Test
    fun aPlainPortionIsTheSameEverywhere() {
        val planned = listOf(day(0), day(1))
        val w = week(planned, planned[1])
        val direct = plain.portions(planned[1])!!.portions.single()
        assertEquals(kcal(direct), kcal(w.shown!!), 1e-9)
        assertEquals(eggs(direct), eggs(w.shown!!), 1e-9)
        assertEquals(planned.map { it.date }, w.days)
    }

    @Test
    fun aSetAmountOnTheViewedDayShowsInEveryNumberEvenWhenAnEarlierDayIsPlain() {
        val three = Quantity(3.0, MeasureUnit.ITEM)
        val planned = listOf(day(0), day(1, Attendee("thomas", amounts = mapOf("0" to three))))
        val w = week(planned, planned[1])
        assertEquals(3.0, eggs(w.shown!!), 1e-9, "the ingredient list says the 3 eggs they set")
        val solved = plain.portions(planned[0])!!.portions.single()
        assertTrue(kcal(w.shown!!) < kcal(solved), "and the calories drop with them")
        // The earlier plain day still reads as itself.
        assertEquals(eggs(solved), eggs(week(planned, planned[0]).shown!!), 1e-9)
    }

    @Test
    fun aScaleOnTheViewedDayShowsInEveryNumber() {
        val planned = listOf(day(0), day(1, Attendee("thomas", servings = 0.5)))
        val w = week(planned, planned[1])
        val solved = plain.portions(planned[0])!!.portions.single()
        assertEquals(eggs(solved) / 2, eggs(w.shown!!), 1e-9)
        assertEquals(kcal(solved) / 2, kcal(w.shown!!), 1.0)
    }

    @Test
    fun aBalancedPortionIsWhatTheDayAndTheListShow() {
        // Thomas ate 700 over on the 25th, so the days after are lowered.
        val days = (0 until 14).map { BalanceDay(IsoDates.plusDays("2026-10-25", it), 2200.0) }
        val result = Balancing.run(days, "2026-10-26", BalanceSettings(enabled = true)) { d, t -> if (d == "2026-10-25") 700.0 else null }
        val balanced = Balancing.calculator(household, recipes, catalog, mapOf("thomas" to result))
        val planned = listOf(day(0), day(1))
        val w = week(planned, planned[1], plate = balanced)
        val onPlate = balanced.portions(planned[1])!!.portions.single()
        assertEquals(kcal(onPlate), kcal(w.shown!!), 1e-9)
        assertEquals(eggs(onPlate), eggs(w.shown!!), 1e-9)
        assertTrue(kcal(w.shown!!) < kcal(plain.portions(planned[1])!!.portions.single()), "lowered by the balancing")
    }

    @Test
    fun aBatchCountsEveryMealAtTheNormalTarget() {
        val planned = listOf(day(0), day(1, Attendee("thomas", servings = 0.5)))
        val w = week(planned, planned[1], fresh = false)
        assertEquals(2, w.portions.size)
        assertEquals(planned.map { it.id }, w.entries.map { it.id })
    }

    @Test
    fun aFixedShareTakesNothingFromTheOtherMealAtItsOccasion() {
        val fixed = day(0, Attendee("thomas", share = 0.25), id = "fixed")
        val other = day(0, id = "other")
        val withPlan = PlanCalculator(household, recipes, catalog, plan = listOf(fixed, other))
        val w = RecipeWeek.of(listOf(other), listOf("thomas"), other, true, withPlan, withPlan).single()
        assertEquals(kcal(plain.portions(other)!!.portions.single()), kcal(w.shown!!), 1e-9)
    }
}

/** A quarter-recipe snack for two household people and two guests: the recipe screen counts all four. */
class RecipeWeekGuestsTest {
    private val household = Household(people = listOf(
        Person("thomas", "Thomas", kcalOverride = 2200.0),
        Person("ande", "Ande", kcalOverride = 2200.0),
        Person.quickGuest("fox", "Fox", io.github.wellnoted.batchwise.core.people.Sex.FEMALE, 165.0, 60.0),
        Person.quickGuest("panda", "Panda", io.github.wellnoted.batchwise.core.people.Sex.MALE, 178.0, 75.0),
    ))
    private val calc = PlanCalculator(household, { Fixtures.bowl.takeIf { r -> r.id == it } }, Fixtures.catalog)
    private val entry = PlanEntry(
        "e1", "2026-10-31", "snack2", MealSource.FromRecipe(Fixtures.bowl.id),
        listOf("thomas", "ande", "fox", "panda").map { Attendee(it, share = 0.25) },
    )
    private val members = listOf("thomas", "ande")

    @Test
    fun everyoneEatingIsAllMembersThenGuestsInPlanOrder() {
        assertEquals(listOf("thomas", "ande", "fox", "panda"), RecipeWeek.eating(members, listOf(entry)))
        assertEquals(members, RecipeWeek.eating(members, emptyList()))
    }

    @Test
    fun theHeadcountSaysHowManyAreGuests() {
        assertEquals("1 person", RecipeWeek.headcount(1, 0))
        assertEquals("4 people (2 guests)", RecipeWeek.headcount(4, 2))
        assertEquals("3 people (1 guest)", RecipeWeek.headcount(3, 1))
    }

    @Test
    fun guestsGetARowAndTheirPortionsAreInTheBatchPlan() {
        val rows = RecipeWeek.of(listOf(entry), RecipeWeek.eating(members, listOf(entry)), entry, true, calc, calc)
        assertEquals(listOf("thomas", "ande", "fox", "panda"), rows.map { it.personId })
        assertTrue(rows.all { it.shown != null && it.parts.isNotEmpty() })
        val four = io.github.wellnoted.batchwise.core.scaling.BatchPlan.of(rows.flatMap { it.parts })
        val two = io.github.wellnoted.batchwise.core.scaling.BatchPlan.of(rows.take(2).flatMap { it.parts })
        assertEquals(four.lines.size, two.lines.size)
        val amount = four.lines.first { it.total != null }
        assertTrue(amount.total!!.amount > two.lines.first { it.name == amount.name }.total!!.amount * 1.5, "the guests' share is bought and cooked too")
    }
}

/** A recipe not planned this week still has a portion per person, and every such row can be made into a batch plan. */
class RecipeWeekUnplannedTest {
    @Test
    fun everyRowWithAPortionHasPartsToPlan() {
        val egg = Fixtures.bowl
        val household = Household(people = listOf(Person("thomas", "Thomas", kcalOverride = 2200.0)))
        val calc = PlanCalculator(household, { egg.takeIf { r -> r.id == it } }, Fixtures.catalog)
        val preview = calc.portions(PlanEntry("preview", "2026-10-26", "dinner", MealSource.FromRecipe(egg.id), listOf(Attendee("thomas"))))!!
        val rows = RecipeWeek.unplanned(preview.portions)
        assertTrue(rows.all { it.shown != null && it.parts.isNotEmpty() })
        val plan = io.github.wellnoted.batchwise.core.scaling.BatchPlan.of(rows.flatMap { it.parts })
        assertEquals(1, plan.containerCount)
    }
}

/** The plan changing under an open recipe screen: every state it passes through can be made into a batch plan, or has nothing to plan. */
class RecipeWeekTransitionTest {
    private val household = Household(people = listOf(Person("thomas", "Thomas", kcalOverride = 2200.0)))
    private val other = Fixtures.bowl.copy(id = "other", title = "Other bowl")
    private val calc = PlanCalculator(household, { id -> listOf(Fixtures.bowl, other).firstOrNull { it.id == id } }, Fixtures.catalog)

    private fun entry(id: String, recipe: String) =
        PlanEntry(id, "2026-10-26", "dinner", MealSource.FromRecipe(recipe), listOf(Attendee("thomas")))

    /** What the screen does for [recipe]: this week's entries of it, else the unplanned preview. */
    private fun screen(recipe: String, plan: List<PlanEntry>): List<WeekPortions> {
        val planned = plan.filter { (it.source as MealSource.FromRecipe).recipeId == recipe }
        val rows = if (planned.isNotEmpty()) RecipeWeek.of(planned, listOf("thomas"), planned.first(), true, calc, calc)
        else RecipeWeek.unplanned(calc.portions(entry("preview", recipe))!!.portions)
        rows.filter { it.shown != null }.also { with ->
            if (with.isNotEmpty()) assertTrue(io.github.wellnoted.batchwise.core.scaling.BatchPlan.of(with.flatMap { it.parts }).containerCount > 0)
        }
        assertTrue(rows.all { it.shown == null || it.parts.isNotEmpty() })
        return rows
    }

    @Test
    fun addingAnEntryAndSwappingItNeverLeavesARowWithoutParts() {
        assertEquals(1, screen("bowl", emptyList()).size, "before: not planned")
        val added = listOf(entry("e1", "bowl"))
        assertEquals(1, screen("bowl", added).size, "after the entry is added")
        val swapped = listOf(entry("e1", "other"))
        assertEquals(1, screen("bowl", swapped).size, "the old recipe's screen after the swap is unplanned again")
        assertEquals(1, screen("other", swapped).size, "the new recipe's screen")
    }
}
