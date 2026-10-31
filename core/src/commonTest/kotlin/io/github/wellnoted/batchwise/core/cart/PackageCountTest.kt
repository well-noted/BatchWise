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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PackageCountTest {
    private fun q(a: Double, u: MeasureUnit) = Quantity(a, u)

    @Test
    fun exactMultiplesAndRoundingUp() {
        assertEquals(2, PackageCount.of(q(1000.0, MeasureUnit.G), q(500.0, MeasureUnit.G)).packages)
        assertEquals(3, PackageCount.of(q(1001.0, MeasureUnit.G), q(500.0, MeasureUnit.G)).packages)
        assertEquals(1, PackageCount.of(q(1.0, MeasureUnit.G), q(500.0, MeasureUnit.G)).packages)
    }

    @Test
    fun convertsBetweenUnitsOfOneKind() {
        // 2.5 lb = 1133.98 g needs two 16 oz (453.6 g) packs → 3
        assertEquals(3, PackageCount.of(q(2.5, MeasureUnit.LB), q(16.0, MeasureUnit.OZ)).packages)
        assertEquals(3, PackageCount.of(q(1.0, MeasureUnit.L), q(16.0, MeasureUnit.FL_OZ)).packages)
    }

    @Test
    fun multipacksAndCountItems() {
        assertEquals(2, PackageCount.of(q(14.0, MeasureUnit.ITEM), q(12.0, MeasureUnit.ITEM)).packages)
        assertEquals(2, PackageCount.of(q(7.0, MeasureUnit.ITEM), q(6.0, MeasureUnit.ITEM)).packages, "a 6-pack is 6 items")
        assertEquals(4, PackageCount.of(q(4.0, MeasureUnit.ITEM), q(1.0, MeasureUnit.ITEM)).packages)
    }

    @Test
    fun usesFoodWeightsAcrossKinds() {
        // an egg weighs 50 g in the fixtures; 14 eggs against a 500 g carton of liquid eggs
        val egg = Fixtures.egg
        val perEgg = egg.grams(q(1.0, MeasureUnit.ITEM))!!
        val n = PackageCount.of(q(14.0, MeasureUnit.ITEM), q(perEgg * 12, MeasureUnit.G), egg)
        assertEquals(2, n.packages)
    }

    @Test
    fun zeroNeedIsZeroPackages() {
        assertEquals(PackageCount(0), PackageCount.of(q(0.0, MeasureUnit.G), q(500.0, MeasureUnit.G)))
    }

    @Test
    fun unknownSizeIsFlagged() {
        val r = PackageCount.of(q(300.0, MeasureUnit.G), q(0.0, MeasureUnit.ITEM))
        assertNull(r.packages)
        assertNotNull(r.uncertain)
    }

    @Test
    fun incompatibleUnitsAreFlaggedNotGuessed() {
        // grams needed, package sold per item, and no food to say what an item weighs
        val r = PackageCount.of(q(300.0, MeasureUnit.G), q(1.0, MeasureUnit.ITEM))
        assertNull(r.packages)
        assertTrue(r.uncertain!!.contains("can't compare"))
        // food known, but it has no weight for a can
        val r2 = PackageCount.of(q(300.0, MeasureUnit.G), q(1.0, MeasureUnit.CAN), Fixtures.chicken)
        assertNull(r2.packages)
    }
}

class CartQuantitiesTest {
    private val builder = ShoppingListBuilder(Fixtures.catalog)
    private val rules = RoutingRules("walmart")

    @Test
    fun cartCarriesPackageCountsFromTheList() {
        val list = builder.build(
            listOf(
                Demand("Eggs", "egg", Quantity(30.0, MeasureUnit.ITEM)),
                Demand("Chicken breast", "chicken", Quantity(3.0, MeasureUnit.LB)),
            ),
            rules,
            products = listOf(
                Product("egg", "walmart", "Large eggs, 12 ct", Quantity(12.0, MeasureUnit.ITEM), sku = "222222"),
                Product("chicken", "walmart", "Chicken breast 1 lb", Quantity(1.0, MeasureUnit.LB), sku = "111111"),
            ),
        )
        val cart = WalmartLinkCart()
        val (lines, unmapped) = cart.linesFor(list.items)
        assertTrue(unmapped.isEmpty())
        assertEquals(3, lines.single { it.sku == "222222" }.quantity)
        assertEquals(3, lines.single { it.sku == "111111" }.quantity)
        val url = (cart.handoff(lines) as CartHandoff.OpenUrls).urls.single()
        assertTrue("222222|3" in url && "111111|3" in url, url)
    }

    @Test
    fun uncertainLineSendsOneAndSaysWhy() {
        val list = builder.build(
            listOf(Demand("Chicken breast", "chicken", Quantity(900.0, MeasureUnit.G))),
            rules,
            products = listOf(Product("chicken", "walmart", "Chicken", Quantity(1.0, MeasureUnit.CAN), sku = "111111")),
        )
        val item = list.items.single()
        assertNull(item.packages)
        val (lines, _) = WalmartLinkCart().linesFor(list.items)
        assertEquals(1, lines.single().quantity)
        assertNotNull(lines.single().uncertain)
        // an explicit override wins and is not flagged
        val (over, _) = WalmartLinkCart().linesFor(list.items, mapOf("chicken" to 4))
        assertEquals(4, over.single().quantity)
        assertNull(over.single().uncertain)
        assertTrue(WalmartLinkCart().linesFor(list.items, mapOf("chicken" to 0)).first.isEmpty())
    }
}

class CartSplitNoteTest {
    @Test
    fun longListsSayTheyAreSplitWithTotals() {
        val lines = (1..5).map { CartLine("10000$it", 2, "Item $it") }
        val h = WalmartLinkCart(WalmartLinkConfig(maxItemsPerLink = 3)).handoff(lines) as CartHandoff.OpenUrls
        assertEquals(2, h.urls.size)
        val note = h.notes.first()
        assertTrue("2 links" in note && "5 products, 10 units" in note && "link 1: 3 products, 6 units" in note, note)
        assertTrue(h.urls.all { "|2" in it })
    }
}
