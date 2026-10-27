package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Drinks on the day's plan over MCP: added from a meal's pairing or on their own, and counted per person. Everything is invented. */
class PlannedDrinkToolsTest {
    private val admin = Principal.admin("x", "x")
    private val vodka = Food("food:vodka", "Vodka", Nutrients(kcal = 231.0), densityGPerMl = 0.95, traits = setOf(FoodTrait.ALCOHOL))
    private val bacon = Food("food:bacon", "Bacon", Nutrients(kcal = 540.0, proteinG = 37.0, fatG = 42.0), defaultRole = Role.PROTEIN)
    private val beef = Food("food:beef", "Beef chuck", Nutrients(kcal = 250.0, proteinG = 26.0, fatG = 15.0), defaultRole = Role.PROTEIN)
    private val mary = Recipe(
        "mary", "Test Bloody Mary", 1.0,
        listOf(RecipeIngredient("Vodka", vodka.id, 45.0, MeasureUnit.ML), RecipeIngredient("Bacon", bacon.id, 15.0, MeasureUnit.G, role = Role.PROTEIN)),
        tags = setOf("meal:drink"),
    )
    private val pinot = DrinkPairing("Pinot Noir", "Soft with the beef", alcoholic = true, servingMl = 150.0, abv = 13.0, kcal = 125.0)
    private val stew = Recipe(
        "stew", "Test Beef Stew", 4.0, listOf(RecipeIngredient("Beef chuck", beef.id, 800.0, MeasureUnit.G, role = Role.PROTEIN)),
        tags = setOf("meal:main"), pairings = listOf(pinot, DrinkPairing("Bloody Mary", alcoholic = true, recipeId = "mary", servingMl = 250.0, abv = 8.0)),
    )
    private val dinner = PlanEntry.ofRecipe("2026-10-26", "dinner", "stew", listOf(Attendee("thomas"), Attendee("kid"), Attendee("ande")))

