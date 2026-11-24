package io.github.wellnoted.batchwise.core.export

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.UnitSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The formatted workbook's sheets: what they say for the household and a trip, units merged into one amount, and the file's parts. People and recipes are invented. */
class MealsWorkbookTest {
    private val thomas = Person("thomas", "Thomas", kcalOverride = 2200.0)
    private val ande = Person("ande", "Ande", kcalOverride = 1800.0, tripId = "trip-ande")
    private val guest = Person("guest-a", "Guest A", PersonKind.GUEST, kcalOverride = 2000.0, tripId = "trip-ande")
    private val household = Household(people = listOf(thomas, ande, guest))

    /** Cumin in teaspoons in one recipe and tablespoons in another, garlic with no food (so no grams), and salt with no amount. */
    private val rub = Recipe("rub", "Rub", 2.0, listOf(
        RecipeIngredient("Ground cumin", quantity = 2.0, unit = MeasureUnit.TSP),
        RecipeIngredient("Garlic, minced", quantity = 4.0, unit = MeasureUnit.TSP),
        RecipeIngredient("Sea salt", prep = "to taste"),
    ))
    private val sauce = Recipe("sauce", "Sauce", 2.0, listOf(
        RecipeIngredient("Ground cumin", quantity = 1.0, unit = MeasureUnit.TBSP),
        RecipeIngredient("Olive oil", quantity = 0.25, unit = MeasureUnit.CUP),
    ))
    private val recipes = mapOf("bowl" to Fixtures.bowl, "rub" to rub, "sauce" to sauce)

    private fun entry(id: String, date: String, occasion: String, recipe: String, trip: String?, vararg who: String) =
        PlanEntry(id, date, occasion, MealSource.FromRecipe(recipe), who.map { Attendee(it) }, note = if (id == "tripDinner") "Plain, no sauce" else null, tripId = trip)

    private val plan = listOf(
        entry("homeDinner", "2026-11-09", "dinner", "bowl", null, "thomas"),
        entry("tripLunch", "2026-11-09", "lunch", "rub", "trip-ande", "ande", "guest-a"),
        entry("tripDinner", "2026-11-10", "dinner", "sauce", "trip-ande", "ande", "guest-a"),
        entry("tripLunch2", "2026-11-10", "lunch", "rub", "trip-ande", "ande"),
    )

    private fun data(scope: PlanScope, system: UnitSystem = UnitSystem.US) =
        MealsData.collect(household, plan, scope, "2026-11-09", "2026-11-15", PlanCalculator(household, recipes::get, Fixtures.catalog, plan = plan), recipes::get, system)

    private fun sheet(w: Workbook, name: String) = w.sheets.first { it.name == name }
    private fun texts(s: Sheet, column: Int) = s.rows.drop(s.headerRows).mapNotNull { (it.getOrNull(column) as? Cell.Text)?.value }

    @Test
    fun fiveSheetsOpenOnTheMeals() {
        val w = MealsWorkbook.build(data(PlanScope.Home), "2026-11-08 10:30")
        assertEquals(listOf("Meals", "Ingredients", "Per person", "Totals", "Info"), w.sheets.map { it.name })
        assertTrue(sheet(w, "Meals").headerRows == 1 && sheet(w, "Meals").filter, "a frozen, filtered header row")
        assertEquals("batchwise-meals-2026-11-09-to-2026-11-15.xlsx", MealsWorkbook.fileName("2026-11-09", "2026-11-15", ""))
        assertEquals("batchwise-meals-trip-ande-with-1-guest-2026-11-09.xlsx", MealsWorkbook.fileName("2026-11-09", "2026-11-09", "trip Ande with 1 guest"))
    }

