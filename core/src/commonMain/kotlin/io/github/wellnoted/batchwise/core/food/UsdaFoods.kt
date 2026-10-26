package io.github.wellnoted.batchwise.core.food

import io.github.wellnoted.batchwise.core.food.FoodTrait.*
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit

/** One row of the bundled `foods.sqlite` `food` table (tools/usda-builder). Nutrients are per 100 g, null if unreported. */
data class UsdaFoodRow(
    val fdcId: Long,
    val name: String,
    val dataType: String,
    val category: String?,
    val kcal: Double?,
    val proteinG: Double?,
    val fatG: Double?,
    val carbsTotalG: Double?,
    val fiberG: Double?,
    val sugarG: Double?,
    val sodiumMg: Double?,
    val satFatG: Double?,
)

/** One row of the `portion` table: [amount] [unit] ([modifier]) weighs [gramWeight] g. */
data class UsdaPortionRow(val fdcId: Long, val unit: String, val amount: Double, val gramWeight: Double, val modifier: String?)

/**
 * Turns USDA database rows into [Food]s. Both the app and the server load the
 * bundled database through this, so they agree on densities, unit weights,
 * roles and traits.
 */
object UsdaFoods {

    fun id(fdcId: Long) = "usda:$fdcId"

    fun toFood(row: UsdaFoodRow, portions: List<UsdaPortionRow>): Food {
        val per100g = Nutrients.of(row.kcal, row.proteinG, row.fatG, row.carbsTotalG, row.fiberG, row.sugarG, row.sodiumMg, row.satFatG)
        val usable = portions.filter { it.amount > 0 && it.gramWeight > 0 }
        val units = usable.mapNotNull { p -> unitForKey(p.unit)?.let { it to p } }

        // Volume portions give a density. Prefer unmodified portions ("1 cup" over "1 cup, chopped"), then take the median.
        val volume = units.filter { it.first.dimension == Dimension.VOLUME }
        val density = preferPlain(volume.map { it.second })
            .map { p -> p.gramWeight / (p.amount * unitForKey(p.unit)!!.toBase) }
            .median()

        val unitWeights = units.filter { it.first.dimension == Dimension.COUNT }
            .groupBy { it.first.key }
            .mapValues { (key, ps) ->
                val rows = ps.map { it.second }
                // For whole items a "medium" one is the sensible default.
                val pick = if (key == MeasureUnit.ITEM.key) rows.filter { it.modifier?.contains("medium", true) == true }.ifEmpty { preferPlain(rows) } else preferPlain(rows)
                pick.map { it.gramWeight / it.amount }.median()!!
            }

        return Food(
            id = id(row.fdcId),
            name = row.name,
            per100g = per100g,
            densityGPerMl = density,
            unitWeightsG = unitWeights,
            traits = inferTraits(row.name, row.category),
            traitsVerified = false,
            defaultRole = guessRole(per100g, row.category),
            category = row.category,
            storeSection = sectionFor(row.name, row.category),
            source = FoodSource("usda", usdaFdcId = row.fdcId, dataType = row.dataType),
        )
    }

    /**
     * The store aisle for a USDA food, so shopping lists group the way a store
     * does. Mostly from the category, with name exceptions where USDA files
     * something away from where it's sold (coconut milk is a "nut product").
     */
    fun sectionFor(name: String, category: String?): String? {
        val n = name.lowercase()
        when {
            "coconut milk" in n || "coconut cream" in n -> return "International"
            "tofu" in n || "tempeh" in n -> return "Produce"
            Regex("""\b(almond|soy|oat|rice|cashew)\s+(milk|beverage)""").containsMatchIn(n) || "milk substitute" in n -> return "Dairy & eggs"
        }
        val c = category?.lowercase() ?: return null
        return when {
            "vegetable" in c || "fruit" in c -> "Produce"
            "poultry" in c || "beef" in c || "pork" in c || "lamb" in c || "sausages" in c || "game" in c -> "Meat"
            "finfish" in c || "shellfish" in c -> "Seafood"
            "dairy" in c -> "Dairy & eggs"
            "baked" in c -> "Bakery"
            "cereal grains" in c || "breakfast cereals" in c -> "Grains, pasta & cereal"
            "spices" in c -> "Spices"
            "fats and oils" in c || "soups, sauces" in c -> "Oils & condiments"
            "nut and seed" in c -> "Nuts & seeds"
            "legume" in c -> "Canned & dry goods"
            "beverages" in c -> "Beverages"
            "sweets" in c || "snacks" in c -> "Snacks & sweets"
            else -> null
        }
    }

    private fun unitForKey(key: String): MeasureUnit? =
        MeasureUnit.entries.firstOrNull { it.key == key.lowercase() } ?: MeasureUnit.parse(key)

    private fun preferPlain(rows: List<UsdaPortionRow>) = rows.filter { it.modifier.isNullOrBlank() }.ifEmpty { rows }

