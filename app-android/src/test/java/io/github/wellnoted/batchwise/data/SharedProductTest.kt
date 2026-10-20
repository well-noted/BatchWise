package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SharedProductTest {
    @Test
    fun readsWalmartAppShares() {
        val p = SharedProducts.parse("Pompeian Robust Extra Virgin Olive Oil, 68 fl oz - Walmart.com https://www.walmart.com/ip/Pompeian-Robust-Extra-Virgin-Olive-Oil-68-fl-oz/123456789")
        assertEquals("123456789", p.itemId)
        assertEquals("Pompeian Robust Extra Virgin Olive Oil, 68 fl oz", p.name)
        assertEquals(Quantity(68.0, MeasureUnit.FL_OZ), p.size)
    }

    @Test
    fun fallsBackToTheUrlForTheName() {
        val p = SharedProducts.parse("https://www.walmart.com/ip/Great-Value-Large-White-Eggs-12-Count/145051970?athbdg=L1600")
        assertEquals("145051970", p.itemId)
        assertEquals("Great Value Large White Eggs 12 Count", p.name)
        assertEquals(Quantity(12.0, MeasureUnit.ITEM), p.size)
    }

    @Test
    fun shortLinksHaveNoIdUntilResolved() {
        val p = SharedProducts.parse("Check out Great Value Brown Rice, 2 lb at Walmart! https://walmrt.us/3xYzAb")
        assertNull(p.itemId)
        assertEquals("https://walmrt.us/3xYzAb", p.url)
        assertEquals("Great Value Brown Rice, 2 lb", p.name)
        assertEquals(Quantity(2.0, MeasureUnit.LB), p.size)
    }

    @Test
    fun readsCommonSizes() {
        assertEquals(Quantity(32.0, MeasureUnit.OZ), SharedProducts.sizeFrom("Great Value Maple Syrup, 32 oz"))
        assertEquals(Quantity(1.5, MeasureUnit.L), SharedProducts.sizeFrom("Oat Milk 1.5 L"))
        assertEquals(Quantity(24.0, MeasureUnit.OZ), SharedProducts.sizeFrom("Daisy 2% Cottage Cheese, 24 oz"))
        assertNull(SharedProducts.sizeFrom("Fresh Dill Bunch"))
    }
}
