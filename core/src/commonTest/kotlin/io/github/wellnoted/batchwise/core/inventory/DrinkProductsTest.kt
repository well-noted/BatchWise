package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Invented products. A scan makes a known drink to pick later, never a drink that was had. */
class DrinkProductsTest {
    private fun product(name: String, categories: List<String>, size: Quantity? = null, brand: String? = null, abv: Double? = null) =
        BarcodeProduct("0012345678905", name, brand = brand, unitSize = size, categories = categories, abv = abv)

    private fun make(p: BarcodeProduct) = DrinkProducts.make(p, p.toFood("off:${p.barcode}"))

    /** Calories in the one-serving recipe, worked out the way the app does: the ingredient's grams times the food's nutrition. */
    private fun kcal(m: DrinkProducts.Made): Double {
        val ing = m.recipe.ingredients.single()
        return m.food!!.nutrientsFor(m.food!!.grams(Quantity(ing.quantity!!, ing.unit!!))!!).kcal
    }

    @Test
    fun aBeerIsItsCanAtTheUsualStrength() {
        val m = make(product("Boston Lager", listOf("Alcoholic beverages", "Beers", "Lagers"), Quantity(12.0, MeasureUnit.OZ), brand = "Test Brewing"))!!
        assertEquals(355.0, m.servingMl, 1.0) // "12 oz" on a beer is fluid ounces
        assertEquals(5.0, m.abv)
        assertTrue(m.abvEstimated)
        assertTrue(FoodTrait.ALCOHOL in m.food!!.traits)
        assertEquals(150.0, kcal(m), 20.0)
        assertEquals("Test Brewing Boston Lager", m.recipe.title)
        assertEquals(1.0, m.recipe.servings)
        assertTrue(MealCategory.DRINK.tag in m.recipe.tags)
        assertEquals("drink:0012345678905", m.recipe.id)
        assertEquals(m.food!!.id, m.recipe.ingredients.single().foodId)
    }

    @Test
    fun wineAndSpiritsUseAStandardPour() {
        val wine = make(product("Chardonnay", listOf("Wines", "White wines"), Quantity(750.0, MeasureUnit.ML)))!!
        assertEquals(148.0, wine.servingMl)
        assertEquals(12.0, wine.abv)

        val vodka = make(product("Handmade Vodka 40% ABV", listOf("Spirits")))!!
        assertEquals(44.0, vodka.servingMl)
        assertEquals(40.0, vodka.abv)
        assertTrue(!vodka.abvEstimated)
        assertEquals(97.0, kcal(vodka), 10.0)
    }

    @Test
    fun wineIsKeptByColourNotByBottle() {
        fun style(name: String, vararg categories: String) = make(product(name, categories.toList()))!!
        val red = style("Black Box - Pinot Noir", "Wines")
        // No food or recipe of its own: the bottle links to the shared red wine food and drink.
        assertNull(red.food)
        assertEquals("usda:173190", red.linkFoodId)
        assertEquals("drink:wine-red", red.recipe.id)
        assertEquals("Red wine", red.recipe.title)
        assertEquals("usda:173190", red.recipe.ingredients.single().foodId)
        assertTrue(MealCategory.DRINK.tag in red.recipe.tags)
        // Two reds are the same drink.
        assertEquals(red.recipe.id, style("Cabernet Sauvignon", "Red wines").recipe.id)
        assertEquals("drink:wine-white", style("Kendall-Jackson Vintner's Reserve Chardonnay", "Wines").recipe.id)
        assertEquals("drink:wine-white", style("Sauvignon Blanc", "Wines").recipe.id)
        assertEquals("drink:wine-rose", style("Whispering Angel Rosé", "Wines").recipe.id)
        assertEquals("drink:wine-sparkling", style("Prosecco Brut", "Wines").recipe.id)
        assertEquals("drink:wine", style("Table wine", "Wines").recipe.id)
    }

    @Test
    fun aStatedStrengthBeatsTheUsualOne() {
        assertEquals(6.8, make(product("Hazy IPA", listOf("Beers"), abv = 6.8))!!.abv)
        assertEquals(50.0, make(product("Bourbon 100 proof", listOf("Alcoholic beverages")))!!.abv)
    }

    @Test
    fun realNutritionIsKept() {
        val real = io.github.wellnoted.batchwise.core.nutrition.Nutrients.of(43.0, 0.5, 0.0, 3.6)
        val m = make(product("Pale Ale", listOf("Beers")).copy(per100g = real))!!
        assertEquals(43.0, m.food!!.per100g.kcal)
    }

    @Test
    fun nonAlcoholicAndOtherDrinksAreNotMadeIntoDrinks() {
        assertNull(make(product("Heineken 0.0 Non-alcoholic beer", listOf("Beers", "Non-alcoholic beverages"))))
        assertNull(make(product("Ginger Beer", listOf("Sodas"))))
        assertNull(make(product("Orange Juice", listOf("Juices"))))
        assertNull(make(product("Black Beans", listOf("Canned foods"))))
        assertNotNull(make(product("Hard Cider", listOf("Alcoholic beverages", "Ciders"))))
    }
}
