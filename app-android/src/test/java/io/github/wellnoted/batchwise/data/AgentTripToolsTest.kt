package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The phone assistant's travel mode tools, with the server's names and checks. People and recipes invented for the test. */
class AgentTripToolsTest {
    private val day = "2026-11-10"

    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

    private fun setUp(): Pair<Store, AgentTools> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 1800.0))))
        store.commit("Recipe", listOf(Change.UpsertRecipe(Recipe("bowl", "Quillon bowl", 2.0, listOf(RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN))))))
        Planning.saveAll(store, listOf(Planning.entry(day, "dinner", "bowl", listOf(Attendee("b")))), "Bowl")
        return store to AgentTools(store, catalog, Matching(store, catalog))
    }

    @Test
    fun travelModeGuestsAndTheTripsOwnPlanListAndItems() {
        val (store, tools) = setUp()
        val on = tools.execute("set_travel_mode", obj("""{"person":"a"}"""))
        assertFalse(on.isError, on.result.toString())
        assertEquals("applied", on.result.jsonObject["status"]!!.jsonPrimitive.content)
        val trip = store.household()!!.person("a")!!.tripId!!
        assertEquals("unchanged", tools.execute("set_travel_mode", obj("""{"person":"a"}""")).result.jsonObject["status"]!!.jsonPrimitive.content)

        val guest = tools.execute("add_trip_guest", obj("""{"traveler":"a"}"""))
        assertFalse(guest.isError, guest.result.toString())
        assertEquals("Guest A", guest.result.jsonObject["guests"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content)
        val named = tools.execute("add_trip_guest", obj("""{"traveler":"a","name":"Maya","sex":"female","height_cm":165,"weight_kg":60,"restrictions":["peanuts"]}"""))
        assertFalse(named.isError, named.result.toString())
        assertTrue(tools.execute("add_trip_guest", obj("""{"traveler":"a","name":"Noor"}""")).isError, "a named guest needs a body")

        val people = tools.execute("get_household", obj("{}")).result.jsonObject
        assertEquals(trip, people["trips"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content)

        // A trip's meals are its party's; a meal can't mix someone away with people at home.
        val mixed = tools.execute("set_meal", obj("""{"date":"$day","occasion":"lunch","recipe_id":"bowl","people":["a","b"]}"""))
        assertTrue(mixed.isError, "can't mix")
        assertTrue(mixed.result.toString().contains("travelling"), mixed.result.toString())
        val meal = tools.execute("set_meal", obj("""{"date":"$day","occasion":"lunch","recipe_id":"bowl","people":["a","guest-a"]}"""))
        assertFalse(meal.isError, meal.result.toString())

        fun plan(args: String) = tools.execute("get_plan", obj(args)).result.jsonArray.map { it.jsonObject["occasion"]!!.jsonPrimitive.content }
        assertEquals(listOf("dinner"), plan("""{"from":"$day","trip":"home"}"""), "the household's plan")
        assertEquals(listOf("lunch"), plan("""{"from":"$day","trip":"$trip"}"""))
        ThisPhone.set(store, "a")
        assertEquals(listOf("lunch"), plan("""{"from":"$day"}"""), "left out: the person using this phone, who is travelling")
        assertTrue(tools.execute("get_plan", obj("""{"from":"$day","trip":"nope"}""")).isError)

        // Hand-added items belong to a list.
        tools.execute("add_to_list", obj("""{"items":[{"name":"Sunscreen"}]}"""))
        tools.execute("add_to_list", obj("""{"trip":"home","items":[{"name":"Paper towels"}]}"""))
        fun extras(args: String) = tools.execute("list_extra_items", obj(args)).result.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(listOf("Sunscreen"), extras("""{"trip":"$trip"}"""))
        assertEquals(listOf("Paper towels"), extras("""{"trip":"home"}"""))
        val list = tools.execute("build_shopping_list", obj("""{"from":"$day","trip":"$trip"}""")).result.toString()
        assertTrue("Sunscreen" in list && "Paper towels" !in list, list)

        // Coming home removes the generic guest and keeps the named friend.
        assertFalse(tools.execute("remove_trip_guest", obj("""{"person":"maya"}""")).isError)
        assertEquals(null, store.household()!!.person("maya")!!.tripId)
        tools.execute("set_travel_mode", obj("""{"person":"a","on":false}"""))
        assertEquals(null, store.household()!!.person("guest-a"))
        assertEquals(setOf("a", "b", "maya"), store.household()!!.people.map { it.id }.toSet())
    }
}
