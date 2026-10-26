package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.nutrition.Nutrient
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An invented product in the shape of an Open Food Facts v2 response. */
class OpenFoodFactsTest {
    private val response = """
        {"code":"0012345678905","status":1,"status_verbose":"product found","product":{
          "product_name":"Seasoned Black Beans","brands":"Testbrand, Other Co",
          "quantity":"15 oz (425 g)",
          "categories_tags":["en:plant-based-foods-and-beverages","en:legumes","en:canned-foods","en:canned-black-beans"],
          "allergens_tags":["en:soybeans"],
          "nutriments":{"energy-kcal_100g":91,"proteins_100g":6.1,"carbohydrates_100g":16.2,"fat_100g":0.4,"fiber_100g":5.9,"sodium_100g":0.19},
          "image_front_small_url":"https://images.example/beans.jpg"}}
    """.trimIndent()

    @Test
    fun readsAProduct() {
        val p = OpenFoodFacts.parse(response)!!
        assertEquals("0012345678905", p.barcode)
        assertEquals("Testbrand Seasoned Black Beans", p.displayName)
        assertEquals(Quantity(15.0, MeasureUnit.OZ), p.unitSize)
        assertEquals(1, p.packCount)
        assertEquals(listOf("Plant based foods and beverages", "Legumes", "Canned foods", "Canned black beans"), p.categories)
        assertEquals(setOf(FoodTrait.SOY), p.allergens)
        assertEquals(91.0, p.per100g!!.kcal)
        assertEquals(190.0, p.per100g!!.sodiumMg, 1e-9)
        assertTrue(p.per100g!!.isKnown(Nutrient.FIBER))
        assertTrue(!p.per100g!!.isKnown(Nutrient.SUGAR))

        val food = p.toFood("food:testbrand-black-beans")
        assertEquals("off", food.source!!.kind)
        assertEquals("0012345678905", food.source!!.barcode)
        assertTrue(!food.traitsVerified)
        assertEquals(425.243, food.unitWeightsG.getValue("item"), 0.01)
        // Its categories make it canned for shelf life, from the most specific one.
        assertEquals(ShelfCategory.CANNED, ShelfLife.categoryFor(InventoryItem("x", "Beans", food.id), food))
    }

    @Test
    fun unknownProductsAndOddInput() {
        assertNull(OpenFoodFacts.parse("""{"code":"0000000000000","status":0,"status_verbose":"product not found"}"""))
        assertNull(OpenFoodFacts.parse("not json"))
        assertNull(OpenFoodFacts.parse("""{"code":"1","status":1,"product":{}}""")) // no name
        assertTrue(OpenFoodFacts.isBarcode("0012345678905"))
        assertTrue(!OpenFoodFacts.isBarcode("12345"))
        assertTrue(!OpenFoodFacts.isBarcode("00123abc78905"))
        // Energy only in kJ is converted.
        val kj = OpenFoodFacts.parse("""{"code":"12345678","status":1,"product":{"product_name":"Oat drink","nutriments":{"energy_100g":200}}}""")!!
        assertEquals(47.8, kj.per100g!!.kcal, 0.1)
    }

    @Test
    fun packSizes() {
        assertEquals(1 to Quantity(425.0, MeasureUnit.G), OpenFoodFacts.parseQuantity("425g"))
        assertEquals(6 to Quantity(330.0, MeasureUnit.ML), OpenFoodFacts.parseQuantity("6 x 330 ml"))
        assertEquals(1 to Quantity(330.0, MeasureUnit.ML), OpenFoodFacts.parseQuantity("33 cl"))
        assertEquals(1 to Quantity(1.5, MeasureUnit.L), OpenFoodFacts.parseQuantity("1,5 L"))
        assertEquals(4 to Quantity(125.0, MeasureUnit.G), OpenFoodFacts.parseQuantity("4 × 125 g"))
        assertEquals(1 to Quantity(12.0, MeasureUnit.FL_OZ), OpenFoodFacts.parseQuantity("12 fl oz"))
        assertNull(OpenFoodFacts.parseQuantity("a big bag"))
        assertNull(OpenFoodFacts.parseQuantity("12 pieces"))
    }
}
