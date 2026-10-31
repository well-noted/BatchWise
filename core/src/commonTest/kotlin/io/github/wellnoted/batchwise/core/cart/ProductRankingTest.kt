package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProductRankingTest {
    private fun q(sku: String, name: String, cents: Long?, size: Quantity?, store: Boolean = false, stock: Boolean? = true, brand: String? = null) =
        ProductQuote(sku, name, cents, stock, brand = brand, packageQuantity = size, storeBrand = store)

    private val results = listOf(
        q("a", "Heinz Ketchup 38 oz", 450, Quantity(38.0, MeasureUnit.OZ), brand = "Heinz"),
        q("b", "Great Value Ketchup 20 oz", 150, Quantity(20.0, MeasureUnit.OZ), store = true),
        q("c", "Great Value Ketchup 64 oz", 300, Quantity(64.0, MeasureUnit.OZ), store = true, stock = false),
        q("d", "Organic Ketchup", null, null),
        q("e", "Hunt's Ketchup 32 oz", 200, Quantity(32.0, MeasureUnit.OZ), brand = "Hunt's"),
    )
    private fun skus(rule: ProductRule) = ProductRanking.rank(results, rule).map { it.quote.sku }

    @Test
    fun neutralKeepsSearchOrderAndOnlyMovesOutOfStockDown() {
        assertTrue(ProductRule().isNeutral)
        assertEquals(listOf("a", "b", "d", "e", "c"), skus(ProductRule()))
    }

    @Test
    fun storeBrandIsAPreferenceNotAFilter() {
        assertEquals(listOf("b", "c", "a", "d", "e"), skus(ProductRule(brand = "store")))
        // No store brand in the results: nothing is promoted, and the reason says so.
        val none = ProductRanking.rank(results.filter { !it.storeBrand }, ProductRule(brand = "store"))
        assertEquals(listOf("a", "d", "e"), none.map { it.quote.sku })
        assertTrue(none.all { r -> r.reasons.any { "did not decide" in it } })
    }

    @Test
    fun storeBrandThenCheapestPerUnit() {
        val r = ProductRanking.rank(results, ProductRule(brand = "store", sort = "unit_price"))
        // Store brands first; the rest by unit price (Hunt's 6.25 c/oz, Heinz 11.8 c/oz), unpriced last.
        assertEquals(listOf("b", "c", "e", "a", "d"), r.map { it.quote.sku })
        assertTrue(r.first { it.quote.sku == "d" }.reasons.any { "no unit price" in it })
    }

    @Test
    fun cheapestPerUnitAloneSizeLimitsAndStock() {
        assertEquals(listOf("e", "b", "a", "d", "c"), skus(ProductRule(sort = "unit_price")), "out of stock last")
        assertEquals(listOf("b", "d", "e"), skus(ProductRule(maxPackage = Quantity(32.0, MeasureUnit.OZ))), "38 and 64 oz dropped, unknown size kept")
        assertEquals(listOf("a", "d", "e", "c"), skus(ProductRule(minPackage = Quantity(30.0, MeasureUnit.OZ))))
        assertEquals(listOf("a", "b", "d", "e"), skus(ProductRule(inStock = true)))
    }

    @Test
    fun brandNameRuleMatchesTheBrand() {
        assertEquals(listOf("e", "a", "b", "d", "c"), skus(ProductRule(brand = "hunt")))
    }

    @Test
    fun differentKindsAreNeverComparedByUnitPrice() {
        val mixed = listOf(
            q("w", "Rice 2 lb", 400, Quantity(2.0, MeasureUnit.LB)),
            q("v", "Rice vinegar 12 fl oz", 100, Quantity(12.0, MeasureUnit.FL_OZ)),
            q("x", "Rice 5 lb", 700, Quantity(5.0, MeasureUnit.LB)),
        )
        // Weight comes first because it is the first kind in search order; the volume item is not interleaved by price.
        assertEquals(listOf("x", "w", "v"), ProductRanking.rank(mixed, ProductRule(sort = "unit_price")).map { it.quote.sku })
    }
}
