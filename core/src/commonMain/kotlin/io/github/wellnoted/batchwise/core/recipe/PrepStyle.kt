package io.github.wellnoted.batchwise.core.recipe

import kotlinx.serialization.Serializable

/**
 * How a recipe is made: [BULK] is cooked once and eaten over several days
 * (cooked ahead in a prep session, later days boxed as containers). [FRESH]
 * is made each time it's eaten and never ahead, like a fried egg on toast:
 * each day it's planned is its own cook.
 */
@Serializable
enum class PrepStyle {
    BULK,
    FRESH;

    /** "Prepped in bulk" or "Made fresh", for a screen. */
    val label: String get() = when (this) {
        BULK -> "Prepped in bulk"
        FRESH -> "Made fresh"
    }

    companion object {
        /** "bulk" or "fresh", in any case. Null for anything else. */
        fun parse(s: String): PrepStyle? = when (s.trim().lowercase()) {
            "bulk" -> BULK
            "fresh" -> FRESH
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
         * A suggestion from the title, never applied on its own: egg dishes
         * made to order, toast, sandwiches and dressed salads lean [FRESH];
         * stews, curries, grains and roasts lean [BULK], and so does anything
         * else, since batch cooking is what BatchWise plans for.
         */
        fun guess(recipe: Recipe): PrepStyle = guess(recipe.title)

        fun guess(title: String): PrepStyle = when {
            MADE_TO_ORDER.containsMatchIn(title) -> FRESH
            KEEPS.containsMatchIn(title) -> BULK
            WILTS.containsMatchIn(title) -> FRESH
            else -> BULK
        }
    }
}
