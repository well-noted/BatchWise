package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodSource
import io.github.wellnoted.batchwise.core.food.UsdaFoods
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.inventory.StoreCategory.*
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoreCategoriesTest {
    private fun food(name: String, group: String? = null, section: String? = null) =
        Food("f:$name", name, Nutrients(), category = group, storeSection = section, source = if (group == "Plant-based foods, Canned foods") FoodSource("off") else null)

    /** One live item (review section 4.5): its name, its food's name and USDA group, and where it belongs. */
    private class Row(val item: String, val food: String?, val group: String?, val expected: StoreCategory)

    private val live = listOf(
        Row("Jennie-O 93% lean ground turkey", "Turkey, ground, 93% lean/ 7% fat, raw", "Poultry Products", MEAT),
        Row("Frozen chicken wings", "Chicken, broilers or fryers, wing, meat and skin, raw", "Poultry Products", FROZEN),
        Row("Seoul Market Sliced Cabbage Kimchi", "Seoul Market Sliced Cabbage Kimchi", null, ASIAN),
        Row("Steinfeld's Home Style Sauerkraut", "Steinfeld's Home Style Sauerkraut", null, CANNED),
        Row("Cooked tofu", "Tofu, raw, firm, prepared with calcium sulfate", "Legumes and Legume Products", DELI),
        Row("Fried tofu cubes", "Tofu, fried", "Legumes and Legume Products", DELI),
        Row("Jalapenos", "Peppers, jalapeno, seeded, raw", "Vegetables and Vegetable Products", PRODUCE),
        Row("Bell peppers", "Peppers, bell, red, raw", "Vegetables and Vegetable Products", PRODUCE),
        Row("Baby carrots", "Carrots, baby, raw", "Vegetables and Vegetable Products", PRODUCE),
        Row("Brown beech mushrooms", "Mushroom, beech", "Vegetables and Vegetable Products", PRODUCE),
        Row("Oyster mushrooms", "Mushrooms, oyster, raw", "Vegetables and Vegetable Products", PRODUCE),
        Row("Shiitake mushrooms", "Mushrooms, shiitake, raw", "Vegetables and Vegetable Products", PRODUCE),
        Row("Fresh cranberries", "Cranberries, raw", "Fruits and Fruit Juices", PRODUCE),
        Row("Active dry yeast", "Leavening agents, yeast, baker's, active dry", "Baked Products", SPICES_BAKING),
        Row("Baking powder", "Leavening agents, baking powder, double-acting, straight phosphate", "Baked Products", SPICES_BAKING),
        Row("Bread flour", "Wheat flour, white, bread, enriched", "Cereal Grains and Pasta", PANTRY),
        Row("Chickpea flour", "Chickpea flour (besan)", "Legumes and Legume Products", PANTRY),
        Row("Hot honey pizza sauce", null, null, OILS_CONDIMENTS),
        Row("Marinara sauce", "Sauce, pasta, spaghetti/marinara, ready-to-serve", "Soups, Sauces, and Gravies", CANNED),
        Row("Frank's RedHot", "Frank's RedHot Original Cayenne Pepper Sauce", null, OILS_CONDIMENTS),
        Row("Soy sauce", "Soy sauce made from soy and wheat (shoyu), low sodium", "Legumes and Legume Products", ASIAN),
        Row("Thai red curry paste", "Thai red curry paste", null, ASIAN),
        Row("Orange juice", "Orange juice, no pulp, not fortified, not from concentrate, refrigerated", "Fruits and Fruit Juices", BEVERAGES),
        Row("Planet Oat oat milk", "Oat milk, unsweetened, plain, refrigerated", "Beverages", DAIRY_EGGS),
        Row("Sour cream", "Cream, sour, full fat", "Dairy and Egg Products", DAIRY_EGGS),
        Row("Plain Greek yogurt", "Yogurt, Greek, plain, whole milk", "Dairy and Egg Products", DAIRY_EGGS),
        Row("Mozzarella", "Cheese, mozzarella, low moisture, part-skim", "Dairy and Egg Products", DAIRY_EGGS),
        Row("Unsalted butter", "Butter, without salt", "Dairy and Egg Products", DAIRY_EGGS),
        Row("Eggs", "Egg, whole, raw, fresh", "Dairy and Egg Products", DAIRY_EGGS),
        Row("Minced garlic in water", "Garlic, raw", "Vegetables and Vegetable Products", CANNED),
        Row("Tassos garlic and jalapeno olives", "Olives, green, Manzanilla, stuffed with pimiento", "Vegetables and Vegetable Products", CANNED),
        Row("Wellington Traditional Water Crackers", "Wellington Traditional Water Crackers", null, SNACKS),
        Row("Sushi rice", "Rice, white, long grain, unenriched, raw", "Cereal Grains and Pasta", PANTRY),
        Row("Salmon fillet", "Fish, salmon, Atlantic, farm raised, raw", "Finfish and Shellfish Products", SEAFOOD),
        Row("Black Box - Pinot Noir", "Alcoholic beverage, wine, table, red", "Beverages", ALCOHOL),
        Row("Bombay Sapphire Distilled London Dry Gin", "Bombay Sapphire Distilled London Dry Gin", null, ALCOHOL),
        Row("Redbreast Single Pot Still 12 Year Old Irish Whiskey, 750mL Bottle", null, null, ALCOHOL),
        Row("The Glenlivet Single Malt Scotch Whisky", null, null, ALCOHOL),
        Row("Sam Adams Lager", "Sam Adams Lager", null, ALCOHOL),
        Row("Refreshe Lime flavored seltzer water", "Refreshe Lime flavored seltzer water", null, BEVERAGES),
        Row("Great Value Dark Red Kidney Beans", "Great Value Dark Red Kidney Beans", "Plant-based foods, Canned foods", CANNED),
        Row("Granulated sugar", "Sugars, granulated", "Sweets", PANTRY),
        Row("Honey", "Honey", "Sweets", PANTRY),
    )

    private fun categoryOf(row: Row): StoreCategoryResult {
        val f = row.food?.let { food(it, row.group) }
        val item = InventoryItem("i-${row.item}", row.item, f?.id)
        return StoreCategories.classify(item, f, ShelfLife.categoryFor(item, f).name)
    }

    @Test
    fun theLiveInventoryLandsWhereAShopperWouldLookForIt() {
        val wrong = live.mapNotNull { r -> categoryOf(r).category.takeIf { it != r.expected }?.let { "${r.item}: $it, wanted ${r.expected}" } }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    @Test
    fun namesWithNoFoodAtAll() {
        val names = mapOf(
            "salmon fillet" to SEAFOOD, "frozen chicken wings" to FROZEN, "bread flour" to PANTRY, "yeast" to SPICES_BAKING, "baking powder" to SPICES_BAKING,
            "wine box" to ALCOHOL, "box of red wine" to ALCOHOL, "gin" to ALCOHOL, "whisky" to ALCOHOL, "lager" to ALCOHOL, "seltzer" to BEVERAGES,
            "kimchi" to ASIAN, "tofu" to DELI, "oat milk" to DAIRY_EGGS, "eggs" to DAIRY_EGGS, "sour cream" to DAIRY_EGGS, "olives" to CANNED, "marinara" to CANNED,
            "wine vinegar" to OILS_CONDIMENTS, "root beer" to BEVERAGES, "ginger ale" to BEVERAGES, "hard seltzer" to ALCOHOL, "apple cider" to BEVERAGES,
            "olive oil" to OILS_CONDIMENTS, "tuna in oil" to CANNED, "coconut milk" to CANNED, "baking soda" to SPICES_BAKING, "club soda" to BEVERAGES,
            "lime juice" to PRODUCE, "aluminum foil" to HOUSEHOLD, "paper towels" to HOUSEHOLD, "corn tortillas" to LATIN, "flour tortillas" to BAKERY,
            "rice noodles" to ASIAN, "egg noodles" to PANTRY, "fish sauce" to ASIAN, "peanut butter" to CANNED, "ice cream" to FROZEN, "butter beans" to PANTRY,
            "spinach" to PRODUCE, "ground beef" to MEAT, "bacon" to DELI, "bread" to BAKERY, "potato chips" to SNACKS, "cocoa powder" to SPICES_BAKING,
        )
        val wrong = names.mapNotNull { (n, want) ->
            val item = InventoryItem("x", n)
            StoreCategories.of(item, null, ShelfLife.categoryFor(item, null), n).takeIf { it != want }?.let { "$n: $it, wanted $want" }
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    @Test
    fun everyUsdaGroupIsCoveredAndGroupsDecideWhenTheNameIsSilent() {
        val groups = mapOf(
            "Beef Products" to MEAT, "Vegetables and Vegetable Products" to PRODUCE, "Baked Products" to BAKERY, "Lamb, Veal, and Game Products" to MEAT,
            "Fruits and Fruit Juices" to PRODUCE, "Poultry Products" to MEAT, "Beverages" to BEVERAGES, "Sweets" to SNACKS, "Legumes and Legume Products" to PANTRY,
            "Baby Foods" to OTHER, "Pork Products" to MEAT, "Dairy and Egg Products" to DAIRY_EGGS, "Fast Foods" to DELI, "Finfish and Shellfish Products" to SEAFOOD,
            "Soups, Sauces, and Gravies" to OILS_CONDIMENTS, "Fats and Oils" to OILS_CONDIMENTS, "Cereal Grains and Pasta" to PANTRY, "Breakfast Cereals" to PANTRY,
            "Sausages and Luncheon Meats" to DELI, "Snacks" to SNACKS, "American Indian/Alaska Native Foods" to OTHER, "Nut and Seed Products" to PANTRY,
            "Restaurant Foods" to DELI, "Meals, Entrees, and Side Dishes" to DELI, "Spices and Herbs" to SPICES_BAKING,
        )
        assertEquals(25, groups.size, "all 25 groups in foods.sqlite")
        for ((g, want) in groups) {
            // A name with no word the rules know and no kind: only the group can speak.
            assertEquals(want, StoreCategories.of(food = food("Zzyzx", g), name = "Zzyzx"), g)
            assertEquals(want, StoreCategories.groupOf(g), g)
        }
        assertEquals(OTHER, StoreCategories.of(food = food("Zzyzx"), name = "Zzyzx"))
        assertEquals("default", StoreCategories.classify(food = food("Zzyzx"), name = "Zzyzx").source)
    }

    @Test
    fun aScannedProductsCategoriesAreReadNarrowestFirst() {
        assertEquals(CANNED, StoreCategories.groupOf("Plant-based foods and beverages, Canned foods"))
        assertEquals(FROZEN, StoreCategories.groupOf("Foods, Frozen foods"))
        assertEquals(ALCOHOL, StoreCategories.groupOf("Beverages, Alcoholic beverages"))
    }

    @Test
    fun everyShelfLifeKindMapsByIdAndUnknownKindsAreIgnored() {
        for (kind in ShelfCategory.entries) {
            if (kind == ShelfCategory.OTHER) assertNull(StoreCategories.ofKindId(kind.name))
            else assertNotNull(StoreCategories.ofKindId(kind.name), "kind ${kind.name} has no store category: add it to KINDS")
        }
        assertEquals(PRODUCE, StoreCategories.classify(kindId = "ROOT_VEG").category)
        assertEquals(MEAT, StoreCategories.classify(kindId = "GROUND_MEAT").category)
        assertEquals(ALCOHOL, StoreCategories.classify(kindId = "WINE").category, "kinds a later release adds are mapped already")
        assertEquals(StoreCategoryResult(OTHER, "default"), StoreCategories.classify(kindId = "SOME_FUTURE_KIND"))
        assertEquals(StoreCategoryResult(MEAT, "name"), StoreCategories.classify(kindId = "SOME_FUTURE_KIND", name = "pork chops").let { StoreCategoryResult(it.category, "name") })
        assertEquals(StoreCategoryResult(DELI, "kind"), StoreCategories.classify(kindId = "COOKED"))
    }

    @Test
    fun anOverrideWinsAndAnItemBeatsItsFood() {
        val tofu = live.first { it.item == "Cooked tofu" }
        val f = food(tofu.food!!, tofu.group)
        val item = InventoryItem("i1", tofu.item, f.id)
        assertEquals(StoreCategoryResult(DELI, "name"), StoreCategories.classify(item, f, "COOKED"))
        val byFood = mapOf(StoreCategories.foodKey(f.id) to "ASIAN")
        assertEquals(StoreCategoryResult(ASIAN, "override"), StoreCategories.classify(item, f, "COOKED", overrides = byFood))
        val both = byFood + (StoreCategories.itemKey("i1") to "PANTRY")
        assertEquals(StoreCategoryResult(PANTRY, "override"), StoreCategories.classify(item, f, "COOKED", overrides = both))
        assertEquals(DELI, StoreCategories.of(item, f, null, overrides = mapOf(StoreCategories.itemKey("i1") to "NOT_A_CATEGORY")), "an id this version doesn't know is ignored")
        assertEquals(DELI, StoreCategories.of(item, f, null, overrides = mapOf(StoreCategories.itemKey("other") to "PANTRY")))
    }

    @Test
    fun aHandSetAisleStillCountsAndACuisineStoreLeansAsian() {
        assertEquals(StoreCategoryResult(PANTRY, "food"), StoreCategories.classify(food = food("Zzyzx", section = "Grains, pasta & cereal"), name = "Zzyzx"))
        assertEquals(DELI, StoreCategories.of(food = food("Zzyzx", section = "Deli"), name = "Zzyzx"))
        assertEquals(ASIAN, StoreCategories.of(food = food("Zzyzx", "Cereal Grains and Pasta"), name = "Zzyzx", asianStore = true))
        assertEquals(PRODUCE, StoreCategories.of(food = food("Zzyzx", "Vegetables and Vegetable Products"), name = "Zzyzx", asianStore = true))
    }

    @Test
    fun theShoppingAisleComesFromTheSameFunction() {
        assertEquals("Deli and prepared", UsdaFoods.sectionFor("Tofu, firm, prepared with calcium sulfate", "Legumes and Legume Products"))
        assertEquals("Alcohol", UsdaFoods.sectionFor("Alcoholic beverage, wine, table, red", "Beverages"))
        assertEquals("Alcohol", UsdaFoods.sectionFor("Alcoholic beverage, beer, regular, all", "Beverages"))
        assertEquals("Canned and jarred", UsdaFoods.sectionFor("Nuts, coconut milk, raw (liquid expressed from grated meat and water)", "Nut and Seed Products"))
        assertEquals("Dairy and eggs", UsdaFoods.sectionFor("Beverages, almond milk, unsweetened", "Beverages"))
        assertEquals("Produce", UsdaFoods.sectionFor("Bananas, raw", "Fruits and Fruit Juices"))
        assertEquals("Spices and baking", UsdaFoods.sectionFor("Leavening agents, baking powder, double-acting", "Baked Products"))
        assertEquals("Other", UsdaFoods.sectionFor("Zzyzx", null))
    }

    @Test
    fun idsAreStableAndInDisplayOrder() {
        assertEquals(
            listOf("PRODUCE", "MEAT", "SEAFOOD", "DAIRY_EGGS", "DELI", "BAKERY", "FROZEN", "PANTRY", "CANNED", "SPICES_BAKING", "OILS_CONDIMENTS",
                "BEVERAGES", "ALCOHOL", "SNACKS", "ASIAN", "LATIN", "HOUSEHOLD", "OTHER"),
            StoreCategory.entries.map { it.id },
        )
        assertEquals(StoreCategory.ALCOHOL, StoreCategory.fromId(" alcohol "))
        assertNull(StoreCategory.fromId("nope"))
        assertTrue(StoreCategory.entries.all { it.label.isNotBlank() && it.emoji.isNotBlank() })
    }
}
