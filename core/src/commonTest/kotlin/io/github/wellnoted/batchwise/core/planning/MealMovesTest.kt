package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.Schedule
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.ande
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.burritoBowls
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.omelette
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.thomas
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.wraps
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.EatenMark
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MealMovesTest {
    // Monday 26 October to Friday 30 October.
    private val mon = "2026-10-26"
    private val tue = "2026-10-27"
    private val wed = "2026-10-28"
    private val thu = "2026-10-29"
    private val fri = "2026-10-30"
    private val sat = "2026-10-31"

    private fun recipe(date: String, occasion: String, recipeId: String, vararg people: String) =
        PlanEntry.ofRecipe(date, occasion, recipeId, people.map { Attendee(it) })

    private fun out(date: String, occasion: String, vararg people: String) =
        PlanEntry(PlanEntry.idFor(date, occasion, people.toList()), date, occasion, MealSource.External("Lunch with Sam"), people.map { Attendee(it) })

    private fun state(plan: List<PlanEntry>, inventory: List<InventoryItem> = emptyList(), eaten: List<EatenMark> = emptyList()) = Snapshot(
        BatchWiseDocument(recipes = listOf(burritoBowls, omelette, wraps)),
        HouseholdData(Household(people = listOf(thomas, ande)), plan = plan, inventory = inventory, eaten = eaten),
    )

    private fun Snapshot.run(changes: List<Change>) = changes.fold(this) { s, c -> c.apply(s) }

    private fun Snapshot.at(date: String, occasion: String) = data.plan.filter { it.date == date && it.occasionId == occasion }

    private fun Snapshot.undo(changes: List<Change>): Snapshot {
        var state = this
        val inverses = changes.map { c -> c.inverse(state).also { state = c.apply(state) } }
        return inverses.asReversed().flatten().fold(state) { s, c -> c.apply(s) }
    }

    @Test
    fun aSwappedMealMovesToTheNextFreeSlotOfTheSameOccasion() {
        val s = state(
            listOf(
                recipe(mon, "lunch", "bowls", "thomas"), recipe(tue, "lunch", "bowls", "thomas"),
                recipe(wed, "lunch", "omelette", "thomas"), recipe(fri, "lunch", "wraps", "thomas"),
            ),
        )
        val p = MealMoves.place(s, listOf(out(mon, "lunch", "thomas")), today = mon)
        val after = s.run(p.changes)

        val moved = p.moved.single()
        assertEquals(thu, moved.to.date)
        assertEquals("lunch", moved.to.occasionId)
        assertEquals(PlanEntry.idFor(thu, "lunch", listOf("thomas")), moved.to.id)
        assertEquals(MealSource.FromRecipe("bowls"), after.at(thu, "lunch").single().source)
        assertTrue(after.at(mon, "lunch").single().source is MealSource.External)
        assertEquals(5, after.data.plan.size)
        assertNull(moved.useBy)

        // One undo puts the meal back and takes the meal out away.
        assertEquals(s, s.undo(p.changes))
    }

    @Test
    fun withNoFreeSlotOfTheSameOccasionItTakesTheNextFreeLunchOrDinner() {
        val s = state(
            listOf(
                recipe(mon, "lunch", "bowls", "thomas"), recipe(mon, "dinner", "wraps", "thomas"),
                recipe(tue, "lunch", "omelette", "thomas"), recipe(tue, "dinner", "wraps", "thomas"),
                recipe(wed, "lunch", "omelette", "thomas"),
            ),
        )
        val moved = MealMoves.place(s, listOf(out(mon, "lunch", "thomas")), today = mon).moved.single()
        assertEquals(wed to "dinner", moved.to.date to moved.to.occasionId)

        // A dinner swapped out doesn't go back to that day's lunch.
        val dinners = state(listOf(recipe(mon, "dinner", "bowls", "thomas"), recipe(tue, "dinner", "wraps", "thomas"), recipe(tue, "lunch", "wraps", "thomas")))
        val d = MealMoves.place(dinners, listOf(out(mon, "dinner", "thomas")), today = mon).moved.single()
        assertEquals(wed to "dinner", d.to.date to d.to.occasionId)
    }

    @Test
    fun withTheWholePlanFullItGoesJustAfterTheLastDay() {
        val s = state(
            listOf(
                recipe(mon, "lunch", "bowls", "thomas"), recipe(mon, "dinner", "wraps", "thomas"),
                recipe(tue, "lunch", "omelette", "thomas"), recipe(tue, "dinner", "wraps", "thomas"),
            ),
        )
        val moved = MealMoves.place(s, listOf(out(mon, "lunch", "thomas")), today = mon).moved.single()
        assertEquals(wed to "lunch", moved.to.date to moved.to.occasionId)

        // Swapping the last day's meal: the day after it.
        val last = MealMoves.place(s, listOf(out(tue, "dinner", "thomas")), today = mon).moved.single()
        assertEquals(wed to "dinner", last.to.date to last.to.occasionId)
    }

    @Test
    fun aCookedMealKeepsItsCookDateAndContainersAndSaysWhenItsPastItsUseBy() {
        val cooked = recipe(mon, "lunch", "bowls", "thomas").copy(cookedOn = "2026-10-25")
        val box = InventoryItem("box", "Test bean burrito bowls", quantity = Quantity(2.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, recipeId = "bowls", added = "2026-10-25", personId = "thomas")
        val s = state(
            listOf(cooked, recipe(tue, "lunch", "omelette", "thomas"), recipe(wed, "lunch", "omelette", "thomas"), recipe(fri, "lunch", "wraps", "thomas")),
            listOf(box),
        )
        val p = MealMoves.place(s, listOf(out(mon, "lunch", "thomas")), today = mon)
        val after = s.run(p.changes)
        val moved = p.moved.single()

        assertEquals(thu, moved.to.date)
        assertEquals("2026-10-25", after.at(thu, "lunch").single().cookedOn)
        assertEquals(listOf(box), after.data.inventory)
        // Three days in the fridge from Sunday: Wednesday, the day before it's now eaten. It moves anyway.
        assertEquals("2026-10-28", moved.useBy)

        // Within its days, nothing to say. With nothing else planned, that's dinner the same day.
        val soon = MealMoves.place(state(listOf(cooked), listOf(box)), listOf(out(mon, "lunch", "thomas")), today = mon).moved.single()
        assertEquals(mon to "dinner", soon.to.date to soon.to.occasionId)
        assertNull(soon.useBy)
    }

    @Test
    fun anotherRecipeInTheSlotPushesTheMealOnAndOnlyForThePeopleItReplaces() {
        val shared = recipe(mon, "lunch", "bowls", "ande", "thomas")
        val s = state(listOf(shared, recipe(mon, "dinner", "wraps", "ande", "thomas"), recipe(tue, "lunch", "omelette", "thomas")))

        // Thomas goes out; Ande still has the bowls on Monday, and Thomas's bowl moves.
        val p = MealMoves.place(s, listOf(out(mon, "lunch", "thomas")), today = mon)
        val after = s.run(p.changes)
        assertEquals(listOf("ande"), after.at(mon, "lunch").single { it.source is MealSource.FromRecipe }.attendees.map { it.personId })
        // Monday's dinner and Tuesday's lunch are taken: Tuesday's dinner.
        assertEquals(Triple(tue, "dinner", listOf("thomas")), p.moved.single().to.let { Triple(it.date, it.occasionId, it.attendees.map { a -> a.personId }) })
        assertEquals(s, s.undo(p.changes))

        // A swap on the phone names the meal it replaces: another recipe takes it, at any people.
        val swap = MealMoves.place(s, listOf(recipe(mon, "lunch", "wraps", "thomas")), today = mon, replacing = shared.id)
        val swapped = s.run(swap.changes)
        assertEquals(listOf("wraps"), swapped.at(mon, "lunch").map { (it.source as MealSource.FromRecipe).recipeId })
        assertEquals(listOf("ande", "thomas"), swap.moved.single().to.attendees.map { it.personId })
        assertEquals(tue to "dinner", swap.moved.single().to.let { it.date to it.occasionId })
    }

    @Test
    fun pastEatenAndSameRecipeMealsAreReplacedNotMoved() {
        val monday = recipe(mon, "lunch", "bowls", "thomas")
        val plan = listOf(monday, recipe(fri, "lunch", "wraps", "thomas"))

        // Past.
        val past = MealMoves.place(state(plan), listOf(out(mon, "lunch", "thomas")), today = tue)
        assertTrue(past.moved.isEmpty())
        assertEquals(2, state(plan).run(past.changes).data.plan.size)

        // Eaten.
        val ate = state(plan, eaten = listOf(EatenMark(monday.id, "thomas", mon)))
        assertTrue(MealMoves.place(ate, listOf(out(mon, "lunch", "thomas")), today = mon).moved.isEmpty())

        // The same recipe planned again (a meal edited, or moved to another day) isn't a swap.
        val edit = MealMoves.place(state(plan), listOf(recipe(wed, "lunch", "bowls", "thomas")), today = mon, replacing = monday.id)
        assertTrue(edit.moved.isEmpty())
        assertEquals(listOf(wed, fri), state(plan).run(edit.changes).data.plan.map { it.date }.sorted())

        // A meal out or a skipped meal in its slot isn't moved either.
        val outside = state(listOf(out(mon, "lunch", "thomas"), recipe(fri, "lunch", "wraps", "thomas")))
        assertTrue(MealMoves.place(outside, listOf(recipe(mon, "lunch", "omelette", "thomas")), today = mon).moved.isEmpty())
    }

    @Test
    fun twoMealsPushedOutDontLandInTheSameSlotAndOccasionsOutsideSomeonesDayAreSkipped() {
        val s = state(
            listOf(recipe(mon, "lunch", "bowls", "thomas"), recipe(tue, "lunch", "omelette", "thomas"), recipe(sat, "dinner", "wraps", "thomas")),
        )
        val p = MealMoves.place(s, listOf(out(mon, "lunch", "thomas"), out(tue, "lunch", "thomas")), today = mon)
        assertEquals(listOf(wed, thu), p.moved.map { it.to.date })

        // Thomas has one meal a day on Wednesday, so there's no lunch to put it in: Wednesday is passed over.
        val omad = s.copy(data = s.data.copy(household = s.data.household.copy(schedules = mapOf("thomas" to Schedule(byDate = mapOf(wed to "omad"))))))
        assertEquals(thu, MealMoves.place(omad, listOf(out(mon, "lunch", "thomas")), today = mon).moved.single().to.date)
    }
}
