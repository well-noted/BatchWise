package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageArea
import io.github.wellnoted.batchwise.core.household.StorageAreas
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import kotlin.math.floor

/** Leftover containers: which one a planned meal is eaten from, and which are still free to plan. */
object Leftovers {
    /**
     * The container [personId] eats [entry] from: a leftover entry's own item,
     * or for a meal cooked ahead, their container of that recipe (their own
     * before anyone's, the fridge before the freezer, oldest first, then by area name). Null for
     * a meal eaten fresh.
     */
    fun containerFor(entry: PlanEntry, personId: String, inventory: List<InventoryItem>, areas: List<StorageArea> = emptyList()): InventoryItem? = when (val src = entry.source) {
        is MealSource.Leftover -> inventory.firstOrNull { it.id == src.inventoryItemId }
        is MealSource.FromRecipe -> if (!entry.fromContainer) null else candidates(src.recipeId, personId, inventory, areas).firstOrNull()
        else -> null
    }

    /** [personId]'s containers of [recipeId] in the order they're eaten from: their own first, the fridge before the freezer, oldest first. */
    fun candidates(recipeId: String, personId: String, inventory: List<InventoryItem>, areas: List<StorageArea> = emptyList()) =
        inventory.filter { it.recipeId == recipeId && (it.personId == personId || it.personId == null) && (it.quantity?.amount ?: 0.0) > 0 }
            .sortedWith(compareBy<InventoryItem>({ it.personId == null }, { it.location == StorageLocation.FREEZER }, { it.added ?: "" }, { item -> if (areas.isEmpty()) "" else StorageAreas.areaOf(areas, item).name.lowercase() }, { it.id }))

    /**
     * What marking [entry] eaten by [personId] (or not, with [eaten] false)
     * does, as one batch: the mark, and a container out of the fridge or back
     * in. Eating the last container of a batch removes its item; unmarking
     * then only clears the mark (undo brings the container back).
     *
     * A recipe meal eaten before anyone cooked it through the app (logged
     * afterwards, or made on the spot) also counts as cooked on its own day,
     * so its ingredients come off the shopping list and it stays out of prep
     * and thawing. Unmarking leaves the cook date; undo reverts both.
     *
     * A recipe that's ready to eat ([PrepStyle.READY_TO_EAT]) is never cooked,
     * so eating it is when it leaves the kitchen: with [catalog], its
     * ingredients come out of the inventory then, the way
     * [Cooking.cookEntries] takes them out of a cook. [s] needs the recipe
     * and the inventory for that.
     *
     * [share] is how much of a container one serving is, when calorie
     * balancing makes this person's serving smaller or bigger than the
     * portion the container was filled with: 0.85 leaves 0.15 of it as
     * leftovers. Taking more than the container holds goes on to their next one.
     */
    fun eatenChanges(entry: PlanEntry, personId: String, eaten: Boolean, s: Snapshot, catalog: FoodCatalog? = null, share: Double = 1.0): List<Change> {
        val mark = Change.SetEaten(entry.id, personId, entry.date, eaten)
        val src = entry.source
        val cook = if (eaten && src is MealSource.FromRecipe && entry.cookedOn == null) {
            val ready = s.library.recipes.firstOrNull { it.id == src.recipeId }?.prep == PrepStyle.READY_TO_EAT
            if (ready && catalog != null) {
                val withEntry = if (s.data.plan.any { it.id == entry.id }) s else s.copy(data = s.data.copy(plan = s.data.plan + entry))
                Cooking.cookEntries(listOf(entry.id), entry.date, withEntry, catalog).changes.ifEmpty { listOf(Change.SetCooked(listOf(entry.id), entry.date)) }
            } else listOf(Change.SetCooked(listOf(entry.id), entry.date))
        } else emptyList()
        val made = listOf(mark) + cook
        val was = s.data.eaten.any { it.entryId == entry.id && it.personId == personId }
        if (was == eaten) return made
        val areas = StorageAreas.list(s.data.household)
        val item = containerFor(entry, personId, s.data.inventory, areas)
            ?: if (!eaten) unmarkTarget(entry, personId, s.data.inventory) else null
        item ?: return made
        if (item.batch?.single == true) return made + singleEaten(entry, personId, eaten, item, s, catalog, share)
        val servings = (entry.attendees.firstOrNull { it.personId == personId }?.servings ?: 1.0) * containerShare(share)
        if (!eaten) return made + Change.AdjustInventory(item.id, servings, item.name)
        // Their own containers in eating order, starting with this one, while the serving needs more.
        val next = (entry.source as? MealSource.FromRecipe)?.let { candidates(it.recipeId, personId, s.data.inventory, areas) }.orEmpty().filter { it.id != item.id }
        var need = servings
        val out = mutableListOf<Change>()
        for (c in listOf(item) + next) {
            if (need <= 1e-9) break
            val left = c.quantity?.amount ?: 0.0
            // Portions stored together lose the eater's own portion, so what's left in the container stays exact.
            out += when {
                left - need <= 1e-9 -> Change.DeleteInventoryItem(c.id)
                c.together != null && Containers.takesWhole(need) -> Change.UpsertInventoryItem(Containers.afterEating(c, personId, need))
                else -> Change.AdjustInventory(c.id, -need, c.name)
            }
            need -= left
            if (c.id == item.id && share == 1.0) break
        }
        return made + out
    }

