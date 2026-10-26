package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class PortionAmountsTest {
    private val toast = Food(
        "toast", "Toast", Nutrients(kcal = 265.0, proteinG = 9.0, fatG = 3.2, carbsTotalG = 49.0),
        unitWeightsG = mapOf("slice" to 30.0), defaultRole = Role.CARB,
    )
    private val catalog = MapFoodCatalog(listOf(Fixtures.egg, toast))

    /** Two servings of eggs on toast. Line 0 is the eggs, line 1 the toast. */
    private val breakfast = Recipe(
        "eggs-toast", "Test Eggs on Toast", 2.0,
        listOf(
            RecipeIngredient("Eggs", "egg", 6.0, MeasureUnit.ITEM, role = Role.PROTEIN),
            RecipeIngredient("Toast", "toast", 4.0, MeasureUnit.SLICE, role = Role.CARB),
        ),
    )
    private val household = Household(people = listOf(Person("thomas", "Thomas", kcalOverride = 2200.0)))
    private val calc = PlanCalculator(household, { if (it == breakfast.id) breakfast else null }, catalog)

    private fun entry(attendee: Attendee) =
        PlanEntry("b1", "2026-10-26", "breakfast", MealSource.FromRecipe(breakfast.id), listOf(attendee))

    private fun portion(attendee: Attendee) = calc.portions(entry(attendee))!!.portions.single()

    private val solvedEggs get() = portion(Attendee("thomas")).rounded().lines[0].quantity!!.amount

    /** One 50 g egg at 143 kcal per 100 g. */
    private val oneEgg = 71.5

    @Test
    fun oneMoreEggAddsOneEggAndLeavesTheToast() {
        val planned = portion(Attendee("thomas")).rounded()
        val had = portion(Attendee("thomas", amounts = mapOf("0" to Quantity(solvedEggs + 1, MeasureUnit.ITEM)))).rounded()
        assertEquals(planned.nutrients.kcal + oneEgg, had.nutrients.kcal, 1e-6)
        assertEquals(Quantity(solvedEggs + 1, MeasureUnit.ITEM), had.lines[0].quantity)
        assertEquals(planned.lines[1], had.lines[1])
    }

    @Test
    fun clearingTheAmountsGoesBackToThePortion() {
        val snap = Snapshot().let { Change.UpsertRecipe(breakfast).apply(it) }.let { Change.UpsertPlanEntry(entry(Attendee("thomas"))).apply(it) }
        val set = Change.SetAttendeeAmounts("b1", "thomas", mapOf("0" to Quantity(4.0, MeasureUnit.ITEM)))
        val after = set.apply(snap)
        assertEquals(mapOf("0" to Quantity(4.0, MeasureUnit.ITEM)), after.data.plan.single().attendees.single().amounts)
        val cleared = Change.SetAttendeeAmounts("b1", "thomas", emptyMap()).apply(after)
        assertEquals(snap, cleared)
        assertEquals(portion(Attendee("thomas")).rounded().nutrients, portion(cleared.data.plan.single().attendees.single()).rounded().nutrients)
    }

    @Test
    fun servingsScaleTheOtherLinesButNotTheAmount() {
        val planned = portion(Attendee("thomas")).rounded(precise = true)
        val had = portion(Attendee("thomas", servings = 2.0, amounts = mapOf("0" to Quantity(4.0, MeasureUnit.ITEM)))).rounded(precise = true)
        assertEquals(Quantity(4.0, MeasureUnit.ITEM), had.lines[0].quantity)
        assertEquals(planned.lines[1].quantity!!.amount * 2, had.lines[1].quantity!!.amount, 1e-9)
        val toastKcal = planned.lines[1].grams!! * 2 * 2.65
        assertEquals(4 * oneEgg + toastKcal, had.nutrients.kcal, 1e-6)
    }

    @Test
    fun shoppingFollowsTheAmounts() {
        val solved = calc.demands(listOf(entry(Attendee("thomas"))))
        val planned = calc.demands(listOf(entry(Attendee("thomas", amounts = mapOf("0" to Quantity(4.0, MeasureUnit.ITEM))))))
        assertEquals(Quantity(4.0, MeasureUnit.ITEM), planned.first { it.name == "Eggs" }.quantity)
        assertEquals(solved.first { it.name == "Toast" }.quantity, planned.first { it.name == "Toast" }.quantity)
    }

    @Test
    fun anAmountCanBeAWeightButNotAnUnknownLineOrANegative() {
        assertNull(PortionAmounts.problem(breakfast, catalog, mapOf("0" to Quantity(120.0, MeasureUnit.G), "1" to Quantity(2.0, MeasureUnit.SLICE))))
        assertNotNull(PortionAmounts.problem(breakfast, catalog, mapOf("2" to Quantity(1.0, MeasureUnit.ITEM))))
        assertNotNull(PortionAmounts.problem(breakfast, catalog, mapOf("0" to Quantity(-1.0, MeasureUnit.ITEM))))
        // Eggs have no weight per cup in this catalog.
        val cup = PortionAmounts.problem(breakfast, catalog, mapOf("0" to Quantity(1.0, MeasureUnit.CUP)))
        assertTrue(cup!!.contains("Eggs") && cup.contains("cup"), cup)
        assertFailsWith<IllegalArgumentException> { Change.SetAttendeeAmounts("b1", "thomas", mapOf("eggs" to Quantity(4.0, MeasureUnit.ITEM))) }
        assertFailsWith<IllegalArgumentException> { Change.SetAttendeeAmounts("b1", "thomas", mapOf("0" to Quantity(-4.0, MeasureUnit.ITEM))) }
    }

    @Test
    fun ingredientsAreNamedByPositionOrName() {
        assertEquals("0", PortionAmounts.keyFor(breakfast, "eggs"))
        assertEquals("1", PortionAmounts.keyFor(breakfast, "toa"))
        assertEquals("1", PortionAmounts.keyFor(breakfast, "1"))
        assertNull(PortionAmounts.keyFor(breakfast, "2"))
        assertNull(PortionAmounts.keyFor(breakfast, "bacon"))
    }

    @Test
    fun undoRestoresWhatWasRecordedAndOnlyThatPersonsPortionIsTouched() {
        val two = PlanEntry("b1", "2026-10-26", "breakfast", MealSource.FromRecipe(breakfast.id), listOf(Attendee("thomas"), Attendee("ande")))
        val start = Change.SetAttendeeAmounts("b1", "thomas", mapOf("1" to Quantity(1.0, MeasureUnit.SLICE)))
            .apply(Change.UpsertPlanEntry(two).apply(Snapshot()))
        val set = Change.SetAttendeeAmounts("b1", "thomas", mapOf("0" to Quantity(4.0, MeasureUnit.ITEM)))
        val after = set.apply(start)
        assertEquals(start, set.inverse(start).fold(after) { s, c -> c.apply(s) })
        assertEquals(setOf("portion:b1:thomas"), set.keys(start))
        assertTrue(set.keys(start).intersect(Change.SetAttendeeAmounts("b1", "ande", emptyMap()).keys(start)).isEmpty())
        assertEquals(listOf(Change.UpsertPlanEntry(after.data.plan.single())), set.wholeRecords(start))
    }

    @Test
    fun oldEntriesDecodeUnchangedAndEmptyAmountsStayOffTheWire() {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val old = """{"id":"b1","date":"2026-10-26","occasionId":"breakfast","source":{"type":"recipe","recipeId":"eggs-toast"},"attendees":[{"personId":"thomas","servings":1.5}]}"""
        val decoded = json.decodeFromString(PlanEntry.serializer(), old)
        assertEquals(Attendee("thomas", 1.5), decoded.attendees.single())
        assertTrue("amounts" !in json.encodeToString(PlanEntry.serializer(), decoded))
        val withAmounts = decoded.copy(attendees = listOf(Attendee("thomas", 1.5, mapOf("0" to Quantity(4.0, MeasureUnit.ITEM)))))
        assertEquals(withAmounts, json.decodeFromString(PlanEntry.serializer(), json.encodeToString(PlanEntry.serializer(), withAmounts)))
    }
}