    private fun List<Double>.median(): Double? = if (isEmpty()) null else sorted().let { s ->
        if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** A starting role from where the energy comes from. Recipes can override it per ingredient. */
    fun guessRole(n: Nutrients, category: String?): Role {
        val c = category.orEmpty().lowercase()
        if ("spice" in c || "herb" in c) return Role.FLAVOR
        val energy = n.proteinG * 4 + n.carbsTotalG * 4 + n.fatG * 9
        if (energy <= 0) return Role.FLAVOR
        val p = n.proteinG * 4 / energy
        val f = n.fatG * 9 / energy
        val carb = n.carbsTotalG * 4 / energy
        return when {
            n.kcal < 60 && ("vegetable" in c || carb >= 0.5) -> Role.VEG
            p >= 0.40 -> Role.PROTEIN
            f >= 0.60 -> Role.FAT
            carb >= 0.55 -> Role.CARB
            p >= 0.25 -> Role.PROTEIN
            else -> Role.FLAVOR
        }
    }

    private val SHELLFISH_WORDS = Regex("""\b(shrimp|prawn|crab|lobster|crayfish|clam|oyster|mussel|scallop|squid|octopus)""", RegexOption.IGNORE_CASE)
    /** Spirits, wine, beer and liqueurs. Whole words, so ginger, rump steak and kale aren't caught. */
    private val ALCOHOL_WORDS = Regex(
        """\b(alcoholic|wines?|beers?|ales?|lagers?|stouts?|ciders?|meads?|liquors?|liqueurs?|spirits?|vodka|rum|gin|whiske?y|bourbon|tequila|mezcal|""" +
            """brandy|cognac|sake|soju|mirin|vermouth|sherry|marsala|champagne|prosecco|schnapps|amaretto|kahlua|triple sec|cointreau|limoncello|""" +
            """absinthe|ouzo|grappa|bitters)\b""",
        RegexOption.IGNORE_CASE,
    )
    /** Names that sound alcoholic but aren't, or hardly are. "Cider" alone is usually apple juice in the US, so only "hard cider" counts. */
    private val NOT_ALCOHOL = Regex(
        """\b(non-?alcoholic|alcohol-free|dealcoholi[sz]ed|vinegar|root beer|ginger beer|ginger ale|birch beer|(?<!hard )ciders?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val TREE_NUT_WORDS = Regex("""\b(almond|cashew|walnut|pecan|pistachio|hazelnut|filbert|macadamia|brazil ?nut|pine ?nut|chestnut)""", RegexOption.IGNORE_CASE)
    private val WHEAT_WORDS = Regex("""\b(wheat|flour|bread|pasta|spaghetti|macaroni|noodle|couscous|bulgur|semolina|cracker|tortilla, flour|bagel|croissant|biscuit|seitan)""", RegexOption.IGNORE_CASE)
    private val GLUTEN_FREE_GRAIN = Regex("""\b(rice|corn|potato|almond|coconut|tapioca|buckwheat|sorghum|quinoa|chickpea|oat) (flour|noodle|pasta|bread)""", RegexOption.IGNORE_CASE)

    /**
     * Best-effort traits from the USDA name and category. This is a starting
     * point for allergen flags, never a guarantee. Foods built here are marked
     * [Food.traitsVerified] = false.
     */
    fun inferTraits(name: String, category: String?): Set<FoodTrait> {
        val n = name.lowercase()
        val c = category.orEmpty().lowercase()
        val t = mutableSetOf<FoodTrait>()
        if ("poultry" in c || Regex("""\b(chicken|turkey|duck|goose)""").containsMatchIn(n)) t += POULTRY
        if ("beef" in c || "lamb" in c || "veal" in c || "game" in c || Regex("""\b(beef|lamb|veal|venison|bison)""").containsMatchIn(n)) t += RED_MEAT
        if ("pork" in c || Regex("""\b(pork|bacon|ham|prosciutto|lard)\b""").containsMatchIn(n)) t += PORK
        if ("finfish" in c || "shellfish" in c || Regex("""\b(salmon|tuna|cod|tilapia|trout|sardine|anchov|mackerel|halibut|fish)""").containsMatchIn(n)) {
            if (SHELLFISH_WORDS.containsMatchIn(n)) t += SHELLFISH else t += FISH
        } else if (SHELLFISH_WORDS.containsMatchIn(n)) t += SHELLFISH
        if (Regex("""\begg""").containsMatchIn(n) && "eggplant" !in n) t += EGG
        if ("dairy" in c && EGG !in t || Regex("""\b(milk|cheese|butter|cream|yogurt|yoghurt|whey|casein|ghee|kefir)""").containsMatchIn(n) &&
            !Regex("""\b(peanut butter|almond butter|cashew butter|nut butter|coconut milk|almond milk|soy ?milk|oat milk|rice milk|cocoa butter|apple butter|cream of tartar)""").containsMatchIn(n)
        ) t += DAIRY
        if (WHEAT_WORDS.containsMatchIn(n) && !GLUTEN_FREE_GRAIN.containsMatchIn(n)) { t += WHEAT; t += GLUTEN }
        if (Regex("""\b(barley|rye|malt|spelt|farro)""").containsMatchIn(n)) t += GLUTEN
        if ("peanut" in n) t += PEANUT
        if (TREE_NUT_WORDS.containsMatchIn(n)) t += TREE_NUT
        if (Regex("""\b(soy|tofu|tempeh|edamame|miso|tamari)""").containsMatchIn(n)) t += SOY
        if (Regex("""\b(sesame|tahini)""").containsMatchIn(n)) t += SESAME
        if ("honey" in n) t += HONEY
        if ((ALCOHOL_WORDS.containsMatchIn(n) || "alcoholic" in c) && !NOT_ALCOHOL.containsMatchIn(n) && !NOT_ALCOHOL.containsMatchIn(c)) t += ALCOHOL
        if (Regex("""\b(gelatin|lard|suet|tallow)""").containsMatchIn(n)) t += OTHER_ANIMAL
        return t
    }
}
