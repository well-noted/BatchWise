package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Invented products, in the shape of UPCitemdb responses. */
class GtinAndUpcItemDbTest {
    private val bottle = "0012345678905"

    @Test
    fun checksDigits() {
        assertTrue(Gtin.isValid(bottle))
        assertFalse(Gtin.isValid("0012345678906"))
        assertTrue(Gtin.isValid("036000291452")) // the textbook UPC-A
    }

    @Test
    fun triesTheOtherFormsOfACode() {
        // UPC-A scanned: also as EAN-13.
        assertEquals(listOf("036000291452", "0036000291452"), Gtin.candidates("036000291452"))
        // EAN-13 with a leading zero: also as UPC-A.
        assertEquals(listOf(bottle, "012345678905"), Gtin.candidates(bottle))
    }

    @Test
    fun unwrapsACaseToItsBottle() {
        // Indicator digit 1, the bottle's first twelve digits, a fresh check digit.
        val unchecked = "1" + bottle.substring(0, 12)
        val caseCode = unchecked + Gtin.checkDigit(unchecked)
        assertEquals(14, caseCode.length)
        assertTrue(Gtin.isValid(caseCode), caseCode)
        assertTrue(bottle in Gtin.candidates(caseCode), Gtin.candidates(caseCode).toString())
        // A bad check digit isn't unwrapped: it was probably misread.
        val bad = caseCode.dropLast(1) + ((caseCode.last() - '0' + 1) % 10)
        assertEquals(listOf(bad), Gtin.candidates(bad))
    }

    @Test
    fun readsABeerPack() {
        val body = """{"code":"OK","total":1,"items":[{"ean":"0018200007712","title":"Budweiser Beer Bottles 12 oz, 12 pk","brand":"Budweiser","size":"","category":"Food, Beverages & Tobacco > Beverages > Alcoholic Beverages > Beer","images":["https://images.example/bud.jpg","http://insecure.example/x.jpg"]}]}"""
        val p = UpcItemDb.parse(body)!!
        assertEquals("0018200007712", p.barcode)
        assertEquals("Budweiser Beer Bottles 12 oz, 12 pk", p.displayName)
        assertEquals(Quantity(12.0, MeasureUnit.OZ), p.unitSize)
        assertEquals(12, p.packCount)
        assertEquals("Beer", p.categories.last())
        assertEquals("https://images.example/bud.jpg", p.imageUrl)
    }

    @Test
    fun readsAWineBottleAndPrefersItsSizeField() {
        val body = """{"code":"OK","total":1,"items":[{"ean":"0018341751055","title":"Barefoot Cellars Chardonnay Wine, White Wine, 750 mL","brand":"Barefoot","size":"750 ml"}]}"""
        val p = UpcItemDb.parse(body)!!
        assertEquals(Quantity(750.0, MeasureUnit.ML), p.unitSize)
        assertEquals(1, p.packCount)
        assertEquals("Barefoot Cellars Chardonnay Wine, White Wine, 750 mL", p.displayName)
    }

    @Test
    fun noItemsIsUnknown() {
        assertNull(UpcItemDb.parse("""{"code":"OK","total":0,"items":[]}"""))
        assertNull(UpcItemDb.parse("not json"))
    }
}
