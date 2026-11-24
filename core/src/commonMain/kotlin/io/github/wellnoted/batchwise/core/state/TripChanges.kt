package io.github.wellnoted.batchwise.core.state

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind

/**
 * The edits behind travel mode, as the same [Change]s on every device. Each one
 * touches only the records of the people it names, so a member switching
 * travel on or off never changes another member (see [Trips]).
 */
object TripChanges {
    /**
     * Turns travel mode on for [personId], alone: a party of one, apart from the household. Nothing
     * for someone already travelling. Other members who are travelling can then be joined ([travelWith]).
     */
    fun start(h: Household, personId: String): List<Change> {
        val person = member(h, personId)
        if (person.tripId != null) return emptyList()
        return listOf(Change.UpsertPerson(person.copy(tripId = Trips.freeTripId(h, person.id))))
    }

    /**
     * Makes [personId] travel with [otherId], who must already be travelling: they join that party. When they
     * were travelling on their own, the guests they had come along.
     */
    fun travelWith(h: Household, personId: String, otherId: String): List<Change> {
        require(personId != otherId) { "someone can't travel with themselves" }
        val person = member(h, personId)
        val other = member(h, otherId)
        val target = other.tripId ?: throw IllegalArgumentException("${other.name} isn't travelling; turn travel mode on for them first")
        if (person.tripId == target) return emptyList()
        val old = person.tripId?.let { Trips.trip(h, it) }
        val guests = old?.takeIf { it.travelers.singleOrNull()?.id == person.id }?.guests.orEmpty()
        return listOf<Change>(Change.UpsertPerson(person.copy(tripId = target))) + guests.map { Change.UpsertPerson(it.copy(tripId = target)) }
    }

    /**
     * Keeps [personId] travelling but on their own again: out of the party they were in and into one of their
     * own. Nothing when they already travel alone. The guests stay with whoever is left in the old party.
     */
    fun apart(h: Household, personId: String): List<Change> {
        val person = member(h, personId)
        val id = person.tripId ?: return emptyList()
        if ((Trips.trip(h, id)?.travelers?.size ?: 1) <= 1) return emptyList()
        return listOf(Change.UpsertPerson(person.copy(tripId = Trips.freeTripId(h, person.id))))
    }

    /**
     * Turns travel mode off for [personId]: they're back in the household, and the party goes on without
     * them. When they were the last one in it the trip is over: guests added as "Guest A" and so on go, and
     * saved friends stay as friends, ready for the next trip.
     */
    fun leave(h: Household, personId: String): List<Change> {
        val person = member(h, personId)
        val id = person.tripId ?: return emptyList()
        val party = Trips.trip(h, id)
        val last = party == null || party.travelers.all { it.id == person.id }
        val guests = if (last) h.people.filter { it.kind != PersonKind.MEMBER && it.tripId == id } else emptyList()
        return listOf<Change>(Change.UpsertPerson(person.copy(tripId = null))) + guests.map { releasing(it) }
    }

    /** Brings [guest] along on [tripId]. */
    fun addGuest(h: Household, tripId: String, guest: Person): List<Change> {
        requireTrip(h, tripId)
        require(guest.kind != PersonKind.MEMBER) { "${guest.name} is a household member; they turn travel mode on for themselves" }
        require(h.person(guest.id)?.kind != PersonKind.MEMBER) { "${guest.id} is a household member's id" }
        return listOf(Change.UpsertPerson(guest.copy(tripId = tripId)))
    }

    /** Brings a friend already saved in the household ([personId]) on [tripId]. */
    fun addSaved(h: Household, tripId: String, personId: String): List<Change> {
        requireTrip(h, tripId)
        val p = h.person(personId) ?: throw IllegalArgumentException("nobody has the id $personId")
        require(p.kind != PersonKind.MEMBER) { "${p.name} is a household member; they turn travel mode on for themselves" }
        if (p.tripId == tripId) return emptyList()
        require(p.tripId == null) { "${p.name} is already on another trip" }
        return listOf(Change.UpsertPerson(p.copy(tripId = tripId)))
    }

    /** Takes a guest off their trip: a "Guest A" goes, a saved friend stays in the household's friends. */
    fun removeGuest(h: Household, personId: String): List<Change> {
        val p = h.person(personId) ?: throw IllegalArgumentException("nobody has the id $personId")
        require(p.kind != PersonKind.MEMBER) { "${p.name} is a household member; they turn travel mode off for themselves" }
        if (p.tripId == null) return emptyList()
        return listOf(releasing(p))
    }

    private fun releasing(guest: Person): Change =
        if (guest.kind == PersonKind.GUEST) Change.DeletePerson(guest.id) else Change.UpsertPerson(guest.copy(tripId = null))

    private fun member(h: Household, personId: String): Person {
        val p = h.person(personId) ?: throw IllegalArgumentException("nobody has the id $personId")
        require(p.kind == PersonKind.MEMBER) { "${p.name} isn't a household member; guests join a trip from the member who brings them" }
        return p
    }

    private fun requireTrip(h: Household, tripId: String) {
        require(Trips.trip(h, tripId) != null) { "no trip $tripId has anyone travelling; a household member turns travel mode on first" }
    }
}
