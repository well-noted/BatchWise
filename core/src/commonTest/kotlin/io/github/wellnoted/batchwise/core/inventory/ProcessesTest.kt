package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Things being made: the model, the templates, the changes and the attention list. Batches and names are invented. */
class ProcessesTest {
    private val day0 = "2026-10-01"
    private fun day(n: Int) = io.github.wellnoted.batchwise.core.household.IsoDates.plusDays(day0, n)

    private val kombucha = Processes.start(ProcessTemplates.KOMBUCHA, "kb1", "Ginger kombucha", day0, Quantity(1.0, MeasureUnit.ITEM), vessel = "3 L jar")
    private val kraut = Processes.start(ProcessSpec(template = "sauerkraut"), "kr1", "", day0, vessel = "1 L crock")
    private val starter = Processes.start(ProcessTemplates.SOURDOUGH_STARTER, "st1", "Rye starter", day0)
    private val cabbage = InventoryItem("cabbage", "Cabbage", "food:cabbage", Quantity(1.0, MeasureUnit.ITEM), StorageLocation.FRIDGE, added = day0)

    private val json = Json { classDiscriminator = "kind"; encodeDefaults = true; explicitNulls = false }

    private fun Snapshot.item(id: String) = data.inventory.first { it.id == id }
    private fun snapshot(vararg items: InventoryItem) = Snapshot(data = HouseholdData(inventory = items.toList()))

    @Test
    fun startingMakesAnItemAtItsFirstStage() {
        val p = kombucha.process!!
        assertEquals("kombucha", p.kind)
        assertEquals("kombucha", p.templateId)
        assertEquals("First ferment", p.current.name)
        assertEquals(StorageLocation.OTHER, kombucha.location) // the counter
        assertEquals(day0, kombucha.added)
        assertEquals("3 L jar", p.vessel)
        // Tasting starts at a week.
        assertEquals(ProcessNext(ProcessStep.CHECK, p.current.check!!, day(7)), p.next)
        assertTrue(kombucha.inProgress)

        assertEquals("Sauerkraut", kraut.name) // named from its kind when no name is given
        assertEquals(120, kraut.process!!.keepDays)
        assertEquals(ProcessStep.CHECK, kraut.process!!.next!!.step)
        assertEquals(day(2), kraut.process!!.next!!.on)

        // A starter is fed daily from the start.
        assertEquals(ProcessNext(ProcessStep.FEED, "Feed it", day(1)), starter.process!!.next)

        // Custom processes need a kind and stages; templates are found by id or kind.
        val sauce = ProcessTemplates.resolve(ProcessSpec("hot sauce", listOf(ProcessStage("Ferment", 7, 21, checkEveryDays = 3))))
        assertNull(sauce.template)
        assertEquals("sourdough-starter", ProcessTemplates.resolve(ProcessSpec(kind = "Sourdough starter")).template)
        assertFailsWith<IllegalArgumentException> { ProcessTemplates.resolve(ProcessSpec(kind = "kimchi")) }
        assertFailsWith<IllegalArgumentException> { ProcessTemplates.resolve(ProcessSpec(template = "nope")) }
        assertFailsWith<IllegalArgumentException> { ProcessStage("Ferment", minDays = 5, maxDays = 3) }
    }

    @Test
    fun aKombuchaBatchFromStartToFinish() {
        var s = snapshot(kombucha)
        // Day 7: tastes sweet, so taste again in two days (the cadence).
        s = Change.LogProcess("kb1", ProcessLogKind.CHECK, day(7), taste = "still sweet", ph = 3.4).apply(s)
        var p = s.item("kb1").process!!
        assertEquals(1, p.log.size)
        assertEquals(3.4, p.log.single().ph)
        assertEquals(day(9), p.next!!.on)
        // "Taste it again tomorrow" overrides the cadence.
        s = Change.LogProcess("kb1", ProcessLogKind.CHECK, day(9), taste = "nearly", nextOn = day(10)).apply(s)
        assertEquals(ProcessNext(ProcessStep.CHECK, p.current.check!!, day(10)), s.item("kb1").process!!.next)

        // Bottled into six bottles on day 10: the second ferment, checked from the next day.
        s = Change.AdvanceProcess("kb1", 1, day(10), Quantity(6.0, MeasureUnit.ITEM)).apply(s)
        val bottled = s.item("kb1")
        p = bottled.process!!
        assertEquals(1, p.stage)
        assertEquals(day(10), p.stageStarted)
        assertEquals(6.0, bottled.quantity!!.amount)
        assertEquals(ProcessLogKind.STAGE, p.log.last().kind)
        assertEquals(day(11), p.next!!.on)
        // Advancing to the stage it's at changes nothing, so a repeat is harmless.
        assertEquals(s, Change.AdvanceProcess("kb1", 1, day(11)).apply(s))

        // Into the fridge on day 12: ordinary stock, dated that day, with an estimated use-by.
        s = Change.FinishProcess("kb1", day(12)).apply(s)
        val done = s.item("kb1")
        assertEquals(StorageLocation.FRIDGE, done.location)
        assertEquals(day(12), done.added)
        assertEquals(day(42), done.expires) // keeps 30 days
        assertTrue(done.expiresEstimated)
        assertEquals(StockLevel.IN_STOCK, done.level)
        assertEquals(day(12), done.process!!.finished)
        assertNull(done.process!!.next)
        assertFalse(done.processActive)
        val useBy = ShelfLife.useBy(done, null)
        assertEquals(day(42), useBy.date)
        assertEquals("estimate", useBy.basis)
        // Finished means finished.
        assertEquals(s, Change.FinishProcess("kb1", day(13), StorageLocation.PANTRY).apply(s))
        assertEquals(s, Change.AdvanceProcess("kb1", 0, day(13)).apply(s))
    }

