package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.units.MeasureUnit

/** Rough keeping times in days. Null means it isn't kept that way. [opened] caps the time once it's open. */
data class KeepDays(val pantry: Int?, val fridge: Int?, val freezer: Int?, val opened: Int? = null) {
    fun at(location: StorageLocation): Int? = when (location) {
        StorageLocation.FRIDGE -> fridge
        StorageLocation.FREEZER -> freezer
        StorageLocation.PANTRY, StorageLocation.OTHER -> pantry
    }
}

/**
 * Kinds of food by how they keep. The days are deliberately cautious round
 * figures: estimates to flag things for using up, not a promise. A person's
 * date ([InventoryItem.expires]) or a food's own [Food.fridgeDays]/[Food.freezerDays]
 * always wins. [usual] is where it goes when it comes home.
 *
 * Where each figure comes from is in docs/SHELF_LIFE_SOURCES.md. The enum
 * names are stable ids (other code and stored overrides may refer to them):
 * never rename one, only add.
 *
 * [freezesWell] is whether freezing it is a good idea at all, which is what
 * `canFreeze` and freezer suggestions follow; a kind can still have freezer
 * days for someone who freezes it anyway. [keeps] means it doesn't spoil if
 * kept sealed and dry or in a bottle, so it gets no date. [openedKeepIn] is
 * where it belongs once opened, for a hint when it's open in the pantry.
 */
