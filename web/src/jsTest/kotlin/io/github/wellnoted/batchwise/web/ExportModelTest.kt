package io.github.wellnoted.batchwise.web

import io.github.wellnoted.batchwise.core.export.ExportSheet
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.people.Person
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Settings export card: this week by default, the signed-in person's own plan, and the download links. */
class ExportModelTest {
    private val household = Household(people = listOf(Person("thomas", "Thomas", kcalOverride = 2200.0), Person("ande", "Ande", kcalOverride = 1800.0, tripId = "trip-ande")))

    @Test
    fun itOpensOnThisWeekAndTheHouseholdsMeals() {
        val m = ExportModel("2026-11-04", null, usUnits = true)
        assertEquals("2026-11-02", m.from)
        assertEquals("2026-11-08", m.to)
        assertEquals("/api/export/meals.csv?from=2026-11-02&to=2026-11-08&units=us", m.href(ExportSheet.MEALS))
        assertEquals("/api/export/totals.csv?from=2026-11-02&to=2026-11-08&units=us", m.href(ExportSheet.TOTALS))
        assertEquals("batchwise-meals-2026-11-02-to-2026-11-08.csv", m.fileName(ExportSheet.MEALS, household))
        assertTrue(m.valid)
    }

    @Test
    fun aTravellerOpensOnTheirTripAndMetricIsInTheLink() {
        val m = ExportModel("2026-11-04", "trip-ande", usUnits = false)
        m.us = false
        assertEquals("/api/export/ingredients.csv?from=2026-11-02&to=2026-11-08&units=metric&trip=trip-ande", m.href(ExportSheet.INGREDIENTS))
        assertEquals("batchwise-ingredients-trip-ande-2026-11-02-to-2026-11-08.csv", m.fileName(ExportSheet.INGREDIENTS, household))
        m.trip = null
        assertFalse("trip=" in m.href(ExportSheet.MEALS))
    }

    @Test
    fun aBackwardsOrYearsLongRangeIsNotOffered() {
        val m = ExportModel("2026-11-04", null, usUnits = true)
        m.from = "2026-11-09"; m.to = "2026-11-02"
        assertFalse(m.valid)
        m.from = "2025-01-01"; m.to = "2026-11-02"
        assertFalse(m.valid)
        m.from = "2026-01-01"; m.to = "2026-12-31"
        assertTrue(m.valid)
    }

    @Test
    fun usBrowsersGetOuncesAndTheRestGrams() {
        assertTrue(ExportModel.prefersUs("en-US"))
        assertTrue(ExportModel.prefersUs("en"))
        assertFalse(ExportModel.prefersUs("en-GB"))
        assertFalse(ExportModel.prefersUs("de-DE"))
    }

    @Test
    fun theMainDownloadIsTheWorkbookAndKeepsTheSameDaysTripAndUnits() {
        val m = ExportModel("2026-11-04", "trip-ande", usUnits = false)
        m.us = false
        assertEquals("/api/export/workbook.xlsx?from=2026-11-02&to=2026-11-08&units=metric&trip=trip-ande", m.workbookHref())
        assertEquals("batchwise-meals-trip-ande-2026-11-02-to-2026-11-08.xlsx", m.workbookName(household))
        m.trip = null
        assertEquals("/api/export/workbook.xlsx?from=2026-11-02&to=2026-11-08&units=metric", m.workbookHref())
        assertEquals("batchwise-meals-2026-11-02-to-2026-11-08.xlsx", m.workbookName(household))
    }

    @Test
    fun aFirstDayAfterTheLastMovesTheLastAndTheOtherWayRound() {
        val m = ExportModel("2026-11-04", null, usUnits = true)
        m.pickFrom("2026-11-20")
        assertEquals("2026-11-20", m.from); assertEquals("2026-11-20", m.to, "the range is never backwards")
        assertTrue(m.valid); assertEquals(null, m.problem)
        m.pickTo("2026-11-05")
        assertEquals("2026-11-05", m.to); assertEquals("2026-11-05", m.from)
        m.pickFrom("")
        assertEquals("2026-11-05", m.from, "clearing the date field changes nothing")
    }

    @Test
    fun moreThanAYearSaysSoAndCannotBeDownloaded() {
        val m = ExportModel("2026-11-04", null, usUnits = true)
        m.pickFrom("2025-01-01"); m.pickTo("2026-11-02")
        assertFalse(m.valid)
        assertEquals("That's more than a year. Pick 366 days or fewer.", m.problem)
        m.pickFrom("2026-01-01"); m.pickTo("2026-12-31")
        assertEquals(null, m.problem)
    }
}
