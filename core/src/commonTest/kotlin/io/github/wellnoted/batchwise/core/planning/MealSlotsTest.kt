package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.EatenMark
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Several meals at one occasion, meals at fixed shares of a recipe, and moving a meal to another occasion. */
class MealSlotsTest {
    private val day = "2026-10-26"
    private val thomas = Person("thomas", "Thomas", kcalOverride = 2000.0)
    private val ande = Person("ande", "Ande", kcalOverride = 2000.0)
    private val household = Household(people = listOf(thomas, ande))
    private val perBowl = ResolvedRecipe.resolve(Fixtures.bowl, Fixtures.catalog).perServing.kcal
    private val dinnerKcal = 2000.0 * 0.30

    private fun meal(id: String, vararg who: Attendee, occasion: String = "dinner", weight: Double = 1.0, source: MealSource = MealSource.FromRecipe("bowl")) =
        PlanEntry(id, day, occasion, source, who.toList(), weight = weight)

    private fun calc(plan: List<PlanEntry>) = PlanCalculator(household, { if (it == "bowl") Fixtures.bowl else null }, Fixtures.catalog, plan = plan)

    private fun snapshot(plan: List<PlanEntry>, eaten: List<EatenMark> = emptyList(), drinks: List<PlannedDrink> = emptyList()) =
        Snapshot(BatchWiseDocument(recipes = listOf(Fixtures.bowl)), HouseholdData(household = household, plan = plan, eaten = eaten, drinks = drinks))

    private fun Snapshot.run(changes: List<Change>) = changes.fold(this) { s, c -> c.apply(s) }

    // ---- ids

    @Test
    fun theFirstMealKeepsItsOldIdAndLaterOnesGetASuffixOnlyWhenNeeded() {
        val base = PlanEntry.idFor(day, "dinner", listOf("thomas", "ande"))
        assertEquals("$day:dinner:ande+thomas", base)
        assertEquals(base, PlanEntry.freeId(base, emptyList()))
        assertEquals("$base~2", PlanEntry.freeId(base, listOf(base)))
        assertEquals("$base~3", PlanEntry.freeId(base, listOf(base, "$base~2")))
        // A gap left by a removed meal is reused.
        assertEquals(base, PlanEntry.freeId(base, listOf("$base~2")))
    }

    @Test
    fun weightAndShareAreLeftOutOfTheJsonUntilUsed() {
        val json = Json { encodeDefaults = true }
        val plain = json.encodeToString(PlanEntry.serializer(), meal("a", Attendee("thomas")))
        assertFalse("weight" in plain || "share" in plain, plain)
        val used = meal("b", Attendee("thomas", share = 0.5), weight = 3.0)
        val back = json.decodeFromString(PlanEntry.serializer(), json.encodeToString(PlanEntry.serializer(), used))
        assertEquals(used, back)
        assertEquals(0.5, back.attendees.single().share)
        assertEquals(3.0, back.weight)
    }

    // ---- sharing an occasion's target

    @Test
    fun twoMealsAtAnOccasionShareItsTargetByWeightAndEvenlyByDefault() {
        val a = meal("a", Attendee("thomas"))
        val b = meal("b", Attendee("thomas"))
        val even = calc(listOf(a, b))
        assertEquals(dinnerKcal / 2, even.portions(a)!!.portions.single().target.kcal, 1e-9)
        assertEquals(dinnerKcal / 2, even.portions(b)!!.portions.single().target.kcal, 1e-9)

        val heavy = b.copy(weight = 3.0)
        val weighted = calc(listOf(a, heavy))
        assertEquals(dinnerKcal * 0.25, weighted.portions(a)!!.portions.single().target.kcal, 1e-9)
        assertEquals(dinnerKcal * 0.75, weighted.portions(heavy)!!.portions.single().target.kcal, 1e-9)
        // The portions really are that size, so the occasion still adds up to its target.
        val total = listOf(a, heavy).sumOf { weighted.portions(it)!!.portions.single().rounded().nutrients.kcal }
        assertEquals(dinnerKcal, total, dinnerKcal * 0.05)
    }

    @Test
    fun aMealOnlyShareItsTargetWithMealsOfTheSamePerson() {
        val a = meal("a", Attendee("thomas"))
        val b = meal("b", Attendee("ande"))
        assertEquals(dinnerKcal, calc(listOf(a, b)).portions(a)!!.portions.single().target.kcal, 1e-9)
        val other = meal("c", Attendee("thomas"), occasion = "lunch")
        assertEquals(dinnerKcal, calc(listOf(a, other)).portions(a)!!.portions.single().target.kcal, 1e-9)
    }