    @Test
    fun aBatchBeingMadeIsntStockUntilItsFinished() {
        val krautFood = kraut.copy(foodId = "food:sauerkraut")
        val s = snapshot(krautFood, cabbage)
        val catalog = InventoryFixtures.catalog
        assertEquals("in progress", ShelfLife.useBy(krautFood, null).basis)
        assertNull(ShelfLife.useBy(krautFood, null).date)
        assertTrue(InventoryStock.of(listOf(krautFood), catalog).isEmpty())
        assertTrue(InventoryCheck.questions(listOf(krautFood), catalog, today = day(90)).isEmpty())
        val used = Cooking.deduct(listOf(Demand("Sauerkraut", "food:sauerkraut", Quantity(100.0, MeasureUnit.G))), day(3), s.data.inventory, catalog, Household())
        assertTrue(used.changes.isEmpty())
        // Buying sauerkraut doesn't join the homemade batch.
        val bought = Purchases.changes(listOf(Purchase("Sauerkraut", "food:sauerkraut", location = StorageLocation.OTHER)), s.data.inventory, catalog, day(3), { "new" })
        assertTrue(bought.none { it is Change.AdjustInventory })

        val finished = Change.FinishProcess("kr1", day(20), quantity = Quantity(1.0, MeasureUnit.ITEM)).apply(s).item("kr1")
        assertEquals(1, InventoryStock.of(listOf(finished), catalog).size)
        assertEquals(StorageLocation.FRIDGE, finished.location)
    }

    @Test
    fun aStarterIsFedAndKeptGoing() {
        var s = snapshot(starter)
        s = Change.LogProcess("st1", ProcessLogKind.FEED, day(1), notes = "1:1:1").apply(s)
        assertEquals(ProcessNext(ProcessStep.FEED, "Feed it", day(2)), s.item("st1").process!!.next)
        assertTrue(s.item("st1").inProgress) // still establishing

        // Established: kept going on the counter, usable, with no use-by.
        s = Change.AdvanceProcess("st1", 1, day(9)).apply(s)
        val going = s.item("st1")
        assertTrue(going.process!!.ongoing)
        assertFalse(going.inProgress)
        assertTrue(going.processActive)
        assertEquals("ongoing", ShelfLife.useBy(going, null).basis)
        assertEquals(day(10), going.process!!.next!!.on)
        // Into the fridge: fed weekly there.
        s = Change.AdvanceProcess("st1", 2, day(12)).apply(s)
        assertEquals(StorageLocation.FRIDGE, s.item("st1").location)
        assertEquals(day(12), s.item("st1").storedOn)
        assertEquals(day(19), s.item("st1").process!!.next!!.on)
        // And back to the counter for baking.
        s = Change.AdvanceProcess("st1", 1, day(20)).apply(s)
        assertEquals(StorageLocation.OTHER, s.item("st1").location)
        assertEquals(day(21), s.item("st1").process!!.next!!.on)
    }

    @Test
    fun whatNeedsAttention() {
        val pastLongest = Processes.start(ProcessSpec("hot sauce", listOf(ProcessStage("Ferment", 7, 14, action = "Blend and bottle it"))), "hs1", "Hot sauce", day(-20))
        val items = listOf(kombucha, kraut, starter, pastLongest, cabbage)
        assertTrue(Processes.attention(items - pastLongest, day0).isEmpty()) // nothing is due on the day they start
        // Day 1: the starter wants feeding and the hot sauce is long overdue; the kraut is checked from tomorrow, so it shows with a day's look-ahead.
        assertEquals(listOf("hs1", "st1"), Processes.attention(items, day(1)).map { it.itemId })
        assertEquals(setOf("st1", "kr1", "hs1"), Processes.attention(items, day(1), withinDays = 1).map { it.itemId }.toSet())
        // Day 7: the kombucha is ready to taste.
        val seven = Processes.attention(items, day(7))
        val kb = seven.first { it.itemId == "kb1" }
        assertEquals(ProcessStep.CHECK, kb.next!!.step)
        assertEquals(0, kb.overdueDays)
        assertTrue(kb.readyToMoveOn)
        assertEquals("Second ferment", kb.nextStage)
        // The hot sauce is past its longest time: it's to be bottled, and overdue.
        val hs = seven.first { it.itemId == "hs1" }
        assertTrue(hs.pastLongest)
        assertEquals(ProcessStep.FINISH, hs.next!!.step)
        assertEquals("Blend and bottle it", hs.next!!.action)
        assertEquals(20, hs.overdueDays) // ready at day -13
        // Most overdue first; the cabbage isn't being made.
        assertEquals("hs1", seven.first().itemId)
        assertTrue(seven.none { it.itemId == "cabbage" })
        assertEquals(4, Processes.list(items, day(7)).size)
    }

