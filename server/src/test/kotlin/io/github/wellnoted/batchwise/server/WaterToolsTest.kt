package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.WaterSettings
import io.github.wellnoted.batchwise.core.people.Body
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.Sex
import io.github.wellnoted.batchwise.core.record.MealRecords
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Water over MCP: logged per person, read against their goal, and in the meal record. People are invented. */
class WaterToolsTest {
    private val admin = Principal.admin("x", "x")

    private fun harness(scopes: List<String> = listOf("all=direct")) = ToolHarness("2026-10-27T09:00:00", scopes).also { h ->
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("robin", "Robin", kcalOverride = 2000.0, water = WaterSettings(bottleMl = 750.0))),
                Change.UpsertPerson(Person("kai", "Kai", body = Body(Sex.MALE, 180.0, 80.0))),
            ))
        }
    }

    @Test
    fun aBottleIsThePersonsOwnBottleAndEachAddIsItsOwn() {
        harness().run { call, _, _ ->
            val one = call("log_water", """{"person":"robin","container":"bottle"}""")
            assertFalse(one.isError, one.text)
            assertEquals("applied", one.obj["result"]!!.jsonObject["status"]!!.jsonPrimitive.content)
            val two = call("log_water", """{"person":"robin","container":"glass","count":2}""").obj["water"]!!.jsonObject
            assertEquals("2026-10-27", two["date"]!!.jsonPrimitive.content, "today by default")
            assertEquals(1250L, two["totalMl"]!!.jsonPrimitive.long)
            assertEquals(listOf(750L, 250L, 250L), two["addsMl"]!!.jsonArray.map { it.jsonPrimitive.long })
            assertEquals("1.25 of 2.5 L", two["metric"]!!.jsonPrimitive.content)
            // Kai's day is his own.
            assertEquals(0L, call("get_water", """{"person":"kai"}""").obj["totalMl"]!!.jsonPrimitive.long)
        }
    }

    @Test
    fun amountsInOtherUnitsAndTakingTheLastOneOff() {
        harness().run { call, _, _ ->
            call("log_water", """{"person":"kai","amount":16,"unit":"fl_oz","date":"2026-10-26"}""")
            call("log_water", """{"person":"kai","amount":0.5,"unit":"l","date":"2026-10-26"}""")
            val day = call("get_water", """{"person":"kai","date":"2026-10-26"}""").obj
            assertEquals(973L, day["totalMl"]!!.jsonPrimitive.long)
            assertEquals(2750L, day["goalMl"]!!.jsonPrimitive.long, "suggested from 80 kg")
            assertTrue(day["on"]!!.jsonPrimitive.boolean, "on unless they turn it off")
            val off = call("log_water", """{"person":"kai","remove_last":true,"date":"2026-10-26"}""").obj["water"]!!.jsonObject
            assertEquals(473L, off["totalMl"]!!.jsonPrimitive.long)
            assertEquals("unchanged", call("log_water", """{"person":"kai","remove_last":true}""").obj["status"]!!.jsonPrimitive.content, "nothing logged today")
        }
    }

    @Test
    fun badInputIsRefused() {
        harness().run { call, _, _ ->
            assertTrue(call("log_water", """{"person":"nobody"}""").isError)
            assertTrue(call("log_water", """{"person":"robin","container":"jug"}""").isError)
            assertTrue(call("log_water", """{"person":"robin","amount":1,"unit":"kg"}""").isError)
            assertTrue(call("log_water", """{"person":"robin","amount":9,"unit":"l"}""").isError)
            assertTrue(call("log_water", """{"person":"robin","container":"glass","amount":200}""").isError)
        }
    }

    @Test
    fun withProposeScopesItWaitsForAPerson() {
        harness(listOf("plan=propose", "household=read")).run { call, _, _ ->
            val reply = call("log_water", """{"person":"robin"}""").obj
            assertEquals("proposed", reply["result"]!!.jsonObject["status"]!!.jsonPrimitive.content)
            assertEquals(0L, reply["water"]!!.jsonObject["totalMl"]!!.jsonPrimitive.long)
        }
    }

    @Test
    fun theHouseholdShowsWaterSettingsAndTheRecordHasTheWater() {
        val h = harness()
        h.run { call, _, _ ->
            call("log_water", """{"person":"robin","amount":300}""")
            val robin = call("get_household", "{}").obj["people"]!!.jsonArray.map { it.jsonObject }.first { it["id"]!!.jsonPrimitive.content == "robin" }
            assertEquals(750.0, robin["water"]!!.jsonObject["bottleMl"]!!.jsonPrimitive.double)
            val record = MealRecords.fromJson(call("export_meal_record", """{"person_id":"robin","from":"2026-10-27"}""").text)
            assertEquals(300.0, record.days.single().water!!.value)
            assertEquals(0.0, record.days.single().totals.energy.value, "water has no calories")
        }
    }
}
