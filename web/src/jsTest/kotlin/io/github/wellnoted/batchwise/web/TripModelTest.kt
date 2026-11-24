package io.github.wellnoted.batchwise.web

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Travel mode in the browser: the switch, the party, guests, and what each person's screens show. */
class TripModelTest {
    private class Server : Transport {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val answers = mutableMapOf<String, HttpResult>()
        override suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult {
            calls += Triple(method, path, body)
            return answers.entries.filter { "$method $path".startsWith(it.key) }.maxByOrNull { it.key.length }?.value
                ?: HttpResult(404, """{"error":"no route $method $path"}""")
        }

        fun lastChanges(): List<Change> {
            val body = Json.parseToJsonElement(calls.last { it.second == "/api/changes" }.third!!).jsonObject
            return WebJson.decodeFromJsonElement(ListSerializer(Change.serializer()), body["changes"]!!)
        }
    }

    private val thomas = Person("thomas", "Thomas", kcalOverride = 2200.0)
    private val ande = Person("ande", "Ande", kcalOverride = 1800.0)
    private val bea = Person("bea", "Bea", kcalOverride = 1900.0)

    private fun server(household: Household) = Server().apply {
        answers["GET /api/household"] = HttpResult(200, WebJson.encodeToString(Household.serializer(), household))
        answers["POST /api/changes"] = HttpResult(200, """{"status":"applied","changes":[]}""")
    }

    private fun me(personId: String?) = WebMe("d", "Edge", personId, null, "Home", "2026-11-08", 0)

    @Test
    fun theSwitchChangesOnlyThatMembersRecord() = runTest {
        val s = server(Household(people = listOf(thomas, ande, bea)))
        val model = SettingsModel(BatchWiseApi(s))
        model.load()
        assertTrue(model.setTravel(ande, true))
        val saved = assertIs<Change.UpsertPerson>(s.lastChanges().single()).person
        assertEquals("ande", saved.id)
        assertEquals("trip-ande", saved.tripId)
    }

    @Test
    fun comingHomeAndTravellingTogetherSendTheSameChangesEveryDeviceMakes() = runTest {
        val away = Household(people = listOf(thomas, ande.copy(tripId = "trip-ande"), bea.copy(tripId = "trip-bea")))
        val s = server(away)
        val model = SettingsModel(BatchWiseApi(s))
        model.load()
        assertTrue(model.travelWith(bea, away.person("ande")!!))
        assertEquals("trip-ande", assertIs<Change.UpsertPerson>(s.lastChanges().single()).person.tripId)
        assertTrue(model.setTravel(away.person("ande")!!, false))
        assertNull(assertIs<Change.UpsertPerson>(s.lastChanges().first()).person.tripId)
    }

    @Test
    fun aRefusalIsShownNotThrown() = runTest {
        val s = server(Household(people = listOf(thomas, ande)))
        val model = SettingsModel(BatchWiseApi(s))
        model.load()
        // Thomas isn't travelling, so Ande can't join him.
        assertEquals(false, model.travelWith(ande, thomas))
        assertTrue(model.error!!.contains("isn't travelling"), model.error)
    }

    @Test
    fun genericAndNamedGuestsJoinTheTrip() = runTest {
        val away = Household(people = listOf(thomas, ande.copy(tripId = "trip-ande")))
        val s = server(away)
        val model = SettingsModel(BatchWiseApi(s))
        model.load()
        assertTrue(model.addGenericGuest("trip-ande"))
        val generic = assertIs<Change.UpsertPerson>(s.lastChanges().single()).person
        assertEquals("Guest A", generic.name)
        assertEquals(2000.0, generic.dailyKcal())
        assertEquals("trip-ande", generic.tripId)

        // Someone by name goes through the person form, which carries the trip.
        val body = io.github.wellnoted.batchwise.core.people.Body(io.github.wellnoted.batchwise.core.people.Sex.FEMALE, 165.0, 60.0)
        assertTrue(model.savePerson(PersonDraft(null, name = "Mariah", kind = PersonKind.FRIEND, kcal = "1850", body = body, tripId = "trip-ande")))
        val mariah = assertIs<Change.UpsertPerson>(s.lastChanges().first()).person
        assertEquals("trip-ande", mariah.tripId)
        assertEquals(PersonKind.FRIEND, mariah.kind)
        assertEquals(1850.0, mariah.dailyKcal())
    }

