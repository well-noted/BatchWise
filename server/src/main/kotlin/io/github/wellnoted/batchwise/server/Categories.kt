package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StoreCategoryDef
import io.github.wellnoted.batchwise.core.inventory.CategoryList
import io.github.wellnoted.batchwise.core.inventory.InventoryStock
import io.github.wellnoted.batchwise.core.inventory.ShelfLife
import io.github.wellnoted.batchwise.core.inventory.StoreCategories
import io.github.wellnoted.batchwise.core.inventory.StoreCategoryResult
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.ProposalStatus
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A store category with how many inventory items are in it now. */
@Serializable
data class CategoryView(
    val id: String,
    val name: String,
    /** The same as [name]; the first version of list_categories called it this. */
    val label: String,
    val emoji: String,
    val order: Int,
    @SerialName("built_in") val builtIn: Boolean,
    val hidden: Boolean,
    val items: Int,
)

/** What a category write did: the category as it is now (null once removed), how many items were moved, and the write's status. */
@Serializable
data class CategoryResult(
    val category: CategoryView? = null,
    @SerialName("moved_items") val movedItems: Int = 0,
    val result: SubmitResult,
)

/** Where [item] belongs, with the rule that decided it (see [StoreCategories.classify]). */
internal fun BatchWiseService.classifyItem(item: InventoryItem, s: Snapshot): StoreCategoryResult {
    val food: Food? = InventoryStock.foodIdOf(item, s.data.ingredientMatches)?.let(catalog(s)::food)
    return StoreCategories.classify(
        item, food, ShelfLife.categoryFor(item, food).name,
        overrides = s.data.itemCategories, customIds = CategoryList.customIds(s.data.household),
    )
}

/** The household's categories in order, with item counts. */
fun BatchWiseService.listCategories(s: Snapshot = snapshot): List<CategoryView> {
    val counts = s.data.inventory.groupingBy { classifyItem(it, s).id }.eachCount()
    return CategoryList.list(s.data.household).mapIndexed { i, c -> view(c, i + 1, counts[c.id] ?: 0) }
}

private fun view(c: StoreCategoryDef, order: Int, items: Int) = CategoryView(c.id, c.name, c.name, c.emoji, order, c.builtIn, c.hidden, items)

/**
 * A category by id or name. An unknown one lists the valid ones; when a waiting proposal would add a category of that
 * name, it says so, since nothing can use a category before someone approves it.
 */
fun BatchWiseService.resolveCategory(ref: String, s: Snapshot = snapshot): StoreCategoryDef {
    val all = CategoryList.list(s.data.household)
    return try {
        CategoryList.resolve(all, ref)
    } catch (e: IllegalArgumentException) {
        val waiting = store.proposals.filter { it.status == ProposalStatus.PENDING }.flatMap { it.changes }
            .filterIsInstance<Change.UpsertStoreCategory>().any { it.category.name.equals(ref.trim(), ignoreCase = true) || it.category.id == ref.trim() }
        if (waiting) throw IllegalArgumentException("the category '$ref' is waiting for approval in the app; use it once someone approves it")
        throw e
    }
}

private fun BatchWiseService.viewOf(id: String, s: Snapshot): CategoryView? = listCategories(s).firstOrNull { it.id == id }

suspend fun BatchWiseService.addCategory(p: Principal, name: String, emoji: String?, position: Int?): CategoryResult {
    val s = snapshot
    val all = CategoryList.list(s.data.household)
    val clean = CategoryList.requireName(all, name)
    val def = StoreCategoryDef(CategoryList.newId(all, clean), clean, CategoryList.requireEmoji(emoji ?: "🏷️"))
    // Positions are 1-based for people; none puts it before "Other", which should stay last.
    val at = position?.let { (it - 1).coerceIn(0, all.size) } ?: all.indexOfFirst { it.id == "OTHER" }.takeIf { it >= 0 }
    val result = submit(p, "Add store category $clean", listOf(Change.UpsertStoreCategory(def, at)))
    return CategoryResult(CategoryView(def.id, clean, clean, def.emoji, (at ?: all.size) + 1, false, false, 0), 0, result)
}

