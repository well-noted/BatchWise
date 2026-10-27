package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.record.MealRecords
import io.github.wellnoted.batchwise.core.record.Slot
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
    private val banana = Food("food:banana", "Banana", Nutrients(kcal = 89.0, proteinG = 1.1, carbsTotalG = 23.0))
    private val smoothie = Recipe(
        "smoothie", "Test Banana Smoothie", 1.0, listOf(RecipeIngredient("Banana", banana.id, 120.0, MeasureUnit.G)), tags = setOf("meal:drink"),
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
                Change.UpsertFood(vodka), Change.UpsertFood(bacon), Change.UpsertFood(beef), Change.UpsertFood(banana),
                Change.UpsertRecipe(mary), Change.UpsertRecipe(stew), Change.UpsertRecipe(smoothie), Change.UpsertPlanEntry(dinner),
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

            // Adding it counts one for each of them.
            assertEquals(setOf(DrinkCount(id, "thomas", 1.0), DrinkCount(id, "ande", 1.0)), h.service.snapshot.data.drinkCounts.toSet())
            assertFalse(call("set_drink_count", """{"drink_id":"$id","person":"thomas","count":2}""").isError)
            val kid = call("set_drink_count", """{"drink_id":"$id","person":"kid","count":1}""")
            assertTrue(kid.isError && "Kid" in kid.text, kid.text)
            assertEquals(setOf(DrinkCount(id, "thomas", 2.0), DrinkCount(id, "ande", 1.0)), h.service.snapshot.data.drinkCounts.toSet())

            // Adding it again is one more each, on the same card.
            assertFalse(call("add_drink", """{"entry_id":"${dinner.id}","pairing":"Pinot Noir"}""").isError)
            assertEquals(1, h.service.snapshot.data.drinks.size)
            assertEquals(setOf(DrinkCount(id, "thomas", 3.0), DrinkCount(id, "ande", 2.0)), h.service.snapshot.data.drinkCounts.toSet())
            assertFalse(call("set_drink_count", """{"drink_id":"$id","person":"thomas","count":2}""").isError)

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
    fun aDrinkOnItsOwnNeedsOnlyTheDayAndTheDrink() {
        val h = harness()
        h.run { call, _, _ ->
            val first = call("add_drink", """{"date":"2026-10-26","recipe_id":"smoothie"}""")
            assertFalse(first.isError, first.text)
            val planned = h.service.snapshot.data.drinks.single()
            assertEquals(PlannedDrink.ON_ITS_OWN, planned.occasionId)
            assertEquals("drinks", planned.occasionId, "the phone stores this value")
            assertTrue(planned.onItsOwn && planned.entryId == null)
            assertEquals("Test Banana Smoothie", planned.drink.name)

            // The same drink again is still one card; a different one is a second.
            assertFalse(call("add_drink", """{"date":"2026-10-26","recipe_id":"smoothie"}""").isError)
            assertEquals(1, h.service.snapshot.data.drinks.size, "the same drink twice is one drink")
            val second = call("add_drink", """{"date":"2026-10-26","recipe_id":"mary","serving_ml":250,"abv":8}""")
            assertFalse(second.isError, second.text)
            assertEquals(2, h.service.snapshot.data.drinks.size, "two different drinks are two drinks")
            assertTrue(h.service.snapshot.data.drinks.all { it.onItsOwn })

            val smoothieId = first.obj.str("drinkId")
            val maryId = second.obj.str("drinkId")
            assertFalse(call("set_drink_count", """{"drink_id":"$smoothieId","person":"thomas","count":2}""").isError)
            assertFalse(call("set_drink_count", """{"drink_id":"$maryId","person":"thomas","count":1}""").isError)

            // get_drinks shows them on their own, not at a meal called "drinks", and the day counts both.
            val day = call("get_drinks", """{"from":"2026-10-26"}""").obj
            val cards = day["drinks"]!!.jsonArray.map { it.jsonObject }
            assertTrue(cards.all { it["onItsOwn"]!!.jsonPrimitive.boolean && "occasionId" !in it }, cards.toString())
            val kcal = cards.associate { it.str("id") to it["kcalPerDrink"]!!.jsonPrimitive.double }
            assertTrue(kcal.getValue(smoothieId) > 100, "one serving of the smoothie recipe")
            val thomas = day["totals"]!!.jsonArray.map { it.jsonObject }.single { it.str("personId") == "thomas" }
            assertEquals(3.0, thomas["drinks"]!!.jsonPrimitive.double)
            assertEquals(2 * kcal.getValue(smoothieId) + kcal.getValue(maryId), thomas["kcal"]!!.jsonPrimitive.double, 0.15)
            assertTrue(thomas["alcoholG"]!!.jsonPrimitive.double > 0, "the bloody mary's alcohol")

            // The meal record puts them in a slot of their own, not a meal.
            val record = MealRecords.fromJson(call("export_meal_record", """{"person_id":"thomas","from":"2026-10-26"}""").text)
            val items = record.days.flatMap { it.items }
            assertEquals(listOf("drink", "drink"), items.map { it.kind })
            assertEquals(setOf(Slot("drinks", "On its own")), items.map { it.slot }.toSet())

            // An occasion still ties a drink to a meal slot.
            call("add_drink", """{"date":"2026-10-26","occasion":"dinner","recipe_id":"smoothie"}""")
            val atDinner = h.service.snapshot.data.drinks.single { it.occasionId == "dinner" }
            assertFalse(atDinner.onItsOwn)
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
        assertEquals(setOf(DrinkCount(planned.id, "thomas", 1.0), DrinkCount(planned.id, "ande", 1.0)), h.service.snapshot.data.drinkCounts.toSet())
        // Phones get the same changes in the sync feed.
        val kinds = h.service.syncChanges(admin, 0, 500).events.flatMap { it.changes }.map { it::class.simpleName }
        assertTrue("UpsertPlannedDrink" in kinds && "SetDrinkCount" in kinds && "DeletePlannedDrink" in kinds, kinds.toString())
    }
}