enum class ShelfCategory(
    val label: String,
    val days: KeepDays,
    val usual: StorageLocation,
    val freezesWell: Boolean = true,
    val keeps: Boolean = false,
    val openedKeepIn: StorageLocation? = null,
) {
    LEAFY_GREENS("leafy greens", KeepDays(null, 5, 240, opened = 3), StorageLocation.FRIDGE),
    FRESH_HERBS("fresh herbs", KeepDays(null, 7, 180), StorageLocation.FRIDGE),
    BERRIES("berries and soft fruit", KeepDays(1, 4, 240), StorageLocation.FRIDGE),
    ROOT_VEG("potatoes, onions and roots", KeepDays(30, 30, 240), StorageLocation.PANTRY, freezesWell = false),
    VEGETABLES("vegetables", KeepDays(null, 7, 240), StorageLocation.FRIDGE, freezesWell = false),
    FRUIT("fruit", KeepDays(5, 21, 240), StorageLocation.PANTRY, freezesWell = false),
    MILK("milk and cream", KeepDays(null, 7, 90, opened = 7), StorageLocation.FRIDGE),
    YOGURT("yogurt", KeepDays(null, 14, 60, opened = 7), StorageLocation.FRIDGE),
    SOFT_CHEESE("soft cheese", KeepDays(null, 10, 90, opened = 7), StorageLocation.FRIDGE),
    HARD_CHEESE("hard cheese", KeepDays(null, 90, 180, opened = 28), StorageLocation.FRIDGE),
    BUTTER("butter", KeepDays(null, 60, 270, opened = 30), StorageLocation.FRIDGE),
    EGGS("eggs", KeepDays(null, 28, 365), StorageLocation.FRIDGE, freezesWell = false),
    RAW_POULTRY("raw poultry", KeepDays(null, 2, 270), StorageLocation.FRIDGE),
    GROUND_MEAT("ground meat", KeepDays(null, 2, 120), StorageLocation.FRIDGE),
    RAW_MEAT("raw meat", KeepDays(null, 4, 180), StorageLocation.FRIDGE),
    RAW_FISH("raw fish and seafood", KeepDays(null, 2, 180), StorageLocation.FRIDGE),
    CURED_MEAT("bacon, sausages and deli meat", KeepDays(null, 7, 60, opened = 5), StorageLocation.FRIDGE),
    TOFU("tofu and tempeh", KeepDays(null, 30, 150, opened = 4), StorageLocation.FRIDGE),
    COOKED("cooked food", KeepDays(null, 4, 90), StorageLocation.FRIDGE),
    BREAD("bread and tortillas", KeepDays(5, 10, 90), StorageLocation.PANTRY),
    CANNED("canned and jarred food", KeepDays(730, 730, null, opened = 4), StorageLocation.PANTRY, openedKeepIn = StorageLocation.FRIDGE),
    DRY_GOODS("rice, pasta and dried beans", KeepDays(365, 365, 365, opened = 180), StorageLocation.PANTRY, freezesWell = false),
    CONDIMENTS("sauces and condiments", KeepDays(365, 365, null, opened = 60), StorageLocation.PANTRY),
    OILS("oils and vinegar", KeepDays(365, 365, null, opened = 180), StorageLocation.PANTRY),
    SPICES("spices and dried herbs", KeepDays(730, 730, null, opened = 365), StorageLocation.PANTRY),
    NUTS("nuts and seeds", KeepDays(180, 365, 365, opened = 90), StorageLocation.PANTRY),
    SNACKS("snacks, crackers and cereal", KeepDays(120, 120, null, opened = 21), StorageLocation.PANTRY),
    SWEETS("syrup, molasses and chocolate", KeepDays(730, 730, null, opened = 365), StorageLocation.PANTRY),
    BEVERAGES("drinks and juice", KeepDays(270, 270, null, opened = 7), StorageLocation.PANTRY),
    FROZEN("frozen food", KeepDays(null, 2, 240), StorageLocation.FREEZER),
    LEFTOVERS("leftovers", KeepDays(null, 4, 90), StorageLocation.FRIDGE),
    OTHER("food", KeepDays(90, 7, 180, opened = 14), StorageLocation.PANTRY, freezesWell = false),

    // Added with the expiry rules (see docs/SHELF_LIFE_SOURCES.md for each figure's source).
    FERMENTED_PICKLED("pickled and fermented food", KeepDays(365, 90, null, opened = 60), StorageLocation.FRIDGE, freezesWell = false, openedKeepIn = StorageLocation.FRIDGE),
    BAKING_AGENTS("yeast and baking powder", KeepDays(365, 365, 365, opened = 180), StorageLocation.PANTRY, freezesWell = false),
    FLOUR_MEAL("flour and meal", KeepDays(180, 365, 365, opened = 180), StorageLocation.PANTRY, freezesWell = false),
    PLANT_MILK("plant milk", KeepDays(180, 14, null, opened = 7), StorageLocation.FRIDGE, freezesWell = false, openedKeepIn = StorageLocation.FRIDGE),
    CULTURED_DAIRY("sour cream and cream cheese", KeepDays(null, 14, null, opened = 10), StorageLocation.FRIDGE, freezesWell = false),
    MUSHROOMS("mushrooms", KeepDays(null, 7, 180), StorageLocation.FRIDGE, freezesWell = false),
    ROOT_FRIDGE("carrots and other fridge roots", KeepDays(null, 14, 240), StorageLocation.FRIDGE, freezesWell = false),
    ALCOHOL_SPIRITS("spirits and liqueurs", KeepDays(null, null, null), StorageLocation.PANTRY, freezesWell = false, keeps = true),
    WINE("wine", KeepDays(730, 730, null, opened = 5), StorageLocation.PANTRY, freezesWell = false, openedKeepIn = StorageLocation.FRIDGE),
    WINE_BOX("boxed wine", KeepDays(365, 365, null, opened = 28), StorageLocation.PANTRY, freezesWell = false, openedKeepIn = StorageLocation.FRIDGE),
    BEER_CIDER("beer and cider", KeepDays(180, 180, null, opened = 1), StorageLocation.PANTRY, freezesWell = false),
    SODA_WATER("soda and sparkling water", KeepDays(270, 270, null, opened = 3), StorageLocation.PANTRY, freezesWell = false),
    SUGAR_HONEY("sugar and honey", KeepDays(null, null, null), StorageLocation.PANTRY, freezesWell = false, keeps = true),
}

