package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TimeZoneTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false; classDiscriminator = "kind" }

    @Test
    fun oldHouseholdsDecodeWithNoZoneAndTheZoneRoundTrips() {
        val old = """{"household":{"people":[]},"inventory":[]}"""
        val data = json.decodeFromString(HouseholdData.serializer(), old)
        assertNull(data.household.timeZone)
        val set = data.copy(household = data.household.copy(timeZone = "America/Phoenix"))
        assertEquals("America/Phoenix", json.decodeFromString(HouseholdData.serializer(), json.encodeToString(HouseholdData.serializer(), set)).household.timeZone)
        // A phone that doesn't know the field (ignoreUnknownKeys) still reads the rest.
        assertEquals(emptyList(), json.decodeFromString(HouseholdData.serializer(), """{"household":{"people":[],"timeZone":"Asia/Tokyo"}}""").household.people)
    }

    @Test
    fun settingTheZoneIsOneUndoableChangeThatTouchesNoDates() {
        val s = Snapshot(data = HouseholdData(inventory = listOf(InventoryItem("a", "Rice", added = "2026-10-31"))))
        val change = json.decodeFromString(Change.serializer(), json.encodeToString(Change.serializer(), Change.SetTimeZone("America/Phoenix")))
        val after = change.apply(s)
        assertEquals("America/Phoenix", after.data.household.timeZone)
        assertEquals("2026-10-31", after.data.inventory.single().added)
        val undone = change.inverse(s).fold(after) { acc, c -> c.apply(acc) }
        assertNull(undone.data.household.timeZone)
    }
}
