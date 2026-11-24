package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.server.prices.PriceProviderException
import io.github.wellnoted.batchwise.core.cart.ProductRanking
import io.github.wellnoted.batchwise.core.cart.ProductRule
import io.github.wellnoted.batchwise.core.cart.RankedProduct
import io.github.wellnoted.batchwise.core.cart.CartHandoff
import io.github.wellnoted.batchwise.core.cart.PriceProvider
import io.github.wellnoted.batchwise.core.cart.CartPush
import io.github.wellnoted.batchwise.core.cart.CartPushes
import io.github.wellnoted.batchwise.core.cart.merged
import io.github.wellnoted.batchwise.core.cart.WalmartLinkCart
import io.github.wellnoted.batchwise.core.cart.WalmartLinkConfig
import io.github.wellnoted.batchwise.core.cooking.PrepSession
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.matching.Candidate
import io.github.wellnoted.batchwise.core.matching.FoodSearch
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.matching.RecipeMatching
import io.github.wellnoted.batchwise.server.foods.CompositeCatalog
import io.github.wellnoted.batchwise.server.foods.UsdaDatabase
import io.github.wellnoted.batchwise.server.foods.ProductLookup
import io.github.wellnoted.batchwise.core.household.EntryPortions
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.inventory.BatchShare
import io.github.wellnoted.batchwise.core.inventory.Leftovers
import io.github.wellnoted.batchwise.core.inventory.InventoryMigration
import io.github.wellnoted.batchwise.core.inventory.HomemadeBeans
import io.github.wellnoted.batchwise.core.inventory.InventoryStock
import io.github.wellnoted.batchwise.core.inventory.UpcomingPrep
import io.github.wellnoted.batchwise.core.planning.GeneratedPlan
import io.github.wellnoted.batchwise.core.planning.PlanPantry
import io.github.wellnoted.batchwise.core.planning.PlannedLeftover
import io.github.wellnoted.batchwise.core.planning.PlanGenerator
import io.github.wellnoted.batchwise.core.planning.PlanRequest
import io.github.wellnoted.batchwise.core.planning.RecipeCandidate
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.household.PortionAmounts
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.DrinkIntake
import io.github.wellnoted.batchwise.core.record.MealRecord
import io.github.wellnoted.batchwise.core.record.MealRecords
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.household.mayHave
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Drinks
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeGroup
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.shopping.FoodFamily
import io.github.wellnoted.batchwise.core.shopping.FoodForm
import io.github.wellnoted.batchwise.core.shopping.ShoppingList
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.server.auth.Access
import io.github.wellnoted.batchwise.core.state.Domain
import io.github.wellnoted.batchwise.core.state.SyncBatch
import io.github.wellnoted.batchwise.core.state.SyncChanges
import io.github.wellnoted.batchwise.core.state.SyncConflict
import io.github.wellnoted.batchwise.core.state.SyncEvent
import io.github.wellnoted.batchwise.core.state.SyncPush
import io.github.wellnoted.batchwise.core.state.SyncPushResult
import io.github.wellnoted.batchwise.core.state.SyncPhotos
import io.github.wellnoted.batchwise.core.state.SyncSnapshot
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.DrinkChanges
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.store.Proposal
import io.github.wellnoted.batchwise.server.store.ProposalStatus
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.shopping.Store
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Clock
import java.util.UUID

class ForbiddenException(message: String) : RuntimeException(message)
class NotFoundException(message: String) : RuntimeException(message)

class ConflictException(message: String) : RuntimeException(message)

@Serializable
data class SubmitResult(
    /** "applied" or "proposed". */
    val status: String,
    val proposalId: String? = null,
    val changes: List<String>,
    /** The audit event of an applied change, for undo. */
    val auditId: String? = null,
    val seq: Long? = null,
)


@Serializable
data class DishVersion(val id: String, val label: String)

/** A recipe found by search, with its dish's category and other versions. */
@Serializable
data class DishView(
    val id: String,
    val title: String,
    val servings: Double,
    val tags: List<String>,
    val prepMinutes: Int? = null,
    /** breakfast, main, snack or drink. */
    val category: String,
    /** True when no version is tagged, so [category] comes from the title. */
    val categoryGuessed: Boolean,
    /** "bulk" (cooked once, eaten over several days) or "fresh" (made each time it's eaten). */
    val prep: String = "bulk",
    /** Every version of the dish, this one included, when there's more than one. */
    val versions: List<DishVersion> = emptyList(),
)

/** A drink on the plan, as agents and clients read it: per drink, then what each person had. */
@Serializable
data class DrinkView(
    val id: String,
    val date: String,
    /** The meal occasion it's had at; missing for a drink on its own. */
    val occasionId: String? = null,
    /** Added to the day on its own, not with a meal (occasion [PlannedDrink.ON_ITS_OWN]). */
    val onItsOwn: Boolean = false,
    val entryId: String? = null,
    val name: String,
    val note: String? = null,
    val alcoholic: Boolean,
    val recipeId: String? = null,
    val servingMl: Double? = null,
    val abv: Double? = null,
    val kcalPerDrink: Double,
    /** From its drink recipe; 0 for a drink counted by calories alone. */
    val proteinGPerDrink: Double,
    val alcoholGPerDrink: Double? = null,
    val standardDrinksPerDrink: Double? = null,
    /** Who it's for: the card shows to them. */
    val people: List<String>,
    /** Person id → how many they had. */
    val counts: Map<String, Double> = emptyMap(),
)

/** What one person had to drink on one day. */
@Serializable
data class DrinkTotalView(val date: String, val personId: String, val drinks: Double, val kcal: Double, val proteinG: Double, val alcoholG: Double, val standardDrinks: Double)

@Serializable
data class DrinksView(val drinks: List<DrinkView>, val totals: List<DrinkTotalView>)

@Serializable
data class UncategorizedDish(val id: String, val title: String, val guess: String)

@Serializable
data class PortionView(
    val personId: String,
    val servings: Double,
    /** Null for mode `servings`, which has no target or nutrition. */
    val targetKcal: Double?,
    val kcal: Double?,
    val proteinG: Double?,
    val carbsG: Double?,
    val fatG: Double?,
    /** How the portion was made; `servings` means the recipe as written × servings ÷ recipe servings. */
    val mode: String,
    val ingredients: List<String>,
    /** `ingredients` (linked foods, can balance macros) or `declared` (the recipe's stated per-serving nutrition). Null for `servings`. */
    val basis: String? = null,
    val basisReason: String? = null,
    /** Each ingredient line of this person's portion, in recipe order. */
    val lines: List<PortionLine> = emptyList(),
    /** Set when calorie balancing moved this person's target: what it would be without it. */
    val normalTargetKcal: Double? = null,
    /** Set when calorie balancing moved this person's target: by how much and why, in words. */
    val balancing: String? = null,
    /** Set when this person has already cooked this recipe into a leftover batch: their portion as a share of it, and grams to take once it's weighed. */
    val ofBatch: BatchShareView? = null,
    /** Set when this person has a fixed share of the whole recipe (mode `share`): not sized to a target, so the day may end over. */
    val share: Double? = null,
)

/** One ingredient of a person's portion. */
@Serializable
data class PortionLine(
    /** The line's position in the recipe, which set_portion's amounts can name it by. */
    val index: Int,
    val name: String,
    /** Null for unmeasured lines ("salt to taste"). */
    val amount: Double?,
    val unit: String?,
    /** As shown to people: "3 eggs". */
    val text: String,
    /** True when this is what the person said they had, not the portion's amount. */
    val recorded: Boolean = false,
)

/** What set_portion did, and what that person's portion now holds. */
@Serializable
data class PortionResult(val entryId: String, val personId: String, val result: SubmitResult, val portion: PortionView? = null)

@Serializable
data class UnmappedFood(
    val foodId: String,
    val name: String,
    /** The store the food is routed to today. */
    val storeId: String,
    /** Recipes using it: all recipes, or only those planned in from..to when a range was asked for. */
    val recipes: Int,
    /** Recipes using it that are planned in the next 14 days. */
    val plannedRecipes: Int = 0,
    /** False when a store was asked for and the food is routed somewhere else (it may still be bought there). */
    val routedHere: Boolean = true,
    /** raw, cooked, frozen, canned, dried or other: how the food is sold or prepared. */
    val form: String? = null,
    val family: String? = null,
    /** A scanned product: a recipe wants the plain thing, so map a sibling instead. */
    val brandLocked: Boolean = false,
)

/** The variants of one thing, as one line: map one product for the family when the household says so. */
@Serializable
data class UnmappedFamily(
    val family: String,
    val recipes: Int,
    val plannedRecipes: Int,
    /** Words to search a store for, from the most buyable member. */
    val searchQuery: String,
    /** The member a store sells (not cooked, not a scanned brand), or null when every member is cooked or brand-locked. */
    val buyableFoodId: String? = null,
    val members: List<UnmappedFood>,
)

/** A food offered as a match, with enough detail for an agent or a person to pick without another lookup. */
@Serializable
data class FoodChoice(
    val foodId: String,
    val name: String,
    val kcalPer100g: Double? = null,
    val proteinPer100g: Double? = null,
    val category: String? = null,
    /** "foundation", "sr_legacy" or null for household foods. */
    val dataType: String? = null,
)

fun foodChoice(foodId: String, name: String, catalog: FoodCatalog): FoodChoice {
    val f = catalog.food(foodId)
    return FoodChoice(foodId, name, f?.per100g?.kcal, f?.per100g?.proteinG, f?.category, f?.source?.dataType)
}

/** A price someone saw, read by an agent from a receipt, price tag or shelf label. */
data class PriceSeen(
    val foodId: String,
    val storeId: String,
    /** The product as sold, e.g. "Mae Ploy Red Curry Paste 14 oz". */
    val name: String,
    val priceCents: Long,
    val packageQuantity: Quantity? = null,
    val sku: String? = null,
    val seen: String? = null,
    val source: String = "receipt",
)

@Serializable
data class ReviewItem(val name: String, val occurrences: Int, val candidates: List<FoodChoice>)

@Serializable
data class MatchReport(
    val recipesChecked: Int,
    val recipesChanged: Int,
    val linesMatched: Int,
    val needsReview: List<ReviewItem>,
    val unitProblems: List<String>,
    val status: String,
    val proposalId: String? = null,
)

data class PlanShoppingList(
    val list: ShoppingList,
    val problems: List<PlanProblem>,
    /** About the list as a whole, e.g. meals left out because they're already cooked. */
    val notes: List<String> = emptyList(),
)