    // ---- fixed shares

    @Test
    fun aFixedShareIsThatMuchOfTheRecipeWhateverTheTarget() {
        val half = meal("pizza", Attendee("thomas", share = 0.5), Attendee("ande", share = 0.5))
        val p = calc(listOf(half)).portions(half)!!
        assertTrue(p.byServings.isEmpty())
        // The recipe has 4 servings, so half is two servings' worth, far more than a dinner.
        p.portions.forEach { assertEquals(perBowl * 2, it.rounded(precise = true).nutrients.kcal, perBowl * 0.01) }
        // servings still multiply it.
        val double = meal("pizza", Attendee("thomas", servings = 2.0, share = 0.25))
        assertEquals(perBowl * 2, calc(listOf(double)).portions(double)!!.portions.single().rounded(precise = true).nutrients.kcal, perBowl * 0.01)
        // Its lines are that share of the recipe as written: 600 g chicken x 0.5.
        val chicken = p.portions.first().quantities()[0]!!
        assertEquals(300.0, chicken.amount, 1e-6)
    }

    @Test
    fun aFixedShareTakesNothingFromTheOtherMealsAtTheOccasion() {
        val sized = meal("a", Attendee("thomas"))
        val share = meal("b", Attendee("thomas", share = 0.5))
        val c = calc(listOf(sized, share))
        assertEquals(dinnerKcal, c.portions(sized)!!.portions.single().target.kcal, 1e-9)
        assertEquals(1.0, c.mealFraction(sized, "thomas"))
    }

    @Test
    fun aShareOfARecipeWithoutNutritionIsStillThatMuchOfItsAmounts() {
        val stew = io.github.wellnoted.batchwise.core.recipe.Recipe(
            "stew", "Stew", 4.0,
            listOf(io.github.wellnoted.batchwise.core.recipe.RecipeIngredient("Lentils", quantity = 2.0, unit = io.github.wellnoted.batchwise.core.units.MeasureUnit.CUP)),
        )
        val c = PlanCalculator(household, { if (it == "stew") stew else null }, Fixtures.catalog)
        val e = meal("s", Attendee("thomas", share = 0.5), source = MealSource.FromRecipe("stew"))
        val ep = c.portions(e)!!
        assertEquals(1, ep.byServings.size)
        assertEquals(1.0, ep.asWritten(ep.byServings.single())[0]!!.amount, 1e-9) // half of 2 cups
    }

    @Test
    fun shareMustBePositive() {
        assertFailsWith<IllegalArgumentException> { Attendee("thomas", share = 0.0) }
        assertFailsWith<IllegalArgumentException> { meal("x", Attendee("thomas"), weight = 0.0) }
    }

    // ---- balancing and the day

    private fun difference(plan: List<PlanEntry>, person: String = "thomas"): Double? =
        Balancing.difference(
            person, day, plan.filter { e -> e.attendees.any { it.personId == person } }, emptySet(), emptyList(), emptyList(), emptyList(),
            { if (it == "bowl") Fixtures.bowl else null }, Fixtures.catalog, calc(plan),
        )

    @Test
    fun aShareAloneAtAnOccasionReplacesItsTargetAndBesideAnotherMealItAllCountsAsOver() {
        val pizza = meal("pizza", Attendee("thomas", share = 0.5))
        val shareKcal = calc(listOf(pizza)).portions(pizza)!!.portions.single().rounded().nutrients.kcal
        assertEquals(shareKcal - dinnerKcal, difference(listOf(pizza))!!, 1.0)

        val sized = meal("a", Attendee("thomas"))
        assertEquals(shareKcal, difference(listOf(sized, pizza))!!, 1.0)
        // Only the sized meal: eating as planned says nothing.
        assertNull(difference(listOf(sized)))
    }

    @Test
    fun anOverDayFromAShareEvensOutOnlyWhenBalancingIsOn() {
        val pizza = meal("pizza", Attendee("thomas", share = 0.5)).copy(date = "2026-10-20")
        val plan = listOf(pizza)
        val recipes: (String) -> io.github.wellnoted.batchwise.core.recipe.Recipe? = { if (it == "bowl") Fixtures.bowl else null }
        fun run(on: Boolean) = Balancing.forPerson(
            "thomas", "2026-10-26", household, plan, emptyList(), emptyList(), emptyList(), emptyList(), recipes, Fixtures.catalog,
            BalanceSettings(enabled = on),
        )!!
        val off = run(false)
        assertTrue(off.day("2026-10-20")!!.difference!! > 0)
        assertEquals(1.0, off.factor("2026-10-27"))
        val on = run(true)
        // The over day is a few days back, so it's already been spread into the next days (some may be past).
        assertTrue(on.days.any { it.change < 0 })
    }

