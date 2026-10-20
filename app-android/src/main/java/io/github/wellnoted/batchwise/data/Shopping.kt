package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.shopping.ShoppingList
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder

/** A built shopping list for a date range, with what the UI shows around it. */
/** A recipe planned in the range, for the "by recipe" view. */
class RangeRecipe(val id: String, val title: String, val imagePath: String?, val entryIds: Set<String>)

class RangeList(
    val recipes: List<RangeRecipe>,
    val from: IsoDate,
    val to: IsoDate,
    val list: ShoppingList,
    val problems: List<String>,
    val household: Household,
    val entryCount: Int,
    val storeNames: Map<String, String> = emptyMap(),
) {
    /** Checkoffs and cart pushes are keyed by the range. */
    val key: String get() = listKey(from, to)

    val pantry: List<ListItem> get() = list.items.filter { it.pantryCheck && it.storeId != Stores.HOME }.sortedBy { it.name.lowercase() }

    /** Things the household grows or always has, with what to use instead of buying. */
    val fromHome: List<ListItem> get() = list.items.filter { it.storeId == Stores.HOME }.sortedBy { it.name.lowercase() }

    /** The same list narrowed to the items one recipe needs. Amounts stay the totals for the range. */
    fun only(recipeId: String?): RangeList {
        val r = recipes.firstOrNull { it.id == recipeId } ?: return this
        val items = list.items.filter { i -> i.sources.any { it in r.entryIds } }
        return RangeList(recipes, from, to, ShoppingList(items, emptyList()), problems, household, entryCount, storeNames)
    }

    /** Store name → section → items, without the pantry checks. */
    fun grouped(): Map<String, Map<String, List<ListItem>>> =
        list.items.filterNot { it.pantryCheck || it.storeId == Stores.HOME }.let { ShoppingList(it, emptyList()).grouped() }
            .mapKeys { (id, _) -> storeName(id) }

    /** Every store the household uses, for the "Buy at" picker. */
    val stores: List<StoreInfo> get() = Stores.all(household, storeNames)

    fun storeName(id: String) = stores.firstOrNull { it.id == id }?.name ?: id

    /** Estimated spend at a store (by display name, as in [grouped]) and how many of its items have a price. */
    fun storeTotal(storeName: String): Triple<Long, Int, Int> {
        val items = grouped()[storeName]?.values?.flatten().orEmpty()
        val priced = items.mapNotNull { Money.itemCents(it) }
        return Triple(priced.sum(), priced.size, items.size)
    }

    fun amount(i: ListItem): String {
        val need = i.needed?.let(AmountFormat::format) ?: ""
        val product = i.product
        val pack = if (product != null && i.packages != null) "buy ${i.packages} × ${product.name}" + (Money.itemCents(i)?.let { " · ${Money.format(it)}" } ?: "") else null
        return listOfNotNull(need.ifEmpty { null }, pack).joinToString(" → ")
    }

    fun asText(markdown: Boolean): String = buildString {
        appendLine(if (markdown) "# Shopping list, $from to $to" else "Shopping list, $from to $to")
        appendLine()
        grouped().forEach { (store, sections) ->
            appendLine(if (markdown) "## $store" else store.uppercase())
            sections.forEach { (section, items) ->
                appendLine(if (markdown) "### $section" else "$section:")
                items.forEach { i -> appendLine((if (markdown) "- [ ] " else "- ") + i.name + amount(i).let { if (it.isEmpty()) "" else ", $it" }) }
            }
            appendLine()
        }
        if (fromHome.isNotEmpty()) {
            appendLine(if (markdown) "## From home" else "FROM HOME")
            fromHome.forEach { appendLine((if (markdown) "- " else "- ") + it.name + (it.product?.let { p -> ": ${p.name}" } ?: "")) }
            appendLine()
        }
        if (pantry.isNotEmpty()) {
            appendLine(if (markdown) "## Check you have" else "CHECK YOU HAVE")
            pantry.forEach { appendLine((if (markdown) "- [ ] " else "- ") + it.name) }
        }
    }.trimEnd() + "\n"

    companion object {
        fun listKey(from: IsoDate, to: IsoDate) = "$from..$to"

        fun build(store: Store, catalog: AppCatalog, from: IsoDate, to: IsoDate): RangeList {
            val household = store.household() ?: Household()
            val entries = store.planEntries(from, to)
            val problems = mutableListOf<PlanProblem>()
            val calc = PlanCalculator(household, store::recipe, catalog)
            val demands = calc.demands(entries, problems)
            val built = ShoppingListBuilder(catalog).build(
                demands, household.routing,
                inventory = emptyList(), products = household.products,
            )
            // Foods the household grows or always stocks are never bought.
            val home = household.products.filter { it.storeId == Stores.HOME }.associateBy { it.foodId }
            val list = ShoppingList(
                built.items.map { item ->
                    val p = item.foodId?.let(home::get) ?: return@map item
                    item.copy(storeId = Stores.HOME, product = p, packages = null)
                },
                built.coveredByInventory,
            )
            val notes = mutableListOf<String>()
            entries.mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.distinct().forEach { id ->
                val r = store.recipe(id) ?: return@forEach
                val n = r.ingredients.count { it.foodId == null && it.quantity != null }
                if (n > 0) notes += "${r.title} has $n unmatched ingredient(s), so their amounts aren't scaled."
            }
            problems.forEach { p ->
                notes += when (p) {
                    is PlanProblem.MissingRecipe -> "A planned recipe (${p.recipeId}) is missing."
                    is PlanProblem.MissingPerson -> "A plan entry names an unknown person (${p.personId})."
                    is PlanProblem.Unscalable -> {
                        val title = entries.firstOrNull { it.id == p.entryId }?.let { e -> (e.source as? MealSource.FromRecipe)?.recipeId?.let(store::recipe)?.title }
                        "${title ?: p.entryId} can't be portioned yet (no matched ingredients), so it adds nothing."
                    }
                }
            }
            val recipes = entries.groupBy { (it.source as? MealSource.FromRecipe)?.recipeId }.mapNotNull { (id, es) ->
                val r = id?.let(store::recipe) ?: return@mapNotNull null
                RangeRecipe(r.id, r.title, store.imagePath(r.id), es.map { it.id }.toSet())
            }.sortedBy { it.title.lowercase() }
            return RangeList(recipes, from, to, list, notes.distinct(), household, entries.size, Stores.localNames(store))
        }
    }
}
