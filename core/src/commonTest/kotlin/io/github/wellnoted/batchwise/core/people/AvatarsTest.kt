package io.github.wellnoted.batchwise.core.people

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AvatarsTest {
    private val wire = Json { classDiscriminator = "kind"; encodeDefaults = true; ignoreUnknownKeys = true }
    private val thomas = Person("thomas", "Thomas", kcalOverride = 2200.0)
    private val ande = Person("ande", "Ande", kcalOverride = 1800.0)

    @Test
    fun aPickIsLeftOutOfTheJsonUntilMade() {
        val json = wire.encodeToString(Person.serializer(), thomas)
        assertFalse("avatar" in json, "people who haven't picked look as they did")
        assertNull(wire.decodeFromString(Person.serializer(), """{"id":"thomas","name":"Thomas","kcalOverride":2200.0}""").avatar)
    }

    @Test
    fun aPickTravelsWithTheirPerson() {
        val change = Change.UpsertPerson(thomas.copy(avatar = "🦖"))
        val json = wire.encodeToString(Change.serializer(), change)
        assertTrue("🦖" in json)
        assertEquals(change, wire.decodeFromString(Change.serializer(), json))
    }

    @Test
    fun thePickWinsOverTheDefault() {
        val h = Household(people = listOf(thomas, ande.copy(avatar = "🦄")))
        assertEquals(Avatars.default(h, "thomas"), Avatars.of(h, "thomas"))
        assertEquals("🦄", Avatars.of(h, "ande"))
        assertEquals(Avatars.default(h, "nobody"), Avatars.of(h, "nobody"))
    }
}
