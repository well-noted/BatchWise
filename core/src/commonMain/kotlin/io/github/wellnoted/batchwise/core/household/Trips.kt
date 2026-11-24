package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.people.ActivityLevel
import io.github.wellnoted.batchwise.core.people.Body
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind

/**
 * Which part of the plan something belongs to: the household at home, or one
 * trip's travelling party. Each has its own meals, shopping list and people.
 */
sealed interface PlanScope {
    /** The household at home: everyone whose travel mode is off. */
    data object Home : PlanScope

    /** The travelling party that shares [tripId]: members with travel mode on, and the guests they brought. */
    data class OnTrip(override val tripId: String) : PlanScope

    val tripId: String? get() = null

    companion object {
        fun of(tripId: String?): PlanScope = if (tripId.isNullOrBlank()) Home else OnTrip(tripId)

        /** Null, blank or "home" is [Home]; anything else is a trip id. */
        fun parse(text: String?): PlanScope = if (text.isNullOrBlank() || text.trim().equals("home", ignoreCase = true)) Home else OnTrip(text.trim())
    }
}

/** A travelling party as people see it: the household members who are away together, and the guests with them. */
data class Trip(val id: String, val travelers: List<Person>, val guests: List<Person>) {
    val everyone: List<Person> get() = travelers + guests
}

/**
 * Travel mode. A household member can switch it on for themselves; that
 * separates them from the household without touching anyone else. Members who
 * are also travelling can say they travel together, which puts them in one
 * party. Guests (a sister, a friend) join a party; the party plans, shops and
 * cooks on its own, away from the household's plan, shopping list and
 * inventory. See [io.github.wellnoted.batchwise.core.state.TripChanges] for the edits.
 *
 * A person's [Person.tripId] says which party they're in; a meal's
 * [PlanEntry.tripId] says whose plan it's on.
 */
object Trips {
    /** What a guest with nothing known about them is planned at. */
    const val STANDARD_GUEST_KCAL = 2000.0

    /** The trip [personId] is on, or null at home (and for someone nobody knows). */
    fun tripOf(h: Household, personId: String): String? = h.person(personId)?.tripId

    /** The scope a person sees: their trip's, else the household's. A viewer with no person (a household-wide browser) sees home. */
    fun scopeOf(h: Household, personId: String?): PlanScope = PlanScope.of(personId?.let { tripOf(h, it) })

    /** The household members whose travel mode is on. */
    fun travelers(h: Household): List<Person> = h.people.filter { it.kind == PersonKind.MEMBER && it.tripId != null }

    /** The household members who are home: the ones everyone's default plans, lists and day totals cover. */
    fun homeMembers(h: Household): List<Person> = h.people.filter { it.kind == PersonKind.MEMBER && it.tripId == null }

    /** Every trip with at least one household member travelling, in the order its first traveller appears. */
    fun trips(h: Household): List<Trip> =
        travelers(h).groupBy { it.tripId!! }.map { (id, members) -> Trip(id, members, h.people.filter { it.kind != PersonKind.MEMBER && it.tripId == id }) }

    fun trip(h: Household, tripId: String): Trip? = trips(h).firstOrNull { it.id == tripId }

    /** Travelling members who travel with [personId] (the same party, not counting them). */
    fun companions(h: Household, personId: String): List<Person> {
        val id = tripOf(h, personId) ?: return emptyList()
        return travelers(h).filter { it.tripId == id && it.id != personId }
    }

    /** Other travelling members [personId] isn't travelling with: who they could join. */
    fun joinable(h: Household, personId: String): List<Person> {
        val id = tripOf(h, personId)
        return travelers(h).filter { it.id != personId && it.tripId != id }
    }

    /** The people a [scope] plans for: the members at home, or everyone in the party. */
    fun people(h: Household, scope: PlanScope): List<Person> = when (scope) {
        PlanScope.Home -> homeMembers(h)
        is PlanScope.OnTrip -> trip(h, scope.tripId)?.everyone.orEmpty()
    }

    /** A short name for a trip's party: "Ande", "Ande and Bea", "Ande, Bea and 2 guests". */
    fun label(trip: Trip): String {
        val names = trip.travelers.map { it.name }
        val who = when (names.size) {
            0 -> "Trip"
            1 -> names[0]
            else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
        }
        return if (trip.guests.isEmpty()) who else "$who with ${trip.guests.size} guest${if (trip.guests.size == 1) "" else "s"}"
    }

    // ---- Which plan a meal is on ----

    /**
     * The trip everyone in [personIds] is on, or null when none of it applies:
     * nobody, someone at home, someone unknown, or people on different trips.
     * A meal with a mix of people is the household's.
     */
    fun sharedTrip(h: Household, personIds: Collection<String>): String? {
        val trips = personIds.map { tripOf(h, it) }.distinct()
        return trips.singleOrNull()
    }

