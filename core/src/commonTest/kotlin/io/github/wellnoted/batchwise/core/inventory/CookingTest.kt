package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.ande
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.beans
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.burritoBowls
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.catalog
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.omelette
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.spinach
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.thomas
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.shopping.RoutingRules
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CookingTest {
    private val household = Household(people = listOf(thomas, ande))
    private val today = "2026-10-25"

    private fun deduct(demands: List<Demand>, vararg items: InventoryItem, h: Household = household) =
        Cooking.deduct(demands, today, items.toList(), catalog, h)

    private fun Snapshot.item(id: String) = data.inventory.firstOrNull { it.id == id }

    private fun apply(changes: List<Change>, items: List<InventoryItem>) =
        changes.fold(Snapshot(data = HouseholdData(inventory = items))) { s, c -> c.apply(s) }

    @Test
    fun wholeUnitsComeOffAndPartOfOneOpensTheNext() {
        val cans = InventoryItem("b", "Black beans", beans.id, Quantity(3.0, MeasureUnit.CAN), unitSize = Quantity(425.0, MeasureUnit.G))
        // 600 g is one can and part of another.
        val d = deduct(listOf(Demand("Black beans", beans.id, Quantity(600.0, MeasureUnit.G))), cans)
        val after = apply(d.changes, listOf(cans)).item("b")!!
        assertEquals(2.0, after.quantity!!.amount)
        assertEquals(StockLevel.OPENED, after.level)
        assertEquals(today, after.opened)
        assertEquals("1 can and opened another", d.lines.single().took)

        // From an opened can: a small amount comes from it and nothing else changes.
        val small = deduct(listOf(Demand("Black beans", beans.id, Quantity(100.0, MeasureUnit.G))), after)
        assertTrue(small.changes.isEmpty())
        assertEquals("from the opened one", small.lines.single().took)

        // More than the opened one holds: it's finished, and the rest are whole again.
        val more = deduct(listOf(Demand("Black beans", beans.id, Quantity(850.0, MeasureUnit.G))), after)
        val left = apply(more.changes, listOf(after)).item("b")!!
        assertEquals(0.0, left.quantity!!.amount)
        assertEquals(StockLevel.OUT, left.level)
    }

    @Test
    fun measuredItemsLoseTheAmountAndShortfallsAreReportedNotTaken() {
        val rice = InventoryItem("r", "Rice", Fixtures.rice.id, Quantity(500.0, MeasureUnit.G))
        val d = deduct(listOf(Demand("Rice", Fixtures.rice.id, Quantity(200.0, MeasureUnit.G))), rice)
        assertEquals(300.0, apply(d.changes, listOf(rice)).item("r")!!.quantity!!.amount)

        val short = deduct(listOf(Demand("Rice", Fixtures.rice.id, Quantity(800.0, MeasureUnit.G))), rice)
        val gone = apply(short.changes, listOf(rice)).item("r")!!
        assertEquals(0.0, gone.quantity!!.amount)
        assertEquals(StockLevel.OUT, gone.level)
        assertTrue(short.lines.single().short)
        assertTrue(short.notes.single().contains("used more than the inventory had"))
    }

    @Test
    fun unknownAmountsOnlyOpenThingsAndUntrackedOnesAreListed() {
        val oil = InventoryItem("o", "Olive oil", Fixtures.oil.id, Quantity(1.0, MeasureUnit.ITEM)) // no size
        val salt = InventoryItem("s", "Salt", Fixtures.salt.id) // not counted
        val d = deduct(
            listOf(
                Demand("Olive oil", Fixtures.oil.id, Quantity(30.0, MeasureUnit.ML)),
                Demand("Salt", Fixtures.salt.id, Quantity(1.0, MeasureUnit.TSP)),
                Demand("Spinach", spinach.id, Quantity(100.0, MeasureUnit.G)),
                Demand("Black pepper", null, null),
            ),
            oil, salt,
        )
        val after = apply(d.changes, listOf(oil, salt))
        assertEquals(StockLevel.OPENED, after.item("o")!!.level)
        assertEquals(1.0, after.item("o")!!.quantity!!.amount)
        assertEquals(StockLevel.OPENED, after.item("s")!!.level)
        assertEquals(listOf(spinach.name), d.notTracked) // pepper is unmeasured, so it isn't asked about

        // Staples kept at home aren't reported as untracked.
        val home = household.copy(routing = RoutingRules("walmart", mapOf(spinach.id to "home")))
        assertTrue(deduct(listOf(Demand("Spinach", spinach.id, Quantity(100.0, MeasureUnit.G))), h = home).notTracked.isEmpty())
    }

    @Test
    fun theOpenedOneGoesFirstThenWhatGoesOffSoonest() {
        val old = InventoryItem("old", "Spinach", spinach.id, Quantity(200.0, MeasureUnit.G), location = StorageLocation.FRIDGE, added = "2026-10-21")
        val fresh = InventoryItem("new", "Spinach", spinach.id, Quantity(200.0, MeasureUnit.G), location = StorageLocation.FRIDGE, added = "2026-10-24")
        val d = deduct(listOf(Demand("Spinach", spinach.id, Quantity(250.0, MeasureUnit.G))), fresh, old)
        val after = apply(d.changes, listOf(fresh, old))
        assertEquals(0.0, after.item("old")!!.quantity!!.amount)
        assertEquals(150.0, after.item("new")!!.quantity!!.amount)
    }

    private val planned = listOf(
        PlanEntry("sun-dinner", "2026-10-25", "dinner", MealSource.FromRecipe(burritoBowls.id), listOf(Attendee("thomas"), Attendee("ande"))),
        PlanEntry("mon-lunch", "2026-10-26", "lunch", MealSource.FromRecipe(burritoBowls.id), listOf(Attendee("thomas"))),
        PlanEntry("tue-lunch", "2026-10-27", "lunch", MealSource.FromRecipe(burritoBowls.id), listOf(Attendee("thomas"), Attendee("ande"))),
        PlanEntry("fri-lunch", "2026-10-30", "lunch", MealSource.FromRecipe(burritoBowls.id), listOf(Attendee("thomas"))),
    )

    private val stocked = Snapshot(
        library = BatchWiseDocument(recipes = listOf(burritoBowls, omelette), foods = emptyList()),
        data = HouseholdData(
            household = household,
            plan = planned,
            inventory = listOf(
                InventoryItem("beans", "Black beans", beans.id, Quantity(6.0, MeasureUnit.CAN), unitSize = Quantity(425.0, MeasureUnit.G)),
                InventoryItem("rice", "Rice", Fixtures.rice.id, Quantity(3000.0, MeasureUnit.G)),
            ),
        ),
    )

    @Test
    fun cookingAPrepSessionUsesIngredientsMarksMealsAndBoxesLeftovers() {
        val plan = Cooking.cookEntries(planned.map { it.id }, today, stocked, catalog, cookedGrams = mapOf(burritoBowls.id to 3000.0))
        val after = plan.changes.fold(stocked) { s, c -> c.apply(s) }

        // Every meal is cooked; the beans and rice came out.
        assertTrue(after.data.plan.all { it.cookedOn == today })
        assertTrue(after.item("beans")!!.quantity!!.amount < 6.0)
        assertTrue(after.item("rice")!!.quantity!!.amount < 3000.0)

        // Sunday's dinner is eaten fresh. Thomas's Monday and Tuesday boxes go in the fridge, Friday's (past three days) in the freezer.
        val fridge = after.item("leftover-bowls-thomas-$today")!!
        assertEquals(2.0, fridge.quantity!!.amount)
        assertEquals(StorageLocation.FRIDGE, fridge.location)
        assertEquals("thomas", fridge.personId)
        assertEquals(burritoBowls.id, fridge.recipeId)
        assertEquals("Test bean burrito bowls (Thomas)", fridge.name)
        val freezer = after.item("leftover-bowls-thomas-$today-freezer")!!
        assertEquals(1.0, freezer.quantity!!.amount)
        assertEquals(StorageLocation.FREEZER, freezer.location)
        assertEquals(1.0, after.item("leftover-bowls-ande-$today")!!.quantity!!.amount)
        assertTrue(plan.notes.any { it.contains("freezer") })
        // The weighed batch is split by each person's portion calories: Thomas's boxes are bigger.
        assertTrue(fridge.portionGrams!! > after.item("leftover-bowls-ande-$today")!!.portionGrams!!)
        // Spinach and oil aren't in the inventory; salt isn't either.
        assertTrue(plan.notTracked.containsAll(listOf(spinach.name, Fixtures.oil.name)))

        // One undo puts everything back.
        var state = stocked
        val inverses = plan.changes.map { c -> c.inverse(state).also { state = c.apply(state) } }
        assertEquals(stocked, inverses.asReversed().flatten().fold(after) { s, c -> c.apply(s) })

        // Cooking the same meals again takes nothing out twice.
        val again = Cooking.cookEntries(planned.map { it.id }, today, after, catalog)
        assertTrue(again.changes.isEmpty())
        assertEquals(planned.size, again.notes.count { it.contains("already cooked") })
    }

    @Test
    fun mealsCookedOnATripTakeNothingFromTheHouseholdsKitchen() {
        val away = stocked.copy(data = stocked.data.copy(household = household.copy(people = listOf(thomas, ande.copy(tripId = "trip-ande")))))
        val tripMeal = PlanEntry("trip-dinner", "2026-10-25", "dinner", MealSource.FromRecipe(burritoBowls.id), listOf(Attendee("ande")), tripId = "trip-ande")
        val s = away.copy(data = away.data.copy(plan = away.data.plan + tripMeal))

        val onTrip = Cooking.cookEntries(listOf("trip-dinner"), today, s, catalog)
        assertTrue(onTrip.changes.none { it is Change.AdjustInventory && it.id in setOf("beans", "rice") || it is Change.UpsertInventoryItem && it.item.id in setOf("beans", "rice") }, "nothing comes off the household's beans and rice")
        assertTrue(onTrip.changes.any { it is Change.SetCooked }, "but the meal is cooked")
        assertTrue(onTrip.notes.any { "trip" in it })

        // At home, the same recipe does take them.
        val home = Cooking.cookEntries(listOf("sun-dinner"), today, s, catalog)
        assertTrue(home.changes.any { it is Change.UpsertInventoryItem && it.item.id == "rice" || it is Change.AdjustInventory && it.id == "rice" })
    }

    @Test
    fun aMealForTheCookDayIsBoxedOnlyWhenAskedTo() {
        // Today's meal is eaten fresh, so nothing is boxed...
        val fresh = Cooking.cookEntries(listOf("sun-dinner"), "2026-10-25", stocked, catalog)
        assertTrue(fresh.leftovers.isEmpty())
        // ...unless the cook is saving it for later.
        val saved = Cooking.cookEntries(listOf("sun-dinner"), "2026-10-25", stocked, catalog, boxToday = true)
        assertEquals(setOf("thomas", "ande"), saved.leftovers.mapNotNull { it.personId }.toSet())
        assertTrue(saved.leftovers.all { it.quantity!!.amount == 1.0 && it.location == StorageLocation.FRIDGE })
    }

    @Test
    fun aRecipeThatDoesntFreezeStaysInTheFridgeWithAWarning() {
        val noFreeze = burritoBowls.copy(storage = burritoBowls.storage.copy(freezable = false))
        val s = stocked.copy(library = stocked.library.copy(recipes = listOf(noFreeze)))
        val plan = Cooking.cookEntries(listOf("fri-lunch"), today, s, catalog)
        assertEquals(StorageLocation.FRIDGE, plan.leftovers.single().location)
        assertTrue(plan.notes.any { it.contains("past its fridge life") })
    }

    @Test
    fun cookingAnUnplannedRecipeCanBoxLeftovers() {
        val eggs = InventoryItem("eggs", "Eggs", Fixtures.egg.id, Quantity(12.0, MeasureUnit.ITEM))
        val s = Snapshot(library = BatchWiseDocument(recipes = listOf(omelette)), data = HouseholdData(household = household, inventory = listOf(eggs)))
        val plan = Cooking.cookRecipe(omelette, servings = 2.0, on = today, s = s, catalog = catalog, leftovers = 1)
        val after = plan.changes.fold(s) { acc, c -> c.apply(acc) }
        assertEquals(6.0, after.item("eggs")!!.quantity!!.amount)
        val box = after.item("leftover-omelette-$today")!!
        assertEquals(1.0, box.quantity!!.amount)
        assertNull(box.personId)
        assertEquals(StorageLocation.FRIDGE, box.location)
    }

    @Test
    fun eatingAMealCookedAheadTakesAContainer() {
        val cooked = Cooking.cookEntries(planned.map { it.id }, today, stocked, catalog).changes.fold(stocked) { s, c -> c.apply(s) }
        val monday = cooked.data.plan.first { it.id == "mon-lunch" }
        assertEquals("leftover-bowls-thomas-$today", Leftovers.containerFor(monday, "thomas", cooked.data.inventory)!!.id)
        // Sunday's dinner was eaten fresh, from no container.
        assertNull(Leftovers.containerFor(cooked.data.plan.first { it.id == "sun-dinner" }, "thomas", cooked.data.inventory))

        val ate = Leftovers.eatenChanges(monday, "thomas", true, cooked)
        assertEquals(2, ate.size)
        val afterMonday = ate.fold(cooked) { s, c -> c.apply(s) }
        assertEquals(1.0, afterMonday.item("leftover-bowls-thomas-$today")!!.quantity!!.amount)
        // Marking it twice does nothing more.
        assertEquals(1, Leftovers.eatenChanges(monday, "thomas", true, afterMonday).size)
        // Unmarking puts the container back.
        val unmarked = Leftovers.eatenChanges(monday, "thomas", false, afterMonday).fold(afterMonday) { s, c -> c.apply(s) }
        assertEquals(2.0, unmarked.item("leftover-bowls-thomas-$today")!!.quantity!!.amount)

        // Ande's only box: eating it removes the item.
        val tuesday = cooked.data.plan.first { it.id == "tue-lunch" }
        val last = Leftovers.eatenChanges(tuesday, "ande", true, cooked).fold(cooked) { s, c -> c.apply(s) }
        assertNull(last.item("leftover-bowls-ande-$today"))
    }

    @Test
    fun eatingARecipeMealNobodyCookedCountsAsMadeThatDay() {
        val sunday = stocked.data.plan.first { it.id == "sun-dinner" }
        val ate = Leftovers.eatenChanges(sunday, "thomas", true, stocked)
        assertEquals(listOf(Change.SetEaten("sun-dinner", "thomas", "2026-10-25"), Change.SetCooked(listOf("sun-dinner"), "2026-10-25")), ate)
        val after = ate.fold(stocked) { s, c -> c.apply(s) }
        assertEquals("2026-10-25", after.data.plan.first { it.id == "sun-dinner" }.cookedOn)
        // Nothing comes out of the inventory: it was made on the spot, not boxed.
        assertEquals(stocked.data.inventory, after.data.inventory)

        // One undo takes back the mark and the cook date.
        var state = stocked
        val inverses = ate.map { c -> c.inverse(state).also { state = c.apply(state) } }
        assertEquals(stocked, inverses.asReversed().flatten().fold(after) { s, c -> c.apply(s) })

        // Unmarking it leaves the cook date.
        val unmarked = Leftovers.eatenChanges(after.data.plan.first { it.id == "sun-dinner" }, "thomas", false, after)
        assertEquals(listOf(Change.SetEaten("sun-dinner", "thomas", "2026-10-25", false)), unmarked)
    }

    @Test
    fun eatingAMealAlreadyCookedKeepsItsCookDate() {
        val cooked = Cooking.cookEntries(planned.map { it.id }, "2026-10-24", stocked, catalog).changes.fold(stocked) { s, c -> c.apply(s) }
        val monday = cooked.data.plan.first { it.id == "mon-lunch" }
        val after = Leftovers.eatenChanges(monday, "thomas", true, cooked).also { cs -> assertTrue(cs.none { it is Change.SetCooked }) }
            .fold(cooked) { s, c -> c.apply(s) }
        assertEquals("2026-10-24", after.data.plan.first { it.id == "mon-lunch" }.cookedOn)
    }

    @Test
    fun eatingAnOutsideMealOrALeftoverOnlyMarksIt() {
        val out = PlanEntry("sat-dinner", "2026-10-31", "dinner", MealSource.External("Friend's place"), listOf(Attendee("thomas")))
        val skipped = PlanEntry("sat-lunch", "2026-10-31", "lunch", MealSource.Skip, listOf(Attendee("thomas")))
        val box = InventoryItem("spare", "Test spinach omelette", recipeId = omelette.id, quantity = Quantity(2.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = today)
        val leftover = PlanEntry("sat-breakfast", "2026-10-31", "breakfast", MealSource.Leftover("spare"), listOf(Attendee("thomas")))
        val s = stocked.copy(data = stocked.data.copy(plan = stocked.data.plan + out + skipped + leftover, inventory = stocked.data.inventory + box))
        assertEquals(listOf(Change.SetEaten(out.id, "thomas", out.date)), Leftovers.eatenChanges(out, "thomas", true, s))
        assertEquals(listOf(Change.SetEaten(skipped.id, "thomas", skipped.date)), Leftovers.eatenChanges(skipped, "thomas", true, s))
        assertTrue(Leftovers.eatenChanges(leftover, "thomas", true, s).none { it is Change.SetCooked })
    }

    @Test
    fun freeContainersAreWhatPlannedMealsDontAlreadyNeed() {
        val cooked = Cooking.cookEntries(planned.map { it.id }, today, stocked, catalog).changes.fold(stocked) { s, c -> c.apply(s) }
        // Every box is spoken for by the meals it was cooked for.
        assertTrue(Leftovers.free(cooked, today).isEmpty())
        // A spare box from another night is free, until a leftover meal is planned from it.
        val spare = InventoryItem("spare", "Test spinach omelette", recipeId = omelette.id, quantity = Quantity(2.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = today)
        val withSpare = cooked.copy(data = cooked.data.copy(inventory = cooked.data.inventory + spare))
        assertEquals(listOf("spare" to 2), Leftovers.free(withSpare, today).map { it.item.id to it.portions })
        val planned = withSpare.copy(data = withSpare.data.copy(plan = withSpare.data.plan +
            PlanEntry("wed-breakfast", "2026-10-28", "breakfast", MealSource.Leftover("spare"), listOf(Attendee("ande")))))
        assertEquals(listOf("spare" to 1), Leftovers.free(planned, today).map { it.item.id to it.portions })
    }
}
