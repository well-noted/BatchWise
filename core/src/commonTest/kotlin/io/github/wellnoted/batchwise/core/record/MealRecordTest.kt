package io.github.wellnoted.batchwise.core.record

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.household.WaterDay
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.EatenMark
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A person's record of what they had. All people, meals and drinks are invented. */
class MealRecordTest {
    private val household = Household(people = listOf(Person("sam", "Sam", kcalOverride = 2000.0), Person("alex", "Alex", kcalOverride = 2400.0)))

    /** The bowl with a measured line that isn't linked to any food. */
    private val sauced = Fixtures.bowl.copy(
        id = "sauced", title = "Test Sauced Bowl",
        ingredients = Fixtures.bowl.ingredients + RecipeIngredient("House sauce", null, 60.0, MeasureUnit.G, role = Role.FLAVOR),
    )
    private val recipes = listOf(Fixtures.bowl, sauced).associateBy { it.id }
    private val calc = PlanCalculator(household, recipes::get, Fixtures.catalog)

    private val lunch = PlanEntry(
        "d1-lunch", "2026-10-20", "lunch", MealSource.FromRecipe("bowl"),
        listOf(Attendee("sam", servings = 1.5, amounts = mapOf("0" to Quantity(200.0, MeasureUnit.G))), Attendee("alex")),
    )

    /** Cooked, but nobody said they ate it. */
    private val dinner = PlanEntry("d1-dinner", "2026-10-20", "dinner", MealSource.FromRecipe("bowl"), listOf(Attendee("sam")), cookedOn = "2026-10-20")
    private val burger = PlanEntry(
        "d2-lunch", "2026-10-21", "lunch", MealSource.External("Test Diner: burger and fries", Nutrients(kcal = 950.0, proteinG = 40.0, fatG = 50.0, carbsTotalG = 85.0)),
        listOf(Attendee("sam")),
    )
    private val saucedDinner = PlanEntry("d2-dinner", "2026-10-21", "dinner", MealSource.FromRecipe("sauced"), listOf(Attendee("sam")))

    /** Logged ahead for a day that hasn't come yet. */
    private val laterTakeout = PlanEntry(
        "d3-dinner", "2026-10-23", "dinner", MealSource.External("Test Takeout", Nutrients(kcal = 800.0)), listOf(Attendee("sam")),
    )
    private val skipped = PlanEntry("d3-breakfast", "2026-10-23", "breakfast", MealSource.Skip, listOf(Attendee("sam")))

    private val cider = PlannedDrink("2026-10-21:dinner:drink:cider", "2026-10-21", "dinner", DrinkPairing("Test Cider", alcoholic = true, servingMl = 330.0, abv = 5.0, kcal = 150.0), listOf("sam"))
    private val spritz = PlannedDrink("2026-10-22:dinner:drink:spritz", "2026-10-22", "dinner", DrinkPairing("Test Spritz", alcoholic = true, kcal = 120.0), listOf("sam"))

    private val plan = listOf(lunch, dinner, burger, saucedDinner, laterTakeout, skipped)
    private val eaten = listOf(EatenMark(lunch.id, "sam", lunch.date), EatenMark(saucedDinner.id, "sam", saucedDinner.date), EatenMark("gone", "sam", "2026-10-22"))

    private fun record(person: String = "sam") = MealRecords.build(
        person, "2026-10-20", "2026-10-23", today = "2026-10-22", household = household, plan = plan, eaten = eaten,
        drinks = listOf(cider, spritz), drinkCounts = listOf(DrinkCount(cider.id, "sam", 2.0)), inventory = emptyList(),
        recipes = recipes::get, catalog = Fixtures.catalog, generatedAt = "2026-10-26T09:00:00Z",
    )

    private fun MealRecord.items() = days.flatMap { it.items }