/** When something should be used by, and how that was worked out. */
data class UseBy(
    /** Null when nothing is known (no date was given and it was added before dates were kept) or it doesn't spoil (basis "keeps"). */
    val date: IsoDate?,
    /** False only for a date a person gave or that was printed on the pack. */
    val estimated: Boolean,
    /**
     * "given", "estimate" (someone's guess), "opened", or where it's kept ("fridge", "freezer", "pantry"); "keeps" with no date
     * for things that don't spoil (sugar, honey, spirits); "unknown" with no date,
     * "in progress" for a batch still being made and "ongoing" for one kept going, like a starter.
     */
    val basis: String,
    val category: ShelfCategory,
    /** Advice when the place doesn't suit the food, e.g. raw chicken in the pantry. */
    val hint: String? = null,
) {
    fun daysLeft(today: IsoDate): Int? = date?.let { IsoDates.daysBetween(today, it) }
}

/**
 * Shelf-life estimates, so nobody is asked for a date. An item keeps for its
 * kind's days in its current place, counted from when it went there; once
 * opened, the opened limit applies too. Leftovers use their recipe's storage.
 */
object ShelfLife {
    /** Whole words or phrases, so "eggs" isn't found in "eggplant". */
    private fun words(vararg w: String) = Regex("""\b(${w.joinToString("|")})\b""", RegexOption.IGNORE_CASE)

    // What the name says it's been done to wins over what it's made of.
    private val PREPARED: List<Pair<Regex, ShelfCategory>> = listOf(
        words("frozen", "ice cream", "ice pops?") to ShelfCategory.FROZEN,
        words("leftovers?", "cooked", "roasted", "grilled", "braised", "rotisserie") to ShelfCategory.COOKED,
    )