/** Renames, re-emojis, hides or shows, or moves a category (any of them). Built-in categories included. */
suspend fun BatchWiseService.updateCategory(p: Principal, ref: String, name: String?, emoji: String?, hidden: Boolean?, position: Int?): CategoryResult {
    require(name != null || emoji != null || hidden != null || position != null) { "give a new name, emoji, hidden or position" }
    val s = snapshot
    val all = CategoryList.list(s.data.household)
    val def = resolveCategory(ref, s)
    val next = def.copy(
        name = name?.let { CategoryList.requireName(all, it, except = def.id) } ?: def.name,
        emoji = emoji?.let(CategoryList::requireEmoji) ?: def.emoji,
        hidden = hidden ?: def.hidden,
    )
    val what = buildList {
        if (next.name != def.name) add("rename to ${next.name}")
        if (next.emoji != def.emoji) add("emoji ${next.emoji}")
        if (next.hidden != def.hidden) add(if (next.hidden) "hide" else "show")
        if (position != null) add("move to position $position")
    }.joinToString(", ").ifEmpty { "no change" }
    val result = submit(p, "Store category ${def.name}: $what", listOf(Change.UpsertStoreCategory(next, position?.let { (it - 1).coerceIn(0, all.size - 1) })))
    val order = position?.coerceIn(1, all.size) ?: (all.indexOfFirst { it.id == def.id } + 1)
    return CategoryResult(view(next, order, listCategories(s).firstOrNull { it.id == def.id }?.items ?: 0), 0, result)
}

/**
 * Removes a category the household made. What a person put in it goes to [moveTo] when named, else back to the
 * category its rules give; no item is deleted. A built-in category is refused (rename or hide it).
 */
suspend fun BatchWiseService.removeCategory(p: Principal, ref: String, moveTo: String?): CategoryResult {
    val s = snapshot
    val def = resolveCategory(ref, s)
    val dest = moveTo?.let { resolveCategory(it, s) }
    val changes = CategoryList.removal(s, def, dest)
    val moved = changes.count { it is Change.SetItemCategory }
    val summary = "Remove store category ${def.name}" + (dest?.let { ", moving $moved to ${it.name}" } ?: "")
    return CategoryResult(null, moved, submit(p, summary, changes))
}

/**
 * Puts items (and every item of the foods) in [category], or clears the corrections with a null one, in one write.
 * Item ids must exist; a food id need not.
 */
suspend fun BatchWiseService.setItemCategories(p: Principal, itemIds: List<String>, foodIds: List<String>, category: String?): CategoryResult {
    require(itemIds.isNotEmpty() || foodIds.isNotEmpty()) { "give item_id, item_ids, food_id or food_ids" }
    require(itemIds.size + foodIds.size <= MAX_CATEGORY_TARGETS) { "at most $MAX_CATEGORY_TARGETS items and foods at once" }
    val s = snapshot
    val def = category?.let { resolveCategory(it, s) }
    val items = itemIds.distinct().map { inventoryItem(it) }
    val foods = foodIds.distinct().map { id -> id to (catalog(s).food(id)?.name ?: id) }
    val changes = items.map { Change.SetItemCategory(itemId = it.id, category = def?.id) } + foods.map { (id, _) -> Change.SetItemCategory(foodId = id, category = def?.id) }
    val names = items.map { it.name } + foods.map { it.second }
    val what = if (names.size <= 3) names.joinToString() else "${names.size} items"
    val summary = if (def == null) "Clear the category of $what" else "Put $what in ${def.name}"
    val result = submit(p, summary, changes)
    return CategoryResult(def?.let { d -> listCategories(s).firstOrNull { it.id == d.id } }, changes.size, result)
}

private const val MAX_CATEGORY_TARGETS = 500
