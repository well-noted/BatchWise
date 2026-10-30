package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import kotlin.test.Test
import kotlin.test.assertEquals

class FinishFlowTest {
    private fun entry(id: String, date: String, vararg who: Attendee) =
        PlanEntry(id, date, "dinner", MealSource.FromRecipe("soup"), who.toList())

    private val a = Attendee("a")
    private val b = Attendee("b")

    @Test
    fun oneMealForOnePersonIsEatOrSave() {
        assertEquals(FinishFlow.EAT_OR_SAVE, FinishFlow.forEntries(listOf(entry("e", "2026-10-30", a)), servings = 4.0))
    }

    @Test
    fun severalPeopleIsABatch() {
        assertEquals(FinishFlow.CELEBRATE_AND_WEIGH, FinishFlow.forEntries(listOf(entry("e", "2026-10-30", a, b)), servings = 1.0))
    }

    @Test
    fun severalPortionsForOnePersonIsABatch() {
        assertEquals(FinishFlow.CELEBRATE_AND_WEIGH, FinishFlow.forEntries(listOf(entry("e", "2026-10-30", Attendee("a", servings = 2.0))), servings = 1.0))
        assertEquals(
            FinishFlow.CELEBRATE_AND_WEIGH,
            FinishFlow.forEntries(listOf(entry("e1", "2026-10-30", a), entry("e2", "2026-10-31", a), entry("e3", "2026-11-01", a)), servings = 1.0),
        )
    }

    @Test
    fun aPartPortionIsStillSingle() {
        assertEquals(FinishFlow.EAT_OR_SAVE, FinishFlow.forEntries(listOf(entry("e", "2026-10-30", Attendee("a", servings = 0.75))), servings = 4.0))
    }

    @Test
    fun notPlannedFollowsWhatTheRecipeMakes() {
        assertEquals(FinishFlow.EAT_OR_SAVE, FinishFlow.forEntries(emptyList(), servings = 1.0))
        assertEquals(FinishFlow.CELEBRATE_AND_WEIGH, FinishFlow.forEntries(emptyList(), servings = 4.0))
    }

    @Test
    fun ofCountsPeopleAndPortions() {
        assertEquals(FinishFlow.EAT_OR_SAVE, FinishFlow.of(1, 1.0))
        assertEquals(FinishFlow.CELEBRATE_AND_WEIGH, FinishFlow.of(2, 1.0))
        assertEquals(FinishFlow.CELEBRATE_AND_WEIGH, FinishFlow.of(1, 1.5))
    }
}
