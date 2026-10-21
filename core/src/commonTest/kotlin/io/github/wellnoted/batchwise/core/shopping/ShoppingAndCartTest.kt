package io.github.wellnoted.batchwise.core.shopping

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.cart.CartHandoff
import io.github.wellnoted.batchwise.core.cart.CartLine
import io.github.wellnoted.batchwise.core.cart.WalmartLinkCart
import io.github.wellnoted.batchwise.core.cart.WalmartLinkConfig
import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShoppingListTest {
    private val builder = ShoppingListBuilder(Fixtures.catalog)
    private val rules = RoutingRules("walmart", byFood = mapOf("gochujang" to "hmart"))

    @Test
    fun extraItemsJoinTheListWithoutBeingCancelledByInventory() {
        val extras = listOf(
            ExtraItem("x1", "Toilet paper", quantity = Quantity(1.0, MeasureUnit.ITEM), section = "Household", note = "the 12-pack"),
            ExtraItem("x2", "Chicken breast", foodId = "chicken", quantity = Quantity(500.0, MeasureUnit.G)),
            ExtraItem("x3", "Birthday candles", storeId = "target"),
            ExtraItem("x4", "Party snacks", forDate = "2026-11-02"),
        )
        assertEquals(listOf("x1", "x2", "x3"), extras.filter { it.appliesTo("2026-10-19", "2026-10-25") }.map { it.id })

        val list = builder.build(
            demands = listOf(Demand("Chicken breast", "chicken", Quantity(300.0, MeasureUnit.G), "mon-dinner")) +
                extras.filter { it.appliesTo("2026-10-19", "2026-10-25") }.map { it.toDemand() },
            rules = rules,
            inventory = listOf(Stock("chicken", 400.0)),
        )
        val chicken = list.items.single { it.foodId == "chicken" }
        assertEquals(500.0, chicken.neededGrams!!, 1e-9, "the recipe's 300 g is in stock; the 500 g asked for isn't cancelled")
        assertEquals(listOf("mon-dinner", "extra:x2"), chicken.sources)

        val paper = list.items.single { it.name == "Toilet paper" }
        assertEquals(Quantity(1.0, MeasureUnit.ITEM), paper.needed)
        assertEquals("Household", paper.section)
        assertEquals(listOf("the 12-pack"), paper.notes)
        assertFalse(paper.pantryCheck)

        val candles = list.items.single { it.name == "Birthday candles" }
        assertEquals("target", candles.storeId)
        assertFalse(candles.pantryCheck, "no quantity means buy some, not check the pantry")
    }

    @Test
    fun aggregatesSubtractsInventoryAndRoundsToPackages() {
        val list = builder.build(
            demands = listOf(
                Demand("Chicken breast", "chicken", Quantity(600.0, MeasureUnit.G), "mon-dinner"),
                Demand("Chicken breast", "chicken", Quantity(1.5, MeasureUnit.LB), "wed-lunch"),
            ),
            rules = rules,
            inventory = listOf(Stock("chicken", 200.0)),
            products = listOf(Product("chicken", "walmart", "Chicken breast 2.5 lb", Quantity(2.5, MeasureUnit.LB), sku = "111111")),
        )
        val item = list.items.single()
        assertEquals(600 + 1.5 * 453.59237 - 200, item.neededGrams!!, 1e-6)
        assertEquals(MeasureUnit.G, item.needed!!.unit) // mixed units fall back to grams
        assertEquals(1, item.packages)
        assertEquals(listOf("mon-dinner", "wed-lunch"), item.sources)
    }

    @Test
    fun routesStoresAndHonoursOverrides() {
        val demands = listOf(
            Demand("Gochujang", "gochujang", Quantity(30.0, MeasureUnit.G)),
            Demand("Broccoli", "broccoli", Quantity(400.0, MeasureUnit.G)),
        )
        val grouped = builder.build(demands, rules).grouped()
        assertEquals(setOf("hmart", "walmart"), grouped.keys)
        assertEquals("Gochujang", grouped.getValue("hmart").getValue("International").single().name)

        val moved = builder.build(demands, rules, storeOverrides = mapOf("broccoli" to "hmart")).grouped()
        assertEquals(setOf("hmart"), moved.keys)
    }

    @Test
    fun unmatchedAndUnmeasuredItems() {
        val list = builder.build(
            listOf(
                Demand("Fresh basil", quantity = Quantity(1.0, MeasureUnit.CUP)),
                Demand("fresh  Basil", quantity = Quantity(0.5, MeasureUnit.CUP)),
                Demand("Black pepper"),
                Demand("Salt", "salt", Quantity(1.0, MeasureUnit.TSP)),
            ),
            rules,
            inventory = listOf(Stock("salt", 500.0)),
        )
        val basil = list.items.first { it.name == "Fresh basil" }
        assertEquals(Quantity(1.5, MeasureUnit.CUP), basil.needed)
        assertTrue(list.items.first { it.name == "Black pepper" }.pantryCheck)
        assertEquals(listOf("Salt"), list.coveredByInventory)

        val ignoring = builder.build(listOf(Demand("Salt", "salt", Quantity(1.0, MeasureUnit.TSP))), rules,
            inventory = listOf(Stock("salt", 500.0)), subtractInventory = false)
        assertEquals(1, ignoring.items.size)
    }

    @Test
    fun countProductsRoundByCount() {
        val list = builder.build(
            listOf(Demand("Eggs", "egg", Quantity(14.0, MeasureUnit.ITEM))),
            rules,
            products = listOf(Product("egg", "walmart", "Large eggs, 12 ct", Quantity(12.0, MeasureUnit.ITEM), sku = "222")),
        )
        assertEquals(2, list.items.single().packages)
        assertEquals(Quantity(14.0, MeasureUnit.ITEM), list.items.single().needed)
    }

    @Test
    fun dietRulesFlagFoods() {
        assertFalse(DietRule.VEGETARIAN.allows(Fixtures.chicken))
        assertTrue(DietRule.VEGETARIAN.allows(Fixtures.egg))
        assertFalse(DietRule.VEGAN.allows(Fixtures.egg))
        assertFalse(DietRule.GLUTEN_FREE.allows(Fixtures.gochujang))
    }
}

