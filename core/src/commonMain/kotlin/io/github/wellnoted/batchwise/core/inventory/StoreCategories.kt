package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.InventoryItem

/**
 * Where a thing is found in a shop, and so the filter chips of the kitchen screen, the
 * aisles of a shopping list and the fallback icon of an item. Declaration order is the
 * display order. The enum names are stored (household overrides, tool arguments), so
 * never rename one; add new ones at the end of the list before [OTHER] only if the order matters.
 */
enum class StoreCategory(val label: String, val emoji: String) {
    PRODUCE("Produce", "🥬"),
    MEAT("Meat", "🥩"),
    SEAFOOD("Seafood", "🐟"),
    DAIRY_EGGS("Dairy and eggs", "🥛"),
    DELI("Deli and prepared", "🥪"),
    BAKERY("Bakery and bread", "🍞"),
    FROZEN("Frozen", "🧊"),
    PANTRY("Pantry and dry goods", "🌾"),
    CANNED("Canned and jarred", "🥫"),
    SPICES_BAKING("Spices and baking", "🧂"),
    OILS_CONDIMENTS("Oils and condiments", "🫒"),
    BEVERAGES("Beverages", "🥤"),
    ALCOHOL("Alcohol", "🍷"),
    SNACKS("Snacks and sweets", "🍪"),
    ASIAN("Asian", "🥢"),
    LATIN("Mexican and Latin", "🌮"),
    HOUSEHOLD("Household and non-food", "🧻"),
    OTHER("Other", "🛒");

    /** The stable id: what is stored and what tools take. */
    val id: String get() = name

    companion object {
        fun fromId(id: String?): StoreCategory? = id?.trim()?.let { t -> entries.firstOrNull { it.name.equals(t, ignoreCase = true) } }
    }
}

/**
 * A category and how it was reached: `override`, `food`, `kind`, `name` or `default`. When a person put the item in a
 * category the household made, [customId] names it and [category] is where the rules alone would have put it.
 */
data class StoreCategoryResult(val category: StoreCategory, val source: String, val customId: String? = null) {
    /** The id to show: a household-made category's when a person put the item there, else the built-in's. */
    val id: String get() = customId ?: category.id
}

/**
 * The single place that says which [StoreCategory] something is. Pure and table driven.
 * First that fires wins:
 *
 * 1. the household's override for the item, then for its food (`override`);
 * 2. name rules for edge cases and form words, read on the item's name then the food's (`name`);
 * 3. the food's hand-set or generated aisle ([Food.storeSection]) (`food`);
 * 4. the shelf-life kind, by its id so kinds added later need no change here (`kind`);
 * 5. the food's own group, a USDA food group or the categories of a scanned product (`food`);
 * 6. general name words (`name`);
 * 7. [StoreCategory.OTHER] (`default`).
 *
 * Name rules go first because the groups are coarse: USDA files tofu with legumes, wine with
 * beverages and leavening agents with baked products.
 */
object StoreCategories {
    fun itemKey(itemId: String) = "item:$itemId"
    fun foodKey(foodId: String) = "food:$foodId"

    /** Which override applies to [item]: its own, else its food's. Null when none. */
    fun overrideFor(overrides: Map<String, String>, item: InventoryItem?, foodId: String? = item?.foodId): StoreCategory? =
        overrideIdFor(overrides, item, foodId, emptySet())?.let { StoreCategory.fromId(it) }

    /** As [overrideFor], also accepting the household-made category ids in [customIds]; returns the canonical id. */
    fun overrideIdFor(overrides: Map<String, String>, item: InventoryItem?, foodId: String?, customIds: Set<String>): String? {
        fun valid(raw: String?): String? = raw?.let { StoreCategory.fromId(it)?.id ?: it.takeIf { c -> c in customIds } }
        return item?.let { valid(overrides[itemKey(it.id)]) } ?: foodId?.let { valid(overrides[foodKey(it)]) }
    }

    fun of(
        item: InventoryItem? = null,
        food: Food? = null,
        kind: ShelfCategory? = null,
        name: String? = null,
        overrides: Map<String, String> = emptyMap(),
        asianStore: Boolean = false,
    ): StoreCategory = classify(item, food, kind?.name, name, overrides, asianStore).category

