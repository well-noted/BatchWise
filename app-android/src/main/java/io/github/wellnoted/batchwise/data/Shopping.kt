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
class RangeList(
    val from: IsoDate,
    val to: IsoDate,
    val list: ShoppingList,
    val problems: List<String>,
    val household: Household,
    val entryCount: Int,
) {
    /** Checkoffs and cart pushes are keyed by the range. */
    val key: String get() = listKey(from, to)

    val pantry: List<ListItem> get() = list.items.filter { it.pantryCheck }.sortedBy { it.name.lowercase() }

    /** Store name → section → items, without the pantry checks. */
    fun grouped(): Map<String, Map<String, List<ListItem>>> =
        list.items.filterNot { it.pantryCheck }.let { ShoppingList(it, emptyList()).grouped() }
            .mapKeys { (id, _) -> household.stores.firstOrNull { it.id == id }?.name ?: id }

    fun amount(i: ListItem): String {
        val need = i.needed?.let(AmountFormat::format) ?: ""
        val product = i.product
        val pack = if (product != null && i.packages != null) "buy ${i.packages} × ${product.name}" else null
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
            val list = ShoppingListBuilder(catalog).build(
                demands, household.routing,
                inventory = emptyList(), products = household.products,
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
            return RangeList(from, to, list, notes.distinct(), household, entries.size)
        }
    }
}