    @Test
    fun plannedMealsNotMarkedEatenAreLeftOutEvenWhenCooked() {
        val r = record()
        val names = r.items().map { it.date to it.slot.id }
        assertTrue(("2026-10-20" to "lunch") in names)
        assertFalse(("2026-10-20" to "dinner") in names, "cooked but not eaten")
        assertFalse(("2026-10-23" to "dinner") in names, "an outside meal for a day still to come")
        assertFalse(("2026-10-23" to "breakfast") in names)
        // Being on a drink is having one, so the spritz Sam never counted is in, as one.
        assertEquals(LeftOut(2, 1, 0, 1, r.leftOut.note), r.leftOut)
        assertTrue(r.days.single { it.date == "2026-10-23" }.items.isEmpty())
        assertEquals(listOf("2026-10-20", "2026-10-21", "2026-10-22", "2026-10-23"), r.days.map { it.date })
    }

    @Test
    fun aLoggedOutsideMealCountsWithoutAMarkAndIsAnEstimate() {
        val item = record().items().single { it.source == "eaten_out" }
        assertEquals("logged_meal", item.recordedAs)
        assertEquals(950.0, item.nutrients!!.energy.value)
        assertEquals("kcal", item.nutrients!!.energy.unit)
        assertTrue(item.estimate)
        assertEquals("logged_estimate", item.nutritionBasis)
        assertTrue(item.ingredients.isEmpty())
    }

    @Test
    fun recordedAmountsAndServingsShowUp() {
        val item = record().items().single { it.date == "2026-10-20" }
        assertEquals(Measure(1.5, "servings"), item.quantity)
        assertTrue(item.amountsChangedByPerson)
        val chicken = item.ingredients[0]
        assertEquals(Measure(200.0, "g"), chicken.amount)
        assertTrue(chicken.changedByPerson)
        val portion = calc.portions(lunch.copy(attendees = listOf(Attendee("sam", servings = 1.5))))!!.portions.single().rounded()
        assertEquals(portion.lines[1].quantity!!.amount, item.ingredients[1].amount!!.value, 1e-9, "the rice is the portion times 1.5")
        assertFalse(item.ingredients[1].changedByPerson)
        val had = calc.portions(lunch)!!.portions.first { it.attendee.personId == "sam" }.rounded().nutrients
        assertEquals(kotlin.math.round(had.kcal * 10) / 10, item.nutrients!!.energy.value)
        assertFalse(item.estimate, "every measured line is linked")
        assertFalse(item.ingredients.last().nutritionCounted, "pepper to taste")
        assertNull(item.ingredients.last().amount)
    }

    @Test
    fun anUnlinkedMeasuredLineMakesTheMealAnEstimate() {
        val item = record().items().single { it.recipeId == "sauced" }
        assertTrue(item.estimate)
        assertTrue(item.estimateReasons.single().contains("House sauce"))
        assertFalse(item.ingredients.single { it.name == "House sauce" }.nutritionCounted)
    }

    @Test
    fun drinksWithACountAreInAndCarryTheirAlcohol() {
        val drinks = record().items().filter { it.kind == "drink" }
        assertEquals(Measure(1.0, "drinks"), drinks.single { it.name == "Test Spritz" }.quantity, "on the drink with no count: one")
        val drink = drinks.single { it.name == "Test Cider" }
        assertEquals(Measure(2.0, "drinks"), drink.quantity)
        assertEquals(300.0, drink.nutrients!!.energy.value)
        assertTrue(drink.nutrients!!.protein.lowerBound, "only the calories are known")
        assertEquals(2 * 330 * 0.05 * 0.789, drink.nutrients!!.alcohol!!.value, 0.05)
        assertTrue(drink.estimate)
        assertEquals(Measure(330.0, "ml"), drink.volumePerDrink)
    }

