package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.household.Schedule
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.Leftovers
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.EatenMark
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The balancing rule on plain numbers. Every day's normal target is 2000 kcal unless a test says otherwise. */
class BalancingRuleTest {
    private val start = "2026-10-01"
    private fun date(i: Int) = IsoDates.plusDays(start, i)

    /** Days 0 to [n]-1; day [todayIndex] is today. [ate] is what was eaten on finished days. */
    private fun run(
        ate: Map<Int, Double>,
        settings: BalanceSettings = BalanceSettings(enabled = true),
        todayIndex: Int = 20,
        n: Int = 40,
        base: (Int) -> Double = { 2000.0 },
        eatTarget: Boolean = false,
    ): BalanceResult {
        val days = (0 until n).map { BalanceDay(date(it), base(it)) }
        return Balancing.run(days, date(todayIndex), settings) { d, target ->
            val i = IsoDates.daysBetween(start, d)
            ate[i]?.let { it - target } ?: if (eatTarget) 0.0 else null
        }
    }

    private fun kcal(r: BalanceResult, i: Int) = r.day(date(i))!!.kcal

    @Test
    fun overeatingOneDayLowersTheNextDaysThenNormalDaysPassNothingOn() {
        // 700 over on day 0, then each lowered day eaten exactly as given.
        val r = run(mapOf(0 to 2700.0), eatTarget = true)
        for (i in 1..7) assertEquals(1900.0, kcal(r, i), 1e-9, "day $i")
        assertEquals(2000.0, kcal(r, 8), 1e-9)
        // The eight days average out to the normal target.
        assertEquals(2000.0, (0..7).sumOf { if (it == 0) 2700.0 else kcal(r, it) } / 8, 1e-9)
        assertEquals(700.0, r.day(date(0))!!.difference!!, 1e-9)
        assertEquals(0.0, r.day(date(3))!!.difference!!, 1e-9, "eating the lowered target is on target")
    }

    @Test
    fun undereatingRaisesTheNextDays() {
        val r = run(mapOf(0 to 1300.0))
        for (i in 1..7) assertEquals(2100.0, kcal(r, i), 1e-9)
        assertEquals(2000.0, kcal(r, 8), 1e-9)
    }

    @Test
    fun noDayGoesBelowTheLowestAndWhatDoesntFitIsLetGo() {
        // 4000 over, spread 4, lowest 75%: each day can drop 500 at most.
        val r = run(mapOf(0 to 6000.0), BalanceSettings(enabled = true, spreadDays = 4, lowestPercent = 75))
        for (i in 1..4) assertEquals(1500.0, kcal(r, i), 1e-9)
        assertEquals(2000.0, kcal(r, 5), 1e-9, "never further than the spread")
        assertEquals(2000.0, r.day(date(0))!!.unplaced, 1e-9)
    }

    @Test
    fun noDayGoesAboveTheHighest() {
        // A whole day missed (0 eaten): +2000 over 4 days is +500, exactly the 125% cap.
        val r = run(mapOf(0 to 0.0, 10 to 0.0), BalanceSettings(enabled = true, spreadDays = 4))
        for (i in 1..4) assertEquals(2500.0, kcal(r, i), 1e-9)
        assertEquals(0.0, r.day(date(0))!!.unplaced, 1e-9)
        // With some room already used, the rest spills to days that still have it.
        val r2 = run(mapOf(0 to 1000.0, 1 to 0.0), BalanceSettings(enabled = true, spreadDays = 4))
        // Day 0 raises days 1-4 by 250. Day 1 then had a 2250 target and ate nothing: +2250 for days 2-5.
        // Days 2-4 have 250 of room left each, day 5 has 500: 1250 fits, 1000 is let go.
        for (i in 2..5) assertEquals(2500.0, kcal(r2, i), 1e-9, "day $i")
        assertEquals(-1000.0, r2.day(date(1))!!.unplaced, 1e-9)
    }

    @Test
    fun aLowestOfZeroAllowsAFast() {
        val r = run(mapOf(0 to 10000.0), BalanceSettings(enabled = true, spreadDays = 4, lowestPercent = 0))
        for (i in 1..4) assertEquals(0.0, kcal(r, i), 1e-9)
    }

    @Test
    fun aShareThatDoesntFitGoesToDaysWithRoomLeft() {
        // Day 0: 1800 over, spread 4 -> days 1-4 at 1550. Day 1 then eats 400 over its 1550.
        val r = run(mapOf(0 to 3800.0, 1 to 1950.0), BalanceSettings(enabled = true, spreadDays = 4, lowestPercent = 75))
        // Days 2-4 only had 50 of room left; day 5 takes the rest.
        for (i in 2..4) assertEquals(1500.0, kcal(r, i), 1e-9, "day $i")
        assertEquals(1750.0, kcal(r, 5), 1e-9)
        assertEquals(0.0, r.day(date(1))!!.unplaced, 1e-9)
    }

