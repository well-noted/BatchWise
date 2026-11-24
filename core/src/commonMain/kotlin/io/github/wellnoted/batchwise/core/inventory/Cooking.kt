package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.cooking.CookedSplit
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.roundToInt

/** One ingredient's trip out of the inventory when cooking. */
@Serializable
data class UsedLine(
    /** The ingredient, as the recipe names it. */
    val name: String,
    val itemId: String? = null,
    val itemName: String? = null,
    /** What came out, in words: "1 can", "250 g", "opened it", "from the opened one". */
    val took: String,
    /** The recipe used more than the inventory had recorded; what was there is used up. */
    val short: Boolean = false,
)

/**
 * What cooking used and made. Apply [changes] as one batch, so one undo puts
 * everything back: ingredients, containers and the cooked marks.
 */
@Serializable
data class CookPlan(
    val changes: List<Change>,
    val used: List<UsedLine>,
    /** Ingredients nobody keeps in the inventory, so nothing came out for them. Staples kept at home are left out. */
    val notTracked: List<String>,
    /** Containers going into the fridge or freezer. */
    val leftovers: List<InventoryItem>,
    val notes: List<String>,
)

/**
 * Cooking as an event: what it takes out of the inventory and what it puts
 * back as leftovers. Consumption is only ever what a recipe says was used;
 * nothing is assumed eaten or thrown out.
 */
object Cooking {
    private const val EPS = 1e-6

    /** A meal planned for the cook day itself is served fresh; later ones are eaten from containers. */
    fun containerDays(entries: List<PlanEntry>, on: IsoDate) = entries.filter { it.date > on }

