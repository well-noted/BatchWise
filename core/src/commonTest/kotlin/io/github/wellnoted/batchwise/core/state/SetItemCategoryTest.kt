package io.github.wellnoted.batchwise.core.state

import io.github.wellnoted.batchwise.core.household.InventoryItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class SetItemCategoryTest {
    private val rice = InventoryItem("i1", "Rice", foodId = "rice")
    private val beans = InventoryItem("i2", "Beans")
    private val base = listOf(Change.UpsertInventoryItem(rice), Change.UpsertInventoryItem(beans)).fold(Snapshot()) { s, c -> c.apply(s) }
    private val wire = Json { classDiscriminator = "kind" }

    @Test
    fun anItemOrAFoodGetsACategoryAndUndoRestoresIt() {
        val item = Change.SetItemCategory(itemId = "i1", category = "ASIAN")
        val food = Change.SetItemCategory(foodId = "rice", category = "pantry")
        assertEquals(Domain.INVENTORY, item.domain)
        assertEquals(setOf("item-category:item:i1"), item.keys(base), "its own key: a category and a count edit don't conflict")
        val both = food.apply(item.apply(base))
        assertEquals(mapOf("item:i1" to "ASIAN", "food:rice" to "PANTRY"), both.data.itemCategories)
        assertEquals(base.data.inventory, both.data.inventory, "the item itself is untouched")
        assertEquals(base, item.inverse(base).fold(item.apply(base)) { s, inv -> inv.apply(s) })
        val cleared = Change.SetItemCategory(itemId = "i1", category = null)
        assertEquals(mapOf("food:rice" to "PANTRY"), cleared.apply(both).data.itemCategories)
        assertEquals("ASIAN", (cleared.inverse(both).single() as Change.SetItemCategory).category)
        assertEquals(base, cleared.inverse(base).fold(cleared.apply(base)) { s, inv -> inv.apply(s) })
    }

    @Test
    fun exactlyOneTargetAndAKnownCategory() {
        assertFailsWith<IllegalArgumentException> { Change.SetItemCategory(category = "ASIAN") }
        assertFailsWith<IllegalArgumentException> { Change.SetItemCategory(itemId = "i1", foodId = "rice", category = "ASIAN") }
        assertFailsWith<IllegalArgumentException> { Change.SetItemCategory(itemId = "i1", category = "FANCY") }
        assertFailsWith<IllegalArgumentException> {
            wire.decodeFromString(Change.serializer(), """{"kind":"set_item_category","itemId":"i1","category":"FANCY"}""")
        }
    }

    @Test
    fun theChangeRoundTripsOnTheWire() {
        val c: Change = Change.SetItemCategory(foodId = "rice", category = "ASIAN")
        val text = wire.encodeToString(Change.serializer(), c)
        assertTrue(text.contains(""""kind":"set_item_category""""))
        assertEquals(c, wire.decodeFromString(Change.serializer(), text))
    }

    @Test
    fun snapshotsStayReadableBothWays() {
        // No overrides: the field isn't written at all, so an older reader sees exactly what it did before.
        val plain = Json { classDiscriminator = "kind"; encodeDefaults = true }
        assertFalse(plain.encodeToString(HouseholdData.serializer(), base.data).contains("itemCategories"))
        val with = Change.SetItemCategory(itemId = "i1", category = "ASIAN").apply(base).data
        assertEquals(with.itemCategories, plain.decodeFromString(HouseholdData.serializer(), plain.encodeToString(HouseholdData.serializer(), with)).itemCategories)
        // A snapshot from before categories existed decodes with none.
        assertEquals(emptyMap(), plain.decodeFromString(HouseholdData.serializer(), "{}").itemCategories)
    }
}