/** The body of create_plan and `POST /api/plan/generate`. Give [days], or [from] and [to]. */
@Serializable
data class CreatePlanBody(
    val days: List<String> = emptyList(),
    val from: String? = null,
    val to: String? = null,
    val occasions: List<String> = emptyList(),
    /** Person id → the occasions they eat. */
    val people: Map<String, List<String>> = emptyMap(),
    @SerialName("portions_per_cook") val portionsPerCook: Int = 3,
    /** `once`: each pick is a single cook for one day, whatever [portionsPerCook] says. `spread`: spread over [portionsPerCook] days. */
    val batch: String? = null,
    @SerialName("keep_existing") val keepExisting: Boolean = true,
    @SerialName("favorites_first") val favoritesFirst: Boolean = true,
    @SerialName("max_prep_minutes") val maxPrepMinutes: Int? = null,
    val seed: Long = 0,
    /** Prefer recipes that use what's at home, most of all what goes off soon. */
    @SerialName("use_inventory") val useInventory: Boolean = true,
    /** Fill meals from leftover containers nobody has planned yet before cooking anything new. */
    @SerialName("use_leftovers") val useLeftovers: Boolean = true,
    /** Recipe ids to prefer. Favourites live on each phone, so the caller passes them. */
    val favorites: List<String> = emptyList(),
    /** Save the plan; false (the default) only previews it. */
    val apply: Boolean = false,
) {
    fun request(): PlanRequest {
        val range = when {
            days.isNotEmpty() -> days.map(::requireIsoDate)
            from != null -> IsoDates.range(from, to ?: from)
            else -> throw IllegalArgumentException("give days, or from and to")
        }.distinct().sorted()
        require(range.isNotEmpty()) { "to is before from" }
        require(range.size <= MAX_DAYS) { "plan at most $MAX_DAYS days at once" }
        require(occasions.isNotEmpty()) { "occasions is empty" }
        require(people.isNotEmpty()) { "people is empty: give each person's occasions, e.g. {\"thomas\": [\"lunch\", \"dinner\"]}" }
        require(portionsPerCook in 1..7) { "portions_per_cook is 1 to 7" }
        require(batch == null || batch == "once" || batch == "spread") { "batch is once or spread" }
        val perCook = if (batch == "once") 1 else portionsPerCook
        return PlanRequest(range, occasions, people, perCook, keepExisting, favoritesFirst, maxPrepMinutes, seed, useInventory, useLeftovers)
    }

    companion object {
        const val MAX_DAYS = 31
    }
}

@Serializable
data class RecipeChoice(val id: String, val title: String)

@Serializable
data class PlanChunkView(
    val occasion: String,
    val days: List<String>,
    val people: List<String>,
    val recipeId: String,
    val title: String,
    /** Other recipes that fit the same people, best first. */
    val alternatives: List<RecipeChoice>,
    /** Things at home it uses up before they go off. */
    val usesUp: List<String> = emptyList(),
    /** The recipe is made fresh: this is one day, cooked on the day, not a batch. */
    val fresh: Boolean = false,
)

/** A generated plan as agents and other clients see it, and what saving it did. */
@Serializable
data class PlanPreview(
    val request: PlanRequest,
    val chunks: List<PlanChunkView>,
    /** Meals eaten from leftover containers already cooked. */
    val leftovers: List<PlannedLeftover> = emptyList(),
    val notes: List<String>,
    /** How many plan entries saving it writes. */
    val entries: Int,
    /** "preview", "applied", "proposed" or "nothing to apply". */
    val status: String,
    val result: SubmitResult? = null,
)

/**
 * The server's single write path and its queries. REST and MCP are thin
 * layers over this class, so an agent and the app always behave identically.
 */
