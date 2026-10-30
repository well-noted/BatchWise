package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.state.Change
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlanningTest {
    private val mon = "2026-10-19"
    private val sun = "2026-10-25"

    @Test
    fun tappingDaysAddsJoinsAndRemoves() {
        val store = memoryStore()
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 2000.0))))
        store.commit("Plan", listOf(Change.UpsertPlanEntry(Planning.entry(mon, "lunch", "soup", listOf(Attendee("a", 2.0), Attendee("b"))))))
        fun toggle(p: String, d: String) = Planning.toggleDay(store, "soup", "Soup", p, d, mon, sun, "dinner")

        // A new day uses the occasion and servings the recipe already has this week.
        toggle("a", "2026-10-20")
        val tue = store.planEntries("2026-10-20", "2026-10-20").single()
        assertEquals("lunch", tue.occasionId)
        assertEquals(listOf(Attendee("a", 2.0)), tue.attendees)

        // B tapping the same day joins A's entry rather than adding a second one.
        toggle("b", "2026-10-20")
        assertEquals(setOf("a", "b"), store.planEntries("2026-10-20", "2026-10-20").single().attendees.map { it.personId }.toSet())

        // Untapping leaves the other person on the day; untapping the last one removes it.
        toggle("a", mon)
        assertEquals(listOf("b"), store.planEntries(mon, mon).single().attendees.map { it.personId })
        val undo = toggle("b", mon)!!
        assertTrue(store.planEntries(mon, mon).isEmpty())
        store.undo(undo)
        assertEquals(listOf("b"), store.planEntries(mon, mon).single().attendees.map { it.personId })
    }

    @Test
    fun addingADayAddsBesideWhatWasInThatSlot() {
        val store = memoryStore()
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0))))
        store.commit("Plan", listOf(Change.UpsertPlanEntry(Planning.entry(mon, "dinner", "tacos", listOf(Attendee("a"))))))
        Planning.toggleDay(store, "soup", "Soup", "a", mon, mon, sun, "dinner")
        assertEquals(listOf("tacos", "soup"), store.planEntries(mon, mon).map { (it.source as MealSource.FromRecipe).recipeId })
    }
}
