package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Travel mode over MCP and REST: one member's switch, the trip's own guests, plan and shopping list, and the
 * household's left alone. People and recipes are invented.
 */
class TripsToolsTest {
    private val admin = Principal.admin("x", "x")
    private val rice = Food("food:rice", "Brown rice, cooked", Nutrients(kcal = 120.0, proteinG = 2.6, fatG = 1.0, carbsTotalG = 25.0), defaultRole = Role.CARB)
    private val bowl = Recipe("bowl", "Rice bowl", 4.0, listOf(RecipeIngredient(rice.name, rice.id, 400.0, MeasureUnit.G, role = Role.CARB)), tags = setOf("meal:main"))

    private fun harness() = ToolHarness("2026-11-08T09:00:00").also { h ->
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1800.0)),
                Change.UpsertPerson(Person("bea", "Bea", kcalOverride = 1900.0)),
                Change.UpsertFood(rice), Change.UpsertRecipe(bowl),
            ))
        }
    }

    private fun meal(id: String, date: String, vararg who: String) =
        Change.UpsertPlanEntry(PlanEntry(id, date, "dinner", MealSource.FromRecipe("bowl"), who.map { Attendee(it) }))

    private fun household(h: ToolHarness) = h.service.snapshot.data.household

    @Test
    fun oneMembersSwitchLeavesTheRestOfTheHouseholdAlone() {
        val h = harness()
        h.run { call, _, _ ->
            val on = call("set_travel_mode", """{"person":"ande"}""")
            assertFalse(on.isError, on.text)
            assertEquals("applied", on.obj["result"]!!.jsonObject["status"]!!.jsonPrimitive.content)
            val people = call("get_household", "{}").obj["people"]!!.jsonArray.associateBy { it.jsonObject["id"]!!.jsonPrimitive.content }
            val tripId = people["ande"]!!.jsonObject["tripId"]!!.jsonPrimitive.content
            assertTrue(people["ande"]!!.jsonObject["travelMode"]!!.jsonPrimitive.content.toBoolean())
            assertNull(people["thomas"]!!.jsonObject["tripId"])
            assertFalse(people["thomas"]!!.jsonObject["travelMode"]!!.jsonPrimitive.content.toBoolean())
            val trips = call("get_household", "{}").obj["trips"]!!.jsonArray
            assertEquals(1, trips.size)
            assertEquals(tripId, trips[0].jsonObject["id"]!!.jsonPrimitive.content)
            assertEquals("unchanged", call("set_travel_mode", """{"person":"ande"}""").obj["status"]!!.jsonPrimitive.content)

            val off = call("set_travel_mode", """{"person":"ande","on":false}""")
            assertFalse(off.isError, off.text)
            assertEquals(0, call("get_household", "{}").obj["trips"]!!.jsonArray.size)
        }
    }

    @Test
    fun travellersJoinEachOthersPartyAndOnlyTravellersCanBeJoined() {
        val h = harness()
        h.run { call, _, _ ->
            call("set_travel_mode", """{"person":"ande"}""")
            assertTrue(call("set_travel_mode", """{"person":"bea","travel_with":"thomas"}""").isError, "Thomas isn't travelling")
            val joined = call("set_travel_mode", """{"person":"bea","travel_with":"ande"}""")
            assertFalse(joined.isError, joined.text)
            val trips = call("get_household", "{}").obj["trips"]!!.jsonArray
            assertEquals(1, trips.size, "one party")
            assertEquals(setOf("ande", "bea"), trips[0].jsonObject["travelers"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }.toSet())
            assertEquals("Ande and Bea", trips[0].jsonObject["name"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun genericAndNamedGuestsComeOnTheTrip() {
        val h = harness()
        h.run { call, _, _ ->
            assertTrue(call("add_trip_guest", """{"traveler":"ande"}""").isError, "Ande isn't travelling yet")
            call("set_travel_mode", """{"person":"ande"}""")

            val generic = call("add_trip_guest", """{"traveler":"ande","count":2}""")
            assertFalse(generic.isError, generic.text)
            val added = generic.obj["guests"]!!.jsonArray.map { it.jsonObject }
            assertEquals(listOf("Guest A", "Guest B"), added.map { it["name"]!!.jsonPrimitive.content })
            assertEquals(listOf(2000.0, 2000.0), added.map { it["dailyKcal"]!!.jsonPrimitive.content.toDouble() })

            val named = call("add_trip_guest", """{"traveler":"ande","name":"Mariah","sex":"female","height_cm":165,"weight_kg":60,"age":30,"restrictions":["peanuts","vegetarian"]}""")
            assertFalse(named.isError, named.text)
            val mariah = household(h).person("mariah")!!
            assertEquals(household(h).person("ande")!!.tripId, mariah.tripId)
            assertEquals(setOf("allergen_peanut", "vegetarian"), mariah.restrictions.map { it.rule.id }.toSet())
            assertTrue(mariah.dailyKcal() in 1500.0..2300.0, "worked out from her body: ${mariah.dailyKcal()}")
            assertNull(mariah.kcalOverride)

            assertTrue(call("add_trip_guest", """{"traveler":"ande","name":"Sam"}""").isError, "a named guest needs a body")
            assertTrue(call("add_trip_guest", """{"traveler":"ande","name":"Sam","sex":"male","height_cm":10,"weight_kg":70}""").isError, "out of range")
            assertTrue(call("add_trip_guest", """{"traveler":"ande","name":"Sam","sex":"male","height_cm":180,"weight_kg":80,"restrictions":["unobtainium"]}""").isError)

            assertEquals(3, call("get_household", "{}").obj["trips"]!!.jsonArray.single().jsonObject["guests"]!!.jsonArray.size)
            assertFalse(call("remove_trip_guest", """{"person":"guest-b"}""").isError)
            assertNull(household(h).person("guest-b"))
            assertNotNull(household(h).person("guest-a"))
        }
    }

    @Test
    fun aTripHasItsOwnPlanAndTheHouseholdsDoesNotIncludeIt() {
        val h = harness()
        runBlocking { h.service.submit(admin, "start", listOf(meal("home", "2026-11-10", "thomas", "bea"))) }
        h.run { call, get, _ ->
            call("set_travel_mode", """{"person":"ande"}""")
            call("add_trip_guest", """{"traveler":"ande"}""")
            val trip = household(h).person("ande")!!.tripId!!
            val planned = call("set_meal", """{"date":"2026-11-10","occasion":"dinner","recipe_id":"bowl","people":["ande","guest-a"]}""")
            assertFalse(planned.isError, planned.text)

            val homePlan = call("get_plan", """{"from":"2026-11-10"}""").json.jsonArray
            assertEquals(listOf("home"), homePlan.map { it.jsonObject["id"]!!.jsonPrimitive.content })
            val tripPlan = call("get_plan", """{"from":"2026-11-10","trip":"$trip"}""").json.jsonArray
            assertEquals(1, tripPlan.size)
            assertEquals(trip, tripPlan[0].jsonObject["tripId"]!!.jsonPrimitive.content)
            assertTrue(call("get_plan", """{"from":"2026-11-10","trip":"nope"}""").isError)

            // The Week screen: the household's rows, then the trip's party.
            val homeDays = get("/api/days?from=2026-11-10&to=2026-11-10")
            assertTrue("\"thomas\"" in homeDays && "\"ande\"" !in homeDays.substringAfter("\"people\""), homeDays)
            val tripDays = get("/api/days?from=2026-11-10&to=2026-11-10&trip=$trip")
            assertTrue("\"guest-a\"" in tripDays && "\"ande\"" in tripDays, tripDays)
            assertEquals(listOf("home"), runBlocking { h.service.plan("2026-11-10", "2026-11-10") }.map { it.id })
            assertEquals(1, h.service.plan("2026-11-10", "2026-11-10", PlanScope.OnTrip(trip)).size)
        }
    }

    @Test
    fun aMealCannotMixSomeoneAwayWithPeopleAtHome() {
        val h = harness()
        h.run { call, _, _ ->
            call("set_travel_mode", """{"person":"ande"}""")
            val mixed = call("set_meal", """{"date":"2026-11-10","occasion":"dinner","recipe_id":"bowl","people":["ande","thomas"]}""")
            assertTrue(mixed.isError, mixed.text)
            assertTrue("travelling" in mixed.text, mixed.text)
            assertEquals(0, h.service.snapshot.data.plan.size)
            assertFalse(call("set_meal", """{"date":"2026-11-10","occasion":"dinner","recipe_id":"bowl","people":["thomas","bea"]}""").isError)
        }
    }

    @Test
    fun theTripsShoppingListIsItsOwnMealsAndIgnoresWhatIsAtHome() {
        val h = harness()
        runBlocking {
            h.service.submit(admin, "start", listOf(
                Change.UpsertInventoryItem(io.github.wellnoted.batchwise.core.household.InventoryItem(
                    "rice-at-home", "Brown rice, cooked", foodId = rice.id,
                    quantity = io.github.wellnoted.batchwise.core.units.Quantity(5000.0, MeasureUnit.G),
                )),
                meal("home", "2026-11-10", "thomas"),
            ))
        }
        h.run { call, get, _ ->
            call("set_travel_mode", """{"person":"ande"}""")
            call("add_trip_guest", """{"traveler":"ande"}""")
            val trip = household(h).person("ande")!!.tripId!!
            call("set_meal", """{"date":"2026-11-10","occasion":"dinner","recipe_id":"bowl","people":["ande","guest-a"]}""")

            suspend fun toBuy(path: String) = Json.parseToJsonElement(get(path)).jsonObject["stores"].toString()
            val tripList = toBuy("/api/shopping-list?from=2026-11-10&to=2026-11-10&trip=$trip")
            assertTrue("Brown rice" in tripList, "the trip buys its own rice even though the household has some: $tripList")
            val homeList = toBuy("/api/shopping-list?from=2026-11-10&to=2026-11-10")
            assertFalse("Brown rice" in homeList, "the household's rice at home covers its own meal: $homeList")
            val viaTool = call("build_shopping_list", """{"from":"2026-11-10","trip":"$trip"}""")
            assertFalse(viaTool.isError, viaTool.text)
            assertTrue("Brown rice" in viaTool.text)
            assertTrue(call("build_shopping_list", """{"from":"2026-11-10","trip":"nope"}""").isError)
        }
    }

    @Test
    fun comingHomeKeepsTheTripsMealsOffTheHouseholdsPlan() {
        val h = harness()
        h.run { call, _, _ ->
            call("set_travel_mode", """{"person":"ande"}""")
            call("set_meal", """{"date":"2026-11-10","occasion":"dinner","recipe_id":"bowl","people":["ande"]}""")
            call("set_travel_mode", """{"person":"ande","on":false}""")
            assertEquals(0, call("get_plan", """{"from":"2026-11-10"}""").json.jsonArray.size, "it was a trip meal")
            assertEquals(1, h.service.snapshot.data.plan.size, "and it is kept")
        }
    }

    @Test
    fun aTripKeepsItsOwnHandAddedItemsAndItsOwnCartRecord() {
        val h = harness()
        runBlocking {
            h.service.submit(admin, "start", listOf(
                Change.UpsertProduct(io.github.wellnoted.batchwise.core.shopping.Product(rice.id, "walmart", "Rice 500 g", io.github.wellnoted.batchwise.core.units.Quantity(500.0, MeasureUnit.G), sku = "111111")),
                meal("home", "2026-11-10", "thomas", "bea"),
            ))
        }
        h.run { call, get, _ ->
            call("set_travel_mode", """{"person":"ande"}""")
            val trip = household(h).person("ande")!!.tripId!!
            call("set_meal", """{"date":"2026-11-10","occasion":"dinner","recipe_id":"bowl","people":["ande"]}""")
            call("add_to_list", """{"items":[{"name":"Paper towels"}]}""")
            val added = call("add_to_list", """{"trip":"$trip","items":[{"name":"Sunscreen"}]}""")
            assertFalse(added.isError, added.text)
            assertEquals(trip, added.obj["added"]!!.jsonArray.single().jsonObject["tripId"]!!.jsonPrimitive.content)
            assertTrue(call("add_to_list", """{"trip":"nope","items":[{"name":"Sunscreen"}]}""").isError)

            // The household's hand-added items stay off the trip's list and the trip's off the household's.
            suspend fun toBuy(path: String) = Json.parseToJsonElement(get(path)).jsonObject["stores"].toString()
            val tripList = toBuy("/api/shopping-list?from=2026-11-10&to=2026-11-10&trip=$trip")
            val homeList = toBuy("/api/shopping-list?from=2026-11-10&to=2026-11-10")
            assertTrue("Sunscreen" in tripList && "Paper towels" !in tripList, tripList)
            assertTrue("Paper towels" in homeList && "Sunscreen" !in homeList, homeList)
            assertEquals(listOf("Paper towels"), call("list_extra_items", "{}").json.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content })
            assertEquals(listOf("Sunscreen"), call("list_extra_items", """{"trip":"$trip"}""").json.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content })
            assertTrue("\"tripId\"" !in get("/api/lists/extras"), "the household's items carry no trip id in the JSON")
            assertEquals(1, Json.parseToJsonElement(get("/api/lists/extras?trip=$trip")).jsonArray.size)

            // A send for the trip is recorded under the trip's key; the household's own send is unaffected by it.
            val first = call("walmart_cart_links", """{"from":"2026-11-10","trip":"$trip"}""")
            assertFalse(first.isError, first.text)
            assertTrue("111111|" in first.obj["urls"]!!.jsonArray.single().jsonPrimitive.content, first.text)
            assertTrue(call("walmart_cart_links", """{"from":"2026-11-10","trip":"$trip"}""").isError, "nothing new for the trip the second time")
            assertEquals(listOf("2026-11-10..2026-11-10@$trip"), h.service.snapshot.data.cartPushes.map { it.listKey })
            val home = call("walmart_cart_links", """{"from":"2026-11-10"}""")
            assertFalse(home.isError, "the household's first send isn't reduced by the trip's: ${home.text}")
            assertEquals(setOf("2026-11-10..2026-11-10", "2026-11-10..2026-11-10@$trip"), h.service.snapshot.data.cartPushes.map { it.listKey }.toSet())

            // Resetting the trip's record leaves the household's alone.
            get("/api/carts/walmart?from=2026-11-10&trip=$trip&reset=true&markPushed=false")
            assertEquals(listOf("2026-11-10..2026-11-10"), h.service.snapshot.data.cartPushes.map { it.listKey })
            assertTrue(call("kroger_cart", """{"from":"2026-11-10","trip":"nope","dry_run":true}""").isError)
        }
    }
}