    @Test
    fun editingSomeoneNeverFlipsTheirTravelMode() {
        val away = Household(people = listOf(thomas, ande.copy(tripId = "trip-ande")))
        val draft = PersonDraft.of(away.person("ande")!!, away).copy(name = "Ande P")
        // A form opened before they came home still holds the old trip; saving it changes their name, not their travel mode.
        val home = Household(people = listOf(thomas, ande))
        val person = (draft.changes(home).single() as Change.UpsertPerson).person
        assertEquals("Ande P", person.name)
        assertNull(person.tripId)
    }

    @Test
    fun eachPersonSeesTheirOwnPartyAndTheHouseholdSeesItsOwn() {
        val mariah = Person("mariah", "Mariah", PersonKind.FRIEND, kcalOverride = 1900.0, tripId = "trip-ande")
        val h = Household(people = listOf(thomas, ande.copy(tripId = "trip-ande"), bea, mariah))
        assertEquals("trip-ande", me("ande").tripIn(h))
        assertNull(me("thomas").tripIn(h))
        assertNull(me(null).tripIn(h), "a browser signed in for the whole household sees home")
        assertEquals(listOf("ande", "mariah"), h.shownTo(me("ande")).members().map { it.id })
        assertEquals(listOf("thomas", "bea"), h.shownTo(me("thomas")).members().map { it.id })
        assertEquals(listOf("thomas", "bea"), h.shownTo(me(null)).members().map { it.id })
        assertEquals(1, Trips.trips(h).size)
    }

    @Test
    fun aTravellersScreensAskTheServerForTheirTripNotTheHouseholds() = runTest {
        val s = Server().apply {
            answers["GET /api/shopping-list"] = HttpResult(200, """{"stores":{},"coveredByInventory":[],"problems":[]}""")
            answers["GET /api/days"] = HttpResult(200, """{"from":"2026-11-02","to":"2026-11-08","today":"2026-11-08","days":[]}""")
        }
        val api = BatchWiseApi(s)
        var trip: String? = "trip-ande"
        val shopping = ShoppingModel(api, "2026-11-08", trip = { trip })
        shopping.load()
        assertTrue(shopping.onTrip)
        assertTrue(s.calls.last().second.endsWith("&trip=trip-ande"), s.calls.last().second)
        val plan = PlanModel(api, "2026-11-08", trip = { trip })
        plan.load()
        assertTrue(s.calls.last().second.endsWith("&trip=trip-ande"), s.calls.last().second)

        trip = null
        shopping.load()
        assertEquals(false, shopping.onTrip)
        assertTrue("trip" !in s.calls.last().second, s.calls.last().second)
    }

    @Test
    fun aPersonKeepsTheirAvatarWhenTheScreenShowsOnlyTheirParty() {
        val h = Household(people = listOf(thomas, ande.copy(tripId = "trip-ande"), bea, Person("guest-a", "Guest A", PersonKind.GUEST, kcalOverride = 2000.0, tripId = "trip-ande")))
        val shown = h.scopedTo("trip-ande")
        assertEquals(listOf("ande", "guest-a"), shown.people.map { it.id })
        h.people.filter { it.id in listOf("ande", "guest-a") }.forEach { p ->
            assertEquals(io.github.wellnoted.batchwise.core.people.Avatars.of(h, p.id), io.github.wellnoted.batchwise.core.people.Avatars.of(shown, p.id), p.name)
        }
        assertEquals(listOf("thomas", "bea"), h.scopedTo(null).people.map { it.id })
        assertEquals(io.github.wellnoted.batchwise.core.people.Avatars.of(h, "bea"), io.github.wellnoted.batchwise.core.people.Avatars.of(h.scopedTo(null), "bea"))
    }

    @Test
    fun savingAStaleFormNeverFlipsTravelMode() {
        val home = Household(people = listOf(thomas, ande, bea))
        val form = PersonDraft.of(ande, home)                       // opened while Ande was at home
        val away = Household(people = listOf(thomas, ande.copy(tripId = "trip-ande"), bea))
        val saved = form.copy(name = "Andie").changes(away).filterIsInstance<Change.UpsertPerson>().single().person
        assertEquals("Andie", saved.name)
        assertEquals("trip-ande", saved.tripId, "the form doesn't carry travel mode, the record does")
        // Turning a travelling member into a friend takes them off the trip.
        val friend = PersonDraft.of(ande.copy(tripId = "trip-ande"), away).copy(kind = PersonKind.FRIEND).changes(away).filterIsInstance<Change.UpsertPerson>().single().person
        assertNull(friend.tripId)
    }
}
