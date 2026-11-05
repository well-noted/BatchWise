package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.cooking.kitchenSetup
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.people.Person
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Day screen shows the highlighted person's meals; a meal shared with others stays and keeps its other attendees. */
class DayPersonFilterTest {
    private fun view(vararg meals: Pair<String, List<String>>) = PlanView(
        Household(people = listOf(Person("t", "Thomas", kcalOverride = 2000.0), Person("a", "Ande", kcalOverride = 2000.0), Person("v", "Victoria", kcalOverride = 2000.0))), "2026-11-05", "2026-11-05",
        meals.map { (id, who) -> EntryView(PlanEntry(id, "2026-11-05", "dinner", MealSource.FromRecipe("r"), who.map { Attendee(it) }), "r", id, null, null, emptyMap(), true) },
        emptyMap(), emptySet(), emptySet(),
    )

    @Test
    fun onlyTheHighlightedPersonsMealsShow() {
        val v = view("alone" to listOf("t"), "together" to listOf("t", "a"), "theirs" to listOf("a"))
        assertEquals(listOf("alone", "together"), v.onFor("2026-11-05", "t").map { it.entry.id })
        assertEquals(listOf("together", "theirs"), v.onFor("2026-11-05", "a").map { it.entry.id })
        assertEquals(emptyList(), v.onFor("2026-11-05", "v"))
        assertEquals(listOf("t", "a"), v.onFor("2026-11-05", "t").last().entry.attendees.map { it.personId }, "the shared meal still lists who else is on it")
        assertEquals(3, v.onFor("2026-11-05", null).size)
    }
}

class PrepOrderTest {
    @Test
    fun theOrderAndTheKitchenAreKeptPerSession() {
        val store = memoryStore()
        assertEquals(emptyList(), PrepOrder.load(store, listOf("b", "a"), "2026-11-03"))
        val shown = listOf("a/0", "b/0", "a/1")
        val order = PrepOrder.move(store, listOf("b", "a"), "2026-11-03", shown, 1, 0)
        assertEquals(listOf("b/0", "a/0", "a/1"), order)
        assertEquals(order, PrepOrder.load(store, listOf("a", "b"), "2026-11-03"), "the same session in any order of its recipes")
        PrepOrder.clear(store, listOf("a", "b"), "2026-11-03")
        assertEquals(emptyList(), PrepOrder.load(store, listOf("a", "b"), "2026-11-03"))
        store.commit("k", listOf(io.github.wellnoted.batchwise.core.state.Change.SetAppliance(io.github.wellnoted.batchwise.core.cooking.ApplianceType.DOUBLE_OVEN, 1)))
        assertEquals(2, store.household()!!.kitchenSetup().ovens)
    }
}
