package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.EntryPortions
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.Serializable
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * What is known about the batch a leftover came from, so a person's portion
 * can be said as a share of it ("about 35%") and, once it's weighed, as
 * grams to take. Nothing here is required: an item without it behaves as
 * before.
 */
@Serializable
data class BatchInfo(
    /** Grams of ingredients that went into the whole batch (all the portions cooked together), before cooking. The share is a portion's ingredient grams over this. */
    val ingredientGrams: Double? = null,
    /** The whole batch as cooked, weighed or estimated. Null until somebody gives it. */
    val grams: Double? = null,
    /** True when [grams] is somebody's estimate, not a scale reading. */
    val estimated: Boolean = false,
    /**
     * The whole batch sits in this one container (a lasagna, a pizza, a cake)
     * and portions are cut from it. The item's quantity is then the fraction of
     * the batch still there (1 = untouched), not a count of containers.
     */
    val single: Boolean = false,
)

/** A person's portion of a cooked batch: the share of the whole, and the grams to take once the batch has a weight. */
data class BatchShare(
    /** Of the whole batch, 0..1, unrounded. */
    val fraction: Double,
    /** [fraction] as a whole percent: to the nearest 1% under 10%, else to the nearest 5%. */
    val percent: Int,
    /** Grams to take, to the nearest 5 g (10 g from a kilo), when the batch has a weight. */
    val grams: Double?,
    /** The weight behind [grams] is an estimate. */
    val estimated: Boolean,
    /** This portion is all that's left (or nearly): take what's there. */
    val rest: Boolean,
    /** In a single container: how much of the batch is still there, as a percent and in grams. */
    val leftPercent: Int?,
    val leftGrams: Double?,
    /** The share is of a container holding several portions stored together, not of the cooked batch. */
    val container: Boolean = false,
) {
    /** "about 35% of the batch", or "the rest (about 30%)"; of a shared container, "about 50% of the container" or "all that's left in it". */
    fun percentText() = when {
        container -> if (rest) "all that's left in the container" else "about $percent% of the container"
        rest -> "the rest of it (about $percent% of the batch)"
        else -> "about $percent% of the batch"
    }

    /** "take about 310 g" (with a note when the weight is an estimate), or null when the batch has no weight. [weight] formats grams in the person's unit. */
    fun gramsText(weight: (Double) -> String = { "${it.roundToInt()} g" }): String? = grams?.let {
        (if (rest) "take the rest, about " else "take about ") + weight(it) + if (estimated) (if (container) " (the weight is an estimate)" else " (the batch weight is an estimate)") else ""
    }

    fun text(weight: (Double) -> String = { "${it.roundToInt()} g" }): String = listOfNotNull(percentText(), gramsText(weight)).joinToString(": ")

    companion object {
        /** A container this close to empty is finished. */
        const val EMPTY = 0.04

        fun roundPercent(fraction: Double): Int {
            val pct = fraction * 100
            return if (pct < 10) pct.roundToInt().coerceAtLeast(1) else (round(pct / 5) * 5).toInt()
        }

        fun roundGrams(g: Double): Double = if (g < 1000) round(g / 5) * 5 else round(g / 10) * 10

        /** Ingredient grams of everything one person has in [ep] (their solved portion times servings), or null when it can't be told. */
        fun portionGrams(ep: EntryPortions, personId: String, catalog: FoodCatalog): Double? {
            ep.portions.firstOrNull { it.attendee.personId == personId }?.let { p ->
                val sum = p.solution.grams().filterNotNull().sum() * p.attendee.servings
                return sum.takeIf { it > 0 }
            }
            val a = ep.byServings.firstOrNull { it.personId == personId } ?: return null
            return recipeGrams(ep.recipe, catalog)?.let { it * a.servings / ep.recipe.servings }
        }

        /** Ingredient grams of the recipe as written, all its servings, or null when nothing in it is measurable. */
        fun recipeGrams(recipe: Recipe, catalog: FoodCatalog): Double? =
            (ResolvedRecipe.resolve(recipe, catalog).lines.sumOf { it.gramsPerServing ?: 0.0 } * recipe.servings).takeIf { it > 0 }

        /** Ingredient grams of everything cooked for [entries] of one recipe: every attendee's portion. Null when none can be told. */
        fun batchGrams(entries: List<PlanEntry>, calc: PlanCalculator, catalog: FoodCatalog): Double? {
            val sum = entries.sumOf { e ->
                val ep = runCatching { calc.portions(e) }.getOrNull() ?: return@sumOf 0.0
                e.attendees.sumOf { portionGrams(ep, it.personId, catalog) ?: 0.0 }
            }
            return sum.takeIf { it > 0 }
        }

        /**
         * The container [entry] is eaten from by [personId] when it carries
         * batch info: a leftover meal's own container, or for a recipe meal
         * cooked ahead, their first container of it. A meal eaten fresh from
         * the pot has none.
         */
        fun itemFor(entry: PlanEntry, personId: String, inventory: List<InventoryItem>): InventoryItem? {
            val item = Leftovers.containerFor(entry, personId, inventory)
            return item?.takeIf { it.batch != null || it.together != null }
        }

        /**
         * [personId]'s portion of [ep] as a share of the batch in [item]. The
         * whole batch is [BatchInfo.ingredientGrams], or the recipe as written
         * when that wasn't recorded. Null when the portion or the batch can't
         * be measured.
         */
        fun of(ep: EntryPortions, personId: String, item: InventoryItem, catalog: FoodCatalog): BatchShare? {
            if (item.together != null) {
                val servings = ep.portions.firstOrNull { it.attendee.personId == personId }?.attendee?.servings
                    ?: ep.byServings.firstOrNull { it.personId == personId }?.servings ?: 1.0
                return Containers.serving(item, personId, servings)
            }
            val batch = item.batch ?: return null
            val mine = portionGrams(ep, personId, catalog) ?: return null
            val whole = batch.ingredientGrams ?: recipeGrams(ep.recipe, catalog) ?: return null
            val fraction = (mine / whole).coerceIn(0.0, 1.0)
            val left = if (batch.single) (item.quantity?.amount ?: 1.0).coerceIn(0.0, 1.0) else null
            val rest = left != null && fraction >= left - EMPTY
            val shown = if (rest) left!! else fraction
            val grams = batch.grams?.let { roundGrams(it * shown) }
            return BatchShare(
                fraction = shown, percent = roundPercent(shown), grams = grams, estimated = batch.estimated, rest = rest,
                leftPercent = left?.let { roundPercent(it) }, leftGrams = left?.let { l -> batch.grams?.let { roundGrams(it * l) } },
            )
        }

        /**
         * How much of a single container eating [entry] takes: the share of the
         * batch at normal portions (what was cooked), times servings and the
         * balanced [share] of a serving. Null when it can't be told.
         */
        fun eatenFraction(entry: PlanEntry, personId: String, item: InventoryItem, s: Snapshot, catalog: FoodCatalog?, share: Double = 1.0): Double? {
            catalog ?: return null
            val calc = PlanCalculator(s.data.household, { id -> s.library.recipes.firstOrNull { it.id == id } }, catalog)
            val ep = runCatching { calc.portions(entry) }.getOrNull() ?: return null
            val mine = of(ep, personId, item.copy(quantity = Quantity(1.0, MeasureUnit.ITEM)), catalog) ?: return null
            return mine.fraction * Leftovers.containerShare(share)
        }

        /**
         * Recording a weight against [item]: [totalGrams] is the whole batch as
         * cooked, [leftGrams] what's in the container now. Weighing what's left
         * of a single container moves its fraction; weighing the containers of
         * a boxed batch gives each the same share of it.
         */
        fun weighed(item: InventoryItem, totalGrams: Double?, leftGrams: Double?, estimated: Boolean): List<Change> {
            require(item.isLeftover) { "${item.name} isn't a cooked batch; weights go on leftovers" }
            require(totalGrams != null || leftGrams != null) { "give the batch's total weight, what's left, or both" }
            listOf(totalGrams, leftGrams).forEach { g -> require(g == null || g > 0) { "a weight is a number of grams above 0" } }
            item.together?.let { return weighedTogether(item, it, leftGrams, estimated) }
            val old = item.batch ?: BatchInfo()
            val total = totalGrams ?: old.grams
            var next = old.copy(grams = total, estimated = if (totalGrams != null) estimated else old.estimated)
            var out = item
            if (leftGrams != null) {
                if (old.single) {
                    require(total != null) { "give the batch's total weight too, so what's left can be told as a share" }
                    require(leftGrams <= total * 1.05) { "what's left can't weigh more than the whole batch" }
                    out = out.copy(quantity = Quantity(InventoryItem.roundAmount((leftGrams / total).coerceIn(0.0, 1.0)), MeasureUnit.ITEM))
                } else {
                    val n = item.quantity?.amount?.takeIf { it > 0 } ?: 1.0
                    out = out.copy(portionGrams = InventoryItem.roundAmount(leftGrams / n))
                    if (totalGrams == null && old.grams == null) next = next.copy(estimated = estimated)
                }
            }
            return listOf(Change.UpsertInventoryItem(out.copy(batch = next)))
        }

        /** Weighing a shared container: what's in it now, spread over its portions in proportion to what they were. */
        private fun weighedTogether(item: InventoryItem, parts: List<PackedPortion>, leftGrams: Double?, estimated: Boolean): List<Change> {
            require(leftGrams != null) { "weigh what's in the container" }
            val w = Containers.weightsOf(parts)
            val sum = w.sum()
            val scaled = parts.mapIndexed { i, p -> p.copy(grams = InventoryItem.roundAmount(leftGrams * w[i] / sum), estimated = estimated) }
            return listOf(Change.UpsertInventoryItem(Containers.assemble(item, item.id, scaled, item.quantity?.amount ?: scaled.size.toDouble())))
        }
    }
}
