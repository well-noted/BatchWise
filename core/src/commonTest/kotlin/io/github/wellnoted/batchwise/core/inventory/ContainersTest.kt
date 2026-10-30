package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.ande
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.burritoBowls
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.catalog
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.thomas
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContainersTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false; classDiscriminator = "kind" }
    private val household = Household(people = listOf(thomas, ande))
    private val today = "2026-10-25"
    private val r = burritoBowls.id

    private fun box(id: String, n: Int, person: String? = null, grams: Double? = null, loc: StorageLocation = StorageLocation.FRIDGE, added: String = today) =
        InventoryItem(id, "Bowls", recipeId = r, personId = person, quantity = Quantity(n.toDouble(), MeasureUnit.ITEM), location = loc, added = added, portionGrams = grams)

    private fun snap(vararg items: InventoryItem, plan: List<PlanEntry> = emptyList()) = Snapshot(
        library = BatchWiseDocument(recipes = listOf(burritoBowls), foods = emptyList()),
        data = HouseholdData(household = household, plan = plan, inventory = items.toList()),
    )

    private fun apply(s: Snapshot, changes: List<Change>) = changes.fold(s) { acc, c -> c.apply(acc) }
    private fun Snapshot.item(id: String) = data.inventory.firstOrNull { it.id == id }
    private fun portions(s: Snapshot) = s.data.inventory.sumOf { it.quantity?.amount ?: 0.0 }
    private fun grams(s: Snapshot) = s.data.inventory.sumOf { Containers.totalGrams(it) ?: 0.0 }

    @Test
    fun combiningKeepsEachPortionsWeightAndTheSum() {
        val s = snap(box("a", 1, "thomas", 400.0), box("b", 1, "ande", 300.0))
        val after = apply(s, Containers.combine(listOf("a", "b"), s))
        val one = after.data.inventory.single()
        assertEquals("a", one.id)
        assertEquals(2.0, one.quantity!!.amount)
        assertEquals(listOf("thomas" to 400.0, "ande" to 300.0), one.together!!.map { it.personId to it.grams })
        assertNull(one.personId, "two people's portions are anyone's")
        assertEquals(700.0, Containers.totalGrams(one))
        assertEquals(350.0, one.portionGrams)
    }

    @Test
    fun combiningNeedsTheSameRecipeAndPlaceAndWholePortions() {
        val s = snap(box("a", 1), box("b", 1, loc = StorageLocation.FREEZER), box("c", 1).copy(recipeId = "other"), box("d", 1).copy(quantity = Quantity(0.5, MeasureUnit.ITEM)))
        assertTrue(Containers.combineProblem(s.data.inventory.filter { it.id in setOf("a", "b") })!!.contains("different places"))
        assertTrue(Containers.combineProblem(s.data.inventory.filter { it.id in setOf("a", "c") })!!.contains("different recipes"))
        assertTrue(Containers.combineProblem(s.data.inventory.filter { it.id in setOf("a", "d") })!!.contains("part of a portion"))
        assertFailsWith<IllegalArgumentException> { Containers.combine(listOf("a", "b"), s) }
        assertFailsWith<IllegalArgumentException> { Containers.combine(listOf("a"), s) }
    }

    @Test
    fun combiningConservesCountAndWeightAndUndoes() {
        val s = snap(box("a", 2, "thomas", 400.0), box("b", 1, "thomas", 380.0), box("c", 3, "ande", 250.0))
        val changes = Containers.combine(listOf("a", "b", "c"), s)
        val after = apply(s, changes)
        assertEquals(portions(s), portions(after))
        assertEquals(grams(s), grams(after), 1e-9)
        assertEquals(1, after.data.inventory.size)
        // Undo: the inverse changes, in reverse, put the three containers back.
        val back = changes.foldRight(after to s) { c, (cur, _) -> apply(cur, c.inverse(s)) to s }.first
        assertEquals(s.data.inventory.sortedBy { it.id }, back.data.inventory.sortedBy { it.id })
    }

    @Test
    fun plannedLeftoversPointAtTheCombinedContainer() {
        val entry = PlanEntry("e", "2026-10-26", "lunch", MealSource.Leftover("b"), listOf(Attendee("thomas")))
        val s = snap(box("a", 1), box("b", 1), plan = listOf(entry))
        val after = apply(s, Containers.combine(listOf("a", "b"), s))
        assertEquals(MealSource.Leftover("a"), after.data.plan.single().source)
    }

    @Test
    fun splittingMakesSeparatePortionsAndKeepsWhatStays() {
        val s0 = snap(box("a", 1, "thomas", 400.0), box("b", 1, "ande", 300.0), box("c", 1, "ande", 300.0))
        val s = apply(s0, Containers.combine(listOf("a", "b", "c"), s0))
        val one = apply(s, Containers.split("a", 1, s))
        assertEquals(3.0, portions(one))
        assertEquals(grams(s), grams(one), 1e-9)
        val stays = one.item("a")!!
        assertEquals(2.0, stays.quantity!!.amount)
        assertNotNull(stays.together)
        val out = one.data.inventory.single { it.id != "a" }
        assertEquals("thomas", out.personId) // the first portion
        assertNull(out.together)
        assertEquals(400.0, out.portionGrams)

        val all = apply(s, Containers.split("a", null, s))
        assertEquals(3.0, portions(all))
        assertTrue(all.data.inventory.none { it.together != null })
        // Two alike portions of one person share a container item, counted.
        assertEquals(setOf(1.0 to "thomas", 2.0 to "ande"), all.data.inventory.map { it.quantity!!.amount to it.personId }.toSet())
        assertEquals(grams(s), grams(all), 1e-9)
    }

    @Test
    fun splittingTheLastPairLeavesOrdinaryContainersAndUndoes() {
        val s0 = snap(box("a", 1, "thomas", 400.0), box("b", 1, "thomas", 400.0))
        val s = apply(s0, Containers.combine(listOf("a", "b"), s0))
        val changes = Containers.split("a", 1, s)
        val after = apply(s, changes)
        assertTrue(after.data.inventory.none { it.together != null })
        assertEquals(2, after.data.inventory.size)
        val back = changes.foldRight(after) { c, cur -> apply(cur, c.inverse(s)) }
        assertEquals(s.data.inventory, back.data.inventory.filter { it.id == "a" })
        assertFailsWith<IllegalArgumentException> { Containers.split("a", 5, s) }
        assertFailsWith<IllegalArgumentException> { Containers.split("a", 0, s) }
        assertFailsWith<IllegalArgumentException> { Containers.split("nope", 1, s) }
        assertTrue(Containers.splitProblem(box("z", 2))!!.contains("isn't a shared container"))
    }

    @Test
    fun noWeightsMeansEqualPortionsAndNoGrams() {
        val s0 = snap(box("a", 1, "thomas"), box("b", 1, "thomas"))
        val s = apply(s0, Containers.combine(listOf("a", "b"), s0))
        val item = s.item("a")!!
        assertNull(Containers.totalGrams(item))
        assertNull(item.portionGrams)
        val share = Containers.serving(item, "thomas", 1.0)!!
        assertEquals(50, share.percent)
        assertNull(share.grams)
        assertEquals("about 50% of the container", share.percentText())
        assertNull(share.gramsText())
    }

    @Test
    fun saysThePercentAndGramsOfTheContainerToEat() {
        val item = Containers.assemble(box("a", 1), "a", listOf(PackedPortion("thomas", 400.0), PackedPortion("ande", 300.0)))
        val t = Containers.serving(item, "thomas", 1.0)!!
        assertEquals(55, t.percent) // 400 of 700 = 57%, to the nearest 5
        assertEquals(400.0, t.grams)
        assertEquals("about 55% of the container: take about 400 g", t.text())
        // The caller formats grams in the person's unit.
        assertEquals("take about <300>", Containers.serving(item, "ande", 1.0)!!.gramsText { "<${it.toInt()}>" })
        assertEquals(listOf(55, 45), Containers.shares(item).map { it.percent })
        assertEquals(listOf("thomas", "ande"), Containers.shares(item).map { it.personId })
        assertEquals(400.0, Containers.shares(item).first().grams)
    }

    @Test
    fun anEstimatedWeightIsFlagged() {
        val item = Containers.assemble(box("a", 1), "a", listOf(PackedPortion(null, 300.0, estimated = true), PackedPortion(null, 300.0, estimated = true)))
        val s = Containers.serving(item, "thomas", 1.0)!!
        assertTrue(s.estimated)
        assertTrue(s.gramsText()!!.endsWith("(the weight is an estimate)"))
        // Weighing what's in it later replaces the estimate.
        val weighed = (BatchShare.weighed(item, null, 640.0, estimated = false).single() as Change.UpsertInventoryItem).item
        assertEquals(640.0, Containers.totalGrams(weighed))
        assertTrue(weighed.together!!.none { it.estimated })
        assertFailsWith<IllegalArgumentException> { BatchShare.weighed(item, 900.0, null, false) }
    }

    @Test
    fun eatingFromASharedContainerTakesTheEatersPortionAndKeepsTheRestExact() {
        val packed = Containers.assemble(box("a", 1), "a", listOf(PackedPortion("thomas", 400.0), PackedPortion("ande", 300.0)))
        val entry = PlanEntry("mon", "2026-10-26", "lunch", MealSource.FromRecipe(r), listOf(Attendee("ande")), cookedOn = today)
        val s = snap(packed, plan = listOf(entry))
        val ep = io.github.wellnoted.batchwise.core.household.PlanCalculator(household, { if (it == r) burritoBowls else null }, catalog).portions(entry)!!
        val share = BatchShare.of(ep, "ande", BatchShare.itemFor(entry, "ande", s.data.inventory)!!, catalog)!!
        assertTrue(share.container)
        assertEquals(45, share.percent) // 300 of 700 = 43%
        val ate = apply(s, Leftovers.eatenChanges(entry, "ande", true, s, catalog))
        val left = ate.item("a")!!
        // Ande's 300 g portion came out; Thomas's 400 g is what's left, as an ordinary container.
        assertEquals(1.0, left.quantity!!.amount)
        assertNull(left.together)
        assertEquals(400.0, left.portionGrams)
        assertNull(left.personId, "still open to whoever it was open to")
        // Unmarking brings the portion back by count.
        val undone = apply(ate, Leftovers.eatenChanges(entry, "ande", false, ate, catalog))
        assertEquals(2.0, undone.item("a")!!.quantity!!.amount)
    }

    @Test
    fun theLastPortionIsTheRestAndFinishesTheContainer() {
        val packed = Containers.assemble(box("a", 1), "a", listOf(PackedPortion(null, 300.0), PackedPortion(null, 300.0)))
        val one = packed.copy(together = null, quantity = Quantity(1.0, MeasureUnit.ITEM), portionGrams = 300.0)
        assertNull(Containers.serving(one, "thomas", 1.0))
        val last = Containers.afterEating(packed, "thomas", 1.0)
        assertEquals(1.0, last.quantity!!.amount)
        val serving = Containers.serving(packed.copy(quantity = Quantity(1.0, MeasureUnit.ITEM)), "thomas", 1.0)!!
        assertTrue(serving.rest)
        assertEquals("all that's left in the container", serving.percentText())
    }

    @Test
    fun cookingPortionsTogetherBoxesThemInOneContainer() {
        val s = snap()
        val plan = Cooking.cookRecipe(burritoBowls, servings = 4.0, on = today, s = s, catalog = catalog, leftovers = 2, together = true, cookedGrams = 1600.0)
        val box = apply(s, plan.changes).item("leftover-$r-$today-together")!!
        assertEquals(2.0, box.quantity!!.amount)
        assertEquals(listOf(400.0, 400.0), box.together!!.map { it.grams })
        assertEquals(0.25, box.together!!.first().share)
        // A single portion isn't "together".
        val one = Cooking.cookRecipe(burritoBowls, servings = 4.0, on = today, s = s, catalog = catalog, leftovers = 1, together = true)
        assertNull(apply(s, one.changes).data.inventory.single { it.isLeftover }.together)
    }

    @Test
    fun ordinaryContainersAndOldDataDecodeAsBefore() {
        // An inventory as the previous build wrote it: no "together" anywhere.
        val old = """{"inventory":[{"id":"i2","name":"Chili","recipeId":"chili","quantity":{"amount":3.0,"unit":"ITEM"},"location":"FREEZER","portionGrams":420.0,"batch":{"grams":1260.0,"estimated":true}}]}"""
        val item = json.decodeFromString(HouseholdData.serializer(), old).inventory.single()
        assertNull(item.together)
        assertEquals(3, Containers.portionsOf(item).size)
        assertEquals(420.0, Containers.portionsOf(item).first().grams)
        assertTrue(Containers.portionsOf(item).first().estimated)
        // A new container round-trips, and ignores nothing a new build wrote.
        val packed = Containers.assemble(box("a", 1), "a", listOf(PackedPortion("thomas", 400.0), PackedPortion("ande", null, 0.25)))
        val back = json.decodeFromString(InventoryItem.serializer(), json.encodeToString(InventoryItem.serializer(), packed))
        assertEquals(packed, back)
        // A phone that doesn't know the field still reads the rest.
        val plain = json.decodeFromString(InventoryItem.serializer(), json.encodeToString(InventoryItem.serializer(), packed).replace("\"together\"", "\"unknownYet\""))
        assertNull(plain.together)
        assertEquals(2.0, plain.quantity!!.amount)
        // And the change feed carries it in an ordinary upsert.
        val wire = json.encodeToString(Change.serializer(), Change.UpsertInventoryItem(packed))
        assertTrue(wire.contains("upsert_inventory_item"))
        assertEquals(Change.UpsertInventoryItem(packed), json.decodeFromString(Change.serializer(), wire))
    }

    @Test
    fun partOfAPortionKeepsTheCountExactWhenWeightsDiffer() {
        val packed = Containers.assemble(box("a", 1), "a", listOf(PackedPortion(null, 400.0), PackedPortion(null, 300.0)))
        // A balanced half-ish serving leaves a fraction: the container is then no longer a list we can split.
        val part = packed.copy(quantity = Quantity(1.5, MeasureUnit.ITEM))
        assertNotNull(Containers.splitProblem(part))
        assertTrue(abs((Containers.totalGrams(part) ?: 0.0) - 1.5 * 350.0) < 1e-9)
    }
}
