package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.kitchen.Durations
import io.github.wellnoted.batchwise.core.kitchen.DurationSpan
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.steps.Equipment
import io.github.wellnoted.batchwise.core.steps.Phase
import io.github.wellnoted.batchwise.core.steps.StepAnnotation
import io.github.wellnoted.batchwise.core.steps.StepAnnotator
import io.github.wellnoted.batchwise.core.units.Quantity

/**
 * What a step looks like, so Cooking Mode can draw a built-in illustration
 * for it with no network. Chosen by [StepScene.of] from the step's equipment,
 * phase and wording. A step-specific photo ([CookPage.imageRef]) wins over
 * this when one exists.
 */
enum class StepScene { OVEN, PAN, SIMMER, MICROWAVE, BLENDER, AIR_FRYER, SLOW_COOKER, GRILL, TOASTER, FRIDGE, FREEZER, CHOP, MIX, REST, PACK, SERVE, GENERIC;

    companion object {
        private val SIMMER_WORDS = Regex("""simmer|\bboil|poach|steam""", RegexOption.IGNORE_CASE)
        private val CHOP_WORDS = Regex("""\b(chop|dice|slice|mince|grate|peel|cut|trim)""", RegexOption.IGNORE_CASE)
        private val MIX_WORDS = Regex("""\b(mix|whisk|stir|combine|knead|fold|toss|mash|season|rub)""", RegexOption.IGNORE_CASE)
        private val REST_WORDS = Regex("""\b(rest|cool|set aside|stand|marinat|soak|let sit)""", RegexOption.IGNORE_CASE)

        fun of(text: String, a: StepAnnotation): StepScene {
            val eq = a.equipment
            return when {
                a.phase == Phase.SERVE -> SERVE
                a.phase == Phase.PACK -> PACK
                Equipment.AIR_FRYER in eq -> AIR_FRYER
                Equipment.SLOW_COOKER in eq || Equipment.PRESSURE_COOKER in eq -> SLOW_COOKER
                Equipment.OVEN in eq -> OVEN
                Equipment.MICROWAVE in eq -> MICROWAVE
                Equipment.GRILL in eq -> GRILL
                Equipment.STOVETOP in eq -> if (SIMMER_WORDS.containsMatchIn(text)) SIMMER else PAN
                Equipment.TOASTER in eq -> TOASTER
                Equipment.BLENDER in eq -> BLENDER
                Equipment.FREEZER in eq -> FREEZER
                Equipment.FRIDGE in eq -> FRIDGE
                CHOP_WORDS.containsMatchIn(text) -> CHOP
                MIX_WORDS.containsMatchIn(text) -> MIX
                REST_WORDS.containsMatchIn(text) -> REST
                else -> GENERIC
            }
        }
    }
}

/** An ingredient a step mentions, with the amount for this person's portion (or the batch). Null when unmeasured or unknown. */
data class StepIngredient(val ingredient: RecipeIngredient, val quantity: Quantity?)

/** Which of a recipe's ingredients a step mentions. Steps never contain amounts, so this works by name. */
object StepIngredients {
    private val FILLER = setOf(
        "fresh", "large", "small", "medium", "chopped", "diced", "sliced", "minced", "ground", "whole", "raw", "cooked", "frozen", "dried",
        "of", "and", "or", "the", "a", "an", "to", "taste", "for", "plus", "extra", "optional", "boneless", "skinless", "low", "fat", "sodium", "reduced", "unsalted", "salted",
    )

    private fun tokens(s: String): List<String> = Regex("[a-z]+").findAll(s.lowercase()).map { singular(it.value) }.toList()

    private fun singular(w: String): String = when {
        w.length > 4 && w.endsWith("ies") -> w.dropLast(3) + "y"
        w.length > 4 && w.endsWith("oes") -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
        else -> w
    }

    /** Nouns too generic to stand for an ingredient when another ingredient has the same one ("sesame oil" and "olive oil"). */
    private val GENERIC = setOf("sauce", "oil", "cheese", "juice", "stock", "paste")

    /** Words that make an ingredient a spice or herb, for a step that says "add the spices" without naming them. */
    private val SPICES = setOf(
        "cumin", "turmeric", "cayenne", "paprika", "curry", "cinnamon", "nutmeg", "allspice", "cardamom", "masala", "garam", "coriander",
        "fennel", "powder", "chili", "chilli", "seasoning", "oregano", "thyme", "mustard", "saffron", "sumac",
    )
    private val HERBS = setOf("thyme", "oregano", "basil", "parsley", "rosemary", "sage", "cilantro", "dill", "mint", "tarragon", "chive")

    private class Key(val ingredient: RecipeIngredient, val head: List<String>, val tail: List<String>)

