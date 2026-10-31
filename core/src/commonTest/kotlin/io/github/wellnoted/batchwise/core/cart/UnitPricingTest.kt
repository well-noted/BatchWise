package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.units.UnitSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UnitPricingTest {
    private fun norm(cents: Long, amount: Double, unit: MeasureUnit) = UnitPricing.normalize(cents, Quantity(amount, unit))

    @Test
    fun weightNormalizesToPerOzAndPerLb() {
        val oz = norm(200, 16.0, MeasureUnit.OZ)!!
        assertEquals(SizeKind.WEIGHT, oz.kind)
        assertEquals(UnitPriceUnit.OZ, oz.unit)
        assertEquals(12.5, oz.cents, 1e-9)
        assertEquals(200.0, oz.perLbCents!!, 1e-9)
        val lb = norm(398, 2.0, MeasureUnit.LB)!!
        assertEquals(398 / 32.0, lb.cents, 1e-9) // same kind and unit as the oz size, so they compare directly
        assertEquals(199.0, lb.perLbCents!!, 1e-9)
        assertEquals(1000 / (1000 / 28.349523125), norm(1000, 1.0, MeasureUnit.KG)!!.cents, 1e-9) // metric sizes land on the same per-oz scale
    }

    @Test
    fun volumeAndCountNormalize() {
        val v = norm(256, 64.0, MeasureUnit.FL_OZ)!!
        assertEquals(SizeKind.VOLUME, v.kind)
        assertEquals(4.0, v.cents, 1e-9)
        assertNull(v.perLbCents)
        assertEquals(UnitPriceUnit.FL_OZ, norm(100, 1.0, MeasureUnit.L)!!.unit)
        val c = norm(360, 18.0, MeasureUnit.ITEM)!!
        assertEquals(SizeKind.COUNT, c.kind)
        assertEquals(20.0, c.cents, 1e-9)
    }

    @Test
    fun multipacksMultiplyTheEachSize() {
        assertEquals(Quantity(32.0, MeasureUnit.OZ), PackageSize.parse("Tuna, 4 x 8 oz"))
        assertEquals(Quantity(72.0, MeasureUnit.FL_OZ), PackageSize.parse("Soda 6 pack of 12 fl oz"))
        assertEquals(Quantity(32.0, MeasureUnit.OZ), PackageSize.parse("Yogurt 4 pk, 8 oz"))
        assertEquals(Quantity(24.0, MeasureUnit.ITEM), PackageSize.parse("Snack Bars 4 x 6 ct"))
        assertEquals(Quantity(24.0, MeasureUnit.OZ), PackageSize.parse("Peanut Butter, 16 oz (2 lb deal) 24 oz")) // still last-wins
        assertEquals(4.0, norm(128, 32.0, MeasureUnit.OZ)!!.cents, 1e-9)
    }

    @Test
    fun unparseableOrMissingGivesNull() {
        assertNull(PackageSize.parse("Fresh Jalapeño Pepper, Each"))
        assertNull(UnitPricing.normalize(300, null))
        assertNull(UnitPricing.normalize(null, Quantity(16.0, MeasureUnit.OZ)))
        assertNull(norm(300, 0.0, MeasureUnit.OZ))
    }

    @Test
    fun kindsAreNeverMixedWhenSorting() {
        // (name, price): relevance order starts with a count item, so counts come first and weights after, each cheapest first.
        val items = listOf(
            "eggs 12" to norm(300, 12.0, MeasureUnit.ITEM),
            "flour 5lb" to norm(400, 5.0, MeasureUnit.LB),
            "mystery" to null,
            "eggs 18" to norm(360, 18.0, MeasureUnit.ITEM),
            "flour 2lb" to norm(300, 2.0, MeasureUnit.LB),
        )
        val sorted = UnitPricing.sortByUnitPrice(items) { it.second }.map { it.first }
        assertEquals(listOf("eggs 18", "eggs 12", "flour 5lb", "flour 2lb", "mystery"), sorted)
    }

    @Test
    fun groupsSizesOfOneLineAndMarksBestInStock() {
        class P(val name: String, val cents: Long, val size: Quantity?, val stock: Boolean?)
        val items = listOf(
            P("Great Value Long Grain Rice, 2 lb", 200, Quantity(2.0, MeasureUnit.LB), true),
            P("Basmati Rice 5 lb", 900, Quantity(5.0, MeasureUnit.LB), true),
            P("Great Value Long Grain Rice, 20 lb", 1000, Quantity(20.0, MeasureUnit.LB), false),
            P("Great Value Long Grain Rice, 5 lb", 400, Quantity(5.0, MeasureUnit.LB), true),
        )
        val groups = UnitPricing.groupSizes(items, { it.name }, { UnitPricing.normalize(it.cents, it.size) }, { it.stock })
        assertEquals(2, groups.size)
        val gv = groups[0]
        assertEquals("great value long grain rice", gv.line)
        assertEquals(listOf(20, 5, 2), gv.members.map { it.size!!.amount.toInt() }) // cheapest per oz first, even out of stock
        assertEquals(1, gv.bestIndex) // the 20 lb is out of stock
        assertEquals(0, groups[1].bestIndex)
        assertEquals(UnitPricing.lineKey("Marketside Spinach 10 oz"), UnitPricing.lineKey("Marketside Spinach, 16 oz"))
        assertEquals(UnitPricing.lineKey("Soda 6 pack of 12 fl oz"), UnitPricing.lineKey("Soda 12 pack of 12 fl oz"))
    }

    @Test
    fun noBestSizeWhenNothingIsPriced() {
        val g = UnitPricing.groupSizes(listOf("Mystery Eggs"), { it }, { null }, { true }).single()
        assertNull(g.bestIndex)
    }

    @Test
    fun stalenessUsesAFourteenDayThreshold() {
        assertEquals(14, UnitPricing.STALE_AFTER_DAYS)
        assertEquals(0, UnitPricing.daysBetween("2026-10-30", "2026-10-30"))
        assertEquals(14, UnitPricing.daysBetween("2026-10-16", "2026-10-30"))
        assertEquals(1, UnitPricing.daysBetween("2026-02-28", "2026-03-01"))
        assertEquals(2, UnitPricing.daysBetween("2024-02-28", "2024-03-01")) // leap year
        assertFalse(UnitPricing.isStale("2026-10-16", "2026-10-30"))
        assertTrue(UnitPricing.isStale("2026-10-15", "2026-10-30"))
        assertTrue(UnitPricing.isStale(null, "2026-10-30"))
        assertTrue(UnitPricing.isStale("garbage", "2026-10-30"))
    }

    @Test
    fun textFollowsTheUnitPreference() {
        val oz = norm(200, 16.0, MeasureUnit.OZ)!!
        assertEquals("$0.125/oz ($2.00/lb)", UnitPricing.unitText(oz, UnitSystem.US))
        assertEquals("$0.441/100 g", UnitPricing.unitText(oz, UnitSystem.METRIC))
        val vol = norm(256, 64.0, MeasureUnit.FL_OZ)!!
        assertEquals("$0.04/fl oz", UnitPricing.unitText(vol, UnitSystem.US))
        assertEquals("$0.135/100 ml", UnitPricing.unitText(vol, UnitSystem.METRIC))
        assertEquals("$0.20/count", UnitPricing.unitText(norm(360, 18.0, MeasureUnit.ITEM)!!, UnitSystem.METRIC))
        assertEquals("2 lb", UnitPricing.sizeText(Quantity(32.0, MeasureUnit.OZ), UnitSystem.US))
        assertEquals("12 oz", UnitPricing.sizeText(Quantity(12.0, MeasureUnit.OZ), UnitSystem.US))
        assertEquals("907.18 g", UnitPricing.sizeText(Quantity(2.0, MeasureUnit.LB), UnitSystem.METRIC))
        assertEquals("1.89 L", UnitPricing.sizeText(Quantity(64.0, MeasureUnit.FL_OZ), UnitSystem.METRIC))
        assertEquals("18 count", UnitPricing.sizeText(Quantity(18.0, MeasureUnit.ITEM), UnitSystem.US))
        assertNotNull(oz)
    }
}
