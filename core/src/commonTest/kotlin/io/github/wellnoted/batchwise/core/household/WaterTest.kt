package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.people.Body
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.Sex
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Water each person logs, and their water settings. People are invented. */
class WaterTest {
    private val seeded = listOf(
        Change.UpsertPerson(Person("robin", "Robin", kcalOverride = 2000.0)),
        Change.UpsertPerson(Person("kai", "Kai", body = Body(Sex.MALE, 180.0, 80.0))),
    ).fold(Snapshot()) { s, c -> c.apply(s) }

    private fun Snapshot.run(vararg changes: Change) = changes.fold(this) { s, c -> c.apply(s) }
    private fun Snapshot.total(person: String, date: String = DAY) = Water.totalMl(data.water, person, date)

    @Test
    fun addsArePerPersonAndDay() {
        val s = seeded.run(Change.AddWater("robin", DAY, 250.0), Change.AddWater("robin", DAY, 500.0), Change.AddWater("kai", DAY, 250.0), Change.AddWater("robin", "2026-10-28", 250.0))
        assertEquals(750.0, s.total("robin"))
        assertEquals(250.0, s.total("kai"))
        assertEquals(250.0, s.total("robin", "2026-10-28"))
        assertEquals(listOf(250.0, 500.0), s.data.water.first { it.key == "robin:$DAY" }.addsMl)
    }

    @Test
    fun eachAddUndoesOnItsOwn() {
        val once = seeded.run(Change.AddWater("robin", DAY, 250.0))
        val add = Change.AddWater("robin", DAY, 500.0)
        val inverse = add.inverse(once)
        val twice = add.apply(once)
        assertEquals(750.0, twice.total("robin"))
        assertEquals(once.data.water, inverse.fold(twice) { s, c -> c.apply(s) }.data.water)
        assertTrue(add.mergeable, "two phones adding water both count")
    }

    @Test
    fun takingTheLastOneOffAndUndoingThat() {
        val s = seeded.run(Change.AddWater("robin", DAY, 250.0), Change.AddWater("robin", DAY, 500.0))
        val off = Change.RemoveWater("robin", DAY, 500.0)
        val after = off.apply(s)
        assertEquals(250.0, after.total("robin"))
        assertEquals(s.data.water, off.inverse(s).fold(after) { acc, c -> c.apply(acc) }.data.water)
        assertEquals(after, Change.RemoveWater("robin", DAY, 330.0).apply(after), "nothing that size, nothing changes")
        assertTrue(Change.RemoveWater("robin", DAY, 330.0).inverse(after).isEmpty())
    }

    @Test
    fun clearingTheDayLeavesNoRecordAndUndoBringsItBack() {
        val s = seeded.run(Change.AddWater("robin", DAY, 250.0), Change.AddWater("robin", DAY, 250.0))
        val clear = Change.SetWater("robin", DAY, emptyList())
        val cleared = clear.apply(s)
        assertTrue(cleared.data.water.isEmpty())
        assertEquals(s.data.water, clear.inverse(s).fold(cleared) { acc, c -> c.apply(acc) }.data.water)
        // Taking the only add off leaves no record either.
        assertTrue(Change.RemoveWater("kai", DAY, 250.0).apply(seeded.run(Change.AddWater("kai", DAY, 250.0))).data.water.isEmpty())
    }

    @Test
    fun wholeRecordsCarryTheDayAsItIsAfter() {
        val s = seeded.run(Change.AddWater("robin", DAY, 250.0))
        assertEquals(listOf(Change.SetWater("robin", DAY, listOf(250.0, 500.0))), Change.AddWater("robin", DAY, 500.0).wholeRecords(s))
        assertEquals(listOf(Change.SetWater("robin", DAY, emptyList())), Change.RemoveWater("robin", DAY, 250.0).wholeRecords(s))
    }