    // Checked in order; the first that matches wins. What the item *is* comes before what it's flavoured
    // with or made from: specific product forms (flour, yeast, jarred pickles, wine, plant milk) first,
    // then the ingredient words.
    private val RULES: List<Pair<Regex, ShelfCategory>> = listOf(
        // Product forms that ingredient words would otherwise hijack.
        words(
            "kimchi", "sauerkraut", "pickles?", "pickled", "gherkins?", "cornichons?", "giardiniera", "capers?", "olives", "olive (salad|tapenade)",
            "brined", "in brine", "(minced|crushed|chopped|jarred) garlic", "garlic in (water|oil|brine)",
        ) to ShelfCategory.FERMENTED_PICKLED,
        words("cooking wine", "rice wine", "shaoxing( wine)?", "mirin") to ShelfCategory.CONDIMENTS,
        words("wine vinegar", "cider vinegar") to ShelfCategory.OILS,
        words("sugar snap( peas?)?", "snap peas?") to ShelfCategory.VEGETABLES,
        words("butter beans?") to ShelfCategory.DRY_GOODS,
        words("flours?", "cornmeal", "masa( harina)?", "breadcrumbs?", "panko", "semolina") to ShelfCategory.FLOUR_MEAL,
        words("yeast", "baking (powder|soda)", "bicarbonate of soda", "cream of tartar", "gelatin", "leavening agents?") to ShelfCategory.BAKING_AGENTS,
        // Alcohol: ginger beer and root beer are soda, hard seltzer is beer.
        words("root beer", "ginger (beer|ale)") to ShelfCategory.SODA_WATER,
        words("hard seltzer", "hard cider", "ciders?", "beers?", "lagers?", "ales?", "ipas?", "stouts?", "porters?", "pilsners?") to ShelfCategory.BEER_CIDER,
        words("(bag.in.)?box(ed)? wine", "wine (in a )?box", "bag.in.box", "black box") to ShelfCategory.WINE_BOX,
        words(
            "wines?", "pinot noir", "pinot grigio", "cabernet( sauvignon)?", "merlot", "chardonnay", "sauvignon blanc", "riesling", "malbec",
            "prosecco", "champagne", "chianti", "zinfandel",
        ) to ShelfCategory.WINE,
        words(
            "whisk(e)?ys?", "bourbon", "gin", "vodka", "rum", "tequila", "mezcal", "brandy", "cognac", "liqueurs?", "amaretto", "schnapps",
        ) to ShelfCategory.ALCOHOL_SPIRITS,
        words(
            "canned", "tinned", "cans? of", "jarred", "coconut milk", "evaporated milk", "condensed milk", "marinara", "pasta sauce",
            "spaghetti sauce", "tomato sauce", "cream of (mushroom|chicken|celery)",
        ) to ShelfCategory.CANNED,
        words("peanut butter", "almond butter", "nut butter", "tahini") to ShelfCategory.NUTS,
        words(
            "dried (herbs|basil|oregano|thyme|parsley|dill|mint|rosemary|sage|chil(i|e|li)e?s?)",
            "ground (cumin|cinnamon|coriander|ginger|nutmeg|cloves|paprika|turmeric|cardamom|allspice)",
            "garlic powder", "onion powder", "chil(i|e|li) powder", "curry powder", "black pepper", "white pepper", "peppercorns",
            "red pepper flakes", "cayenne", "salt", "cumin", "paprika", "cinnamon", "oregano", "turmeric", "nutmeg", "seasoning",
            "bay leaf", "bay leaves", "spices?",
        ) to ShelfCategory.SPICES,
        words(
            "ketchup", "mustard", "mayo", "mayonnaise", "sauces?", "salsa", "pastes?", "pesto", "dressings?", "relish", "jam", "jelly",
            "chutney", "hummus", "stock", "broth", "gochujang", "miso", "sriracha", "vinaigrette", "marinade",
        ) to ShelfCategory.CONDIMENTS,
        words(
            "seltzer", "club soda", "soda", "tonic( water)?", "sparkling (water|mineral water)", "mineral water", "bottled water", "spring water", "cola",
        ) to ShelfCategory.SODA_WATER,
        words("juices?", "coffee", "teas?", "kombucha") to ShelfCategory.BEVERAGES,
        words("oils?", "vinegar", "cooking spray") to ShelfCategory.OILS,
        words("ground (beef|pork|turkey|chicken|lamb|meat)", "mince", "minced (beef|pork|lamb|meat)", "burger patt(y|ies)") to ShelfCategory.GROUND_MEAT,
        words("bacon", "sausages?", "ham", "salami", "pepperoni", "prosciutto", "deli( meat)?", "hot dogs?", "chorizo", "pancetta", "luncheon meat") to ShelfCategory.CURED_MEAT,
        words("chicken", "turkey", "duck", "poultry") to ShelfCategory.RAW_POULTRY,
        words("beef", "steaks?", "pork", "lamb", "veal", "venison", "chops?", "ribs", "brisket") to ShelfCategory.RAW_MEAT,
        words("salmon", "tuna steaks?", "cod", "tilapia", "shrimp", "prawns?", "fish", "scallops?", "crab", "mussels?", "clams?", "seafood", "halibut", "trout") to ShelfCategory.RAW_FISH,
        words("tofu", "tempeh", "seitan") to ShelfCategory.TOFU,
        words("sour cream", "cream cheese", "cr(e|è)me fra(i|î)che", "cottage cheese") to ShelfCategory.CULTURED_DAIRY,
        words("parmesan", "parmigiano", "cheddar", "gouda", "gruyere", "pecorino", "hard cheese", "manchego", "asiago") to ShelfCategory.HARD_CHEESE,
        words("cheeses?", "mozzarella", "feta", "ricotta", "brie", "paneer", "mascarpone", "halloumi") to ShelfCategory.SOFT_CHEESE,
        words("yogh?urts?", "skyr") to ShelfCategory.YOGURT,
        words("(oat|almond|soy|soya|coconut|cashew|rice|pea|hemp|macadamia|nut|plant.based) milk", "soymilk", "oat ?milk", "oat drink") to ShelfCategory.PLANT_MILK,
        words("milk", "cream", "half and half", "half-and-half", "buttermilk", "kefir") to ShelfCategory.MILK,
        words("butter", "ghee", "margarine") to ShelfCategory.BUTTER,
        words("eggs?") to ShelfCategory.EGGS,
        words("spinach", "lettuce", "arugula", "rocket", "kale", "chard", "salads?", "greens", "bok choy", "mesclun") to ShelfCategory.LEAFY_GREENS,
        words("(spring|green) onions?", "scallions?") to ShelfCategory.VEGETABLES,
        words("basil", "cilantro", "coriander", "parsley", "mint", "dill", "chives", "rosemary", "sage", "thyme", "fresh herbs") to ShelfCategory.FRESH_HERBS,
        words(
            "berr(y|ies)", "strawberr(y|ies)", "raspberr(y|ies)", "blueberr(y|ies)", "blackberr(y|ies)", "cranberr(y|ies)", "cherr(y|ies)", "grapes?",
            "peach(es)?", "plums?", "apricots?", "figs?", "nectarines?",
        ) to ShelfCategory.BERRIES,
        words("(sweet )?potato(es)?", "yams?", "onions?", "shallots?", "garlic", "squash", "pumpkins?", "ginger") to ShelfCategory.ROOT_VEG,
        words(
            "apples?", "pears?", "oranges?", "lemons?", "limes?", "grapefruits?", "bananas?", "mangos?", "mangoes", "pineapples?",
            "melons?", "kiwis?", "avocados?", "fruits?",
        ) to ShelfCategory.FRUIT,
        words("bread", "tortillas?", "pitas?", "naans?", "bagels?", "baguettes?", "buns?", "rolls?", "wraps?", "english muffins?") to ShelfCategory.BREAD,
        words("chips", "crackers?", "cereals?", "granola", "cookies?", "pretzels?", "popcorn", "rice cakes?") to ShelfCategory.SNACKS,
        words(
            "rice", "pasta", "spaghetti", "penne", "macaroni", "noodles?", "oats", "oatmeal", "quinoa", "couscous", "lentils?",
            "dried beans", "(black|kidney|pinto|navy|cannellini|white) beans", "chickpeas", "garbanzos?", "split peas", "barley", "polenta",
        ) to ShelfCategory.DRY_GOODS,
        words("almonds?", "walnuts?", "pecans?", "cashews?", "peanuts?", "pistachios?", "hazelnuts?", "nuts", "seeds") to ShelfCategory.NUTS,
        words("sugar", "honey") to ShelfCategory.SUGAR_HONEY,
        words("syrup", "chocolate", "cocoa", "molasses") to ShelfCategory.SWEETS,
        words("mushrooms?", "shiitake", "portobellos?", "cremini", "enoki", "chanterelles?", "morels?") to ShelfCategory.MUSHROOMS,
        words("carrots?", "parsnips?", "beets?", "beetroots?", "radish(es)?", "turnips?", "rutabagas?") to ShelfCategory.ROOT_FRIDGE,
        words(
            "celery", "broccoli", "cauliflower", "peppers?", "zucchinis?", "courgettes?", "cucumbers?", "tomato(es)?",
            "cabbages?", "green beans", "beans", "peas", "corn", "asparagus", "eggplants?", "aubergines?", "leeks?",
            "okra", "sprouts", "jalape(n|ñ)os?", "chil(i|e|li)e?s?", "vegetables?", "veg", "veggies",
        ) to ShelfCategory.VEGETABLES,
    )

