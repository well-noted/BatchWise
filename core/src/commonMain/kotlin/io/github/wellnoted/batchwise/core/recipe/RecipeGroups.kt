package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.importing.appexport.DietVariantGrouper
import io.github.wellnoted.batchwise.core.importing.appexport.VariantKind
import io.github.wellnoted.batchwise.core.state.Change

/** What grouping needs to know about a recipe. [Recipe] is one; a phone's list row can be another. */
interface RecipeRef {
    val id: String
    val title: String
    val parentId: String?
    val tags: Set<String>

    /** A link to the original kept outside the recipe, e.g. by an importer. */
    val variantOf: String? get() = null
}

/** One dish and its versions: recipes with the same title, plus forks and variations of them. */
class RecipeGroup<T : RecipeRef>(val canonical: T, val members: List<T>) {
    val size get() = members.size
    val others get() = members.filter { it.id != canonical.id }

    /** Set on any version (the original first), else null. */
    val categorySet: MealCategory? get() = members.firstNotNullOfOrNull { MealCategory.tagged(it.tags) }

    /** [categorySet], or a guess from the original's title. */
    val category: MealCategory get() = categorySet ?: MealCategory.guess(canonical.title)
}

/**
 * Groups a library so each dish shows once. Another meal-prep app ships every diet and
 * size version of a recipe as its own record with the same title; a variation
 * made in BatchWise links to its original through [Recipe.parentId] and may
 * have its own title.
 */
object RecipeGroups {
    /** A variation's short name, e.g. "variant:Dairy-free". */
    const val VARIANT_TAG = "variant:"

    fun <T : RecipeRef> of(recipes: List<T>): List<RecipeGroup<T>> {
        val ids = recipes.associateBy { it.id }
        val parent = HashMap<String, String>()
        fun find(x: String): String {
            var r = x
            while (parent[r] != null && parent[r] != r) r = parent[r]!!
            var c = x
            while (c != r) { val n = parent[c]!!; parent[c] = r; c = n }
            return r
        }
        fun union(a: String, b: String) { val ra = find(a); val rb = find(b); if (ra != rb) parent[ra] = rb }
        recipes.forEach { parent[it.id] = it.id }
        recipes.groupBy { normalize(it.title) }.values.forEach { same -> same.drop(1).forEach { union(it.id, same[0].id) } }
        recipes.forEach { r -> r.parentId?.takeIf { it in ids }?.let { union(r.id, it) } }
        recipes.forEach { r -> r.variantOf?.takeIf { it in ids }?.let { union(r.id, it) } }

        return recipes.groupBy { find(it.id) }.values.map { members ->
            val canonical = members.minWith(
                compareBy<T> { if (it.parentId != null && it.parentId in ids) 1 else 0 }
                    .thenBy { if (it.variantOf != null) 1 else 0 }
                    .thenBy { it.id.substringAfterLast('-').toLongOrNull() ?: Long.MAX_VALUE }
                    .thenBy { it.id },
            )
            RecipeGroup(canonical, listOf(canonical) + members.filter { it !== canonical })
        }.sortedBy { it.canonical.title.lowercase() }
    }

    fun <T : RecipeRef> groupOf(id: String, recipes: List<T>): RecipeGroup<T>? =
        of(recipes).firstOrNull { g -> g.members.any { it.id == id } }

    /** The variant label set on a recipe, if any. */
    fun variantLabel(tags: Set<String>): String? =
        tags.firstOrNull { it.startsWith(VARIANT_TAG) }?.removePrefix(VARIANT_TAG)?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * A short label for each version, for a version switcher: its variant tag
     * if it has one, else what sets it apart from the original.
     */
    fun labels(group: RecipeGroup<*>, load: (String) -> Recipe?): Map<String, String> {
        val original = load(group.canonical.id)
        val out = linkedMapOf<String, String>()
        group.members.forEachIndexed { i, s ->
            val r = load(s.id)
            val tagged = r?.let { variantLabel(it.tags) }
            out[s.id] = when {
                tagged != null -> tagged
                s.id == group.canonical.id -> "Original"
                r == null || original == null -> "Version ${i + 1}"
                normalize(r.title) != normalize(original.title) -> r.title
                else -> when (DietVariantGrouper.classify(original, r)) {
                    VariantKind.SIZE -> "Other amounts"
                    VariantKind.DIET -> {
                        val had = original.ingredients.map { normalize(it.name) }.toSet()
                        "With " + r.ingredients.filter { normalize(it.name) !in had }.take(2).joinToString(", ") { it.name.trim().lowercase() }
                    }
                    VariantKind.DIFFERENT -> "Version ${i + 1}"
                }
            }
        }
        // Two versions with the same label get numbered.
        out.values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.forEach { dup ->
            var n = 0
            out.entries.filter { it.value == dup }.forEach { it.setValue("$dup (${++n})") }
        }
        return out
    }