    /**
     * Cooking planned meals on [on], e.g. everything in a prep session: their
     * ingredients come out of the inventory, they're marked cooked, and the
     * portions for later days go in as containers, one item per person sized
     * to them. Portions eaten after the recipe's fridge life go in the freezer
     * when the recipe freezes. [cookedGrams] (recipe id → weight of the
     * finished batch) gives each container's weight. A recipe in [wholeDish]
     * (a lasagna, a pizza, a cake) is boxed as one container holding what's
     * left of the batch, instead of a container per portion; its portions are
     * cut from it as they're eaten. Meals already cooked are skipped, so
     * nothing is taken out twice.
     *
     * A recipe made fresh ([PrepStyle.FRESH]) is never boxed for later days:
     * only its meals up to [on] are cooked, and later ones are left to be
     * cooked on their own day, with a note. One that's ready to eat
     * ([PrepStyle.READY_TO_EAT]) is the same: nothing's boxed, and later
     * meals come out of the inventory when they're eaten.
     *
     * With [boxToday], meals planned for [on] are boxed too, for someone who cooked a single portion and is saving it.
     */
    fun cookEntries(
        entryIds: List<String>,
        on: IsoDate,
        s: Snapshot,
        catalog: FoodCatalog,
        cookedGrams: Map<String, Double> = emptyMap(),
        wholeDish: Set<String> = emptySet(),
        boxToday: Boolean = false,
    ): CookPlan {
        requireIsoDate(on)
        val byId = s.data.plan.associateBy { it.id }
        val recipes = s.library.recipes.associateBy { it.id }
        val notes = mutableListOf<String>()
        entryIds.filter { it !in byId }.distinct().forEach { notes += "There's no planned meal $it." }
        val wanted = entryIds.distinct().mapNotNull(byId::get)
        wanted.filter { it.cookedOn != null }.forEach { notes += "${titleOf(it, recipes)} on ${it.date} was already cooked on ${it.cookedOn}." }
        wanted.filter { it.cookedOn == null && it.source !is MealSource.FromRecipe }.forEach { notes += "${it.date} ${it.occasionId} isn't cooked from a recipe." }
        val cookable = wanted.filter { it.cookedOn == null && it.source is MealSource.FromRecipe }
        val freshLater = cookable.filter { e -> e.date > on && recipes[(e.source as MealSource.FromRecipe).recipeId]?.prep?.onTheDay == true }
        freshLater.groupBy { (it.source as MealSource.FromRecipe).recipeId }.forEach { (id, later) ->
            val days = later.map { it.date }.distinct()
            val one = later.size == 1
            notes += if (recipes[id]?.prep == PrepStyle.READY_TO_EAT) "${recipes[id]?.title ?: id} is ready to eat, so nothing's boxed for ${days.joinToString()}: it comes out of the kitchen when it's eaten."
            else "${recipes[id]?.title ?: id} is made fresh, so the meal${if (one) "" else "s"} on ${days.joinToString()} ${if (one) "is" else "are"} cooked on the day, not boxed now."
        }
        val entries = cookable - freshLater.toSet()
        if (entries.isEmpty()) return CookPlan(emptyList(), emptyList(), emptyList(), emptyList(), notes.distinct())

        val calc = PlanCalculator(s.data.household, recipes::get, catalog, plan = s.data.plan)
        val problems = mutableListOf<PlanProblem>()
        // A trip's meals are cooked away from the household's kitchen, so only the household's own come out of its stock.
        val atHome = entries.filter { Trips.tripOf(s.data.household, it) == null }
        if (atHome.size < entries.size) notes += "Meals cooked on a trip take nothing out of the household's kitchen."
        val demands = calc.demands(atHome, problems)
        problems.mapTo(notes) { it.describe() }
        val used = deduct(demands, on, s.data.inventory, catalog, s.data.household, s.data.ingredientMatches)

        val leftovers = mutableListOf<InventoryItem>()
        val leftoverChanges = mutableListOf<Change>()
        entries.groupBy { (it.source as MealSource.FromRecipe).recipeId }.forEach { (recipeId, mine) ->
            val recipe = recipes[recipeId] ?: return@forEach
            val later = if (boxToday) mine else containerDays(mine, on)
            if (later.isEmpty()) return@forEach
            val fridgeDays = ShelfLife.keepDays(ShelfCategory.LEFTOVERS, null, recipe).fridge ?: ShelfCategory.LEFTOVERS.days.fridge!!
            val people = later.flatMap { e -> e.attendees.map { it.personId } }.distinct()
            val batchG = BatchShare.batchGrams(mine, calc, catalog)
            val info = BatchInfo(ingredientGrams = batchG, grams = cookedGrams[recipeId])
            if (recipeId in wholeDish) {
                val laterG = BatchShare.batchGrams(later, calc, catalog)
                val left = if (batchG != null && laterG != null) (laterG / batchG).coerceIn(0.05, 1.0) else 1.0
                val freeze = recipe.storage.freezable && later.maxOf { it.date }.let { IsoDates.daysBetween(on, it) > fridgeDays }
                val where = if (freeze) StorageLocation.FREEZER else StorageLocation.FRIDGE
                val id = "leftover-$recipeId-whole-$on" + if (freeze) "-freezer" else ""
                val existing = s.data.inventory.firstOrNull { it.id == id }
                if (existing != null) {
                    leftoverChanges += Change.AdjustInventory(id, left, existing.name)
                    leftovers += existing.adjusted(left)
                } else {
                    val item = InventoryItem(
                        id = id, name = recipe.title, recipeId = recipeId,
                        quantity = Quantity(InventoryItem.roundAmount(left), MeasureUnit.ITEM), location = where,
                        added = on, batch = info.copy(single = true),
                    )
                    leftoverChanges += Change.UpsertInventoryItem(item)
                    leftovers += item
                }
                if (freeze) notes += "${recipe.title} goes in the freezer in one piece: thaw it before the first meal from it."
                return@forEach
            }
            val grams = cookedGrams[recipeId]?.let { batch -> portionGrams(batch, mine, calc) }.orEmpty()
            for (pid in people) {
                val days = later.mapNotNull { e -> e.attendees.firstOrNull { it.personId == pid }?.let { e.date to it.servings } }
                val (inFridge, past) = days.partition { (d, _) -> IsoDates.daysBetween(on, d) <= fridgeDays }
                val freeze = past.isNotEmpty() && recipe.storage.freezable
                if (past.isNotEmpty() && !freeze) {
                    notes += "${recipe.title} for ${past.joinToString { it.first }} is past its fridge life ($fridgeDays days): freeze it if it freezes."
                }
                val parts = if (freeze) listOf(StorageLocation.FRIDGE to inFridge, StorageLocation.FREEZER to past) else listOf(StorageLocation.FRIDGE to days)
                for ((where, part) in parts) {
                    val containers = part.sumOf { it.second }.roundToInt()
                    if (containers <= 0) continue
                    val id = "leftover-$recipeId-$pid-$on" + if (where == StorageLocation.FREEZER) "-freezer" else ""
                    val name = recipe.title + if (people.size > 1) " (${s.data.household.person(pid)?.name ?: pid})" else ""
                    val existing = s.data.inventory.firstOrNull { it.id == id }
                    if (existing != null) {
                        leftoverChanges += Change.AdjustInventory(id, containers.toDouble(), existing.name)
                        leftovers += existing.adjusted(containers.toDouble())
                    } else {
                        val item = InventoryItem(
                            id = id, name = name, recipeId = recipeId, personId = pid,
                            quantity = Quantity(containers.toDouble(), MeasureUnit.ITEM), location = where,
                            added = on, portionGrams = grams[pid], batch = info,
                        )
                        leftoverChanges += Change.UpsertInventoryItem(item)
                        leftovers += item
                    }
                }
                if (freeze) notes += "${recipe.title} for ${past.joinToString { it.first }} goes in the freezer: thaw it the night before."
            }
        }
        val changes = used.changes + Change.SetCooked(entries.map { it.id }, on) + leftoverChanges
        return CookPlan(changes, used.lines, used.notTracked, leftovers, (notes + used.notes).distinct())
    }