    /**
     * Eating from a container that holds the whole batch (a lasagna): the
     * portion's share of the batch comes off what's left, so the next
     * portion is cut from the rest. What's left under [BatchShare.EMPTY]
     * finishes it. Unmarking puts the share back.
     */
    private fun singleEaten(entry: PlanEntry, personId: String, eaten: Boolean, item: InventoryItem, s: Snapshot, catalog: FoodCatalog?, share: Double): List<Change> {
        val servings = entry.attendees.firstOrNull { it.personId == personId }?.servings ?: 1.0
        val units = BatchShare.eatenFraction(entry, personId, item, s, catalog, share)
            ?: (servings / ((entry.source as? MealSource.FromRecipe)?.let { src -> s.library.recipes.firstOrNull { it.id == src.recipeId }?.servings }?.takeIf { it > 0 } ?: 1.0))
        if (!eaten) return listOf(Change.AdjustInventory(item.id, units, item.name))
        val left = item.quantity?.amount ?: 1.0
        return listOf(if (left - units <= BatchShare.EMPTY) Change.DeleteInventoryItem(item.id) else Change.AdjustInventory(item.id, -units, item.name))
    }

    /** A balanced serving's share of a container, to the nearest 5%. */
    fun containerShare(share: Double): Double = (kotlin.math.round(share * 20) / 20).coerceAtLeast(0.05)

    // Unmarking after the item went to zero can still find an emptied (but kept) container.
    private fun unmarkTarget(entry: PlanEntry, personId: String, inventory: List<InventoryItem>): InventoryItem? {
        val recipeId = (entry.source as? MealSource.FromRecipe)?.recipeId ?: return null
        if (!entry.fromContainer) return null
        return inventory.firstOrNull { it.recipeId == recipeId && (it.personId == personId || it.personId == null) }
    }

    /** A container item with how many of its portions aren't spoken for yet. */
    data class Free(val item: InventoryItem, val portions: Int)

    /**
     * Leftover containers with portions nobody has planned yet: what's left
     * after meals cooked ahead and planned leftovers from [today] on that
     * haven't been eaten.
     */
    fun free(s: Snapshot, today: IsoDate): List<Free> {
        val items = s.data.inventory.filter { it.isLeftover && it.batch?.single != true && (it.quantity?.amount ?: 0.0) > 0 }
        if (items.isEmpty()) return emptyList()
        val left = items.associate { it.id to (it.quantity?.amount ?: 0.0) }.toMutableMap()
        val ate = s.data.eaten.map { it.entryId to it.personId }.toSet()
        for (e in s.data.plan.filter { it.date >= today }.sortedBy { it.date }) {
            for (a in e.attendees) {
                if ((e.id to a.personId) in ate) continue
                val target = when (val src = e.source) {
                    is MealSource.Leftover -> src.inventoryItemId
                    is MealSource.FromRecipe -> if (!e.fromContainer) null
                    else candidates(src.recipeId, a.personId, items).firstOrNull { (left[it.id] ?: 0.0) > 1e-9 }?.id
                    else -> null
                } ?: continue
                left[target] = (left[target] ?: 0.0) - a.servings
            }
        }
        return items.mapNotNull { item -> floor((left[item.id] ?: 0.0) + 1e-9).toInt().takeIf { it > 0 }?.let { Free(item, it) } }
    }
}
