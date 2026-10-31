package io.github.wellnoted.batchwise.core.matching

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.shopping.FoodFamily
import io.github.wellnoted.batchwise.core.units.Quantity

/**
 * Full-text candidate lookup. The app and server back it with the bundled
 * `foods.sqlite` FTS index. Return a generous pool (around 200); the matcher
 * does the ranking.
 */
fun interface FoodSearch {
    fun candidates(tokens: List<String>, limit: Int): List<Food>
}

data class Candidate(val foodId: String, val name: String, val score: Double)

data class IngredientMatch(
    val name: String,
    /** The chosen food: remembered, or picked automatically when confident. Null when a person should choose. */
    val foodId: String?,
    val source: MatchSource,
    val candidates: List<Candidate>,
)

enum class MatchSource {
    REMEMBERED, AUTOMATIC, NEEDS_REVIEW, NO_CANDIDATES,

    /** Not something to eat (foil, parchment, skewers), by its name or because someone said so. Never asked about. */
    NOT_FOOD,
}

/**
 * Maps free-text ingredient names ("Greek yogurt, 0% fat") to foods.
 *
 * A remembered choice always wins. Otherwise the candidate pool is ranked by how
 * many of the name's identifying tokens (the part before the first comma,
 * minus prep words) the food covers, with small preferences for raw,
 * Foundation, short generic names, and no brand names. A match is taken
 * automatically only when it covers every identifying token and clearly beats
 * the runner-up. Everything else goes to review.
 */