    /**
     * Cooking a recipe that isn't planned: [servings] of it as written. With
     * [leftovers] above zero, that many portions go in as containers at
     * [location] (anyone's). With [whole], they go in as one container
     * holding the share of the batch that [leftovers] portions are, to cut
     * portions from. With [together], the [leftovers] portions go in as one shared container
     * that remembers each portion. [cookedGrams] is the weight of the finished batch.
     */
    fun cookRecipe(
        recipe: Recipe,
        servings: Double,
        on: IsoDate,
        s: Snapshot,
        catalog: FoodCatalog,
        leftovers: Int = 0,
        location: StorageLocation = StorageLocation.FRIDGE,
        whole: Boolean = false,
        cookedGrams: Double? = null,
        together: Boolean = false,
    ): CookPlan {
        requireIsoDate(on)
        require(servings > 0) { "servings must be positive" }
        val factor = servings / recipe.servings
        val demands = recipe.ingredients.map { ing ->
            Demand(
                ing.name, ing.foodId,
                quantity = if (ing.quantity != null && ing.unit != null) Quantity(ing.quantity * factor, ing.unit) else null,
                sourceRef = "recipe:${recipe.id}", date = on,
            )
        }
        val used = deduct(demands, on, s.data.inventory, catalog, s.data.household, s.data.ingredientMatches)
        val info = BatchInfo(ingredientGrams = BatchShare.recipeGrams(recipe, catalog)?.times(factor), grams = cookedGrams)
        val made = if (leftovers > 0 && whole) {
            val id = "leftover-${recipe.id}-whole-$on" + if (location == StorageLocation.FRIDGE) "" else "-${location.name.lowercase()}"
            val left = (leftovers / servings).coerceIn(0.05, 1.0)
            val batch = info.copy(single = true)
            val existing = s.data.inventory.firstOrNull { it.id == id }
            if (existing != null) listOf(Change.AdjustInventory(id, left, existing.name) to existing.adjusted(left))
            else InventoryItem(id, recipe.title, recipeId = recipe.id, quantity = Quantity(InventoryItem.roundAmount(left), MeasureUnit.ITEM), location = location, added = on, batch = batch)
                .let { listOf(Change.UpsertInventoryItem(it) to it) }
        } else if (leftovers > 0 && together && leftovers >= 2) {
            // Portions boxed in one container: each remembers its weight (an equal share of the cooked batch) and that it is stored with the others.
            val id = "leftover-${recipe.id}-$on-together" + if (location == StorageLocation.FRIDGE) "" else "-${location.name.lowercase()}"
            val parts = List(leftovers) { PackedPortion(null, cookedGrams?.let { it / servings }, share = (1.0 / servings).coerceAtMost(1.0)) }
            val existing = s.data.inventory.firstOrNull { it.id == id }
            val base = existing ?: InventoryItem(id, recipe.title, recipeId = recipe.id, location = location, added = on, batch = info)
            val box = Containers.assemble(base, id, (existing?.let(Containers::portionsOf).orEmpty()) + parts)
            listOf(Change.UpsertInventoryItem(box) to box)
        } else if (leftovers > 0) {
            val id = "leftover-${recipe.id}-$on" + if (location == StorageLocation.FRIDGE) "" else "-${location.name.lowercase()}"
            val existing = s.data.inventory.firstOrNull { it.id == id }
            if (existing != null) listOf(Change.AdjustInventory(id, leftovers.toDouble(), existing.name) to existing.adjusted(leftovers.toDouble()))
            else InventoryItem(id, recipe.title, recipeId = recipe.id, quantity = Quantity(leftovers.toDouble(), MeasureUnit.ITEM), location = location, added = on, batch = info)
                .let { listOf(Change.UpsertInventoryItem(it) to it) }
        } else emptyList()
        return CookPlan(used.changes + made.map { it.first }, used.lines, used.notTracked, made.map { it.second }, used.notes)
    }

