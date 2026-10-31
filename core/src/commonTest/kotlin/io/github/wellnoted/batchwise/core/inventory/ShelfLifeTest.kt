package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
            Triple("Marinara", StorageLocation.PANTRY, StockLevel.LOW) to "2026-10-24", // jarred sauce: the canned kind's 4 open days
            Triple("Orange juice", StorageLocation.FRIDGE, StockLevel.LOW) to "2026-10-27",
        )
        for ((spec, date) in capped) {
            val (name, where, level) = spec
            val by = ShelfLife.useBy(item(name, where).copy(level = level), null)
            assertEquals(date, by.date, name)
            assertEquals(assumed, by.basis, name)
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

    private fun kind(name: String, food: Food? = null) = ShelfLife.categoryFor(item(name, StorageLocation.PANTRY), food)

    @Test
    fun theLiveHouseholdItemsAreTheirRealKinds() {
        val live = mapOf(
            "Bread flour" to ShelfCategory.FLOUR_MEAL,
            "Chickpea flour" to ShelfCategory.FLOUR_MEAL,
            "Tassos garlic and jalapeno olives" to ShelfCategory.FERMENTED_PICKLED,
            "Minced garlic in water" to ShelfCategory.FERMENTED_PICKLED,
            "Baby carrots" to ShelfCategory.ROOT_FRIDGE,
            "Seoul Market sliced cabbage kimchi" to ShelfCategory.FERMENTED_PICKLED,
            "Steinfeld's sauerkraut" to ShelfCategory.FERMENTED_PICKLED,
            "Active dry yeast" to ShelfCategory.BAKING_AGENTS,
            "Baking powder" to ShelfCategory.BAKING_AGENTS,
            "Black Box Pinot Noir" to ShelfCategory.WINE_BOX,
            "Wine box" to ShelfCategory.WINE_BOX,
            "Bombay Sapphire gin" to ShelfCategory.ALCOHOL_SPIRITS,
            "Glenlivet single malt whisky" to ShelfCategory.ALCOHOL_SPIRITS,
            "Redbreast Irish whiskey" to ShelfCategory.ALCOHOL_SPIRITS,
            "Sam Adams Lager" to ShelfCategory.BEER_CIDER,
            "Refreshe lime seltzer" to ShelfCategory.SODA_WATER,
            "Sushi rice" to ShelfCategory.DRY_GOODS,
            "Planet Oat oat milk" to ShelfCategory.PLANT_MILK,
            "Marinara" to ShelfCategory.CANNED,
            "Orange juice" to ShelfCategory.BEVERAGES,
            "Eggs" to ShelfCategory.EGGS,
            "Sour cream" to ShelfCategory.CULTURED_DAIRY,
            "Brown beech mushrooms" to ShelfCategory.MUSHROOMS,
            "Granulated sugar" to ShelfCategory.SUGAR_HONEY,
            "Honey" to ShelfCategory.SUGAR_HONEY,
            // Words that used to hijack the item.
            "Hot honey pizza sauce" to ShelfCategory.CONDIMENTS,
            "Shaoxing cooking wine" to ShelfCategory.CONDIMENTS,
            "Red wine vinegar" to ShelfCategory.OILS,
            "Cream cheese" to ShelfCategory.CULTURED_DAIRY,
            "Ginger beer" to ShelfCategory.SODA_WATER,
            "Sugar snap peas" to ShelfCategory.VEGETABLES,
            "Fresh cranberries" to ShelfCategory.BERRIES,
            "Butter beans" to ShelfCategory.DRY_GOODS,
        )
        val wrong = live.filter { (name, k) -> kind(name) != k }.mapValues { kind(it.key) }
        assertTrue(wrong.isEmpty(), "wrong kinds: $wrong")
    }

    @Test
    fun theLiveItemsGetSensibleDates() {
        fun days(name: String, where: StorageLocation = StorageLocation.PANTRY, level: StockLevel = StockLevel.IN_STOCK): Int? {
            val by = ShelfLife.useBy(item(name, where).copy(level = level), null)
            return by.date?.let { IsoDates.daysBetween("2026-10-20", it) }
        }
        assertEquals(180, days("Bread flour"))
        assertTrue(days("Active dry yeast")!! >= 180)
        assertTrue(days("Baking powder")!! >= 180)
        assertEquals(14, days("Baby carrots", StorageLocation.FRIDGE))
        assertEquals(90, days("Seoul Market kimchi", StorageLocation.FRIDGE))
        // Opened kimchi or sauerkraut: weeks to a couple of months, not 4 days and not a year.
        assertEquals(60, days("Steinfeld's sauerkraut", StorageLocation.FRIDGE, StockLevel.OPENED))
        assertEquals(7, days("Planet Oat oat milk", StorageLocation.FRIDGE, StockLevel.OPENED))
        assertEquals(14, days("Sour cream", StorageLocation.FRIDGE))
        assertEquals(7, days("Brown beech mushrooms", StorageLocation.FRIDGE))
        assertEquals(28, days("Eggs", StorageLocation.FRIDGE))
        assertEquals(28, days("Black Box Pinot Noir", StorageLocation.PANTRY, StockLevel.OPENED))
        assertEquals(5, days("Cabernet sauvignon", StorageLocation.PANTRY, StockLevel.OPENED))
        assertEquals(1, days("Sam Adams Lager", StorageLocation.PANTRY, StockLevel.OPENED))
        // Spirits, sugar and honey don't spoil: no date, "keeps", and never "unknown".
        for (name in listOf("Bombay Sapphire gin", "Glenlivet whisky", "Granulated sugar", "Honey")) {
            val by = ShelfLife.useBy(item(name, StorageLocation.PANTRY), null)
            assertNull(by.date, name)
            assertEquals("keeps", by.basis, name)
            assertNull(by.daysLeft("2026-10-20"), name)
            assertTrue(by.category.keeps, name)
        }
        // A printed date still wins over "keeps".
        assertEquals("2027-01-01", ShelfLife.useBy(item("Honey", StorageLocation.PANTRY).copy(expires = "2027-01-01"), null).date)
        // Marinara goes in the fridge once open, with advice if the open jar sits in the pantry.
        val jar = ShelfLife.useBy(item("Marinara", StorageLocation.PANTRY).copy(level = StockLevel.OPENED), null)
        assertEquals("Keep canned and jarred food in the fridge once opened", jar.hint)
        assertNull(ShelfLife.useBy(item("Marinara", StorageLocation.FRIDGE).copy(level = StockLevel.OPENED), null).hint)
        assertNull(ShelfLife.useBy(item("Marinara", StorageLocation.PANTRY), null).hint)
    }

    @Test
    fun coarseUsdaGroupsDoNotBeatTheFoodsOwnName() {
        val baked = "Baked Products"
        val leaven = Food("usda:1", "Leavening agents, baking powder, double-acting", Nutrients(), category = baked)
        val yeast = Food("usda:2", "Leavening agents, yeast, baker's, active dry", Nutrients(), category = baked)
        assertEquals(ShelfCategory.BAKING_AGENTS, ShelfLife.categoryFor(item("Powder", StorageLocation.PANTRY), leaven))
        assertEquals(ShelfCategory.BAKING_AGENTS, ShelfLife.categoryFor(item("Packets", StorageLocation.PANTRY), yeast))
        // A plain baked food in that group is still bread.
        assertEquals(ShelfCategory.BREAD, ShelfLife.categoryFor(item("Loaf", StorageLocation.PANTRY), Food("usda:3", "Pastry thing", Nutrients(), category = baked)))
        val wine = Food("usda:4", "Alcoholic beverage, wine, table, red", Nutrients(), category = "Beverages")
        assertEquals(ShelfCategory.WINE, ShelfLife.categoryFor(item("Red from the shop", StorageLocation.PANTRY), wine))
        val gin = Food("usda:5", "Alcoholic beverage, distilled, all (gin, rum, vodka, whiskey) 86 proof", Nutrients(), category = "Beverages")
        assertEquals(ShelfCategory.ALCOHOL_SPIRITS, ShelfLife.categoryFor(item("Bottle", StorageLocation.PANTRY), gin))
        val kimchi = Food("usda:6", "Cabbage, kimchi", Nutrients(), category = "Vegetables and Vegetable Products")
        assertEquals(ShelfCategory.FERMENTED_PICKLED, ShelfLife.categoryFor(item("Jar", StorageLocation.FRIDGE), kimchi))
        // Nothing more specific: the coarse group is the last resort, and unknown stays OTHER.
        val veg = Food("usda:7", "Zzyzx", Nutrients(), category = "Vegetables and Vegetable Products")
        assertEquals(ShelfCategory.VEGETABLES, ShelfLife.categoryFor(item("Zzyzx", StorageLocation.FRIDGE), veg))
        assertEquals(ShelfCategory.OTHER, kind("Zzyzx"))
    }

    @Test
    fun freezesWellIsFalseWhereFreezingIsPointless() {
        val no = listOf(
            ShelfCategory.EGGS, ShelfCategory.CULTURED_DAIRY, ShelfCategory.FLOUR_MEAL, ShelfCategory.BAKING_AGENTS, ShelfCategory.MUSHROOMS,
            ShelfCategory.PLANT_MILK, ShelfCategory.ROOT_FRIDGE, ShelfCategory.FERMENTED_PICKLED, ShelfCategory.WINE, ShelfCategory.WINE_BOX,
            ShelfCategory.BEER_CIDER, ShelfCategory.ALCOHOL_SPIRITS, ShelfCategory.SUGAR_HONEY, ShelfCategory.SODA_WATER,
        )
        no.forEach { assertFalse(it.freezesWell, it.name) }
        listOf(ShelfCategory.RAW_POULTRY, ShelfCategory.GROUND_MEAT, ShelfCategory.RAW_FISH, ShelfCategory.BREAD, ShelfCategory.COOKED, ShelfCategory.LEFTOVERS, ShelfCategory.BERRIES)
            .forEach { assertTrue(it.freezesWell, it.name) }
    }

    @Test
    fun aCommonPantryRarelyFallsToOther() {
        val names = listOf(
            "All-purpose flour", "Whole wheat flour", "Granulated sugar", "Brown sugar", "Honey", "Maple syrup", "Kosher salt", "Black pepper",
            "Olive oil", "Sesame oil", "Rice vinegar", "Soy sauce", "Fish sauce", "Ketchup", "Mayonnaise", "Dijon mustard", "Hot sauce",
            "Peanut butter", "Strawberry jam", "Basmati rice", "Spaghetti", "Rolled oats", "Black beans", "Canned diced tomatoes", "Tomato paste",
            "Coconut milk", "Chicken stock", "Active dry yeast", "Baking soda", "Cocoa powder", "Vanilla extract", "Garlic", "Yellow onions",
            "Russet potatoes", "Carrots", "Celery", "Broccoli", "Spinach", "Bananas", "Apples", "Lemons", "Eggs", "Whole milk", "Butter",
            "Plain yogurt", "Cheddar cheese", "Chicken breast", "Ground beef", "Salmon fillet", "Bacon", "Tofu", "Bread", "Corn tortillas",
            "Almonds", "Walnuts", "Tortilla chips", "Crackers", "Orange juice", "Coffee beans", "Green tea", "Sparkling water", "Red wine",
        )
        assertTrue(names.size >= 60)
        val other = names.filter { kind(it) == ShelfCategory.OTHER }
        assertTrue(other.size <= 2, "fell to OTHER: $other")
        // Pantry things get a long life, not the 5 days of bread.
        for (name in listOf("All-purpose flour", "Baking soda", "Active dry yeast", "Kosher salt", "Granulated sugar")) {
            val by = ShelfLife.useBy(item(name, StorageLocation.PANTRY), null)
            assertTrue(by.date == null || by.daysLeft("2026-10-20")!! >= 150, name)
        }
    }
}
