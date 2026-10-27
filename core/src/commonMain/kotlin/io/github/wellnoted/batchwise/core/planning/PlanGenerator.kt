package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.inventory.InventoryStock
import io.github.wellnoted.batchwise.core.inventory.Leftovers
import io.github.wellnoted.batchwise.core.inventory.ShelfLife
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.recipe.Drinks
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups
import io.github.wellnoted.batchwise.core.recipe.RecipeRef
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.scaling.PortionSolver
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlin.random.Random

/** What the plan generator needs to know about a recipe without loading it. A phone's list row can be one. */
interface PlanCandidate : RecipeRef {
    val prepMinutes: Int?

    /** The title and ingredient names, each normalised like [IngredientMatcher.normalizeName]. Dislikes are matched against it. */
    val searchText: String

    /** Ingredients not linked to a food. */
    val unmatchedCount: Int

    /** Foods its ingredients are linked to, for planning around what's at home. Empty when unknown; names in [searchText] are used then. */
    val foodIds: Set<String> get() = emptySet()

    companion object {
        fun searchText(r: Recipe): String =
            (listOf(r.title) + r.ingredients.map { it.name }).joinToString(" ") { IngredientMatcher.normalizeName(it) }
    }
}

/** A [PlanCandidate] made from a full recipe, for callers that hold the whole library. */
data class RecipeCandidate(
    override val id: String,
    override val title: String,
    override val parentId: String?,
    override val tags: Set<String>,
    override val prepMinutes: Int?,
    override val searchText: String,
    override val unmatchedCount: Int,
    override val foodIds: Set<String> = emptySet(),
) : PlanCandidate {
    companion object {
        fun of(r: Recipe) = RecipeCandidate(
            r.id, r.title, r.parentId, r.tags, r.prepMinutes, PlanCandidate.searchText(r), r.ingredients.count { it.foodId == null },
            r.ingredients.mapNotNull { it.foodId }.toSet(),
        )
    }
}

/** What to plan: the Create plan wizard's answers. */
@Serializable
data class PlanRequest(
    /** ISO dates. */
    val days: List<String>,
    /** Occasion ids, e.g. lunch and dinner. */
    val occasions: List<String>,
    /** Person id → the occasions they eat. */
    val people: Map<String, List<String>>,
    /** Cook once, eat this many days: each recipe covers this many of the chosen days in a row. */
    val portionsPerCook: Int = 3,
    /** Leave meals already planned alone; only empty slots are filled. */
    val keepExisting: Boolean = true,
    val favoritesFirst: Boolean = true,
    /** Only recipes this quick (prep minutes), or any when null. */
    val maxPrepMinutes: Int? = null,
    val seed: Long = 0,
    /** Prefer recipes that use what's at home, most of all what goes off soon. */
    val useInventory: Boolean = true,
    /** Fill meals from leftover containers nobody has planned yet before cooking anything new. */
    val useLeftovers: Boolean = false,
)

/**
 * One recipe cooked once and eaten over [days] at one occasion. A recipe made
 * fresh ([PrepStyle.FRESH]) is never spread over days: each day it's planned
 * is a chunk of its own, marked [fresh].
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PlannedChunk(
    val occasionId: String,
    val days: List<String>,
    val people: List<String>,
    val recipeId: String,
    val title: String,
    /** Other recipes that fit, best first, for swapping in the preview. */
    val alternatives: List<String>,
    /** Things at home it uses up that go off within [PlanPantry.SOON_DAYS] days. */
    val usesUp: List<String> = emptyList(),
    /** The recipe is made fresh on the day, so this chunk is one day and one cook. Left out of the JSON when false. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val fresh: Boolean = false,
)

/** A meal eaten from a leftover container. */
@Serializable
data class PlannedLeftover(
    val occasionId: String,
    val date: String,
    val people: List<String>,
    val inventoryItemId: String,
    val name: String,
    val recipeId: String? = null,
) {
    fun entry() = PlanEntry(PlanEntry.idFor(date, occasionId, people), date, occasionId, MealSource.Leftover(inventoryItemId), people.map { Attendee(it) })
}