    @Test
    fun fastDaysTakeNoShare() {
        val r = run(mapOf(0 to 2600.0), BalanceSettings(enabled = true, spreadDays = 4), base = { if (it == 2) 0.0 else 2000.0 })
        assertEquals(0.0, kcal(r, 2), 1e-9)
        for (i in listOf(1, 3, 4)) assertEquals(1800.0, kcal(r, i), 1e-9, "day $i")
    }

    @Test
    fun aSpreadOfFourIsSteeperThanFourteen() {
        val four = run(mapOf(0 to 2700.0), BalanceSettings(enabled = true, spreadDays = 4))
        val fourteen = run(mapOf(0 to 2700.0), BalanceSettings(enabled = true, spreadDays = 14))
        for (i in 1..4) assertEquals(1825.0, kcal(four, i), 1e-9)
        assertEquals(2000.0, kcal(four, 5), 1e-9)
        for (i in 1..14) assertEquals(1950.0, kcal(fourteen, i), 1e-9)
        assertEquals(2000.0, kcal(fourteen, 15), 1e-9)
        // Out-of-range spreads read as the nearest allowed one.
        assertEquals(4, BalanceSettings(spreadDays = 1).spread)
        assertEquals(14, BalanceSettings(spreadDays = 30).spread)
        assertEquals(0.8, BalanceSettings(lowestPercent = 95).lowest, 1e-9)
    }

    @Test
    fun turnedOffEveryDayKeepsItsTargetButDifferencesAreStillKnown() {
        val r = run(mapOf(0 to 2700.0), BalanceSettings(enabled = false))
        assertTrue(r.days.all { it.kcal == it.baseKcal })
        assertEquals(700.0, r.day(date(0))!!.difference!!, 1e-9)
        assertEquals(1.0, r.factor(date(1)))
        assertNull(r.ahead)
    }

    @Test
    fun aDayWithNothingRecordedIsNotAShortfall() {
        val r = run(emptyMap())
        assertTrue(r.days.all { it.kcal == 2000.0 && it.difference == null })
        assertNull(r.ahead)
    }

    @Test
    fun smallDifferencesAreLeftAlone() {
        val r = run(mapOf(0 to 2020.0))
        assertTrue(r.days.all { it.kcal == 2000.0 })
    }

    @Test
    fun todayAndLaterDaysAreNeverCounted() {
        val r = run(mapOf(20 to 5000.0, 25 to 5000.0))
        assertTrue(r.days.all { it.kcal == 2000.0 })
        assertNull(r.day(date(20))!!.difference)
    }

    @Test
    fun aheadSaysHowMuchAndForHowLong() {
        // Yesterday 600 over, spread 4: today and the next 3 days at -150.
        val r = run(mapOf(19 to 2600.0), BalanceSettings(enabled = true, spreadDays = 4))
        val ahead = r.ahead!!
        assertEquals(4, ahead.days)
        assertEquals(-150.0, ahead.kcalPerDay, 1e-9)
        assertEquals("−150 kcal a day for 4 days", ahead.text())
        assertEquals(0.925, r.factor(date(20)), 1e-9)
        // Four days ago: only today is left.
        val older = run(mapOf(16 to 2600.0), BalanceSettings(enabled = true, spreadDays = 4))
        assertEquals(1, older.ahead!!.days)
        assertEquals("−150 kcal for 1 day", older.ahead!!.text())
        assertEquals("+80 kcal a day for 2 days", BalanceResult.Ahead(80.0, 2, date(20)).text())
    }

    @Test
    fun runningOverNeedsMostOfTwoWeeksRecordedAndWellOver() {
        val over = (6..19).filter { it % 2 == 0 || it > 15 }.associateWith { 2400.0 }
        assertTrue(over.size >= Balancing.OVER_MIN_DAYS)
        assertTrue(run(over, BalanceSettings(enabled = false)).runningOver)
        // With balancing on, the lowered targets don't hide it: it's measured against the normal target.
        assertTrue(run(over).runningOver)
        // Too few recorded days.
        assertFalse(run((15..19).associateWith { 2600.0 }, BalanceSettings(enabled = false)).runningOver)
        // A little over isn't running over.
        assertFalse(run((6..19).associateWith { 2100.0 }, BalanceSettings(enabled = false)).runningOver)
        // One big day evened out by eating the lowered targets isn't either.
        assertFalse(run(mapOf(10 to 4000.0), eatTarget = true).runningOver)
    }
}

