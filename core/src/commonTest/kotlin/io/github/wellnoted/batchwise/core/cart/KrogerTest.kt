package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.shopping.RoutingRules
import io.github.wellnoted.batchwise.core.shopping.Store
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Invented products in the shape of Kroger's `/v1/products` response. */
private val PRODUCTS = """
{"data":[
 {"productId":"0001111000001","upc":"0001111000001","brand":"Kroger","description":"Kroger® Large White Eggs",
  "items":[{"itemId":"0001111000001","size":"18 ct","soldBy":"UNIT","price":{"regular":3.6,"promo":0},
   "fulfillment":{"curbside":true,"delivery":false,"inStore":true,"shipToHome":false},"inventory":{"stockLevel":"HIGH"}}]},
 {"productId":"0002222000002","upc":"0002222000002","brand":"Simple Truth Organic","description":"Simple Truth Organic™ Long Grain Brown Rice",
  "items":[{"size":"32 oz","soldBy":"UNIT","price":{"regular":4.0,"promo":3.2},"inventory":{"stockLevel":"TEMPORARILY_OUT_OF_STOCK"}}]},
 {"productId":"0003333000003","brand":"Acme","description":"Acme Chicken Thighs 2 lb",
  "items":[{"size":"2 lb","soldBy":"WEIGHT","price":{"regular":6.0}}]},
 {"productId":"0004444000004","upc":"0004444000004","brand":"Acme","description":"Plain thing","items":[]},
 {"brand":"No identifiers"}
],"meta":{"pagination":{"total":5}}}
"""

private val LOCATIONS = """
{"data":[{"locationId":"01400441","chain":"KROGER","name":"Kroger - Test Town",
  "address":{"addressLine1":"1 Main St","city":"Testville","state":"OH","zipCode":"45202"}},
 {"locationId":"01400442","name":"Ralphs"},{"name":"no id"}]}
"""

class KrogerTest {
    @Test
    fun parsesProductsIntoTheSameQuoteShapeAsWalmart() {
        val q = KrogerApi.parseProducts(PRODUCTS)
        assertEquals(listOf("0001111000001", "0002222000002", "0003333000003", "0004444000004"), q.map { it.sku })

        val eggs = q[0]
        assertEquals("Kroger Large White Eggs", eggs.name) // ® removed
        assertEquals(360L, eggs.priceCents)
        assertEquals(Quantity(18.0, MeasureUnit.ITEM), eggs.packageQuantity)
        assertEquals(20.0, eggs.unitPriceCents!!, 1e-9)
        assertEquals(UnitPriceUnit.COUNT, eggs.unitPriceUnit)
        assertEquals(true, eggs.available)
        assertTrue(eggs.storeBrand)

        val rice = q[1]
        assertEquals(320L, rice.priceCents) // promo wins
        assertEquals(10.0, rice.unitPriceCents!!, 1e-9) // 320 / 32 oz
        assertEquals(UnitPriceUnit.OZ, rice.unitPriceUnit)
        assertEquals(false, rice.available)
        assertTrue(rice.storeBrand)

        val thighs = q[2] // no upc: falls back to productId; sold by weight, so no size from the price
        assertNull(thighs.packageQuantity)
        assertNull(thighs.unitPriceCents)
        assertFalse(thighs.storeBrand)

        val plain = q[3]
        assertNull(plain.priceCents)
        assertNull(plain.available)
    }

    @Test
    fun parsesLocations() {
        val l = KrogerApi.parseLocations(LOCATIONS)
        assertEquals(listOf("01400441", "01400442"), l.map { it.locationId })
        assertEquals("Kroger - Test Town", l[0].name)
        assertEquals("1 Main St, Testville, OH 45202", l[0].address)
        assertEquals("45202", l[0].zip)
        assertEquals("Ralphs", l[1].name)
    }