@Serializable
data class GeneratedPlan(
    val chunks: List<PlannedChunk>,
    val notes: List<String>,
    val leftovers: List<PlannedLeftover> = emptyList(),
) {
    fun entries(): List<PlanEntry> =
        chunks.flatMap { c -> c.days.map { d -> PlanEntry.ofRecipe(d, c.occasionId, c.recipeId, c.people.map { Attendee(it) }) } } +
            leftovers.map { it.entry() }

    /** Saving the plan: one change per entry, to submit or commit as one undoable batch. */
    fun changes(): List<Change> = entries().map { Change.UpsertPlanEntry(it) }

    /**
     * The batch's description, e.g. "Create plan: 4 recipes over 6 days". A
     * recipe made fresh on several days at one occasion counts once.
     */
    fun summary(): String {
        val recipes = chunks.map { c -> if (c.fresh) Triple(c.occasionId, c.recipeId, "") else Triple(c.occasionId, c.recipeId, c.days.first()) }.distinct().size
        return "Create plan: $recipes recipe${if (recipes == 1) "" else "s"} over ${entries().map { it.date }.distinct().size} days" +
            if (leftovers.isEmpty()) "" else ", ${leftovers.size} from leftovers"
    }
}

/**
 * What's at home, for planning around it: items worth using up, and leftover
 * containers with portions nobody has planned yet.
 */
data class PlanPantry(
    val items: List<OnHand> = emptyList(),
    val leftovers: List<FreeLeftover> = emptyList(),
) {
    /** Something at home a recipe could use. [daysLeft] is null when it keeps. */
    data class OnHand(val itemId: String, val name: String, val foodId: String?, val daysLeft: Int?)

    data class FreeLeftover(
        val itemId: String,
        val name: String,
        val recipeId: String,
        val personId: String?,
        val portions: Int,
        val useBy: IsoDate?,
        val frozen: Boolean,
    )

    companion object {
        /** Items going off within this many days are worth planning around first. */
        const val SOON_DAYS = 5

        fun of(s: Snapshot, catalog: FoodCatalog, today: IsoDate): PlanPantry {
            val recipe = s.library.recipes.associateBy { it.id }
            val items = s.data.inventory.filter { !it.isLeftover && !it.inProgress && it.level != io.github.wellnoted.batchwise.core.household.StockLevel.OUT }.map { item ->
                val foodId = InventoryStock.foodIdOf(item, s.data.ingredientMatches)
                OnHand(item.id, item.name, foodId, ShelfLife.useBy(item, foodId?.let(catalog::food)).daysLeft(today))
            }
            val leftovers = Leftovers.free(s, today).mapNotNull { f ->
                val r = f.item.recipeId ?: return@mapNotNull null
                FreeLeftover(
                    f.item.id, f.item.name, r, f.item.personId, f.portions,
                    ShelfLife.useBy(f.item, null, recipe[r]).date, f.item.location == StorageLocation.FREEZER,
                )
            }
            return PlanPantry(items, leftovers)
        }
    }
}

/**
 * Fills chosen days and meals with recipes. It respects each eater's diet and
 * allergies and the household's dislikes, prefers favourites, recipes that
 * can be portioned and ones that use what's at home (most of all what goes
 * off soon), avoids repeats (including last week's meals), and keeps what's
 * already planned. The same inputs and [PlanRequest.seed] always give the
 * same plan.
 *
 * A recipe made fresh ([PrepStyle.FRESH]) still fills the days a pick covers,
 * so the week keeps the shape [PlanRequest.portionsPerCook] asked for, but it
 * comes out as one chunk per day, each its own cook and marked
 * [PlannedChunk.fresh]. Nothing about it is cooked ahead.
 */
object PlanGenerator {
    /** The category planned at an occasion. Never [MealCategory.DRINK]: drinks go with meals as pairings, not in their place. */
    fun categoryFor(occasionId: String): MealCategory = when {
        occasionId == "breakfast" -> MealCategory.BREAKFAST
        occasionId.startsWith("snack") -> MealCategory.SNACK
        else -> MealCategory.MAIN
    }

    /** The week before [days], whose meals count as recently eaten. Null when [days] is empty. */
    fun recentWindow(days: List<IsoDate>): Pair<IsoDate, IsoDate>? {
        val first = days.minOrNull() ?: return null
        return IsoDates.plusDays(first, -7) to IsoDates.plusDays(first, -1)
    }

    /** Score for using an item up: much more for one that's about to go off. */
    private fun useWeight(daysLeft: Int?): Double = when {
        daysLeft == null -> 0.2
        daysLeft <= 2 -> 2.0
        daysLeft <= PlanPantry.SOON_DAYS -> 1.0
        daysLeft <= 10 -> 0.5
        else -> 0.2
    }

    private const val MAX_USE_BONUS = 4.0