class WalmartCartTest {
    @Test
    fun extractsItemIds() {
        assertEquals("145051970", WalmartLinkCart.itemIdFrom("https://www.walmart.com/ip/Great-Value-Large-White-Eggs-12-Count/145051970"))
        assertEquals("145051970", WalmartLinkCart.itemIdFrom("https://www.walmart.com/ip/145051970?athbdg=L1600"))
        assertEquals("10450114", WalmartLinkCart.itemIdFrom("walmart.com/ip/Bananas/10450114#reviews"))
        assertEquals("10450114", WalmartLinkCart.itemIdFrom(" 10450114 "))
        assertNull(WalmartLinkCart.itemIdFrom("https://www.walmart.com/browse/food"))
        assertNull(WalmartLinkCart.itemIdFrom("https://example.com/ip/x/12345678"))
    }

    @Test
    fun buildsChunkedLinks() {
        val cart = WalmartLinkCart(WalmartLinkConfig(maxItemsPerLink = 2))
        val h = cart.handoff(listOf(CartLine("1001", 1, "a"), CartLine("1002", 3, "b"), CartLine("1001", 1, "a"), CartLine("1003", 1, "c")))
        assertIs<CartHandoff.OpenUrls>(h)
        assertEquals(
            listOf(
                "https://affil.walmart.com/cart/addToCart?items=1001|2,1002|3",
                "https://affil.walmart.com/cart/addToCart?items=1003|1",
            ),
            h.urls,
        )
        val encoded = WalmartLinkCart(WalmartLinkConfig(encodePipe = true)).handoff(listOf(CartLine("1", 1, "a"))) as CartHandoff.OpenUrls
        assertTrue(encoded.urls.single().endsWith("items=1%7C1"))
        assertIs<CartHandoff.Unsupported>(cart.handoff(emptyList()))
    }

    @Test
    fun linesFromListItems() {
        val list = ShoppingListBuilder(Fixtures.catalog).build(
            listOf(Demand("Eggs", "egg", Quantity(14.0, MeasureUnit.ITEM)), Demand("Broccoli", "broccoli", Quantity(300.0, MeasureUnit.G))),
            RoutingRules("walmart"),
            products = listOf(Product("egg", "walmart", "Eggs 12 ct", Quantity(12.0, MeasureUnit.ITEM), sku = "222")),
        )
        val (lines, unmapped) = WalmartLinkCart().linesFor(list.items)
        assertEquals(listOf(CartLine("222", 2, "Egg")), lines)
        assertEquals(listOf("Broccoli"), unmapped)
    }
}