    // USDA food groups and Open Food Facts categories, for when the name says nothing.
    private val GROUPS: List<Pair<Regex, ShelfCategory>> = listOf(
        words("frozen( foods)?") to ShelfCategory.FROZEN,
        words("canned( foods)?", "conserves") to ShelfCategory.CANNED,
        words("fast foods", "meals, entrees, and side dishes", "restaurant foods", "meals", "prepared meals") to ShelfCategory.COOKED,
        words("sausages and luncheon meats", "cured meats", "hams", "sausages") to ShelfCategory.CURED_MEAT,
        words("poultry products", "poultries", "poultry") to ShelfCategory.RAW_POULTRY,
        words("beef products", "pork products", "lamb, veal, and game products", "meats") to ShelfCategory.RAW_MEAT,
        words("finfish and shellfish products", "fishes", "seafood") to ShelfCategory.RAW_FISH,
        words("yogurts") to ShelfCategory.YOGURT,
        words("cheeses") to ShelfCategory.SOFT_CHEESE,
        words("milks", "dairies", "dairy and egg products") to ShelfCategory.MILK,
        words("eggs") to ShelfCategory.EGGS,
        words("fruits and fruit juices", "fruits") to ShelfCategory.FRUIT,
        // Not the coarse USDA group "Vegetables and Vegetable Products" (see WEAK_GROUPS).
        Regex("""\bvegetables\b(?! and vegetable products)""", RegexOption.IGNORE_CASE) to ShelfCategory.VEGETABLES,
        words("breads") to ShelfCategory.BREAD,
        words("cereal grains and pasta", "legumes and legume products", "legumes", "pastas", "rices", "flours", "cereals and potatoes") to ShelfCategory.DRY_GOODS,
        words("fats and oils", "vegetable oils", "fats") to ShelfCategory.OILS,
        Regex("""\b(sauces(?!, and gravies)|condiments|spreads)\b""", RegexOption.IGNORE_CASE) to ShelfCategory.CONDIMENTS,
        words("spices and herbs", "spices") to ShelfCategory.SPICES,
        words("nut and seed products", "nuts") to ShelfCategory.NUTS,
        words("breakfast cereals", "snacks", "biscuits", "sweet snacks", "salty snacks") to ShelfCategory.SNACKS,
        words("sweets", "chocolates", "confectioneries", "sugars") to ShelfCategory.SWEETS,
        words("wines") to ShelfCategory.WINE,
        words("beers", "ciders") to ShelfCategory.BEER_CIDER,
        words("spirits", "liqueurs", "whiskies", "gins", "vodkas", "rums") to ShelfCategory.ALCOHOL_SPIRITS,
        words("pickles", "pickled( foods)?", "fermented( foods)?", "sauerkrauts?") to ShelfCategory.FERMENTED_PICKLED,
        words("juices") to ShelfCategory.BEVERAGES,
        words("waters", "sodas") to ShelfCategory.SODA_WATER,
    )

