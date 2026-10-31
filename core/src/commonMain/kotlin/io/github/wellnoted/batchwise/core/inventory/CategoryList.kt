package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.StoreCategoryDef
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot

/**
 * The household's store categories: the built-in [StoreCategory] list as defaults, plus any it made, in the order
 * it chose. Like storage areas: ids never change so renaming is safe, names are unique ignoring case, and lookup
 * takes an id or a name. Built-in categories can be renamed, re-emojied, reordered or hidden but never removed.
 */
object CategoryList {
    val DEFAULTS: List<StoreCategoryDef> = StoreCategory.entries.map { StoreCategoryDef(it.id, it.label, it.emoji) }

    /**
     * The household's categories in display order; the built-in eighteen until it has changed them. A built-in
     * category missing from a saved list (one a newer version adds) is appended, so none can go missing.
     */
    fun list(h: Household): List<StoreCategoryDef> {
        val saved = h.storeCategories
        if (saved.isEmpty()) return DEFAULTS
        return saved + DEFAULTS.filter { d -> saved.none { it.id == d.id } }
    }

    /** The ids of the categories the household made. */
    fun customIds(h: Household): Set<String> = h.storeCategories.filter { !it.builtIn }.map { it.id }.toSet()

    /** The definition of the category with [id] (a built-in's, as renamed), or null. */
    fun byId(h: Household, id: String): StoreCategoryDef? = list(h).firstOrNull { it.id == id }

    /** "ID (Name)" entries for error messages. */
    fun describe(categories: List<StoreCategoryDef>) = categories.joinToString("; ") { "${it.id} (${it.name})" }

    /** A category by id (any case for a built-in's) or by name (case-insensitive). Throws with the valid ones when unknown or ambiguous. */
    fun resolve(categories: List<StoreCategoryDef>, ref: String): StoreCategoryDef {
        val key = ref.trim()
        categories.firstOrNull { it.id == key }?.let { return it }
        categories.firstOrNull { it.id.equals(key, ignoreCase = true) }?.let { return it }
        val named = categories.filter { it.name.equals(key, ignoreCase = true) }
        if (named.size == 1) return named[0]
        require(named.isEmpty()) { "'$ref' matches more than one category: ${describe(named)}. Use the id." }
        throw IllegalArgumentException("no category '$ref'. Categories: ${describe(categories)}")
    }

    /** Throws unless [name] is a usable category name that no other category (except [except]) has. */
    fun requireName(categories: List<StoreCategoryDef>, name: String, except: String? = null): String {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "a category needs a name" }
        require(categories.none { it.id != except && it.name.equals(clean, ignoreCase = true) }) { "there is already a category called '$clean'" }
        return clean
    }

    /** A usable emoji: trimmed, one short symbol, never empty. */
    fun requireEmoji(emoji: String): String {
        val clean = emoji.trim()
        require(clean.isNotEmpty() && clean.length <= 8) { "an emoji is one short symbol, e.g. 🍜" }
        return clean
    }

    /** An id for a new category named [name] that no category has. */
    fun newId(categories: List<StoreCategoryDef>, name: String): String {
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "category" }
        return generateSequence(1) { it + 1 }.map { n -> "cat-$slug" + if (n == 1) "" else "-$n" }.first { c -> categories.none { it.id == c } }
    }

    /** The override keys (`item:<id>` / `food:<id>`) that put things in category [id]. */
    fun keysIn(s: Snapshot, id: String): List<String> = s.data.itemCategories.filterValues { it == id }.keys.sorted()

    /** The change that sets or clears the override at [key]. */
    fun overrideChange(key: String, categoryId: String?): Change = when {
        key.startsWith("item:") -> Change.SetItemCategory(itemId = key.removePrefix("item:"), category = categoryId)
        else -> Change.SetItemCategory(foodId = key.removePrefix("food:"), category = categoryId)
    }

    /**
     * The changes that remove [def]: first everything a person put in it moves to [moveTo], or, with none named,
     * goes back to the category its rules give, then the category itself. Nothing is deleted. A built-in category
     * is refused: it can be renamed or hidden.
     */
    fun removal(s: Snapshot, def: StoreCategoryDef, moveTo: StoreCategoryDef?): List<Change> {
        require(!def.builtIn) { "${def.name} is built in: rename it or hide it (rename_category hidden=true), it can't be removed" }
        if (moveTo != null) require(moveTo.id != def.id) { "move_items_to must be a different category than ${def.name}" }
        val moves = keysIn(s, def.id).map { overrideChange(it, moveTo?.id) }
        return moves + Change.DeleteStoreCategory(def.id)
    }

    /**
     * What an item's category is for display: the id, the household's name and emoji for it, and which rule decided.

     */
    fun display(s: Snapshot, result: StoreCategoryResult): StoreCategoryDef =
        byId(s.data.household, result.id) ?: byId(s.data.household, result.category.id)!!
}
