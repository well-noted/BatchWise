package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.shopping.RoutingRules
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PricesTest {
    @Test
    fun parsesPackageSizes() {
        assertEquals(Quantity(16.0, MeasureUnit.OZ), PackageSize.parse("16 oz"))
        assertEquals(Quantity(2.0, MeasureUnit.LB), PackageSize.parse("Great Value Long Grain White Rice, 2 lb Bag"))
        assertEquals(Quantity(64.0, MeasureUnit.FL_OZ), PackageSize.parse("Whole Milk, 64 fl oz"))
        assertEquals(Quantity(1.5, MeasureUnit.L), PackageSize.parse("Sparkling Water 1.5 L"))
        assertEquals(Quantity(18.0, MeasureUnit.ITEM), PackageSize.parse("Large White Eggs, 18 Count"))
        assertEquals(Quantity(12.0, MeasureUnit.ITEM), PackageSize.parse("12 ct"))
        assertEquals(Quantity(128.0, MeasureUnit.FL_OZ), PackageSize.parse("Distilled Water, 1 Gallon"))
        assertEquals(Quantity(500.0, MeasureUnit.G), PackageSize.parse("Pasta 500g"))
        assertEquals(Quantity(24.0, MeasureUnit.OZ), PackageSize.parse("Peanut Butter, 16 oz (2 lb deal) 24 oz")) // last wins
        assertNull(PackageSize.parse("Fresh Jalapeño Pepper, Each"))
        assertNull(PackageSize.parse(null))
    }

    @Test
    fun unitPricesUseShelfUnits() {
        val (perOz, ozUnit) = UnitPrice.of(398, Quantity(2.0, MeasureUnit.LB))!!
        assertEquals(UnitPriceUnit.OZ, ozUnit)
        assertEquals(398 / 32.0, perOz, 1e-9)
        val (perFlOz, flUnit) = UnitPrice.of(256, Quantity(64.0, MeasureUnit.FL_OZ))!!
        assertEquals(UnitPriceUnit.FL_OZ, flUnit)
        assertEquals(4.0, perFlOz, 1e-9)
        assertEquals(UnitPriceUnit.FL_OZ, UnitPrice.of(100, Quantity(1.0, MeasureUnit.L))!!.second)
        assertEquals(20.0, UnitPrice.of(360, Quantity(18.0, MeasureUnit.ITEM))!!.first, 1e-9) // cents per egg
        assertNull(UnitPrice.of(100, Quantity(0.0, MeasureUnit.OZ)))
    }

    @Test
    fun detectsStoreBrands() {
        assertTrue(StoreBrands.isStoreBrand("walmart", "Great Value", "Great Value Large White Eggs, 18 Count"))
        assertTrue(StoreBrands.isStoreBrand("walmart", null, "Marketside Fresh Spinach, 10 oz"))
        assertTrue(StoreBrands.isStoreBrand("walmart", "bettergoods", "Olive Oil"))
        assertFalse(StoreBrands.isStoreBrand("walmart", "Kerrygold", "Kerrygold Butter"))
        assertFalse(StoreBrands.isStoreBrand("hmart", "Great Value", "x"))
    }

    @Test
    fun homeStaplesNeverReachTheList() {
        val builder = ShoppingListBuilder(Fixtures.catalog)
        val demands = listOf(
            Demand("Salt", "salt", Quantity(1.0, MeasureUnit.TSP)),
            Demand("Olive oil", "olive_oil", Quantity(30.0, MeasureUnit.ML)),
            Demand("Broccoli", "broccoli", Quantity(300.0, MeasureUnit.G)),
        )
        val products = listOf(Product("salt", "home", "Salt (always stocked)", Quantity(1.0, MeasureUnit.ITEM)))
        val list = builder.build(demands, RoutingRules("walmart", byFood = mapOf("olive_oil" to "home")), products = products)
        assertEquals(listOf("Broccoli"), list.items.map { it.name })
        assertEquals(setOf("Salt", "Olive oil"), list.onHand.toSet())

        // Moving an item back to a real store is the user's call, and wins.
        val moved = builder.build(demands, RoutingRules("walmart"), products = products, storeOverrides = mapOf("salt" to "walmart"))
        assertTrue(moved.items.any { it.name == "Salt" && it.storeId == "walmart" })
    }
}