    // Coarse groups that hold many different things (the USDA "Baked Products" group has leavening agents
    // and bread, "Vegetables and Vegetable Products" has kimchi, olives and mushrooms, "Beverages" has wine).
    // Used only after the item's name and the food's own name have said nothing.
    private val WEAK_GROUPS: List<Pair<Regex, ShelfCategory>> = listOf(
        words("baked products") to ShelfCategory.BREAD,
        words("vegetables and vegetable products") to ShelfCategory.VEGETABLES,
        words("soups, sauces, and gravies") to ShelfCategory.CONDIMENTS,
        words("beverages") to ShelfCategory.BEVERAGES,
    )

    /**
     * The kind of food an item is, for its keeping times. What its own name
     * says it's been done to (frozen, cooked) comes first, then being counted
     * in cans, then what the name says it is, then the linked food's group
     * (most specific first; a scanned product's categories go before the
     * name), then the food's name, and last the coarse groups that hold
     * many kinds ([WEAK_GROUPS]).
     */
    fun categoryFor(item: InventoryItem, food: Food?): ShelfCategory {
        if (item.isLeftover) return ShelfCategory.LEFTOVERS
        match(PREPARED, item.name)?.let { return it }
        if (item.quantity?.unit == MeasureUnit.CAN || item.unitSize?.unit == MeasureUnit.CAN) return ShelfCategory.CANNED
        val parts = food?.category?.split(';')?.map { it.trim() }?.asReversed().orEmpty()
        val group = parts.firstNotNullOfOrNull { match(GROUPS, it) }
        // A scanned product's own categories are specific ("Canned black beans"), so they beat a guess from the name.
        if (group != null && food?.source?.kind == "off") return group
        match(RULES, item.name)?.let { return it }
        group?.let { return it }
        food?.name?.let { n -> (match(PREPARED, n) ?: match(RULES, n))?.let { return it } }
        parts.firstNotNullOfOrNull { match(WEAK_GROUPS, it) }?.let { return it }
        return ShelfCategory.OTHER
    }

