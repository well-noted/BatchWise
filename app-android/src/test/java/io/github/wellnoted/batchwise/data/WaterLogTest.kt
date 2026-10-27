package io.github.wellnoted.batchwise.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.household.WaterSettings
import io.github.wellnoted.batchwise.core.people.Body
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.Sex
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.db.AppDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Water on the phone: the Day card's adds, undo, settings and the assistant's tools. People are invented. */
class WaterLogTest {
    private val day = "2026-10-27"
    private val today = LocalDate.now().toString()
    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

    private fun storeWithPeople() = memoryStore().apply {
        commit("People", listOf(
            Change.UpsertPerson(Person("pip", "Pip", kcalOverride = 2000.0)),
            Change.UpsertPerson(Person("rowan", "Rowan", body = Body(Sex.FEMALE, 165.0, 60.0))),
        ))
    }

    @Test
    fun eachTapIsItsOwnUndoableAdd() {
        val s = storeWithPeople()
        val first = WaterLog.add(s, "pip", day, 250.0)!!
        val second = WaterLog.add(s, "pip", day, 500.0)!!
        WaterLog.add(s, "rowan", day, 250.0)
        assertEquals(750.0, WaterLog.day(s, "pip", day)!!.totalMl)
        assertEquals(250.0, WaterLog.day(s, "rowan", day)!!.totalMl, "each person's own")
        s.undo(second)
        assertEquals(listOf(250.0), WaterLog.day(s, "pip", day)!!.addsMl)
        s.undo(first)
        assertEquals(0.0, WaterLog.day(s, "pip", day)!!.totalMl)
        assertTrue(s.water(day, day).none { it.personId == "pip" }, "an empty day leaves no row")
    }

    @Test
    fun takingTheLastOneOffAndClearing() {
        val s = storeWithPeople()
        WaterLog.add(s, "pip", day, 250.0)
        WaterLog.add(s, "pip", day, 500.0)
        val off = WaterLog.removeLast(s, "pip", day)!!
        assertEquals(listOf(250.0), WaterLog.day(s, "pip", day)!!.addsMl)
        s.undo(off)
        assertEquals(listOf(250.0, 500.0), WaterLog.day(s, "pip", day)!!.addsMl)
        val cleared = WaterLog.clear(s, "pip", day)!!
        assertEquals(0.0, WaterLog.day(s, "pip", day)!!.totalMl)
        assertNull(WaterLog.removeLast(s, "pip", day), "nothing left to take off")
        assertNull(WaterLog.clear(s, "pip", day))
        s.undo(cleared)
        assertEquals(750.0, WaterLog.day(s, "pip", day)!!.totalMl)
    }

    @Test
    fun settingsGoalAndProgress() {
        val s = storeWithPeople()
        assertEquals(2500.0, WaterLog.day(s, "pip", day)!!.goalMl, "no weight: 2.5 L")
        assertEquals(2000.0, WaterLog.day(s, "rowan", day)!!.goalMl, "60 kg × 35 ml, to the nearest 250 ml")
        assertTrue(WaterLog.day(s, "pip", day)!!.settings.enabled, "on by default")
        assertNotNull(WaterLog.setSettings(s, "pip", WaterSettings(enabled = false, goalMl = 2000.0, glassMl = 300.0)))
        assertNull(WaterLog.setSettings(s, "pip", WaterSettings(enabled = false, goalMl = 2000.0, glassMl = 300.0)), "nothing changed")
        val d = WaterLog.day(s, "pip", day)!!
        assertFalse(d.settings.enabled)
        assertEquals(300.0, d.settings.glassMl)
        WaterLog.add(s, "pip", day, 1500.0)
        assertEquals(0.75f, WaterLog.day(s, "pip", day)!!.progress)
        WaterLog.add(s, "pip", day, 1500.0)
        assertEquals(1f, WaterLog.day(s, "pip", day)!!.progress, "full at the goal and past it")
    }

    @Test
    fun aServerSnapshotKeepsTheWater() {
        val s = storeWithPeople()
        s.applyRemote(listOf(Change.AddWater("pip", day, 250.0), Change.AddWater("pip", day, 250.0)))
        val fresh = memoryStore()
        fresh.replaceWith(Snapshot(data = HouseholdData(household = s.household()!!, water = s.water(day, day))))
        assertEquals(listOf(250.0, 250.0), fresh.water(day, day).single().addsMl)
    }

    @Test
    fun version5DatabaseUpgrades() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        AppDatabase.Schema.create(driver)
        driver.execute(null, "DROP TABLE water_day", 0)
        AppSchema.migrate(driver, 5, AppSchema.VERSION)
        AppSchema.migrate(driver, 5, AppSchema.VERSION) // safe to run twice
        val s = Store(driver)
        s.commit("People", listOf(Change.UpsertPerson(Person("pip", "Pip", kcalOverride = 2000.0))))
        WaterLog.add(s, "pip", day, 250.0)
        assertEquals(250.0, WaterLog.day(s, "pip", day)!!.totalMl)
    }

    @Test
    fun theAssistantLogsAndReadsWater() {
        val s = storeWithPeople()
        val catalog = AppCatalog(s, testFoods())
        val tools = AgentTools(s, catalog, Matching(s, catalog))
        val bottle = tools.execute("log_water", obj("""{"person":"pip","container":"bottle"}"""))
        assertFalse(bottle.isError, bottle.result.toString())
        assertNotNull(bottle.undoId)
        val two = tools.execute("log_water", obj("""{"person":"pip","container":"glass","count":2}""")).result.jsonObject["water"]!!.jsonObject
        assertEquals(today, two["date"]!!.jsonPrimitive.content)
        assertEquals(1000, two["totalMl"]!!.jsonPrimitive.int)
        assertEquals(listOf(500, 250, 250), two["addsMl"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals("1 of 2.5 L", two["metric"]!!.jsonPrimitive.content)
        tools.execute("log_water", obj("""{"person":"pip","amount":12,"unit":"fl_oz"}"""))
        val off = tools.execute("log_water", obj("""{"person":"pip","remove_last":true}"""))
        assertEquals(1000, off.result.jsonObject["water"]!!.jsonObject["totalMl"]!!.jsonPrimitive.int)
        val read = tools.execute("get_water", obj("""{"person":"pip"}""")).result.jsonObject
        assertEquals(2500, read["goalMl"]!!.jsonPrimitive.int)
        assertTrue(read["on"]!!.jsonPrimitive.boolean)
        assertTrue(tools.execute("log_water", obj("""{"person":"nobody"}""")).isError)
        assertTrue(tools.execute("log_water", obj("""{"person":"pip","container":"jug"}""")).isError)
        assertTrue(tools.execute("log_water", obj("""{"person":"pip","amount":1,"unit":"kg"}""")).isError)
        val pip = tools.execute("get_household", obj("{}")).result.jsonObject["people"]!!.jsonArray.map { it.jsonObject }.first { it["id"]!!.jsonPrimitive.content == "pip" }
        assertEquals(500, pip["water"]!!.jsonObject["bottleMl"]!!.jsonPrimitive.int)
    }

    @Test
    fun theMealRecordHasTheDaysWater() {
        val s = storeWithPeople()
        WaterLog.add(s, "pip", day, 750.0)
        val record = MealRecordExport.build(s, AppCatalog(s, testFoods()), "pip", day, day, today = day, generatedAt = "2026-10-27T20:00:00Z")
        assertEquals(750.0, record.days.single().water!!.value)
    }
}