    /**
     * @param recipes the library, as summaries; grouped into dishes so each dish is a candidate once.
     * @param load the full recipe, for the diet and portioning checks.
     * @param existing entries already planned on the request's days.
     * @param recent entries in the week before (see [recentWindow]); their recipes score lower.
     * @param pantry what's at home ([PlanPantry.of]); empty plans as if the kitchen were bare.
     */
    fun <T : PlanCandidate> generate(
        recipes: List<T>,
        load: (String) -> Recipe?,
        catalog: FoodCatalog,
        household: Household,
        favorites: Set<String>,
        existing: List<PlanEntry>,
        recent: List<PlanEntry>,
        req: PlanRequest,
        pantry: PlanPantry = PlanPantry(),
    ): GeneratedPlan {
        val days = req.days.map(::requireIsoDate).distinct().sorted()
        if (days.isEmpty()) return GeneratedPlan(emptyList(), listOf("Pick at least one day."))
        val recentIds = recent.mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.toSet()
        val dislikes = household.dislikes
        val groups = RecipeGroups.of(recipes)
        val random = Random(req.seed)
        val used = mutableSetOf<String>()
        val notes = mutableListOf<String>()
        val chunks = mutableListOf<PlannedChunk>()
        val leftoverMeals = mutableListOf<PlannedLeftover>()
        val checked = HashMap<Pair<String, Set<String>>, Boolean>()

        val onHand = if (req.useInventory) pantry.items else emptyList()
        val nameRules = onHand.map { it to Regex("""\b${Regex.escape(IngredientMatcher.normalizeName(it.name))}\b""") }
        val claimed = mutableSetOf<String>()
        val uses = HashMap<String, List<PlanPantry.OnHand>>()
        fun usesOf(s: PlanCandidate): List<PlanPantry.OnHand> = uses.getOrPut(s.id) {
            nameRules.filter { (item, rule) -> item.foodId != null && item.foodId in s.foodIds || rule.containsMatchIn(s.searchText) }.map { it.first }
        }
        fun useBonus(s: PlanCandidate): Double =
            if (onHand.isEmpty()) 0.0 else usesOf(s).filter { it.itemId !in claimed }.sumOf { useWeight(it.daysLeft) }.coerceAtMost(MAX_USE_BONUS)

        /** Whether everyone eating can have it: no forbidden foods for their restrictions, and no alcohol for anyone who avoids it (children too). */
        fun fits(recipeId: String, people: Set<String>): Boolean = checked.getOrPut(recipeId to people) {
            val r = load(recipeId) ?: return@getOrPut false
            val resolved = ResolvedRecipe.resolve(r, catalog)
            if (PortionSolver.chooseBasis(resolved) == null) return@getOrPut false
            val eating = people.mapNotNull { household.person(it) }
            if (eating.any { it.avoidsAlcohol } && Drinks.isAlcoholic(r, catalog)) return@getOrPut false
            val rules = eating.flatMap { it.restrictions }.map { it.rule }
            rules.none { rule -> resolved.lines.any { l -> l.food?.let { !rule.allows(it) } == true } }
        }

        val freeLeftovers = if (req.useLeftovers) pantry.leftovers.map { it to it.portions }.toMutableList() else mutableListOf()

        for (occasion in req.occasions) {
            val people = req.people.filterValues { occasion in it }.keys.toList().sorted()
            if (people.isEmpty()) continue
            val category = categoryFor(occasion)
            var open = days.filter { d ->
                !req.keepExisting || existing.none { e -> e.date == d && e.occasionId == occasion && e.attendees.any { it.personId in people } }
            }
            if (open.size < days.size) notes += "Kept ${days.size - open.size} $occasion meal${if (days.size - open.size == 1) "" else "s"} already planned."

            // Leftovers first: containers already cooked, soonest to go off first, fridge before freezer.
            if (freeLeftovers.isNotEmpty() && open.isNotEmpty()) {
                val filled = fillFromLeftovers(open, occasion, category, people, freeLeftovers, load, req.portionsPerCook)
                if (filled.isNotEmpty()) {
                    leftoverMeals += filled
                    open = open - filled.map { it.date }.toSet()
                    notes += "Planned ${filled.size} $occasion meal${if (filled.size == 1) "" else "s"} from leftovers: ${filled.map { it.name }.distinct().joinToString()}."
                }
            }
            if (open.isEmpty()) continue

            // Cheap scoring from the summaries first; the full diet check runs only on the best few.
            val base = HashMap<String, Double>()
            val pool = groups.filter { it.category == category }.map { it.canonical }
                .filter { s -> dislikes.none { w -> w in s.searchText } }
                .filter { s -> req.maxPrepMinutes == null || (s.prepMinutes ?: Int.MAX_VALUE) <= req.maxPrepMinutes }
                .map { s ->
                    var score = random.nextDouble()
                    if (req.favoritesFirst && s.id in favorites) score += 5
                    if (s.unmatchedCount == 0) score += 1
                    if (s.id in recentIds) score -= 3
                    base[s.id] = score
                    s to score + useBonus(s)
                }
                .sortedByDescending { it.second }.map { it.first }
            val peopleSet = people.toSet()
            val usedBefore = used.toSet()
            val chunkDays = open.chunked(req.portionsPerCook.coerceIn(1, 7))
            // Unused recipes first; if they run out, repeat rather than leave days empty.
            val fitting = pool.asSequence().filter { fits(it.id, peopleSet) }
                .take(chunkDays.size + used.size + 6).toList().sortedBy { it.id in used }
            if (fitting.isEmpty()) {
                notes += "No ${category.label.lowercase()} recipes fit everyone eating $occasion. Check diets, dislikes and the prep-time limit."
                continue
            }
            chunkDays.forEachIndexed { i, ds ->
                // What's at home only counts once: after a recipe uses the spinach, the next one gets no credit for it.
                val ranked = if (onHand.isEmpty()) fitting
                else fitting.sortedWith(compareBy<T>({ it.id in used }, { -((base[it.id] ?: 0.0) + useBonus(it)) }))
                // Not the same recipe as another meal on these days, if that can be helped.
                val sameDays = chunks.filter { c -> c.days.any { it in ds } }.map { it.recipeId }.toSet()
                val pick = ranked.firstOrNull { it.id !in used } ?: ranked.firstOrNull { it.id !in sameDays } ?: ranked[i % ranked.size]
                used += pick.id
                val usesUp = usesOf(pick).filter { it.itemId !in claimed && it.daysLeft != null && it.daysLeft <= PlanPantry.SOON_DAYS }.map { it.name }
                usesOf(pick).forEach { claimed += it.itemId }
                val alternatives = ranked.map { it.id }.filter { it != pick.id }
                val style = load(pick.id)?.prep
                if (style?.onTheDay == true) {
                    // Made fresh each time (or ready to eat): one day each, never a batch eaten over several.
                    ds.forEachIndexed { j, d -> chunks += PlannedChunk(occasion, listOf(d), people, pick.id, pick.title, alternatives, if (j == 0) usesUp else emptyList(), fresh = true) }
                    if (ds.size > 1 && style == PrepStyle.FRESH) notes += "${pick.title} is made fresh, so it's cooked on each day it's planned, not ahead."
                } else {
                    chunks += PlannedChunk(occasion, ds, people, pick.id, pick.title, alternatives, usesUp)
                }
            }
            if (fitting.count { it.id !in usedBefore } < chunkDays.size) notes += "Not enough different ${category.label.lowercase()} recipes fit everyone, so some repeat."
        }
        return GeneratedPlan(
            chunks.sortedWith(compareBy({ it.days.first() }, { req.occasions.indexOf(it.occasionId) })),
            notes.distinct(),
            leftoverMeals.sortedWith(compareBy({ it.date }, { req.occasions.indexOf(it.occasionId) })),
        )
    }

