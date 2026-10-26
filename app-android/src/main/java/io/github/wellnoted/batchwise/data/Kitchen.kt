package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.inventory.Purchases
import io.github.wellnoted.batchwise.core.inventory.ShelfLife
import io.github.wellnoted.batchwise.core.inventory.UseBy
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.state.Change
import java.util.UUID

/**
 * The Kitchen tab: what's in the fridge, freezer and pantry, with use-by
 * estimates from core's [ShelfLife].
 *
 * Leftovers are filtered per phone. By default a phone shows only its own
 * person's containers, plus shared ones (no person). [META_SHOW_EVERYONE]
 * is an advanced setting for whoever does the main cooking: everyone's
 * containers show, this phone's person first and the others grouped by
 * person. A phone that belongs to no one (a kitchen tablet) shows everyone's.
 */
object Kitchen {
    const val META_SHOW_EVERYONE = "kitchen_show_everyone"

    /** Days left at or under which something is worth using soon. */
    const val SOON_DAYS = 3

    fun showEveryone(store: Store): Boolean = store.meta(META_SHOW_EVERYONE) == "1"

    fun setShowEveryone(store: Store, on: Boolean) = store.setMeta(META_SHOW_EVERYONE, if (on) "1" else "")

    fun newId() = "inv-" + UUID.randomUUID().toString().take(8)

    data class Row(
        val item: InventoryItem,
        val useBy: UseBy,
        val daysLeft: Int?,
        /** A leftover's recipe title. */
        val recipeTitle: String? = null,
        /** A leftover's person, by name; null for shared containers and ordinary stock. */
        val personName: String? = null,
    ) {
        val shared: Boolean get() = item.isLeftover && item.personId == null
    }

    /** Someone else's leftovers, folded to one line ("Ande · 3 meals") until opened. */
    data class OthersGroup(val personId: String, val name: String, val rows: List<Row>) {
        val portions: Int get() = rows.sumOf { (it.item.quantity?.amount ?: 1.0).toInt().coerceAtLeast(1) }
    }

    data class View(
        val today: IsoDate,
        val me: String?,
        val showEveryone: Boolean,
        /** Going off within [SOON_DAYS] days (or already past), soonest first. Visible items only. */
        val useSoon: List<Row>,
        /** This phone's (and shared) prepped meals; with no person set, everyone's. */
        val prepped: List<Row>,
        /** Other people's prepped meals, when [showEveryone] is on. */
        val others: List<OthersGroup>,
        /** Ordinary stock by place, not out. */
        val byLocation: Map<StorageLocation, List<Row>>,
        /** Batches still being made (ferments, cures): not stock yet. */
        val inProgress: List<Row>,
        /** Out of stock: kept so it can be restocked. */
        val out: List<Row>,
    ) {
        val isEmpty: Boolean get() = prepped.isEmpty() && others.isEmpty() && byLocation.values.all { it.isEmpty() } && inProgress.isEmpty() && out.isEmpty()
    }

    /** Whether this phone shows [item]: ordinary stock always, leftovers per [View.showEveryone]. */
    fun visible(item: InventoryItem, me: String?, showEveryone: Boolean): Boolean =
        !item.isLeftover || showEveryone || me == null || item.personId == null || item.personId == me

    fun build(
        items: List<InventoryItem>,
        catalog: FoodCatalog,
        recipe: (String) -> Recipe?,
        household: Household?,
        today: IsoDate,
        me: String?,
        showEveryone: Boolean,
    ): View {
        val rows = items.map { item ->
            val r = item.recipeId?.let(recipe)
            val useBy = ShelfLife.useBy(item, item.foodId?.let(catalog::food), r)
            Row(item, useBy, if (item.inProgress) null else useBy.daysLeft(today), r?.title, item.personId?.let { household?.person(it)?.name ?: it })
        }
        val shown = rows.filter { visible(it.item, me, showEveryone) }
        val soonest = compareBy<Row, Int?>(nullsLast()) { it.daysLeft }.thenBy { it.item.name.lowercase() }
        val stock = shown.filter { !it.item.inProgress && it.item.level != StockLevel.OUT }
        val leftovers = stock.filter { it.item.isLeftover }
        val mine = leftovers.filter { me == null || it.item.personId == null || it.item.personId == me }
        val others = (leftovers - mine.toSet()).groupBy { it.item.personId!! }.map { (id, rs) -> OthersGroup(id, rs.first().personName ?: id, rs.sortedWith(soonest)) }
            .sortedBy { g -> household?.people?.indexOfFirst { it.id == g.personId }?.takeIf { it >= 0 } ?: Int.MAX_VALUE }
        return View(
            today = today,
            me = me,
            showEveryone = showEveryone,
            // Someone else's containers are theirs to use up: they stay in their own group.
            useSoon = stock.filter { r -> r.daysLeft != null && r.daysLeft <= SOON_DAYS && (r in mine || !r.item.isLeftover) }.sortedWith(soonest),
            prepped = mine.sortedWith(soonest),
            others = others,
            byLocation = StorageLocation.entries.associateWith { loc -> stock.filter { !it.item.isLeftover && it.item.location == loc }.sortedBy { it.item.name.lowercase() } },
            inProgress = shown.filter { it.item.inProgress }.sortedBy { it.item.name.lowercase() },
            out = shown.filter { !it.item.inProgress && it.item.level == StockLevel.OUT }.sortedBy { it.item.name.lowercase() },
        )
    }

    fun load(store: Store, catalog: FoodCatalog, today: IsoDate): View {
        val h = store.household()
        return build(store.inventory(), catalog, store::recipe, h, today, ThisPhone.personId(store, h), showEveryone(store))
    }

    /** Changes that put bought shopping-list lines away, as [Purchases.fromListItem] reads them. */
    fun putAwayChanges(store: Store, catalog: FoodCatalog, items: List<io.github.wellnoted.batchwise.core.shopping.ListItem>, today: IsoDate): List<Change> =
        Purchases.changes(items.map { Purchases.fromListItem(it) }, store.inventory(), catalog, today, ::newId, store.confirmedMatches())

    /** Changes that put a hand-added item away: into a matching item, or as a new one in the usual place for its kind. */
    fun addChanges(store: Store, catalog: FoodCatalog, purchase: Purchase, today: IsoDate): List<Change> =
        Purchases.changes(listOf(purchase), store.inventory(), catalog, today, ::newId, store.confirmedMatches())
}