    @Test
    fun processChangesUndoExactlyAndSyncAsWholeItems() {
        val s = snapshot(kombucha, starter, cabbage)
        val all: List<Change> = listOf(
            Change.StartProcess(kraut),
            Change.StartProcess(kombucha.copy(name = "Restarted")),
            Change.LogProcess("kb1", ProcessLogKind.CHECK, day(7), "fine", 3.2, "tart", nextOn = day(8), name = "Ginger kombucha"),
            Change.LogProcess("st1", ProcessLogKind.FEED, day(1)),
            Change.LogProcess("cabbage", ProcessLogKind.NOTE, day(1)), // not a batch: nothing happens
            Change.AdvanceProcess("kb1", 1, day(10), Quantity(6.0, MeasureUnit.ITEM)),
            Change.AdvanceProcess("kb1", 0, day(10)), // already there
            Change.FinishProcess("kb1", day(12), StorageLocation.FRIDGE, itemName = "Kombucha", foodId = "food:kombucha"),
            Change.DiscardProcess("st1", day(3), "mould"),
            Change.DiscardProcess("nope", day(3)),
        )
        for (c in all) {
            val after = c.apply(s)
            assertEquals(s, c.inverse(s).fold(after) { acc, inv -> inv.apply(acc) }, "inverse of ${c.describe()}")
            assertTrue(c.keys(s).all { it.startsWith("inventory:") }, c.describe())
            val records = c.wholeRecords(s)
            assertTrue(records.all { it is Change.UpsertInventoryItem || it is Change.DeleteInventoryItem }, c.describe())
            val once = records.fold(s) { acc, r -> r.apply(acc) }
            assertEquals(after, once, "whole records of ${c.describe()}")
            assertEquals(once, records.fold(once) { acc, r -> r.apply(acc) }, "applying ${c.describe()} twice")
        }
        // As one batch, inverses replayed in reverse.
        var state = s
        val inverses = mutableListOf<List<Change>>()
        for (c in all) {
            inverses += c.inverse(state)
            state = c.apply(state)
        }
        assertEquals(s, inverses.asReversed().flatten().fold(state) { acc, inv -> inv.apply(acc) })
        // Logs, stage moves and finishing merge with other phones' edits; starting and discarding don't.
        assertEquals(listOf(false, true, true, true, false), listOf(all[0], all[2], all[5], all[7], all[8]).map { it.mergeable })
        // Only stage changes write stage lines.
        assertFailsWith<IllegalArgumentException> { Change.LogProcess("kb1", ProcessLogKind.STAGE, day(1)) }
        assertFailsWith<IllegalArgumentException> { Change.StartProcess(cabbage) }
        assertEquals("Discard Starter: mould", Change.DiscardProcess("st1", day(3), "mould", "Starter").describe())
    }

    @Test
    fun itemsChangesAndRecipesSerialize() {
        val changes: List<Change> = listOf(
            Change.StartProcess(kombucha),
            Change.LogProcess("kb1", ProcessLogKind.CHECK, day(7), taste = "sweet"),
            Change.AdvanceProcess("kb1", 1, day(10)),
            Change.FinishProcess("kb1", day(12)),
            Change.DiscardProcess("kb1", day(12), "mould"),
        )
        val text = json.encodeToString(ListSerializer(Change.serializer()), changes)
        assertEquals(changes, json.decodeFromString(ListSerializer(Change.serializer()), text))
        assertTrue(text.contains("\"kind\":\"log_process\""), text)
        assertTrue(text.contains("\"type\":\"CHECK\""), text)

        // Older items have no process, and an older app's JSON reader skips the field.
        val plain = Json { ignoreUnknownKeys = true }
        assertNull(plain.decodeFromString(InventoryItem.serializer(), """{"id":"x","name":"Rice"}""").process)
        assertEquals(kombucha, json.decodeFromString(InventoryItem.serializer(), json.encodeToString(InventoryItem.serializer(), kombucha)))

        // A recipe that starts a process keeps the link light: a template id is enough.
        val recipe = Recipe("kraut", "Test sauerkraut", 1.0, listOf(RecipeIngredient("Cabbage", "food:cabbage", 1.0, MeasureUnit.ITEM)), process = ProcessSpec(template = "sauerkraut"))
        val doc = json.decodeFromString(BatchWiseDocument.serializer(), json.encodeToString(BatchWiseDocument.serializer(), BatchWiseDocument(recipes = listOf(recipe))))
        assertEquals("sauerkraut", doc.recipes.single().process!!.template)
        assertEquals(1, ProcessTemplates.resolve(doc.recipes.single().process!!).stages.size)
    }
}
