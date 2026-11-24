package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.state.TripChanges
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.ui.party
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Travel mode on the phone: the person's party, their trip's own list and hand-added items, and the household's left alone. */
class PhoneTripTest {
    private val monday = "2026-10-26"
    private val sunday = "2026-11-01"

    private fun setUp(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(
            Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)),
            Change.UpsertPerson(Person("b", "B", kcalOverride = 1800.0)),
        ))
        store.commit("Recipe", listOf(Change.UpsertRecipe(Recipe("bowl", "Quillon bowl", 2.0, listOf(
            RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN),
            RecipeIngredient("White rice, cooked", "usda:2", 400.0, MeasureUnit.G, role = Role.CARB),
        )))))
        return store to catalog
    }

    @Test
    fun aTravellersPhoneShowsTheirPartyAndTheHouseholdsLeavesThemOut() {
        val (store, _) = setUp()
        ThisPhone.set(store, "a")
        assertEquals(listOf("a", "b"), store.household()!!.party("a").map { it.id }, "nobody is away")
        store.commit("Travel", TripChanges.start(store.household()!!, "a"))
        val trip = store.household()!!.person("a")!!.tripId!!
        store.commit("Guest", TripChanges.addGuest(store.household()!!, trip, Trips.genericGuest(store.household()!!, trip)))
        val h = store.household()!!
        assertEquals(listOf("a", "guest-a"), h.party("a").map { it.id }, "the traveller sees their party")
        assertEquals(listOf("b"), h.party("b").map { it.id }, "the household doesn't include the traveller")
        assertEquals(listOf("b"), h.party(null).map { it.id }, "a phone with no person sees the household at home")
        assertEquals(PlanScope.OnTrip(trip), store.myScope())
    }

    @Test
    fun aTripsListIsItsOwnMealsAndItemsWithItsOwnKey() {
        val (store, catalog) = setUp()
        ThisPhone.set(store, "a")
        store.commit("Travel", TripChanges.start(store.household()!!, "a"))
        val trip = store.household()!!.person("a")!!.tripId!!
        Planning.saveAll(store, listOf(Planning.entry(monday, "dinner", "bowl", listOf(Attendee("a")))), "Bowl")
        Planning.saveAll(store, listOf(Planning.entry(monday, "lunch", "bowl", listOf(Attendee("b")))), "Bowl")
        Extras.add(store, catalog, listOf(ExtraItem("x-trip", "Sunscreen")))
        // The household's own item, added by someone at home.
        store.commit("Home item", listOf(Change.UpsertExtraItem(ExtraItem("x-home", "Paper towels"))))

        val tripList = RangeList.build(store, catalog, monday, sunday)
        assertEquals(trip, tripList.tripId)
        assertTrue(tripList.key.endsWith("@$trip"), tripList.key)
        assertEquals(1, tripList.entryCount, "just the traveller's dinner")
        assertTrue(tripList.list.items.any { it.name == "Sunscreen" })
        assertFalse(tripList.list.items.any { it.name == "Paper towels" })
        assertEquals(trip, store.extras().first { it.id == "x-trip" }.tripId)
        assertNull(store.extras().first { it.id == "x-home" }.tripId)

        // Back home, the same phone shows the household's list again, under the household's key.
        store.commit("Home", TripChanges.leave(store.household()!!, "a"))
        val home = RangeList.build(store, catalog, monday, sunday)
        assertNull(home.tripId)
        assertEquals("$monday..$sunday", home.key)
        assertEquals(1, home.entryCount, "only the lunch at home")
        assertTrue(home.list.items.any { it.name == "Paper towels" })
        assertFalse(home.list.items.any { it.name == "Sunscreen" })
        assertNotNull(store.household()!!.person("a"))
        assertEquals(PersonKind.MEMBER, store.household()!!.person("a")!!.kind)
    }
}