    /** The category of a food alone, e.g. for where to put something just bought. */
    fun categoryFor(food: Food): ShelfCategory = categoryFor(InventoryItem("", food.name, food.id), food)

    private fun match(rules: List<Pair<Regex, ShelfCategory>>, text: String) = rules.firstOrNull { it.first.containsMatchIn(text) }?.second

    /** Keeping days for an item: its kind's, with the food's or the leftover recipe's own figures on top. */
    fun keepDays(category: ShelfCategory, food: Food?, recipe: Recipe?): KeepDays {
        var d = category.days
        if (recipe != null) {
            d = d.copy(
                fridge = recipe.storage.fridgeDays ?: d.fridge,
                freezer = recipe.storage.freezerDays ?: d.freezer,
            )
        }
        if (food != null) d = d.copy(fridge = food.fridgeDays ?: d.fridge, freezer = food.freezerDays ?: d.freezer)
        return d
    }

    /** Where to keep something just bought, by its kind. */
    fun defaultLocation(item: InventoryItem, food: Food?): StorageLocation = categoryFor(item, food).usual

    /**
     * When [item] should be used by. A given date wins; otherwise it's the
     * estimate for its kind in its current place, from the day it went there,
     * capped by the opened limit once opened. [recipe] is a leftover's recipe.
     */
    fun useBy(item: InventoryItem, food: Food?, recipe: Recipe? = null): UseBy {
        val category = categoryFor(item, food)
        // A batch being made has no use-by until it's finished; its process says what's next.
        if (item.processActive) return UseBy(null, true, if (item.inProgress) "in progress" else "ongoing", category)
        item.expires?.let { return UseBy(it, item.expiresEstimated, if (item.expiresEstimated) "estimate" else "given", category) }
        // Sugar, honey and spirits don't spoil: no date, and "keeps" says why.
        if (category.keeps && food?.fridgeDays == null && food?.freezerDays == null) return UseBy(null, true, "keeps", category)
        val days = keepDays(category, food, recipe)
        val here = days.at(item.location)
        // Opened or nearly gone with no opened date: assume it was opened when it went in.
        val assumed = item.opened == null && item.level != StockLevel.IN_STOCK && item.level != StockLevel.OUT
        val opened = item.opened ?: if (assumed) item.since else null
        val inPantry = item.location == StorageLocation.PANTRY || item.location == StorageLocation.OTHER
        val hint = when {
            here != null && opened != null && inPantry && category.openedKeepIn == StorageLocation.FRIDGE -> "Keep ${category.label} in the fridge once opened"
            here != null -> null
            item.location == StorageLocation.FREEZER -> "${category.label.replaceFirstChar { it.uppercase() }} doesn't usually freeze well"
            days.fridge != null -> "Keep ${category.label} in the fridge"
            else -> "Keep ${category.label} in the freezer"
        }
        // A place that doesn't suit it: estimate as if it were where it belongs, and say so.
        val keep = here ?: days.fridge ?: days.freezer ?: days.pantry ?: ShelfCategory.OTHER.days.fridge!!
        val since = item.since ?: return UseBy(null, true, "unknown", category, hint)
        var date = IsoDates.plusDays(since, keep)
        var basis = item.location.name.lowercase()
        if (opened != null && item.location != StorageLocation.FREEZER) {
            days.opened?.let { o ->
                val cap = IsoDates.plusDays(opened, o)
                if (cap < date) { date = cap; basis = if (assumed) "opened (date assumed from when it was stored)" else "opened" }
            }
        }
        return UseBy(date, true, basis, category, hint)
    }
}
