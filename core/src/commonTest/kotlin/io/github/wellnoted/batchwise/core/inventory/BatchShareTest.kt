package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.ande
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.beans
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.burritoBowls
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.catalog
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.thomas
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BatchShareTest {
    private val household = Household(people = listOf(thomas, ande))
    private val today = "2026-10-25"
    private val planned = listOf(
        PlanEntry("sun-dinner", "2026-10-25", "dinner", MealSource.FromRecipe(burritoBowls.id), listOf(Attendee("thomas"), Attendee("ande"))),
        PlanEntry("mon-lunch", "2026-10-26", "lunch", MealSource.FromRecipe(burritoBowls.id), listOf(Attendee("thomas"))),
        PlanEntry("tue-lunch", "2026-10-27", "lunch", MealSource.FromRecipe(burritoBowls.id), listOf(Attendee("thomas"), Attendee("ande"))),
    )
    private val stocked = Snapshot(
        library = BatchWiseDocument(recipes = listOf(burritoBowls), foods = emptyList()),
        data = HouseholdData(
            household = household, plan = planned,
            inventory = listOf(
                InventoryItem("beans", "Black beans", beans.id, Quantity(6.0, MeasureUnit.CAN), unitSize = Quantity(425.0, MeasureUnit.G)),
                InventoryItem("rice", "Rice", Fixtures.rice.id, Quantity(3000.0, MeasureUnit.G)),
            ),
        ),
    )
    private val calc = PlanCalculator(household, { id -> if (id == burritoBowls.id) burritoBowls else null }, catalog)

    private fun Snapshot.item(id: String) = data.inventory.firstOrNull { it.id == id }
    private fun apply(s: Snapshot, changes: List<Change>) = changes.fold(s) { acc, c -> c.apply(acc) }

    private fun cookWhole(grams: Double? = null): Snapshot {
        val plan = Cooking.cookEntries(planned.map { it.id }, today, stocked, catalog, grams?.let { mapOf(burritoBowls.id to it) }.orEmpty(), setOf(burritoBowls.id))
        return apply(stocked, plan.changes)
    }

    private fun share(s: Snapshot, entryId: String, person: String): BatchShare? {
        val entry = s.data.plan.first { it.id == entryId }
        val item = BatchShare.itemFor(entry, person, s.data.inventory) ?: return null
        return BatchShare.of(calc.portions(entry)!!, person, item, catalog)
    }

    @Test
    fun aWholeDishIsOneContainerHoldingWhatIsLeftAfterTheFreshMeal() {
        val after = cookWhole(2400.0)
        val box = after.item("leftover-bowls-whole-$today")!!
        assertTrue(box.batch!!.single)
        assertNull(box.personId)
        assertEquals(2400.0, box.batch!!.grams)
        assertTrue(box.batch!!.ingredientGrams!! > 0)
        // Sunday's dinner was eaten out of the pot, so less than all of the batch is in the container.
        assertTrue(box.quantity!!.amount in 0.3..0.95, "left ${box.quantity}")
        assertEquals(1, after.data.inventory.count { it.isLeftover })
    }

    @Test
    fun everyonesPortionsAddUpToTheWholeBatch() {
        val after = cookWhole()
        val whole = after.item("leftover-bowls-whole-$today")!!.copy(quantity = Quantity(1.0, MeasureUnit.ITEM))
        val total = planned.sumOf { e ->
            val ep = calc.portions(e)!!
            e.attendees.sumOf { BatchShare.of(ep, it.personId, whole, catalog)!!.fraction }
        }
        assertTrue(abs(total - 1.0) < 1e-6, "portions sum to $total of the batch")
        // Thomas, who eats more, has the bigger share.
        val ep = calc.portions(planned[2])!!
        assertTrue(BatchShare.of(ep, "thomas", whole, catalog)!!.fraction > BatchShare.of(ep, "ande", whole, catalog)!!.fraction)
    }

    @Test
    fun unweighedBatchesSayPercentOnlyAndWeighedOnesSayGrams() {
        val unweighed = share(cookWhole(), "mon-lunch", "thomas")!!
        assertNull(unweighed.grams)
        assertNull(unweighed.gramsText())
        assertTrue(unweighed.percentText().startsWith("about "))

        val weighed = share(cookWhole(3000.0), "mon-lunch", "thomas")!!
        assertEquals(unweighed.percent, weighed.percent)
        val g = weighed.grams!!
        assertEquals(0.0, g % 5.0, "grams are rounded to 5")
        assertTrue(abs(g - 3000.0 * weighed.fraction) <= 2.5 + 1e-9)
        assertEquals("take about ${g.toInt()} g", weighed.gramsText())
        assertTrue(!weighed.estimated)
    }

    @Test
    fun anEstimatedWeightIsSaidToBeAnEstimate() {
        val s = cookWhole()
        val item = s.item("leftover-bowls-whole-$today")!!
        val marked = apply(s, BatchShare.weighed(item, 2800.0, null, estimated = true))
        val got = share(marked, "mon-lunch", "thomas")!!
        assertTrue(got.estimated)
        assertTrue(got.gramsText()!!.contains("estimate"))
        // A later scale reading replaces the estimate.
        val precise = apply(marked, BatchShare.weighed(marked.item(item.id)!!, 2750.0, null, estimated = false))
        assertTrue(!share(precise, "mon-lunch", "thomas")!!.estimated)
    }

    @Test
    fun eatingTakesTheShareOffSoTheNextPortionAdjusts() {
        val s = cookWhole(3000.0)
        val id = "leftover-bowls-whole-$today"
        val before = s.item(id)!!.quantity!!.amount
        val firstShare = share(s, "mon-lunch", "thomas")!!

        val monday = s.data.plan.first { it.id == "mon-lunch" }
        val ate = apply(s, Leftovers.eatenChanges(monday, "thomas", true, s, catalog))
        val left = ate.item(id)!!.quantity!!.amount
        assertTrue(abs((before - left) - firstShare.fraction) < 0.01, "took ${before - left}, share ${firstShare.fraction}")
        assertTrue(ate.data.eaten.any { it.entryId == "mon-lunch" })

        // What's left is smaller; the whole batch's percent for the next portion is unchanged, and the container's own left drops.
        val next = share(ate, "tue-lunch", "thomas")!!
        assertEquals(share(s, "tue-lunch", "thomas")!!.percent, next.percent)
        assertTrue(next.leftGrams!! < share(s, "tue-lunch", "thomas")!!.leftGrams!!)

        // Unmarking puts the share back.
        val undone = apply(ate, Leftovers.eatenChanges(monday, "thomas", false, ate, catalog))
        assertTrue(abs(undone.item(id)!!.quantity!!.amount - before) < 1e-6)
    }

    @Test
    fun theLastPortionIsTheRestAndFinishesTheContainer() {
        var s = cookWhole(3000.0)
        val id = "leftover-bowls-whole-$today"
        for (e in listOf("mon-lunch" to "thomas", "tue-lunch" to "thomas")) {
            val entry = s.data.plan.first { it.id == e.first }
            s = apply(s, Leftovers.eatenChanges(entry, e.second, true, s, catalog))
        }
        // Ande's Tuesday portion is the last of it.
        val last = share(s, "tue-lunch", "ande")!!
        assertTrue(last.rest || s.item(id) != null)
        val tue = s.data.plan.first { it.id == "tue-lunch" }
        val done = apply(s, Leftovers.eatenChanges(tue, "ande", true, s, catalog))
        assertNull(done.item(id), "the batch is used up")
    }

    @Test
    fun aSingleContainerIsNotOfferedAsFreePortionsToPlan() {
        val s = cookWhole(3000.0)
        assertTrue(Leftovers.free(s, today).isEmpty())
    }

    @Test
    fun boxedPortionsKeepTheBatchSoTheyCanSayTheirShare() {
        val plan = Cooking.cookEntries(planned.map { it.id }, today, stocked, catalog, mapOf(burritoBowls.id to 3000.0))
        val after = apply(stocked, plan.changes)
        val box = after.item("leftover-bowls-thomas-$today")!!
        assertNotNull(box.batch)
        assertTrue(!box.batch!!.single)
        assertEquals(3000.0, box.batch!!.grams)
        val got = share(after, "mon-lunch", "thomas")!!
        assertNotNull(got.grams)
        assertNull(got.leftPercent)
    }

    @Test
    fun weighingWhatIsLeftMovesTheContainerAndValidates() {
        val s = cookWhole(3000.0)
        val item = s.item("leftover-bowls-whole-$today")!!
        val after = apply(s, BatchShare.weighed(item, null, 750.0, estimated = false)).item(item.id)!!
        assertEquals(0.25, after.quantity!!.amount, 1e-6)
        // Needs the total to turn what's left into a share.
        val unweighed = cookWhole().item("leftover-bowls-whole-$today")!!
        assertFailsWith<IllegalArgumentException> { BatchShare.weighed(unweighed, null, 500.0, false) }
        assertFailsWith<IllegalArgumentException> { BatchShare.weighed(item, null, null, false) }
        assertFailsWith<IllegalArgumentException> { BatchShare.weighed(item, -5.0, null, false) }
        assertFailsWith<IllegalArgumentException> { BatchShare.weighed(item, null, 9000.0, false) }
        assertFailsWith<IllegalArgumentException> { BatchShare.weighed(InventoryItem("x", "Rice"), 100.0, null, false) }
    }

    @Test
    fun roundingIsToWholePercentsUnderTenAndFivesAbove() {
        assertEquals(3, BatchShare.roundPercent(0.034))
        assertEquals(35, BatchShare.roundPercent(0.34))
        assertEquals(10, BatchShare.roundPercent(0.099))
        assertEquals(310.0, BatchShare.roundGrams(311.0))
        assertEquals(1240.0, BatchShare.roundGrams(1236.0))
    }
}
