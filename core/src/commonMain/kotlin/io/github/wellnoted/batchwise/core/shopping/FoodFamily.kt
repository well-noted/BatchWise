package io.github.wellnoted.batchwise.core.shopping

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher

/** How a food is sold or prepared, read from its name. Variants of one family differ in form. */
enum class FoodForm { RAW, COOKED, FROZEN, CANNED, DRIED, OTHER }

/**
 * Groups the variants of one thing a store sells: five soy sauces, a food in
 * its raw, cooked and canned forms, the same noodle in two brands. Pure and
 * name-based, so it never changes what is stored; callers use it to show a
 * family as one line, to map one product for the whole family when the
 * household says so, and to keep cooked variants from being treated as
 * products.
 */
object FoodFamily {
    private val COOKED_WORDS = setOf("cooked", "grilled", "roasted", "fried", "baked", "boiled", "steamed", "braised", "broiled", "microwaved", "stewed", "sauteed", "toasted", "pan-fried", "pan-broiled", "simmered")

    /** True for a word that says the food is already prepared, as a lower-case token. */
    fun isCookedWord(token: String) = token in COOKED_WORDS

    /** Heads that name a whole aisle rather than a thing: the next part of the name says which. */
    private val GENERIC_HEADS = setOf(
        "noodles", "pasta", "spaghetti", "macaroni", "cheese", "beans", "spices", "herbs", "sauce", "sauces", "oil", "oils", "nuts", "seeds",
        "fish", "beef", "pork", "chicken", "turkey", "lamb", "veal", "game meat", "cereals ready-to-eat", "soup", "soups", "vegetables",
        "fruit", "fruits", "juice", "flour", "sugars", "sweeteners", "syrup", "syrups", "crackers", "bread", "yogurt", "milk", "cream",
        "mushrooms", "peppers", "sausage", "ham", "peas", "candies", "snacks", "beverages", "alcoholic beverage", "tomatoes", "potatoes",
        "onions", "cabbage", "lettuce", "squash", "melons", "apples", "oranges", "babyfood", "restaurant", "fast foods", "salad dressing",
        "leavening agents", "vinegar", "seasoning", "seasonings", "pickles", "olives", "beverages", "tea", "coffee", "wine", "beer",
    )

    /** Parts of a USDA name that describe the sample or the form, not which thing it is. */
    private val DESCRIPTORS = setOf(
        "raw", "cooked", "unprepared", "drained", "canned", "frozen", "dried", "dry", "dehydrated", "fresh", "plain", "mature seeds", "boiled",
        "without salt", "with salt", "enriched", "unenriched", "ready-to-serve", "ready-to-eat", "prepared", "meat only", "meat and skin",
        "regular", "all varieties", "all types", "commercially prepared", "low sodium", "reduced sodium", "solids and liquids", "undrained",
        "year round average", "average", "NFS", "nfs", "with added ascorbic acid", "without added ascorbic acid", "cooked, boiled, drained",
        "not fortified", "fortified", "uncooked", "unsweetened", "sweetened", "grilled", "roasted", "fried", "baked", "steamed", "braised", "broiled",
    )

    /** Words in a USDA name that do nothing for a store search. */
    private val QUERY_NOISE = Regex(
        """\b(broilers or fryers|meat only|meat and skin|mature seeds|all varieties|commercially prepared|ready-to-serve|ready-to-eat|solids and liquids|year round average|unprepared|drained|undrained|includes? .*)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun formOf(food: Food): FoodForm = formOf(food.name)

    fun formOf(name: String): FoodForm {
        val t = IngredientMatcher.tokens(name).toSet()
        val lower = name.lowercase()
        return when {
            t.any(::isCookedWord) -> FoodForm.COOKED
            "canned" in t -> FoodForm.CANNED
            "frozen" in t -> FoodForm.FROZEN
            "dried" in t || "dry" in t || "dehydrated" in t -> FoodForm.DRIED
            "raw" in t || "uncooked" in lower -> FoodForm.RAW
            else -> FoodForm.OTHER
        }
    }

    /** Foods made from a scanned product (Open Food Facts) name a brand; a recipe wants the plain thing. */
    fun isBrandLocked(food: Food): Boolean = food.id.startsWith("off:") || food.source?.kind == "off"

    /** The segments of a name that say what the thing is: the head, plus up to two more when the head is generic. */
    private fun identity(name: String): List<String> {
        val segments = name.replace(Regex("""\([^)]*\)"""), " ").split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return emptyList()
        val head = segments[0].replace(Regex("""\s+(made|prepared|cooked|packed)\s+(from|with|in)\b.*"""), "").trim()
        if (head !in GENERIC_HEADS) return listOf(head)
        val rest = segments.drop(1).filter { s -> s !in DESCRIPTORS && IngredientMatcher.tokens(s).none(::isCookedWord) && !s.startsWith("with ") && !s.startsWith("without ") && !s.endsWith("% fat") }
        return listOf(head) + rest.take(2)
    }

    /** A stable key for the family of [name]: lower-case, singular words, without form words. Same key = same thing in a different form or brand. */
    fun keyOf(name: String): String =
        identity(name).flatMap { IngredientMatcher.tokens(it) }.filter { !isCookedWord(it) && it != "raw" }.joinToString(" ")

    fun keyOf(food: Food): String = keyOf(food.name).ifEmpty { food.id }

    /** What to type into a store search to find this food as a store sells it. */
    fun searchQuery(food: Food): String {
        val text = identity(food.name).joinToString(" ").replace(QUERY_NOISE, " ").replace(Regex("""\s+"""), " ").trim()
        return text.ifEmpty { food.name.substringBefore(',').trim() }
    }

    /**
     * Foods grouped by family, in the order each family first appears. Inside a
     * family the buyable ones come first: not cooked, not brand-locked, raw
     * before other forms.
     */
    fun group(foods: List<Food>): List<Family> =
        foods.groupBy(::keyOf).map { (key, members) -> Family(key, members.sortedWith(buyableFirst)) }

    private val buyableFirst = compareBy<Food>({ formOf(it) == FoodForm.COOKED }, { isBrandLocked(it) }, { formOf(it) != FoodForm.RAW }, { it.name.length })

    /** The family member a store would sell, when [food] is cooked or brand-locked: null when [food] is fine as it is or no sibling is. */
    fun buyableSibling(food: Food, siblings: List<Food>): Food? {
        if (formOf(food) != FoodForm.COOKED && !isBrandLocked(food)) return null
        val key = keyOf(food)
        return siblings.filter { it.id != food.id && keyOf(it) == key && formOf(it) != FoodForm.COOKED && !isBrandLocked(it) }.minWithOrNull(buyableFirst)
    }

    data class Family(val key: String, val members: List<Food>)
}
