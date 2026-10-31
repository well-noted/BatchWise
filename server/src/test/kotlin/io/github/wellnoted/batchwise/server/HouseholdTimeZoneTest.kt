package io.github.wellnoted.batchwise.server

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HouseholdTimeZoneTest {
    // 23:00 on 30 Oct in Phoenix (UTC-7, no DST) is already 31 Oct in UTC.
    private val lateEvening = "2026-10-31T06:00:00"

    @Test
    fun todayFollowsTheHouseholdZoneAcrossZones() {
        val clock = Clock.fixed(Instant.parse("${lateEvening}Z"), ZoneOffset.UTC)
        fun on(id: String?, fallback: ZoneId? = null) = HouseholdTime.today(clock, HouseholdTime.zone(id, fallback))
        assertEquals("2026-10-30", on("America/Phoenix"))
        assertEquals("2026-10-31", on("UTC"))
        assertEquals("2026-10-31", on("Asia/Tokyo"))
        assertEquals("2026-10-30", on("America/Los_Angeles"))
        // No zone set: the server's, else UTC; a bad id is not an error at read time.
        assertEquals("2026-10-30", on(null, ZoneId.of("America/Phoenix")))
        assertEquals("2026-10-31", on(null))
        assertEquals("2026-10-31", on("Not/AZone"))
        assertEquals("2026-10-30T23:00", HouseholdTime.nowMinute(clock, ZoneId.of("America/Phoenix")))
        assertTrue(HouseholdTime.valid("America/Phoenix"))
        assertFalse(HouseholdTime.valid("Phoenix"))
    }

    @Test
    fun anEveningPurchaseGetsTheHouseholdsDateAndItsCountdownUsesIt() {
        val h = ToolHarness(lateEvening)
        h.run { call, _, _ ->
            // Unset: the server (UTC here) is a day ahead.
            assertEquals("2026-10-31", h.service.today())
            val bad = call("set_time_zone", """{"zone":"Phoenix"}""")
            assertTrue(bad.isError, bad.text)
            val set = call("set_time_zone", """{"zone":"America/Phoenix"}""")
            assertFalse(set.isError, set.text)
            assertEquals("unchanged", call("set_time_zone", """{"zone":"America/Phoenix"}""").obj["status"]!!.jsonPrimitive.content)
            assertEquals("2026-10-30", h.service.today())
            assertEquals("2026-10-30T23:00", h.service.nowMinute())
            val hh = call("get_household", "{}").obj
            assertEquals("America/Phoenix", hh["timeZone"]!!.jsonPrimitive.content)
            assertEquals("2026-10-30", hh["today"]!!.jsonPrimitive.content)

            val saved = call("update_inventory", """{"items":[{"name":"Spinach","amount":1,"unit":"item","location":"fridge"}]}""")
            assertFalse(saved.isError, saved.text)
            val id = saved.obj["ids"]!!.jsonArray.single().jsonPrimitive.content
            assertEquals("2026-10-30", h.service.snapshot.data.inventory.first { it.id == id }.added)
            val row = call("get_inventory", "{}").json.jsonArray.map { it.jsonObject }.single { it["id"]!!.jsonPrimitive.content == id }
            // Leafy greens keep 5 days in the fridge: 10-30 + 5, counted from the household's 10-30.
            assertEquals("2026-11-04", row["useBy"]!!.jsonPrimitive.content)
            assertEquals("5", row["daysLeft"]!!.jsonPrimitive.content)

            // Clearing it goes back to the server's zone.
            call("set_time_zone", """{"zone":""}""")
            assertEquals("2026-10-31", h.service.today())
        }
    }
}
