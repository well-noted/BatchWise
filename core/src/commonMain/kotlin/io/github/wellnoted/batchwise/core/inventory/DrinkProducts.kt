package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.nutrition.Nutrient
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Drinks
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.RecipeSource
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit

/**
 * A scanned beer, wine or spirit as a known drink: a drink recipe of one
 * serving, so it's on the list when someone adds a drink to their day. Buying
 * it doesn't count as drinking it. Open Food Facts and UPCitemdb carry almost
 * no nutrition for alcohol, so a serving is the usual one for its kind (US
 * standard drinks) and its calories come from the alcohol and a typical
 * allowance for carbs, unless the database gave real nutrition.
 */
object DrinkProducts {
    enum class Kind(val label: String, val servingMl: Double, val abv: Double, val carbsPer100Ml: Double, val densityGPerMl: Double) {
        BEER("beer", 355.0, 5.0, 3.5, 1.0),
        WINE("wine", 148.0, 12.0, 3.0, 0.99),
        SPIRIT("spirit", 44.0, 40.0, 0.0, 0.95),
    }

    private const val ALCOHOL_KCAL_PER_G = 7.0

    /**
     * Wine is kept by colour, not by bottle: any red is "Red wine", linked to one shared USDA wine food and one shared
     * drink, so the kitchen can hold any number of bottles under it.
     */
    enum class WineStyle(val slug: String, val title: String, val foodId: String) {
        RED("wine-red", "Red wine", "usda:173190"),
        WHITE("wine-white", "White wine", "usda:174837"),
        ROSE("wine-rose", "Rosé wine", "usda:171908"),
        SPARKLING("wine-sparkling", "Sparkling wine", "usda:173185"),
        OTHER("wine", "Wine", "usda:173185"),
    }

    /**
     * A drink made from a product: its one-serving [recipe] and the food an inventory item should link to
     * ([linkFoodId]). [food] is the product's own household food, marked as alcohol with density and calories;
     * it is null for wine, which links to a shared food instead and needs no food of its own.
     */
    data class Made(val food: Food?, val linkFoodId: String, val recipe: Recipe, val servingMl: Double, val abv: Double, val abvEstimated: Boolean)

