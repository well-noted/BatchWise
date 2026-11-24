package io.github.wellnoted.batchwise.core.export

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.units.UnitSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The spreadsheet export: escaping, the household without its travellers, a trip with its guests, units. People and recipes are invented. */
class MealsCsvTest {
    private val thomas = Person("thomas", "Thomas", kcalOverride = 2200.0)
    private val ande = Person("ande", "Ande", kcalOverride = 1800.0, tripId = "trip-ande")
    private val guest = Person("guest-a", "Guest A", io.github.wellnoted.batchwise.core.people.PersonKind.GUEST, kcalOverride = 2000.0, tripId = "trip-ande")
    private val household = Household(people = listOf(thomas, ande, guest))

    /** A recipe whose title needs quoting, and one with no nutrition (so it's made by servings). */
    private val bowl = Fixtures.bowl.copy(title = "Chicken, \"rice\" bowl")
    private val toast = Recipe("toast", "=Toast", 2.0, listOf(RecipeIngredient("Bread", quantity = 4.0, unit = MeasureUnit.SLICE)))

    private fun entry(id: String, date: String, occasion: String, recipe: String, vararg who: String) =
        PlanEntry(id, date, occasion, MealSource.FromRecipe(recipe), who.map { Attendee(it) })

    private val plan = listOf(
        entry("home", "2026-11-10", "dinner", "bowl", "thomas", "ande"),
        entry("trip", "2026-11-10", "dinner", "bowl", "ande", "guest-a").copy(tripId = "trip-ande"),
        entry("tripLunch", "2026-11-09", "lunch", "toast", "ande", "guest-a").copy(tripId = "trip-ande"),
        PlanEntry("out", "2026-11-10", "lunch", MealSource.External("Burger, fries", Nutrients(kcal = 900.0, proteinG = 30.0)), listOf(Attendee("thomas"))),
        entry("later", "2026-12-01", "dinner", "bowl", "thomas"),
    )
    private val recipes = mapOf("bowl" to bowl, "toast" to toast)

    private fun export(scope: PlanScope, system: UnitSystem = UnitSystem.METRIC, eaten: Map<String, Set<String>> = emptyMap()) =
        MealsCsv.build(
            household, plan, scope, "2026-11-09", "2026-11-15", PlanCalculator(household, recipes::get, Fixtures.catalog, plan = plan),
            recipes::get, system, eaten,
        )

    private fun rows(csv: String): List<String> = csv.removePrefix(MealsCsv.BOM).trimEnd().split("\r\n")