    /** The name before the first comma or parenthesis is the ingredient; what follows is prep or purpose ("for the pan and crust") and never names it. */
    private fun key(ing: RecipeIngredient): Key? {
        val cut = ing.name.indexOfFirst { it == ',' || it == '(' }
        val head = tokens(if (cut > 0) ing.name.substring(0, cut) else ing.name).filter { it !in FILLER }
        if (head.isEmpty()) return null
        val tail = if (cut > 0) tokens(ing.name.substring(cut)).filter { it !in FILLER && it !in head } else emptyList()
        return Key(ing, head, tail)
    }

    /**
     * The ingredients [text] mentions. A name's head (before any comma or
     * parenthesis) matches when every distinctive word is there, or when its
     * last word is ("flour" for "chickpea flour") unless a sibling with that
     * last word is named in full. A generic last word ("sauce") only counts
     * alone when no other ingredient ends the same way; its modifier
     * ("marinara") counts instead, unless that word is another ingredient's
     * noun ("olive" in "olives" is not "olive oil"), and the other way round
     * a noun already used as a modifier of a full match ("olive oil") isn't taken for its own ingredient ("olives"). Lines with the same
     * head ("olive oil, for the dough" / "olive oil, for the pan") are told
     * apart by the words of their purpose when the step uses them.
     */
    fun mentioned(text: String, ingredients: List<RecipeIngredient>): List<RecipeIngredient> {
        val words = tokens(text).toSet()
        val keyed = ingredients.mapNotNull { key(it) }
        val full = keyed.filter { k -> k.head.all { it in words } }
        val fullNouns = full.map { it.head.last() }.toSet()
        val usedAsModifier = full.flatMap { it.head.dropLast(1) }.toSet()
        val partial = keyed.filter { k ->
            if (k in full) return@filter false
            val noun = k.head.last()
            // Another ingredient with the word anywhere in its name ("cooking oil spray" for "olive oil"), not only at its end.
            val sharesNoun = keyed.any { o -> o !== k && noun in o.head }
            val byNoun = noun in words && noun !in fullNouns && noun !in usedAsModifier && (noun !in GENERIC || !sharesNoun)
            // A modifier names it only when no other ingredient uses the word ("marinara"; but "chicken" is also the thigh).
            val byModifier = noun in GENERIC && k.head.dropLast(1).any { it in words && keyed.none { o -> o !== k && it in o.head } }
            byNoun || byModifier
        }
        // "the spices": every spice in the recipe, though none is named.
        val group = keyed.filter { k -> (("spice" in words && k.head.any { it in SPICES }) || ("herb" in words && k.head.any { it in HERBS })) && k !in full && k !in partial }
        val picked = (full + partial + group).groupBy { it.head }.flatMap { (_, group) ->
            val best = group.maxOf { k -> k.tail.count { it in words } }
            if (best > 0) group.filter { k -> k.tail.count { it in words } == best } else group
        }.map { it.ingredient }.toSet()
        return ingredients.filter { it in picked }
    }
}

/**
 * One page of Cooking Mode: a step, where it sits on the timeline, and what
 * it uses.
 */
data class CookPage(
    val recipeId: String,
    val recipeTitle: String,
    /** The step's place in its own recipe. */
    val stepIndex: Int,
    val stepCount: Int,
    val text: String,
    val annotation: StepAnnotation,
    /** How long the step takes on the timeline; 0 for steps that aren't on it (day before, overnight, at serving). */
    val minutes: Int,
    val startMinute: Int,
    val endMinute: Int,
    /** "Day before", "Overnight" or "At serving" for steps outside the timeline. */
    val lead: String?,
    val scene: StepScene,
    val ingredients: List<StepIngredient>,
    /** A step-specific picture (a path or URL) when there is one. Always null for now: see [CookingPlan.build]. */
    val imageRef: String? = null,
    /** Something to tell the cook now that the step's text doesn't: preheat the double oven, or put this in after the other dish has cooked a while. */
    val note: String? = null,
) {
    val id: String get() = "$recipeId/$stepIndex"
    val handsFree: Boolean get() = annotation.passive
    val onTimeline: Boolean get() = lead == null

    /** The times written in the step, for timer buttons. */
    val durations: List<DurationSpan> get() = Durations.find(text)
}

enum class SegmentState { DONE, CURRENT, TODO }

/** One segment of the timeline bar. [weight] is its share of the bar. */
data class TimelineSegment(val pageIndex: Int, val recipeId: String, val state: SegmentState, val weight: Float, val handsFree: Boolean, val timed: Boolean)

/**
 * The pages and timeline of a cooking run: one recipe, or the interleaved
 * schedule of a prep session. Pure data, so it is tested without a phone.
 */
class CookingPlan(val pages: List<CookPage>, val recipes: List<Pair<String, String>>, val totalMinutes: Int) {
    val size: Int get() = pages.size

    fun next(page: Int): CookPage? = pages.getOrNull(page + 1)

    /** Minutes of the timeline that have passed once page [page] begins. */
    fun elapsedMinutes(page: Int): Int = pages.getOrNull(page)?.startMinute ?: totalMinutes

    fun remainingMinutes(page: Int): Int = (totalMinutes - elapsedMinutes(page)).coerceAtLeast(0)