    @Test
    fun buildsTheCartBodyAndAuthorizeUrl() {
        val body = KrogerApi.cartBody(listOf(CartLine("0001111000001", 2, "Eggs"), CartLine("0002222000002", 1, "Rice")))
        assertEquals("""{"items":[{"upc":"0001111000001","quantity":2},{"upc":"0002222000002","quantity":1}]}""", body)

        val url = KrogerApi.authorizeUrl("https://api.kroger.com/", "id 1", "https://nas.example/api/kroger/callback", "st&te")
        assertEquals(
            "https://api.kroger.com/v1/connect/oauth2/authorize?scope=cart.basic%3Awrite&response_type=code&client_id=id%201" +
                "&redirect_uri=https%3A%2F%2Fnas.example%2Fapi%2Fkroger%2Fcallback&state=st%26te",
            url,
        )
    }

    @Test
    fun readsTokenRepliesWithoutPrintingThem() {
        val t = KrogerApi.parseToken("""{"access_token":"secret-a","refresh_token":"secret-r","expires_in":1800,"token_type":"bearer"}""")
        assertEquals("secret-a", t.accessToken)
        assertEquals("secret-r", t.refreshToken)
        assertEquals(1800, t.expiresInSeconds)
        assertFalse("secret" in t.toString())
    }

    private fun item(name: String, storeId: String, sku: String?, packages: Int?) = ListItem(
        key = name, name = name, foodId = "food:$name", storeId = storeId, section = "Other", neededGrams = 100.0, needed = null,
        product = sku?.let { Product("food:$name", storeId, name, Quantity(1.0, MeasureUnit.ITEM), sku = it) }, packages = packages,
    )

    @Test
    fun keepsLinesForTheKrogerStoreAndFlagsUnknownPackageCounts() {
        val (lines, unmapped) = KrogerCart().linesFor(
            listOf(item("eggs", "kroger", "0001", 2), item("rice", "kroger", "0002", null), item("salt", "kroger", null, 1)),
        )
        assertEquals(listOf("0001" to 2, "0002" to 1), lines.map { it.sku to it.quantity })
        assertEquals("package count unknown", lines[1].uncertain)
        assertEquals(listOf("salt"), unmapped)
    }

    @Test
    fun routesEachStoreToItsOwnProvider() {
        val both = Household(stores = listOf(CartRouting.WALMART, CartRouting.KROGER, Store("h-mart", "H Mart")))
        assertEquals(CartRoute.WALMART_LINKS, CartRouting.routeFor("walmart", both))
        assertEquals(CartRoute.KROGER_API, CartRouting.routeFor("kroger", both))
        assertNull(CartRouting.routeFor("h-mart", both)) // listed, no cart provider: no button
        assertNull(CartRouting.routeFor("costco", both)) // not listed at all

        val items = listOf(item("a", "walmart", "1", 1), item("b", "kroger", "2", 1), item("c", "h-mart", null, 1), item("d", "kroger", "3", 1))
        assertEquals(listOf("walmart", "kroger"), CartRouting.cartStores(items, both).map { it.first.id })
    }

    @Test
    fun krogerOffMeansWalmartOnlyAsBefore() {
        val h = Household() // default household: Walmart only
        assertEquals(CartRoute.WALMART_LINKS, CartRouting.routeFor("walmart", h))
        assertNull(CartRouting.routeFor("kroger", h))
        assertFalse(CartRouting.isOn(h, "kroger"))
        assertEquals("walmart", CartRouting.primarySearchStore(h))
    }

    @Test
    fun primarySearchStoreFollowsTheDefaultStore() {
        val base = Household(stores = listOf(CartRouting.WALMART, CartRouting.KROGER))
        assertEquals("walmart", CartRouting.primarySearchStore(base)) // default routing store is walmart
        val kroger = base.copy(routing = RoutingRules(defaultStoreId = "kroger"))
        assertEquals("kroger", CartRouting.primarySearchStore(kroger))
        val noDefaultProvider = base.copy(routing = RoutingRules(defaultStoreId = "h-mart"))
        assertEquals("walmart", CartRouting.primarySearchStore(noDefaultProvider)) // first listed store with a provider
        assertEquals("walmart", CartRouting.primarySearchStore(Household(stores = emptyList())))
    }
}
