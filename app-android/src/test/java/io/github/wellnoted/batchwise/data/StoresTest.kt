package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.cart.WalmartLinkCart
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
import kotlin.test.assertTrue

class StoresTest {
    @Test
    fun oneFoodMappedAtTwoStoresFollowsItsRoute() {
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

        // Rice is mapped at Walmart (2 lb bag) and at H Mart (10 lb bag).
        store.commit(
            "Map rice",
            listOf(
                Change.UpsertProduct(Product("usda:2", "walmart", "Great Value Long Grain Rice 2 lb", Quantity(2.0, MeasureUnit.LB), sku = "10315399")),
                Change.UpsertProduct(Product("usda:2", "h-mart", "Nishiki Rice 10 lb", Quantity(10.0, MeasureUnit.LB))),
            ),
        )
        fun rice() = RangeList.build(store, catalog, "2026-10-19", "2026-10-25").list.items.first { it.foodId == "usda:2" }
        assertEquals("walmart", rice().storeId)
        assertEquals("Great Value Long Grain Rice 2 lb", rice().product?.name)

        // Thomas adds H Mart and moves rice there.
        val hmart = Stores.add(store, "H Mart")
        assertEquals("h-mart", hmart)
        val route = store.commit("Buy rice at H Mart", listOf(Change.RouteFood("usda:2", hmart)))!!
        val list = RangeList.build(store, catalog, "2026-10-19", "2026-10-25")
        val moved = list.list.items.first { it.foodId == "usda:2" }
        assertEquals("h-mart", moved.storeId)
        assertEquals("Nishiki Rice 10 lb", moved.product?.name, "uses the H Mart package size")
        assertEquals(1, moved.packages)
        assertEquals(setOf("H Mart", "Walmart"), list.grouped().keys)
        assertTrue(list.stores.any { it.id == "h-mart" && it.name == "H Mart" })

        // Walmart cart links only cover what's bought at Walmart.
        val provider = WalmartLinkCart()
        val (lines, _) = provider.linesFor(list.list.items.filter { it.storeId == provider.id && !it.pantryCheck })
        assertTrue(lines.none { it.sku == "10315399" })

        // Undo puts rice back at the default store.
        store.undo(route)
        assertEquals("walmart", rice().storeId)
    }
}
