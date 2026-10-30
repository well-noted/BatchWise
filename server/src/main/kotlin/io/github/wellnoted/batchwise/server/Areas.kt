package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StorageArea
import io.github.wellnoted.batchwise.core.household.StorageAreas
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.ProposalStatus
import io.github.wellnoted.batchwise.server.web.parseLocation
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A storage area with how many inventory items sit in it. */
@Serializable
data class AreaView(val id: String, val name: String, val type: String, val items: Int)

/** What an area write did: the area as it is now (null once removed), where its items went, and the write's status. */
@Serializable
data class AreaResult(
    val area: AreaView? = null,
    @SerialName("moved_items") val movedItems: Int = 0,
    val result: SubmitResult,
)

/** The household's storage areas (the four defaults until it makes its own), with item counts. */
fun BatchWiseService.listAreas(s: Snapshot = snapshot): List<AreaView> {
    val areas = StorageAreas.list(s.data.household)
    val counts = s.data.inventory.groupingBy { StorageAreas.areaOf(areas, it).id }.eachCount()
    return areas.map { AreaView(it.id, it.name, it.type.name.lowercase(), counts[it.id] ?: 0) }
}

/**
 * An area by id or name. An unknown one lists the valid areas; when a waiting proposal would add an area of that
 * name, it says so, since nothing can use an area before someone approves it.
 */
fun BatchWiseService.resolveArea(ref: String, s: Snapshot = snapshot): StorageArea {
    val areas = StorageAreas.list(s.data.household)
    return try {
        StorageAreas.resolve(areas, ref)
    } catch (e: IllegalArgumentException) {
        val waiting = store.proposals.filter { it.status == ProposalStatus.PENDING }.flatMap { it.changes }
            .filterIsInstance<Change.UpsertStorageArea>().any { it.area.name.equals(ref.trim(), ignoreCase = true) || it.area.id == ref.trim() }
        if (waiting) throw IllegalArgumentException("the storage area '$ref' is waiting for approval in the app; use it once someone approves it")
        throw e
    }
}

/** The area an item write is for: [ref] by id or name, else [type]'s only area. Several areas of one type make it a choice, so it asks. */
fun BatchWiseService.areaFor(type: StorageLocation, ref: String?, s: Snapshot = snapshot): StorageArea {
    val areas = StorageAreas.list(s.data.household)
    if (ref != null) {
        val area = resolveArea(ref, s)
        require(area.type == type) { "${area.name} is a ${area.type.name.lowercase()} area, not a ${type.name.lowercase()} one" }
        return area
    }
    return StorageAreas.onlyAreaOf(areas, type) ?: throw IllegalArgumentException(
        "there is more than one ${type.name.lowercase()} area, so say which one (area): ${StorageAreas.describe(areas.filter { it.type == type })}",
    )
}

suspend fun BatchWiseService.addArea(p: Principal, name: String, type: StorageLocation): AreaResult {
    val s = snapshot
    val areas = StorageAreas.list(s.data.household)
    val clean = StorageAreas.requireName(areas, name)
    val area = StorageArea(StorageAreas.newId(areas, clean), clean, type)
    val result = submit(p, "Add storage area $clean", listOf(Change.UpsertStorageArea(area)))
    return AreaResult(AreaView(area.id, area.name, type.name.lowercase(), 0), 0, result)
}

suspend fun BatchWiseService.renameArea(p: Principal, ref: String, name: String): AreaResult {
    val s = snapshot
    val areas = StorageAreas.list(s.data.household)
    val area = resolveArea(ref, s)
    val clean = StorageAreas.requireName(areas, name, except = area.id)
    val renamed = area.copy(name = clean)
    val result = submit(p, "Rename storage area ${area.name} to $clean", listOf(Change.UpsertStorageArea(renamed)))
    val count = listAreas(s).firstOrNull { it.id == area.id }?.items ?: 0
    return AreaResult(AreaView(renamed.id, clean, renamed.type.name.lowercase(), count), 0, result)
}

/**
 * Removes an area. One that still holds items is refused unless [moveTo] names the area they go to, which happens
 * in the same write (across types they freeze or thaw like move_inventory does).
 */
suspend fun BatchWiseService.removeArea(p: Principal, ref: String, moveTo: String?): AreaResult {
    val s = snapshot
    val area = resolveArea(ref, s)
    val dest = moveTo?.let { resolveArea(it, s) }
    val changes = StorageAreas.removal(s, area, dest, today())
    val moved = changes.count { it is Change.MoveInventory }
    val summary = "Remove storage area ${area.name}" + (dest?.let { ", moving $moved item${if (moved == 1) "" else "s"} to ${it.name}" } ?: "")
    return AreaResult(null, moved, submit(p, summary, changes))
}

/** The area an item sits in, as agents read it. */
fun areaJson(s: Snapshot, item: InventoryItem): StorageArea = StorageAreas.areaOf(s.data.household, item)

/** `fridge`, `freezer`… for a tool argument; used by the area tools. */
fun areaType(s: String): StorageLocation = parseLocation(s)