    private val SPIRITS = Regex("""\b(vodka|rum|gin|whiske?y|scotch|bourbon|tequila|mezcal|brandy|cognac|armagnac|liqueur|schnapps|absinthe|spirits?)\b""", RegexOption.IGNORE_CASE)
    private val BEERS = Regex("""\b(beers?|ales?|ipa|lagers?|pilsners?|stouts?|porters?|saisons?|ciders?|hard seltzers?|malt liquor)\b""", RegexOption.IGNORE_CASE)
    private val ABV_IN_TEXT = Regex("""(\d{1,2}(?:\.\d+)?)\s*%\s*(?:abv|alc\w*|vol\w*)""", RegexOption.IGNORE_CASE)
    private val PROOF = Regex("""(\d{2,3})\s*proof""", RegexOption.IGNORE_CASE)
    // Not a trailing \b: on JS `é` isn't a word character, so "Rosé" would have no boundary after it.
    private val ROSE = Regex("""\bros[eé](?![a-z0-9_])""", RegexOption.IGNORE_CASE)
    private val SPARKLING = Regex("""\b(sparkling|champagne|prosecco|cava|cr[eé]mant|lambrusco|brut|spumante)\b""", RegexOption.IGNORE_CASE)
    private val WHITE = Regex(
        """\b(white|blanc|bianco|blanco|chardonnay|riesling|pinot gri(gio|s)|albari[nñ]o|moscato|viognier|chenin|gew[uü]rztraminer|s[eé]millon|muscadet|chablis|sancerre|vinho verde|gr[uü]ner)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val RED = Regex(
        """\b(red|rosso|tinto|pinot noir|merlot|cabernet|malbec|syrah|shiraz|zinfandel|sangiovese|tempranillo|chianti|rioja|bordeaux|barolo|grenache|garnacha|nebbiolo|primitivo|beaujolais|gamay|carmen[eè]re)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val NOT_ALCOHOLIC = Regex("""non-?alcoholic|alcohol-free|zero-proof|dealcoholi[sz]ed""", RegexOption.IGNORE_CASE)

    /** What kind of alcoholic drink [p] is, or null when it isn't one. */
    fun kindOf(p: BarcodeProduct): Kind? {
        val text = (listOf(p.displayName) + p.categories).joinToString(" ; ")
        if (NOT_ALCOHOLIC.containsMatchIn(text)) return null
        val alcoholic = Drinks.looksAlcoholic(text) || text.contains("alcoholic bev", ignoreCase = true)
        if (!alcoholic) return null
        return when {
            SPIRITS.containsMatchIn(text) -> Kind.SPIRIT
            BEERS.containsMatchIn(text) -> Kind.BEER
            else -> Kind.WINE
        }
    }

    /** The colour of a wine product, from its name and categories. */
    fun wineStyleOf(p: BarcodeProduct): WineStyle {
        val text = (listOf(p.displayName) + p.categories).joinToString(" ; ")
        return when {
            ROSE.containsMatchIn(text) -> WineStyle.ROSE
            SPARKLING.containsMatchIn(text) -> WineStyle.SPARKLING
            WHITE.containsMatchIn(text) && !RED.containsMatchIn(text.replace("sauvignon blanc", "", ignoreCase = true)) -> WineStyle.WHITE
            RED.containsMatchIn(text) -> WineStyle.RED
            WHITE.containsMatchIn(text) -> WineStyle.WHITE
            else -> WineStyle.OTHER
        }
    }

    /** The recipe id of the drink made from a barcode, the same on the phone and the server. */
    fun recipeId(barcode: String) = "drink:$barcode"

    /**
     * The drink for [product] whose household [food] was just made from it, or
     * null when the product isn't an alcoholic drink. The food comes back
     * with the alcohol trait, a density and calories; the recipe is one
     * serving of it in the Drinks category.
     */
    fun make(product: BarcodeProduct, food: Food): Made? {
        val kind = kindOf(product) ?: return null
        if (kind == Kind.WINE) return wine(product, wineStyleOf(product))
        val abvRead = product.abv?.takeIf { it > 0 }
            ?: ABV_IN_TEXT.find(product.name)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it in 0.5..95.0 }
            ?: PROOF.find(product.name)?.groupValues?.get(1)?.toDoubleOrNull()?.div(2)?.takeIf { it in 0.5..95.0 }
        val abv = abvRead ?: kind.abv
        // A beer is the can or bottle it comes in when that's a normal size; wine and spirits are poured by the standard serving.
        val servingMl = if (kind == Kind.BEER) beerContainerMl(product) ?: kind.servingMl else kind.servingMl

        val given = product.per100g?.takeIf { it.isKnown(Nutrient.KCAL) && it.kcal > 0 }
        val per100g = given ?: run {
            val kcalPer100Ml = abv * DrinkPairing.ETHANOL_G_PER_ML * ALCOHOL_KCAL_PER_G + kind.carbsPer100Ml * 4
            Nutrients.of(kcalPer100Ml / kind.densityGPerMl, 0.0, 0.0, kind.carbsPer100Ml / kind.densityGPerMl)
        }
        val drinkFood = food.copy(
            per100g = per100g,
            densityGPerMl = food.densityGPerMl ?: kind.densityGPerMl,
            traits = food.traits + FoodTrait.ALCOHOL,
        )
        val serving = AmountText.ml(servingMl)
        val recipe = Recipe(
            id = recipeId(product.barcode),
            title = drinkFood.name,
            servings = 1.0,
            ingredients = listOf(RecipeIngredient(name = drinkFood.name, foodId = drinkFood.id, quantity = servingMl, unit = MeasureUnit.ML, role = Role.FIXED)),
            intro = "One drink: $serving at ${AmountText.percent(abv)} ABV" +
                if (abvRead == null) " (the usual for ${kind.label}; change the amount if your bottle differs)." else ".",
            tags = setOf(MealCategory.DRINK.tag),
            source = RecipeSource("barcode", externalId = product.barcode),
        )
        return Made(drinkFood, drinkFood.id, recipe, servingMl, abv, abvRead == null)
    }

    private fun wine(product: BarcodeProduct, style: WineStyle): Made {
        val ml = Kind.WINE.servingMl
        val recipe = Recipe(
            id = "drink:${style.slug}",
            title = style.title,
            servings = 1.0,
            // By weight, so it doesn't depend on the shared wine food having a density.
            ingredients = listOf(RecipeIngredient(name = style.title, foodId = style.foodId, quantity = 147.0, unit = MeasureUnit.G, role = Role.FIXED)),
            intro = "One glass: ${AmountText.ml(ml)} (5 fl oz) at about 12% ABV, the usual for table wine. Any ${style.title.lowercase().removeSuffix(" wine").ifEmpty { "wine" }} in the kitchen counts as this.",
            tags = setOf(MealCategory.DRINK.tag, "alcohol", "wine"),
            source = RecipeSource("manual"),
        )
        return Made(null, style.foodId, recipe, ml, Kind.WINE.abv, true)
    }

    /** What was made, in a line for a message. */
    fun describe(m: Made) = "${m.recipe.title} (${AmountText.ml(m.servingMl)}, ${AmountText.percent(m.abv)} ABV${if (m.abvEstimated) ", estimated" else ""})"

    private fun beerContainerMl(p: BarcodeProduct): Double? {
        val q = p.unitSize ?: return null
        // "12 oz" on a beer label means fluid ounces; Open Food Facts files it as a weight.
        val ml = when {
            q.unit.dimension == Dimension.VOLUME -> q.amount * q.unit.toBase
            q.unit == MeasureUnit.OZ -> q.amount * MeasureUnit.FL_OZ.toBase
            q.unit == MeasureUnit.G -> q.amount
            else -> return null
        }
        return ml.takeIf { it in 200.0..750.0 }
    }

    private object AmountText {
        fun ml(v: Double) = "${v.toInt()} ml"
        fun percent(v: Double) = (if (v % 1.0 == 0.0) v.toInt().toString() else v.toString()) + "%"
    }
}
