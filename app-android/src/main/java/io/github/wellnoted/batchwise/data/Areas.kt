package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.StorageArea
import io.github.wellnoted.batchwise.core.household.StorageAreas
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot

/** What the storage-area picker and its manage section do, as plain functions over the household and inventory. */
object AreaEdits {
    /** An area with how many inventory items sit in it. */
    data class Listing(val area: StorageArea, val count: Int)

    fun listing(household: Household?, inventory: List<InventoryItem>): List<Listing> {
        val areas = StorageAreas.list(household ?: Household())
        val counts = inventory.groupingBy { StorageAreas.areaOf(areas, it).id }.eachCount()
        return areas.map { Listing(it, counts[it.id] ?: 0) }
    }

    /** The change that adds an area called [name]. Throws a message to show when the name is empty or taken. */
    fun add(household: Household?, name: String, type: StorageLocation): Change {
        val areas = StorageAreas.list(household ?: Household())
        val clean = StorageAreas.requireName(areas, name)
        return Change.UpsertStorageArea(StorageArea(StorageAreas.newId(areas, clean), clean, type))
    }

    /** The change that renames [area] (its id, and so its items, stay). */
    fun rename(household: Household?, area: StorageArea, name: String): Change {
        val areas = StorageAreas.list(household ?: Household())
        return Change.UpsertStorageArea(area.copy(name = StorageAreas.requireName(areas, name, except = area.id)))
    }

    /**
     * The changes that remove [area]: it must be empty, or [moveTo] says where its items go, which happens in the same
     * write (to an area of another type they freeze or thaw). Throws a message to show otherwise.
     */
    fun remove(household: Household?, inventory: List<InventoryItem>, area: StorageArea, moveTo: StorageArea?, today: IsoDate): List<Change> =
        StorageAreas.removal(Snapshot(data = HouseholdData(household = household ?: Household(), inventory = inventory)), area, moveTo, today)

    /** Moves [item] (or [count] of its units into [newId]) into [area]; across types it freezes or thaws. */
    fun move(item: InventoryItem, area: StorageArea, today: IsoDate, count: Double? = null, newId: String? = null): Change =
        Change.MoveInventory(item.id, area.type, today, count = count, newId = newId, name = item.name, area = area.id)

    /** The area to show for [item]. */
    fun areaOf(areas: List<StorageArea>, item: InventoryItem): StorageArea = StorageAreas.areaOf(areas, item)

    /** Where to name [item]'s place: its area, with the type only when the name doesn't say it. */
    fun placeName(areas: List<StorageArea>, item: InventoryItem): String = areaOf(areas, item).name

    /** The area one tap sends an item to in [type] (freeze, thaw): the only one of that type, or null when the person has to choose. */
    fun quickTarget(areas: List<StorageArea>, type: StorageLocation): StorageArea? = StorageAreas.onlyAreaOf(areas, type)
}
