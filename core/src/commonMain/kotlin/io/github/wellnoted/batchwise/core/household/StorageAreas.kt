package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import kotlinx.serialization.Serializable

/**
 * A named place the household keeps food: "Garage freezer", "Kitchen fridge". Its [type] is the existing
 * [StorageLocation], which drives use-by estimates, freezing and thawing and leftover order. The [id] never
 * changes, so renaming is safe.
 */
@Serializable
data class StorageArea(val id: String, val name: String, val type: StorageLocation)

/** Default areas, lookup by id or name, and the rules for removing an area. */
object StorageAreas {
    /** The same id on every phone and the server, so nobody creates a second "Freezer". */
    fun defaultId(type: StorageLocation) = "area-${type.name.lowercase()}"

    fun defaultName(type: StorageLocation) = type.name.lowercase().replaceFirstChar { it.uppercase() }

    fun defaultArea(type: StorageLocation) = StorageArea(defaultId(type), defaultName(type), type)

    val DEFAULTS: List<StorageArea> = StorageLocation.entries.map(::defaultArea)

    /** The household's areas; the four defaults until it has made its own. */
    fun list(h: Household): List<StorageArea> = h.storageAreas.ifEmpty { DEFAULTS }

    /** The area [item] sits in. Old items, and ones naming an area that is gone or of another type, belong to their type's default area. */
    fun areaOf(h: Household, item: InventoryItem): StorageArea = areaOf(list(h), item)

    fun areaOf(areas: List<StorageArea>, item: InventoryItem): StorageArea {
        item.areaId?.let { id -> areas.firstOrNull { it.id == id && it.type == item.location }?.let { return it } }
        return fallback(areas, item.location)
    }

    /** Where items of [type] with no (valid) area belong: its default area, else the first area of that type, else the default, unlisted. */
    fun fallback(areas: List<StorageArea>, type: StorageLocation): StorageArea =
        areas.firstOrNull { it.id == defaultId(type) } ?: areas.firstOrNull { it.type == type } ?: defaultArea(type)

    /** The area to use for a location when none was named, or null when several areas of that type make it a choice. */
    fun onlyAreaOf(areas: List<StorageArea>, type: StorageLocation): StorageArea? =
        areas.filter { it.type == type }.let { if (it.size <= 1) it.firstOrNull() ?: defaultArea(type) else null }

    /** "id (Name, freezer)" lines for error messages. */
    fun describe(areas: List<StorageArea>) = areas.joinToString("; ") { "${it.id} (${it.name}, ${it.type.name.lowercase()})" }

    /** An area by id or by name (case-insensitive). Throws with the valid areas when it is unknown or ambiguous. */
    fun resolve(areas: List<StorageArea>, ref: String): StorageArea {
        val key = ref.trim()
        areas.firstOrNull { it.id == key }?.let { return it }
        val named = areas.filter { it.name.equals(key, ignoreCase = true) }
        if (named.size == 1) return named[0]
        require(named.isEmpty()) { "'$ref' matches more than one area: ${describe(named)}. Use the id." }
        throw IllegalArgumentException("no storage area '$ref'. Areas: ${describe(areas)}")
    }

    /** Throws unless [name] is a usable area name that no other area (except [except]) has. */
    fun requireName(areas: List<StorageArea>, name: String, except: String? = null): String {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "an area needs a name" }
        require(areas.none { it.id != except && it.name.equals(clean, ignoreCase = true) }) { "there is already an area called '$clean'" }
        return clean
    }

    /** An id for a new area named [name] that no area has. */
    fun newId(areas: List<StorageArea>, name: String): String {
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "area" }
        return generateSequence(1) { it + 1 }.map { n -> "area-$slug" + if (n == 1) "" else "-$n" }.first { c -> areas.none { it.id == c } }
    }

    fun itemsIn(s: Snapshot, area: StorageArea): List<InventoryItem> {
        val areas = list(s.data.household)
        return s.data.inventory.filter { areaOf(areas, it).id == area.id }
    }

    /**
     * The changes that remove [area]. An area that holds items is refused unless [moveTo] names another area,
     * which they all move into in the same write (a move across types freezes or thaws them like a
     * [Change.MoveInventory] does). The last area of a type goes only once nothing of that type is left in it.
     */
    fun removal(s: Snapshot, area: StorageArea, moveTo: StorageArea?, on: IsoDate): List<Change> {
        val areas = list(s.data.household)
        val items = itemsIn(s, area)
        val others = areas.filter { it.id != area.id }
        if (items.isNotEmpty() && moveTo == null) {
            val lastOfType = areas.none { it.id != area.id && it.type == area.type }
            throw IllegalArgumentException(
                "${area.name} still holds ${items.size} item${if (items.size == 1) "" else "s"}" +
                    (if (lastOfType) " and it is the last ${area.type.name.lowercase()} area" else "") +
                    ". Say where to move them (move_items_to): ${describe(others)}",
            )
        }
        if (moveTo != null) require(moveTo.id != area.id) { "move_items_to must be a different area than ${area.name}" }
        val moves = if (moveTo == null) emptyList() else items.map { Change.MoveInventory(it.id, moveTo.type, on, area = moveTo.id, name = it.name) }
        return moves + Change.DeleteStorageArea(area.id)
    }
}
