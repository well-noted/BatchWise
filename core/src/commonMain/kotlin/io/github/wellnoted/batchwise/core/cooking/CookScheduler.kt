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
    /** Ovens (a double oven is 2). A household setting. */
    val ovens: Int = 1,
    /** Dishes that fit in one oven at the same temperature. */
    val ovenSlots: Int = 2,
    /** Large burners: how many pans can be on the stovetop at once. A household setting. */
    val burners: Int = 4,
    val microwaves: Int = 1,
    /** Instant Pots (electric pressure cookers) there are to use. */
    val instantPots: Int = 1,
    /** The two ovens are one double oven, which the plan says by name. */
    val doubleOven: Boolean = false,
    /** Cook dried beans and lentils in the Instant Pot, whatever the recipe says. Only with an Instant Pot to cook in. */
    val instantPotBeans: Boolean = false,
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
    /** Something to tell the cook that the step's text doesn't: this step was moved to the Instant Pot, with its times. */
    val note: String? = null,
)

/**
 * A step placed on the timeline. [note] is something to tell the cook at that moment that the step's own text
 * doesn't say: which oven to preheat, or when to put a second dish in so both finish together.
 */
data class ScheduledTask(val task: CookTask, val start: Int, val end: Int, val handsOnUntil: Int, val note: String? = null)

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
    fun schedule(recipes: List<Recipe>, kitchen: KitchenSetup = KitchenSetup(), order: List<String> = emptyList()): CookSchedule {
        // The cook's own order (see [PlanOrder]) wins over the longest-chain-first default wherever steps could start together.
        val rank = order.withIndex().associate { (i, k) -> k to i }
        val excluded = mutableListOf<CookTask>()
        val chains = recipes.filter { it.prep != PrepStyle.READY_TO_EAT }.map { r ->
            var seenCook = false
            r.steps.mapIndexedNotNull { i, step ->
                var a = StepAnnotator.effective(step.annotation, step.text)
                var potNote: String? = null
                // Dried beans and lentils go in the Instant Pot when the household always does that: a hands-free pressure cook.
                val legume = if (kitchen.instantPotBeans && kitchen.instantPots > 0) CookingReference.dryLegumeStep(step.text) else null
                if (legume != null) {
                    val total = legume.pressureMinutes!! + legume.releaseMinutes + POT_COMES_UP_MINUTES
                    a = a.copy(minMinutes = total, maxMinutes = total, passive = true, equipment = setOf(Equipment.PRESSURE_COOKER), phase = Phase.COOK)
                    potNote = "In the Instant Pot: ${legume.label} on high pressure for ${legume.pressureMinutes} min, then ${legume.releaseMinutes} min natural release (about $POT_COMES_UP_MINUTES min first to come up to pressure)."
                }
                val minutes = (((a.minMinutes ?: kitchen.defaultStepMinutes) + (a.maxMinutes ?: a.minMinutes ?: kitchen.defaultStepMinutes)) / 2)
                    .coerceAtLeast(1)
                // Leading hands-on prep, before the recipe's first cooking step. The UI groups these as mise en place.
                val miseEnPlace = !seenCook && a.phase == Phase.PREP && !a.passive
                if (a.phase != Phase.PREP || a.passive) seenCook = true
                val task = CookTask(r.id, r.title, i, step.text, a, minutes, miseEnPlace, potNote)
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
        fun bakes(t: CookTask) = Equipment.OVEN in t.annotation.equipment && t.annotation.tempF != null && !PREHEAT.containsMatchIn(t.text)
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
            if (Equipment.PRESSURE_COOKER in a.equipment && using(Equipment.PRESSURE_COOKER).size >= kitchen.instantPots.coerceAtLeast(1)) return false
            return true
        }

        val total = chains.sumOf { it.size }
        var t = 0
        var guard = 0
        while (scheduled.size < total) {
            check(guard++ < 100_000) { "scheduler did not converge" }
            val ready = chains.indices.filter { next[it] < chains[it].size && chainFreeAt[it] <= t }
                .sortedWith(compareBy<Int> { rank[PlanOrder.key(chains[it][next[it]])] ?: Int.MAX_VALUE }.thenByDescending { remaining[it][next[it]] })
            for (ci in ready) {
                val task = chains[ci][next[ci]]
                val cook = cookBusy.indices.firstOrNull { cookBusy[it] <= t } ?: break
                // Dishes at one temperature finish together: a shorter one waits until the longer has cooked long enough.
                if (bakes(task)) {
                    val finish = running.filter { bakes(it.task) && it.task.annotation.tempF == task.annotation.tempF && it.end > t }.maxOfOrNull { it.end }
                    if (finish != null && finish - task.minutes > t) { chainFreeAt[ci] = finish - task.minutes; continue }
                }
                if (!equipmentFree(task.annotation, t, t + task.minutes)) continue
                val handsOn = if (task.annotation.passive) minOf(kitchen.passiveSetupMinutes, task.minutes) else task.minutes
                val s = ScheduledTask(task, t, t + task.minutes, t + handsOn, task.note)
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
        return CookSchedule(withOvenNotes(scheduled, kitchen).sortedWith(compareBy({ it.start }, { rank[PlanOrder.key(it.task)] ?: Int.MAX_VALUE }, { it.task.recipeTitle })), end, excluded)
    }

    /** Minutes an Instant Pot takes to come up to pressure once filled and sealed. */
    const val POT_COMES_UP_MINUTES = 10

    private val PREHEAT = Regex("""pre-?heat""", RegexOption.IGNORE_CASE)

    /**
     * Tells the cook about oven dishes that share a temperature: the first says to preheat (the double oven, when the household
     * has one), and each later one says when to go in, so they come out together. Dishes whose times overlap are one group.
     */
    private fun withOvenNotes(tasks: List<ScheduledTask>, kitchen: KitchenSetup): List<ScheduledTask> {
        val notes = HashMap<ScheduledTask, String>()
        val bakes = tasks.filter { Equipment.OVEN in it.task.annotation.equipment && it.task.annotation.tempF != null && !PREHEAT.containsMatchIn(it.task.text) }
        for ((temp, same) in bakes.groupBy { it.task.annotation.tempF!! }) {
            val groups = mutableListOf<MutableList<ScheduledTask>>()
            for (b in same.sortedBy { it.start }) {
                val g = groups.firstOrNull { grp -> grp.any { it.end > b.start } }
                if (g != null) g += b else groups += mutableListOf(b)
            }
            for (g in groups.filter { it.size >= 2 }) {
                val first = g.first()
                val oven = if (kitchen.doubleOven) "double oven" else if (kitchen.ovens >= 2) "ovens" else "oven"
                notes[first] = "Preheat the $oven to $temp°F: ${g.size} dishes go in at this temperature."
                for (later in g.drop(1)) {
                    val wait = later.start - first.start
                    val head = "Put this in the $oven" + if (wait > 0) " now, $wait min after ${first.task.recipeTitle} went in" else " with ${first.task.recipeTitle}"
                    notes[later] = "$head, so they finish together. Leave that timer running."
                }
            }
        }
        return tasks.map { t -> notes[t]?.let { t.copy(note = it) } ?: t }
    }
}
