package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.steps.Equipment
import io.github.wellnoted.batchwise.core.steps.Phase
import io.github.wellnoted.batchwise.core.steps.StepAnnotation
import io.github.wellnoted.batchwise.core.steps.StepAnnotator
import kotlinx.serialization.Serializable

@Serializable
data class KitchenSetup(
    /** People cooking at once. Each active task needs one. */
    val cooks: Int = 1,
    val ovens: Int = 1,
    /** Dishes that fit in one oven at the same temperature. */
    val ovenSlots: Int = 2,
    val burners: Int = 4,
    val microwaves: Int = 1,
    /** Minutes of hands-on time to start a passive task (load the oven, set the timer). */
    val passiveSetupMinutes: Int = 2,
    /** The duration assumed for a step with no stated time. */
    val defaultStepMinutes: Int = 5,
    /** Treat fridge/overnight steps as done in advance and drop them from the timeline. */
    val excludeOvernight: Boolean = true,
)

data class CookTask(
    val recipeId: String,
    val recipeTitle: String,
    val stepIndex: Int,
    val text: String,
    val annotation: StepAnnotation,
    val minutes: Int,
    /** Part of the recipe's leading prep, which the UI groups as mise en place across recipes. */
    val miseEnPlace: Boolean,
)

data class ScheduledTask(val task: CookTask, val start: Int, val end: Int, val handsOnUntil: Int)

data class CookSchedule(
    val tasks: List<ScheduledTask>,
    val totalMinutes: Int,
    /** Steps left out of the timeline: serve-time steps and anything overnight. */
    val excluded: List<CookTask>,
) {
    /** How long cooking the scheduled steps one after another would take. Compare with [totalMinutes]. */
    val sequentialMinutes: Int get() = tasks.sumOf { it.task.minutes }

    /** Serve-time steps (reheat, garnish): they belong to the meal, not the session. */
    val atServing: List<CookTask> get() = excluded.filter { it.annotation.phase == Phase.SERVE }

    /**
     * Overnight steps that come before anything on the timeline for their
     * recipe, like marinating overnight: they're started the day before.
     */
    val dayBefore: List<CookTask> get() = excluded.filter { t -> t.annotation.phase != Phase.SERVE && t.stepIndex < firstScheduled(t.recipeId) }

    /** Overnight steps after a recipe's cooking has begun, like chilling until set: left going after the session. */
    val overnightAfter: List<CookTask> get() = excluded.filter { t -> t.annotation.phase != Phase.SERVE && t.stepIndex >= firstScheduled(t.recipeId) }

    private fun firstScheduled(recipeId: String) = tasks.filter { it.task.recipeId == recipeId }.minOfOrNull { it.task.stepIndex } ?: Int.MAX_VALUE
}

/**
 * Interleaves the steps of several recipes into one cook session.
 *
 * Each recipe's steps stay in their written order. A greedy list scheduler
 * jumps from event to event. At each point, ready tasks start when a cook
 * and the equipment are free, and the recipe with the longest remaining chain
 * goes first. So slow oven work begins early, and active work (including
 * other recipes' prep) fills the gaps while it runs.
 */
object CookScheduler {

    /** Recipes that are ready to eat ([PrepStyle.READY_TO_EAT]) have nothing to cook, so none of their steps are scheduled or listed. */
    fun schedule(recipes: List<Recipe>, kitchen: KitchenSetup = KitchenSetup()): CookSchedule {
        val excluded = mutableListOf<CookTask>()
        val chains = recipes.filter { it.prep != PrepStyle.READY_TO_EAT }.map { r ->
            var seenCook = false
            r.steps.mapIndexedNotNull { i, step ->
                val a = step.annotation?.let { StepAnnotator.withImplied(it, step.text) } ?: StepAnnotator.annotate(step.text)
                val minutes = (((a.minMinutes ?: kitchen.defaultStepMinutes) + (a.maxMinutes ?: a.minMinutes ?: kitchen.defaultStepMinutes)) / 2)
                    .coerceAtLeast(1)
                // Leading hands-on prep, before the recipe's first cooking step. The UI groups these as mise en place.
                val miseEnPlace = !seenCook && a.phase == Phase.PREP && !a.passive
                if (a.phase != Phase.PREP || a.passive) seenCook = true
                val task = CookTask(r.id, r.title, i, step.text, a, minutes, miseEnPlace)
                if (a.phase == Phase.SERVE || (kitchen.excludeOvernight && minutes >= 480)) {
                    excluded += task; null
                } else task
            }
        }

        val cookBusy = IntArray(kitchen.cooks)
        val scheduled = mutableListOf<ScheduledTask>()
        val running = mutableListOf<ScheduledTask>()
        val next = IntArray(chains.size) // index of the next unscheduled task in each chain
        val chainFreeAt = IntArray(chains.size)
        // Critical path: the remaining minutes from each task to the end of its chain.
        val remaining = chains.map { c -> c.indices.map { i -> c.drop(i).sumOf { it.minutes } } }

        fun ovensNeeded(temps: List<Int?>): Int {
            val slots = kitchen.ovenSlots
            val byTemp = temps.filterNotNull().groupingBy { it }.eachCount().values
            val ovens = byTemp.sumOf { (it + slots - 1) / slots }
            // A dish with no stated temperature fits any spare slot.
            val spare = ovens * slots - byTemp.sum()
            val loose = (temps.count { it == null } - spare).coerceAtLeast(0)
            return ovens + (loose + slots - 1) / slots
        }

        fun equipmentFree(a: StepAnnotation, at: Int, until: Int): Boolean {
            val overlapping = running.filter { it.start < until && at < it.end }
            fun using(e: Equipment) = overlapping.filter { e in it.task.annotation.equipment }
            if (Equipment.OVEN in a.equipment &&
                ovensNeeded(using(Equipment.OVEN).map { it.task.annotation.tempF } + a.tempF) > kitchen.ovens
            ) return false
            if (Equipment.STOVETOP in a.equipment && using(Equipment.STOVETOP).size >= kitchen.burners) return false
            if (Equipment.MICROWAVE in a.equipment && using(Equipment.MICROWAVE).size >= kitchen.microwaves) return false
            return true
        }

        val total = chains.sumOf { it.size }
        var t = 0
        var guard = 0
        while (scheduled.size < total) {
            check(guard++ < 100_000) { "scheduler did not converge" }
            val ready = chains.indices.filter { next[it] < chains[it].size && chainFreeAt[it] <= t }
                .sortedByDescending { remaining[it][next[it]] }
            for (ci in ready) {
                val task = chains[ci][next[ci]]
                val cook = cookBusy.indices.firstOrNull { cookBusy[it] <= t } ?: break
                if (!equipmentFree(task.annotation, t, t + task.minutes)) continue
                val handsOn = if (task.annotation.passive) minOf(kitchen.passiveSetupMinutes, task.minutes) else task.minutes
                val s = ScheduledTask(task, t, t + task.minutes, t + handsOn)
                cookBusy[cook] = t + handsOn
                scheduled += s
                running += s
                chainFreeAt[ci] = s.end
                next[ci]++
            }
            // Jump to the next moment something can change.
            t = (cookBusy.asList() + chainFreeAt.asList() + running.map { it.end }).filter { it > t }.minOrNull() ?: (t + 1)
            running.removeAll { it.end <= t }
        }

        val end = scheduled.maxOfOrNull { it.end } ?: 0
        return CookSchedule(scheduled.sortedWith(compareBy({ it.start }, { it.task.recipeTitle })), end, excluded)
    }
}