    /** As [of], with the rule that decided it. [kindId] is a [ShelfCategory] name; one this version doesn't know counts as no kind. */
    fun classify(
        item: InventoryItem? = null,
        food: Food? = null,
        kindId: String? = null,
        name: String? = null,
        overrides: Map<String, String> = emptyMap(),
        asianStore: Boolean = false,
        customIds: Set<String> = emptySet(),
    ): StoreCategoryResult {
        val byRules = byRules(item, food, kindId, name, asianStore)
        val chosen = overrideIdFor(overrides, item, item?.foodId ?: food?.id, customIds) ?: return byRules
        return StoreCategory.fromId(chosen)?.let { StoreCategoryResult(it, "override") } ?: StoreCategoryResult(byRules.category, "override", chosen)
    }

    private fun byRules(item: InventoryItem?, food: Food?, kindId: String?, name: String?, asianStore: Boolean): StoreCategoryResult {
        val names = listOfNotNull(item?.name, name, food?.name).filter { it.isNotBlank() }.distinct()
        for (n in names) rule(NAME_RULES, n)?.let { return StoreCategoryResult(it, "name") }
        food?.storeSection?.let { fromSection(it) }?.let { return StoreCategoryResult(it, "food") }
        kindId?.let { KINDS[it] }?.let { return StoreCategoryResult(it, "kind") }
        food?.let { groupOf(it.category) }?.let { c ->
            // A store that stocks mostly one cuisine's goods: dry and packaged things from there are that cuisine's.
            val asian = asianStore && c in PACKAGED
            return StoreCategoryResult(if (asian) StoreCategory.ASIAN else c, "food")
        }
        for (n in names) rule(GENERAL_RULES, n)?.let { return StoreCategoryResult(it, "name") }
        return StoreCategoryResult(StoreCategory.OTHER, "default")
    }

