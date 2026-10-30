package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.round

/**
 * One portion stored in a shared container ([InventoryItem.together]): whose
 * it is, and what it weighs. Nothing is required: a portion with neither
 * [grams] nor [share] counts the same as the others in its container.
 */
@Serializable
data class PackedPortion(
    /** Whose portion it is (sized to them). Null means anyone's. */
    val personId: String? = null,
    /** What it weighs, when somebody weighed or estimated it. */
    val grams: Double? = null,
    /** Its share of the cooked batch, 0..1, when it has no weight but the batch is known. */
    val share: Double? = null,
    /** True when [grams] is somebody's estimate, not a scale reading. */
    val estimated: Boolean = false,
)

/**
 * Several portions stored together in one container, and moving them in and
 * out of it. A shared container is an [InventoryItem] with [InventoryItem.together]
 * set: its portions as they were put in, with [InventoryItem.quantity] the
 * number of portions still in it, so eating from it and undo work as for any
 * leftover. Combining and splitting only ever rearrange portions: the count
 * and the weights add up before and after, and each is one batch of changes
 * that undoes as one.
 */
object Containers {
    private const val EPS = 1e-6

    /** [item]'s portions one by one: the ones stored together, or one per container for ordinary leftovers. Always [InventoryItem.quantity] of them. */
    fun portionsOf(item: InventoryItem): List<PackedPortion> {
        val n = wholeCount(item) ?: 0
        val packed = item.together
        if (packed != null) {
            if (packed.size == n) return packed
            if (packed.size > n) return packed.take(n)
            val weights = weightsOf(packed)
            val mean = if (packed.all { it.grams != null }) weights.average() else null
            return packed + List(n - packed.size) { PackedPortion(item.personId, mean, null, estimated = mean != null) }
        }
        return List(n) { PackedPortion(item.personId, item.portionGrams, null, estimated = item.portionGrams != null && item.batch?.estimated == true) }
    }

    /** Whole portions in [item], or null when it holds a part of one (or none). */
    fun wholeCount(item: InventoryItem): Int? {
        val q = item.quantity?.amount ?: return null
        return round(q).toInt().takeIf { it >= 1 && abs(q - it) < EPS }
    }

    /** Relative weights of [parts]: their grams, else their shares, else 1 each. */
    fun weightsOf(parts: List<PackedPortion>): List<Double> = when {
        parts.isEmpty() -> emptyList()
        parts.all { it.grams != null } -> parts.map { it.grams!! }
        parts.all { it.share != null } -> parts.map { it.share!! }
        else -> parts.map { 1.0 }
    }

    private fun hasGrams(parts: List<PackedPortion>) = parts.isNotEmpty() && parts.all { it.grams != null }

    /** The weight units of everything in [item] now: summed when its portions are all still there, else its portions' average times what's left. */
    private fun totalWeight(item: InventoryItem, parts: List<PackedPortion>): Double {
        val w = weightsOf(parts)
        val q = item.quantity?.amount ?: parts.size.toDouble()
        return if (abs(q - parts.size) < EPS) w.sum() else q * w.average()
    }

    /** Grams in [item] now, when every portion has a weight. */
    fun totalGrams(item: InventoryItem): Double? {
        val parts = item.together ?: return item.portionGrams?.let { it * (item.quantity?.amount ?: 1.0) }
        return if (hasGrams(parts)) totalWeight(item, parts) else null
    }

    /** True when [item]'s weights are anybody's estimate. */
    fun estimated(item: InventoryItem): Boolean = item.together?.any { it.estimated } ?: (item.batch?.estimated == true)

    /**
     * What taking [servings] of the container [item] for [personId] is: their
     * share of what's in it now (their own portion's weight against the whole),
     * and in grams when every portion has a weight. Null for an ordinary leftover.
     */
    fun serving(item: InventoryItem, personId: String, servings: Double): BatchShare? {
        val parts = item.together?.takeIf { it.isNotEmpty() } ?: return null
        val w = weightsOf(parts)
        val own = parts.indices.filter { parts[it].personId == personId }.map { w[it] }
        val mine = if (own.isNotEmpty()) own.average() else w.average()
        val total = totalWeight(item, parts)
        val q = item.quantity?.amount ?: parts.size.toDouble()
        val fraction = if (total > 0) (servings * mine / total).coerceIn(0.0, 1.0) else 1.0
        val rest = servings >= q - EPS || fraction >= 1 - BatchShare.EMPTY
        val shown = if (rest) 1.0 else fraction
        val grams = totalGrams(item)
        return BatchShare(
            fraction = shown, percent = if (rest) 100 else BatchShare.roundPercent(shown),
            grams = grams?.let { BatchShare.roundGrams(it * shown) }, estimated = estimated(item), rest = rest,
            leftPercent = null, leftGrams = grams?.let { BatchShare.roundGrams(it) }, container = true,
        )
    }