    /**
     * The bar's segments with [current] highlighted and the pages before it
     * (and any in [done]) filled. A segment's width follows its minutes,
     * with a floor so a short step stays tappable.
     */
    fun segments(current: Int, done: Set<Int> = emptySet()): List<TimelineSegment> {
        val raw = pages.map { it.minutes.coerceAtLeast(1) }
        val floor = (raw.sum() / pages.size.coerceAtLeast(1) / 3f).coerceAtLeast(1f)
        return pages.mapIndexed { i, p ->
            TimelineSegment(
                i, p.recipeId,
                when { i == current -> SegmentState.CURRENT; i < current || i in done -> SegmentState.DONE; else -> SegmentState.TODO },
                maxOf(raw[i].toFloat(), floor), p.handsFree, p.durations.isNotEmpty() || p.annotation.minMinutes != null,
            )
        }
    }

    /** Where to resume after leaving mid-cook: the saved page, kept inside the plan. */
    fun clamp(page: Int): Int = page.coerceIn(0, (pages.size - 1).coerceAtLeast(0))

    companion object {
        private fun minutesOf(a: StepAnnotation, default: Int): Int =
            (((a.minMinutes ?: default) + (a.maxMinutes ?: a.minMinutes ?: default)) / 2).coerceAtLeast(1)

        private fun annotationOf(step: io.github.wellnoted.batchwise.core.recipe.Step) = StepAnnotator.effective(step.annotation, step.text)

        /**
         * One recipe, every step in the order written. Steps are one after
         * another here (no interleaving), and overnight or serve-time steps sit
         * off the timeline. [amount] gives an ingredient's quantity for the
         * person's portion; the default is the recipe as written.
         * [stepImage] is the hook for a per-step picture: it is asked for each
         * step and its answer becomes [CookPage.imageRef]. Nothing supplies
         * one yet, so every page falls back to the recipe photo and a built-in
         * [StepScene].
         */
        fun forRecipe(
            recipe: Recipe,
            amount: (RecipeIngredient) -> Quantity? = { i -> i.quantity?.let { q -> i.unit?.let { Quantity(q, it) } } },
            stepImage: (recipeId: String, stepIndex: Int) -> String? = { _, _ -> null },
            defaultStepMinutes: Int = 5,
        ): CookingPlan {
            var t = 0
            val pages = recipe.steps.mapIndexed { i, step ->
                val a = annotationOf(step)
                val minutes = minutesOf(a, defaultStepMinutes)
                val lead = when {
                    a.phase == Phase.SERVE -> "At serving"
                    minutes >= 480 -> "Overnight"
                    else -> null
                }
                val on = lead == null
                val page = CookPage(
                    recipe.id, recipe.title, i, recipe.steps.size, step.text, a, if (on) minutes else 0, t, if (on) t + minutes else t, lead,
                    StepScene.of(step.text, a), StepIngredients.mentioned(step.text, recipe.ingredients).map { StepIngredient(it, amount(it)) },
                    stepImage(recipe.id, i),
                )
                if (on) t += minutes
                page
            }
            return CookingPlan(pages, listOf(recipe.id to recipe.title), t)
        }

        /**
         * A prep session: the day-before steps first, then the interleaved
         * schedule in start order (the order the cook does them), then the
         * overnight steps that carry on afterwards. Each page's time is its
         * place on the shared timeline, so two recipes' steps that run at once
         * show the same elapsed time. [amount] gives an ingredient's quantity
         * for the whole batch, as the session's gather list does.
         */
        fun forSession(
            session: PrepSession,
            amount: (recipeId: String, RecipeIngredient) -> Quantity? = { _, _ -> null },
            stepImage: (recipeId: String, stepIndex: Int) -> String? = { _, _ -> null },
        ): CookingPlan {
            val byId = session.recipes.associate { it.recipe.id to it.recipe }
            val counts = byId.mapValues { it.value.steps.size }
            fun page(task: CookTask, minutes: Int, start: Int, end: Int, lead: String?, note: String? = null): CookPage {
                val r = byId.getValue(task.recipeId)
                return CookPage(
                    task.recipeId, task.recipeTitle, task.stepIndex, counts.getValue(task.recipeId), task.text, task.annotation, minutes, start, end, lead,
                    StepScene.of(task.text, task.annotation),
                    StepIngredients.mentioned(task.text, r.ingredients).map { StepIngredient(it, amount(task.recipeId, it)) },
                    stepImage(task.recipeId, task.stepIndex), note,
                )
            }
            val s = session.schedule
            val pages = s.dayBefore.map { page(it, 0, 0, 0, "Day before") } +
                s.tasks.map { page(it.task, it.end - it.start, it.start, it.end, null, it.note) } +
                s.overnightAfter.map { page(it, 0, s.totalMinutes, s.totalMinutes, "Overnight") }
            return CookingPlan(pages, session.recipes.map { it.recipe.id to it.recipe.title }, s.totalMinutes)
        }
    }
}