    /** The category of a USDA food group or the `;`/`,`-separated categories of a scanned product, or null. */
    fun groupOf(group: String?): StoreCategory? {
        if (group.isNullOrBlank()) return null
        USDA_GROUPS[group.trim().lowercase()]?.let { return it }
        // A scanned product lists its categories broad to narrow: the narrowest that says something wins.
        return group.split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }.asReversed().firstNotNullOfOrNull { seg ->
            USDA_GROUPS[seg.lowercase()] ?: rule(OFF_GROUPS, seg)
        }
    }

    /** The category an older free-text aisle ([Food.storeSection]) stands for, or null for one this doesn't know. */
    fun fromSection(section: String): StoreCategory? =
        StoreCategory.fromId(section) ?: StoreCategory.entries.firstOrNull { it.label.equals(section.trim(), ignoreCase = true) }
            ?: SECTIONS[section.trim().lowercase()]

    /** The kind's category by id, or null for a kind not in the table (treated as unknown). */
    fun ofKindId(id: String): StoreCategory? = KINDS[id]

    private fun rule(rules: List<Pair<Regex, StoreCategory>>, text: String) = rules.firstOrNull { it.first.containsMatchIn(text) }?.second

    private fun words(vararg w: String) = Regex("""\b(${w.joinToString("|")})\b""", RegexOption.IGNORE_CASE)

    /** Packaged categories a cuisine store's goods fall into by default (never fresh produce, meat or seafood). */
    private val PACKAGED = setOf(
        StoreCategory.PANTRY, StoreCategory.CANNED, StoreCategory.SPICES_BAKING, StoreCategory.OILS_CONDIMENTS, StoreCategory.SNACKS,
    )

    private val KINDS: Map<String, StoreCategory> = buildMap {
        fun put(c: StoreCategory, vararg ids: String) = ids.forEach { put(it, c) }
        put(StoreCategory.PRODUCE, "LEAFY_GREENS", "FRESH_HERBS", "BERRIES", "ROOT_VEG", "VEGETABLES", "FRUIT", "MUSHROOMS", "ROOT_FRIDGE")
        put(StoreCategory.MEAT, "RAW_POULTRY", "GROUND_MEAT", "RAW_MEAT")
        put(StoreCategory.SEAFOOD, "RAW_FISH")
        put(
            StoreCategory.DAIRY_EGGS, "MILK", "PLANT_MILK", "YOGURT", "CULTURED_DAIRY", "SOFT_CHEESE", "HARD_CHEESE", "SEMI_HARD_CHEESE", "BUTTER", "EGGS",
        )
        put(StoreCategory.DELI, "CURED_MEAT", "TOFU", "COOKED", "SOUP_PREPARED", "LEFTOVERS")
        put(StoreCategory.BAKERY, "BREAD")
        put(StoreCategory.FROZEN, "FROZEN")
        put(StoreCategory.PANTRY, "DRY_GOODS", "FLOUR_MEAL", "NUTS", "SWEETS", "SUGAR_HONEY")
        put(StoreCategory.CANNED, "CANNED", "FERMENTED_PICKLED")
        put(StoreCategory.SPICES_BAKING, "SPICES", "BAKING_AGENTS")
        put(StoreCategory.OILS_CONDIMENTS, "OILS", "CONDIMENTS")
        put(StoreCategory.BEVERAGES, "BEVERAGES", "SODA_WATER")
        put(StoreCategory.ALCOHOL, "WINE", "WINE_BOX", "BEER_CIDER", "ALCOHOL_SPIRITS")
        put(StoreCategory.SNACKS, "SNACKS")
        // OTHER says nothing, so it is left out: the food's group and the name get their turn.
    }

    /** The legacy free-text aisles ([io.github.wellnoted.batchwise.core.food.UsdaFoods.sectionFor] used to write these). */
    private val SECTIONS: Map<String, StoreCategory> = mapOf(
        "produce" to StoreCategory.PRODUCE,
        "meat" to StoreCategory.MEAT,
        "seafood" to StoreCategory.SEAFOOD,
        "dairy & eggs" to StoreCategory.DAIRY_EGGS,
        "dairy" to StoreCategory.DAIRY_EGGS,
        "bakery" to StoreCategory.BAKERY,
        "grains" to StoreCategory.PANTRY,
        "grains, pasta & cereal" to StoreCategory.PANTRY,
        "pantry" to StoreCategory.PANTRY,
        "spices" to StoreCategory.SPICES_BAKING,
        "oils & condiments" to StoreCategory.OILS_CONDIMENTS,
        "nuts & seeds" to StoreCategory.PANTRY,
        "canned & dry goods" to StoreCategory.CANNED,
        "beverages" to StoreCategory.BEVERAGES,
        "snacks & sweets" to StoreCategory.SNACKS,
        "international" to StoreCategory.ASIAN,
        "frozen" to StoreCategory.FROZEN,
        "deli" to StoreCategory.DELI,
        "household" to StoreCategory.HOUSEHOLD,
    )

    private val USDA_GROUPS: Map<String, StoreCategory> = buildMap {
        fun put(c: StoreCategory, vararg names: String) = names.forEach { put(it.lowercase(), c) }
        put(StoreCategory.PRODUCE, "Vegetables and Vegetable Products", "Fruits and Fruit Juices")
        put(StoreCategory.MEAT, "Beef Products", "Pork Products", "Poultry Products", "Lamb, Veal, and Game Products")
        put(StoreCategory.DELI, "Sausages and Luncheon Meats", "Fast Foods", "Restaurant Foods", "Meals, Entrees, and Side Dishes")
        put(StoreCategory.SEAFOOD, "Finfish and Shellfish Products")
        put(StoreCategory.DAIRY_EGGS, "Dairy and Egg Products")
        put(StoreCategory.BAKERY, "Baked Products")
        put(StoreCategory.PANTRY, "Cereal Grains and Pasta", "Legumes and Legume Products", "Breakfast Cereals", "Nut and Seed Products")
        put(StoreCategory.SPICES_BAKING, "Spices and Herbs")
        put(StoreCategory.OILS_CONDIMENTS, "Fats and Oils", "Soups, Sauces, and Gravies")
        put(StoreCategory.BEVERAGES, "Beverages")
        put(StoreCategory.SNACKS, "Sweets", "Snacks")
        put(StoreCategory.OTHER, "Baby Foods", "American Indian/Alaska Native Foods")
    }

    // The categories of a scanned (Open Food Facts) product, lower-case tags.
    private val OFF_GROUPS: List<Pair<Regex, StoreCategory>> = listOf(
        words("frozen( foods?)?", "ice creams?") to StoreCategory.FROZEN,
        words("alcoholic beverages?", "wines?", "beers?", "spirits") to StoreCategory.ALCOHOL,
        words("canned( foods?)?", "conserves") to StoreCategory.CANNED,
        words("meats?", "poultr(y|ies)", "beef", "pork") to StoreCategory.MEAT,
        words("seafood", "fishes", "fish") to StoreCategory.SEAFOOD,
        words("dair(y|ies)", "milks?", "cheeses", "yogurts?", "eggs", "dairy substitutes") to StoreCategory.DAIRY_EGGS,
        words("fruits?", "vegetables?", "fresh( foods)?") to StoreCategory.PRODUCE,
        words("breads?", "bakery") to StoreCategory.BAKERY,
        words("cereals?", "pastas?", "rices?", "flours?", "legumes?", "nuts?") to StoreCategory.PANTRY,
        words("sauces?", "condiments", "oils?", "fats") to StoreCategory.OILS_CONDIMENTS,
        words("spices?", "herbs") to StoreCategory.SPICES_BAKING,
        words("snacks?", "sweets?", "chocolates?", "biscuits?", "confectioneries") to StoreCategory.SNACKS,
        words("beverages?", "drinks?", "juices?", "waters?", "sodas?") to StoreCategory.BEVERAGES,
        words("meals?", "prepared (foods|meals)") to StoreCategory.DELI,
    )

    // Not an alcohol, whatever the words say: checked in NAME_RULES before the alcohol rule.
    private val NOT_ALCOHOL = words("non-?alcoholic", "alcohol-free", "root beer", "ginger (beer|ale)", "birch beer", "malt (beverage|drink)")

    // Item form and edge cases, most specific first. The first that matches wins.
    private val NAME_RULES: List<Pair<Regex, StoreCategory>> = listOf(
        words("aluminum foil", "foil", "parchment( paper)?", "wax paper", "baking paper", "paper towels?", "napkins?", "trash bags?", "garbage bags?",
            "(sandwich|freezer|storage|zip-?lock|produce) bags?", "plastic wrap", "cling wrap", "dish soap", "detergent", "sponges?", "toothpaste") to StoreCategory.HOUSEHOLD,
        words("frozen", "ice cream", "ice pops?", "popsicles?", "gelato", "sorbet") to StoreCategory.FROZEN,
        NOT_ALCOHOL to StoreCategory.BEVERAGES,
        words("lime juice", "lemon juice") to StoreCategory.PRODUCE,
        // Asian staples (fish sauce and soy sauce before the generic sauce rule; rice noodles before pasta).
        words(
            "kimchi", "gochujang", "gochugaru", "doenjang", "miso", "soy sauce", "tamari", "coconut aminos", "fish sauce", "oyster sauce", "hoisin",
            "sriracha", "sambal", "curry pastes?", "(red|green|yellow|thai) curry", "sesame oil", "rice vinegar", "rice wine", "mirin", "shaoxing",
            "rice noodles?", "rice paper", "vermicelli", "ramen", "udon", "soba", "nori", "dashi", "furikake", "wasabi", "bean paste", "chili crisp", "chili oil",
        ) to StoreCategory.ASIAN,
        words(
            "masa( harina)?", "tamales?", "adobo", "chipotles?", "(ancho|guajillo|pasilla|arbol) (chil(i|e|li)e?s?|peppers?)?", "dried chil(i|e|li)e?s?",
            "plantains?", "corn tortillas?", "salsa verde", "tomatillos?", "refried beans",
        ) to StoreCategory.LATIN,
        words("chips", "crackers?", "pretzels?", "popcorn", "cookies?", "candy", "candies") to StoreCategory.SNACKS,
        words("tortillas?", "pitas?", "naan", "bagels?", "english muffins?") to StoreCategory.BAKERY,
        words("tofu", "tempeh", "seitan") to StoreCategory.DELI,
        // Leavening and baking supplies; flour before bread, breadcrumbs before bread.
        words("(active dry |instant |nutritional |dry )?yeast", "baking powder", "baking soda", "bicarbonate of soda", "cream of tartar", "gelatin", "cornstarch", "corn starch",
            "arrowroot", "extract", "cocoa( powder)?", "food coloring", "sprinkles") to StoreCategory.SPICES_BAKING,
        // Hard alcohol: a hard seltzer is a drink with alcohol; wine vinegar and the like are not drinks (see the vinegar rule below).
        words("hard (seltzer|cider|lemonade)", "cooking wine") to StoreCategory.ALCOHOL,
        words("(wine|sherry|balsamic|cider|champagne|rice|malt|apple cider) vinegar", "vinegar", "cooking spray") to StoreCategory.OILS_CONDIMENTS,
        words(
            "wines?", "beers?", "ales?", "lagers?", "stouts?", "ipa", "porter", "meads?", "liquors?", "liqueurs?", "spirits?", "vodka", "rum", "gin",
            "whisk(e)?y", "scotch", "bourbon", "tequila", "mezcal", "brandy", "cognac", "vermouth", "sherry", "marsala", "champagne", "prosecco", "sake", "soju",
            "schnapps", "amaretto", "kahlua", "triple sec", "cointreau", "limoncello", "absinthe", "ouzo", "grappa", "bitters", "alcoholic",
            "pinot( noir| grigio)?", "merlot", "cabernet", "chardonnay", "sauvignon", "riesling", "malbec", "zinfandel", "shiraz", "syrah", "moscato", "ros[eé]",
            "redbreast", "glenlivet", "bombay sapphire", "tanqueray", "smirnoff", "absolut", "jameson", "jack daniel'?s?", "johnnie walker", "maker'?s mark",
            "jim beam", "sam adams", "samuel adams", "budweiser", "heineken", "corona", "guinness", "modelo", "stella artois", "black box",
        ) to StoreCategory.ALCOHOL,
        words("seltzers?", "sparkling water", "ciders?", "mineral water", "bottled water", "coconut water", "club soda", "tonic", "soda(?! bread)", "sodas", "kombucha", "juices?",
            "coffee", "teas?", "energy drinks?", "lemonade", "kool-?aid", "gatorade") to StoreCategory.BEVERAGES,
        // Plant milks sit with dairy; coconut milk is a can.
        words("coconut (milk|cream)", "evaporated milk", "condensed milk") to StoreCategory.CANNED,
        words("(oat|almond|soy|soya|rice|cashew|hemp|pea|plant|nut)[- ]?(milk|beverage|drink)", "oat ?milk", "creamer", "milk substitute") to StoreCategory.DAIRY_EGGS,
        words("(\\w+ )?flours?", "cornmeal", "bread ?crumbs?", "panko", "butter beans?") to StoreCategory.PANTRY,
        // Jarred and canned, and things sold in a liquid. Before the oils and sauces so "tuna in oil" is a can.
        words("canned", "tinned", "jarred", "in (water|brine|oil|juice|syrup|sauce)", "marinara", "pasta sauce", "spaghetti sauce", "tomato (sauce|paste|puree)", "passata",
            "applesauce", "soups?", "broth", "stock", "bouillon", "(peanut|almond|cashew|sunflower|nut|seed) butter", "tahini") to StoreCategory.CANNED,
        words("(hot|chil(i|e|li)|pepper|buffalo|bbq|barbecue|steak|worcestershire|taco|enchilada|cocktail|tartar|ranch) sauces?", "red ?hot", "tabasco", "sauces?", "ketchup", "mustard",
            "mayo", "mayonnaise", "salsa", "dressings?", "vinaigrette", "relish", "marinades?", "jam", "jelly", "chutney", "pesto", "oils?") to StoreCategory.OILS_CONDIMENTS,
        words("olives?", "pickles?", "pickled", "sauerkraut", "capers?", "gherkins?", "cornichons?", "artichoke hearts?", "roasted red peppers?") to StoreCategory.CANNED,
        words("(egg )?noodles?", "pasta", "spaghetti", "penne", "macaroni", "couscous", "oatmeal", "rolled oats", "granola") to StoreCategory.PANTRY,
    )

    // Looser words, used only when nothing else said anything.
    private val GENERAL_RULES: List<Pair<Regex, StoreCategory>> = listOf(
        words("chicken", "turkey", "duck", "beef", "steaks?", "pork", "lamb", "veal", "ribs", "brisket", "mince") to StoreCategory.MEAT,
        words("fish", "salmon", "tuna", "cod", "shrimp", "prawns?", "crab", "scallops?", "seafood") to StoreCategory.SEAFOOD,
        words("bacon", "sausages?", "ham", "salami", "pepperoni", "hot dogs?", "deli", "hummus") to StoreCategory.DELI,
        words("milk", "cream", "cheeses?", "yogh?urts?", "butter", "eggs?") to StoreCategory.DAIRY_EGGS,
        words("bread", "tortillas?", "bagels?", "buns?", "pitas?", "naan") to StoreCategory.BAKERY,
        words("chips", "crackers?", "cookies?", "candy", "chocolate", "pretzels?", "popcorn") to StoreCategory.SNACKS,
        words("rice", "beans?", "lentils?", "chickpeas?", "nuts?", "seeds?", "sugar", "honey", "syrup") to StoreCategory.PANTRY,
        words("salt", "pepper", "spices?", "herbs?", "seasoning", "cumin", "paprika", "cinnamon") to StoreCategory.SPICES_BAKING,
        words(
            "fruits?", "vegetables?", "veg", "salads?", "lettuce", "spinach", "kale", "apples?", "bananas?", "oranges?", "lemons?", "limes?", "berr(y|ies)", "[a-z]+berr(y|ies)",
            "tomato(es)?", "onions?", "garlic", "potato(es)?", "carrots?", "peppers?", "mushrooms?", "cucumbers?", "broccoli", "cabbage", "avocados?", "ginger",
        ) to StoreCategory.PRODUCE,
    )
}