    /** One person's portions in a container: how many, and what share of it they are. */
    data class PersonShare(val personId: String?, val portions: Int, val percent: Int, val grams: Double?)

    /** Each person's share of what's in [item] now, biggest first. Empty unless it holds portions for more than one person. */
    fun shares(item: InventoryItem): List<PersonShare> {
        val parts = item.together ?: return emptyList()
        if (parts.map { it.personId }.distinct().size < 2) return emptyList()
        val w = weightsOf(parts)
        val whole = w.sum().takeIf { it > 0 } ?: return emptyList()
        val grams = totalGrams(item)
        return parts.indices.groupBy { parts[it].personId }.map { (pid, idx) ->
            val f = idx.sumOf { w[it] } / whole
            PersonShare(pid, idx.size, BatchShare.roundPercent(f), grams?.let { BatchShare.roundGrams(it * f) })
        }.sortedByDescending { it.percent }
    }

    /** [item] after [personId] ate [servings] whole portions from it: their own portion first, then an anyone's, then the oldest. */
    fun afterEating(item: InventoryItem, personId: String, servings: Double): InventoryItem {
        val left = ((item.quantity?.amount ?: 0.0) - servings).coerceAtLeast(0.0)
        val parts = item.together.orEmpty().toMutableList()
        repeat(round(servings).toInt().coerceAtLeast(0)) {
            val at = parts.indexOfFirst { it.personId == personId }.takeIf { it >= 0 } ?: parts.indexOfFirst { it.personId == null }.takeIf { it >= 0 } ?: 0
            if (parts.isNotEmpty()) parts.removeAt(at)
        }
        // Whose container it is doesn't narrow as portions leave it: anyone it was open to can still eat from it, and unmarking finds it.
        return assemble(item, item.id, parts, left).copy(personId = item.personId)
    }

    /** True when eating [servings] can take whole portions out of the container's list. */
    fun takesWhole(servings: Double): Boolean = servings >= 1 - EPS && abs(servings - round(servings)) < EPS

    /**
     * A container item holding [parts] with the given [item]'s place and dates.
     * Fewer than two portions is an ordinary leftover; otherwise the portions
     * are stored together. [quantity] is what's in it, the portion count unless
     * a part of one has been eaten.
     */
    fun assemble(item: InventoryItem, id: String, parts: List<PackedPortion>, quantity: Double = parts.size.toDouble()): InventoryItem {
        val owners = parts.map { it.personId }.distinct()
        val owner = owners.singleOrNull()
        val mean = if (hasGrams(parts)) InventoryItem.roundAmount(parts.sumOf { it.grams!! } / parts.size) else null
        val together = if (parts.size >= 2) parts else null
        val estimatedWeights = parts.any { it.estimated }
        return item.copy(
            id = id, quantity = Quantity(InventoryItem.roundAmount(quantity), MeasureUnit.ITEM),
            personId = if (parts.isEmpty()) item.personId else owner, portionGrams = mean, together = together,
            batch = item.batch?.copy(single = false, estimated = if (together != null) item.batch.estimated else estimatedWeights)
                ?: if (together == null && estimatedWeights) BatchInfo(estimated = true) else null,
            level = if (quantity <= 0) StockLevel.OUT else item.level,
        )
    }

    // ---- combining ----

    /** Why [items] can't be put in one container, or null when they can. */
    fun combineProblem(items: List<InventoryItem>): String? {
        if (items.size < 2) return "Pick at least two containers to put together."
        if (items.any { !it.isLeftover || it.inProgress }) return "Only cooked leftovers go in a shared container."
        if (items.any { it.batch?.single == true }) return "A whole dish in one container can't be combined; cut portions from it first."
        if (items.map { it.recipeId }.distinct().size > 1) return "These are different recipes. Put portions of the same recipe together."
        if (items.map { it.location }.distinct().size > 1) return "These are stored in different places. Move them to one place first."
        items.firstOrNull { wholeCount(it) == null }?.let { return "${it.name} holds part of a portion; only whole portions can be combined." }
        return null
    }

    /**
     * Puts the portions of [ids] (containers of one recipe in one place) into
     * the first one, which keeps its id, and removes the others. Plan entries
     * that pointed at a removed container point at the combined one. Throws
     * [IllegalArgumentException] with a plain reason when they can't be combined.
     */
    fun combine(ids: List<String>, s: Snapshot): List<Change> = combine(ids, s.data.inventory, s.data.plan)

