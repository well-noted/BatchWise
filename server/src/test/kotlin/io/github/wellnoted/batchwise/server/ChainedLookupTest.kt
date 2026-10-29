package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.inventory.BarcodeProduct
import io.github.wellnoted.batchwise.core.inventory.Gtin
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.foods.ChainedLookup
import io.github.wellnoted.batchwise.server.foods.LookupFailedException
import io.github.wellnoted.batchwise.server.foods.ProductLookup
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** The fallback order across sources, with invented products. */
class ChainedLookupTest {
    private val bottle = "0012345678905"
    private val asked = mutableListOf<String>()

    private fun source(name: String, vararg known: Pair<String, BarcodeProduct>) = ProductLookup { code ->
        asked += "$name:$code"
        known.toMap()[code]
    }

    private fun product(code: String, size: Quantity? = Quantity(750.0, MeasureUnit.ML)) = BarcodeProduct(code, "Test wine", unitSize = size)

    @Test
    fun fallsThroughToTheNextSource() = runBlocking<Unit> {
        val chain = ChainedLookup(listOf(source("off"), source("upc", bottle to product(bottle))))
        assertEquals("Test wine", chain.lookup(bottle)!!.name)
        // Open Food Facts was asked in both forms before UPCitemdb.
        assertEquals(listOf("off:$bottle", "off:012345678905", "upc:$bottle"), asked)
    }

    @Test
    fun aCaseFindsItsBottle() = runBlocking<Unit> {
        val unchecked = "1" + bottle.substring(0, 12)
        val caseCode = unchecked + Gtin.checkDigit(unchecked)
        val chain = ChainedLookup(listOf(source("off", bottle to product(bottle))))
        assertEquals(bottle, chain.lookup(caseCode)!!.barcode)
    }

    @Test
    fun aSizelessAnswerIsToppedUpFromTheNextSource() = runBlocking<Unit> {
        val sizeless = BarcodeProduct(bottle, "Wine", per100g = null, allergens = emptySet(), categories = listOf("Wines"))
        val chain = ChainedLookup(listOf(source("off", bottle to sizeless), source("upc", bottle to product(bottle))))
        val p = chain.lookup(bottle)!!
        assertEquals(Quantity(750.0, MeasureUnit.ML), p.unitSize)
        assertEquals("Wine", p.name) // the first source's name stands
        assertEquals(listOf("Wines"), p.categories)
        // Nothing better anywhere: the sizeless one is still an answer.
        val only = ChainedLookup(listOf(source("off", bottle to sizeless), source("upc")))
        assertNull(only.lookup(bottle)!!.unitSize)
    }

    @Test
    fun aSourceThatIsDownDoesNotHideTheOthers() = runBlocking<Unit> {
        val down = ProductLookup { throw LookupFailedException("busy") }
        assertEquals("Test wine", ChainedLookup(listOf(down, source("upc", bottle to product(bottle)))).lookup(bottle)!!.name)
        // Nobody found it and one was down: that's an error, not "unknown".
        assertFailsWith<LookupFailedException> { ChainedLookup(listOf(down, source("upc"))).lookup(bottle) }
        assertNull(ChainedLookup(listOf(source("off"), source("upc"))).lookup(bottle))
    }
}