    @Test
    fun totalsAddUp() {
        val r = record()
        for (d in r.days) {
            assertEquals(d.items.sumOf { it.nutrients?.energy?.value ?: 0.0 }, d.totals.energy.value, 1e-6, d.date)
            assertEquals(d.items.sumOf { it.nutrients?.protein?.value ?: 0.0 }, d.totals.protein.value, 1e-6, d.date)
            assertEquals(d.items.sumOf { it.nutrients?.sodium?.value ?: 0.0 }, d.totals.sodium.value, 1e-6, d.date)
            val t = assertNotNull(d.target)
            assertEquals(2000.0, t.energy.value)
            assertEquals(d.totals.energy.value - 2000.0, d.differenceFromTarget!!.energy.value, 1e-6)
        }
        assertEquals(r.days.sumOf { it.totals.energy.value }, r.totals.energy.value, 1e-6)
        assertTrue(r.days.single { it.date == "2026-10-21" }.totals.protein.lowerBound, "the cider's protein isn't known")
        assertNotNull(r.days.single { it.date == "2026-10-21" }.totals.alcohol)
    }

    @Test
    fun theFormatRoundTrips() {
        val r = record()
        val text = MealRecords.toJson(r)
        assertTrue(text.contains("\"format\": \"batchwise-meal-record\""))
        assertTrue(text.contains("\"version\": 1"))
        assertEquals(r, MealRecords.fromJson(text))
        assertFailsWith<IllegalArgumentException> { MealRecords.fromJson(text.replace("batchwise-meal-record", "something-else")) }
    }

    @Test
    fun theCsvHasARowPerItem() {
        val r = record()
        val lines = MealRecords.toCsv(r).trimEnd().split("\r\n")
        assertEquals(MealRecords.CSV_COLUMNS.joinToString(","), lines[0])
        assertEquals(r.items().size, lines.size - 1)
        assertTrue(lines.any { it.contains("\"Test Diner: burger and fries\"") || it.contains("Test Diner: burger and fries") })
    }

    @Test
    fun waterIsPerDayAndOutsideTheTotals() {
        val water = listOf(WaterDay("sam", "2026-10-21", listOf(250.0, 500.0)), WaterDay("alex", "2026-10-21", listOf(1000.0)))
        val plain = record()
        val r = MealRecords.build(
            "sam", "2026-10-20", "2026-10-23", today = "2026-10-22", household = household, plan = plan, eaten = eaten,
            drinks = listOf(cider, spritz), drinkCounts = listOf(DrinkCount(cider.id, "sam", 2.0)), inventory = emptyList(),
            recipes = recipes::get, catalog = Fixtures.catalog, water = water,
        )
        assertEquals(Measure(750.0, "ml"), r.days[1].water, "only Sam's own water")
        assertEquals(null, r.days[0].water, "a day with none logged has none")
        assertEquals(plain.totals, r.totals, "water has no nutrients")
        assertEquals(r, MealRecords.fromJson(MealRecords.toJson(r)).copy(generatedAt = r.generatedAt))
        val lines = MealRecords.toCsv(r).trimEnd().split("\r\n")
        val row = lines.single { ",water," in it }.split(",")
        assertEquals(listOf("2026-10-21", "", "water", "Water", "water", "water_log", "750", "ml"), row.take(8))
        assertEquals(MealRecords.CSV_COLUMNS.size, row.size)
        assertTrue(lines.indexOfFirst { ",water," in it } < lines.indexOfFirst { it.startsWith("2026-10-22") }, "the water row is with its day")
    }

    @Test
    fun anotherPersonsMarksDontCount() {
        val r = record("alex")
        assertTrue(r.items().isEmpty(), "Alex was at lunch but didn't mark it")
        assertEquals(1, r.leftOut.plannedMealsNotEaten)
    }

    @Test
    fun aRangeThatEndsBeforeItStartsIsRefused() {
        assertFailsWith<IllegalArgumentException> {
            MealRecords.build("sam", "2026-10-22", "2026-10-20", "2026-10-22", household, plan, eaten, emptyList(), emptyList(), emptyList(), recipes::get, Fixtures.catalog)
        }
    }
}
