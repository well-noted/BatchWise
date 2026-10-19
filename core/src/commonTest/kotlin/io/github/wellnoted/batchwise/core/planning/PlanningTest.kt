package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.macros.MacroSplit
import io.github.wellnoted.batchwise.core.people.ActivityLevel
import io.github.wellnoted.batchwise.core.people.Body
import io.github.wellnoted.batchwise.core.people.EnergyEstimator
import io.github.wellnoted.batchwise.core.people.Goal
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.Sex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnergyAndMacrosTest {
    @Test
    fun mifflinStJeor() {
        assertEquals(1780.0, EnergyEstimator.bmr(Body(Sex.MALE, 180.0, 80.0, 30)), 1e-9)
        assertEquals(1614.0, EnergyEstimator.bmr(Body(Sex.FEMALE, 180.0, 80.0, 30)), 1e-9)
        assertEquals(1780.0 * 1.55, EnergyEstimator.tdee(Body(Sex.MALE, 180.0, 80.0, 30, ActivityLevel.MODERATE)), 1e-9)
    }

    @Test
    fun personTargetsUseOverrideOrEstimate() {
        val thomas = Person("t", "Thomas", kcalOverride = 2200.0, macroProfile = MacroProfile.HIGH_PROTEIN)
        assertEquals(2200.0, thomas.dailyKcal())
        assertEquals(220.0, thomas.dailyTarget().proteinG, 1e-9)

        val guest = Person.quickGuest("g", "Ian", Sex.MALE, 178.0, 82.0)
        assertTrue(guest.dailyKcal() in 2000.0..3000.0)

        val cutting = guest.copy(goal = Goal.LOSE)
        assertEquals(guest.dailyKcal() * 0.8, cutting.dailyKcal(), 1e-9)

        assertFailsWith<IllegalArgumentException> { Person("x", "Nobody") }
    }

    @Test
    fun macroProfiles() {
        val t = MacroProfile.parseCode("p40-c30-f30")!!.target(2000.0)
        assertEquals(200.0, t.proteinG, 1e-9)
        assertEquals(150.0, t.carbsG, 1e-9)
        assertEquals(2000.0 * 0.3 / 9, t.fatG, 1e-9)
        assertNull(MacroProfile.parseCode("p40-c30-f40"))
        assertNull(MacroProfile.parseCode("protein"))

        val grams = MacroProfile("g", "Grams", MacroSplit.Grams(180.0, 200.0, 70.0)).target(9999.0)
        assertEquals(180.0 * 4 + 200 * 4 + 70 * 9, grams.kcal, 1e-9)

        val perKg = MacroProfile("k", "2 g/kg", MacroSplit.ProteinPerKg(2.0, 30.0)).target(2400.0, 80.0)
        assertEquals(160.0, perKg.proteinG, 1e-9)
        assertEquals(2400.0, perKg.proteinG * 4 + perKg.carbsG * 4 + perKg.fatG * 9, 1e-9)

        assertFailsWith<IllegalArgumentException> { MacroSplit.Percent(50.0, 30.0, 30.0) }
    }
}

class DayTemplateTest {
    private val daily = MacroProfile.BALANCED.target(2200.0)

    @Test
    fun sharesSplitTheDay() {
        val t = DayTemplate.STANDARD.occasionTargets(daily)
        assertEquals(2200.0, t.values.sumOf { it.kcal }, 1e-9)
        assertEquals(2200.0 * 0.15, t.getValue("snack1").kcal, 1e-9)
    }

    @Test
    fun fastAndFeastDays() {
        assertTrue(DayTemplate.FAST.occasionTargets(daily).isEmpty())
        assertEquals(2200.0 * 1.3, DayTemplate.FEAST.occasionTargets(daily).values.sumOf { it.kcal }, 1e-9)
        assertEquals(550.0, DayTemplate.FIVE_TWO_FAST.occasionTargets(daily).getValue("meal").kcal, 1e-9)
    }

    @Test
    fun occasionsCanBeAddedPerDay() {
        val doubleSnack = DayTemplate.STANDARD.withOccasion(Occasion("snack2", "Second snack", 15.0))
        val t = doubleSnack.occasionTargets(daily)
        assertEquals(5, t.size)
        assertEquals(2200.0, t.values.sumOf { it.kcal }, 1e-9) // same day total, spread wider
        assertFailsWith<IllegalArgumentException> { doubleSnack.withOccasion(Occasion("snack2", "dup", 1.0)) }
    }
}

class CompensationTest {
    private fun days(vararg settled: Double?, base: Double = 2200.0) = settled.map { CompensationDay(base, it) }

    @Test
    fun rollingSpreadsOverNextDays() {
        val r = Compensation.apply(days(2500.0, null, null, null, null), CompensationSettings())
        assertEquals(listOf(2200.0, 2100.0, 2100.0, 2100.0, 2200.0), r.adjustedKcal.map { kotlin.math.round(it) })
        assertEquals(0.0, r.unabsorbedKcal, 1e-9)
    }

    @Test
    fun rollingRespectsCapAndReportsRemainder() {
        val r = Compensation.apply(days(3500.0, null, null, null), CompensationSettings())
        assertEquals(2200.0 - 330.0, r.adjustedKcal[1], 1e-9)
        assertEquals(1300.0 - 990.0, r.unabsorbedKcal, 1e-6)
    }

    @Test
    fun undereatingRaisesLaterDays() {
        val r = Compensation.apply(days(1900.0, null, null, null), CompensationSettings())
        assertEquals(2300.0, r.adjustedKcal[1], 1e-9)
    }

    @Test
    fun fastDaysAbsorbNothing() {
        val d = listOf(CompensationDay(2200.0, 2500.0), CompensationDay(0.0), CompensationDay(2200.0), CompensationDay(2200.0), CompensationDay(2200.0))
        val r = Compensation.apply(d, CompensationSettings())
        assertEquals(0.0, r.adjustedKcal[1])
        assertEquals(2100.0, r.adjustedKcal[2], 1e-9)
    }

    @Test
    fun windowBudgetAndOffAndDeadband() {
        val week = days(2000.0, 2000.0, null, null, null, null, null)
        val r = Compensation.apply(week, CompensationSettings(mode = CompensationMode.WINDOW_BUDGET))
        assertTrue(r.adjustedKcal.drop(2).all { kotlin.math.abs(it - 2280.0) < 1e-9 })

        val off = Compensation.apply(days(3000.0, null), CompensationSettings(mode = CompensationMode.OFF))
        assertEquals(listOf(2200.0, 2200.0), off.adjustedKcal)

        val small = Compensation.apply(days(2230.0, null), CompensationSettings())
        assertEquals(2200.0, small.adjustedKcal[1])
    }
}