    /** What [deduct] takes out. */
    data class Deduction(val changes: List<Change>, val lines: List<UsedLine>, val notTracked: List<String>, val notes: List<String>)

    /**
     * The inventory changes for using [demands] on [on]. Whole units come off
     * counts (an opened one first, then whatever goes off soonest), part of a
     * unit opens the next one, measured items lose the measured amount, and
     * an item whose amount can't be worked out is marked opened. Nothing goes
     * below zero: a shortfall is reported, not taken. Unmeasured lines ("salt,
     * to taste") and leftovers are left alone.
     */
    fun deduct(
        demands: List<Demand>,
        on: IsoDate,
        inventory: List<InventoryItem>,
        catalog: FoodCatalog,
        household: Household,
        matches: Map<String, String> = emptyMap(),
    ): Deduction {
        val changes = mutableListOf<Change>()
        val lines = mutableListOf<UsedLine>()
        val notTracked = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val homeFoods = household.routing.byFood.filterValues { it == ShoppingListBuilder.HOME_STORE }.keys +
            household.products.filter { it.storeId == ShoppingListBuilder.HOME_STORE }.map { it.foodId }

        demands.filter { it.quantity != null }.groupBy { it.foodId ?: ("name:" + InventoryStock.nameKey(it.name)) }.forEach { (_, group) ->
            val first = group.first()
            val foodId = first.foodId
            val food = foodId?.let(catalog::food)
            val label = food?.name ?: first.name
            val names = group.map { InventoryStock.nameKey(it.name) }.toSet()
            val candidates = inventory.filter { item ->
                !item.isLeftover && !item.inProgress && item.level != StockLevel.OUT &&
                    (foodId != null && InventoryStock.foodIdOf(item, matches) == foodId ||
                        item.foodId == null && InventoryStock.nameKey(item.name) in names)
            }.sortedWith(
                compareBy<InventoryItem> { if (it.level == StockLevel.OPENED) 0 else 1 }
                    .thenBy { ShelfLife.useBy(it, catalog.food(it.foodId ?: "")).date ?: "9999-12-31" }
                    .thenBy { it.added ?: "" },
            )
            if (candidates.isEmpty()) {
                if (foodId == null || foodId !in homeFoods) notTracked += label
                return@forEach
            }
            val quantities = group.map { it.quantity!! }
            // Work in grams when the food converts every amount; otherwise in the recipe's own unit.
            val needGrams = food?.let { f -> quantities.map { f.grams(it) }.takeIf { gs -> gs.all { it != null } }?.sumOf { it!! } }
            val needUnit = quantities.map { it.unit }.toSet().singleOrNull()
            var remaining = needGrams ?: quantities.sumOf { it.amount }

            for (item in candidates) {
                if (remaining <= EPS) break
                val q = item.quantity
                if (q == null) {
                    // Not counted: some was used, and that's all anyone can say.
                    if (item.level == StockLevel.IN_STOCK) changes += Change.SetInventoryLevel(item.id, StockLevel.OPENED, on, item.name)
                    lines += UsedLine(first.name, item.id, item.name, "some (not counted)")
                    remaining = 0.0
                    break
                }
                val perUnit = InventoryStock.gramsPerUnit(item, food)
                val unitsNeeded: Double? = when {
                    needGrams != null && perUnit != null -> remaining / perUnit
                    needGrams == null && needUnit == q.unit -> remaining
                    needGrams == null && needUnit != null && needUnit.dimension == Dimension.MASS && q.unit.dimension == Dimension.MASS ->
                        remaining * needUnit.toBase / q.unit.toBase
                    else -> null
                }
                if (unitsNeeded == null) {
                    // How much of it went in can't be worked out: it's been opened, at least.
                    if (item.level == StockLevel.IN_STOCK && q.amount > 0) changes += Change.SetInventoryLevel(item.id, StockLevel.OPENED, on, item.name)
                    lines += UsedLine(first.name, item.id, item.name, "opened it")
                    remaining = 0.0
                    break
                }
                fun back(units: Double) = if (needGrams != null) units * perUnit!! else if (needUnit == q.unit) units else units * q.unit.toBase / needUnit!!.toBase

                if (q.unit.dimension != Dimension.COUNT) {
                    val take = minOf(unitsNeeded, q.amount)
                    if (take > EPS) changes += Change.AdjustInventory(item.id, -InventoryItem.roundAmount(take), item.name)
                    lines += UsedLine(first.name, item.id, item.name, "${InventoryStock.fmt(take)} ${q.unit.symbol}", short = false)
                    remaining = back(unitsNeeded - take)
                    continue
                }

                // Counted: whole units out, and part of one opens the next. A partly used one
                // (opened, or the one running low) goes first, and how much is left in it isn't known.
                var units = unitsNeeded
                var available = q.amount
                var took = 0.0
                var finishedPart = false
                val partlyUsed = item.level == StockLevel.OPENED || item.level == StockLevel.LOW
                if (partlyUsed && available > 0) {
                    if (units <= 1 + EPS) {
                        lines += UsedLine(first.name, item.id, item.name, if (item.level == StockLevel.LOW) "from what was left" else "from the opened one")
                        remaining = 0.0
                        break
                    }
                    took += 1; available -= 1; units -= 1; finishedPart = true
                }
                val whole = floor(units + EPS).coerceAtMost(available)
                took += whole; available -= whole; units -= whole
                val opens = units > 0.05 && available > EPS
                if (opens) units = 0.0
                if (took > EPS) changes += Change.AdjustInventory(item.id, -InventoryItem.roundAmount(took), item.name)
                if (opens) {
                    // A fresh one is open now, so its opened date starts today.
                    if (partlyUsed) changes += Change.SetInventoryLevel(item.id, StockLevel.IN_STOCK, on, item.name)
                    changes += Change.SetInventoryLevel(item.id, StockLevel.OPENED, on, item.name)
                } else if (finishedPart && available > EPS) {
                    changes += Change.SetInventoryLevel(item.id, StockLevel.IN_STOCK, on, item.name)
                }
                val unitWord = q.unit.symbol
                val words = listOfNotNull(
                    took.takeIf { it > EPS }?.let { "${InventoryStock.fmt(it)} $unitWord" },
                    "opened another".takeIf { opens },
                ).joinToString(" and ").ifEmpty { "opened it" }
                lines += UsedLine(first.name, item.id, item.name, words)
                remaining = if (units <= 0.05) 0.0 else back(units)
            }
            if (remaining > EPS) {
                val last = lines.lastOrNull { it.name == first.name }
                if (last != null) lines[lines.lastIndexOf(last)] = last.copy(short = true)
                notes += "$label: the recipe used more than the inventory had, so it's used up. Add any you still have."
            }
        }
        return Deduction(changes, lines, notTracked.distinct(), notes)
    }

