package io.github.wellnoted.batchwise.core.state

import io.github.wellnoted.batchwise.core.household.InventoryItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class InventoryImagesTest {
    private val rice = InventoryItem("i1", "Rice", foodId = "rice")
    private val beans = InventoryItem("i2", "Beans")
    private val base = listOf(Change.UpsertInventoryItem(rice), Change.UpsertInventoryItem(beans)).fold(Snapshot()) { s, c -> c.apply(s) }
    private val wire = Json { classDiscriminator = "kind" }

    @Test
    fun anItemOrAFoodGetsAPhotoAndUndoRestoresIt() {
        val item = Change.SetInventoryImage(itemId = "i1", sha256 = A)
        val food = Change.SetInventoryImage(foodId = "rice", sha256 = B)
        assertEquals(Domain.INVENTORY, item.domain)
        assertEquals(setOf("inventory-image:item:i1"), item.keys(base), "its own key: a photo and a count edit don't conflict")
        val both = food.apply(item.apply(base))
        assertEquals(mapOf("item:i1" to A, "food:rice" to B), both.data.inventoryImages)
        assertEquals(base.library, both.library)
        assertEquals(base.data.inventory, both.data.inventory, "the item itself is untouched")
        assertEquals(base, item.inverse(base).fold(item.apply(base)) { s, inv -> inv.apply(s) })
        val cleared = Change.SetInventoryImage(itemId = "i1", sha256 = null)
        assertEquals(mapOf("food:rice" to B), cleared.apply(both).data.inventoryImages)
        assertEquals(A, (cleared.inverse(both).single() as Change.SetInventoryImage).sha256)
    }

    @Test
    fun anItemsOwnPhotoBeatsItsFoods() {
        val images = mapOf("food:rice" to B)
        assertEquals(B, InventoryImages.hashFor(images, rice))
        assertEquals("food", InventoryImages.scopeFor(images, rice))
        assertNull(InventoryImages.hashFor(images, beans))
        val own = images + ("item:i1" to A)
        assertEquals(A, InventoryImages.hashFor(own, rice))
        assertEquals("item", InventoryImages.scopeFor(own, rice))
        assertNull(InventoryImages.scopeFor(emptyMap(), rice))
    }

    @Test
    fun exactlyOneTargetAndAValidHash() {
        assertFailsWith<IllegalArgumentException> { Change.SetInventoryImage(sha256 = A) }
        assertFailsWith<IllegalArgumentException> { Change.SetInventoryImage(itemId = "i1", foodId = "rice", sha256 = A) }
        for (bad in listOf("", "abc", A.uppercase(), A + "0")) {
            assertFailsWith<IllegalArgumentException>(bad) { Change.SetInventoryImage(itemId = "i1", sha256 = bad) }
        }
        assertFailsWith<IllegalArgumentException> {
            wire.decodeFromString(Change.serializer(), """{"kind":"set_inventory_image","itemId":"i1","sha256":"nope"}""")
        }
    }

    @Test
    fun theChangeRoundTripsOnTheWire() {
        val c: Change = Change.SetInventoryImage(foodId = "rice", sha256 = B)
        val text = wire.encodeToString(Change.serializer(), c)
        assertTrue(text.contains(""""kind":"set_inventory_image""""))
        assertEquals(c, wire.decodeFromString(Change.serializer(), text))
    }

    @Test
    fun snapshotsAndPhotoListsStayReadableBothWays() {
        // No photos: the field isn't written at all, so an older reader sees exactly what it did before.
        val plain = Json { classDiscriminator = "kind"; encodeDefaults = true }
        assertFalse(plain.encodeToString(HouseholdData.serializer(), base.data).contains("inventoryImages"))
        val with = Change.SetInventoryImage(itemId = "i1", sha256 = A).apply(base).data
        assertEquals(with.inventoryImages, plain.decodeFromString(HouseholdData.serializer(), plain.encodeToString(HouseholdData.serializer(), with)).inventoryImages)
        // A snapshot or photo list from before inventory photos existed decodes with none.
        assertEquals(emptyMap(), plain.decodeFromString(HouseholdData.serializer(), "{}").inventoryImages)
        assertEquals(emptyMap(), plain.decodeFromString(SyncPhotos.serializer(), """{"seq":3,"recipeImages":{"bowl":"$A"}}""").inventoryImages)
    }

    private companion object {
        val A = "a".repeat(64)
        val B = "0123456789abcdef".repeat(4)
    }
}
