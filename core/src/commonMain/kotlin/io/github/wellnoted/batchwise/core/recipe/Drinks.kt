package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import kotlinx.serialization.Serializable

/**
 * A drink that goes with a recipe, saved on it so it shows without asking
 * again: "Pairs with a Pinot Noir". Pairings are for drinks with alcohol
 * (wine, beer, cider, spirits, cocktails); other drinks are drink recipes
 * added to a day (see [io.github.wellnoted.batchwise.core.household.PlannedDrink]).
 *
 * One drink is counted by its calories and its alcohol ([servingMl] at
 * [abv]), not by macros. When it has a drink recipe ([recipeId], see
 * [MealCategory.DRINK]), the recipe's nutrition counts instead, so a bloody
 * mary with bacon carries its protein; the alcohol is still this estimate.
 */
@Serializable
data class DrinkPairing(
    val name: String,
    val note: String? = null,
    val alcoholic: Boolean = false,
    val recipeId: String? = null,
    /** One drink as poured, in ml: 150 for a glass of wine, 355 for a can of beer. */
    val servingMl: Double? = null,
    /** Alcohol by volume, in percent: 13.5. */
    val abv: Double? = null,
    /** Calories in one drink. Used when there's no drink recipe to work them out from. */
    val kcal: Double? = null,
) {
    init {
        require(name.isNotBlank()) { "a pairing needs a name" }
        require(servingMl == null || servingMl > 0 && servingMl <= 2000) { "a drink is between 1 and 2000 ml" }
        require(abv == null || abv >= 0 && abv <= 100) { "abv is a percentage, 0 to 100" }
        require(kcal == null || kcal >= 0 && kcal <= 3000) { "a drink's calories can't be negative" }
    }

    /** True when it's marked alcoholic, has an [abv] above zero, or its name says so ("Pinot Noir"). */
    val seemsAlcoholic: Boolean get() = alcoholic || (abv ?: 0.0) > 0 || Drinks.looksAlcoholic(name)

    /** Grams of alcohol in one drink, from [servingMl] and [abv]. Null when either is unknown. */
    val alcoholG: Double? get() = if (servingMl != null && abv != null) servingMl * abv / 100 * ETHANOL_G_PER_ML else null

    /** [alcoholG] in US standard drinks (14 g each). */
    val standardDrinks: Double? get() = alcoholG?.let { it / STANDARD_DRINK_G }

    companion object {
        const val ETHANOL_G_PER_ML = 0.789
        const val STANDARD_DRINK_G = 14.0
    }
}

object Drinks {
    /** True when any linked ingredient's food has [FoodTrait.ALCOHOL]. Unlinked lines don't count. */
    fun isAlcoholic(recipe: Recipe, catalog: FoodCatalog): Boolean =
        recipe.ingredients.any { ing -> ing.foodId?.let { catalog.food(it) }?.traits?.contains(FoodTrait.ALCOHOL) == true }

    /**
     * True when a drink's name says it has alcohol: wine and its grapes,
     * beer, cider, spirits and cocktails, unless it says it's alcohol-free
     * ("virgin mojito", "non-alcoholic beer", "mocktail"). A second check on
     * a suggestion's own label, so "Pinot Noir" is never shown to a child.
     */
    fun looksAlcoholic(name: String): Boolean = ALCOHOLIC_NAME.containsMatchIn(name) && !ALCOHOL_FREE_NAME.containsMatchIn(name)

    private val ALCOHOLIC_NAME = Regex(
        """(?<![\p{L}\d])(wines?|beers?|ales?|ipa|lagers?|pilsners?|stouts?|porters?|saisons?|ciders?|meads?|sake|soju|spirits?|liqueurs?|vodka|rum|gin|whiske?y|scotch|bourbon|""" +
            """tequila|mezcal|brandy|cognac|armagnac|vermouth|sherry|port|madeira|marsala|champagne|prosecco|cava|cr[eé]mant|lambrusco|""" +
            """pinot|merlot|cabernet|chardonnay|sauvignon|riesling|malbec|syrah|shiraz|zinfandel|rosé|rose wine|grenache|garnacha|tempranillo|rioja|chianti|""" +
            """sangiovese|barolo|nebbiolo|beaujolais|gamay|bordeaux|burgundy|chablis|sancerre|albari[nñ]o|gr[uü]ner|gew[uü]rztraminer|viognier|chenin|""" +
            """moscato|muscadet|vinho verde|carmen[eè]re|primitivo|cocktails?|margaritas?|mojitos?|martinis?|negronis?|daiquiris?|sangria|mimosas?|""" +
            """bellinis?|mules?|juleps?|old fashioned|manhattans?|cosmopolitans?|pi[nñ]a coladas?|bloody marys?|hot toddy|palomas?|highballs?|aperol|campari)(?![\p{L}\d])""",
        RegexOption.IGNORE_CASE,
    )
    private val ALCOHOL_FREE_NAME = Regex(
        """(?<![\p{L}\d])(non-?alcoholic|alcohol-free|zero-proof|zero proof|0(\.0)?\s?%|virgin|mocktails?|dealcoholi[sz]ed|ginger beer|root beer|ginger ale|grape juice)(?![\p{L}\d])""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Whether a drink has alcohol in it: it says so, it has an [DrinkPairing.abv]
     * above zero, its name says so, or its drink recipe ([recipe]) does.
     */
    fun hasAlcohol(drink: DrinkPairing, recipe: Recipe?, catalog: FoodCatalog): Boolean =
        drink.seemsAlcoholic || recipe != null && isAlcoholic(recipe, catalog)

    /**
     * What one drink brings: one serving of its drink [recipe] when that
     * has nutrition (its ingredients linked to foods), otherwise just its calories.
     */
    fun perDrink(drink: DrinkPairing, recipe: Recipe?, catalog: FoodCatalog): Nutrients =
        recipe?.let { ResolvedRecipe.resolve(it, catalog).perServing }?.takeIf { it.kcal > 0 } ?: Nutrients(kcal = drink.kcal ?: 0.0)

    /** Whether [pairing] can be offered to everyone in [people]: not when it's alcoholic and someone avoids alcohol. */
    fun suits(pairing: DrinkPairing, people: Collection<Person>): Boolean = !pairing.alcoholic || people.none { it.avoidsAlcohol }

    /**
     * [existing] with [added] put on the end, skipping names already there
     * (ignoring case and spaces at the ends), so asking twice doesn't list a
     * drink twice. The first of a repeated name wins.
     */
    fun merge(existing: List<DrinkPairing>, added: List<DrinkPairing>): List<DrinkPairing> {
        val seen = mutableSetOf<String>()
        return (existing + added).filter { seen.add(key(it.name)) }
    }

    /** [pairings] without repeated names, as a replacement list is stored. */
    fun distinct(pairings: List<DrinkPairing>): List<DrinkPairing> = merge(emptyList(), pairings)

    private fun key(name: String) = name.trim().lowercase()
}
