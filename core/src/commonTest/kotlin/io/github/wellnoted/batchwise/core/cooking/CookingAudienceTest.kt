package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CookingAudienceTest {
    private val household = Household(
        people = listOf(Person("t", "Thomas", kcalOverride = 2000.0), Person("s", "Sam", kcalOverride = 2000.0), Person("a", "Alex", kcalOverride = 2000.0), Person("g", "Guest", kcalOverride = 2000.0, kind = PersonKind.GUEST)),
    )
    private val today = "2026-10-30"

    private fun entry(id: String, date: String, recipe: String, vararg who: Attendee) =
        PlanEntry(id, date, "dinner", MealSource.FromRecipe(recipe), who.toList())

    private fun a(id: String) = Attendee(id)

    @Test
    fun notPlannedMeansNoAudience() {
        assertNull(CookingAudience.choose("pizza", emptyList(), today, household))
        assertNull(CookingAudience.choose("pizza", listOf(entry("e", today, "soup", a("t"))), today, household))
    }

    @Test
    fun oneAttendeeIsThatPersonsPortion() {
        val e = entry("e", today, "pizza", a("s"))
        val c = CookingAudience.choose("pizza", listOf(e), today, household)!!
        assertEquals("Sam's portion", c.label)
        assertEquals(listOf(e), c.entries)
    }

    @Test
    fun severalPeopleAreNamed() {
        val c = CookingAudience.choose("pizza", listOf(entry("e", today, "pizza", a("t"), a("s"), a("a"))), today, household.copy(people = household.people + Person("x", "Zed", kcalOverride = 2000.0)))!!
        assertEquals("Thomas, Sam and Alex", c.label)
        assertEquals("Thomas and Sam", CookingAudience.choose("pizza", listOf(entry("e", today, "pizza", a("t"), a("s"))), today, household)!!.label)
    }

    @Test
    fun theWholeHouseholdIsEveryoneWhateverGuestsThereAre() {
        val c = CookingAudience.choose("pizza", listOf(entry("e", today, "pizza", a("t"), a("s"), a("a"))), today, household)!!
        assertEquals("everyone", c.label)
    }

    @Test
    fun onePersonWithSeveralPortionsIsCountedInPortions() {
        val c = CookingAudience.choose("pizza", listOf(entry("e", today, "pizza", a("t"), a("t"))), today, household)!!
        assertEquals("2 portions", c.label)
    }

    @Test
    fun aMealOnAnotherDayIsUsedOnlyWhenNothingIsPlannedToday() {
        val later = entry("later", "2026-11-02", "pizza", a("s"))
        val nearer = entry("nearer", "2026-10-31", "pizza", a("t"), a("s"))
        val past = entry("past", "2026-10-01", "pizza", a("a"))
        val todays = entry("today", today, "pizza", a("a"))
        assertEquals("Thomas and Sam", CookingAudience.choose("pizza", listOf(later, nearer, past), today, household)!!.label)
        assertEquals(listOf(todays), CookingAudience.choose("pizza", listOf(later, nearer, todays), today, household)!!.entries)
        // A meal that was only planned in the past doesn't decide who it's for.
        assertNull(CookingAudience.choose("pizza", listOf(past), today, household))
    }

    @Test
    fun severalMealsOnTheSameDayAreCookedTogether() {
        val lunch = entry("l", today, "pizza", a("t"))
        val dinner = entry("d", today, "pizza", a("s"))
        val c = CookingAudience.choose("pizza", listOf(lunch, dinner), today, household)!!
        assertEquals(listOf(lunch, dinner), c.entries)
        assertEquals("Thomas and Sam", c.label)
    }
}
