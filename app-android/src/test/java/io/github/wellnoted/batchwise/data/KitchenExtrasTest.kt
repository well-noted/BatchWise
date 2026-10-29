package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.BarcodeProduct
import io.github.wellnoted.batchwise.core.inventory.CheckReason
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.inventory.Readiness
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Barcode add, what can I cook, the check card and "name this". Products and recipes invented for the test. */
class KitchenExtrasTest {
    private val today = "2026-10-26"

    private fun setUp(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0))))
        return store to catalog
    }

    @Test
    fun aScannedProductBecomesAFoodAndTheNextScanJoinsIt() {
        val (store, catalog) = setUp()
        val product = BarcodeProduct("4006381333931", "Oat drink", brand = "Quillo", unitSize = Quantity(1.0, MeasureUnit.L))
        store.commit("Scan", Barcodes.changes(store, catalog, Purchase(product.displayName, barcode = product.barcode), product, today))
        val food = assertNotNull(Barcodes.known(store, product.barcode))
        assertEquals("Quillo Oat drink", food.name)
        assertEquals(food.id, store.inventory().single().foodId)

        // Scanned again later (offline is fine: the food is known now): it joins the same item.
        store.commit("Scan", Barcodes.changes(store, catalog, Purchase(food.name, barcode = product.barcode), null, today))
        assertEquals(2.0, store.inventory().single().quantity!!.amount)
    }

    @Test
    fun whatCanICookPutsReadyFirstAndAlmostAfter() {
        val (store, catalog) = setUp()
        val chicken = RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN)
        store.commit("Recipes", listOf(
            Recipe("plain", "Plain chicken", 2.0, listOf(chicken)),
            Recipe("bowl", "Chicken and rice", 2.0, listOf(chicken, RecipeIngredient("White rice, cooked", "usda:2", 300.0, MeasureUnit.G, role = Role.CARB))),
            Recipe("beans", "Bean thing", 2.0, listOf(
                RecipeIngredient("Black beans", "usda:8", 300.0, MeasureUnit.G), RecipeIngredient("Banana", "usda:7", 2.0, MeasureUnit.ITEM),
                RecipeIngredient("Greek yogurt", "usda:5", 200.0, MeasureUnit.G),
            )),
        ).map { Change.UpsertRecipe(it) })
        store.commit("Kitchen", listOf(Change.UpsertInventoryItem(InventoryItem("c", "Chicken breast", foodId = "usda:1", quantity = Quantity(1000.0, MeasureUnit.G), location = StorageLocation.FRIDGE, added = today))))
        val list = WhatToCook.list(store, catalog, today)
        assertEquals(listOf("plain", "bowl"), list.map { it.recipeId }, "three missing things isn't almost ready")
        assertEquals(Readiness.READY, list[0].readiness)
        assertEquals(listOf("White rice, cooked"), list[1].missing.map { it.name })
    }

    @Test
    fun checkAnswersStopTheQuestion() {
        val (store, catalog) = setUp()
        store.commit("Kitchen", listOf(
            Change.UpsertInventoryItem(InventoryItem("rice", "Rice", quantity = Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.PANTRY, added = "2026-09-01")),
            Change.UpsertInventoryItem(InventoryItem("milk", "Milk", quantity = Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = "2026-10-20", expires = "2026-10-24")),
        ))
        val qs = KitchenCheck.questions(store, catalog, today)
        assertEquals(listOf(CheckReason.PAST_USE_BY, CheckReason.NOT_SEEN), qs.map { it.reason })

        store.commit("Answer", KitchenCheck.changes(qs[0], KitchenCheck.Answer.STILL_GOOD, today))
        store.commit("Answer", KitchenCheck.changes(qs[1], KitchenCheck.Answer.HAVE_IT, today))
        assertTrue(KitchenCheck.questions(store, catalog, today).isEmpty())

        store.commit("Answer", KitchenCheck.changes(qs[0], KitchenCheck.Answer.GONE, today))
        assertEquals(StockLevel.OUT, store.inventory().first { it.id == "milk" }.level)
    }

    @Test
    fun namingAnItemLinksItAndRemembersTheName() {
        val (store, catalog) = setUp()
        store.commit("Kitchen", listOf(Change.UpsertInventoryItem(InventoryItem("z", "Zorp", quantity = Quantity(2.0, MeasureUnit.CAN), location = StorageLocation.PANTRY, added = today))))
        val matching = Matching(store, catalog)
        assertEquals(1, NameThis.count(store))
        assertEquals(listOf("Zorp"), NameThis.linkAndReview(store, matching).map { it.name })

        NameThis.choose(store, catalog, "Zorp", "usda:8")
        assertEquals("usda:8", store.inventory().single().foodId)
        assertEquals("usda:8", store.confirmedMatches()["zorp"])
        assertEquals(0, NameThis.count(store))
    }

    @Test fun aScannedPacksPhotoShowsOnItsCardAndABarcodeWithNoPhotoIsNotAskedAgain() {
        val (store, catalog) = setUp()
        store.commit("Stock", listOf(Change.UpsertInventoryItem(InventoryItem("b", "Zorp beans", quantity = Quantity(1.0, MeasureUnit.CAN), barcode = "0001", added = today))))
        val images = kotlin.io.path.createTempDirectory("photos").toFile()
        java.io.File(images, "products").mkdirs()
        java.io.File(images, "products/0001.jpg").writeBytes(byteArrayOf(1, 2, 3))
        val row = Kitchen.load(store, catalog, today) { ProductPhotos.path(images, it) }.byLocation.values.flatten().single()
        assertEquals(java.io.File(images, "products/0001.jpg").path, row.imagePath)

        // No photo: a marker, so the next reload doesn't look it up again.
        ProductPhotos.save(images, "0002", null)
        assertTrue(ProductPhotos.settled(images, "0002"))
        assertEquals(null, ProductPhotos.path(images, "0002"))
        assertEquals(0, ProductPhotos.fetchMissing(images, listOf("0001", "0002")))
    }
}