/** Balancing worked out from a household's records. People, meals and drinks are invented. */
class BalancingRecordsTest {
    private val today = "2026-10-22"
    private val yesterday = "2026-10-21"
    private val sam = Person("sam", "Sam", kcalOverride = 2000.0, balancing = BalanceSettings(enabled = true))
    private val alex = Person("alex", "Alex", kcalOverride = 2400.0)
    private val household = Household(people = listOf(sam, alex))
    private val recipes = listOf(Fixtures.bowl).associateBy { it.id }

    private fun balance(
        plan: List<PlanEntry>,
        eaten: List<EatenMark> = emptyList(),
        drinks: List<PlannedDrink> = emptyList(),
        counts: List<DrinkCount> = emptyList(),
        h: Household = household,
        person: String = "sam",
    ) = Balancing.forPerson(person, today, h, plan, eaten, drinks, counts, emptyList(), recipes::get, Fixtures.catalog)!!

    private val dinnerShare = PlanCalculator(household, recipes::get, Fixtures.catalog).targetFor("sam", yesterday, "dinner")!!.kcal

    @Test
    fun anOutsideMealOverItsShareLowersTheComingWeek() {
        val burger = PlanEntry("y-dinner", yesterday, "dinner", MealSource.External("Test Diner burger", Nutrients(kcal = 1300.0)), listOf(Attendee("sam")))
        val r = balance(listOf(burger))
        val over = 1300.0 - dinnerShare
        assertEquals(over, r.day(yesterday)!!.difference!!, 1e-6)
        assertEquals(2000.0 - over / 7, r.day(today)!!.kcal, 1e-6)
        assertEquals(7, r.ahead!!.days)
    }

    @Test
    fun drinksWithACountAddTheirCalories() {
        val cider = PlannedDrink("$yesterday:dinner:drink:cider", yesterday, "dinner", DrinkPairing("Test Cider", alcoholic = true, kcal = 175.0), listOf("sam"))
        val r = balance(emptyList(), drinks = listOf(cider), counts = listOf(DrinkCount(cider.id, "sam", 2.0)))
        assertEquals(350.0, r.day(yesterday)!!.difference!!, 1e-6)
        assertEquals(1950.0, r.day(today)!!.kcal, 1e-6)
    }

    @Test
    fun plannedMealsNobodyMarkedCountAsPlanned() {
        val lunch = PlanEntry("y-lunch", yesterday, "lunch", MealSource.FromRecipe("bowl"), listOf(Attendee("sam", servings = 2.0)))
        val r = balance(listOf(lunch))
        assertNull(r.day(yesterday)!!.difference)
        assertNull(r.ahead)
    }

    @Test
    fun extraServingsMarkedEatenCountAsOver() {
        val lunch = PlanEntry("y-lunch", yesterday, "lunch", MealSource.FromRecipe("bowl"), listOf(Attendee("sam", servings = 1.5)))
        val r = balance(listOf(lunch), eaten = listOf(EatenMark(lunch.id, "sam", yesterday)))
        val portion = PlanCalculator(household, recipes::get, Fixtures.catalog).portions(lunch)!!.portions.first().solution
        val half = portion.rounded(servings = 1.5).nutrients.kcal - portion.rounded().nutrients.kcal
        assertEquals(half, r.day(yesterday)!!.difference!!, 1.0)
        assertTrue(r.day(today)!!.kcal < 2000.0)
        // Eating the plain portion is on target.
        val plain = balance(listOf(lunch.copy(attendees = listOf(Attendee("sam")))), eaten = listOf(EatenMark(lunch.id, "sam", yesterday)))
        assertEquals(0.0, plain.day(yesterday)!!.difference!!, 1e-9)
    }

    @Test
    fun aSkippedMealIsAShortfall() {
        val skipped = PlanEntry("y-lunch", yesterday, "lunch", MealSource.Skip, listOf(Attendee("sam")))
        val r = balance(listOf(skipped))
        assertTrue(r.day(yesterday)!!.difference!! < -500)
        assertTrue(r.day(today)!!.kcal > 2000.0)
    }

    @Test
    fun aPersonWithItOffKeepsTheirTargetsButCanPreviewIt() {
        val burger = PlanEntry("y-dinner", yesterday, "dinner", MealSource.External("Test Diner burger", Nutrients(kcal = 1300.0)), listOf(Attendee("alex")))
        val off = balance(listOf(burger), person = "alex")
        assertEquals(1.0, off.factor(today))
        assertNull(off.ahead)
        val preview = Balancing.forPerson("alex", today, household, listOf(burger), emptyList(), emptyList(), emptyList(), emptyList(), recipes::get, Fixtures.catalog,
            settings = alex.balancing.copy(enabled = true))!!
        assertTrue(preview.ahead!!.kcalPerDay < 0)
    }