    private fun normalize(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")
}

/**
 * Which part of the day a dish is for. It only decides where a recipe shows up
 * when browsing; any recipe can still be planned at any occasion, and is then
 * portioned for that occasion (a lunch-sized portion of a snack, say).
 *
 * [DRINK] is for cocktails, mocktails, smoothies and coffee drinks. It has no
 * occasions, so the plan generator never picks a drink for a meal; drinks go
 * with a meal as [DrinkPairing]s instead.
 */
enum class MealCategory(val tag: String, val label: String, val occasionId: String, val occasions: Set<String>) {
    BREAKFAST("meal:breakfast", "Breakfast", "breakfast", setOf("breakfast")),
    MAIN("meal:main", "Lunch/Dinner", "dinner", setOf("lunch", "dinner")),
    SNACK("meal:snack", "Snack", "snack1", setOf("snack", "snack1", "snack2", "snack3")),
    DRINK("meal:drink", "Drinks", "snack1", emptySet());

    companion object {
        private val BREAKFAST_WORDS = Regex(
            """\b(oat|oats|oatmeal|porridge|pancakes?|waffles?|granola|muesli|smoothie|parfait|toast|omelet+e?|frittata|scramble|breakfast|overnight|chia|bagel|crepes?|shakshuka|hash|egg muffins?)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val SNACK_WORDS = Regex(
            """\b(bites?|balls?|bars?|energy|dip|hummus|cookies?|brownies?|snacks?|popcorn|trail mix|crackers|muffins?|fat bombs?|chips|jerky)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DRINK_WORDS = Regex(
            """\b(cocktails?|mocktails?|margaritas?|sangria|spritz|spritzers?|mojitos?|martinis?|negronis?|daiquiris?|mimosas?|bellinis?|mules?|juleps?|highballs?|old fashioned|toddy|punch|lemonade|limeade|iced tea|sweet tea|chai|lattes?|cappuccinos?|macchiatos?|mochas?|frappes?|frappuccinos?|cold brew|hot chocolate|hot cocoa|eggnog|milkshakes?|protein shakes?|kombucha)\b""",
            RegexOption.IGNORE_CASE,
        )

        /** Set by a person or an agent with a `meal:` tag. */
        fun tagged(tags: Set<String>): MealCategory? = entries.firstOrNull { it.tag in tags }

        /**
         * The other app's export has no meal type, so untagged recipes are
         * guessed from the title. Drinks are checked last, so a title that
         * guessed snack or breakfast before still does (spritz cookies, a
         * smoothie).
         */
        fun guess(title: String): MealCategory = when {
            SNACK_WORDS.containsMatchIn(title) -> SNACK
            BREAKFAST_WORDS.containsMatchIn(title) -> BREAKFAST
            DRINK_WORDS.containsMatchIn(title) -> DRINK
            else -> MAIN
        }

        fun of(tags: Set<String>, title: String) = tagged(tags) ?: guess(title)

        /** "breakfast", "lunch/dinner", "main", "lunch", "dinner", "snack", "drink". */
        fun parse(s: String): MealCategory? = when (s.trim().lowercase().replace(" ", "")) {
            "breakfast" -> BREAKFAST
            "main", "lunch", "dinner", "lunch/dinner", "lunchdinner", "lunch&dinner" -> MAIN
            "snack", "snacks" -> SNACK
            "drink", "drinks", "beverage", "beverages" -> DRINK
            else -> null
        }

        /** [tags] with the category set to [category], or cleared when null. */
        fun retag(tags: Set<String>, category: MealCategory?): Set<String> =
            tags.filterNot { t -> entries.any { it.tag == t } }.toSet() + listOfNotNull(category?.tag)

        /**
         * The changes that file [recipeIds], and every other version of the
         * same dishes, under [category]. Null removes the tag, so the title
         * guess applies again. Recipes already filed that way are skipped.
         */
        fun <T : RecipeRef> changes(
            groups: List<RecipeGroup<T>>,
            recipeIds: Collection<String>,
            category: MealCategory?,
            load: (String) -> Recipe?,
        ): List<Change.UpsertRecipe> {
            val all = recipeIds.flatMap { id -> groups.firstOrNull { g -> g.members.any { it.id == id } }?.members?.map { it.id } ?: listOf(id) }.distinct()
            return all.mapNotNull { id ->
                val r = load(id) ?: return@mapNotNull null
                val tags = retag(r.tags, category)
                if (tags == r.tags) null else Change.UpsertRecipe(r.copy(tags = tags))
            }
        }
    }
}