    private fun titleOf(e: PlanEntry, recipes: Map<String, Recipe>) =
        (e.source as? MealSource.FromRecipe)?.recipeId?.let { recipes[it]?.title ?: it } ?: e.occasionId

    /** Each person's grams per portion, splitting a [batch] weight by everyone's portion calories across [entries]. */
    private fun portionGrams(batch: Double, entries: List<PlanEntry>, calc: PlanCalculator): Map<String, Double> {
        val people = entries.flatMap { e -> e.attendees.map { it.personId } }.distinct()
        val shares = people.map { pid ->
            val servings = entries.sumOf { e -> e.attendees.firstOrNull { it.personId == pid }?.servings ?: 0.0 }
            val firstEntry = entries.first { e -> e.attendees.any { it.personId == pid } }
            val kcal = runCatching {
                calc.portions(firstEntry.copy(attendees = firstEntry.attendees.filter { it.personId == pid }))?.portions?.firstOrNull()?.solution?.rounded()?.nutrients?.kcal
            }.getOrNull()?.takeIf { it > 0 } ?: calc.targetFor(pid, firstEntry.date, firstEntry.occasionId)?.kcal ?: 1.0
            CookedSplit.Share(pid, servings.roundToInt().coerceAtLeast(1), kcal)
        }
        return CookedSplit.split(batch, shares).associate { it.personId to InventoryItem.roundAmount(it.perPortionGrams) }
    }
}
