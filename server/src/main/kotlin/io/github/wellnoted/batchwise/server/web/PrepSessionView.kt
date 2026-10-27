package io.github.wellnoted.batchwise.server.web

import io.github.wellnoted.batchwise.core.cooking.PrepSession
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.Serializable

/** A prep session for agents: gather, prep by food, one timeline and the steps that happen at other times. */
@Serializable
data class PrepSessionView(
    val recipes: List<Recipe>,
    val gather: List<GatherLine>,
    val prep: List<PrepGroup>,
    val timeline: List<Task>,
    /** Overnight steps that come before a recipe's cooking (marinating): started the day before. */
    val dayBefore: List<LaterStep>,
    /** Overnight steps after a recipe's cooking has begun (chilling until set): left going after the session. */
    val overnightAfter: List<LaterStep>,
    /** Reheating, plating or garnishing: done when each meal is eaten, not in the session. */
    val atServing: List<LaterStep>,
    val totalMinutes: Int,
    /** How long the same steps take one recipe at a time. */
    val sequentialMinutes: Int,
    val notes: List<String>,
) {
    @Serializable
    data class Recipe(
        val id: String,
        val title: String,
        val days: List<String>,
        /** Each ingredient scaled to everyone's portions, e.g. "800 g Chicken breast, cubed". */
        val ingredients: List<String>,
        val shares: List<Share>,
        /** True when shares go by calorie targets because the recipe can't be portioned. */
        val sharesByTarget: Boolean,
    )

    /** A person's containers and each one's weight (kcal), for splitting the cooked batch. */
    @Serializable
    data class Share(val personId: String, val containers: Int, val kcalEach: Double)

    @Serializable
    data class GatherLine(val name: String, val foodId: String? = null, val amount: String? = null, val section: String, val pantryCheck: Boolean)

    @Serializable
    data class PrepGroup(val food: String, val uses: List<PrepUse>)

    @Serializable
    data class PrepUse(val recipe: String, val prep: String, val amount: String? = null)

    @Serializable
    data class Task(
        val start: Int,
        val end: Int,
        /** Hands are busy until this minute; after it the step runs on its own. */
        val handsOnUntil: Int,
        val recipeId: String,
        val recipe: String,
        val step: Int,
        val text: String,
        val passive: Boolean,
        /** Part of the recipe's leading prep (mise en place). */
        val prep: Boolean,
    )

    @Serializable
    data class LaterStep(val recipe: String, val step: Int, val text: String)

    companion object {
        private fun amount(q: Quantity?) = q?.let(AmountFormat::format)

        fun of(s: PrepSession) = PrepSessionView(
            recipes = s.recipes.map { r ->
                Recipe(
                    r.recipe.id, r.recipe.title, r.entries.map { it.date }.distinct(),
                    r.lines.map { l -> listOfNotNull(amount(l.quantity), l.name).joinToString(" ") + (l.prep?.let { ", $it" } ?: "") },
                    r.shares.map { Share(it.personId, it.containers, kotlin.math.round(it.weight)) },
                    r.sharesByTarget,
                )
            },
            gather = s.gather.map { GatherLine(it.name, it.foodId, amount(it.needed), it.section, it.pantryCheck) },
            prep = s.prep.map { g -> PrepGroup(g.name, g.uses.map { PrepUse(it.recipeTitle, it.prep, amount(it.quantity)) }) },
            timeline = s.schedule.tasks.map { t ->
                Task(t.start, t.end, t.handsOnUntil, t.task.recipeId, t.task.recipeTitle, t.task.stepIndex + 1, t.task.text, t.task.annotation.passive, t.task.miseEnPlace)
            },
            dayBefore = s.schedule.dayBefore.map { LaterStep(it.recipeTitle, it.stepIndex + 1, it.text) },
            overnightAfter = s.schedule.overnightAfter.map { LaterStep(it.recipeTitle, it.stepIndex + 1, it.text) },
            atServing = s.schedule.atServing.map { LaterStep(it.recipeTitle, it.stepIndex + 1, it.text) },
            totalMinutes = s.schedule.totalMinutes,
            sequentialMinutes = s.schedule.sequentialMinutes,
            notes = s.notes,
        )
    }
}
