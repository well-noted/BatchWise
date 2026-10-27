package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.steps.Phase
import io.github.wellnoted.batchwise.core.steps.StepAnnotator
import kotlinx.serialization.Serializable

/**
 * How a recipe is made: [BULK] is cooked once and eaten over several days
 * (cooked ahead in a prep session, later days boxed as containers). [FRESH]
 * is made each time it's eaten and never ahead, like a fried egg on toast:
 * each day it's planned is its own cook. [READY_TO_EAT] has nothing to cook
 * or prepare at all, like kimchi eaten from the jar: it's never in a prep
 * session, thawed or boxed, and comes out of the inventory when it's eaten.
 */
@Serializable
enum class PrepStyle {
    BULK,
    FRESH,
    READY_TO_EAT;

    /** "Prepped in bulk", "Made fresh" or "Ready to eat, no prep", for a screen. */
    val label: String get() = when (this) {
        BULK -> "Prepped in bulk"
        FRESH -> "Made fresh"
        READY_TO_EAT -> "Ready to eat, no prep"
    }

    /** Made when it's eaten rather than ahead: [FRESH] or [READY_TO_EAT]. Never batched over days or boxed. */
    val onTheDay: Boolean get() = this != BULK

    /** The word tools use: bulk, fresh or ready_to_eat. */
    val key: String get() = name.lowercase()

    companion object {
        /** "bulk", "fresh" or "ready_to_eat" (also "ready to eat", "ready-to-eat", "ready"), in any case. Null for anything else. */
        fun parse(s: String): PrepStyle? = when (s.trim().lowercase().replace(Regex("""[\s-]+"""), "_")) {
            "bulk" -> BULK
            "fresh" -> FRESH
            "ready_to_eat", "ready" -> READY_TO_EAT
            else -> null
        }

        private fun words(vararg w: String) = Regex("""\b(${w.joinToString("|")})\b""", RegexOption.IGNORE_CASE)

        /** Dishes put together when they're eaten, whatever's in them. */
        private val MADE_TO_ORDER = words(
            "fried eggs?", "poached eggs?", "scrambled eggs?", "eggs? benedict", "sunny side up", "over easy", "omelett?es?", "frittata",
            "toast", "toasties?", "sandwich(es)?", "subs?", "paninis?", "blt", "wraps?", "quesadillas?", "pancakes?", "waffles?", "crepes?",
        )

        /** Dishes that keep and reheat well, so they're worth cooking in bulk. */
        private val KEEPS = words(
            "stews?", "curry", "curries", "chil[ei]", "soups?", "casseroles?", "braised?", "lasagnas?", "lasagnes?", "bakes?", "ragu",
            "dal", "dhal", "rice", "quinoa", "barley", "farro", "bulgur", "couscous", "grains?", "lentils?", "beans", "roast(ed)?", "roasts",
            "pulled", "meatballs", "overnight oats", "tagine", "goulash", "bolognese",
        )

        /** Dressed salads wilt, unless they're made of grains, beans or pasta (caught above). */
        private val WILTS = words("salads?", "slaw")

        /**
         * A suggestion, never applied on its own. One food with nothing done to
         * it (no prep note, no step that heats or takes time) leans
         * [READY_TO_EAT]. Otherwise it goes by the title: egg dishes made to
         * order, toast, sandwiches and dressed salads lean [FRESH]; stews,
         * curries, grains and roasts lean [BULK], and so does anything else,
         * since batch cooking is what BatchWise plans for.
         *
         * A recipe with no steps isn't ready to eat on that alone: imported
         * outlines have no steps yet and still get cooked.
         */
        fun guess(recipe: Recipe): PrepStyle = if (straightFromThePack(recipe)) READY_TO_EAT else guess(recipe.title)

        private fun straightFromThePack(r: Recipe): Boolean {
            val only = r.ingredients.singleOrNull() ?: return false
            if (!only.prep.isNullOrBlank()) return false
            return r.steps.all { st ->
                val a = st.annotation ?: StepAnnotator.annotate(st.text)
                a.equipment.none { it in StepAnnotator.HEAT } && a.minMinutes == null && a.phase != Phase.PACK
            }
        }

        fun guess(title: String): PrepStyle = when {
            MADE_TO_ORDER.containsMatchIn(title) -> FRESH
            KEEPS.containsMatchIn(title) -> BULK
            WILTS.containsMatchIn(title) -> FRESH
            else -> BULK
        }
    }
}