    /** The trip a meal is on: the one stamped on it, else the one all its attendees share, else null for home. */
    fun tripOf(h: Household, e: PlanEntry): String? = e.tripId ?: sharedTrip(h, e.attendees.map { it.personId })

    /** [e] with its trip stamped from who is eating it, so it stays on that trip's plan once everyone is home. */
    fun stamp(h: Household, e: PlanEntry): PlanEntry = if (e.tripId != null) e else sharedTrip(h, e.attendees.map { it.personId })?.let { e.copy(tripId = it) } ?: e

    /**
     * [plan] as [scope] sees it. A trip sees the meals on its plan. The household sees its own meals
     * without the people who are away: someone's travel mode on takes them out of the household's
     * future meals, so nobody shops or cooks for them, and a meal left with nobody is dropped.
     */
    fun inScope(h: Household, plan: List<PlanEntry>, scope: PlanScope): List<PlanEntry> = when (scope) {
        is PlanScope.OnTrip -> plan.filter { tripOf(h, it) == scope.tripId }
        PlanScope.Home -> plan.mapNotNull { e ->
            if (tripOf(h, e) != null) return@mapNotNull null
            val here = e.attendees.filter { tripOf(h, it.personId) == null }
            when {
                here.size == e.attendees.size -> e
                here.isEmpty() -> null
                else -> e.copy(attendees = here)
            }
        }
    }

    /**
     * A sentence when [personIds] can't eat one meal together: someone is on a trip and someone isn't,
     * or they're on different trips. Null when they can.
     */
    fun cannotShare(h: Household, personIds: Collection<String>): String? {
        val ids = personIds.distinct()
        val trips = ids.map { tripOf(h, it) }.distinct()
        if (trips.size <= 1) return null
        val away = ids.filter { tripOf(h, it) != null }.map { h.person(it)?.name ?: it }
        return "${away.joinToString()} ${if (away.size == 1) "is" else "are"} travelling, so can't share a meal with people at home or on another trip. Plan the trip's meals with its own party."
    }

    // ---- Guests ----

    /**
     * A guest nothing is known about, planned at [STANDARD_GUEST_KCAL] a day: "Guest A", then "Guest B" and
     * so on, the first letter no one in the household already has. Joins [tripId].
     */
    fun genericGuest(h: Household, tripId: String): Person {
        val names = h.people.map { it.name }.toSet()
        val letter = ('A'..'Z').firstOrNull { "Guest $it" !in names }
        val name = letter?.let { "Guest $it" } ?: generateSequence(27) { it + 1 }.map { "Guest $it" }.first { it !in names }
        val id = freePersonId(h, name.lowercase().replace(' ', '-'))
        return Person(id, name, PersonKind.GUEST, kcalOverride = STANDARD_GUEST_KCAL, tripId = tripId)
    }

    /**
     * A guest known by name, sized by [body] (sex, height, weight, age and activity decide their calories),
     * with whatever they can't or won't eat. Saved as a friend so the next trip can bring them back.
     */
    fun namedGuest(
        h: Household,
        tripId: String,
        name: String,
        body: Body,
        restrictions: List<io.github.wellnoted.batchwise.core.food.Restriction> = emptyList(),
        child: Boolean = false,
    ): Person {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "a guest needs a name" }
        return Person(
            freePersonId(h, clean.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "guest" }),
            clean, PersonKind.FRIEND, body = body, restrictions = restrictions, child = child, tripId = tripId,
        )
    }

    /** [Body] for a guest from the numbers people have to hand, or null while one is missing or out of range. See [io.github.wellnoted.batchwise.core.people.CalorieWorkout]. */
    fun bodyFor(sex: io.github.wellnoted.batchwise.core.people.Sex, heightCm: Double?, weightKg: Double?, ageYears: Int? = null, activity: ActivityLevel = ActivityLevel.LIGHT): Body? =
        io.github.wellnoted.batchwise.core.people.CalorieWorkout.workOut(
            sex, heightCm, weightKg, ageYears ?: 35, activity, io.github.wellnoted.batchwise.core.people.Goal.MAINTAIN,
        )?.first

    private fun freePersonId(h: Household, base: String): String {
        var id = base
        var n = 2
        while (h.person(id) != null) id = "$base-${n++}"
        return id
    }

    /** An unused trip id for [personId]'s party. */
    fun freeTripId(h: Household, personId: String): String {
        val used = h.people.mapNotNull { it.tripId }.toSet()
        var id = "trip-$personId"
        var n = 2
        while (id in used) id = "trip-$personId-${n++}"
        return id
    }
}