    @Test
    fun theHouseholdSheetLeavesOutTheTravellerAndNamesDaysAsRealDates() {
        val w = MealsWorkbook.build(data(PlanScope.Home), "now")
        val meals = sheet(w, "Meals")
        assertEquals(listOf("Day", "Meal time", "Meal", "Who", "kcal", "Protein g", "Carbs g", "Fat g", "Servings", "Cooked", "Eaten", "Note"), meals.rows[0].map { (it as Cell.Text).value })
        assertEquals(listOf("Thomas"), texts(meals, 3), meals.rows.toString())
        val day = meals.rows[1][0] as Cell.Number
        assertEquals(NumberFormat.DAY, day.style.format, "a real date, shown like Mon 2 Nov")
        assertEquals(46335.0, day.value, "2026-11-09 as a spreadsheet date")
        assertEquals("Dinner", (meals.rows[1][1] as Cell.Text).value)
        assertTrue((meals.rows[1][4] as Cell.Number).value > 300, "calories are a number")
        assertFalse(meals.rows.flatten().any { it is Cell.Text && it.value == "bowl" }, "no internal recipe id in the sheet")
    }

    @Test
    fun aTripSheetIsItsPartyAndAMealTotalNamesWhoIsAtIt() {
        val w = MealsWorkbook.build(data(PlanScope.OnTrip("trip-ande"), UnitSystem.US), "now")
        assertEquals(setOf("Ande", "Guest A"), texts(sheet(w, "Meals"), 3).toSet())
        val ingredients = sheet(w, "Ingredients")
        // The first lunch has both people: one row per ingredient, for both of them, and the amount is for the meal.
        val cumin = ingredients.rows.drop(1).first { (it[3] as? Cell.Text)?.value == "Ground cumin" && (it[8] as Cell.Text).value == "Ande, Guest A" }
        assertEquals("tsp", (cumin[6] as Cell.Text).value)
        assertEquals(2.0, (cumin[5] as Cell.Number).value, 0.01, "one teaspoon each, two people")
        val perPerson = sheet(w, "Per person")
        assertEquals(2, perPerson.rows.drop(1).count { (it[3] as? Cell.Text)?.value in setOf("Ande", "Guest A") && (it[4] as? Cell.Text)?.value == "Ground cumin" && (it[2] as Cell.Text).value == "Rub" && (it[0] as Cell.Number).value == 46335.0 })
    }

    @Test
    fun totalsMergeTeaspoonsAndTablespoonsOfTheSameIngredientIntoOneRow() {
        val w = MealsWorkbook.build(data(PlanScope.OnTrip("trip-ande")), "now")
        val totals = sheet(w, "Totals")
        val names = texts(totals, 0)
        assertEquals(1, names.count { it == "Ground cumin" }, "one row for cumin, not one per unit: $names")
        val cumin = totals.rows.first { (it[0] as? Cell.Text)?.value == "Ground cumin" }
        // tsp: 2 each over three people-meals (Rub lunch for Ande and Guest, Rub lunch for Ande) is 3 tsp per serving-ish; Sauce adds a tablespoon. All in one unit.
        assertTrue((cumin[2] as Cell.Text).value in setOf("tsp", "tbsp"), (cumin[2] as Cell.Text).value)
        assertTrue((cumin[1] as Cell.Number).value > 0)
        val garlic = totals.rows.first { (it[0] as? Cell.Text)?.value == "Garlic, minced" }
        assertTrue(garlic[3] is Cell.Blank, "no grams where the food isn't known")
        val salt = totals.rows.first { (it[0] as? Cell.Text)?.value == "Sea salt" }
        assertTrue(salt[1] is Cell.Blank && (salt[5] as Cell.Text).value == "to taste", "an unmeasured line keeps its note")
        val last = totals.rows.last()
        assertEquals(1, totals.footerRows)
        assertTrue((last[3] as Cell.Formula).formula.startsWith("SUM(D2:D"), "a total row where weights add up")
    }