    // ---- placing and swapping

    @Test
    fun placingAMealAddsItBesideWhatIsThereAndSwapsStayExplicit() {
        val bowls = meal("$day:dinner:thomas", Attendee("thomas"))
        val s = snapshot(listOf(bowls))
        val second = meal(PlanEntry.freeId(bowls.id, s.data.plan.map { it.id }), Attendee("thomas"), source = MealSource.External("Pizza"))
        val added = MealMoves.place(s, listOf(second), today = day)
        assertTrue(added.moved.isEmpty())
        assertEquals(listOf(bowls.id, "${bowls.id}~2"), s.run(added.changes).data.plan.map { it.id })

        // Same id still replaces (an explicit edit of that entry) and pushes the replaced recipe meal on.
        val sameId = MealMoves.place(s, listOf(second.copy(id = bowls.id)), today = day)
        val replaced = s.run(sameId.changes).data.plan
        assertEquals(1, replaced.count { it.date == day })
        assertEquals(1, sameId.moved.size)

        // The phone's swap names the entry it replaces.
        val swap = MealMoves.place(s, listOf(second), today = day, replacing = listOf(bowls.id))
        assertEquals(listOf("${bowls.id}~2"), s.run(swap.changes).data.plan.filter { it.date == day && it.occasionId == "dinner" }.map { it.id })
        assertEquals(1, swap.moved.size)

        // remove_meal.
        assertTrue(s.run(listOf(Change.DeletePlanEntry(bowls.id))).data.plan.isEmpty())
    }

    // ---- moving to another occasion

    @Test
    fun movingAMealKeepsItsCookedStateEatenMarksAndDrinks() {
        val dinner = meal("$day:dinner:thomas", Attendee("thomas"), weight = 2.0).copy(cookedOn = "2026-10-24")
        val lunchAlready = meal("$day:snack1:thomas", Attendee("thomas"), occasion = "snack1", source = MealSource.External("Apple"))
        val drink = PlannedDrink(PlannedDrink.idFor(day, "dinner", "Wine"), day, "dinner", DrinkPairing("Wine"), listOf("thomas"), dinner.id)
        val s = snapshot(listOf(dinner, lunchAlready), eaten = listOf(EatenMark(dinner.id, "thomas", day)), drinks = listOf(drink))
            .let { it.copy(data = it.data.copy(drinkCounts = listOf(io.github.wellnoted.batchwise.core.household.DrinkCount(drink.id, "thomas", 2.0)))) }

        val after = s.run(MealMoves.moveToOccasion(s, dinner.id, "snack1"))
        val moved = after.data.plan.single { it.source == dinner.source }
        assertEquals("snack1", moved.occasionId)
        assertEquals("$day:snack1:thomas~2", moved.id) // joins the snack already there
        assertEquals("2026-10-24", moved.cookedOn)
        assertEquals(2.0, moved.weight)
        assertEquals(listOf(moved.id), after.data.eaten.map { it.entryId })
        assertEquals("snack1", after.data.drinks.single().occasionId)
        assertEquals(moved.id, after.data.drinks.single().entryId)
        assertEquals(2.0, after.data.drinkCounts.single().count)
        assertEquals(2, after.data.plan.size)

        // Nothing to do when it's already there; other days work too.
        assertTrue(MealMoves.moveToOccasion(s, dinner.id, "dinner").isEmpty())
        val tomorrow = s.run(MealMoves.moveToOccasion(s, dinner.id, "breakfast", "2026-10-27"))
        assertEquals("2026-10-27:breakfast:thomas", tomorrow.data.plan.single { it.occasionId == "breakfast" }.id)
    }

    @Test
    fun nothingMovesIntoOrOutOfDrinks() {
        val dinner = meal("$day:dinner:thomas", Attendee("thomas"))
        val s = snapshot(listOf(dinner))
        assertFailsWith<IllegalArgumentException> { MealMoves.moveToOccasion(s, dinner.id, PlannedDrink.ON_ITS_OWN) }
        val inDrinks = snapshot(listOf(dinner.copy(id = "x", occasionId = PlannedDrink.ON_ITS_OWN)))
        assertFailsWith<IllegalArgumentException> { MealMoves.moveToOccasion(inDrinks, "x", "dinner") }
        assertFailsWith<IllegalArgumentException> { MealMoves.moveToOccasion(s, "missing", "lunch") }
    }
}
