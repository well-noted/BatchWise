package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.importing.appexport.DietVariantGrouper
import io.github.wellnoted.batchwise.core.importing.appexport.VariantKind
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.state.Change

/** One dish and its versions: recipes with the same title, plus forks and variations of them. */
class RecipeGroup(val canonical: RecipeSummary, val members: List<RecipeSummary>) {
    val size get() = members.size
    val others get() = members.filter { it.id != canonical.id }

    /** Set on any version (the original first), else guessed from the original's title. */
    val categorySet: MealCategory? get() = members.firstNotNullOfOrNull { MealCategory.tagged(it.tags) }
    val category: MealCategory get() = categorySet ?: MealCategory.guess(canonical.title)
}

/**
 * Groups the library so each dish shows once. Another meal-prep app ships every diet and
 * size version of a recipe as its own record with the same title; a variation
 * made in BatchWise links to its original through [Recipe.parentId] (which syncs)
 * and may have its own title.
 */
object RecipeGroups {
    /** A variation's short name, e.g. "variant:Dairy-free". */
    const val VARIANT_TAG = "variant:"

    fun of(summaries: List<RecipeSummary>): List<RecipeGroup> {
        val ids = summaries.associateBy { it.id }
        val parent = HashMap<String, String>()
        fun find(x: String): String {
            var r = x
            while (parent[r] != null && parent[r] != r) r = parent[r]!!
            var c = x
            while (c != r) { val n = parent[c]!!; parent[c] = r; c = n }
            return r
        }
        fun union(a: String, b: String) { val ra = find(a); val rb = find(b); if (ra != rb) parent[ra] = rb }
        summaries.forEach { parent[it.id] = it.id }
        summaries.groupBy { normalize(it.title) }.values.forEach { same -> same.drop(1).forEach { union(it.id, same[0].id) } }
        summaries.forEach { s -> s.parentId?.takeIf { it in ids }?.let { union(s.id, it) } }
        summaries.forEach { s -> s.variantOf?.takeIf { it in ids }?.let { union(s.id, it) } }

        return summaries.groupBy { find(it.id) }.values.map { members ->
            val canonical = members.minWith(
                compareBy<RecipeSummary> { if (it.parentId != null && it.parentId in ids) 1 else 0 }
                    .thenBy { if (it.variantOf != null) 1 else 0 }
                    .thenBy { it.id.substringAfterLast('-').toLongOrNull() ?: Long.MAX_VALUE }
                    .thenBy { it.id },
            )
            RecipeGroup(canonical, listOf(canonical) + members.filter { it !== canonical })
        }.sortedBy { it.canonical.title.lowercase() }
    }

    fun groupOf(id: String, summaries: List<RecipeSummary>): RecipeGroup? = of(summaries).firstOrNull { g -> g.members.any { it.id == id } }

    /**
     * A short label for each version, for the switcher on the recipe screen: its
     * variant tag if it has one, else what sets it apart from the original.
     */
    fun labels(group: RecipeGroup, load: (String) -> Recipe?): Map<String, String> {
        val original = load(group.canonical.id)
        val out = linkedMapOf<String, String>()
        group.members.forEachIndexed { i, s ->
            val r = load(s.id)
            val tagged = r?.tags?.firstOrNull { it.startsWith(VARIANT_TAG) }?.removePrefix(VARIANT_TAG)?.trim()?.takeIf { it.isNotEmpty() }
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
 */
enum class MealCategory(val tag: String, val label: String, val occasionId: String, val occasions: Set<String>) {
    BREAKFAST("meal:breakfast", "Breakfast", "breakfast", setOf("breakfast")),
    MAIN("meal:main", "Lunch/Dinner", "dinner", setOf("lunch", "dinner")),
    SNACK("meal:snack", "Snack", "snack1", setOf("snack", "snack1", "snack2", "snack3"));

    companion object {
        private val BREAKFAST_WORDS = Regex(
            """\b(oat|oats|oatmeal|porridge|pancakes?|waffles?|granola|muesli|smoothie|parfait|toast|omelet+e?|frittata|scramble|breakfast|overnight|chia|bagel|crepes?|shakshuka|hash|egg muffins?)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val SNACK_WORDS = Regex(
            """\b(bites?|balls?|bars?|energy|dip|hummus|cookies?|brownies?|snacks?|popcorn|trail mix|crackers|muffins?|fat bombs?|chips|jerky)\b""",
            RegexOption.IGNORE_CASE,
        )

        /** Set by a person or an agent with a `meal:` tag. */
        fun tagged(tags: Set<String>): MealCategory? = entries.firstOrNull { it.tag in tags }

        /** The other app's export has no meal type, so untagged recipes are guessed from the title. */
        fun guess(title: String): MealCategory = when {
            SNACK_WORDS.containsMatchIn(title) -> SNACK
            BREAKFAST_WORDS.containsMatchIn(title) -> BREAKFAST
            else -> MAIN
        }

        fun of(tags: Set<String>, title: String) = tagged(tags) ?: guess(title)

        /** "breakfast", "lunch/dinner", "main", "lunch", "dinner", "snack". */
        fun parse(s: String): MealCategory? = when (s.trim().lowercase().replace(" ", "")) {
            "breakfast" -> BREAKFAST
            "main", "lunch", "dinner", "lunch/dinner", "lunchdinner", "lunch&dinner" -> MAIN
            "snack", "snacks" -> SNACK
            else -> null
        }

        /**
         * Sets the category on recipes and every other version of the same dish, as
         * undoable batches. Null removes the tag, so the title guess applies again.
         * Returns the change ids, one per batch.
         */
        fun set(store: Store, recipeIds: Collection<String>, category: MealCategory?): List<Long> {
            val summaries = store.summaries()
            val groups = RecipeGroups.of(summaries)
            val all = recipeIds.flatMap { id -> groups.firstOrNull { g -> g.members.any { it.id == id } }?.members?.map { it.id } ?: listOf(id) }.distinct()
            val changes = all.mapNotNull { id ->
                val r = store.recipe(id) ?: return@mapNotNull null
                val tags = r.tags.filterNot { t -> entries.any { it.tag == t } }.toSet() + listOfNotNull(category?.tag)
                if (tags == r.tags) null else Change.UpsertRecipe(r.copy(tags = tags))
            }
            val label = category?.label ?: "guessed"
            return changes.chunked(Matching.BATCH).mapNotNull { batch ->
                val title = if (all.size == 1) store.recipe(all[0])?.title ?: all[0] else "${all.size} recipes"
                store.commit("Categorize $title as $label", batch)
            }
        }
    }
}
