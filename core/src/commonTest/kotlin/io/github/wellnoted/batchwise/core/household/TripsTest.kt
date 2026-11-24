package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.cooking.CookingAudience
import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.people.ActivityLevel
import io.github.wellnoted.batchwise.core.people.Body
import io.github.wellnoted.batchwise.core.people.EnergyEstimator
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.people.Sex
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.state.TripChanges
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TripsTest {
    private val thomas = Person("thomas", "Thomas", kcalOverride = 2200.0)
    private val ande = Person("ande", "Ande", kcalOverride = 1800.0)
    private val bea = Person("bea", "Bea", kcalOverride = 1900.0)
    private val wire = Json { encodeDefaults = true }

    private fun snap(vararg people: Person, plan: List<PlanEntry> = emptyList()) =
        Snapshot(data = HouseholdData(household = Household(people = people.toList()), plan = plan))

    private fun Snapshot.after(changes: List<Change>) = changes.fold(this) { s, c -> c.apply(s) }
    private val Snapshot.h get() = data.household
    private fun Snapshot.person(id: String) = h.person(id)!!

    private fun meal(id: String, date: String, vararg who: String) =
        PlanEntry(id, date, "dinner", MealSource.FromRecipe("bowl"), who.map { Attendee(it) })

    // ---- Travel mode on one account ----

    @Test
    fun travelModeOnlyChangesThePersonWhoTurnsItOn() {
        val before = snap(thomas, ande, bea)
        val changes = TripChanges.start(before.h, "ande")
        assertEquals(1, changes.size, "one record changes")
        val after = before.after(changes)
        assertNotNull(after.person("ande").tripId)
        assertEquals(thomas, after.person("thomas"))
        assertEquals(bea, after.person("bea"))
        assertEquals(listOf("ande"), Trips.travelers(after.h).map { it.id })
        assertEquals(listOf("thomas", "bea"), Trips.homeMembers(after.h).map { it.id })
    }

    @Test
    fun turningItOnTwiceChangesNothing() {
        val on = snap(thomas, ande).let { it.after(TripChanges.start(it.h, "ande")) }
        assertEquals(emptyList(), TripChanges.start(on.h, "ande"))
    }

    @Test
    fun onlyHouseholdMembersTravel() {
        val friend = Person("mariah", "Mariah", PersonKind.FRIEND, kcalOverride = 2000.0)
        assertFailsWith<IllegalArgumentException> { TripChanges.start(snap(thomas, friend).h, "mariah") }
        assertFailsWith<IllegalArgumentException> { TripChanges.start(snap(thomas).h, "nobody") }
    }

    @Test
    fun travellersCanTravelTogetherAndSeeWhoElseIsAway() {
        var s = snap(thomas, ande, bea)
        s = s.after(TripChanges.start(s.h, "ande"))
        // Bea hasn't turned travel on, so she can't be joined.
        assertFailsWith<IllegalArgumentException> { TripChanges.travelWith(s.h, "ande", "bea") }
        s = s.after(TripChanges.start(s.h, "bea"))
        assertEquals(listOf("bea"), Trips.joinable(s.h, "ande").map { it.id }, "the other travellers Ande could join")
        assertEquals(emptyList(), Trips.joinable(s.h, "thomas").map { it.id }.filter { it == "thomas" })

        s = s.after(TripChanges.travelWith(s.h, "bea", "ande"))
        assertEquals(s.person("ande").tripId, s.person("bea").tripId)
        assertEquals(listOf("bea"), Trips.companions(s.h, "ande").map { it.id })
        assertEquals(1, Trips.trips(s.h).size)
        assertEquals(emptyList(), Trips.joinable(s.h, "ande"), "nobody left to join")
        assertNull(s.person("thomas").tripId)
        assertEquals("Ande and Bea", Trips.label(Trips.trips(s.h).single()))
    }

    @Test
    fun aSoloTravellersGuestsComeWhenTheyJoinAnotherParty() {
        var s = snap(thomas, ande, bea)
        s = s.after(TripChanges.start(s.h, "ande")).after(TripChanges.start(s.h, "bea"))
        val bea1 = s.person("bea").tripId!!
        s = s.after(TripChanges.addGuest(s.h, bea1, Trips.genericGuest(s.h, bea1)))
        s = s.after(TripChanges.travelWith(s.h, "bea", "ande"))
        val trip = Trips.trips(s.h).single()
        assertEquals(listOf("ande", "bea"), trip.travelers.map { it.id })
        assertEquals(listOf("Guest A"), trip.guests.map { it.name })
    }

    @Test
    fun leavingTheLastTripTakesGenericGuestsAndKeepsSavedFriends() {
        var s = snap(thomas, ande)
        s = s.after(TripChanges.start(s.h, "ande"))
        val trip = s.person("ande").tripId!!
        val mariah = Trips.namedGuest(s.h, trip, "Mariah", Body(Sex.FEMALE, 165.0, 60.0))
        s = s.after(TripChanges.addGuest(s.h, trip, mariah))
        s = s.after(TripChanges.addGuest(s.h, trip, Trips.genericGuest(s.h, trip)))
        assertEquals(setOf("Mariah", "Guest A"), Trips.trip(s.h, trip)!!.guests.map { it.name }.toSet())

        s = s.after(TripChanges.leave(s.h, "ande"))
        assertNull(s.person("ande").tripId)
        assertTrue(Trips.trips(s.h).isEmpty())
        assertNull(s.h.person("guest-a"), "a generic guest is gone with the trip")
        assertNull(s.person("mariah").tripId, "a saved friend stays, off the trip")
        assertEquals(PersonKind.FRIEND, s.person("mariah").kind)
    }

    @Test
    fun aTravellerCanGoApartFromThePartyWithoutComingHome() {
        var s = snap(thomas, ande, bea)
        s = s.after(TripChanges.start(s.h, "ande")).after(TripChanges.start(s.h, "bea"))
        assertEquals(emptyList(), TripChanges.apart(s.h, "bea"), "already on her own")
        s = s.after(TripChanges.travelWith(s.h, "bea", "ande"))
        s = s.after(TripChanges.apart(s.h, "bea"))
        assertEquals(2, Trips.trips(s.h).size)
        assertNotNull(s.person("bea").tripId)
        assertTrue(s.person("bea").tripId != s.person("ande").tripId)
        assertEquals(listOf("thomas"), Trips.homeMembers(s.h).map { it.id })
    }

    @Test
    fun leavingAPartyThatStillHasTravellersKeepsItsGuests() {
        var s = snap(thomas, ande, bea)
        s = s.after(TripChanges.start(s.h, "ande")).after(TripChanges.start(s.h, "bea"))
        s = s.after(TripChanges.travelWith(s.h, "bea", "ande"))
        val trip = s.person("ande").tripId!!
        s = s.after(TripChanges.addGuest(s.h, trip, Trips.genericGuest(s.h, trip)))
        s = s.after(TripChanges.leave(s.h, "bea"))
        assertNull(s.person("bea").tripId)
        assertEquals(listOf("Guest A"), Trips.trip(s.h, trip)!!.guests.map { it.name })
        assertEquals(listOf("ande"), Trips.trip(s.h, trip)!!.travelers.map { it.id })
    }

    @Test
    fun travelModeUndoesExactly() {
        val s = snap(thomas, ande)
        val changes = TripChanges.start(s.h, "ande")
        val back = changes.flatMap { it.inverse(s) }.fold(s.after(changes)) { acc, c -> c.apply(acc) }
        assertEquals(s.h.people, back.h.people)
    }

    // ---- Guests ----

    @Test
    fun genericGuestsAreAtTheStandardTwoThousandCalories() {
        var s = snap(thomas, ande).let { it.after(TripChanges.start(it.h, "ande")) }
        val trip = s.person("ande").tripId!!
        repeat(2) { s = s.after(TripChanges.addGuest(s.h, trip, Trips.genericGuest(s.h, trip))) }
        val guests = Trips.trip(s.h, trip)!!.guests
        assertEquals(listOf("Guest A", "Guest B"), guests.map { it.name })
        assertEquals(listOf(2000.0, 2000.0), guests.map { it.dailyKcal() })
        assertEquals(listOf("guest-a", "guest-b"), guests.map { it.id })
        assertTrue(guests.all { it.kind == PersonKind.GUEST && it.tripId == trip })
    }

    @Test
    fun aFreedLetterIsReusedAndNamesAreNeverRepeated() {
        var s = snap(thomas, ande).let { it.after(TripChanges.start(it.h, "ande")) }
        val trip = s.person("ande").tripId!!
        repeat(3) { s = s.after(TripChanges.addGuest(s.h, trip, Trips.genericGuest(s.h, trip))) }
        s = s.after(TripChanges.removeGuest(s.h, "guest-b"))
        assertEquals("Guest B", Trips.genericGuest(s.h, trip).name)
    }

    @Test
    fun aNamedGuestIsSizedFromTheirBodyAndKeepsTheirRestrictions() {
        var s = snap(thomas, ande).let { it.after(TripChanges.start(it.h, "ande")) }
        val trip = s.person("ande").tripId!!
        val body = Trips.bodyFor(Sex.FEMALE, 168.0, 64.0, 29, ActivityLevel.MODERATE)!!
        val nuts = Restriction(DietRule.ALLERGEN_PEANUT, Severity.ALLERGY)
        val mariah = Trips.namedGuest(s.h, trip, " Mariah ", body, listOf(nuts))
        s = s.after(TripChanges.addGuest(s.h, trip, mariah))
        val saved = s.person("mariah")
        assertEquals("Mariah", saved.name)
        assertEquals(PersonKind.FRIEND, saved.kind)
        assertEquals(listOf(nuts), saved.restrictions)
        assertNull(saved.kcalOverride, "calories follow the body")
        assertEquals(EnergyEstimator.tdee(body), saved.dailyKcal(), 0.001)
        assertTrue(saved.dailyKcal() in 1500.0..2600.0, "a plausible day: ${saved.dailyKcal()}")
        // Another Mariah gets her own id.
        assertEquals("mariah-2", Trips.namedGuest(s.h, trip, "Mariah", body).id)
    }

    @Test
    fun guestBodyNeedsRealNumbers() {
        assertNull(Trips.bodyFor(Sex.FEMALE, null, 60.0))
        assertNull(Trips.bodyFor(Sex.FEMALE, 40.0, 60.0))
        assertNotNull(Trips.bodyFor(Sex.UNSPECIFIED, 170.0, 70.0))
        assertEquals(35, Trips.bodyFor(Sex.MALE, 180.0, 80.0)!!.ageYears, "age is optional")
    }

    @Test
    fun guestsJoinOnlyARunningTripAndMembersAreNotGuests() {
        val s = snap(thomas, ande)
        assertFailsWith<IllegalArgumentException> { TripChanges.addGuest(s.h, "trip-ande", Trips.genericGuest(s.h, "trip-ande")) }
        val on = s.after(TripChanges.start(s.h, "ande"))
        assertFailsWith<IllegalArgumentException> { TripChanges.addGuest(on.h, on.person("ande").tripId!!, thomas) }
    }

    @Test
    fun aSavedFriendCanBeBroughtAlong() {
        val friend = Person("mariah", "Mariah", PersonKind.FRIEND, kcalOverride = 1900.0)
        var s = snap(thomas, ande, friend).let { it.after(TripChanges.start(it.h, "ande")) }
        val trip = s.person("ande").tripId!!
        s = s.after(TripChanges.addSaved(s.h, trip, "mariah"))
        assertEquals(trip, s.person("mariah").tripId)
        assertEquals(emptyList(), TripChanges.addSaved(s.h, trip, "mariah"), "already along")
        s = s.after(TripChanges.removeGuest(s.h, "mariah"))
        assertNull(s.person("mariah").tripId)
    }

    // ---- Which plan a meal is on ----

    @Test
    fun aMealIsStampedWithTheTripItsPeopleAreOn() {
        var s = snap(thomas, ande).let { it.after(TripChanges.start(it.h, "ande")) }
        val trip = s.person("ande").tripId!!
        s = s.after(TripChanges.addGuest(s.h, trip, Trips.genericGuest(s.h, trip)))
        s = s.after(listOf(Change.UpsertPlanEntry(meal("t1", "2026-11-10", "ande", "guest-a")), Change.UpsertPlanEntry(meal("h1", "2026-11-10", "thomas"))))
        assertEquals(trip, s.data.plan.first { it.id == "t1" }.tripId)
        assertNull(s.data.plan.first { it.id == "h1" }.tripId)
    }

    @Test
    fun aTripsMealsStayOnItsPlanAfterTheTripEnds() {
        var s = snap(thomas, ande).let { it.after(TripChanges.start(it.h, "ande")) }
        val trip = s.person("ande").tripId!!
        s = s.after(listOf(Change.UpsertPlanEntry(meal("t1", "2026-11-10", "ande"))))
        s = s.after(TripChanges.leave(s.h, "ande"))
        assertEquals(emptyList(), Trips.inScope(s.h, s.data.plan, PlanScope.Home).map { it.id }, "the trip's meals are not the household's")
        assertEquals(listOf("t1"), Trips.inScope(s.h, s.data.plan, PlanScope.OnTrip(trip)).map { it.id })
    }

    @Test
    fun theHouseholdPlanLeavesOutWhoeverIsAway() {
        val dinner = meal("both", "2026-11-10", "thomas", "ande")
        val solo = meal("solo", "2026-11-10", "ande")
        val home = meal("home", "2026-11-10", "thomas")
        var s = snap(thomas, ande, plan = listOf(dinner, solo, home))
        assertEquals(listOf("both", "solo", "home"), Trips.inScope(s.h, s.data.plan, PlanScope.Home).map { it.id })
        s = s.after(TripChanges.start(s.h, "ande"))
        val atHome = Trips.inScope(s.h, s.data.plan, PlanScope.Home)
        assertEquals(listOf("both", "home"), atHome.map { it.id }, "Ande's own meal leaves the household's plan")
        assertEquals(listOf("thomas"), atHome.first().attendees.map { it.personId }, "and so does her share of the shared one")
        // Her own, not yet stamped meal belongs on her trip's plan.
        assertEquals(listOf("solo"), Trips.inScope(s.h, s.data.plan, PlanScope.OnTrip(s.person("ande").tripId!!)).map { it.id })
    }

    @Test
    fun peopleWhoAreAwayCannotShareAMealWithPeopleAtHome() {
        var s = snap(thomas, ande, bea)
        assertNull(Trips.cannotShare(s.h, listOf("thomas", "ande")))
        s = s.after(TripChanges.start(s.h, "ande"))
        assertNull(Trips.cannotShare(s.h, listOf("ande")))
        assertNull(Trips.cannotShare(s.h, listOf("thomas", "bea")))
        val message = Trips.cannotShare(s.h, listOf("thomas", "ande"))
        assertNotNull(message)
        assertTrue("Ande" in message)
        s = s.after(TripChanges.start(s.h, "bea"))
        assertNotNull(Trips.cannotShare(s.h, listOf("ande", "bea")), "different parties")
        s = s.after(TripChanges.travelWith(s.h, "bea", "ande"))
        assertNull(Trips.cannotShare(s.h, listOf("ande", "bea")))
    }

    @Test
    fun everyoneOnATripIsEveryoneEatingIt() {
        var s = snap(thomas, ande, bea)
        s = s.after(TripChanges.start(s.h, "ande"))
        val trip = s.person("ande").tripId!!
        s = s.after(TripChanges.addGuest(s.h, trip, Trips.genericGuest(s.h, trip)))
        val eating = meal("t1", "2026-11-10", "ande", "guest-a")
        assertEquals("everyone", CookingAudience.choose("bowl", listOf(eating), "2026-11-10", s.h)!!.label)
        val onlyAnde = meal("t2", "2026-11-11", "ande")
        assertEquals("Ande's portion", CookingAudience.choose("bowl", listOf(onlyAnde), "2026-11-11", s.h)!!.label)
        val homeDinner = meal("h1", "2026-11-12", "thomas", "bea")
        assertEquals("everyone", CookingAudience.choose("bowl", listOf(homeDinner), "2026-11-12", s.h)!!.label, "Ande being away doesn't stop it being everyone at home")
    }

    // ---- Older apps ----

    @Test
    fun peopleAndMealsLookTheSameToOlderAppsUntilTheyTravel() {
        val person = wire.encodeToString(Person.serializer(), thomas)
        assertFalse("tripId" in person)
        assertNull(wire.decodeFromString(Person.serializer(), """{"id":"thomas","name":"Thomas","kcalOverride":2200.0}""").tripId)
        assertFalse("tripId" in wire.encodeToString(PlanEntry.serializer(), meal("p", "2026-11-10", "thomas")))
        assertTrue("tripId" in wire.encodeToString(Person.serializer(), thomas.copy(tripId = "trip-thomas")))
        assertTrue("tripId" in wire.encodeToString(PlanEntry.serializer(), meal("p", "2026-11-10", "thomas").copy(tripId = "trip-thomas")))
    }

    @Test
    fun theSyncFeedCarriesTheStampedMeal() {
        val s = snap(thomas, ande).let { it.after(TripChanges.start(it.h, "ande")) }
        val trip = s.person("ande").tripId!!
        val whole = Change.UpsertPlanEntry(meal("t1", "2026-11-10", "ande")).wholeRecords(s)
        assertEquals(trip, (whole.single() as Change.UpsertPlanEntry).entry.tripId)
    }
}