    private fun harness(scopes: List<String> = listOf("all=direct")) = ToolHarness("2026-10-26T18:00:00", scopes).also { h ->
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1600.0)),
                Change.UpsertPerson(Person("kid", "Kid", kcalOverride = 1400.0, child = true)),
                Change.UpsertFood(vodka), Change.UpsertFood(bacon), Change.UpsertFood(beef),
                Change.UpsertRecipe(mary), Change.UpsertRecipe(stew), Change.UpsertPlanEntry(dinner),
            ))
        }
    }

    private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content

    @Test
    fun aPairingGoesOnTheMealsDayAndEachPersonCountsTheirOwn() {
        val h = harness()
        h.run { call, _, _ ->
            val added = call("add_drink", """{"entry_id":"${dinner.id}","pairing":"pinot noir"}""")
            assertFalse(added.isError, added.text)
            val id = added.obj.str("drinkId")
            assertEquals(listOf("thomas", "ande"), added.obj["people"]!!.jsonArray.map { it.jsonPrimitive.content }, "the child is left off")
            val planned = h.service.snapshot.data.drinks.single()
            assertEquals(Triple("2026-10-26", "dinner", dinner.id), Triple(planned.date, planned.occasionId, planned.entryId))
            assertEquals(pinot, planned.drink)

            assertFalse(call("set_drink_count", """{"drink_id":"$id","person":"thomas","count":2}""").isError)
            assertFalse(call("set_drink_count", """{"drink_id":"$id","person":"ande","count":1}""").isError)
            val kid = call("set_drink_count", """{"drink_id":"$id","person":"kid","count":1}""")
            assertTrue(kid.isError && "Kid" in kid.text, kid.text)
            assertEquals(setOf(DrinkCount(id, "thomas", 2.0), DrinkCount(id, "ande", 1.0)), h.service.snapshot.data.drinkCounts.toSet())

            // Adding it again changes the card and keeps what people had.
            assertFalse(call("add_drink", """{"entry_id":"${dinner.id}","pairing":"Pinot Noir"}""").isError)
            assertEquals(1, h.service.snapshot.data.drinks.size)
            assertEquals(2, h.service.snapshot.data.drinkCounts.size)

            val day = call("get_drinks", """{"from":"2026-10-26"}""").obj
            val card = day["drinks"]!!.jsonArray.single().jsonObject
            assertEquals(125.0, card["kcalPerDrink"]!!.jsonPrimitive.double)
            assertEquals(15.4, card["alcoholGPerDrink"]!!.jsonPrimitive.double)
            assertEquals(2.0, card["counts"]!!.jsonObject["thomas"]!!.jsonPrimitive.double)
            val thomas = day["totals"]!!.jsonArray.map { it.jsonObject }.single { it.str("personId") == "thomas" }
            assertEquals(250.0, thomas["kcal"]!!.jsonPrimitive.double)
            assertEquals(30.8, thomas["alcoholG"]!!.jsonPrimitive.double)
            assertEquals(2.2, thomas["standardDrinks"]!!.jsonPrimitive.double)
        }
    }

    @Test
    fun aMixedDrinkCountsItsRecipeAndOtherDrinksGoOnTheDayToo() {
        val h = harness()
        h.run { call, _, _ ->
            val mary = call("add_drink", """{"entry_id":"${dinner.id}","pairing":"Bloody Mary","people":["thomas"]}""").obj.str("drinkId")
            call("set_drink_count", """{"drink_id":"$mary","person":"thomas","count":1}""")
            val tea = call("add_drink", """{"date":"2026-10-26","occasion":"lunch","name":"Iced tea","kcal":5}""")
            assertFalse(tea.isError, tea.text)
            assertFalse(tea.obj["alcoholic"]!!.jsonPrimitive.boolean)
            assertEquals(listOf("thomas", "ande", "kid"), tea.obj["people"]!!.jsonArray.map { it.jsonPrimitive.content }, "no alcohol: everyone")
            assertFalse(call("set_drink_count", """{"drink_id":"${tea.obj.str("drinkId")}","person":"kid","count":2}""").isError)

            val drinks = call("get_drinks", """{"from":"2026-10-26"}""").obj
            val card = drinks["drinks"]!!.jsonArray.map { it.jsonObject }.single { it.str("id") == mary }
            assertTrue(card["proteinGPerDrink"]!!.jsonPrimitive.double > 4, "the bacon's protein, from the recipe")
            val kid = drinks["totals"]!!.jsonArray.map { it.jsonObject }.single { it.str("personId") == "kid" }
            assertEquals(0.0, kid["alcoholG"]!!.jsonPrimitive.double)
            assertEquals(10.0, kid["kcal"]!!.jsonPrimitive.double)

            // A drink with alcohol for nobody who can have it is refused, by name alone.
            val forKid = call("add_drink", """{"date":"2026-10-26","occasion":"dinner","name":"Shiraz","people":["kid"]}""")
            assertTrue(forKid.isError && "avoids alcohol" in forKid.text, forKid.text)
            assertTrue(call("add_drink", """{"entry_id":"${dinner.id}","pairing":"Lemonade"}""").isError)
            assertTrue(call("add_drink", """{"name":"Water"}""").isError, "it needs a meal or a day")
        }
    }

    @Test
    fun removingADrinkTakesItsCountsAndUndoBringsThemBack() = runBlocking<Unit> {
        val h = harness()
        val (planned, _) = h.service.addPairingToMeal(admin, dinner.id, "Pinot Noir")
        h.service.setDrinkCount(admin, planned.id, "thomas", 1.0)
        h.run { call, _, _ ->
            val removed = call("remove_drink", """{"drink_id":"${planned.id}"}""")
            assertFalse(removed.isError, removed.text)
            assertTrue(h.service.snapshot.data.drinks.isEmpty() && h.service.snapshot.data.drinkCounts.isEmpty())
            h.service.undo(admin, removed.obj.str("auditId"))
        }
        assertEquals(listOf(DrinkCount(planned.id, "thomas", 1.0)), h.service.snapshot.data.drinkCounts)
        // Phones get the same changes in the sync feed.
        val kinds = h.service.syncChanges(admin, 0, 500).events.flatMap { it.changes }.map { it::class.simpleName }
        assertTrue("UpsertPlannedDrink" in kinds && "SetDrinkCount" in kinds && "DeletePlannedDrink" in kinds, kinds.toString())
    }
}
