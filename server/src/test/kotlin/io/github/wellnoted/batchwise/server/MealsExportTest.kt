package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The spreadsheet export over REST and MCP: the household without its traveller, a trip's own meals, units. People and recipes are invented. */
class MealsExportTest {
    private val admin = Principal.admin("x", "x")
    private val rice = Food("food:rice", "Brown rice, cooked", Nutrients(kcal = 120.0, proteinG = 2.6, fatG = 1.0, carbsTotalG = 25.0), defaultRole = Role.CARB)
    private val bowl = Recipe("bowl", "Rice bowl", 4.0, listOf(RecipeIngredient(rice.name, rice.id, 400.0, MeasureUnit.G, role = Role.CARB)), tags = setOf("meal:main"))

    private fun harness() = ToolHarness("2026-11-08T09:00:00").also { h ->
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1800.0)),
                Change.UpsertFood(rice), Change.UpsertRecipe(bowl),
                Change.UpsertPlanEntry(PlanEntry("home", "2026-11-10", "dinner", MealSource.FromRecipe("bowl"), listOf(Attendee("thomas")))),
            ))
        }
    }

    @Test
    fun theHouseholdAndATripEachGetTheirOwnMealsAsCsv() {
        val h = harness()
        h.run { call, get, _ ->
            call("set_travel_mode", """{"person":"ande"}""")
            call("add_trip_guest", """{"traveler":"ande"}""")
            val trip = h.service.snapshot.data.household.person("ande")!!.tripId!!
            call("set_meal", """{"date":"2026-11-10","occasion":"lunch","recipe_id":"bowl","people":["ande","guest-a"]}""")

            val home = call("export_meals_csv", """{"from":"2026-11-09","to":"2026-11-15"}""")
            assertFalse(home.isError, home.text)
            val files = home.obj["files"]!!.jsonArray.map { it.jsonObject }
            assertEquals(listOf("meals", "ingredients", "totals"), files.map { it["sheet"]!!.jsonPrimitive.content })
            val meals = files[0]["csv"]!!.jsonPrimitive.content
            assertTrue(meals.startsWith("﻿date,occasion,meal"), "a byte order mark first")
            assertTrue("Thomas" in meals && "Ande" !in meals && "Guest A" !in meals, meals)
            assertEquals("batchwise-meals-2026-11-09-to-2026-11-15.csv", files[0]["file_name"]!!.jsonPrimitive.content)

            val away = call("export_meals_csv", """{"from":"2026-11-09","to":"2026-11-15","trip":"$trip","sheet":"ingredients","units":"metric"}""")
            assertFalse(away.isError, away.text)
            val one = away.obj["files"]!!.jsonArray.single().jsonObject
            val csv = one["csv"]!!.jsonPrimitive.content
            assertTrue("Ande" in csv && "Guest A" in csv && "Thomas" !in csv, csv)
            assertTrue(",g," in csv, "metric amounts are in grams")
            assertTrue(one["file_name"]!!.jsonPrimitive.content.startsWith("batchwise-ingredients-trip-ande-with-1-guest-"), one.toString())
            assertEquals("trip Ande with 1 guest", away.obj["scope"]!!.jsonPrimitive.content)

            val us = call("export_meals_csv", """{"from":"2026-11-10","trip":"$trip","sheet":"totals"}""")
            val usCsv = us.obj["files"]!!.jsonArray.single().jsonObject["csv"]!!.jsonPrimitive.content
            assertTrue(",oz," in usCsv || ",lb," in usCsv, "US is the default: $usCsv")

            assertTrue(call("export_meals_csv", """{"from":"2026-11-09","trip":"nope"}""").isError)
            assertTrue(call("export_meals_csv", """{"from":"2026-11-09","sheet":"cake"}""").isError)
            assertTrue(call("export_meals_csv", """{"from":"2026-11-09","units":"furlongs"}""").isError)
            assertTrue(call("export_meals_csv", """{"from":"2026-11-15","to":"2026-11-09"}""").isError)

            // The browser's download is the same text.
            assertEquals(meals, get("/api/export/meals.csv?from=2026-11-09&to=2026-11-15&units=us"))
            val tripFile = get("/api/export/meals.csv?from=2026-11-09&to=2026-11-15&trip=$trip")
            assertTrue("Ande" in tripFile && "Thomas" !in tripFile)
        }
    }

    @Test
    fun theWorkbookComesBackAsBase64WithItsNameForTheHouseholdAndATrip() {
        val h = harness()
        h.run { call, _, _ ->
            call("set_travel_mode", """{"person":"ande"}""")
            call("add_trip_guest", """{"traveler":"ande"}""")
            val trip = h.service.snapshot.data.household.person("ande")!!.tripId!!
            call("set_meal", """{"date":"2026-11-10","occasion":"lunch","recipe_id":"bowl","people":["ande","guest-a"]}""")

            suspend fun sheets(args: String): Pair<String, Map<String, String>> {
                val r = call("export_meals_xlsx", args)
                assertFalse(r.isError, r.text)
                val bytes = java.util.Base64.getDecoder().decode(r.obj["base64"]!!.jsonPrimitive.content)
                assertEquals(bytes.size, r.obj["size_bytes"]!!.jsonPrimitive.content.toInt())
                val parts = linkedMapOf<String, String>()
                java.util.zip.ZipInputStream(bytes.inputStream()).use { z -> while (true) { val e = z.nextEntry ?: break; parts[e.name] = z.readBytes().decodeToString() } }
                return r.obj["file_name"]!!.jsonPrimitive.content to parts
            }
            val (homeName, home) = sheets("""{"from":"2026-11-09","to":"2026-11-15"}""")
            assertEquals("batchwise-meals-2026-11-09-to-2026-11-15.xlsx", homeName)
            assertTrue("<sheet name=\"Meals\"" in home.getValue("xl/workbook.xml") && "<sheet name=\"Totals\"" in home.getValue("xl/workbook.xml"))
            assertTrue("Thomas" in home.getValue("xl/sharedStrings.xml") && "Ande" !in home.getValue("xl/sharedStrings.xml"))
            val (tripName, away) = sheets("""{"from":"2026-11-09","to":"2026-11-15","trip":"$trip","units":"metric"}""")
            assertTrue(tripName.startsWith("batchwise-meals-trip-ande-with-1-guest-") && tripName.endsWith(".xlsx"), tripName)
            assertTrue("Guest A" in away.getValue("xl/sharedStrings.xml") && "Thomas" !in away.getValue("xl/sharedStrings.xml").replace("The household", ""))
            assertTrue("Metric" in away.getValue("xl/sharedStrings.xml"))
            assertTrue(call("export_meals_xlsx", """{"from":"2026-11-09","trip":"nope"}""").isError)
            assertTrue(call("export_meals_xlsx", """{"from":"2026-11-09","units":"furlongs"}""").isError)
            assertTrue(call("export_meals_xlsx", """{"from":"2026-11-15","to":"2026-11-09"}""").isError)
            assertTrue(call("export_meals_xlsx", """{"from":"2026-01-01","to":"2027-12-31"}""").isError, "more than a year")
        }
    }
}