    @Test
    fun combiningAmountsPicksTheUnitThatReadsBest() {
        fun line(q: io.github.wellnoted.batchwise.core.units.Quantity?, g: Double?) = LineRow("e", "2026-11-09", "dinner", "Dinner", "M", "r", "p", "P", "Cumin", null, q, g)
        fun Quantity(a: Double, u: MeasureUnit) = io.github.wellnoted.batchwise.core.units.Quantity(a, u)
        val teaspoonsAndSpoons = Amounts.totals(listOf(line(Quantity(2.5, MeasureUnit.TSP), 5.0), line(Quantity(1.0, MeasureUnit.TBSP), 6.0)), UnitSystem.US).single().amounts.single()
        assertEquals("tbsp", teaspoonsAndSpoons.unit)
        assertEquals(11.0, teaspoonsAndSpoons.grams)
        assertEquals(1.83, teaspoonsAndSpoons.amount, 0.01, "2.5 tsp and 1 tbsp is 1.83 tbsp")
        val cups = Amounts.totals(listOf(line(Quantity(3.0, MeasureUnit.CUP), 700.0), line(Quantity(1.0, MeasureUnit.CUP), 230.0)), UnitSystem.US).single().amounts.single()
        assertEquals("cup", cups.unit)
        assertEquals(4.0, cups.amount, 0.001)
        val metricVolume = Amounts.totals(listOf(line(Quantity(3.0, MeasureUnit.CUP), null), line(Quantity(500.0, MeasureUnit.ML), null)), UnitSystem.METRIC).single().amounts.single()
        assertEquals("l", metricVolume.unit)
        assertEquals(null, metricVolume.grams, "grams stay blank when any part is unknown")
        val heavy = Amounts.totals(listOf(line(Quantity(500.0, MeasureUnit.G), 500.0), line(Quantity(1.0, MeasureUnit.LB), 453.6)), UnitSystem.US).single().amounts.single()
        assertEquals("lb", heavy.unit, "a pound or more reads as pounds")
        val cupAndGrams = Amounts.totals(listOf(line(Quantity(1.0, MeasureUnit.CUP), 185.0), line(Quantity(400.0, MeasureUnit.G), 400.0)), UnitSystem.METRIC).single().amounts.single()
        assertEquals("g", cupAndGrams.unit, "a cup and grams of one ingredient add up when each weight is known")
        assertEquals(585.0, cupAndGrams.amount, 0.001)
        val cupAndUnknown = Amounts.totals(listOf(line(Quantity(1.0, MeasureUnit.CUP), null), line(Quantity(400.0, MeasureUnit.G), 400.0)), UnitSystem.METRIC).single().amounts
        assertEquals(2, cupAndUnknown.size, "but not when a weight is unknown")
        val counted = Amounts.totals(listOf(line(Quantity(2.0, MeasureUnit.ITEM), null), line(Quantity(100.0, MeasureUnit.G), 100.0)), UnitSystem.US).single().amounts
        assertEquals(setOf("item", "oz"), counted.map { it.unit }.toSet(), "a count and a weight can't be added")
    }

    @Test
    fun anEmptyRangeIsStillAValidWorkbookWithANote() {
        val d = MealsData.collect(household, plan, PlanScope.Home, "2027-01-01", "2027-01-07", PlanCalculator(household, recipes::get, Fixtures.catalog), recipes::get)
        val w = MealsWorkbook.build(d, "now")
        assertEquals(2, sheet(w, "Meals").rows.size)
        assertEquals("No meals are planned for these days.", (sheet(w, "Meals").rows[1][0] as Cell.Text).value)
        assertTrue(w.toBytes().size > 500)
    }

    @Test
    fun theInfoSheetSaysWhoWhenAndInWhichUnits() {
        val info = sheet(MealsWorkbook.build(data(PlanScope.OnTrip("trip-ande"), UnitSystem.METRIC), "2026-11-08 10:30"), "Info")
        val pairs = info.rows.filter { it.size == 2 && it[0] is Cell.Text && it[1] is Cell.Text }.associate { (it[0] as Cell.Text).value to (it[1] as Cell.Text).value }
        assertEquals("Trip Ande with 1 guest", pairs["For"])
        assertEquals("2026-11-09 to 2026-11-15", pairs["Days"])
        assertEquals("Ande, Guest A", pairs["People"])
        assertTrue(pairs["Units"]!!.startsWith("Metric"))
        assertEquals("2026-11-08 10:30", pairs["Exported"])
        assertNotNull(pairs["About the sheets"])
        assertEquals(0, info.headerRows)
    }
}
