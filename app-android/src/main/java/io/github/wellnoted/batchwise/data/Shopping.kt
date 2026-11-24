package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.inventory.HomemadeBeans
import io.github.wellnoted.batchwise.core.inventory.InventoryStock
import io.github.wellnoted.batchwise.core.inventory.UpcomingPrep
import io.github.wellnoted.batchwise.core.units.Dimension
import kotlin.math.ceil
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.units.Quantity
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
    /** Staples the builder kept off the list ([ShoppingList.onHand]), with what to use from home. */
    val fromHome: List<ListItem> = emptyList(),
    /** The recipes this list was built for, or null for every recipe in the range. */
    val selected: Set<String>? = null,
    /** Planned recipes scaled by servings or with nutrition in doubt: their ingredient links are worth checking. */
    val needsLinks: List<String> = emptyList(),
    /** Hand-added items that apply to the range. They're on the list whatever recipes are selected. */
    val extrasCount: Int = 0,
    /** [problems] other than [needsLinks], such as a planned recipe that's missing. */
    val planProblems: List<String> = emptyList(),
    /** The trip this is the list of, or null for the household's. A trip's ticks and cart sends are kept apart from the household's. */
    val tripId: String? = null,
) {
    /** Checkoffs and cart pushes are keyed by the range, and the trip for a trip's list. */
    val key: String get() = listKey(from, to, tripId)

    val pantry: List<ListItem> get() = list.items.filter { it.pantryCheck }.sortedBy { it.name.lowercase() }

    /** Store name → section → items, without the pantry checks. */
    fun grouped(): Map<String, Map<String, List<ListItem>>> =
        list.items.filterNot { it.pantryCheck }.let { ShoppingList(it, emptyList()).grouped() }
            .mapKeys { (id, _) -> storeName(id) }

    /** Every store the household uses, for the "Buy at" picker. */
    val stores: List<StoreInfo> get() = Stores.all(household)

    fun storeName(id: String) = stores.firstOrNull { it.id == id }?.name ?: id

    /** Estimated spend at a store (by display name, as in [grouped]) and how many of its items have a price. */
    fun storeTotal(storeName: String): Triple<Long, Int, Int> {
        val items = grouped()[storeName]?.values?.flatten().orEmpty()
        val priced = items.mapNotNull { Money.itemCents(it) }
        return Triple(priced.sum(), priced.size, items.size)
    }

    /** How many of a store's priced items have a price seen more than [Prices.STALE_DAYS] ago. */
    fun staleCount(storeName: String): Int = grouped()[storeName]?.values?.flatten().orEmpty().count { Money.itemCents(it) != null && Prices.isStale(it) }

    /** Every aisle on this list plus the usual ones, for "Move to aisle". */
    fun aisles(): List<String> = (AISLES + list.items.map { it.section }).filter { it.isNotBlank() && it != "Other" }.distinct().sorted()

    /** [format] shows a quantity in the phone's measurement system. */
    fun amount(i: ListItem, format: (io.github.wellnoted.batchwise.core.units.Quantity) -> String = AmountFormat::format): String =
        listOfNotNull(i.needed?.let { format(buyable(it)) }?.ifEmpty { null }, pack(i)).joinToString(" → ")

    /** "buy 2 × Great Value rice · $3.48", when the item is mapped to a product. */
    fun pack(i: ListItem): String? {
        val product = i.product ?: return null
        val n = i.packages ?: return null
        return "buy $n × ${product.name}" + (Money.itemCents(i)?.let { " · ${Money.format(it)}" } ?: "")
    }

    fun asText(markdown: Boolean, format: (io.github.wellnoted.batchwise.core.units.Quantity) -> String = AmountFormat::format): String = buildString {
        appendLine(if (markdown) "# Shopping list, $from to $to" else "Shopping list, $from to $to")
        appendLine()
        grouped().forEach { (store, sections) ->
            appendLine(if (markdown) "## $store" else store.uppercase())
            sections.forEach { (section, items) ->
                appendLine(if (markdown) "### $section" else "$section:")
                items.forEach { i -> appendLine((if (markdown) "- [ ] " else "- ") + i.name + amount(i, format).let { if (it.isEmpty()) "" else ", $it" }) }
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
        /** A problem as the shopping list says it. */
        fun describe(p: PlanProblem): String = when (p) {
            is PlanProblem.MissingRecipe -> "A planned recipe (${p.recipeId}) is missing."
            is PlanProblem.MissingPerson -> "A plan entry names an unknown person (${p.personId})."
            is PlanProblem.ScaledByServings -> "${p.recipeTitle} has no nutrition to portion by, so it's bought as written for the servings planned."
            is PlanProblem.NutritionInDoubt -> "Check ${p.recipeTitle}'s ingredient links: ${p.reason}."
            else -> p.describe()
        }

        fun listKey(from: IsoDate, to: IsoDate, tripId: String? = null) = io.github.wellnoted.batchwise.core.cart.CartPushes.listKey(from, to, tripId)

        /** Ticks for what's been put away after shopping, kept beside the list's own ticks. */
        fun putAwayKey(listKey: String) = "away:$listKey"

        /** A need as it's bought: counted things round up to whole ones (2 limes, not 1.9). */
        fun buyable(q: Quantity): Quantity =
            if (q.unit.dimension == Dimension.COUNT) q.copy(amount = ceil(q.amount - 1e-6).coerceAtLeast(1.0)) else q

        /**
         * Tapping a recipe on the overview. From everything, the first tap narrows the
         * list to that recipe; later taps add or remove recipes. Empty means everything.
         */
        fun toggle(selected: Set<String>, recipeId: String): Set<String> =
            if (recipeId in selected) selected - recipeId else selected + recipeId

        /** The aisles core's USDA mapping uses, plus a few a store has that the database doesn't. */
        val AISLES = listOf(
            "Produce", "Meat", "Seafood", "Dairy & eggs", "Bakery", "Grains, pasta & cereal", "Spices", "Oils & condiments",
            "Nuts & seeds", "Canned & dry goods", "Beverages", "Snacks & sweets", "International", "Frozen", "Household",
        )

        /**
         * The list for a date range. With [recipeIds], only those recipes' plan entries make
         * demands, so amounts are what they alone need; hand-added items always stay.
         * Null or empty means every recipe.
         */
        fun build(
            store: Store, catalog: AppCatalog, from: IsoDate, to: IsoDate, recipeIds: Set<String>? = null,
            /** Whose list: this phone's person's by default (their trip's, or the household's), or any one trip's. */
            scope: io.github.wellnoted.batchwise.core.household.PlanScope = store.myScope(),
        ): RangeList {
            val household = store.household() ?: Household()
            // A trip's list is its own meals and its own hand-added items, away from the kitchen: nothing is taken off for what's at home,
            // and the household's hand-added items and regulars aren't on it (the same as the server's).
            val atHome = scope == io.github.wellnoted.batchwise.core.household.PlanScope.Home
            val entries = store.scopedPlanEntries(from, to, scope)
            val selected = recipeIds?.takeIf { it.isNotEmpty() }
            // Meals already cooked took their ingredients out of the kitchen when they were cooked.
            val uncooked = entries.filter { it.cookedOn == null }
            val used = if (selected == null) uncooked else uncooked.filter { (it.source as? MealSource.FromRecipe)?.recipeId in selected }
            val problems = mutableListOf<PlanProblem>()
            val calc = PlanCalculator(household, store::recipe, catalog, plan = entries)
            val extras = store.extras().filter { it.isOn(scope) && it.appliesTo(from, to) }
            // Recipes that can't be portioned come back scaled by servings (PlanProblem.ScaledByServings).
            // Extras are things to buy that no recipe needs; the builder never offsets them with inventory.
            // What's in the kitchen counts toward recipe needs; regulars that are low or out go on the list.
            val inventory = if (atHome) store.inventory() else emptyList()
            val matches = store.confirmedMatches()
            val demands = calc.demands(used, problems) + extras.map { it.toDemand() } + InventoryStock.restockDemands(inventory, matches)
            val beans = HomemadeBeans.split(demands, household.homemadeBeans && atHome, catalog, UpcomingPrep.stock(inventory, matches, catalog))
            val list = ShoppingListBuilder(catalog).build(
                beans.demands, household.routing,
                inventory = InventoryStock.of(inventory, catalog, matches), products = household.products,
            ).copy(homeCooked = beans.lines)
            // The builder lists on-hand staples by name only; give them their food and what to use from home.
            val onHand = list.onHand.toSet()
            val homeProducts = household.products.filter { it.storeId == Stores.HOME }.associateBy { it.foodId }
            val fromHome = demands.filter { it.foodId != null }.groupBy { it.foodId!! }.mapNotNull { (foodId, ds) ->
                val name = catalog.food(foodId)?.name ?: ds.first().name
                if (name !in onHand) return@mapNotNull null
                ListItem(
                    key = foodId, name = name, foodId = foodId, storeId = Stores.HOME, section = "",
                    neededGrams = null, needed = null, product = homeProducts[foodId], sources = ds.mapNotNull { it.sourceRef }.distinct(),
                )
            }.sortedBy { it.name.lowercase() }
            val notes = mutableListOf<String>()
            problems.forEach { p -> notes += describe(p) }
            val recipes = entries.groupBy { (it.source as? MealSource.FromRecipe)?.recipeId }.mapNotNull { (id, es) ->
                val r = id?.let(store::recipe) ?: return@mapNotNull null
                RangeRecipe(r.id, r.title, store.imagePath(r.id), es.map { it.id }.toSet())
            }.sortedBy { it.title.lowercase() }
            val needsLinks = problems.mapNotNull {
                when (it) {
                    is PlanProblem.ScaledByServings -> it.recipeTitle
                    is PlanProblem.NutritionInDoubt -> it.recipeTitle
                    else -> null
                }
            }.distinct()
            val others = problems.filterNot { it is PlanProblem.ScaledByServings || it is PlanProblem.NutritionInDoubt }.map(::describe).distinct()
            return RangeList(recipes, from, to, list, notes.distinct(), household, entries.size, fromHome, selected, needsLinks, extras.size, others, scope.tripId)
        }
    }
}
