package io.github.wellnoted.batchwise.core.shopping

import io.github.wellnoted.batchwise.core.cart.CartPushes
import io.github.wellnoted.batchwise.core.household.PlanScope
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A trip's hand-added items and cart record are its own; the household's JSON and keys are as they were. */
class TripExtrasTest {
    private val household = ExtraItem("x-1", "Paper towels")
    private val trip = ExtraItem("x-2", "Sunscreen", tripId = "trip-ande")

    @Test
    fun anItemIsOnTheListOfItsOwnScopeOnly() {
        assertTrue(household.isOn(PlanScope.Home))
        assertFalse(household.isOn(PlanScope.OnTrip("trip-ande")))
        assertTrue(trip.isOn(PlanScope.OnTrip("trip-ande")))
        assertFalse(trip.isOn(PlanScope.OnTrip("trip-bea")))
        assertFalse(trip.isOn(PlanScope.Home))
    }

    @Test
    fun theTripIsLeftOutOfTheJsonWhileNullSoOlderAppsSeeNoChange() {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        assertFalse("tripId" in json.encodeToString(ExtraItem.serializer(), household))
        val back = json.decodeFromString(ExtraItem.serializer(), json.encodeToString(ExtraItem.serializer(), trip))
        assertEquals("trip-ande", back.tripId)
        assertEquals(household, json.decodeFromString(ExtraItem.serializer(), """{"id":"x-1","name":"Paper towels"}"""))
    }

    @Test
    fun aTripsCartRecordKeyDiffersFromTheHouseholdsOverTheSameDates() {
        assertEquals("2026-11-10..2026-11-16", CartPushes.listKey("2026-11-10", "2026-11-16"))
        assertEquals("2026-11-10..2026-11-16", CartPushes.listKey("2026-11-10", "2026-11-16", null))
        assertEquals("2026-11-10..2026-11-16@trip-ande", CartPushes.listKey("2026-11-10", "2026-11-16", "trip-ande"))
    }
}