    @Test
    fun nobodyOrNothingIsRefused() {
        assertEquals(seeded, Change.AddWater("nobody", DAY, 250.0).apply(seeded), "only people in the household")
        assertTrue(Change.AddWater("nobody", DAY, 250.0).inverse(seeded).isEmpty())
        assertFailsWith<IllegalArgumentException> { Change.AddWater("robin", DAY, 0.0) }
        assertFailsWith<IllegalArgumentException> { Change.AddWater("robin", DAY, 6000.0) }
        assertFailsWith<IllegalArgumentException> { Change.AddWater("robin", "27/10", 250.0) }
    }

    @Test
    fun waterIsNoPartOfNutrition() {
        // Water lives in its own list: nothing that adds up what people ate or drank reads it.
        val s = seeded.run(Change.AddWater("robin", DAY, 500.0))
        assertTrue(s.data.drinks.isEmpty() && s.data.drinkCounts.isEmpty() && s.data.plan.isEmpty())
    }

    @Test
    fun theGoalIsSuggestedFromWeightOrTwoAndAHalfLitres() {
        assertEquals(2500.0, WaterSettings().goalFor(seeded.data.household.person("robin")), "no body: 2.5 L")
        assertEquals(2750.0, WaterSettings().goalFor(seeded.data.household.person("kai")), "80 kg × 35 ml, to the nearest 250 ml")
        assertEquals(1500.0, WaterSettings.suggestedGoalMl(30.0))
        assertEquals(4000.0, WaterSettings.suggestedGoalMl(150.0))
        assertEquals(3000.0, WaterSettings(goalMl = 3000.0).goalFor(seeded.data.household.person("kai")), "their own goal wins")
    }

    @Test
    fun settingsStayInRange() {
        val n = WaterSettings(goalMl = 100.0, glassMl = 5.0, bottleMl = 9000.0).normalized()
        assertEquals(WaterSettings.MIN_GOAL, n.goalMl)
        assertEquals(WaterSettings.MIN_CONTAINER, n.glassMl)
        assertEquals(WaterSettings.MAX_CONTAINER, n.bottleMl)
    }

    @Test
    fun amountsTheWayPeopleSayThem() {
        assertEquals("250 ml", Water.format(250.0, false))
        assertEquals("2.5 L", Water.format(2500.0, false))
        assertEquals("2.75 L", Water.format(2750.0, false))
        assertEquals("8 fl oz", Water.format(236.6, true))
        assertEquals("1.25 of 2.5 L", Water.progress(1250.0, 2500.0, false))
        assertEquals("0 of 2.5 L", Water.progress(0.0, 2500.0, false))
        assertEquals("17 of 85 fl oz", Water.progress(500.0, 2500.0, true))
        assertEquals(500.0, Water.toMl(0.5, "l"))
        assertEquals(500.0, Water.toMl(0.5, "litres"))
        assertEquals(Water.ML_PER_FL_OZ * 16, Water.toMl(16.0, "fl_oz"))
        assertEquals(Water.ML_PER_FL_OZ * 16, Water.toMl(16.0, "oz"))
        assertEquals(null, Water.toMl(1.0, "g"))
    }

    @Test
    fun defaultsStayOutOfTheJsonAndOldDataStillReads() {
        val json = Json { classDiscriminator = "kind" }
        val person = Person("robin", "Robin", kcalOverride = 2000.0)
        assertFalse("water" in json.encodeToString(Person.serializer(), person))
        assertFalse("water" in json.encodeToString(HouseholdData.serializer(), HouseholdData()))
        val off = person.copy(water = WaterSettings(enabled = false))
        assertEquals(off, json.decodeFromString(Person.serializer(), json.encodeToString(Person.serializer(), off)))
        val data = seeded.run(Change.AddWater("robin", DAY, 250.0)).data
        assertEquals(data, json.decodeFromString(HouseholdData.serializer(), json.encodeToString(HouseholdData.serializer(), data)))
        val change: Change = Change.AddWater("robin", DAY, 250.0)
        assertTrue("\"kind\":\"add_water\"" in json.encodeToString(Change.serializer(), change))
    }

    private companion object {
        const val DAY = "2026-10-27"
    }
}