    @Test
    fun fieldsAreQuotedAndFormulasDefused() {
        assertEquals("plain", MealsCsv.text("plain"))
        assertEquals("\"a,b\"", MealsCsv.text("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", MealsCsv.text("say \"hi\""))
        assertEquals("\"two\nlines\"", MealsCsv.text("two\nlines"))
        assertEquals("'=SUM(A1)", MealsCsv.text("=SUM(A1)"))
        assertEquals("'@home", MealsCsv.text("@home"))
        assertEquals("1.5", MealsCsv.num(1.5, 2))
        assertEquals("3", MealsCsv.num(3.0001, 2))
        assertEquals("0.07", MealsCsv.num(0.07, 2))
        assertEquals("-2.25", MealsCsv.num(-2.25, 2))
        assertEquals("12500", MealsCsv.num(12500.0, 1))
    }

    @Test
    fun theHouseholdExportLeavesOutTheTravellerAndTheTripsMeals() {
        val e = export(PlanScope.Home)
        assertTrue(e.meals.startsWith(MealsCsv.BOM), "a BOM so Excel reads accents")
        val meals = rows(e.meals)
        assertEquals("date,occasion,meal,recipe_id,person,kcal,protein_g,carbs_g,fat_g,servings,cooked_on,eaten,note", meals[0])
        // The household's dinner without Ande, and Thomas's burger; not the trip's meals, and not December.
        val dinner = meals.drop(1).filter { it.startsWith("2026-11-10,dinner") }
        assertEquals(1, dinner.size, "one person at it: the household's dinner without Ande")
        assertTrue(",Thomas," in dinner.single())
        assertTrue(meals.drop(1).none { "Ande" in it || "Guest A" in it }, e.meals)
        assertTrue(meals.any { it.startsWith("2026-11-10,lunch,\"Burger, fries\"") && it.contains(",900,30,") }, "an outside meal keeps its estimate")
        assertTrue(meals.none { it.startsWith("2026-12-01") })
        // Dates and occasions sort: lunch before dinner on the 10th.
        val tenth = meals.filter { it.startsWith("2026-11-10") }.map { it.split(',')[1] }
        assertEquals(listOf("lunch", "dinner"), tenth)
        assertEquals("", e.scopeLabel)
        assertEquals("batchwise-meals-2026-11-09-to-2026-11-15.csv", e.fileName(ExportSheet.MEALS))
    }

    @Test
    fun aTripExportIsItsPartyAndItsOwnMealsWithGuestsIncluded() {
        val e = export(PlanScope.OnTrip("trip-ande"), eaten = mapOf("trip" to setOf("guest-a")))
        val meals = rows(e.meals).drop(1)
        assertEquals(setOf("Ande", "Guest A"), meals.map { it.split(',').let { f -> f.first { x -> x == "Ande" || x == "Guest A" } } }.toSet())
        assertTrue(meals.none { "Thomas" in it }, e.meals)
        assertEquals(4, meals.size, "two meals, two people each")
        assertTrue(meals.any { it.contains("Guest A") && it.contains(",yes,") }, "who ate is kept")
        assertTrue(meals.any { it.contains("Ande") && it.contains(",no,") })
        assertTrue(meals.any { it.contains("'=Toast") }, "a title that looks like a formula is defused")
        assertEquals("trip Ande with 1 guest", e.scopeLabel)
        assertEquals("batchwise-meals-trip-ande-with-1-guest-2026-11-09-to-2026-11-15.csv", e.fileName(ExportSheet.MEALS))
    }

    @Test
    fun ingredientsAreEachPersonsPortionInTheChosenUnitsWithGramsAlongside() {
        val metric = rows(export(PlanScope.OnTrip("trip-ande"), UnitSystem.METRIC).ingredients)
        assertEquals("date,occasion,meal,recipe_id,person,ingredient,prep,amount,unit,grams", metric[0])
        val rice = metric.first { it.contains("Ande") && it.contains("Cooked rice") }.split(',')
        assertEquals("g", rice[rice.size - 2])
        assertEquals(rice[rice.size - 3].toDouble(), rice.last().toDouble(), 0.1, "in metric the amount is the grams")
        val us = rows(export(PlanScope.OnTrip("trip-ande"), UnitSystem.US).ingredients)
        val riceUs = us.first { it.contains("Ande") && it.contains("Cooked rice") }.split(',')
        assertEquals("oz", riceUs[riceUs.size - 2])
        // The same portion: ounces times 28.35 is the grams column in both systems.
        assertEquals(rice.last().toDouble(), riceUs.last().toDouble(), 0.2)
        assertEquals(riceUs[riceUs.size - 3].toDouble() * 28.349523125, riceUs.last().toDouble(), riceUs.last().toDouble() * 0.01)
        // A meal made by servings (no nutrition) has the recipe's amounts as written, in its own unit.
        assertTrue(us.any { it.contains("Bread") && it.contains(",slice,") }, us.joinToString("\n"))
    }

    @Test
    fun totalsAddUpEachIngredientAcrossTheRange() {
        val e = export(PlanScope.OnTrip("trip-ande"), UnitSystem.METRIC)
        val totals = rows(e.totals)
        assertEquals("ingredient,amount,unit,grams,meals,note", totals[0])
        val perPerson = rows(e.ingredients).drop(1).filter { it.contains("Cooked rice") }.sumOf { it.split(',').let { f -> f[f.size - 3].toDouble() } }
        val total = totals.first { it.startsWith("Cooked rice,") }.split(',')
        assertEquals(perPerson, total[1].toDouble(), 0.5)
        assertEquals("1", total[4], "one meal has rice")
        val bread = totals.first { it.startsWith("Bread,") }.split(',')
        assertEquals("4", bread[1], "two people, one serving each of a four-slice recipe for two")
    }

    @Test
    fun anEmptyRangeIsJustTheHeaders() {
        val e = MealsCsv.build(household, plan, PlanScope.Home, "2027-01-01", "2027-01-07", PlanCalculator(household, recipes::get, Fixtures.catalog), recipes::get)
        assertEquals(1, rows(e.meals).size)
        assertEquals(1, rows(e.ingredients).size)
        assertEquals(1, rows(e.totals).size)
        assertFalse(Trips.travelers(household).isEmpty())
        assertEquals(Quantity(1.0, MeasureUnit.OZ).let { MealsCsv.shown(it, UnitSystem.METRIC).second }, "g")
    }
}