class BatchWiseService(
    val store: FileStore,
    /** The bundled USDA database, if present. */
    val usda: UsdaDatabase? = null,
    /** Live product search by store id. Empty unless credentials are configured (e.g. Walmart.io). */
    val priceProviders: Map<String, PriceProvider> = emptyMap(),
    private val clock: Clock = Clock.systemUTC(),
    /** The zone to use until the household sets its own; Main passes the server's own; a container's is UTC. */
    private val serverZone: java.time.ZoneId = java.time.ZoneOffset.UTC,
    /** Where [usda] was expected, for the warning when it's missing. */
    private val foodsDbPath: java.nio.file.Path? = null,
    /** Barcode lookups (Open Food Facts), or null when they're off. */
    val products: ProductLookup? = null,
    /** Kroger sign-in, store lookup and cart, or null when no Kroger app is configured. Also in [priceProviders] for search. */
    val kroger: io.github.wellnoted.batchwise.server.prices.KrogerService? = null,
) {

    val snapshot: Snapshot get() = store.snapshot

    private fun now() = clock.instant().toString()

    /**
     * The household's time zone: the one it set, else the server's own zone, else UTC. Every "today" and "now"
     * that stamps or compares a household date goes through here, never the JVM default or UTC directly.
     */
    fun zone(): java.time.ZoneId = HouseholdTime.zone(snapshot.data.household.timeZone, serverZone)

    /** Today in the household's zone, for stamping inventory dates. */
    fun today(): IsoDate = HouseholdTime.today(clock, zone())

    /** Now, to the second, for files that say when they were written. */
    fun nowSecond(): String = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()

    /** The household's local time now, to the minute (`2026-10-26T20:00`), for thaw times. */
    fun nowMinute(): String = HouseholdTime.nowMinute(clock, zone())

    // ---- Writes ----

    /**
     * Applies or proposes [changes]. Each change needs at least PROPOSE on its
     * domain. The batch applies directly only when the principal has DIRECT on
     * every domain it touches, or when the household approves assistants'
     * changes automatically ([Household.autoApprove]). Otherwise the whole
     * batch becomes one proposal, so a multi-part edit is never half-applied.
     *
     * [alwaysPropose] makes a person confirm the change even when the caller
     * could apply it directly. Automatic approval covers it too: that switch
     * is the household saying it doesn't want to confirm anything.
     */
    suspend fun submit(principal: Principal, summary: String, changes: List<Change>, alwaysPropose: Boolean = false): SubmitResult {
        require(changes.isNotEmpty()) { "nothing to change" }
        changes.forEach { c ->
            if (!principal.can(c.domain, Access.PROPOSE)) throw ForbiddenException("${principal.name} may not change ${c.domain.name.lowercase()}")
            if (c is Change.SetAutoApprove && !principal.admin) throw ForbiddenException("only household devices can change how assistants' changes are approved")
        }
        checkAmounts(changes)
        checkTrips(changes)
        val described = changes.map { it.describe() }
        val direct = !alwaysPropose && changes.all { principal.can(it.domain, Access.DIRECT) }
        return if (direct || snapshot.data.household.autoApprove) {
            val e = store.commit(principal.id, principal.name, summary, changes, now(), deviceId = principal.deviceId)
            SubmitResult("applied", changes = described, auditId = e.id, seq = e.seq)
        } else {
            val p = Proposal(UUID.randomUUID().toString(), principal.id, principal.name, summary, changes, createdAt = now(), baseSeq = store.lastSeq)
            store.updateProposals { it + p }
            SubmitResult("proposed", proposalId = p.id, changes = described)
        }
    }

    /**
     * Refuses a meal that puts someone who is travelling at the same table as someone at home, or on another trip: a
     * trip plans, shops and cooks apart from the household. A meal already planned that way, and not changed
     * in who eats it, is left alone, so a trip starting under it breaks nothing.
     */
    private fun checkTrips(changes: List<Change>) {
        if (changes.none { it is Change.UpsertPlanEntry } || Trips.travelers(snapshot.data.household).isEmpty() && changes.none { it is Change.UpsertPerson }) return
        var s = snapshot
        for (c in changes) {
            if (c is Change.UpsertPlanEntry) {
                val ids = c.entry.attendees.map { it.personId }
                val was = s.data.plan.firstOrNull { it.id == c.entry.id }
                if (was == null || was.attendees.map { it.personId }.toSet() != ids.toSet()) {
                    Trips.cannotShare(s.data.household, ids)?.let { throw IllegalArgumentException(it) }
                }
            }
            s = c.apply(s)
        }
    }

    /** Refuses recorded ingredient amounts that don't fit their recipe: an unknown line, or a unit it can't be measured in. */
    private fun checkAmounts(changes: List<Change>) {
        if (changes.none { it is Change.SetAttendeeAmounts }) return
        var s = snapshot
        for (c in changes) {
            if (c is Change.SetAttendeeAmounts && c.amounts.isNotEmpty()) {
                val entry = s.data.plan.firstOrNull { it.id == c.entryId } ?: throw NotFoundException("planned meal ${c.entryId}")
                val recipeId = (entry.source as? MealSource.FromRecipe)?.recipeId
                    ?: throw IllegalArgumentException("only a meal cooked from a recipe has ingredients")
                val recipe = s.library.recipes.firstOrNull { it.id == recipeId } ?: throw NotFoundException("recipe $recipeId")
                PortionAmounts.check(recipe, catalog(s), c.amounts)
            }
            s = c.apply(s)
        }
    }

    /**
     * Approves or rejects a waiting proposal. Approving refuses (ConflictException)
     * when something it changes was edited after it was proposed, unless [force],
     * and when it can't be applied to the data as it is now.
     */
    suspend fun decide(principal: Principal, proposalId: String, approve: Boolean, force: Boolean = false): Proposal {
        if (!principal.admin) throw ForbiddenException("only household devices can approve or reject proposals")
        val p = store.proposals.firstOrNull { it.id == proposalId } ?: throw NotFoundException("proposal $proposalId")
        require(p.status == ProposalStatus.PENDING) { "proposal is already ${p.status.name.lowercase()}" }
        if (approve && !force) laterEdits(p).takeIf { it.isNotEmpty() }?.let { later ->
            throw ConflictException("changed since it was proposed: " + later.joinToString("; ") { "${it.summary} (${it.actorName})" })
        }
        val decided = p.copy(
            status = if (approve) ProposalStatus.APPROVED else ProposalStatus.REJECTED,
            decidedAt = now(), decidedBy = principal.name,
        )
        val mark = { list: List<Proposal> -> list.map { if (it.id == p.id) decided else it } }
        if (approve) {
            // Audited under the agent's name, since it authored the change, with the approver recorded on the proposal.
            val e = try {
                store.commit(p.actorId, p.actorName, p.summary, p.changes, now(), proposalId = p.id, proposalsUpdate = mark)
            } catch (e: Exception) {
                if (e is ForbiddenException) throw e
                throw ConflictException("can't be applied any more: ${e.message ?: e::class.simpleName}")
            }
            val withEvent = decided.copy(auditId = e.id)
            store.updateProposals { list -> list.map { if (it.id == p.id) withEvent else it } }
            return withEvent
        }
        store.updateProposals(mark)
        return decided
    }

    /**
     * Later edits by someone else to the records [p] changes, since it was made.
     * Changes that merge (taking one from a count) don't count, and an edit
     * that was undone doesn't either.
     */
    private fun laterEdits(p: Proposal): List<FileStore.AuditIndex> {
        val base = p.baseSeq ?: return emptyList()
        var s = snapshot
        val keys = mutableSetOf<String>()
        for (c in p.changes) {
            if (!c.mergeable) keys += runCatching { c.keys(s) }.getOrDefault(emptySet())
            s = runCatching { c.apply(s) }.getOrDefault(s)
        }
        val index = store.auditIndex
        val undone = index.mapNotNull { it.undoOf }.toSet()
        return index.filter { it.seq > base && it.undoOf == null && it.id !in undone && it.keys.any(keys::contains) }
    }

    /**
     * Takes back a decision: a rejected proposal waits again, and an approved
     * one is undone (refused, like any undo, when later edits touched the same
     * records) and waits again.
     */
    suspend fun reopen(principal: Principal, proposalId: String): Proposal {
        if (!principal.admin) throw ForbiddenException("only household devices can approve or reject proposals")
        val p = store.proposals.firstOrNull { it.id == proposalId } ?: throw NotFoundException("proposal $proposalId")
        if (p.status == ProposalStatus.PENDING) return p
        if (p.status == ProposalStatus.APPROVED) {
            val auditId = p.auditId ?: throw ConflictException("this approval was made before it could be taken back; undo it from History")
            undo(principal, auditId)
        }
        val waiting = p.copy(status = ProposalStatus.PENDING, decidedAt = null, decidedBy = null, auditId = null, baseSeq = store.lastSeq)
        store.updateProposals { list -> list.map { if (it.id == p.id) waiting else it } }
        return waiting
    }

    /**
     * Reverses an applied event by committing its recorded inverse as a new
     * event, so the undo itself is audited and can be undone. It refuses when
     * a later event touched the same records, since undoing would silently
     * clobber that later work, unless [force] is set.
     */
    suspend fun undo(principal: Principal, auditId: String, force: Boolean = false): SubmitResult {
        if (!principal.admin) throw ForbiddenException("only household devices can undo changes")
        val event = store.auditEvent(auditId) ?: throw NotFoundException("audit event $auditId")
        if (event.inverse.isEmpty() && event.applied.isNotEmpty()) throw ConflictException("this change was recorded before undo existed and can't be reversed")
        require(event.applied.isNotEmpty()) { "nothing to undo" }
        val index = store.auditIndex
        if (index.any { it.undoOf == auditId }) throw ConflictException("already undone")
        val undone = index.mapNotNull { it.undoOf }.toSet()
        val keys = event.keys.toSet()
        val touching = index.filter { it.seq > event.seq && it.keys.any(keys::contains) }
        // A later change and its own undo cancel out, so neither blocks.
        val later = touching.filter { l -> l.id !in undone && touching.none { it.id == l.undoOf } }
        if (later.isNotEmpty() && !force) {
            throw ConflictException(
                "later changes touched the same records: " + later.joinToString("; ") { "${it.summary} (${it.actorName}, ${it.at})" } +
                    ". Undo those first, or pass force=true.",
            )
        }
        val e = store.commit(principal.id, principal.name, "Undo: ${event.summary}", event.inverse, now(), undoOf = auditId, deviceId = principal.deviceId)
        return SubmitResult("applied", changes = e.changes, auditId = e.id, seq = e.seq)
    }

    /**
     * Brings inventory saved by earlier versions up to date (core
     * InventoryMigration): items get the date of their first recorded change,
     * and counts at zero become out. Committed as an ordinary audited event,
     * so phones get it through sync and it can be undone. Null when nothing
     * needs it, so it runs at every start.
     */
    suspend fun migrateInventory(): io.github.wellnoted.batchwise.server.store.AuditEvent? {
        val firstSeen = HashMap<String, String>()
        for (e in store.auditIndex) for (k in e.keys) if (k.startsWith("inventory:")) firstSeen.putIfAbsent(k.removePrefix("inventory:"), e.at.take(10))
        val changes = InventoryMigration.changes(snapshot.data.inventory, { id -> firstSeen[id]?.takeIf { ISO_DAY.matches(it) } })
        if (changes.isEmpty()) return null
        return store.commit("server", "BatchWise server", "Date inventory items from their history", changes, now())
    }

    private val ISO_DAY = Regex("""\d{4}-\d{2}-\d{2}""")

    // ---- Sync (see docs/SYNC.md) ----

    suspend fun syncSnapshot(principal: Principal): SyncSnapshot {
        requireDevice(principal)
        val (seq, s) = store.versioned()
        return SyncSnapshot(seq, s.library, s.data)
    }

    /** Which photo the server has for each recipe: the small read behind a phone's "check photos". */
    suspend fun syncPhotos(principal: Principal): SyncPhotos {
        requireDevice(principal)
        val (seq, s) = store.versioned()
        return SyncPhotos(seq, s.data.recipeImages, s.data.inventoryImages)
    }

    fun syncChanges(principal: Principal, after: Long, limit: Int): SyncChanges {
        requireDevice(principal)
        val events = store.auditAfter(after, limit.coerceIn(1, 500))
        return SyncChanges(events.map { SyncEvent(it.seq, it.id, it.at, it.actorName, it.deviceId, it.summary, it.applied) }, store.lastSeq)
    }

    /**
     * Applies batches a device made offline. Each batch is checked against
     * events after the device's [baseSeq] that came from elsewhere and touched
     * the same records. Then the last writer wins by timestamp: a newer device
     * batch applies, and an older one is skipped and reported, so the device
     * can show it and re-pull.
     */
    suspend fun syncPush(principal: Principal, push: SyncPush): SyncPushResult {
        requireDevice(principal)
        val conflicts = mutableListOf<SyncConflict>()
        val accepted = mutableListOf<FileStore.Pending>()
        // Decide every batch first, then commit the accepted ones together (one disk write).
        // Only other devices' events count as conflicts, so batches in this push can't conflict with each other.
        val others = store.auditIndex.filter { it.seq > push.baseSeq && it.deviceId != push.deviceId }
        val now = snapshot
        push.batches.forEachIndexed { i, batch ->
            require(batch.changes.isNotEmpty()) { "batch $i is empty" }
            // Mergeable changes (one can used, a level set) apply on top of whatever else happened.
            val keys = batch.changes.filterNot { it.mergeable }.flatMap { it.keys(now) }.toSet()
            val touching = others.filter { it.keys.any(keys::contains) }
            val shared = touching.flatMap { it.keys.filter(keys::contains) }.distinct()
            val newest = touching.maxByOrNull { it.at }
            if (newest != null && newest.at > batch.at) {
                conflicts += SyncConflict(i, batch.summary, shared, "server", touching.map { it.id })
                return@forEachIndexed
            }
            if (newest != null) conflicts += SyncConflict(i, batch.summary, shared, "device", touching.map { it.id })
            // Older apps write whole items without the process field, and whole recipes without prep; keep both.
            accepted += FileStore.Pending(principal.id, principal.name, batch.summary, keepRecipePrep(keepProcesses(batch.changes, now), now), batch.at, push.deviceId)
        }
        val applied = if (accepted.isEmpty()) emptyList() else store.commitAll(accepted).map { it.seq }
        return SyncPushResult(applied, conflicts, store.lastSeq)
    }

    /**
     * Whole-recipe writes from a device that would turn a fresh recipe back
     * to bulk keep it fresh. App versions from before [PrepStyle] read recipes
     * without the field, so an edit made there comes back as bulk; prep only
     * changes through [Change.SetRecipePrep], so nothing else means to.
     */
    private fun keepRecipePrep(changes: List<Change>, s: Snapshot): List<Change> {
        val fresh = s.library.recipes.filter { it.prep != PrepStyle.BULK }.associateBy { it.id }
        if (fresh.isEmpty()) return changes
        return changes.map { c ->
            val had = (c as? Change.UpsertRecipe)?.takeIf { it.recipe.prep == PrepStyle.BULK }?.let { fresh[it.recipe.id] }
            if (had != null) c.copy(recipe = c.recipe.copy(prep = had.prep)) else c
        }
    }

    private fun requireDevice(p: Principal) {
        if (!p.admin) throw ForbiddenException("sync needs a household device token")
    }

    suspend fun importLibrary(principal: Principal, doc: BatchWiseDocument): SubmitResult {
        val changes = doc.foods.map { Change.UpsertFood(it) } + doc.recipes.map { Change.UpsertRecipe(it) }
        return submit(principal, "Import ${doc.recipes.size} recipes and ${doc.foods.size} foods", changes)
    }

    // ---- Queries ----

    fun requireRead(p: Principal, d: Domain) {
        if (!p.can(d, Access.READ)) throw ForbiddenException("${p.name} may not read ${d.name.lowercase()}")
    }

    fun recipe(id: String): Recipe = snapshot.library.recipes.firstOrNull { it.id == id } ?: throw NotFoundException("recipe $id")

    // ---- Dishes: each recipe with its other versions (see RecipeGroups) ----

    /**
     * Recipes matching [query], one per dish, best first. [category] keeps
     * dishes filed (or guessed) under it.
     */
    fun searchDishes(query: String?, tag: String?, category: MealCategory?, limit: Int, offset: Int = 0): List<DishView> {
        val recipes = snapshot.library.recipes
        val groups = RecipeGroups.of(recipes)
        val groupOf = groups.flatMap { g -> g.members.map { it.id to g } }.toMap()
        val byId = recipes.associateBy { it.id }
        val seen = HashSet<String>()
        return searchRecipes(query, tag, Int.MAX_VALUE).asSequence()
            .mapNotNull { r -> groupOf[r.id]?.let { r to it } }
            .filter { (_, g) -> category == null || g.category == category }
            .filter { (_, g) -> seen.add(g.canonical.id) }
            .drop(offset.coerceAtLeast(0))
            .take(limit.coerceIn(1, 200))
            .map { (r, g) -> dishView(r, g, byId::get) }
            .toList()
    }

    private fun dishView(hit: Recipe, g: RecipeGroup<Recipe>, load: (String) -> Recipe?): DishView {
        val labels = if (g.size > 1) RecipeGroups.labels(g, load) else emptyMap()
        return DishView(
            id = hit.id, title = hit.title, servings = hit.servings, tags = hit.tags.sorted(), prepMinutes = hit.prepMinutes,
            category = g.category.name.lowercase(), categoryGuessed = g.categorySet == null, prep = hit.prep.name.lowercase(),
            versions = g.members.takeIf { g.size > 1 }?.map { DishVersion(it.id, labels[it.id] ?: it.title) }.orEmpty(),
        )
    }

    /** Dishes with no `meal:` tag on any version, with the title guess. */
    fun uncategorized(limit: Int, offset: Int): Pair<Int, List<UncategorizedDish>> {
        val open = RecipeGroups.of(snapshot.library.recipes).filter { it.categorySet == null }.map { it.canonical }
        return open.size to open.drop(offset.coerceAtLeast(0)).take(limit.coerceIn(1, 200))
            .map { UncategorizedDish(it.id, it.title, MealCategory.guess(it.title).name.lowercase()) }
    }

    /** Files dishes (every version of each) under [category], or back to the title guess when null. One proposal or commit. */
    suspend fun categorize(principal: Principal, recipeIds: List<String>, category: MealCategory?): SubmitResult? {
        require(recipeIds.isNotEmpty()) { "recipe_ids is empty" }
        recipeIds.forEach { recipe(it) }
        val recipes = snapshot.library.recipes
        val byId = recipes.associateBy { it.id }
        val changes = MealCategory.changes(RecipeGroups.of(recipes), recipeIds, category, byId::get)
        if (changes.isEmpty()) return null
        val what = if (recipeIds.size == 1) "'${recipe(recipeIds[0]).title}'" else "${recipeIds.size} dishes"
        return submit(principal, "File $what under ${category?.label ?: "the title guess"}", changes)
    }

    /**
     * Saves a recipe. With [variantOf] it becomes a version of that dish
     * ([Recipe.parentId] and a `variant:` tag), filed in the original's
     * category unless [category] says otherwise. A recipe saved without
     * pairings keeps the ones it had: those change with [setPairings]. With
     * [prep] null it keeps how it was prepped too (bulk for a new recipe).
     */
    suspend fun saveRecipe(principal: Principal, recipe: Recipe, variantOf: String?, variantLabel: String?, category: MealCategory?, prep: PrepStyle? = null): SubmitResult {
        val parent = variantOf?.let { recipe(it) }
        require(parent == null || parent.id != recipe.id) { "a variation needs its own id, not the original's" }
        val filed = category ?: parent?.let { MealCategory.tagged(it.tags) }
        val label = variantLabel?.trim()?.takeIf { it.isNotEmpty() }
        val tags = recipe.tags
            .filterNot { label != null && it.startsWith(RecipeGroups.VARIANT_TAG) }.toSet()
            .let { if (filed != null) MealCategory.retag(it, filed) else it } +
            listOfNotNull(label?.let { RecipeGroups.VARIANT_TAG + it })
        val pairings = recipe.pairings.ifEmpty { snapshot.library.recipes.firstOrNull { it.id == recipe.id }?.pairings.orEmpty() }
        val keptPrep = prep ?: snapshot.library.recipes.firstOrNull { it.id == recipe.id }?.prep ?: PrepStyle.BULK
        val saved = recipe.copy(parentId = parent?.id ?: recipe.parentId, tags = tags, pairings = pairings, prep = keptPrep)
        val summary = if (parent != null) "Save ${label ?: "a variation"} of ${parent.title}" else "Save recipe ${saved.title}"
        return submit(principal, summary, listOf(Change.UpsertRecipe(saved)))
    }

    /**
     * Saves the drinks that go with recipe [recipeId]: replaces them, or with
     * [add], adds to them (see [Change.SetRecipePairings]). Pairings are for
     * drinks with alcohol: one that has none (by its label, abv, name or
     * drink recipe) is refused, and one that does is marked alcoholic. A
     * pairing that points at a drink recipe must name one that exists or one
     * of [newRecipes], which are saved with it as one change. Null when
     * nothing would change.
     */
    suspend fun setPairings(
        principal: Principal,
        recipeId: String,
        pairings: List<DrinkPairing>,
        add: Boolean,
        newRecipes: List<Recipe> = emptyList(),
    ): SubmitResult? {
        val r = recipe(recipeId)
        val catalog = catalog()
        val known = snapshot.library.recipes.associateBy { it.id } + newRecipes.associateBy { it.id }
        val checked = pairings.map { d ->
            val drink = d.recipeId?.let { id -> known[id] ?: throw IllegalArgumentException("there's no recipe $id to pair with") }
            require(drink?.id != r.id) { "a recipe can't be paired with itself" }
            require(Drinks.hasAlcohol(d, drink, catalog)) {
                "${d.name} has no alcohol in it. Pairings are for drinks with alcohol; add other drinks to the day with add_drink"
            }
            d.copy(alcoholic = true)
        }
        val change = Change.SetRecipePairings(r.id, checked, add)
        val before = snapshot
        if (newRecipes.isEmpty() && change.apply(before) == before) return null
        val summary = when {
            checked.isEmpty() && !add -> "Remove the drinks paired with ${r.title}"
            else -> "Pair ${r.title} with ${checked.joinToString { it.name }}"
        }
        return submit(principal, summary, newRecipes.map { Change.UpsertRecipe(it) } + change)
    }

    // ---- Drinks on the plan: each its own card, with what each person had (see PlannedDrink) ----

    /**
     * Puts [drink] on [person]'s plan: a drink is one person's own, never the
     * household's. [person] can be left out only when there's one person it
     * could be (the meal's, or the household's). With [entryId] it goes with
     * that meal: its day and occasion. Otherwise it goes on [date], on its own
     * ([PlannedDrink.ON_ITS_OWN]) unless [occasionId] ties it to a meal slot.
     * One drink is one serving of its recipe. A drink with alcohol is refused
     * for someone who avoids alcohol. They have one more of it: adding the same
     * drink to the same meal, or on its own to the same day, again adds one to
     * their count.
     */
    suspend fun addDrink(
        principal: Principal,
        drink: DrinkPairing,
        entryId: String? = null,
        date: IsoDate? = null,
        occasionId: String? = null,
        person: String? = null,
    ): Pair<PlannedDrink, SubmitResult> {
        val s = snapshot
        val entry = entryId?.let { id -> s.data.plan.firstOrNull { it.id == id } ?: throw NotFoundException("plan entry $id") }
        val day = requireIsoDate(entry?.date ?: date ?: throw IllegalArgumentException("say which meal (entry_id) or which day (date)"))
        val occasion = entry?.occasionId ?: occasionId?.trim()?.ifEmpty { null } ?: PlannedDrink.ON_ITS_OWN
        val household = s.data.household
        val couldBe = entry?.attendees?.map { it.personId } ?: Trips.homeMembers(household).map { it.id }
        val id = person?.trim()?.ifEmpty { null } ?: couldBe.singleOrNull()
            ?: throw IllegalArgumentException("say whose drink it is (person): each person keeps their own drinks")
        val who = household.person(id) ?: throw IllegalArgumentException("there's no person $id")
        val linked = drink.recipeId?.let { id -> s.library.recipes.firstOrNull { it.id == id } ?: throw IllegalArgumentException("there's no drink recipe $id") }
        val marked = if (Drinks.hasAlcohol(drink, linked, catalog(s))) drink.copy(alcoholic = true) else drink
        require(who.mayHave(marked)) { "${who.name} doesn't have alcohol, so ${marked.name} can't be theirs" }
        val planned = PlannedDrink(PlannedDrink.idFor(day, occasion, marked.name), day, occasion, marked, listOf(who.id), entry?.id)
        val changes = DrinkChanges.add(planned, s.data.drinks.firstOrNull { it.id == planned.id }, s.data.drinkCounts)
        return planned to submit(principal, "Add ${marked.name} to ${who.name}'s ${if (planned.onItsOwn) day else "$day $occasion"}", changes)
    }

    /** Puts the pairing named [name] from the recipe of the meal [entryId] on the plan with that meal (see [addDrink]). */
    suspend fun addPairingToMeal(principal: Principal, entryId: String, name: String, person: String? = null): Pair<PlannedDrink, SubmitResult> {
        val entry = snapshot.data.plan.firstOrNull { it.id == entryId } ?: throw NotFoundException("plan entry $entryId")
        val recipeId = (entry.source as? MealSource.FromRecipe)?.recipeId ?: throw IllegalArgumentException("that meal isn't from a recipe, so it has no pairings")
        val pairings = recipe(recipeId).pairings
        val pairing = pairings.firstOrNull { it.name.trim().equals(name.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("${recipe(recipeId).title} has no pairing called $name" + if (pairings.isEmpty()) "" else "; it has ${pairings.joinToString { it.name }}")
        return addDrink(principal, pairing, entryId = entryId, person = person)
    }

    /**
     * Records how many of planned drink [drinkId] [personId] had. 0 takes them off
     * the drink, and the drink off the plan when nobody's left who had any.
     * Refused for someone who may not have it.
     */
    suspend fun setDrinkCount(principal: Principal, drinkId: String, personId: String, count: Double): SubmitResult? {
        val s = snapshot
        val drink = s.data.drinks.firstOrNull { it.id == drinkId } ?: throw NotFoundException("drink $drinkId")
        val person = s.data.household.person(personId) ?: throw IllegalArgumentException("there's no person $personId")
        require(person.mayHave(drink.drink)) { "${person.name} doesn't have alcohol, so they can't have ${drink.drink.name}" }
        val changes = DrinkChanges.setCount(drink, s.data.drinkCounts, personId, count)
        if (changes.fold(s) { acc, c -> c.apply(acc) } == s) return null
        return submit(principal, if (count == 0.0) "${person.name} had no ${drink.drink.name}" else "${person.name} had ${fmtCount(count)} ${drink.drink.name}", changes)
    }

    /** Drinks planned between [from] and [to], with each person's count and their day's totals. */
    fun drinks(from: IsoDate, to: IsoDate): DrinksView {
        val s = snapshot
        val catalog = catalog(s)
        val load = { id: String -> s.library.recipes.firstOrNull { it.id == id } }
        val inRange = s.data.drinks.filter { it.date in from..to }.sortedBy { it.date }
        // Anyone on a drink had at least one, also on drinks added before that was counted.
        val counts = DrinkCount.withDefaults(inRange, s.data.drinkCounts)
        val views = inRange.map { d ->
            val per = Drinks.perDrink(d.drink, d.drink.recipeId?.let(load), catalog)
            DrinkView(
                id = d.id, date = d.date, occasionId = d.occasionId.takeUnless { d.onItsOwn }, onItsOwn = d.onItsOwn, entryId = d.entryId, name = d.drink.name, note = d.drink.note,
                alcoholic = d.drink.alcoholic, recipeId = d.drink.recipeId, servingMl = d.drink.servingMl, abv = d.drink.abv,
                kcalPerDrink = per.kcal.round1(), proteinGPerDrink = per.proteinG.round1(), alcoholGPerDrink = d.drink.alcoholG?.round1(),
                standardDrinksPerDrink = d.drink.standardDrinks?.round2(), people = d.people,
                counts = counts.filter { it.drinkId == d.id }.associate { it.personId to it.count },
            )
        }
        val totals = inRange.map { it.date }.distinct().flatMap { day ->
            counts.filter { c -> inRange.any { it.id == c.drinkId && it.date == day } }.map { it.personId }.distinct().map { pid ->
                val t = DrinkIntake.of(pid, day, s.data.drinks, s.data.drinkCounts, load, catalog)
                DrinkTotalView(day, pid, t.drinks, t.nutrients.kcal.round1(), t.nutrients.proteinG.round1(), t.alcoholG.round1(), t.standardDrinks.round2())
            }
        }
        return DrinksView(views, totals)
    }

    /**
     * What [personId] ate and drank from [from] to [to], in the meal record
     * format (docs/meal-record-format.md): only meals marked eaten, outside
     * meals logged up to today, and drinks with a count.
     */
    fun mealRecord(personId: String, from: IsoDate, to: IsoDate): MealRecord {
        val s = snapshot
        if (s.data.household.person(personId) == null) throw NotFoundException("person $personId")
        return MealRecords.build(s, catalog(s), personId, from, to, today(), clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString())
    }

    private fun Double.round1() = kotlin.math.round(this * 10) / 10
    private fun Double.round2() = kotlin.math.round(this * 100) / 100
    private fun fmtCount(x: Double) = if (x % 1.0 == 0.0) x.toLong().toString() else x.toString()

    /**
     * Marks recipe [recipeId] prepped in bulk, made fresh each time or ready to eat (see
     * [Change.SetRecipePrep]). Null when it already is.
     */
    suspend fun setPrep(principal: Principal, recipeId: String, prep: PrepStyle): SubmitResult? {
        val r = recipe(recipeId)
        if (r.prep == prep) return null
        val summary = when (prep) {
            PrepStyle.FRESH -> "Make ${r.title} fresh each time"
            PrepStyle.BULK -> "Prep ${r.title} in bulk"
            PrepStyle.READY_TO_EAT -> "Mark ${r.title} ready to eat, no prep"
        }
        return submit(principal, summary, listOf(Change.SetRecipePrep(r.id, prep)))
    }

    fun searchRecipes(query: String?, tag: String?, limit: Int): List<Recipe> {
        val terms = query.orEmpty().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return snapshot.library.recipes.asSequence()
            .filter { tag == null || tag.lowercase() in it.tags }
            .map { r ->
                val hay = (r.title + " " + r.tags.joinToString(" ") + " " + r.ingredients.joinToString(" ") { it.name }).lowercase()
                val titleHits = terms.count { it in r.title.lowercase() }
                r to (if (terms.all { it in hay }) 1 + titleHits else 0)
            }
            .filter { terms.isEmpty() || it.second > 0 }
            .sortedWith(compareByDescending<Pair<Recipe, Int>> { it.second }.thenBy { it.first.title.lowercase() })
            .take(if (limit == Int.MAX_VALUE) limit else limit.coerceIn(1, 200))
            .map { it.first }
            .toList()
    }

    /** Library foods (user-defined and overrides) take precedence over USDA. */
    /**
     * Set when the USDA database isn't loaded. Recipes linked to USDA foods
     * then can't be portioned, and food search only covers library foods.
     */
    val foodDatabaseWarning: String?
        get() {
            if (usda != null) return null
            val links = snapshot.library.recipes.sumOf { r -> r.ingredients.count { it.foodId?.startsWith("usda:") == true } }
            val where = foodsDbPath?.toAbsolutePath()?.parent?.toString() ?: "the data folder"
            return "The server has no food database; put foods.sqlite in $where and restart." +
                if (links > 0) " Until then, $links recipe ingredients linked to USDA foods can't be resolved, so their recipes can't be portioned." else ""
        }

    fun catalog(s: Snapshot = snapshot): FoodCatalog = CompositeCatalog(listOfNotNull(MapFoodCatalog(s.library.foods), usda))

    /** "Calorie balancing: 150 kcal less at this meal, because Sam went over on earlier days. The recipe and the batch are the same." */
    private fun balancingNote(personId: String, change: Double): String {
        val name = snapshot.data.household.person(personId)?.name ?: personId
        val n = kotlin.math.round(kotlin.math.abs(change)).toInt()
        return "Calorie balancing: $n kcal ${if (change < 0) "less" else "more"} at this meal, because $name went ${if (change < 0) "over" else "under"} on earlier days. " +
            "Only the portion size changes; the recipe and the batch are the same."
    }

    internal fun calculator(s: Snapshot = snapshot) =
        PlanCalculator(s.data.household, { id -> s.library.recipes.firstOrNull { it.id == id } }, catalog(s), plan = s.data.plan)

    // ---- Products ----

    fun priceProvider(storeId: String): PriceProvider =
        priceProviders[storeId] ?: throw NotFoundException(
            "no product search is configured for '$storeId'. Browse the store's site instead and pass the product link to map_product",
        )

    /**
     * Foods that recipes use but that have no product at the store they'd be
     * bought from, most-used first. Foods routed or mapped to the home store
     * are skipped, because they're never bought. Pass a date range to only
     * count recipes planned in it.
     */
    fun unmappedFoods(
        from: IsoDate? = null, to: IsoDate? = null, limit: Int = 100,
        store: String? = null, rankBy: String = "library", routedOnly: Boolean = false,
    ): List<UnmappedFood> = unmappedRows(from, to, store, rankBy, routedOnly).map { it.food }.take(limit.coerceIn(1, 1000))

    /**
     * The same foods grouped by family (see [FoodFamily]): five soy sauces are one line with five members.
     * [limit] counts families.
     */
    fun unmappedFamilies(
        from: IsoDate? = null, to: IsoDate? = null, limit: Int = 100,
        store: String? = null, rankBy: String = "library", routedOnly: Boolean = false,
    ): List<UnmappedFamily> {
        val rows = unmappedRows(from, to, store, rankBy, routedOnly)
        val catalog = catalog()
        return rows.groupBy { it.food.family ?: it.food.foodId }.map { (key, members) ->
            val foods = members.mapNotNull { catalog.food(it.food.foodId) }
            val buyable = FoodFamily.group(foods).firstOrNull()?.members?.firstOrNull()
                ?.takeIf { FoodFamily.formOf(it) != FoodForm.COOKED && !FoodFamily.isBrandLocked(it) }
            UnmappedFamily(
                key, members.flatMap { it.recipeIds }.toSet().size, members.flatMap { it.plannedIds }.toSet().size,
                (buyable ?: foods.firstOrNull())?.let(FoodFamily::searchQuery) ?: key, buyable?.id,
                members.map { it.food }.sortedWith(compareBy({ it.form == "cooked" }, { it.brandLocked }, { it.form != "raw" }, { it.name.length })),
            )
        }.let { families ->
            if (rankBy == "plan") families.sortedWith(compareByDescending<UnmappedFamily> { it.plannedRecipes }.thenByDescending { it.recipes }.thenBy { it.family })
            else families.sortedWith(compareByDescending<UnmappedFamily> { it.recipes }.thenBy { it.family })
        }.take(limit.coerceIn(1, 1000))
    }

    /** One food's search for suggest_products. [status] is ok, no_results, error or not_searched. */
    class FoodSuggestions(
        val foodId: String, val name: String, val query: String, val status: String,
        val candidates: List<RankedProduct> = emptyList(), val message: String? = null,
    )

    /**
     * Searches [storeId] once per food (at most [maxFoods] of them) and ranks the results with [rule].
     * Read-only. A provider error is reported on that food and the pass goes on; a rate limit (429) or
     * three failures in a row stop it, and the foods not reached say so, so a caller can retry just those.
     */
    suspend fun suggestProducts(
        foodIds: List<String>, storeId: String, rule: ProductRule, perFood: Int, maxFoods: Int, searchLimit: Int = 15,
    ): List<FoodSuggestions> {
        val provider = priceProvider(storeId)
        val catalog = catalog()
        var stop: String? = null
        var failures = 0
        return foodIds.distinct().mapIndexed { i, id ->
            val food = catalog.food(id)
            val name = food?.name ?: id
            val query = food?.let(FoodFamily::searchQuery) ?: name
            when {
                food == null -> FoodSuggestions(id, name, query, "error", message = "no food '$id'")
                stop != null -> FoodSuggestions(id, name, query, "not_searched", message = stop)
                i >= maxFoods -> FoodSuggestions(id, name, query, "not_searched", message = "over the limit of $maxFoods foods per call; ask again for the rest")
                else -> try {
                    val ranked = ProductRanking.rank(provider.search(query, searchLimit), rule).take(perFood)
                    failures = 0
                    if (ranked.isEmpty()) FoodSuggestions(id, name, query, "no_results", message = "nothing matched '$query' with this rule; try search_products with another query")
                    else FoodSuggestions(id, name, query, "ok", ranked)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    failures++
                    val limited = (e as? PriceProviderException)?.status == 429 || e.message?.contains("429") == true
                    if (limited) stop = "the store's search is rate-limited; retry these later"
                    else if (failures >= 3) stop = "stopped after 3 searches failed in a row (${e.message?.take(120)})"
                    FoodSuggestions(id, name, query, "error", message = e.message?.take(200) ?: e::class.simpleName)
                }
            }
        }
    }

    private class UnmappedRow(val food: UnmappedFood, val recipeIds: Set<String>, val plannedIds: Set<String>)

    /**
     * [store] null: each food at the store it is routed to. A store id: every food that is bought at all
     * (not at home) and has no product at that store; [routedOnly] limits it to foods routed there.
     * [rankBy] "plan" puts foods in the next two weeks of planned meals first; "library" counts all recipes.
     */
    private fun unmappedRows(from: IsoDate?, to: IsoDate?, store: String?, rankBy: String, routedOnly: Boolean): List<UnmappedRow> {
        val s = snapshot
        val h = s.data.household
        val home = ShoppingListBuilder.HOME_STORE
        if (rankBy != "plan" && rankBy != "library") throw IllegalArgumentException("rank is plan or library")
        if (store != null) {
            require(store != home) { "'home' foods are never bought, so there is nothing to map" }
            require(h.knownStores().any { it.id == store }) { "no store '$store'; list_stores shows the household's stores" }
        }
        fun usedBy(ids: Set<String>?) = s.library.recipes.filter { ids == null || it.id in ids }
            .flatMap { r -> r.ingredients.mapNotNull { it.foodId }.distinct().map { it to r.id } }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
        fun planned(f: IsoDate, t: IsoDate) = plan(f, t).mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.toSet()
        val used = usedBy(if (from != null) planned(from, to ?: from) else null)
        val today = today()
        val soon = usedBy(planned(today, java.time.LocalDate.parse(today).plusDays(14).toString()))
        val homeFoods = h.products.filter { it.storeId == home }.map { it.foodId }.toSet()
        val catalog = catalog(s)
        val rows = used.mapNotNull { (foodId, rs) ->
            val routed = h.routing.byFood[foodId] ?: if (foodId in homeFoods) home else h.routing.defaultStoreId
            val target = store ?: routed
            if (routed == home || h.products.any { it.foodId == foodId && it.storeId == target }) return@mapNotNull null
            if (routedOnly && routed != target) return@mapNotNull null
            val food = catalog.food(foodId)
            UnmappedRow(
                UnmappedFood(
                    foodId, food?.name ?: foodId, routed, rs.size, soon[foodId].orEmpty().size, routed == target,
                    food?.let { FoodFamily.formOf(it).name.lowercase() }, food?.let(FoodFamily::keyOf), food?.let(FoodFamily::isBrandLocked) ?: false,
                ),
                rs, soon[foodId].orEmpty(),
            )
        }
        return if (rankBy == "plan") rows.sortedWith(compareByDescending<UnmappedRow> { it.food.plannedRecipes }.thenByDescending { it.food.recipes }.thenBy { it.food.name })
        else rows.sortedWith(compareByDescending<UnmappedRow> { it.food.recipes }.thenBy { it.food.name })
    }

    // ---- Ingredient matching ----

    fun matcher(s: Snapshot = snapshot): IngredientMatcher {
        val library = s.library.foods
        val search = FoodSearch { tokens, limit ->
            val local = library.filter { f -> IngredientMatcher.tokens(f.name).any { it in tokens } }
            local + (usda?.candidates(tokens, limit) ?: emptyList())
        }
        return IngredientMatcher(search, s.data.ingredientMatches)
    }

    fun searchFoods(query: String, limit: Int = 10): List<Candidate> = matcher().rank(query, limit)

    /**
     * Matches unmatched ingredients in [recipeIds] (all recipes when null).
     * Confident matches are saved through [submit] when [apply] is set.
     * Ambiguous names come back grouped, so each is reviewed once.
     */
    suspend fun matchRecipes(principal: Principal, recipeIds: List<String>?, apply: Boolean): MatchReport {
        val s = snapshot
        val m = matcher(s)
        val catalog = catalog(s)
        val targets = if (recipeIds == null) s.library.recipes else recipeIds.map { recipe(it) }
        val results = RecipeMatching.applyAll(targets, m, catalog)
        val changed = results.filter { it.matched > 0 }
        val occurrences = targets.flatMap { r -> r.ingredients.filter { it.foodId == null }.map { IngredientMatcher.normalizeName(it.name) } }
            .groupingBy { it }.eachCount()
        val review = results.flatMap { it.review }.distinctBy { IngredientMatcher.normalizeName(it.name) }
            .map { r -> ReviewItem(r.name, occurrences[IngredientMatcher.normalizeName(r.name)] ?: 1, r.candidates.map { foodChoice(it.foodId, it.name, catalog) }) }
            .sortedByDescending { it.occurrences }
        val submitted = if (apply && changed.isNotEmpty()) {
            submit(principal, "Match ingredients in ${changed.size} recipes", changed.map { Change.UpsertRecipe(it.recipe) })
        } else null
        return MatchReport(
            recipesChecked = targets.size,
            recipesChanged = changed.size,
            linesMatched = changed.sumOf { it.matched },
            needsReview = review,
            unitProblems = results.flatMap { it.unitProblems }.distinct(),
            status = submitted?.status ?: if (apply) "nothing to apply" else "preview",
            proposalId = submitted?.proposalId,
        )
    }

    /**
     * Adds a household food for something the food database doesn't have
     * (a brand of curry paste, a local bakery's bread), or updates one when
     * [food]'s id already names a household food. In the same change it can
     * link ingredient names to it ([matchNames], like confirm_ingredient_match)
     * and set where it's bought ([storeId]), so it's one approval.
     */
    suspend fun addFood(principal: Principal, food: Food, matchNames: List<String>, storeId: String?): Pair<Food, SubmitResult> {
        val s = snapshot
        require(!food.id.startsWith("usda:")) { "usda: ids belong to the food database" }
        val h = s.data.household
        if (storeId != null && storeId != ShoppingListBuilder.HOME_STORE) {
            require(h.knownStores().any { it.id == storeId }) { "no store '$storeId'; list_stores shows the household's stores" }
        }
        val changes = listOf<Change>(Change.UpsertFood(food)) +
            matchNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct().map { Change.RememberMatch(it, food.id, food.name, food.defaultRole) } +
            listOfNotNull(storeId?.let { Change.RouteFood(food.id, it.takeUnless { id -> id == h.routing.defaultStoreId }) })
        val existing = s.library.foods.any { it.id == food.id }
        return food to submit(principal, (if (existing) "Update food " else "Add food ") + food.name, changes)
    }

    /**
     * Adds things to buy that no recipe asks for, as one change. An item
     * without a food is linked to one when its name was matched before, so
     * it merges with recipe needs. Checks foods and stores exist.
     */
    suspend fun addExtras(principal: Principal, items: List<ExtraItem>, scope: PlanScope? = null): Pair<List<ExtraItem>, SubmitResult> {
        require(items.isNotEmpty()) { "no items given" }
        // [scope] puts every item on that trip's list (or the household's); without it each item keeps its own tripId.
        items.forEach { item -> if (scope == null && item.tripId != null) scope(item.tripId) }
        val s = snapshot
        val catalog = catalog(s)
        val stores = s.data.household.knownStores().map { it.id }.toSet() + ShoppingListBuilder.HOME_STORE
        val ready = items.map { item ->
            require(item.name.isNotBlank()) { "every item needs a name" }
            item.foodId?.let { require(catalog.food(it) != null) { "no food '$it' for '${item.name}'; search_foods or add_food first" } }
            item.storeId?.let { require(it in stores) { "no store '$it' for '${item.name}'; list_stores shows the household's stores" } }
            item.forDate?.let(::requireIsoDate)
            item.copy(
                tripId = if (scope != null) scope.tripId else item.tripId?.takeIf { it.isNotBlank() },
                name = item.name.trim(),
                foodId = item.foodId ?: s.data.ingredientMatches[ShoppingListBuilder.normalizeName(item.name)],
                addedBy = item.addedBy ?: principal.name,
            )
        }
        val summary = if (ready.size == 1) "Add ${ready[0].name} to the list" else "Add ${ready.size} items to the list"
        return ready to submit(principal, summary, ready.map { Change.UpsertExtraItem(it) })
    }

    fun newExtraId() = "x-" + UUID.randomUUID().toString().take(8)

    /**
     * Records prices seen on a receipt, a price tag or a shelf, as product
     * mappings for stores without a price API. Always a proposal: a person
     * confirms that the agent read and matched each line right. A price for a
     * food already mapped at that store updates that product and keeps
     * anything not given (its package size, SKU).
     */
    suspend fun recordPrices(principal: Principal, seen: List<PriceSeen>, summary: String?): SubmitResult {
        require(seen.isNotEmpty()) { "no prices given" }
        val s = snapshot
        val catalog = catalog(s)
        val stores = s.data.household.knownStores().map { it.id }.toSet()
        val changes = seen.map { p ->
            val food = catalog.food(p.foodId) ?: throw NotFoundException("food ${p.foodId} (for '${p.name}'); search_foods or add_food first")
            require(p.storeId in stores) { "no store '${p.storeId}'; list_stores shows the household's stores, add_store adds one" }
            require(p.priceCents > 0) { "price for '${p.name}' must be positive" }
            p.seen?.let(::requireIsoDate)
            val existing = s.data.household.products.firstOrNull { it.foodId == food.id && it.storeId == p.storeId }
            Change.UpsertProduct(
                Product(
                    foodId = food.id, storeId = p.storeId,
                    name = p.name.trim().ifEmpty { existing?.name ?: food.name },
                    packageQuantity = p.packageQuantity ?: existing?.packageQuantity ?: Quantity(1.0, MeasureUnit.ITEM),
                    sku = p.sku ?: existing?.sku,
                    priceCents = p.priceCents,
                    priceSeen = p.seen ?: today(),
                    priceSource = p.source,
                ),
            )
        }
        val where = seen.map { it.storeId }.distinct().singleOrNull()?.let { " at $it" } ?: ""
        return submit(principal, summary ?: "Update ${seen.size} price${if (seen.size == 1) "" else "s"}$where", changes, alwaysPropose = true)
    }

    /**
     * Changes how a food is filed or measured: its aisle, category, role and
     * unit weights. For a USDA food this saves a household copy under the same
     * id, which takes precedence everywhere; nutrition stays the database's.
     */
    suspend fun setFoodDetails(principal: Principal, foodId: String, edit: (Food) -> Food): Pair<Food, SubmitResult> {
        val food = catalog().food(foodId) ?: throw NotFoundException("food $foodId")
        val edited = edit(food)
        require(edited != food) { "nothing to change" }
        return edited to submit(principal, "Update ${food.name}", listOf(Change.UpsertFood(edited)))
    }

    /** Replaces the household's dislikes. Null when they're already exactly [words]. */
    suspend fun setDislikes(principal: Principal, words: List<String>): Pair<List<String>, SubmitResult?> {
        val clean = Household.cleanDislikes(words)
        if (clean == snapshot.data.household.dislikes) return clean to null
        val summary = if (clean.isEmpty()) "Clear dislikes" else "Set dislikes: ${clean.joinToString()}"
        return clean to submit(principal, summary, listOf(Change.SetDislikes(clean)))
    }

    /** Sets (or with null clears) the household's time zone, an IANA id like America/Phoenix. Null result when unchanged. */
    suspend fun setTimeZone(principal: Principal, zone: String?): Pair<String?, SubmitResult?> {
        val id = zone?.trim()?.takeIf { it.isNotEmpty() }
        if (id != null) require(HouseholdTime.valid(id)) { "'$id' is not a time zone id; use an IANA name like America/Phoenix" }
        if (id == snapshot.data.household.timeZone) return id to null
        return id to submit(principal, if (id == null) "Use the server's time zone" else "Set time zone: $id", listOf(Change.SetTimeZone(id)))
    }

    /** Says ingredient names aren't food (foil, skewers), so they're never queued for matching. */
    suspend fun markNotFood(principal: Principal, names: List<String>): SubmitResult {
        val clean = names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        require(clean.isNotEmpty()) { "no names given" }
        return submit(principal, if (clean.size == 1) "'${clean[0]}' isn't food" else "${clean.size} names aren't food",
            clean.map { Change.SetMatchMemory(it, IngredientMatcher.NOT_FOOD) })
    }

    /** A new household food id from a name, unique in the library: "Mae Ploy red curry paste" → "food:mae-ploy-red-curry-paste". */
    fun newFoodId(name: String): String {
        val base = "food:" + Store.idFor(name)
        val taken = snapshot.library.foods.map { it.id }.toSet()
        return generateSequence(1) { it + 1 }.map { n -> if (n == 1) base else "$base-$n" }.first { it !in taken }
    }

    /** Confirms what an ingredient name means, everywhere it appears, and remembers it. */
    suspend fun confirmMatch(principal: Principal, name: String, foodId: String): SubmitResult =
        confirmMatches(principal, listOf(name to foodId))

    /** Confirms many names at once, as one change set: one proposal or one audit event. */
    suspend fun confirmMatches(principal: Principal, pairs: List<Pair<String, String>>): SubmitResult {
        require(pairs.isNotEmpty()) { "no matches given" }
        val catalog = catalog()
        val changes = pairs.map { (name, foodId) ->
            val food = catalog.food(foodId) ?: throw NotFoundException("food $foodId (for '$name')")
            Change.RememberMatch(name, food.id, food.name, food.defaultRole)
        } + inventoryLinks(principal, pairs)
        val summary = if (pairs.size == 1) "Match '${pairs[0].first}'" else "Match ${pairs.size} ingredient names"
        return submit(principal, summary, changes)
    }

    /** Scaled portions of a recipe for the given people at a date and occasion, without planning it. */
    fun portions(recipeId: String, personIds: List<String>, date: IsoDate, occasionId: String): Pair<EntryPortions?, List<PlanProblem>> {
        val problems = mutableListOf<PlanProblem>()
        recipe(recipeId)
        // A meal already planned for them is shown as it stands: its portion's size, and what they had (servings, amounts, a share).
        val planned = snapshot.data.plan.firstOrNull {
            it.date == date && it.occasionId == occasionId && (it.source as? MealSource.FromRecipe)?.recipeId == recipeId &&
                it.attendees.any { a -> a.personId in personIds }
        }
        if (planned != null) {
            val mine = personIds.map { id -> planned.attendees.firstOrNull { it.personId == id } ?: Attendee(id) }
            return plateCalculator().portions(planned.copy(attendees = mine), problems) to problems
        }
        val entry = PlanEntry("preview", requireIsoDate(date), occasionId, MealSource.FromRecipe(recipeId), personIds.map { Attendee(it) })
        // A preview isn't in the plan: it's sized to the occasion's whole target, not shared with meals already there.
        return plateCalculator(withPlan = false).portions(entry, problems) to problems
    }

    fun portionViews(ep: EntryPortions): List<PortionView> = ep.portions.map { p ->
        val rounded = p.rounded()
        val normal = calculator().targetFor(ep.entry, p.attendee.personId)?.kcal
        val moved = p.attendee.share == null && normal != null && kotlin.math.abs(normal - p.target.kcal) >= io.github.wellnoted.batchwise.core.planning.Balancing.SHOW_FROM_KCAL
        val lines = rounded.lines.mapIndexed { i, l ->
            PortionLine(
                i, l.name, l.quantity?.amount, l.quantity?.unit?.name,
                (l.quantity?.let { AmountFormat.format(it) + " " } ?: "") + l.name + (l.prep?.let { ", $it" } ?: ""),
                recorded = PortionAmounts.key(i) in p.attendee.amounts,
            )
        }
        PortionView(
            personId = p.attendee.personId, servings = p.attendee.servings,
            targetKcal = p.target.kcal * p.attendee.servings,
            kcal = rounded.nutrients.kcal, proteinG = rounded.nutrients.proteinG,
            carbsG = rounded.nutrients.carbsTotalG, fatG = rounded.nutrients.fatG,
            mode = if (p.attendee.share != null) "share" else p.solution.mode.name.lowercase(),
            ingredients = lines.map { it.text },
            share = p.attendee.share,
            basis = p.solution.basis.basis.name.lowercase(),
            basisReason = p.solution.basis.reason,
            lines = lines,
            normalTargetKcal = if (moved) normal!! * p.attendee.servings else null,
            balancing = if (moved) balancingNote(p.attendee.personId, p.target.kcal - normal!!) else null,
            ofBatch = batchShareOf(ep, p.attendee.personId),
        )
    } + ep.byServings.map { a ->
        val quantities = ep.asWritten(a)
        val lines = ep.recipe.ingredients.mapIndexed { i, ing ->
            val q = quantities[i]
            PortionLine(
                i, ing.name, q?.amount, q?.unit?.name,
                (q?.let { AmountFormat.format(it) + " " } ?: "") + ing.name + (ing.prep?.let { ", $it" } ?: ""),
                recorded = PortionAmounts.key(i) in a.amounts,
            )
        }
        PortionView(
            personId = a.personId, servings = a.servings,
            targetKcal = null, kcal = null, proteinG = null, carbsG = null, fatG = null,
            mode = "servings",
            ingredients = lines.map { it.text },
            lines = lines,
            ofBatch = batchShareOf(ep, a.personId),
            share = a.share,
        )
    }

    /** [personId]'s portion in [ep] as a share of the batch they'd eat it from, when that recipe has been cooked into a batch (see core [BatchShare]). */
    private fun batchShareOf(ep: EntryPortions, personId: String): BatchShareView? {
        val s = snapshot
        val recipeId = ep.recipe.id
        val item = BatchShare.itemFor(ep.entry, personId, s.data.inventory)
            ?: Leftovers.candidates(recipeId, personId, s.data.inventory).firstOrNull { it.batch != null }
            ?: return null
        return BatchShare.of(ep, personId, item, catalog(s))?.view(item.id)
    }

    /**
     * Records how much of a planned meal one person actually had: [scale]
     * sets their servings (a multiple of their portion), and [amounts] what
     * they had of single ingredients, each named by its position or name.
     * Ingredients not named keep what was recorded for them; an empty list
     * clears every recorded amount. Returns their portion as it now stands.
     */
    suspend fun setPortion(principal: Principal, entryId: String, personId: String, scale: Double?, amounts: List<Pair<String, Quantity>>?, share: Double? = null): PortionResult {
        val entry = snapshot.data.plan.firstOrNull { it.id == entryId } ?: throw NotFoundException("planned meal $entryId; get_plan lists the ids")
        val attendee = entry.attendees.firstOrNull { it.personId == personId }
            ?: throw IllegalArgumentException("$personId isn't at that meal (${entry.attendees.joinToString { it.personId }} are)")
        require(scale != null || amounts != null || share != null) { "give scale, amounts, share or a combination" }
        share?.let { require(it >= 0 && it <= 20) { "share is the part of the whole recipe they had (0.5 is half of it), or 0 to go back to a portion sized to their targets" } }
        scale?.let { require(it > 0 && it <= 10) { "scale is a number above 0 (1 is the planned portion)" } }
        val recipe = (entry.source as? MealSource.FromRecipe)?.let { recipe(it.recipeId) }
        val changes = mutableListOf<Change>()
        var updated = entry
        val newShare = share?.takeIf { it > 0 }
        if (share != null) require(recipe != null) { "only a meal cooked from a recipe can be a share of it" }
        val shareChanged = share != null && newShare != attendee.share
        if ((scale != null && scale != attendee.servings) || shareChanged) {
            updated = updated.copy(
                attendees = updated.attendees.map {
                    if (it.personId != personId) it else it.copy(servings = scale ?: it.servings, share = if (share != null) newShare else it.share)
                },
            )
            changes += Change.UpsertPlanEntry(updated)
        }
        if (amounts != null) {
            require(recipe != null) { "only a meal cooked from a recipe has ingredients; log anything else with set_meal" }
            val named = amounts.associate { (name, q) ->
                val key = PortionAmounts.keyFor(recipe, name) ?: throw IllegalArgumentException(
                    "'${recipe.title}' has no single ingredient '$name'. Its ingredients are: " +
                        recipe.ingredients.mapIndexed { i, ing -> "$i ${ing.name}" }.joinToString(),
                )
                key to q
            }
            val merged = if (amounts.isEmpty()) emptyMap() else attendee.amounts + named
            PortionAmounts.check(recipe, catalog(), merged)
            if (merged != attendee.amounts) {
                updated = updated.copy(attendees = updated.attendees.map { if (it.personId == personId) it.copy(amounts = merged) else it })
                changes += Change.SetAttendeeAmounts(entry.id, personId, merged)
            }
        }
        val title = recipe?.title ?: entry.occasionId
        val result = if (changes.isEmpty()) SubmitResult("unchanged", changes = emptyList())
        else submit(principal, "What $personId had of $title on ${entry.date}", changes)
        val portion = plateCalculator().portions(updated.copy(attendees = updated.attendees.filter { it.personId == personId }))
            ?.let(::portionViews)?.firstOrNull()
        return PortionResult(entry.id, personId, result, portion)
    }

    // ---- Create plan (see core PlanGenerator) ----

    /** A plan for [req] from the whole library. [favorites] are recipe ids to prefer. */
    fun generatePlan(req: PlanRequest, favorites: Set<String> = emptySet()): GeneratedPlan {
        val s = snapshot
        val days = req.days.toSet()
        val recent = PlanGenerator.recentWindow(req.days)?.let { (from, to) -> s.data.plan.filter { it.date in from..to } }.orEmpty()
        val byId = s.library.recipes.associateBy { it.id }
        val catalog = catalog(s)
        return PlanGenerator.generate(
            s.library.recipes.map(RecipeCandidate::of), byId::get, catalog, s.data.household,
            favorites, s.data.plan.filter { it.date in days }, recent, req, PlanPantry.of(s, catalog, today()),
        )
    }

    /**
     * Generates a plan and, with [CreatePlanBody.apply], saves every entry as
     * one change set: one proposal or one audit event.
     */
    suspend fun createPlan(principal: Principal, body: CreatePlanBody): PlanPreview {
        listOf(Domain.PLAN, Domain.RECIPES, Domain.HOUSEHOLD).forEach { requireRead(principal, it) }
        // Planning around the inventory needs to see it; without access, plan as if the kitchen were bare.
        val req = body.request().let { r -> if (principal.can(Domain.INVENTORY, Access.READ)) r else r.copy(useInventory = false, useLeftovers = false) }
        val household = snapshot.data.household
        req.people.keys.forEach { id -> require(household.person(id) != null) { "no person '$id'; get_household lists the household" } }
        val plan = generatePlan(req, body.favorites.toSet())
        val titles = snapshot.library.recipes.associate { it.id to it.title }
        val result = if (body.apply && plan.entries().isNotEmpty()) submit(principal, plan.summary(), plan.changes()) else null
        return PlanPreview(
            request = req,
            chunks = plan.chunks.map { c ->
                PlanChunkView(c.occasionId, c.days, c.people, c.recipeId, c.title, c.alternatives.map { RecipeChoice(it, titles[it] ?: it) }, c.usesUp, c.fresh)
            },
            leftovers = plan.leftovers,
            notes = plan.notes,
            entries = plan.entries().size,
            status = result?.status ?: if (body.apply) "nothing to apply" else "preview",
            result = result,
        )
    }

    /** Puts [recipeId] on [days] at [occasionId] for [people], replacing what they had there, as one change. */
    suspend fun swapPlanChunk(principal: Principal, days: List<IsoDate>, occasionId: String, people: List<String>, recipeId: String): SubmitResult {
        require(days.isNotEmpty()) { "no days given" }
        require(people.isNotEmpty()) { "no people given" }
        val recipe = recipe(recipeId)
        val ids = people.distinct().sorted()
        val entries = days.map(::requireIsoDate).distinct().sorted().map { d -> PlanEntry.ofRecipe(d, occasionId, recipe.id, ids.map { Attendee(it) }) }
        // Anyone of these people already planned in a slot under another grouping is moved out of it, as set_meal would.
        val replaced = snapshot.data.plan.filter { e ->
            e.date in entries.map { it.date } && e.occasionId == occasionId && e.attendees.any { it.personId in ids } && entries.none { it.id == e.id }
        }
        val changes = replaced.flatMap { e ->
            val rest = e.attendees.filter { it.personId !in ids }
            listOf<Change>(Change.DeletePlanEntry(e.id)) + if (rest.isEmpty()) emptyList()
            else listOf(Change.UpsertPlanEntry(e.copy(id = PlanEntry.idFor(e.date, e.occasionId, rest.map { it.personId }), attendees = rest)))
        } + entries.map { Change.UpsertPlanEntry(it) }
        return submit(principal, "Plan ${recipe.title} for $occasionId on ${entries.size} day${if (entries.size == 1) "" else "s"}", changes)
    }

    /** A cooking session for [recipeIds] planned between [from] and [to] (see core PrepSession), from the meals [scope] sees. */
    fun prepSession(recipeIds: List<String>, from: IsoDate, to: IsoDate, scope: PlanScope = PlanScope.Home): PrepSession {
        require(recipeIds.isNotEmpty()) { "recipe_ids is empty" }
        requireIsoDate(from); requireIsoDate(to)
        val s = snapshot
        val byId = s.library.recipes.associateBy { it.id }
        recipeIds.forEach { if (it !in byId) throw NotFoundException("recipe $it") }
        return PrepSession.build(recipeIds, from, to, Trips.inScope(s.data.household, s.data.plan, scope), byId::get, s.data.household, catalog(s))
    }

    /**
     * The meals planned from [from] to [to] that [scope] sees: the household at home (the default, without
     * anyone who is away), or one trip's party. See core [Trips.inScope].
     */
    fun plan(from: IsoDate, to: IsoDate, scope: PlanScope = PlanScope.Home): List<PlanEntry> {
        requireIsoDate(from); requireIsoDate(to)
        val s = snapshot
        return Trips.inScope(s.data.household, s.data.plan.filter { it.date in from..to }, scope).sortedWith(compareBy({ it.date }, { it.occasionId }))
    }

    /** [scope] named by a trip id that has someone travelling (or home), else an error saying so. */
    fun scope(trip: String?): PlanScope {
        val scope = PlanScope.parse(trip)
        if (scope is PlanScope.OnTrip && Trips.trip(snapshot.data.household, scope.tripId) == null) {
            val known = Trips.trips(snapshot.data.household).joinToString { it.id }
            throw IllegalArgumentException("no trip '${scope.tripId}' has anyone travelling" + if (known.isEmpty()) "; nobody has travel mode on" else "; trips: $known")
        }
        return scope
    }

    /**
     * The list for meals planned from [from] to [to], plus hand-added items
     * and regulars running low. With [subtractInventory], what's at home
     * offsets recipe needs (see core InventoryStock) and meals already cooked
     * are left out, since their ingredients are used.
     */
    fun shoppingList(from: IsoDate, to: IsoDate, subtractInventory: Boolean = true, scope: PlanScope = PlanScope.Home): PlanShoppingList {
        val s = snapshot
        val problems = mutableListOf<PlanProblem>()
        val planned = plan(from, to, scope)
        val entries = if (subtractInventory) planned.filter { it.cookedOn == null } else planned
        // A trip is away from the household's kitchen: its list is its meals and its own hand-added items, with nothing
        // taken off for what's at home, and none of the household's hand-added items or regulars.
        val atHome = scope == PlanScope.Home
        val demands = calculator(s).demands(entries, problems) +
            s.data.extras.filter { it.isOn(scope) && it.appliesTo(from, to) }.map { it.toDemand() } +
            (if (atHome) InventoryStock.restockDemands(s.data.inventory, s.data.ingredientMatches) else emptyList())
        val catalog = catalog(s)
        val stock = InventoryStock.of(if (atHome) s.data.inventory else emptyList(), catalog, s.data.ingredientMatches)
        // Households that cook their own beans don't buy canned ones a batch can cover; the lines stay on the list as covered.
        val beans = HomemadeBeans.split(demands, s.data.household.homemadeBeans && atHome, catalog, UpcomingPrep.stock(if (atHome) s.data.inventory else emptyList(), s.data.ingredientMatches, catalog))
        val list = ShoppingListBuilder(catalog).build(
            beans.demands, s.data.household.routing, stock, s.data.household.products, subtractInventory = subtractInventory,
        ).copy(homeCooked = beans.lines)
        val cooked = planned.size - entries.size
        val notes = if (cooked > 0) listOf("$cooked meal${if (cooked == 1) " is" else "s are"} already cooked, so ${if (cooked == 1) "it isn't" else "they aren't"} on the list.") else emptyList()
        return PlanShoppingList(list, problems, notes)
    }

    /**
     * Walmart add-to-cart links for a date range. With [onlyNew], quantities
     * already sent for the same range are subtracted, because Walmart adds to
     * the existing cart. With [markPushed], what these links add is recorded. A trip's list ([scope]) is its own
     * and is recorded under its own key, so its sends and the household's never subtract from each other.
     */
    suspend fun walmartLinks(
        principal: Principal, from: IsoDate, to: IsoDate,
        onlyNew: Boolean = true, markPushed: Boolean = true, config: WalmartLinkConfig = WalmartLinkConfig(),
        overrides: Map<String, Int> = emptyMap(), scope: PlanScope = PlanScope.Home,
    ): CartHandoff {
        val cart = WalmartLinkCart(config)
        val listKey = CartPushes.listKey(from, to, scope.tripId)
        val walmartStores = snapshot.data.household.stores.filter { it.cartProviderId == cart.id }.map { it.id }.toSet()
        val items = shoppingList(from, to, scope = scope).list.items.filter { it.storeId in walmartStores }
        val (wanted, unmapped) = cart.linesFor(items, overrides)
        val previous = snapshot.data.cartPushes.firstOrNull { it.providerId == cart.id && it.listKey == listKey }
        val (lines, alreadyOver) = if (onlyNew) CartPushes.delta(wanted, previous) else wanted to emptyList()
        val handoff = cart.handoff(lines, unmapped)
        if (handoff is CartHandoff.OpenUrls && markPushed && principal.can(Domain.LISTS, Access.PROPOSE)) {
            store.update { s ->
                val base = previous ?: CartPush(cart.id, listKey, now(), emptyMap())
                val next = base.plus(handoff.lines, now())
                s.copy(data = s.data.copy(cartPushes = s.data.cartPushes.filterNot { it.providerId == cart.id && it.listKey == listKey } + next)) to Unit
            }
        }
        if (handoff is CartHandoff.OpenUrls && alreadyOver.isNotEmpty()) {
            return handoff.copy(notes = handoff.notes + "Already in your cart from an earlier send, and more than this list now needs: " +
                alreadyOver.joinToString { "${it.name} ×${it.quantity}" } + ". Remove those in the Walmart app.")
        }
        return handoff
    }

    /**
     * Adds the Kroger part of the shopping list for a date range to the connected shopper's
     * Kroger cart. Kroger carts add up like Walmart's, so with [onlyNew] quantities already
     * sent for the same range are subtracted. With [dryRun] nothing is sent: the result
     * shows what would be. A shopper who hasn't connected gets status `not_connected`
     * with a sign-in link instead of an error.
     */
    suspend fun krogerCart(
        principal: Principal, from: IsoDate, to: IsoDate,
        onlyNew: Boolean = true, record: Boolean = true, dryRun: Boolean = false,
        overrides: Map<String, Int> = emptyMap(), scope: PlanScope = PlanScope.Home,
    ): KrogerCartResult {
        val kroger = kroger ?: throw NotFoundException(
            "Kroger isn't set up on this server. Set KROGER_CLIENT_ID and KROGER_CLIENT_SECRET (an app from developer.kroger.com) and restart it",
        )
        val cart = io.github.wellnoted.batchwise.core.cart.KrogerCart()
        val listKey = CartPushes.listKey(from, to, scope.tripId)
        val krogerStores = snapshot.data.household.stores.filter { it.cartProviderId == cart.id }.map { it.id }.toSet()
        if (krogerStores.isEmpty()) {
            return KrogerCartResult("kroger_off", emptyList(), emptyList(), listOf("Kroger is turned off for this household. Turn it on under Settings > Stores in the app."))
        }
        val items = shoppingList(from, to, scope = scope).list.items.filter { it.storeId in krogerStores }
        val (wanted, unmapped) = cart.linesFor(items, overrides)
        val previous = snapshot.data.cartPushes.firstOrNull { it.providerId == cart.id && it.listKey == listKey }
        val (lines, alreadyOver) = if (onlyNew) CartPushes.delta(wanted, previous) else wanted to emptyList()
        val merged = lines.merged()
        val notes = mutableListOf("Kroger adds to what's already in your cart. Sending the same list twice doubles the quantities; only_new (the default) prevents that.")
        if (alreadyOver.isNotEmpty()) notes += "Already in your cart from an earlier send, and more than this list now needs: " +
            alreadyOver.joinToString { "${it.name} ×${it.quantity}" } + ". Remove those in the Kroger app."
        if (merged.isEmpty()) return KrogerCartResult("nothing_new", merged, unmapped, notes + "Nothing new to add. Items need a mapped Kroger product (map_product with store_id kroger), and items already sent aren't sent again.")
        if (dryRun) return KrogerCartResult("dry_run", merged, unmapped, notes + "Dry run: nothing was added to the cart.")
        try {
            kroger.addToCart(merged)
        } catch (e: io.github.wellnoted.batchwise.server.prices.KrogerNotConnectedException) {
            val url = runCatching { kroger.authorizeUrl() }.getOrNull()
            return KrogerCartResult("not_connected", merged, unmapped, notes + (e.message ?: "Kroger isn't connected."), url)
        }
        if (record && principal.can(Domain.LISTS, Access.PROPOSE)) {
            store.update { s ->
                val base = previous ?: CartPush(cart.id, listKey, now(), emptyMap())
                s.copy(data = s.data.copy(cartPushes = s.data.cartPushes.filterNot { it.providerId == cart.id && it.listKey == listKey } + base.plus(merged, now()))) to Unit
            }
        }
        return KrogerCartResult("added", merged, unmapped, notes)
    }

    /** Forgets what was sent for a range (a trip's own list when [scope] is a trip), e.g. after the user emptied their Walmart cart. */
    suspend fun resetCartPushes(from: IsoDate, to: IsoDate, scope: PlanScope = PlanScope.Home) {
        val key = CartPushes.listKey(from, to, scope.tripId)
        store.update { s -> s.copy(data = s.data.copy(cartPushes = s.data.cartPushes.filterNot { it.listKey == key })) to Unit }
    }
}

/** What `kroger_cart` did: `added`, `dry_run`, `nothing_new`, `not_connected` or `kroger_off`. */
data class KrogerCartResult(
    val status: String,
    val lines: List<io.github.wellnoted.batchwise.core.cart.CartLine>,
    val unmapped: List<String>,
    val notes: List<String>,
    /** For `not_connected`: the Kroger page the shopper opens to connect their account. */
    val authorizeUrl: String? = null,
)
