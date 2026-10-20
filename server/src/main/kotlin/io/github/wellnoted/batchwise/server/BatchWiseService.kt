package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.cart.CartHandoff
import io.github.wellnoted.batchwise.core.cart.CartPush
import io.github.wellnoted.batchwise.core.cart.CartPushes
import io.github.wellnoted.batchwise.core.cart.WalmartLinkCart
import io.github.wellnoted.batchwise.core.cart.WalmartLinkConfig
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.household.EntryPortions
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.shopping.ShoppingList
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.shopping.Stock
import io.github.wellnoted.batchwise.server.auth.Access
import io.github.wellnoted.batchwise.server.auth.Domain
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.AuditEvent
import io.github.wellnoted.batchwise.server.store.Change
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.store.Proposal
import io.github.wellnoted.batchwise.server.store.ProposalStatus
import io.github.wellnoted.batchwise.server.store.Snapshot
import kotlinx.serialization.Serializable
import java.time.Clock
import java.util.UUID

class ForbiddenException(message: String) : RuntimeException(message)
class NotFoundException(message: String) : RuntimeException(message)

@Serializable
data class SubmitResult(
    /** "applied" or "proposed". */
    val status: String,
    val proposalId: String? = null,
    val changes: List<String>,
)

@Serializable
data class PortionView(
    val personId: String,
    val servings: Double,
    val targetKcal: Double,
    val kcal: Double,
    val proteinG: Double,
    val carbsG: Double,
    val fatG: Double,
    val mode: String,
    val ingredients: List<String>,
)

data class PlanShoppingList(val list: ShoppingList, val problems: List<PlanProblem>)

/**
 * The server's single write path and its queries. REST and MCP are thin
 * layers over this class, so an agent and the app always behave identically.
 */
class BatchWiseService(val store: FileStore, private val clock: Clock = Clock.systemUTC()) {

    val snapshot: Snapshot get() = store.snapshot

    private fun now() = clock.instant().toString()

    // ---- Writes ----

    /**
     * Applies or proposes [changes]. Each change needs at least PROPOSE on its
     * domain. The batch applies directly only when the principal has DIRECT on
     * every domain it touches. Otherwise the whole batch becomes one proposal,
     * so a multi-part edit is never half-applied.
     */
    suspend fun submit(principal: Principal, summary: String, changes: List<Change>): SubmitResult {
        require(changes.isNotEmpty()) { "nothing to change" }
        changes.forEach { c ->
            if (!principal.can(c.domain, Access.PROPOSE)) throw ForbiddenException("${principal.name} may not change ${c.domain.name.lowercase()}")
        }
        val described = changes.map { it.describe() }
        return if (changes.all { principal.can(it.domain, Access.DIRECT) }) {
            store.update(AuditEvent(now(), principal.id, principal.name, summary, described)) { s ->
                changes.fold(s) { acc, c -> c.apply(acc) } to Unit
            }
            SubmitResult("applied", changes = described)
        } else {
            val p = Proposal(UUID.randomUUID().toString(), principal.id, principal.name, summary, changes, createdAt = now())
            store.update { s -> s.copy(data = s.data.copy(proposals = s.data.proposals + p)) to Unit }
            SubmitResult("proposed", proposalId = p.id, changes = described)
        }
    }

    suspend fun decide(principal: Principal, proposalId: String, approve: Boolean): Proposal {
        if (!principal.admin) throw ForbiddenException("only household devices can approve or reject proposals")
        val p = snapshot.data.proposals.firstOrNull { it.id == proposalId } ?: throw NotFoundException("proposal $proposalId")
        require(p.status == ProposalStatus.PENDING) { "proposal is already ${p.status.name.lowercase()}" }
        val decided = p.copy(
            status = if (approve) ProposalStatus.APPROVED else ProposalStatus.REJECTED,
            decidedAt = now(), decidedBy = principal.name,
        )
        val audit = if (approve) AuditEvent(now(), p.actorId, p.actorName, p.summary, p.changes.map { it.describe() }, p.id) else null
        store.update(audit) { s ->
            val applied = if (approve) p.changes.fold(s) { acc, c -> c.apply(acc) } else s
            applied.copy(data = applied.data.copy(proposals = applied.data.proposals.map { if (it.id == p.id) decided else it })) to Unit
        }
        return decided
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
            .take(limit.coerceIn(1, 200))
            .map { it.first }
            .toList()
    }

