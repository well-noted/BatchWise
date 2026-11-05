package io.github.wellnoted.batchwise.core.cooking

/**
 * The cook's say over the order steps come at them in a prep session. An order is a list of step keys
 * ([key]); the scheduler starts a step earlier in the list before a later one whenever both could start,
 * and still honours what can't change: a recipe's steps in the order written, the cooks, ovens and burners.
 * A timer keeps running while other steps happen, because moving a step never changes its length.
 */
object PlanOrder {
    fun key(t: CookTask) = key(t.recipeId, t.stepIndex)
    fun key(recipeId: String, stepIndex: Int) = "$recipeId/$stepIndex"

    private fun stepOf(key: String) = key.substringAfterLast('/').toIntOrNull() ?: 0
    private fun recipeOf(key: String) = key.substringBeforeLast('/')

    /**
     * [keys] with the step at [from] dragged to [to], then repaired so each recipe's steps are still in written order:
     * a step can't be dragged above one it needs done first (it stays after it), nor below one that needs it.
     * The slots a recipe's steps took are kept and refilled in step order, so the move lands as near as it can.
     */
    fun move(keys: List<String>, from: Int, to: Int): List<String> {
        if (from !in keys.indices) return keys
        val moved = keys.toMutableList().also { it.add(to.coerceIn(0, keys.lastIndex), it.removeAt(from)) }
        return repaired(moved)
    }

    /** Each recipe's keys sorted into step order within the slots they occupy. */
    fun repaired(keys: List<String>): List<String> {
        val out = keys.toMutableList()
        keys.indices.groupBy { recipeOf(keys[it]) }.values.forEach { slots ->
            val sorted = slots.map { keys[it] }.sortedBy(::stepOf)
            slots.forEachIndexed { n, slot -> out[slot] = sorted[n] }
        }
        return out
    }

    /** A saved order matched to the steps there are now: steps it doesn't know follow in their scheduled place, steps that are gone drop out. */
    fun reconcile(saved: List<String>, current: List<String>): List<String> {
        val known = saved.filter { it in current }.toSet()
        val kept = saved.filter { it in known }
        if (kept.isEmpty()) return emptyList()
        return repaired(kept + current.filter { it !in known })
    }
}