    fun combine(ids: List<String>, inventory: List<InventoryItem>, plan: List<PlanEntry>): List<Change> {
        val items = ids.distinct().map { id -> inventory.firstOrNull { it.id == id } ?: throw IllegalArgumentException("There's no container $id.") }
        combineProblem(items)?.let { throw IllegalArgumentException(it) }
        val keep = items.sortedWith(compareBy({ it.added ?: "9999" }, { it.id })).first().let { first -> items.first { it.id == first.id } }
        val ordered = listOf(keep) + items.filter { it.id != keep.id }
        val parts = ordered.flatMap(::portionsOf)
        val since = items.mapNotNull { it.since }.minOrNull()
        val added = items.mapNotNull { it.added }.minOrNull()
        val firstExpiry = items.filter { it.expires != null }.minByOrNull { it.expires!! }
        val batches = items.map { it.batch?.copy(single = false) }.distinct()
        val named = if (items.map { it.personId }.distinct().size > 1) baseName(keep.name) else keep.name
        val merged = assemble(
            keep.copy(
                name = named, added = added, storedOn = since?.takeIf { it != added }, expires = firstExpiry?.expires, expiresEstimated = firstExpiry?.expiresEstimated ?: false,
                batch = batches.singleOrNull(), opened = null, level = StockLevel.IN_STOCK,
            ),
            keep.id, parts,
        )
        val gone = items.filter { it.id != keep.id }.map { it.id }.toSet()
        val retarget = plan.filter { (it.source as? MealSource.Leftover)?.inventoryItemId in gone }
            .map { Change.UpsertPlanEntry(it.copy(source = MealSource.Leftover(keep.id))) }
        return listOf<Change>(Change.UpsertInventoryItem(merged)) + gone.map { Change.DeleteInventoryItem(it) } + retarget
    }

    // ---- splitting ----

    /** Why [item] can't be split, or null when it can. */
    fun splitProblem(item: InventoryItem): String? = when {
        item.together == null -> "${item.name} isn't a shared container."
        wholeCount(item) == null -> "${item.name} holds part of a portion; finish or weigh it before splitting."
        else -> null
    }

    /**
     * Takes [count] portions out of the shared container [id] into containers
     * of their own, one per portion (portions alike in owner and weight share
     * a container item, counted); all of them when [count] is null or covers
     * the container. What stays keeps the container's id. [nameFor] names a
     * portion's new container (the recipe name by default).
     */
    fun split(id: String, count: Int?, s: Snapshot, nameFor: (PackedPortion) -> String = { baseName(s.data.inventory.first { c -> c.id == id }.name) }): List<Change> =
        split(id, count, s.data.inventory, nameFor)

    fun split(id: String, count: Int?, inventory: List<InventoryItem>, nameFor: (PackedPortion) -> String = { baseName(inventory.first { c -> c.id == id }.name) }): List<Change> {
        val item = inventory.firstOrNull { it.id == id } ?: throw IllegalArgumentException("There's no container $id.")
        splitProblem(item)?.let { throw IllegalArgumentException(it) }
        val parts = portionsOf(item)
        val take = (count ?: parts.size).also { require(it in 1..parts.size) { "Choose between 1 and ${parts.size} portions to take out." } }
        val out = parts.take(take)
        val stay = parts.drop(take)
        val taken = ids(item, inventory)
        val groups = out.groupBy { listOf(it.personId, it.grams, it.share, it.estimated) }.values
        val changes = mutableListOf<Change>()
        var keepId = if (stay.isEmpty()) item.id else null
        for (g in groups) {
            val one = g.first()
            val newId = keepId?.also { keepId = null } ?: taken()
            changes += Change.UpsertInventoryItem(assemble(item.copy(name = nameFor(one), together = null), newId, g, g.size.toDouble()).copy(together = null))
        }
        if (stay.isNotEmpty()) changes += Change.UpsertInventoryItem(assemble(item, item.id, stay))
        return changes
    }

    private fun ids(item: InventoryItem, inventory: List<InventoryItem>): () -> String {
        val used = inventory.map { it.id }.toMutableSet()
        var n = 0
        return { generateSequence { "${item.id}-s${++n}" }.first { it !in used }.also { used += it } }
    }

    /** "Chili (Ande)" -> "Chili". */
    fun baseName(name: String) = name.replace(Regex(" \\([^)]*\\)$"), "")
}
