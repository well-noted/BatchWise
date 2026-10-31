package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShelfLifeTest {
    private fun item(name: String, location: StorageLocation, added: String? = "2026-10-20", food: String? = null) =
        InventoryItem(name.lowercase().replace(' ', '-'), name, food, location = location, added = added)

    @Test
    fun kindsComeFromTheNameThenCansThenTheFood() {
        assertEquals(ShelfCategory.LEAFY_GREENS, ShelfLife.categoryFor(item("Baby spinach", StorageLocation.FRIDGE), null))
        assertEquals(ShelfCategory.GROUND_MEAT, ShelfLife.categoryFor(item("Ground turkey", StorageLocation.FRIDGE), null))
        assertEquals(ShelfCategory.CANNED, ShelfLife.categoryFor(item("Canned black beans", StorageLocation.PANTRY), null))
        assertEquals(ShelfCategory.FROZEN, ShelfLife.categoryFor(item("Frozen peas", StorageLocation.FREEZER), null))
        // Counted in cans says canned, whatever it's called.
        val chickpeas = InventoryItem("c", "Chickpeas", quantity = Quantity(2.0, MeasureUnit.CAN))
        assertEquals(ShelfCategory.CANNED, ShelfLife.categoryFor(chickpeas, null))
        // A name that says nothing falls back to the food's group, then the food's name.
        val mystery = Food("food:x", "Mystery thing", Nutrients(), category = "Poultry Products")
        assertEquals(ShelfCategory.RAW_POULTRY, ShelfLife.categoryFor(item("Thing from the market", StorageLocation.FRIDGE), mystery))
        assertEquals(ShelfCategory.RAW_POULTRY, ShelfLife.categoryFor(item("Dinner protein", StorageLocation.FRIDGE), Fixtures.chicken))
        assertEquals(ShelfCategory.LEFTOVERS, ShelfLife.categoryFor(InventoryItem("l", "Chili", recipeId = "chili"), null))
        assertEquals(ShelfCategory.OTHER, ShelfLife.categoryFor(item("Zzyzx", StorageLocation.PANTRY), null))
    }

    @Test
    fun estimatesCountFromWhenItWentThere() {
        val spinach = ShelfLife.useBy(item("Spinach", StorageLocation.FRIDGE), null)
        assertEquals("2026-10-25", spinach.date)
        assertTrue(spinach.estimated)
        assertEquals("fridge", spinach.basis)
        assertEquals(2, spinach.daysLeft("2026-10-23"))
        assertEquals(-1, spinach.daysLeft("2026-10-26"))

        // Frozen on the 22nd: the freezer clock starts then.
        val frozen = item("Spinach", StorageLocation.FREEZER).copy(storedOn = "2026-10-22")
        assertEquals("2027-06-19", ShelfLife.useBy(frozen, null).date)

        // Opened: the opened limit caps it.
        val milk = item("Milk", StorageLocation.FRIDGE).copy(level = StockLevel.OPENED, opened = "2026-10-21")
        assertEquals("2026-10-27", ShelfLife.useBy(milk, null).date)
        val jam = item("Strawberry jam", StorageLocation.FRIDGE).copy(opened = "2026-10-21")
        val jamBy = ShelfLife.useBy(jam, null)
        assertEquals("opened", jamBy.basis)
        assertEquals("2026-12-20", jamBy.date)
    }

    @Test
    fun openedOrLowWithoutAnOpenedDateCountsFromWhenItWasStored() {
        val assumed = "opened (date assumed from when it was stored)"
        // The live examples: opened with no date, or a nearly-empty jar or carton.
        val capped = listOf(
            Triple("Planet Oat oat milk", StorageLocation.FRIDGE, StockLevel.OPENED) to "2026-10-27",
            Triple("Sushi rice", StorageLocation.PANTRY, StockLevel.OPENED) to "2027-04-18",
            Triple("Hot honey pizza sauce", StorageLocation.PANTRY, StockLevel.OPENED) to "2026-12-19",
            Triple("Marinara", StorageLocation.PANTRY, StockLevel.LOW) to "2026-11-03", // unclassified, so the generic food kind's 14 open days
            Triple("Orange juice", StorageLocation.FRIDGE, StockLevel.LOW) to "2026-10-27",
        )
        for ((spec, date) in capped) {
            val (name, where, level) = spec
            val by = ShelfLife.useBy(item(name, where).copy(level = level), null)
            assertEquals(date, by.date, name)
            // Oat milk keeps 7 days sealed or open, so the cap changes nothing and the basis stays the place.
            assertEquals(if (name.endsWith("oat milk")) "fridge" else assumed, by.basis, name)
        }
        // Whatever the kind, an open item never lasts longer than the same item sealed.
        for (name in listOf("Bread flour", "Minced garlic in water", "Tassos garlic and jalapeno olives")) {
            val sealed = ShelfLife.useBy(item(name, StorageLocation.PANTRY), null)
            val open = ShelfLife.useBy(item(name, StorageLocation.PANTRY).copy(level = StockLevel.OPENED), null)
            assertTrue(open.date!! <= sealed.date!!, name)
        }
        // A real opened date beats the assumption; sealed and out are untouched; the freezer never applies it.
        val real = ShelfLife.useBy(item("Hot honey pizza sauce", StorageLocation.PANTRY).copy(level = StockLevel.OPENED, opened = "2026-10-22"), null)
        assertEquals("opened", real.basis)
        assertEquals("2026-12-21", real.date)
        assertEquals("fridge", ShelfLife.useBy(item("Oat milk", StorageLocation.FRIDGE), null).basis)
        assertEquals("fridge", ShelfLife.useBy(item("Oat milk", StorageLocation.FRIDGE).copy(level = StockLevel.OUT), null).basis)
        assertEquals("freezer", ShelfLife.useBy(item("Oat milk", StorageLocation.FREEZER).copy(level = StockLevel.OPENED), null).basis)
        // Stored later than added: the storing date is the one that counts.
        val moved = item("Oat milk", StorageLocation.FRIDGE).copy(level = StockLevel.OPENED, storedOn = "2026-10-24")
        assertEquals("2026-10-31", ShelfLife.useBy(moved, null).date)
    }

    @Test
    fun aGivenDateWinsAndAFoodsOwnDaysBeatTheTable() {
        val printed = item("Milk", StorageLocation.FRIDGE).copy(expires = "2026-11-02")
        assertEquals(UseBy("2026-11-02", false, "given", ShelfCategory.MILK), ShelfLife.useBy(printed, null))
        val guessed = printed.copy(expiresEstimated = true)
        assertEquals("estimate", ShelfLife.useBy(guessed, null).basis)
        assertTrue(ShelfLife.useBy(guessed, null).estimated)

        val hardy = Fixtures.broccoli.copy(fridgeDays = 12)
        assertEquals("2026-11-01", ShelfLife.useBy(item("Broccoli", StorageLocation.FRIDGE, food = "broccoli"), hardy).date)
    }

    @Test
    fun leftoversUseTheirRecipesStorage() {
        val chili = Recipe("chili", "Test chili", 4.0, emptyList(), storage = Storage(freezable = true, fridgeDays = 3, freezerDays = 60))
        val box = InventoryItem("l", "Test chili", recipeId = "chili", location = StorageLocation.FRIDGE, added = "2026-10-20")
        assertEquals("2026-10-23", ShelfLife.useBy(box, null, chili).date)
        assertEquals("2026-10-24", ShelfLife.useBy(box, null, null).date) // four days by default
        assertEquals("2026-12-19", ShelfLife.useBy(box.copy(location = StorageLocation.FREEZER), null, chili).date)
    }

    @Test
    fun theWrongPlaceGetsAHintAndNoDateMeansUnknown() {
        val chickenInPantry = ShelfLife.useBy(item("Chicken thighs", StorageLocation.PANTRY), null)
        assertNotNull(chickenInPantry.hint)
        assertEquals("2026-10-22", chickenInPantry.date) // as if it were in the fridge
        val cannedFrozen = ShelfLife.useBy(item("Canned tomatoes", StorageLocation.FREEZER), null)
        assertTrue(cannedFrozen.hint!!.contains("freeze"))

        val old = ShelfLife.useBy(item("Rice", StorageLocation.PANTRY, added = null), null)
        assertNull(old.date)
        assertEquals("unknown", old.basis)
        assertNull(old.daysLeft("2026-10-20"))
    }

    @Test
    fun newPurchasesGoWhereTheyKeep() {
        assertEquals(StorageLocation.FRIDGE, ShelfLife.defaultLocation(InventoryItem("", "Greek yogurt"), null))
        assertEquals(StorageLocation.PANTRY, ShelfLife.defaultLocation(InventoryItem("", "Spaghetti"), null))
        assertEquals(StorageLocation.FREEZER, ShelfLife.defaultLocation(InventoryItem("", "Frozen mango"), null))
        assertEquals(StorageLocation.FRIDGE, ShelfLife.defaultLocation(InventoryItem("", "Chicken breast"), Fixtures.chicken))
    }
}