class IngredientMatcher(
    private val search: FoodSearch,
    private val memory: Map<String, String> = emptyMap(),
    private val autoMargin: Double = 0.25,
) {
    fun match(name: String): IngredientMatch {
        val key = normalizeName(name)
        memory[key]?.let { remembered ->
            return if (remembered == NOT_FOOD) IngredientMatch(name, null, MatchSource.NOT_FOOD, emptyList())
            else IngredientMatch(name, remembered, MatchSource.REMEMBERED, emptyList())
        }
        if (isNonFood(name)) return IngredientMatch(name, null, MatchSource.NOT_FOOD, emptyList())

        val ranked = ranked(name)
        if (ranked.isEmpty()) return IngredientMatch(name, null, MatchSource.NO_CANDIDATES, emptyList())
        val top = ranked.take(5).map { (f, s) -> Candidate(f.id, f.name, s) }
        val best = ranked[0]
        val coversAll = identifying(name).all { it in tokens(best.first.name).toSet() }
        val margin = best.second - (ranked.getOrNull(1)?.second ?: Double.NEGATIVE_INFINITY)
        // A plant-based name is never settled automatically: the database mostly has the animal version.
        val plantBased = tokens(name).any { it in PLANT_BASED }
        return if (coversAll && margin >= autoMargin && !plantBased) {
            IngredientMatch(name, best.first.id, MatchSource.AUTOMATIC, top)
        } else {
            IngredientMatch(name, null, MatchSource.NEEDS_REVIEW, top)
        }
    }

    /** Ranked candidates for a name, best first. Also used for food search in the UI and by agents. */
    fun rank(name: String, limit: Int = 10): List<Candidate> =
        ranked(name).take(limit).map { (f, s) -> Candidate(f.id, f.name, s) }

    /** A stated fat level ("0% fat", "full fat") must match, so it counts as identifying. */
    private fun identifying(name: String) = (coreTokens(name) + tokens(name).filter { it in FAT_LEVELS }).distinct()

    private fun ranked(name: String): List<Pair<Food, Double>> {
        val all = tokens(name)
        if (all.isEmpty()) return emptyList()
        val core = identifying(name)
        val pool = (search.candidates(core, 200) + search.candidates(all, 200)).distinctBy { it.id }
        return pool.map { it to score(core, all, it) }.sortedByDescending { it.second }
    }

    internal fun score(core: List<String>, all: List<String>, food: Food): Double {
        val ft = tokens(food.name)
        val fset = ft.toSet()
        val coverage = core.count { it in fset }.toDouble() / core.size.coerceAtLeast(1)
        val extra = all.count { it in fset && it !in core } * 0.1
        val head = tokens(food.name.substringBefore(',')).toSet()
        var s = coverage * 3 + extra
        if (head.any { it in core }) s += 0.6
        if ("raw" in fset) s += 0.4
        if (food.source?.dataType == "foundation") s += 0.3
        s -= 0.04 * ft.size
        if (Regex("[A-Z]{3,}").containsMatchIn(food.name)) s -= 0.8 // brand names are upper-case in USDA
        // A store sells the raw thing: "cooked, grilled" only fits a line that says so, and a scanned brand never fits a generic line.
        if (fset.any { FoodFamily.isCookedWord(it) && it !in all }) s -= COOKED_PENALTY
        if (fset.any { FoodFamily.isCookedWord(it) && it in all }) s += COOKED_ASKED_BONUS
        if (FoodFamily.isBrandLocked(food)) s -= BRAND_LOCKED_PENALTY
        // Category sense checks, for the two misses seen in imported recipe data:
        val category = food.category.orEmpty().lowercase()
        val wantsMeat = all.any { it in MEAT_WORDS }
        if (!wantsMeat && MEAT_CATEGORIES.any { it in category }) s -= 1.5 // "ground cinnamon" isn't ground beef
        // "ground cumin" or "chili powder" means the spice. Plain "garlic" or "onion" means the fresh vegetable.
        if (all.any { it in SPICE_WORDS } && all.any { it in SPICE_FORMS } && "spice" in category) s += 0.5
        // "Vegan cheese" or "plant-based sausage" is not the dairy or meat it imitates.
        if (all.any { it in PLANT_BASED }) {
            if (food.traits.any { it in ANIMAL_TRAITS } || MEAT_CATEGORIES.any { it in category } || "dairy" in category) s -= 3.0
            if (fset.any { it in PLANT_BASED || it in MEAT_SUBSTITUTE_WORDS }) s += 1.0
        }
        return s
    }

    companion object {
        /** Remembered in place of a food id for names that aren't food. */
        const val NOT_FOOD = "none"

        private const val COOKED_PENALTY = 0.9
        private const val COOKED_ASKED_BONUS = 0.6
        private const val BRAND_LOCKED_PENALTY = 0.8

        private val NON_FOOD = Regex(
            """\b(foil|parchment|wax paper|plastic wrap|cling (film|wrap)|paper towels?|toothpicks?|skewers?|(kitchen |cooking )?twine|""" +
                """cupcake liners?|muffin liners?|baking cups?|zip(lock|-top)? bags?|freezer bags?|sandwich bags?|ice pop sticks?|popsicle sticks?|""" +
                """storage containers?|mason jars?)\b""",
            RegexOption.IGNORE_CASE,
        )

        /** Equipment and supplies that recipes list among ingredients. */
        fun isNonFood(name: String): Boolean = NON_FOOD.containsMatchIn(name.substringBefore(','))

        private val PLANT_BASED = setOf("vegan", "plant-based", "plant", "dairy-free", "meatless", "vegetarian", "veggie", "meat-free", "non-dairy", "nondairy")
        private val MEAT_SUBSTITUTE_WORDS = setOf("imitation", "substitute", "soy", "tofu", "tempeh", "seitan", "meatless", "vegetarian")
        private val ANIMAL_TRAITS = setOf(
            io.github.wellnoted.batchwise.core.food.FoodTrait.RED_MEAT, io.github.wellnoted.batchwise.core.food.FoodTrait.PORK,
            io.github.wellnoted.batchwise.core.food.FoodTrait.POULTRY, io.github.wellnoted.batchwise.core.food.FoodTrait.FISH,
            io.github.wellnoted.batchwise.core.food.FoodTrait.SHELLFISH, io.github.wellnoted.batchwise.core.food.FoodTrait.DAIRY,
            io.github.wellnoted.batchwise.core.food.FoodTrait.EGG,
        )

        private val PREP_WORDS = setOf(
            "fresh", "chopped", "sliced", "diced", "minced", "large", "medium", "small", "finely", "roughly",
            "peeled", "trimmed", "to", "taste", "optional", "lean", "plain", "organic", "of", "and", "or", "a", "the",
        )
        private val SYNONYMS = mapOf(
            "0%" to "nonfat", "fat-free" to "nonfat", "skim" to "nonfat", "full-fat" to "whole", "low-fat" to "lowfat",
            "scallion" to "green", "spring" to "green", "garbanzo" to "chickpea", "chilli" to "chili",
            "courgette" to "zucchini", "aubergine" to "eggplant", "coriander" to "cilantro", "capsicum" to "pepper",
        )
        private val SINGULAR = mapOf(
            "tomatoes" to "tomato", "potatoes" to "potato", "leaves" to "leaf", "berries" to "berry", "cherries" to "cherry",
            // Short plurals the length rule below leaves alone.
            "eggs" to "egg", "figs" to "fig", "oats" to "oat", "peas" to "pea", "yams" to "yam", "nuts" to "nut", "buns" to "bun",
        )
        private val MEAT_WORDS = setOf("beef", "pork", "chicken", "turkey", "lamb", "veal", "meat", "sausage", "steak", "bacon", "ham", "mince", "duck", "bison")
        private val MEAT_CATEGORIES = listOf("beef", "pork", "poultry", "lamb, veal", "sausages")
        private val SPICE_WORDS = setOf(
            "cinnamon", "cumin", "paprika", "turmeric", "coriander", "cardamom", "nutmeg", "clove", "ginger", "oregano",
            "thyme", "basil", "rosemary", "chili", "cayenne", "pepper", "allspice", "fennel", "mustard", "garlic", "onion",
        )
        private val FAT_LEVELS = setOf("nonfat", "lowfat", "whole", "reduced-fat")
        private val SPICE_FORMS = setOf("ground", "powder", "dried", "flake", "seed", "smoked")

        fun normalizeName(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")

        fun tokens(s: String): List<String> {
            val raw = s.lowercase().replace("full fat", "full-fat").replace("fat free", "fat-free")
                .split(Regex("[^a-z0-9%\\-]+")).filter { it.isNotEmpty() }
            return raw.mapNotNull { t0 ->
                val t1 = SYNONYMS[t0] ?: t0
                val t = SINGULAR[t1] ?: if (t1.length > 4 && t1.endsWith("s") && !t1.endsWith("ss")) t1.dropLast(1) else t1
                t.takeIf { it.length > 1 && !it.all(Char::isDigit) && !it.endsWith("%") }
            }
        }

        /** Tokens that identify the food: the text before the first comma or bracket, minus prep words. */
        fun coreTokens(name: String): List<String> {
            val head = name.split(Regex("[,(]| or "), limit = 2)[0]
            return tokens(head).filter { it !in PREP_WORDS }.ifEmpty { tokens(name) }
        }
    }
}

data class RecipeMatchResult(
    val recipe: Recipe,
    /** Lines changed in this pass. */
    val matched: Int,
    /** Names that still need a person, with candidates, deduplicated. */
    val review: List<IngredientMatch>,
    /** Names whose matched food can't convert the line's unit, e.g. "1 can" with no can weight. */
    val unitProblems: List<String>,
)

object RecipeMatching {
    /**
     * Fills in `foodId` for unmatched lines. A newly matched line takes the
     * food's default role, so imported recipes become balanceable. Lines that
     * already have a food are left alone.
     */
    fun apply(recipe: Recipe, matcher: IngredientMatcher, catalog: FoodCatalog): RecipeMatchResult =
        apply(recipe, catalog, matcher::match)

    /**
     * Matches every distinct unmatched name across [recipes] once, then
     * applies the results to each recipe. Use this for whole-library passes:
     * 4,600 recipes share only a few hundred names.
     */
    fun applyAll(recipes: List<Recipe>, matcher: IngredientMatcher, catalog: FoodCatalog): List<RecipeMatchResult> {
        val byName = recipes.asSequence().flatMap { it.ingredients.asSequence() }.filter { it.foodId == null }
            .map { it.name }.distinctBy(IngredientMatcher::normalizeName)
            .associate { IngredientMatcher.normalizeName(it) to matcher.match(it) }
        return recipes.map { r -> apply(r, catalog) { name -> byName.getValue(IngredientMatcher.normalizeName(name)) } }
    }

    /** As [apply], with matches supplied by [lookup], e.g. a cache of per-name results. */
    fun apply(recipe: Recipe, catalog: FoodCatalog, lookup: (String) -> IngredientMatch): RecipeMatchResult {
        var matched = 0
        val review = linkedMapOf<String, IngredientMatch>()
        val unitProblems = mutableListOf<String>()
        val ingredients = recipe.ingredients.map { ing ->
            if (ing.foodId != null) return@map ing
            val m = lookup(ing.name)
            if (m.source == MatchSource.NOT_FOOD) return@map ing
            val food = m.foodId?.let(catalog::food)
            if (food == null) {
                review.getOrPut(IngredientMatcher.normalizeName(ing.name)) { m }
                return@map ing
            }
            matched++
            if (ing.quantity != null && ing.unit != null && food.grams(Quantity(ing.quantity, ing.unit)) == null) {
                unitProblems += "${ing.name} (${ing.unit.symbol})"
            }
            ing.copy(foodId = food.id, role = if (ing.role == Role.FLAVOR) food.defaultRole else ing.role)
        }
        return RecipeMatchResult(recipe.copy(ingredients = ingredients), matched, review.values.toList(), unitProblems.distinct())
    }
}