    @Test
    fun aFastDayTemplateIsNeitherAShortfallNorAShare() {
        val h = household.copy(schedules = mapOf("sam" to Schedule(byDate = mapOf(yesterday to DayTemplate.FAST.id, today to DayTemplate.FAST.id))))
        val burger = PlanEntry("d-dinner", "2026-10-20", "dinner", MealSource.External("Test Diner burger", Nutrients(kcal = 1300.0)), listOf(Attendee("sam")))
        val r = balance(listOf(burger), h = h)
        assertEquals(0.0, r.day(yesterday)!!.kcal)
        assertEquals(0.0, r.day(today)!!.kcal)
        assertTrue(r.day("2026-10-23")!!.kcal < 2000.0)
    }

    @Test
    fun balancedPortionsChangeButShoppingAndBatchesDoNot() {
        val burger = PlanEntry("y-dinner", yesterday, "dinner", MealSource.External("Test Diner burger", Nutrients(kcal = 1600.0)), listOf(Attendee("sam")))
        val tonight = PlanEntry("t-dinner", today, "dinner", MealSource.FromRecipe("bowl"), listOf(Attendee("sam"), Attendee("alex")))
        val r = balance(listOf(burger, tonight))
        val plain = PlanCalculator(household, recipes::get, Fixtures.catalog)
        val balanced = Balancing.calculator(household, recipes::get, Fixtures.catalog, mapOf("sam" to r))
        fun kcal(c: PlanCalculator, who: String) = c.portions(tonight)!!.portions.first { it.attendee.personId == who }.rounded().nutrients.kcal
        assertTrue(kcal(balanced, "sam") < kcal(plain, "sam") - 20)
        assertEquals(kcal(plain, "alex"), kcal(balanced, "alex"), 1e-9, "Alex doesn't balance")
        // What's bought and cooked comes from the plain calculator, so the batch is the same.
        val demand = plain.demands(listOf(tonight)).sumOf { it.quantity?.amount ?: 0.0 }
        assertEquals(demand, PlanCalculator(household, recipes::get, Fixtures.catalog).demands(listOf(tonight)).sumOf { it.quantity?.amount ?: 0.0 }, 1e-9)
    }

    @Test
    fun aSmallerServingFromABoxLeavesTheRestAsLeftovers() {
        val box = InventoryItem("leftover-bowl-sam", "Test Chicken Rice Bowl", quantity = Quantity(2.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, recipeId = "bowl", personId = "sam")
        val meal = PlanEntry("t-lunch", today, "lunch", MealSource.FromRecipe("bowl"), listOf(Attendee("sam")), cookedOn = "2026-10-19")
        val s = Snapshot(BatchWiseDocument(recipes = listOf(Fixtures.bowl)), HouseholdData(household, listOf(meal), listOf(box)))
        val changes = Leftovers.eatenChanges(meal, "sam", true, s, share = 0.85)
        val adjust = changes.filterIsInstance<Change.AdjustInventory>().single()
        assertEquals(-0.85, adjust.by, 1e-9)
        // A bigger serving goes on to the next container when this one runs out.
        val last = box.copy(quantity = Quantity(0.15, MeasureUnit.ITEM))
        val other = box.copy(id = "leftover-bowl-sam-2", quantity = Quantity(1.0, MeasureUnit.ITEM), added = "2026-10-20")
        val s2 = Snapshot(BatchWiseDocument(recipes = listOf(Fixtures.bowl)), HouseholdData(household, listOf(meal), listOf(last, other)))
        val two = Leftovers.eatenChanges(meal, "sam", true, s2, share = 1.1)
        assertTrue(two.any { it is Change.DeleteInventoryItem && it.id == last.id })
        assertEquals(-0.95, two.filterIsInstance<Change.AdjustInventory>().single { it.id == other.id }.by, 1e-9)
        // At full share nothing changes from before.
        assertEquals(-1.0, Leftovers.eatenChanges(meal, "sam", true, s).filterIsInstance<Change.AdjustInventory>().single().by, 1e-9)
    }

    @Test
    fun balancingSettingsStayOutOfThePersonJsonUntilSet() {
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        assertFalse("balancing" in json.encodeToString(Person.serializer(), alex))
        val back = json.decodeFromString(Person.serializer(), json.encodeToString(Person.serializer(), sam.copy(balancing = BalanceSettings(true, 10, 50))))
        assertEquals(BalanceSettings(true, 10, 50), back.balancing)
    }
}
