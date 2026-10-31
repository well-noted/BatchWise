package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.cart.CartPush
import io.github.wellnoted.batchwise.core.cart.CartRoute
import io.github.wellnoted.batchwise.core.cart.CartRouting
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stores on and off, and which cart each shopping-list store reaches. */
class KrogerRoutingTest {
    private class FakeServer(private val cartReply: () -> String) : SyncTransport {
        val posts = mutableListOf<Pair<String, String>>()
        override fun get(path: String) = error("unexpected GET $path")
        override fun post(path: String, body: String): String {
            posts += path to body
            return cartReply()
        }
    }

    /** Rice (2 lb bag at Walmart) and chicken (1 lb tray at Kroger), planned for two dinners. */
    private fun planned(): Triple<Store, AppCatalog, RangeList> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0))))
        val bowl = Recipe(
            "r1", "Bowl", 2.0,
            listOf(
                RecipeIngredient("Chicken", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN),
                RecipeIngredient("Rice", "usda:2", 500.0, MeasureUnit.G, role = Role.CARB),
            ),
        )
        store.commit("Recipe", listOf(Change.UpsertRecipe(bowl)))
        Planning.saveAll(store, listOf("2026-10-20", "2026-10-21").map { Planning.entry(it, "dinner", "r1", listOf(Attendee("thomas"))) }, "Bowl")
        StoreSwitches.set(store, "kroger", true)
        store.commit(
            "Map",
            listOf(
                Change.UpsertProduct(Product("usda:2", "walmart", "Great Value Rice 2 lb", Quantity(2.0, MeasureUnit.LB), sku = "10315399")),
                Change.UpsertProduct(Product("usda:1", "kroger", "Kroger Chicken 1 lb", Quantity(1.0, MeasureUnit.LB), sku = "0001111000010")),
                // Rice is mappable at both stores: a food may be mapped at each.
                Change.UpsertProduct(Product("usda:2", "kroger", "Kroger Rice 2 lb", Quantity(2.0, MeasureUnit.LB), sku = "0001111000020")),
                Change.RouteFood("usda:1", "kroger"),
            ),
        )
        return Triple(store, catalog, RangeList.build(store, catalog, "2026-10-19", "2026-10-25"))
    }

    @Test
    fun eachStoreGroupRoutesToItsOwnCart() {
        val (_, _, list) = planned()
        val carts = CartRouting.cartStores(list.list.items, list.household)
        assertEquals(setOf("walmart" to CartRoute.WALMART_LINKS, "kroger" to CartRoute.KROGER_API), carts.map { it.first.id to it.second }.toSet())
        assertEquals("kroger", list.list.items.first { it.foodId == "usda:1" }.storeId)
        assertEquals("walmart", list.list.items.first { it.foodId == "usda:2" }.storeId)
    }

    @Test
    fun krogerOffLeavesTheWalmartCartAloneAndHidesKrogerLists() {
        val (store, catalog, _) = planned()
        assertNotNull(StoreSwitches.set(store, "kroger", false))
        val list = RangeList.build(store, catalog, "2026-10-19", "2026-10-25")
        // Chicken still routes to a store called kroger, but with Kroger off it has no cart button.
        assertEquals(listOf("walmart"), CartRouting.cartStores(list.list.items, list.household).map { it.first.id })
        assertNull(CartRouting.routeFor("kroger", list.household))
    }

    @Test
    fun anOtherStoreHasNoCartButton() {
        val (store, catalog, _) = planned()
        val hmart = Stores.add(store, "H Mart")
        store.commit("Rice at H Mart", listOf(Change.RouteFood("usda:2", hmart)))
        val list = RangeList.build(store, catalog, "2026-10-19", "2026-10-25")
        val ids = CartRouting.cartStores(list.list.items, list.household).map { it.first.id }
        assertFalse("h-mart" in ids)
        assertTrue("kroger" in ids)
    }

    @Test
    fun storeSwitchesKeepOneCartStoreAndMoveTheDefault() {
        val store = memoryStore()
        val start = store.household() ?: io.github.wellnoted.batchwise.core.household.Household()
        assertTrue(StoreSwitches.isOn(start, "walmart"))
        assertFalse(StoreSwitches.isOn(start, "kroger"))
        assertNull(StoreSwitches.set(store, "walmart", false), "the last cart store can't be turned off")

        val on = StoreSwitches.set(store, "kroger", true)
        assertNotNull(on)
        assertNull(StoreSwitches.set(store, "kroger", true), "already on")
        assertTrue(StoreSwitches.isOn(store.household()!!, "kroger") && StoreSwitches.isOn(store.household()!!, "walmart"))

        val off = StoreSwitches.set(store, "walmart", false)
        assertNotNull(off)
        val h = store.household()!!
        assertFalse(StoreSwitches.isOn(h, "walmart"))
        assertEquals("kroger", h.routing.defaultStoreId, "unrouted foods go to a store that is still on")

        store.undo(off!!)
        assertTrue(StoreSwitches.isOn(store.household()!!, "walmart"))
        assertEquals("walmart", store.household()!!.routing.defaultStoreId)
    }

    @Test
    fun krogerSendRemembersWhatWasAddedAndSendsOnlyTheDifference() {
        val (store, _, list) = planned()
        val items = list.list.items.filter { it.storeId == "kroger" }
        val server = FakeServer { """{"status":"added","count":1}""" }
        val client = KrogerClient(server)

        val first = client.send(items, list.key, store.cartPush("kroger", list.key), store::setCartPush)
        assertEquals(KrogerSendStatus.ADDED, first.status)
        val (path, body) = server.posts.single()
        assertEquals("/kroger/cart", path)
        assertTrue("0001111000010" in body, body)
        val saved = store.cartPush("kroger", list.key)
        assertNotNull(saved)
        assertEquals(first.lines.associate { it.sku to it.quantity }, saved.quantities)

        // Same list again: nothing new, and the server isn't called.
        val again = client.send(items, list.key, store.cartPush("kroger", list.key), store::setCartPush)
        assertEquals(KrogerSendStatus.NOTHING_NEW, again.status)
        assertEquals(1, server.posts.size)
    }

    @Test
    fun krogerNotConnectedIsASeparateStateAndRemembersNothing() {
        val (store, _, list) = planned()
        val items = list.list.items.filter { it.storeId == "kroger" }
        val client = KrogerClient(object : SyncTransport {
            override fun get(path: String) = error("no")
            override fun post(path: String, body: String): String = throw SyncHttpException(409, """{"status":"not_connected"}""")
        })
        val r = client.send(items, list.key, null, store::setCartPush)
        assertEquals(KrogerSendStatus.NOT_CONNECTED, r.status)
        assertTrue(r.lines.isNotEmpty())
        assertNull(store.cartPush("kroger", list.key))
    }

    @Test
    fun anUnmappedKrogerItemIsListedNotSent() {
        val (store, _, list) = planned()
        store.commit("Unmap", listOf(Change.DeleteProduct("usda:1", "kroger")))
        val rebuilt = RangeList.build(store, AppCatalog(store, testFoods()), "2026-10-19", "2026-10-25")
        val server = FakeServer { "{}" }
        val r = KrogerClient(server).send(rebuilt.list.items.filter { it.storeId == "kroger" }, rebuilt.key, null as CartPush?, store::setCartPush)
        assertEquals(KrogerSendStatus.NOTHING_NEW, r.status)
        assertTrue(r.unmapped.isNotEmpty())
        assertTrue(server.posts.isEmpty())
    }
}