    private fun calculator(s: Snapshot = snapshot) =
        PlanCalculator(s.data.household, { id -> s.library.recipes.firstOrNull { it.id == id } }, MapFoodCatalog(s.library.foods))

    /** Scaled portions of a recipe for the given people at a date and occasion, without planning it. */
    fun portions(recipeId: String, personIds: List<String>, date: IsoDate, occasionId: String): Pair<EntryPortions?, List<PlanProblem>> {
        val problems = mutableListOf<PlanProblem>()
        val entry = PlanEntry("preview", requireIsoDate(date), occasionId, MealSource.FromRecipe(recipeId), personIds.map { Attendee(it) })
        recipe(recipeId)
        return calculator().portions(entry, problems) to problems
    }

    fun portionViews(ep: EntryPortions): List<PortionView> = ep.portions.map { p ->
        val rounded = p.solution.rounded(servings = p.attendee.servings)
        PortionView(
            personId = p.attendee.personId, servings = p.attendee.servings,
            targetKcal = p.target.kcal * p.attendee.servings,
            kcal = rounded.nutrients.kcal, proteinG = rounded.nutrients.proteinG,
            carbsG = rounded.nutrients.carbsTotalG, fatG = rounded.nutrients.fatG,
            mode = p.solution.mode.name.lowercase(),
            ingredients = rounded.lines.map { l ->
                (l.quantity?.let { AmountFormat.format(it) + " " } ?: "") +
                    l.name + (l.prep?.let { ", $it" } ?: "")
            },
        )
    }

    fun plan(from: IsoDate, to: IsoDate): List<PlanEntry> {
        requireIsoDate(from); requireIsoDate(to)
        return snapshot.data.plan.filter { it.date in from..to }.sortedWith(compareBy({ it.date }, { it.occasionId }))
    }

    fun shoppingList(from: IsoDate, to: IsoDate, subtractInventory: Boolean = true): PlanShoppingList {
        val s = snapshot
        val problems = mutableListOf<PlanProblem>()
        val demands = calculator(s).demands(plan(from, to), problems)
        val catalog = MapFoodCatalog(s.library.foods)
        val stock = s.data.inventory.mapNotNull { item ->
            val food = item.foodId?.let(catalog::food) ?: return@mapNotNull null
            item.quantity?.let(food::grams)?.let { Stock(food.id, it) }
        }
        val list = ShoppingListBuilder(catalog).build(
            demands, s.data.household.routing, stock, s.data.household.products, subtractInventory = subtractInventory,
        )
        return PlanShoppingList(list, problems)
    }

    /**
     * Walmart add-to-cart links for a date range. With [onlyNew], quantities
     * already sent for the same range are subtracted, because Walmart adds to
     * the existing cart. With [markPushed], what these links add is recorded.
     */
    suspend fun walmartLinks(
        principal: Principal, from: IsoDate, to: IsoDate,
        onlyNew: Boolean = true, markPushed: Boolean = true, config: WalmartLinkConfig = WalmartLinkConfig(),
    ): CartHandoff {
        val cart = WalmartLinkCart(config)
        val listKey = "$from..$to"
        val walmartStores = snapshot.data.household.stores.filter { it.cartProviderId == cart.id }.map { it.id }.toSet()
        val items = shoppingList(from, to).list.items.filter { it.storeId in walmartStores }
        val (wanted, unmapped) = cart.linesFor(items)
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

    /** Forgets what was sent for a range, e.g. after the user emptied their Walmart cart. */
    suspend fun resetCartPushes(from: IsoDate, to: IsoDate) {
        store.update { s -> s.copy(data = s.data.copy(cartPushes = s.data.cartPushes.filterNot { it.listKey == "$from..$to" })) to Unit }
    }
}