    /**
     * Meals at [occasion] on [open] days eaten from leftover containers: a
     * container sized for the one person eating, or anyone's with a portion
     * for each. A container is only used on days it still keeps, and a frozen
     * batch covers at most [maxDays] days so the week doesn't become one dish.
     */
    private fun fillFromLeftovers(
        open: List<IsoDate>,
        occasion: String,
        category: MealCategory,
        people: List<String>,
        free: MutableList<Pair<PlanPantry.FreeLeftover, Int>>,
        load: (String) -> Recipe?,
        maxDays: Int,
    ): List<PlannedLeftover> {
        val out = mutableListOf<PlannedLeftover>()
        val daysUsed = HashMap<String, Int>()
        for (d in open) {
            val i = free.indices
                .filter { j ->
                    val (l, left) = free[j]
                    val fitsPeople = if (people.size == 1) l.personId == null || l.personId == people[0] else l.personId == null
                    val r = load(l.recipeId)
                    fitsPeople && left >= people.size && (l.useBy == null || l.useBy >= d) &&
                        r != null && (MealCategory.tagged(r.tags) ?: MealCategory.guess(r.title)) == category &&
                        (!l.frozen || (daysUsed[l.itemId] ?: 0) < maxDays.coerceIn(1, 7))
                }
                .minWithOrNull(compareBy<Int>({ free[it].first.frozen }, { free[it].first.useBy ?: "9999-12-31" }, { free[it].first.itemId }))
                ?: continue
            val (l, left) = free[i]
            free[i] = l to left - people.size
            daysUsed[l.itemId] = (daysUsed[l.itemId] ?: 0) + 1
            out += PlannedLeftover(occasion, d, people, l.itemId, l.name, l.recipeId)
        }
        return out
    }
}
