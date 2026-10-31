package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.household.StoreCategoryDef
import io.github.wellnoted.batchwise.core.inventory.CategoryList
import io.github.wellnoted.batchwise.core.inventory.InventoryStock
import io.github.wellnoted.batchwise.core.inventory.StoreCategories
import io.github.wellnoted.batchwise.core.inventory.StoreCategoryResult
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.inventory.Purchases
import io.github.wellnoted.batchwise.core.inventory.ShelfCategory
import io.github.wellnoted.batchwise.core.inventory.ShelfLife
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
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

    const val META_LIST_LAYOUT = "kitchen_list_layout"

    /** Whether the kitchen opens as lists rather than rows of picture cards. Per phone; the screen can switch for a while. */
    fun listLayout(store: Store): Boolean = store.meta(META_LIST_LAYOUT) == "1"

    fun setListLayout(store: Store, on: Boolean) = store.setMeta(META_LIST_LAYOUT, if (on) "1" else "")

    fun newId() = "inv-" + UUID.randomUUID().toString().take(8)

    data class Row(
        val item: InventoryItem,
        val useBy: UseBy,
        val daysLeft: Int?,
        /** A leftover's recipe title. */
        val recipeTitle: String? = null,
        /** A leftover's person, by name; null for shared containers and ordinary stock. */
        val personName: String? = null,
        /** A photo to show: the leftover's recipe, or a recipe of the same name (a jar of kimchi planned as a dish). */
        val imagePath: String? = null,
        /** Where the item belongs in the household's store categories, and the rule that said so. */
        val category: StoreCategoryResult = StoreCategoryResult(io.github.wellnoted.batchwise.core.inventory.StoreCategory.OTHER, "default"),
    ) {
        val shared: Boolean get() = item.isLeftover && item.personId == null

        /**
         * What the picture slot shows. The photo chain in [load] already ran: item photo, food photo (a retailer's
         * product image the server fetched lands here), recipe photo, scanned pack, recipe of the same name. With
         * none of those the row gets its category tile ([Picture.ICON]), never a blank.
         */
        val picture: Picture get() = when {
            imagePath == null -> Picture.ICON
            java.io.File(imagePath).parentFile?.name == "products" -> Picture.PACK
            else -> Picture.PHOTO
        }
    }

    enum class Picture { PHOTO, PACK, ICON }

    /** Someone else's leftovers, folded to one line ("Ande · 3 meals") until opened. */
    data class OthersGroup(val personId: String, val name: String, val rows: List<Row>) {
        val portions: Int get() = rows.sumOf { (it.item.quantity?.amount ?: 1.0).toInt().coerceAtLeast(1) }
    }

    /** A filter chip: a category the household has items in, with how many. */
    data class Chip(val id: String, val name: String, val emoji: String, val count: Int)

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
        /** The household's storage areas, to name where each item is. */
        val areas: List<io.github.wellnoted.batchwise.core.household.StorageArea> = io.github.wellnoted.batchwise.core.household.StorageAreas.DEFAULTS,
        /** Batches still being made (ferments, cures): not stock yet. */
        val inProgress: List<Row>,
        /** Out of stock: kept so it can be restocked. */
        val out: List<Row>,
        /** The household's categories that can be picked, in its order (hidden ones left out). */
        val categories: List<StoreCategoryDef> = emptyList(),
    ) {
        /** Every item once: [useSoon] only repeats rows that are in the other sections. */
        val allRows: List<Row> get() = prepped + others.flatMap { it.rows } + byLocation.values.flatten() + inProgress + out

        /** The filter chips: each shown category with items, in the household's order, with its count. */
        fun chips(): List<Chip> {
            val counts = allRows.groupingBy { it.category.id }.eachCount()
            return categories.mapNotNull { c -> counts[c.id]?.let { Chip(c.id, c.name, c.emoji, it) } }
        }

        /**
         * Only the items for which [categoryOf] says [categoryId]; every section is filtered, sections that
         * empty out simply have no rows, [useSoon] is what is left of it and other people's groups with no
         * rows left go. A null [categoryId] is no filter.
         */
        fun filtered(categoryId: String?, categoryOf: (Row) -> String = { it.category.id }): View {
            if (categoryId == null) return this
            val keep = { r: Row -> categoryOf(r) == categoryId }
            return copy(
                useSoon = useSoon.filter(keep),
                prepped = prepped.filter(keep),
                others = others.mapNotNull { g -> g.rows.filter(keep).takeIf { it.isNotEmpty() }?.let { g.copy(rows = it) } },
                byLocation = byLocation.mapValues { (_, rows) -> rows.filter(keep) },
                inProgress = inProgress.filter(keep),
                out = out.filter(keep),
            )
        }

        /** The name of the area [item] is in. */
        fun areaName(item: InventoryItem): String = AreaEdits.placeName(areas, item)

        /** Whether [type] has more than one area, so naming the type alone doesn't say where. */
        fun severalAreas(type: StorageLocation): Boolean = areas.count { it.type == type } > 1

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
        image: (InventoryItem) -> String? = { null },
        itemCategories: Map<String, String> = emptyMap(),
        matches: Map<String, String> = emptyMap(),
    ): View {
        val customIds = CategoryList.customIds(household ?: Household())
        val rows = items.map { item ->
            val r = item.recipeId?.let(recipe)
            val useBy = ShelfLife.useBy(item, item.foodId?.let(catalog::food), r)
            val food = InventoryStock.foodIdOf(item, matches)?.let(catalog::food)
            val category = StoreCategories.classify(item, food, useBy.category.name, overrides = itemCategories, customIds = customIds)
            Row(item, useBy, if (item.inProgress) null else useBy.daysLeft(today), r?.title, item.personId?.let { household?.person(it)?.name ?: it }, image(item), category)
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
            areas = io.github.wellnoted.batchwise.core.household.StorageAreas.list(household ?: Household()),
            inProgress = shown.filter { it.item.inProgress }.sortedBy { it.item.name.lowercase() },
            out = shown.filter { !it.item.inProgress && it.item.level == StockLevel.OUT }.sortedBy { it.item.name.lowercase() },
            categories = CategoryList.list(household ?: Household()).filter { !it.hidden },
        )
    }

    /** [productPhoto] is a scanned pack's saved photo by barcode ([ProductPhotos]). */
    fun load(store: Store, catalog: FoodCatalog, today: IsoDate, imagesDir: java.io.File? = null, productPhoto: (String) -> String? = { null }): View {
        val h = store.household()
        val photos = store.summaries().filter { it.imagePath != null }.associate { it.title.lowercase() to it.imagePath }
        // A picture someone gave this item (or its food) through the agent comes first, once its file is on this phone.
        val given = if (imagesDir == null) emptyMap() else store.inventoryPhotoPointers()
        val image = { item: InventoryItem ->
            io.github.wellnoted.batchwise.core.state.InventoryImages.hashFor(given, item)?.let { PhotoSync.inventoryFile(imagesDir!!, it)?.path }
                ?: item.recipeId?.let(store::imagePath) ?: item.barcode?.let(productPhoto) ?: photos[item.name.lowercase()]
        }
        return build(store.inventory(), catalog, store::recipe, h, today, ThisPhone.personId(store, h), showEveryone(store), image, store.itemCategories(), store.confirmedMatches())
    }

    /** Changes that put bought shopping-list lines away, as [Purchases.fromListItem] reads them. */
    fun putAwayChanges(store: Store, catalog: FoodCatalog, items: List<io.github.wellnoted.batchwise.core.shopping.ListItem>, today: IsoDate): List<Change> {
        val matches = store.confirmedMatches()
        return Purchases.changes(items.map { byWeight(Purchases.fromListItem(it), catalog, matches) }, store.inventory(), catalog, today, ::newId, matches, store.storageAreas())
    }

    /** Where an item's category came from, for the item sheet. */
    fun categorySourceText(r: StoreCategoryResult): String = when (r.source) {
        "override" -> "set by you"
        "name" -> "automatic, from its name"
        "food" -> "automatic, from its food"
        "kind" -> "automatic, from the kind of food"
        else -> "automatic, not recognised"
    }

    /** The change that puts [itemId] in category [categoryId], or back to the automatic one with null. */
    fun setCategory(itemId: String, categoryId: String?): Change = Change.SetItemCategory(itemId = itemId, category = categoryId)

    /**
     * A new household category called [name] with [emoji], placed before "Other", and [itemId] put in it.
     * Throws [IllegalArgumentException] with a sentence to show when the name or emoji won't do.
     */
    fun addCategoryChanges(household: Household, itemId: String, name: String, emoji: String): List<Change> {
        val all = CategoryList.list(household)
        val clean = CategoryList.requireName(all, name)
        val def = StoreCategoryDef(CategoryList.newId(all, clean), clean, CategoryList.requireEmoji(emoji.ifBlank { "🏷️" }))
        val other = all.indexOfFirst { it.id == io.github.wellnoted.batchwise.core.inventory.StoreCategory.OTHER.id }
        return listOf(Change.UpsertStoreCategory(def, other.takeIf { it >= 0 }), setCategory(itemId, def.id))
    }

    /** Kinds of food used a whole one at a time: these stay counted even when the pack says its weight. */
    val COUNTED = setOf(
        ShelfCategory.CANNED, ShelfCategory.EGGS, ShelfCategory.BREAD, ShelfCategory.YOGURT, ShelfCategory.TOFU,
        ShelfCategory.CURED_MEAT, ShelfCategory.COOKED, ShelfCategory.LEFTOVERS,
    )

    /**
     * A purchase of packs with a weight or volume on them, as that weight:
     * a 24 oz bag of rice goes in as 24 oz, so using 12 oz leaves 12 oz.
     * Things used whole ([COUNTED]) and cans stay counted. The pack size is
     * kept, so the item can be switched back to counting packs.
     */
    fun byWeight(p: Purchase, catalog: FoodCatalog, matches: Map<String, String> = emptyMap(), food: io.github.wellnoted.batchwise.core.food.Food? = null): Purchase {
        val size = p.unitSize ?: return p
        if (size.unit.dimension == Dimension.COUNT || size.amount <= 0) return p
        val q = p.quantity ?: Quantity(1.0, MeasureUnit.ITEM)
        if (q.unit.dimension != Dimension.COUNT || q.unit == MeasureUnit.CAN) return p
        val foodId = p.foodId ?: matches[IngredientMatcher.normalizeName(p.name)]?.takeIf { it != IngredientMatcher.NOT_FOOD }
        val f = food ?: foodId?.let(catalog::food)
        val category = ShelfLife.categoryFor(InventoryItem("", p.name, foodId, quantity = q, unitSize = size), f)
        if (category in COUNTED) return p
        return p.copy(quantity = Quantity(InventoryItem.roundAmount(q.amount * size.amount), size.unit))
    }

    /** Whether [item] can switch between counting packs and tracking weight: it knows its pack size. */
    fun canSwitch(item: InventoryItem): Boolean {
        val q = item.quantity ?: return false
        val size = item.unitSize?.takeIf { it.unit.dimension != Dimension.COUNT && it.amount > 0 } ?: return false
        return item.process == null && !item.isLeftover && (q.unit.dimension == Dimension.COUNT || q.unit.dimension == size.unit.dimension)
    }

    fun tracksWeight(item: InventoryItem): Boolean = item.quantity?.unit?.dimension?.let { it != Dimension.COUNT } == true

    /**
     * [item] the other way: packs as their total weight, or weight as packs
     * (rounded up, opened when part of one is gone). Null when it can't switch.
     */
    fun switched(item: InventoryItem): InventoryItem? {
        if (!canSwitch(item)) return null
        val q = item.quantity!!
        val size = item.unitSize!!
        return if (q.unit.dimension == Dimension.COUNT) {
            item.copy(quantity = Quantity(InventoryItem.roundAmount(q.amount * size.amount), size.unit))
        } else {
            val packs = q.amount * q.unit.toBase / (size.amount * size.unit.toBase)
            val whole = kotlin.math.ceil(packs - 1e-6).coerceAtLeast(if (q.amount > 0) 1.0 else 0.0)
            item.copy(
                quantity = Quantity(whole, MeasureUnit.ITEM),
                level = if (whole - packs > 0.05 && item.level == StockLevel.IN_STOCK) StockLevel.OPENED else item.level,
            )
        }
    }

    /** Changes that put a hand-added item away: into a matching item, or as a new one in the usual place for its kind. */
    fun addChanges(store: Store, catalog: FoodCatalog, purchase: Purchase, today: IsoDate): List<Change> {
        val matches = store.confirmedMatches()
        return Purchases.changes(listOf(byWeight(purchase, catalog, matches)), store.inventory(), catalog, today, ::newId, matches, store.storageAreas())
    }
}
