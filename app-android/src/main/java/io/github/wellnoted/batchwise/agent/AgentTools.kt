package io.github.wellnoted.batchwise.agent

import io.github.wellnoted.batchwise.data.AppCatalog
import io.github.wellnoted.batchwise.data.AreaEdits
import io.github.wellnoted.batchwise.data.Balance
import io.github.wellnoted.batchwise.data.WaterLog
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.household.Water
import io.github.wellnoted.batchwise.core.state.TripChanges
import io.github.wellnoted.batchwise.data.ThisPhone
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.planning.BalanceSettings
import io.github.wellnoted.batchwise.core.planning.Balancing
import io.github.wellnoted.batchwise.data.Matching
import io.github.wellnoted.batchwise.data.Planning
import io.github.wellnoted.batchwise.data.Store
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.InventoryStock
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.inventory.Purchases
import io.github.wellnoted.batchwise.core.inventory.ShelfLife
import io.github.wellnoted.batchwise.core.inventory.ThawSchedule
import io.github.wellnoted.batchwise.core.inventory.UseBy
import io.github.wellnoted.batchwise.core.inventory.UsedLine
import io.github.wellnoted.batchwise.data.Cook
import io.github.wellnoted.batchwise.data.Batches
import io.github.wellnoted.batchwise.core.inventory.ProcessLogKind
import io.github.wellnoted.batchwise.core.inventory.ProcessSpec
import io.github.wellnoted.batchwise.core.inventory.ProcessStatus
import io.github.wellnoted.batchwise.core.inventory.ProcessTemplates
import io.github.wellnoted.batchwise.core.inventory.Processes
import io.github.wellnoted.batchwise.data.Kitchen
import io.github.wellnoted.batchwise.data.Thaw
import kotlinx.serialization.json.jsonObject
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.data.AppJson
import io.github.wellnoted.batchwise.data.RangeList
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.data.Categories
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups
import io.github.wellnoted.batchwise.data.Extras
import io.github.wellnoted.batchwise.data.HouseholdFoods
import io.github.wellnoted.batchwise.data.PriceLine
import io.github.wellnoted.batchwise.data.PriceSeen
import io.github.wellnoted.batchwise.data.Prices
import io.github.wellnoted.batchwise.data.Stores
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.booleanOrNull
import io.github.wellnoted.batchwise.core.inventory.Leftovers
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** A tool the assistant can call: provider-neutral name, description and JSON Schema for its input. */
data class ToolSpec(val name: String, val description: String, val schema: JsonObject)

/**
 * What a tool did: the JSON handed back to the model, and a short line for the chat (with an undo when it changed data).
 * [prices] are receipt lines waiting for the person to approve in the chat; nothing is saved until they do.
 */
data class ToolOutcome(val result: JsonElement, val summary: String, val undoId: Long? = null, val isError: Boolean = false, val prices: List<PriceLine>? = null)

class ToolInputError(message: String) : Exception(message)

/**
 * The BatchWise actions an assistant can take, run against this phone's own
 * data. Writes go through Store.commit, so each one is undoable from History
 * and syncs like any other edit. The names and shapes follow the server's MCP
 * tools, so prompts work the same either way.
 */
class AgentTools(private val store: Store, private val catalog: AppCatalog, private val matching: Matching) {

    val specs: List<ToolSpec> = listOf(
        spec(
            "get_household", "People in the household with their daily calorie and macro targets, diets and allergies, calorie balancing (on or off, and today's balanced target when it's on), water tracking (on or off, daily goal, glass and bottle in ml), and the occasion ids of their days (breakfast, lunch, dinner, snack1…). Call this first when you need person ids or occasions.",
        ) {},
        spec(
            "set_travel_mode",
            "Turn travel mode on or off for one household member. On, they're planned for apart from the household: its plan and shopping list leave them out, and they get a trip with its own plan, shopping list and hand-added items " +
                "(get_plan, build_shopping_list, add_to_list and list_extra_items take the trip id). Nobody else changes. Give travel_with (another member whose travel mode is on) to put them in that member's party. " +
                "Turning it off brings them home; when the last traveller returns, generic guests (Guest A) go and saved friends stay. A trip's meals are planned with only its party's people: a meal can't mix a traveller with people at home. " +
                "Only when the user asks.",
        ) {
            str("person", "Household member id", required = true); bool("on", "true (default) to travel, false to come home")
            str("travel_with", "Another member, already travelling, whose party to join")
        },
        spec(
            "add_trip_guest",
            "Bring a guest on a trip. Give traveler (a member with travel mode on). With no name, count generic guests are added as Guest A, Guest B and so on at the standard 2000 kcal a day. " +
                "With a name, sex, height_cm and weight_kg, the guest is sized from their body like any person (age and activity optional), keeps their allergies and diets, and is saved as a friend so a later trip can bring them with saved_person.",
        ) {
            str("traveler", "A household member with travel mode on, who's bringing them", required = true)
            str("name", "Their name; leave out for a generic Guest A, B, ..."); int("count", "How many generic guests (default 1, up to 10); ignored with a name")
            str("sex", "male, female or unspecified (with a name)"); num("height_cm", "Height in centimetres (with a name)"); num("weight_kg", "Weight in kilograms (with a name)")
            int("age", "Age in years, 12 to 110 (default 35)"); str("activity", "sedentary, light, moderate, active or very_active (default light)")
            strArray("restrictions", "Allergies and diets by id or name, e.g. ['peanuts', 'vegetarian']"); bool("child", "A child: never offered alcohol")
            str("saved_person", "Bring a friend already saved in the household (their id) instead")
        },
        spec("remove_trip_guest", "Take a guest off their trip. A generic guest (Guest A) is removed; a saved friend stays in the household's friends, off the trip.") {
            str("person", "The guest's id from get_household trips", required = true)
        },
        spec(
            "set_balancing",
            "Calorie balancing for one person: when it's on, a day they go over (or under) their target is evened out over the coming days by making their portions smaller (or bigger), so their average stays on target. " +
                "Only portion sizes change, never recipes or batches. Off unless the person asks for it. With only person_id it shows their balancing, including whether they've been running over for two weeks " +
                "(then gently suggest working their calories out again in their profile).",
        ) {
            str("person_id", "Whose balancing (get_household lists people)", required = true)
            bool("on", "Turn it on or off")
            int("spread_days", "How many coming days share a day's difference: ${BalanceSettings.MIN_SPREAD} to ${BalanceSettings.MAX_SPREAD} (default ${BalanceSettings.DEFAULT_SPREAD})")
            int("lowest_percent", "The lowest a day's target goes, as % of the normal target: 0 to ${BalanceSettings.MAX_LOWEST} (default ${BalanceSettings.DEFAULT_LOWEST}). A day never goes above ${BalanceSettings.HIGHEST_PERCENT}%.")
        },
        spec(
            "log_water",
            "Log plain water one person drank: \"I drank a bottle of water\" is container=bottle, \"two glasses\" is container=glass with count=2, \"300 ml\" is amount=300 with unit=ml. " +
                "Glass and bottle are that person's own sizes. Each one is its own add, undoable on its own; remove_last=true takes the last add off. " +
                "Water has no calories and counts toward no target: never log it as a meal. Returns their day: total, goal and each add.",
        ) {
            str("person", "Person id", required = true); str("date", "yyyy-MM-dd (default today)")
            str("container", "glass or bottle (default glass when there's no amount)"); int("count", "How many of the container, or of the amount (default 1)")
            num("amount", "An amount instead of a container, in unit"); str("unit", "ml (default), l, fl_oz or cup"); bool("remove_last", "Take the last add off instead of adding")
        },
        spec("get_water", "One person's water on a day: total and goal in ml, the same in words in litres and in fl oz, each add, their glass and bottle sizes, and whether their water card is on.") {
            str("person", "Person id", required = true); str("date", "yyyy-MM-dd (default today)")
        },
        spec("search_recipes", "Find dishes by words in the title or ingredients, one result per dish with its other versions listed. Use it before saving a new recipe, to reuse an existing one when it clearly matches.") {
            str("query", "Words to look for, e.g. 'lentil soup' or 'chicken rice'", required = true); int("limit", "Max results (default 10)")
            str("category", "Only this category: breakfast, main (lunch/dinner) or snack")
        },
        spec("list_uncategorized", "Dishes whose category (breakfast, main or snack) has only been guessed from the title, with the guess. Work through them with categorize_recipes.") {
            int("limit", "Max dishes (default 50)"); int("offset", "Skip this many (default 0)")
        },
        spec("categorize_recipes", "File dishes under breakfast, main (lunch/dinner) or snack. Applies to every version of each dish. It only decides where a dish shows when browsing: any recipe can still be planned for any meal and is portioned for that meal.") {
            strArray("recipe_ids", "Recipe ids", required = true); str("category", "breakfast, main or snack; 'none' goes back to the title guess", required = true)
        },
        spec("get_recipe", "A recipe's ingredients and steps, and its prep: bulk (cooked once, eaten over several days), fresh (made each time it's eaten) or ready_to_eat (nothing to cook or prepare). With people, also each person's portion scaled to their target for that date and occasion, with its nutrition. A person with calorie balancing on gets a portion for their balanced target, and normalTargetKcal and balancing say what it would have been and why.") {
            str("id", "Recipe id", required = true); strArray("people", "Person ids"); str("date", "yyyy-MM-dd (default today)"); str("occasion", "Occasion id (default dinner)")
        },
        spec("search_foods", "Search the food database (USDA plus household foods) for a food id to use in a recipe ingredient. Returns calories and macros per 100 g.") {
            str("query", "e.g. 'greek yogurt nonfat' or 'chicken breast raw'", required = true); int("limit", "Max results (default 8)")
        },
        spec(
            "save_recipe",
            "Create or replace a recipe. To make a variation of an existing dish (dairy-free, higher protein, a different sauce), get_recipe it, change what differs, and save it with a new id plus variant_of (the original's id) and variant_label (a few words, e.g. 'Dairy-free'); it then shows as a version of that dish. Ingredient quantities are for the recipe's full servings. Units: G, KG, ML, L, TSP, TBSP, CUP, OZ, LB, FL_OZ, ITEM, CLOVE, SLICE, CAN, PINCH. Roles: PROTEIN, CARB, FAT, VEG, FLAVOR, FIXED. Give each ingredient a foodId from search_foods so it can be portioned.",
        ) {
            obj(
                "recipe", "BatchWise recipe: {id, title, servings, intro?, tags?, prepMinutes?, ingredients:[{name, foodId?, quantity?, unit?, prep?, role}], steps:[{text}]}",
                required = true,
            )
            str("variant_of", "Id of the recipe this is a variation of")
            str("variant_label", "Short name for the variation, e.g. 'Dairy-free'")
            str("category", "breakfast, main (lunch/dinner) or snack")
            str("prep", "bulk (cooked once, eaten over several days), fresh (made each time it's eaten) or ready_to_eat (nothing to cook or prepare, eaten as it comes, like kimchi from the jar). Left out, it keeps what it had (bulk for a new recipe)")
        },
        spec(
            "set_recipe_prep",
            "Say how a recipe is made: bulk (the default: cooked once and eaten over several days, so prep sessions cook it ahead and leftovers are boxed), fresh (made each time it's eaten, never ahead, like a fried egg on toast) " +
                "or ready_to_eat (nothing to cook or prepare, like kimchi from the jar or a bought yogurt). Fresh and ready-to-eat recipes are never in a prep session, thawed or boxed; a ready-to-eat one comes out of the Kitchen when it's marked eaten. All three count for nutrition and the shopping list.",
        ) {
            str("recipe_id", "Recipe id", required = true); str("prep", "bulk, fresh or ready_to_eat", required = true)
        },
        spec(
            "set_meal",
            "Plan or log what people eat at one occasion on a date. Give exactly one of recipe_id (portions are then sized to each person's target) or external_name with estimated kcal and macros per person per serving (for logging what was actually eaten, e.g. from a photo, or eating out). " +
                "It is added beside whatever is already at that occasion (an occasion can hold several meals, sharing its calories by weight); nothing is replaced. To swap a meal pass replaces=its entry id: a planned recipe meal it takes the place of (from today on, not eaten, a different recipe) isn't dropped, " +
                "its food was bought or cooked, so it moves to the next free slot of the same occasion, else the next free lunch or dinner, else just after the plan's last day, with its cook date and containers. moved says where; tell the user, and that it's past its use-by then when useBy is given. " +
                "For a whole pizza or cake that people split, pass split (equal shares) or share: each person has that part of the recipe as written, not sized to the occasion, and the day simply ends over. " +
                "To take a meal off for good, use remove_meal; to put one at another occasion, move_meal.",
        ) {
            str("date", "yyyy-MM-dd", required = true); str("occasion", "Occasion id, e.g. lunch", required = true); strArray("people", "Person ids", required = true)
            str("recipe_id", "Cook this recipe"); str("external_name", "Or: what was eaten")
            num("kcal", "kcal per person per serving, for external_name"); num("protein_g", "Protein g"); num("carbs_g", "Carbs g"); num("fat_g", "Fat g")
            num("servings", "Portions per person (default 1)"); str("note", "Optional note, e.g. the recipe id a logged meal came from")
            int("split", "Recipe meals: split the whole recipe into this many equal shares, one for each person in people (a pizza for two: 2). Not sized to calories")
            num("share", "Recipe meals: each person has this part of the whole recipe (0.5 is half). Not sized to calories")
            num("weight", "With several meals at one occasion: this meal's part of its calories against the others' weights (default 1, equal)")
            str("replaces", "Entry id of the meal this one replaces; without it the meal is added beside what's there")
            bool("eaten", "They've already had it (default false): marks it eaten, and a recipe meal counts as made that day")
        },
        spec(
            "move_meal",
            "Move a planned meal to another food occasion (dinner to a snack, lunch to breakfast), on its own day or, with date, another. It stays the same meal: cooked state, who has eaten it, containers and its drinks go with it, and it joins the meals already there. " +
                "Nothing moves into or out of drinks.",
        ) {
            str("entry_id", "Entry id from get_plan", required = true); str("occasion", "Occasion id to move it to", required = true); str("date", "yyyy-MM-dd: another day (default: its own)")
        },
        spec("get_plan", "Planned and logged meals between two dates (inclusive), past days allowed.") {
            str("from", "yyyy-MM-dd", required = true); str("to", "yyyy-MM-dd (default = from)")
            str("trip", "A trip id from get_household trips, for that party's own plan; \"home\" for the household's. Left out, it's the one for the person using this phone (their trip while their travel mode is on, else the household's)")
        },
        spec(
            "set_portion",
            "Say how much of a planned meal one person actually had, as a multiple of their portion (1 is the portion sized to their targets, 1.5 half as much again). " +
                "Calories eaten follow it; the others at the meal keep theirs. Use it when someone ate more or less than planned. get_recipe with people shows what one portion holds. " +
                "share (or split) makes it a fixed part of the whole recipe instead (0.5 is half the pizza; 0 goes back to a sized portion): its real calories count and the day just ends over.",
        ) {
            str("entry_id", "Entry id from get_plan", required = true); str("person", "Person id", required = true)
            num("scale", "Multiple of their whole portion (default: as it is). 1.5 is half as much again of everything")
            num("share", "The part of the whole recipe they had, e.g. 0.5; 0 goes back to a portion sized to their targets"); int("split", "They had one of this many equal shares of the whole recipe")
            arr("amounts", "What they had of single ingredients, when only some changed: [{ingredient (its name, or position from 0), quantity, unit}]. Each is the total eaten, e.g. 4 ITEM for 4 eggs. An empty list clears them")
        },
        spec(
            "remove_meal",
            "Take a planned or logged meal off for good, by its entry id (from get_plan); nothing moves into its place. A meal already cooked stays in the inventory as leftover containers; " +
                "one not cooked just leaves the plan and the shopping list. When they only can't have it then, use set_meal for what they do have, and the planned meal moves to a later day.",
        ) { str("entry_id", "Entry id", required = true) },
        spec(
            "export_meals_csv",
            "Meals and ingredients for a date range as CSV text for a spreadsheet, for the household or one travelling party's own meals. Three tables: meals (one row per meal and person: date, occasion, meal, recipe_id, person, kcal, " +
                "protein_g, carbs_g, fat_g, servings, cooked_on, eaten, note), ingredients (one row per meal, person and ingredient: amount, unit, grams) and totals (each ingredient's total over the range). " +
                "Amounts are in this phone's measurement system (units overrides: us or metric); the grams column is always grams. Give sheet for one table, or leave it out for all three. " +
                "This is text only: for a formatted spreadsheet file (xlsx) point the person to Settings > Export to a spreadsheet, which shares one.",
        ) {
            str("from", "yyyy-MM-dd", required = true); str("to", "yyyy-MM-dd (default = from)")
            str("trip", "A trip id from get_household trips, for that party's own meals; \"home\" for the household's. Left out, it's the one for the person using this phone (their trip while their travel mode is on, else the household's)")
            str("sheet", "meals, ingredients or totals; leave out for all three"); str("units", "us or metric (default: this phone's setting)")
        },
        spec("build_shopping_list", "The shopping list for meals planned between two dates, grouped by store and aisle, with mapped products and prices. A trip's list is its own meals and hand-added items, with nothing taken off for what's at home.") {
            str("from", "yyyy-MM-dd", required = true); str("to", "yyyy-MM-dd (default = from)")
            str("trip", "A trip id from get_household trips, for that party's own list; \"home\" for the household's. Left out, it's the one for the person using this phone (their trip while their travel mode is on, else the household's)")
        },
        spec("list_pending_matches", "Ingredient names in recipes that have no food yet, most-used first, with candidate foods.") { int("limit", "Max names (default 30)") },
        spec("confirm_ingredient_match", "Say which food an ingredient name means. Applies to every recipe line with that name that has no food yet, and is remembered.") {
            str("name", "Ingredient name exactly as in recipes", required = true); str("food_id", "Food id from search_foods", required = true)
        },
        spec("confirm_ingredient_matches", "Confirm many ingredient names at once, as one change. Each applies to every recipe using that name and is remembered. Use dry_run first to check what each id is.") {
            arr("matches", "[{name, food_id}]: the ingredient name exactly as in recipes, and the chosen food id", required = true)
            bool("dry_run", "Only check: show what each id is (name, category, kcal) without saving, so the choices can be verified first")
        },
        spec("mark_not_food", "Say ingredient names aren't food (foil, parchment, skewers, 'garnish of choice'), so they leave the match queue for good. Equipment like foil is recognised already.") {
            strArray("names", "Ingredient names exactly as in recipes", required = true)
        },
        spec("get_foods", "Look up foods by id, to check what an id really is before using it: name, category, aisle, role, and nutrition per 100 g.") {
            strArray("ids", "Food ids", required = true)
        },
        spec("set_food_details", "Fix how any food (USDA or household) is filed or measured: its aisle on shopping lists (e.g. coconut milk under 'International', not 'Nuts & seeds'), category, role, or unit weights. Nutrition isn't changed here.") {
            str("food_id", "Food id", required = true)
            str("aisle", "Shopping list section, e.g. 'International', 'Canned & dry goods', 'Produce'"); str("category", "Category")
            str("role", "PROTEIN, CARB, FAT, VEG, FLAVOR or FIXED")
            obj("grams_per", "Weight of one count unit in grams, e.g. {\"can\": 400}"); num("density_g_per_ml", "Grams per ml")
        },
        spec("map_product", "Remember which store product to buy for a food, for package rounding and cart links. For Walmart, product is the walmart.com link or item id. store_id 'home' means the household grows or always has it (never bought); then name says what to use.") {
            str("food_id", "Food id", required = true); str("store_id", "Store id (default walmart)"); str("product", "Walmart link/item id, or another store's SKU")
            str("name", "Product name as sold", required = true); num("package_amount", "Package size, e.g. 2.5"); str("package_unit", "e.g. LB, G, FL_OZ, ITEM"); int("price_cents", "Price per package in cents")
        },
        spec(
            "record_prices",
            "Save prices read from a receipt, price tag or shelf label, for stores without a price API. Match each line to a food first (search_foods, or add_food for things the database lacks), and skip lines you can't read. " +
                "The lines are shown to the person with checkboxes and nothing is saved until they approve, so list everything from one receipt in one call.",
        ) {
            str("store_id", "Store (from list_stores) for every item, unless an item says otherwise")
            str("date", "yyyy-MM-dd the prices were seen (the receipt's date; default today)"); str("source", "receipt, price tag or shelf (default receipt)")
            arr("items", "{food_id, name (as sold, e.g. 'Mae Ploy Red Curry Paste 14 oz'), price_cents (for one package), package_amount?, package_unit? (OZ, LB, G, FL_OZ, ITEM…), sku?, store_id?}. For an item bought several times, give the price of one.", required = true)
        },
        spec("list_stores", "The household's stores, the default store, and which foods are always bought at each.") {},
        spec("add_store", "Add a store the household shops at, e.g. 'H Mart' or 'Costco'. Returns its store_id for route_food and map_product. Only when the user asks.") {
            str("name", "Store name", required = true)
        },
        spec("route_food", "Always buy a food at a store (store_id from list_stores or add_store, or 'home' for things never bought). Omit store_id to go back to the default store.") {
            str("food_id", "Food id", required = true); str("store_id", "Store id")
        },
        spec(
            "add_to_list",
            "Add things to buy that no recipe asks for (decaf coffee, toilet paper, birthday candles), as one change. They show on the shopping list with recipe needs. " +
                "Give a food_id (search_foods, or add_food for household goods) when it should merge with recipe needs and use mapped products for cart links.",
        ) {
            str("trip", "A trip id from get_household trips, for that party's own list; \"home\" for the household's. Left out, it's the one for the person using this phone (their trip while their travel mode is on, else the household's)")
            arr("items", "Items: {name, quantity?, unit? (ITEM, LB, G, …; default ITEM), food_id?, store_id?, section? (aisle, e.g. 'Household'), note?, keep? (stays after it's bought, for regulars), for_date? (yyyy-MM-dd: only on lists covering that day)}", required = true)
        },
        spec("list_extra_items", "Everything added to the shopping list by hand (the household's, or a trip's own with trip), with ids, including items kept between trips and ones for later dates.") {
            str("trip", "A trip id from get_household trips, for that party's own hand-added items; \"home\" for the household's. Left out, it's the one for the person using this phone (their trip while their travel mode is on, else the household's)")
        },
        spec("remove_from_list", "Take hand-added items off the shopping list by id (from list_extra_items), as one change.") {
            strArray("ids", "Extra item ids", required = true)
        },
        spec(
            "add_food",
            "Add a household food for something search_foods can't find (a brand of curry paste, a local bakery's bread, or household goods like toilet paper), so it gets a food_id for routing, products, lists and recipes. " +
                "Give per-100 g nutrition from the label when you know it; leave it out rather than guess, and recipes then fall back to their stated nutrition. " +
                "Optionally link ingredient names to it (match_names) and set its store (store_id) in the same change. Pass an existing household food_id to update it.",
        ) {
            str("name", "What it is, e.g. 'Mae Ploy red curry paste'", required = true); str("food_id", "Only to update an existing household food")
            num("kcal", "kcal per 100 g"); num("protein_g", "Protein g per 100 g"); num("carbs_g", "Total carbs g per 100 g"); num("fat_g", "Fat g per 100 g")
            num("fiber_g", "Fiber g per 100 g"); num("sugar_g", "Sugar g per 100 g"); num("sodium_mg", "Sodium mg per 100 g")
            str("role", "PROTEIN, CARB, FAT, VEG, FLAVOR (default) or FIXED: how portioning may scale it")
            str("store_section", "Aisle for shopping lists, e.g. 'International' or 'Household'"); str("category", "e.g. 'Sauces and condiments'")
            strArray("allergens", "Any of DAIRY, EGG, GLUTEN, WHEAT, TREE_NUT, PEANUT, SOY, SESAME, FISH, SHELLFISH, RED_MEAT, PORK, POULTRY, OTHER_ANIMAL, HONEY, ALCOHOL. Shown as unconfirmed until a person checks.")
            obj("grams_per", "Weight of one count unit in grams, e.g. {\"can\": 400, \"item\": 50}, so recipe amounts like '1 can' convert")
            num("density_g_per_ml", "Grams per ml, so cups and spoons convert")
            strArray("match_names", "Ingredient names (as in recipes) that mean this food"); str("store_id", "Store it's always bought at (from list_stores), or 'home'")
        },
        // ---- Kitchen: inventory, cooking, eating, thawing ----
        spec(
            "get_inventory",
            "What's in the fridge, freezer and pantry, leftovers included, soonest to use first. Each item has its count, level (IN_STOCK, OPENED, LOW, OUT), location, its storage area (area: id and name), " +
                "useBy with daysLeft, freshness (past, soon, ok, unknown) and basis; leftover containers have recipeId and personName (whose they are; none means shared).",
        ) {
            str("location", "fridge, freezer, pantry or other"); int("expiring_within_days", "Only items to use within this many days (past their use-by included)")
            str("area", "Only this storage area, by id or name (list_areas)")
            bool("include_out", "Include items that are out (default true)")
        },
        spec("list_areas", "The household's storage areas: id, name, type (fridge, freezer, pantry, other) and how many items sit in each. Use an area's id or name with get_inventory and move_inventory. Add, rename and remove areas in the app.") {},
        spec("add_purchase", "Put things just bought (or given) into the inventory, as one change. Each joins the same item when it keeps (more cans) or becomes a new item dated today in the usual place for its kind. Counts default to one item.") {
            arr("items", "[{name, food_id?, count? (default 1), unit? (ITEM, CAN, OZ, LB, G, … default ITEM), unit_size? and unit_size_unit? (one pack's size, e.g. 24 OZ: packs with a weight are tracked by weight, except things used whole like cans and eggs), location? (default: where it usually goes), expires? (only a date printed on the pack), note?}]", required = true)
        },
        spec("adjust_inventory", "Change counts by how many units were used or added, as one change: {id, by} with by -1 for 'used a can', +6 for 'bought six'. A count stops at zero, where the item is out. Only when the user says something was used, bought or thrown out.") {
            arr("items", "[{id, by}]: the item id (get_inventory) and units to add (positive) or take (negative)", required = true)
        },
        spec("set_inventory_level", "Say items are opened, running low, out, or back in stock (in_stock), as one change. Opening something shortens how long it keeps; out empties its count.") {
            arr("items", "[{id, level}]: level is in_stock, opened, low or out", required = true)
        },
        spec("move_inventory", "Move an item to another storage area, or to the fridge, freezer, pantry or other, e.g. freezing leftovers or thawing something for tomorrow. Name the place with area (id or name), or with to (a type) when there is only one area of it; with several, ask which. Moving to another type starts its keeping time again there. With count, only that many units move.") {
            str("id", "Item id", required = true); str("to", "fridge, freezer, pantry or other (optional when area is given)"); str("area", "Storage area id or name"); num("count", "Units to move (default all)")
        },
        spec("set_use_by", "Set an item's use-by date: one printed on the pack or a correction from the user, or with estimated=true your own estimate. Leave date out to go back to the automatic estimate. Never ask the user for dates.") {
            str("id", "Item id", required = true); str("date", "yyyy-MM-dd, or leave out to clear"); bool("estimated", "It's an estimate, not a printed or given date (default false)")
        },
        spec(
            "thaw_plan",
            "What to take out of the freezer, and when, for the meals planned from `from` to `to`: raw ingredients recipes need (after what's already in the fridge) and frozen leftover containers planned as meals. " +
                "Each step has the item id, the meals it's for, how much to move (count, or null for all of it), moveBy (yyyy-MM-ddTHH:mm: the evening before, earlier for slow things like a whole bird), " +
                "thawHours and status (planned, due, too_late, with a quickThaw suggestion). In the evening, or when asked what to take out, say what's due. " +
                "When the user has moved something, apply it with move_inventory (id, to, count).",
        ) {
            str("from", "First day, yyyy-MM-dd (default today)"); str("to", "Last day, yyyy-MM-dd (default two days after from; at most 31 days)")
        },
        spec(
            "record_cooking",
            "Record that the user cooked, as one undoable change: what the recipes used comes out of the inventory, planned meals are marked cooked, and portions for later days are boxed as leftovers per person " +
                "(frozen when they'd outlast the fridge and the recipe freezes). Give entry_ids (planned meals), or recipe_ids with from/to for a prep session, or recipe_id with servings for something unplanned. apply=false previews. Meals already cooked are skipped.",
        ) {
            strArray("entry_ids", "Planned meals cooked (get_plan ids)"); strArray("recipe_ids", "Or: recipes cooked for every uncooked planned meal between from and to")
            str("from", "yyyy-MM-dd (with recipe_ids; default the cook date)"); str("to", "yyyy-MM-dd (default from + 6 days)")
            str("recipe_id", "Or: a recipe cooked without a plan"); num("servings", "With recipe_id: servings cooked (default the recipe's)")
            int("leftovers", "With recipe_id: portions boxed for later (default none)"); str("leftover_location", "With recipe_id: fridge (default) or freezer")
            str("date", "yyyy-MM-dd it was cooked (default today)"); obj("cooked_grams", "Recipe id → weight of the finished batch in grams, to size each container")
            bool("apply", "Save it (default true); false previews")
        },
        spec("mark_eaten", "Record that people ate a planned meal (or didn't, with eaten=false). For a meal cooked ahead or a leftover, each person's container comes out of the fridge; the last one removes the batch.") {
            str("entry_id", "Plan entry id from get_plan", required = true); strArray("people", "Who ate it (default everyone at the meal)"); bool("eaten", "Default true")
        },
        // ---- Things in progress: ferments, cures, starters ----
        spec("process_templates", "The built-in things to make (kombucha, sauerkraut, sourdough-starter): each template's stages with their day ranges, where each sits, how often to check or feed it, and how long the finished batch keeps. Anything else (kimchi, hot sauce, yogurt, a cure) is a kind with its own days.") {},
        spec("list_processes", "Things being made, the ones needing something soonest first: kind, stage, day in the stage, its day range, where it is, the next action (check, feed, advance or finish) and when, readyToMoveOn, pastLongest and the last log line.") {
            bool("include_finished", "Also list finished batches still in the inventory (default false)")
        },
        spec("process_attention", "What needs doing today to things being made: a ferment due to be tasted, a starter to feed, a batch ready to bottle or move on, anything past its longest time. Most overdue first. Bring these up once a day, in one message.") {
            int("within_days", "Also what's due within this many days (default 0: today and overdue)")
        },
        spec("start_process", "Start something that takes days or weeks, as one undoable change: from a template, from a recipe that has a process, or a kind with its own days. It goes where its first stage sits (the counter is location other).") {
            str("template", "kombucha, sauerkraut or sourdough-starter (process_templates)"); str("recipe_id", "A recipe that starts a process")
            str("kind", "For anything without a template: kimchi, hot sauce, yogurt"); int("min_days", "With kind: at least this many days (default 3)")
            int("max_days", "With kind: at most this many days"); int("check_every_days", "With kind: taste it every this many days"); int("keep_days", "With kind: how long the finished batch keeps")
            str("name", "The batch's name (default the recipe's title or the kind)"); str("vessel", "What it's in: 3 L jar"); str("notes", "Anything to remember")
        },
        spec("log_process", "Log a check, a feeding or a note on something being made, with optional notes, pH and taste. The next check or feed is worked out from its stage, or set with next_in_days (\"taste it again in two days\").") {
            str("id", "The batch's item id (list_processes)", required = true); str("type", "check (default), feed or note")
            str("notes", "What was done or seen"); num("ph", "pH, if measured"); str("taste", "How it tastes, in the user's words"); int("next_in_days", "Check or feed it again in this many days")
        },
        spec("advance_process", "Move a batch on to its next stage (bottling kombucha for its second ferment), or to a named stage (a starter between the counter and the fridge). It moves where that stage sits.") {
            str("id", "The batch's item id", required = true); str("stage", "The stage's name (default the next one)")
        },
        spec("finish_process", "A batch is done: it becomes ordinary stock (by default in the fridge), dated today, with a use-by from how long it keeps. Give amount for what it made, food_id to link it to a food.") {
            str("id", "The batch's item id", required = true); str("location", "fridge (default for templates), freezer, pantry or other")
            num("amount", "What it made, e.g. 6 (bottles)"); str("name", "A new name for the finished batch"); str("food_id", "The food it is, so recipes and lists find it")
        },
        spec("discard_process", "Throw a batch out (mould, a failed ferment, a starter that's retired). Undo brings it back. Only when the user says so.") {
            str("id", "The batch's item id", required = true); str("reason", "Why, briefly")
        },
    )

    fun execute(name: String, input: JsonObject): ToolOutcome = try {
        when (name) {
            "get_household" -> household()
            "export_meals_csv" -> exportMealsCsv(input)
            "set_travel_mode" -> setTravelMode(input)
            "add_trip_guest" -> addTripGuest(input)
            "remove_trip_guest" -> removeTripGuest(input)
            "set_balancing" -> setBalancing(input)
            "log_water" -> logWater(input)
            "get_water" -> getWater(input)
            "search_recipes" -> searchRecipes(input)
            "list_uncategorized" -> listUncategorized(input)
            "categorize_recipes" -> categorize(input)
            "get_recipe" -> getRecipe(input)
            "search_foods" -> searchFoods(input)
            "save_recipe" -> saveRecipe(input)
            "set_recipe_prep" -> setRecipePrep(input)
            "set_meal" -> setMeal(input)
            "move_meal" -> moveMeal(input)
            "get_plan" -> getPlan(input)
            "remove_meal" -> removeMeal(input)
            "set_portion" -> {
                val entry = store.planEntry(input.str("entry_id")) ?: throw ToolInputError("no planned meal ${input.str("entry_id")}; get_plan lists the ids")
                val person = input.str("person")
                if (entry.attendees.none { it.personId == person }) throw ToolInputError("$person isn't at that meal")
                val me = entry.attendees.first { it.personId == person }
                val scale = input["scale"]?.let { input.num("scale")?.takeIf { it > 0 && it <= 10 } ?: throw ToolInputError("scale is a number above 0 (1 is the planned portion)") } ?: me.servings
                val recipe = (entry.source as? MealSource.FromRecipe)?.recipeId?.let(store::recipe)
                val amounts = (input["amounts"] as? JsonArray)?.map { el ->
                    val o = el as? JsonObject ?: throw ToolInputError("each amount is an object")
                    val r = recipe ?: throw ToolInputError("only a meal from a recipe has ingredients to change")
                    val key = io.github.wellnoted.batchwise.core.household.PortionAmounts.keyFor(r, o.str("ingredient"))
                        ?: throw ToolInputError("no single ingredient '${o.str("ingredient")}' in ${r.title}; its lines are ${r.ingredients.mapIndexed { i, l -> "$i ${l.name}" }.joinToString()}")
                    val unit = MeasureUnit.parse(o.str("unit")) ?: throw ToolInputError("unknown unit '${o.str("unit")}'")
                    key to Quantity(o.num("quantity") ?: throw ToolInputError("quantity is required"), unit)
                }?.toMap()
                val split = input.int("split")?.also { if (it < 1) throw ToolInputError("split is a number of shares, 1 or more") }
                if (input.num("share") != null && split != null) throw ToolInputError("give share or split, not both")
                val share = input.num("share") ?: split?.let { 1.0 / it }
                if (input["scale"] == null && amounts == null && share == null) throw ToolInputError("give scale, amounts, share or a combination")
                if (share != null && (share < 0 || share > 20)) throw ToolInputError("share is the part of the whole recipe they had, above 0 (0 goes back to a sized portion)")
                val title = recipe?.title ?: entry.occasionId
                val undo = runCatching {
                    val shared = share?.let { io.github.wellnoted.batchwise.data.Planning.setShare(store, entry, person, it.takeIf { s -> s > 0 }, title) }
                    io.github.wellnoted.batchwise.data.Planning.setPortion(store, catalog, store.planEntry(entry.id) ?: entry, person, scale, amounts, title) ?: shared
                }.getOrElse { throw ToolInputError(it.message ?: "couldn't record that") }
                val now = store.planEntry(entry.id)!!
                val nutrients = runCatching {
                    Balance.calculator(store, catalog, store.household() ?: error("no household"))
                        .portions(now.copy(attendees = now.attendees.filter { it.personId == person }))?.portions?.firstOrNull()
                        ?.let { p -> p.solution.rounded(servings = p.attendee.servings, amounts = p.attendee.amounts) }
                }.getOrNull()
                ToolOutcome(buildJsonObject {
                    put("status", "applied"); put("scale", scale)
                    nutrients?.let { rp ->
                        putJsonObject("portion") { nutrients(rp.nutrients) }
                        putJsonArray("lines") { rp.lines.forEach { l -> add((l.quantity?.let { AmountFormat.format(it) + " " } ?: "") + l.name) } }
                    }
                }, "$title: " + listOfNotNull(io.github.wellnoted.batchwise.data.Planning.portionText(scale).takeIf { scale != me.servings }, "changed amounts".takeIf { !amounts.isNullOrEmpty() }).joinToString().ifEmpty { "portion recorded" }, undo)
            }
            "build_shopping_list" -> shoppingList(input)
            "list_pending_matches" -> pendingMatches(input)
            "confirm_ingredient_match" -> confirmMatch(input)
            "confirm_ingredient_matches" -> confirmMatches(input)
            "mark_not_food" -> {
                val names = input.strings("names").ifEmpty { throw ToolInputError("names is empty") }
                val undo = matching.markNotFood(names)
                ToolOutcome(buildJsonObject { put("not_food", names.size) }, if (names.size == 1) "“${names[0]}” isn't food" else "${names.size} names aren't food", undo)
            }
            "get_foods" -> getFoods(input)
            "set_food_details" -> setFoodDetails(input)
            "record_prices" -> recordPrices(input)
            "map_product" -> mapProduct(input)
            "list_stores" -> listStores()
            "add_store" -> addStore(input)
            "route_food" -> routeFood(input)
            "add_to_list" -> addToList(input)
            "list_extra_items" -> scopeOf(input).let { scope -> ToolOutcome(AppJson.encodeToJsonElement(ListSerializer(ExtraItem.serializer()), store.extras().filter { it.isOn(scope) }), "Listed hand-added items") }
            "remove_from_list" -> {
                val ids = input.strings("ids").ifEmpty { throw ToolInputError("ids is empty") }
                val undo = runCatching { Extras.remove(store, ids) }.getOrElse { throw ToolInputError(it.message ?: "couldn't remove") }
                ToolOutcome(buildJsonObject { put("removed", ids.size) }, if (ids.size == 1) "Removed an item from the list" else "Removed ${ids.size} items from the list", undo)
            }
            "add_food" -> addFood(input)
            "get_inventory" -> getInventory(input)
            "list_areas" -> listAreas()
            "add_purchase" -> addPurchase(input)
            "adjust_inventory" -> adjustInventory(input)
            "set_inventory_level" -> setLevels(input)
            "move_inventory" -> moveInventory(input)
            "set_use_by" -> setUseBy(input)
            "thaw_plan" -> thawPlan(input)
            "record_cooking" -> recordCooking(input)
            "mark_eaten" -> markEaten(input)
            "process_templates" -> ToolOutcome(AppJson.encodeToJsonElement(ListSerializer(ProcessSpec.serializer()), ProcessTemplates.ALL), "Listed things to make")
            "list_processes" -> {
                val l = Batches.list(store, today(), (input["include_finished"] as? JsonPrimitive)?.booleanOrNull == true)
                ToolOutcome(AppJson.encodeToJsonElement(ListSerializer(ProcessStatus.serializer()), l), "Listed things in progress (${l.size})")
            }
            "process_attention" -> {
                val l = Processes.attention(store.inventory(), today(), input.int("within_days") ?: 0)
                ToolOutcome(AppJson.encodeToJsonElement(ListSerializer(ProcessStatus.serializer()), l), "Checked what needs attention (${l.size})")
            }
            "start_process" -> startProcess(input)
            "log_process" -> {
                val item = batch(input.str("id"))
                val kind = when (input.strOrNull("type")?.lowercase() ?: "check") {
                    "check" -> ProcessLogKind.CHECK; "feed" -> ProcessLogKind.FEED; "note" -> ProcessLogKind.NOTE
                    else -> throw ToolInputError("type is check, feed or note")
                }
                val change = Batches.logChange(item, kind, today(), input.strOrNull("notes"), input.strOrNull("taste"), input.num("ph"), input.int("next_in_days"))
                commit(change.describe(), listOf(change))
            }
            "advance_process" -> {
                val item = batch(input.str("id"))
                val p = item.process!!
                val stage = input.strOrNull("stage")?.let { n -> p.stages.indexOfFirst { it.name.equals(n.trim(), ignoreCase = true) }.takeIf { it >= 0 } ?: throw ToolInputError("no stage '$n'; its stages are ${p.stages.joinToString { it.name }}") }
                    ?: (p.stage + 1).takeIf { it <= p.stages.lastIndex } ?: throw ToolInputError("${item.name} is in its last stage: finish it with finish_process")
                val change = Batches.advanceChange(item, stage, today())
                commit("${item.name}: ${p.stages[stage].name.lowercase()}", listOf(change))
            }
            "finish_process" -> {
                val item = batch(input.str("id"))
                val change = Change.FinishProcess(
                    item.id, today(), input.strOrNull("location")?.let(::location), input.num("amount")?.takeIf { it > 0 }?.let { Quantity(it, MeasureUnit.ITEM) },
                    input.strOrNull("name"), input.strOrNull("food_id"), name = item.name,
                )
                commit(change.describe(), listOf(change))
            }
            "discard_process" -> {
                val item = batch(input.str("id"))
                val change = Batches.discardChange(item, today(), input.strOrNull("reason"))
                commit("Discard ${item.name}", listOf(change))
            }
            else -> throw ToolInputError("unknown tool $name")
        }
    } catch (e: Exception) {
        ToolOutcome(buildJsonObject { put("error", e.message ?: e::class.simpleName) }, "$name failed: ${e.message}", isError = true)
    }

    // ---- Tools ----

    private fun household(): ToolOutcome {
        val h = store.household() ?: throw ToolInputError("no household set up yet")
        val today = java.time.LocalDate.now().toString()
        val balances = Balance.forHousehold(store, catalog, h, today)
        return ToolOutcome(buildJsonObject {
            put("today", today)
            putJsonArray("people") {
                h.people.forEach { p ->
                    val t = p.dailyTarget()
                    add(buildJsonObject {
                        put("id", p.id); put("name", p.name); put("kind", p.kind.name.lowercase())
                        put("dailyKcal", t.kcal.roundToInt()); put("proteinG", t.proteinG.roundToInt()); put("carbsG", t.carbsG.roundToInt()); put("fatG", t.fatG.roundToInt())
                        put("macroProfile", p.macroProfile.name)
                        p.tripId?.let { put("tripId", it) }
                        if (p.kind == PersonKind.MEMBER) put("travelMode", p.tripId != null)
                        putJsonArray("restrictions") { p.restrictions.forEach { r -> add("${r.rule.name} (${r.severity.name.lowercase()})") } }
                        putJsonArray("occasionsToday") { h.templateFor(p.id, today).occasions.forEach { o -> add("${o.id}: ${o.label}") } }
                        p.suggestedKcal()?.let { put("suggestedKcal", it.roundToInt()) }
                        if (p.kind == PersonKind.MEMBER) putJsonObject("water") {
                            val w = p.water.normalized()
                            put("on", w.enabled); put("goalMl", w.goalFor(p).roundToInt()); put("glassMl", w.glassMl.roundToInt()); put("bottleMl", w.bottleMl.roundToInt())
                        }
                        if (p.kind == PersonKind.MEMBER) putJsonObject("balancing") {
                            val b = p.balancing.normalized()
                            put("on", b.enabled); put("spreadDays", b.spread); put("lowestPercent", b.lowestPercent); put("highestPercent", BalanceSettings.HIGHEST_PERCENT)
                            balances[p.id]?.let { r ->
                                r.day(today)?.let { d -> put("todayKcal", d.kcal.roundToInt()); put("todayNormalKcal", d.baseKcal.roundToInt()) }
                                r.ahead?.let { put("ahead", it.text()) }
                            }
                        }
                    })
                }
            }
            // Parties travelling away from the household: pass a trip's id as `trip` to get_plan, build_shopping_list, add_to_list and list_extra_items.
            putJsonArray("trips") {
                Trips.trips(h).forEach { t ->
                    addJsonObject {
                        put("id", t.id); put("name", Trips.label(t))
                        putJsonArray("travelers") { t.travelers.forEach { m -> addJsonObject { put("id", m.id); put("name", m.name) } } }
                        putJsonArray("guests") { t.guests.forEach { g -> addJsonObject { put("id", g.id); put("name", g.name); put("dailyKcal", g.dailyKcal().roundToInt()) } } }
                    }
                }
            }
            // Who is using this phone: the plan, list and extras tools follow their trip unless `trip` says otherwise.
            ThisPhone.personId(store, h)?.let { put("thisPhonePersonId", it) }
        }, "Read the household")
    }

    private fun exportMealsCsv(a: JsonObject): ToolOutcome {
        val from = requireIsoDate(a.str("from"))
        val to = a.strOrNull("to")?.let(::requireIsoDate) ?: from
        if (to < from) throw ToolInputError("from is after to")
        if (io.github.wellnoted.batchwise.core.household.IsoDates.daysBetween(from, to) >= 366) throw ToolInputError("at most 366 days at a time")
        val sheets = a.strOrNull("sheet")?.let { listOf(io.github.wellnoted.batchwise.core.export.ExportSheet.parse(it) ?: throw ToolInputError("sheet is meals, ingredients or totals")) }
            ?: io.github.wellnoted.batchwise.core.export.ExportSheet.entries
        val units = when (a.strOrNull("units")?.lowercase()) {
            null -> if (io.github.wellnoted.batchwise.ui.WeightUnits.of(store) == io.github.wellnoted.batchwise.ui.WeightUnits.OUNCES) io.github.wellnoted.batchwise.core.units.UnitSystem.US else io.github.wellnoted.batchwise.core.units.UnitSystem.METRIC
            "us" -> io.github.wellnoted.batchwise.core.units.UnitSystem.US
            "metric" -> io.github.wellnoted.batchwise.core.units.UnitSystem.METRIC
            else -> throw ToolInputError("units is us or metric")
        }
        val export = io.github.wellnoted.batchwise.data.MealsExportFiles.build(store, catalog, from, to, scopeOf(a), units)
        return ToolOutcome(buildJsonObject {
            put("from", from); put("to", to)
            if (export.scopeLabel.isNotEmpty()) put("scope", export.scopeLabel)
            putJsonArray("files") {
                sheets.forEach { s ->
                    addJsonObject {
                        val csv = export.sheet(s)
                        put("sheet", s.key); put("file_name", export.fileName(s)); put("rows", csv.trimEnd().lines().size - 1); put("csv", csv)
                    }
                }
            }
        }, "Exported meals $from to $to as CSV")
    }

    /** The plan a tool's `trip` argument names; left out, the one of the person using this phone (their trip, or the household at home). */
    private fun scopeOf(a: JsonObject): PlanScope {
        val text = a.strOrNull("trip") ?: return store.myScope()
        val scope = PlanScope.parse(text)
        val h = store.household()
        if (scope is PlanScope.OnTrip && (h == null || Trips.trip(h, scope.tripId) == null)) {
            val known = h?.let { Trips.trips(it).joinToString { t -> t.id } }.orEmpty()
            throw ToolInputError("no trip '${scope.tripId}' has anyone travelling" + if (known.isEmpty()) "; nobody has travel mode on" else "; trips: $known")
        }
        return scope
    }

    private fun setTravelMode(a: JsonObject): ToolOutcome {
        val id = a.str("person")
        val on = (a["on"] as? JsonPrimitive)?.booleanOrNull != false
        val with = a.strOrNull("travel_with")
        if (!on && with != null) throw ToolInputError("travel_with only goes with on=true")
        val h = store.household() ?: throw ToolInputError("no household")
        val changes = try {
            if (!on) TripChanges.leave(h, id) else {
                val started = TripChanges.start(h, id)
                if (with == null) started
                else started + TripChanges.travelWith(started.fold(Snapshot(data = HouseholdData(household = h))) { acc, c -> c.apply(acc) }.data.household, id, with)
            }
        } catch (e: IllegalArgumentException) {
            throw ToolInputError(e.message ?: "can't change travel mode")
        }
        val name = h.person(id)?.name ?: id
        if (changes.isEmpty()) return ToolOutcome(buildJsonObject { put("status", "unchanged"); put("personId", id) }, "$name's travel mode was already ${if (on) "on" else "off"}")
        val summary = if (on) "$name travels" + (with?.let { " with ${h.person(it)?.name ?: it}" } ?: "") else "$name is home"
        val undo = store.commit("Assistant: $summary", changes)
        return ToolOutcome(buildJsonObject { put("status", "applied"); put("personId", id); put("travelMode", on) }, summary, undo)
    }

    private fun addTripGuest(a: JsonObject): ToolOutcome {
        val h = store.household() ?: throw ToolInputError("no household")
        val traveler = h.person(a.str("traveler")) ?: throw ToolInputError("no person '${a.str("traveler")}'; get_household lists the household")
        val tripId = traveler.tripId ?: throw ToolInputError("${traveler.name} doesn't have travel mode on; turn it on with set_travel_mode first")
        val added = mutableListOf<io.github.wellnoted.batchwise.core.people.Person>()
        val changes = try {
            val saved = a.strOrNull("saved_person")
            val name = a.strOrNull("name")
            when {
                saved != null -> TripChanges.addSaved(h, tripId, saved).also { added += h.person(saved)!! }
                name != null -> {
                    val sex = a.strOrNull("sex")?.let { runCatching { io.github.wellnoted.batchwise.core.people.Sex.valueOf(it.uppercase()) }.getOrNull() ?: throw ToolInputError("sex is male, female or unspecified") }
                        ?: throw ToolInputError("a named guest needs sex, height_cm and weight_kg so their calories can be worked out; leave the name out for a generic guest")
                    val activity = a.strOrNull("activity")?.let {
                        runCatching { io.github.wellnoted.batchwise.core.people.ActivityLevel.valueOf(it.uppercase()) }.getOrNull() ?: throw ToolInputError("activity is sedentary, light, moderate, active or very_active")
                    } ?: io.github.wellnoted.batchwise.core.people.ActivityLevel.LIGHT
                    val body = Trips.bodyFor(sex, a.num("height_cm"), a.num("weight_kg"), a.int("age"), activity)
                        ?: throw ToolInputError("height_cm (90 to 250), weight_kg (25 to 350) and age (12 to 110) are needed to work out calories")
                    val guest = Trips.namedGuest(h, tripId, name, body, a.strings("restrictions").map(::restrictionNamed), (a["child"] as? JsonPrimitive)?.booleanOrNull == true)
                    added += guest
                    TripChanges.addGuest(h, tripId, guest)
                }
                else -> {
                    val count = (a.int("count") ?: 1).also { if (it !in 1..10) throw ToolInputError("count is 1 to 10") }
                    var now = h
                    buildList {
                        repeat(count) {
                            val guest = Trips.genericGuest(now, tripId)
                            added += guest
                            addAll(TripChanges.addGuest(now, tripId, guest))
                            now = now.copy(people = now.people + guest)
                        }
                    }
                }
            }
        } catch (e: IllegalArgumentException) {
            throw ToolInputError(e.message ?: "can't add that guest")
        }
        if (changes.isEmpty()) return ToolOutcome(buildJsonObject { put("status", "unchanged") }, "Nothing to add")
        val summary = "Bring ${added.joinToString { it.name }} on ${traveler.name}'s trip"
        val undo = store.commit("Assistant: $summary", changes)
        return ToolOutcome(buildJsonObject {
            put("status", "applied"); put("tripId", tripId)
            putJsonArray("guests") { added.forEach { g -> addJsonObject { put("id", g.id); put("name", g.name); put("kind", g.kind.name.lowercase()); put("dailyKcal", g.dailyKcal().roundToInt()) } } }
        }, summary, undo)
    }

    private fun removeTripGuest(a: JsonObject): ToolOutcome {
        val h = store.household() ?: throw ToolInputError("no household")
        val id = a.str("person")
        val changes = try { TripChanges.removeGuest(h, id) } catch (e: IllegalArgumentException) { throw ToolInputError(e.message ?: "can't remove that guest") }
        val name = h.person(id)?.name ?: id
        if (changes.isEmpty()) return ToolOutcome(buildJsonObject { put("status", "unchanged") }, "$name isn't on a trip")
        val undo = store.commit("Assistant: take $name off the trip", changes)
        return ToolOutcome(buildJsonObject { put("status", "applied"); put("personId", id) }, "Took $name off the trip", undo)
    }

    /** A diet or allergy by id or name ("peanuts", "allergen_peanut", "gluten free"); allergens are allergies, diets preferences. */
    private fun restrictionNamed(text: String): io.github.wellnoted.batchwise.core.food.Restriction {
        fun norm(x: String) = x.trim().lowercase().replace('_', ' ').replace('-', ' ').removeSuffix("s")
        val key = norm(text)
        val rule = io.github.wellnoted.batchwise.core.food.DietRule.PRESETS.firstOrNull { norm(it.id) == key || norm(it.name) == key || norm(it.id.removePrefix("allergen_")) == key }
            ?: throw ToolInputError("unknown restriction '$text'; use one of: " + io.github.wellnoted.batchwise.core.food.DietRule.PRESETS.joinToString { it.id })
        return io.github.wellnoted.batchwise.core.food.Restriction(
            rule, if (rule.id.startsWith("allergen_")) io.github.wellnoted.batchwise.core.food.Severity.ALLERGY else io.github.wellnoted.batchwise.core.food.Severity.PREFERENCE,
        )
    }

    private fun waterJson(day: WaterLog.Day) = buildJsonObject {
        put("personId", day.personId); put("date", day.date); put("on", day.settings.enabled)
        put("totalMl", day.totalMl.roundToInt()); put("goalMl", day.goalMl.roundToInt())
        put("metric", Water.progress(day.totalMl, day.goalMl, false)); put("imperial", Water.progress(day.totalMl, day.goalMl, true))
        putJsonArray("addsMl") { day.addsMl.forEach { add(it.roundToInt()) } }
        put("glassMl", day.settings.glassMl.roundToInt()); put("bottleMl", day.settings.bottleMl.roundToInt())
    }

    private fun getWater(a: JsonObject): ToolOutcome {
        val pid = a.str("person")
        val date = a.strOrNull("date") ?: java.time.LocalDate.now().toString()
        val day = WaterLog.day(store, pid, date) ?: throw ToolInputError("no person $pid; get_household lists people")
        return ToolOutcome(waterJson(day), "Read ${store.household()?.person(pid)?.name ?: pid}'s water")
    }

    private fun logWater(a: JsonObject): ToolOutcome {
        val pid = a.str("person")
        val date = a.strOrNull("date") ?: java.time.LocalDate.now().toString()
        if (runCatching { java.time.LocalDate.parse(date) }.isFailure) throw ToolInputError("date is yyyy-MM-dd")
        val before = WaterLog.day(store, pid, date) ?: throw ToolInputError("no person $pid; get_household lists people")
        val name = store.household()?.person(pid)?.name ?: pid
        if ((a["remove_last"] as? JsonPrimitive)?.booleanOrNull == true) {
            val undo = WaterLog.removeLast(store, pid, date)
            val after = WaterLog.day(store, pid, date)!!
            return ToolOutcome(buildJsonObject { put("status", if (undo == null) "unchanged" else "applied"); put("water", waterJson(after)) },
                if (undo == null) "No water to take off $name's day" else "Took the last water off $name's day", undo)
        }
        val n = a.int("count") ?: 1
        if (n !in 1..20) throw ToolInputError("count is 1 to 20")
        val container = a.strOrNull("container")
        val amount = a.num("amount")
        val each = if (amount != null) {
            if (container != null) throw ToolInputError("give a container or an amount, not both")
            val ml = Water.toMl(amount, a.strOrNull("unit") ?: "ml") ?: throw ToolInputError("unit is ml, l, fl_oz or cup")
            if (!Water.validAdd(ml)) throw ToolInputError("an amount of water is more than 0 and at most ${Water.MOST_ML.toLong()} ml")
            ml
        } else when (container?.trim()?.lowercase() ?: "glass") {
            "glass", "small" -> before.settings.glassMl
            "bottle", "large", "big" -> before.settings.bottleMl
            else -> throw ToolInputError("container is glass or bottle; for anything else give amount and unit")
        }
        val summary = "$name drank ${if (n == 1) "" else "$n × "}${Water.format(each, false)} of water"
        val undo = store.commit(summary, List(n) { Change.AddWater(pid, date, each) })
        return ToolOutcome(buildJsonObject { put("status", "applied"); put("water", waterJson(WaterLog.day(store, pid, date)!!)) }, summary, undo)
    }

    private fun setBalancing(a: JsonObject): ToolOutcome {
        val pid = a.str("person_id")
        val person = store.household()?.person(pid) ?: throw ToolInputError("no person $pid; get_household lists people")
        val spread = a.int("spread_days")?.also { if (it !in BalanceSettings.MIN_SPREAD..BalanceSettings.MAX_SPREAD) throw ToolInputError("spread_days is ${BalanceSettings.MIN_SPREAD} to ${BalanceSettings.MAX_SPREAD}") }
        val lowest = a.int("lowest_percent")?.also { if (it !in 0..BalanceSettings.MAX_LOWEST) throw ToolInputError("lowest_percent is 0 to ${BalanceSettings.MAX_LOWEST}") }
        val on = (a["on"] as? JsonPrimitive)?.booleanOrNull
        val was = person.balancing
        val next = was.copy(enabled = on ?: was.enabled, spreadDays = spread ?: was.spreadDays, lowestPercent = lowest ?: was.lowestPercent).normalized()
        val undo = Balance.set(store, pid, next)
        val today = java.time.LocalDate.now().toString()
        val r = Balance.forPerson(store, catalog, pid, today)
        val preview = if (next.enabled) null else Balance.forPerson(store, catalog, pid, today, next.copy(enabled = true))
        return ToolOutcome(buildJsonObject {
            put("status", if (undo == null) "unchanged" else "applied")
            put("on", next.enabled); put("spreadDays", next.spread); put("lowestPercent", next.lowestPercent); put("highestPercent", BalanceSettings.HIGHEST_PERCENT)
            put("normalKcal", person.dailyKcal().roundToInt())
            r?.day(today)?.let { d -> put("todayKcal", (if (next.enabled) d.kcal else d.baseKcal).roundToInt()); put("todayNormalKcal", d.baseKcal.roundToInt()) }
            r?.ahead?.takeIf { next.enabled }?.let { put("ahead", it.text()) }
            preview?.ahead?.let { put("wouldBe", it.text()) }
            put("runningOver", r?.runningOver == true)
            person.suggestedKcal()?.let { put("suggestedKcal", it.roundToInt()) }
        }, when {
            undo == null -> "Read ${person.name}'s calorie balancing"
            next.enabled != was.enabled -> "Turned ${if (next.enabled) "on" else "off"} calorie balancing for ${person.name}"
            else -> "Changed calorie balancing for ${person.name}"
        }, undo)
    }

    private fun searchRecipes(a: JsonObject): ToolOutcome {
        val words = a.str("query").lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val limit = (a.int("limit") ?: 10).coerceIn(1, 30)
        val only = a.strOrNull("category")?.let { MealCategory.parse(it) ?: throw ToolInputError("category is breakfast, main or snack") }
        val groups = store.recipeIndex().groups
        val hits = groups.mapNotNull { g ->
            if (only != null && g.category != only) return@mapNotNull null
            g.members.firstOrNull { r -> words.all { it in r.searchText } }?.let { g to it }
        }.sortedByDescending { (_, r) -> words.count { it in r.title.lowercase() } }.take(limit)
        return ToolOutcome(buildJsonArray {
            hits.forEach { (g, r) ->
                add(buildJsonObject {
                    put("id", r.id); put("title", r.title); r.prepMinutes?.let { put("prepMinutes", it) }; put("unmatchedIngredients", r.unmatchedCount)
                    put("category", g.category.name.lowercase())
                    if (g.size > 1) {
                        val labels = RecipeGroups.labels(g, store::recipe)
                        put("versions", buildJsonArray { g.members.forEach { v -> add(buildJsonObject { put("id", v.id); put("label", labels[v.id] ?: v.title) }) } })
                    }
                })
            }
        }, "Searched recipes for “${a.str("query")}” (${hits.size})")
    }

    private fun listUncategorized(a: JsonObject): ToolOutcome {
        val limit = (a.int("limit") ?: 50).coerceIn(1, 200)
        val offset = (a.int("offset") ?: 0).coerceAtLeast(0)
        val open = store.recipeIndex().groups.filter { it.categorySet == null }.map { it.canonical }
        val page = open.drop(offset).take(limit)
        return ToolOutcome(buildJsonObject {
            put("total", open.size)
            put("dishes", buildJsonArray {
                page.forEach { r -> add(buildJsonObject { put("id", r.id); put("title", r.title); put("guess", MealCategory.guess(r.title).name.lowercase()) }) }
            })
        }, "Listed ${page.size} of ${open.size} uncategorized dishes")
    }

    private fun categorize(a: JsonObject): ToolOutcome {
        val ids = a.strings("recipe_ids").ifEmpty { throw ToolInputError("recipe_ids is required") }
        ids.forEach { if (store.recipe(it) == null) throw ToolInputError("no recipe $it") }
        val raw = a.str("category")
        val category = if (raw.equals("none", true)) null else MealCategory.parse(raw) ?: throw ToolInputError("category is breakfast, main, snack or none")
        val changes = Categories.set(store, ids, category)
        return ToolOutcome(
            buildJsonObject { put("categorized", ids.size); put("category", category?.name?.lowercase() ?: "none") },
            "Filed ${ids.size} dish${if (ids.size == 1) "" else "es"} under ${category?.label ?: "the title guess"}", changes.lastOrNull(),
        )
    }

    private fun getRecipe(a: JsonObject): ToolOutcome {
        val r = store.recipe(a.str("id")) ?: throw ToolInputError("no recipe ${a.str("id")}")
        val people = a.strings("people")
        val date = a.strOrNull("date")?.let(::requireIsoDate) ?: java.time.LocalDate.now().toString()
        val occasion = a.strOrNull("occasion") ?: "dinner"
        val household = store.household()
        val portions = if (people.isEmpty()) null else runCatching {
            Balance.calculator(store, catalog, household ?: error("no household"))
                .portions(PlanEntry("preview", date, occasion, MealSource.FromRecipe(r.id), people.map { Attendee(it) }))
        }.getOrNull()
        val plain = household?.let { PlanCalculator(it, store::recipe, catalog) }
        return ToolOutcome(buildJsonObject {
            put("recipe", AppJson.encodeToJsonElement(Recipe.serializer(), r))
            if (people.isNotEmpty()) putJsonArray("portions") {
                portions?.portions?.forEach { p ->
                    val rp = p.solution.rounded(servings = p.attendee.servings, amounts = p.attendee.amounts)
                    add(buildJsonObject {
                        put("personId", p.attendee.personId); nutrients(rp.nutrients); put("targetKcal", p.target.kcal.roundToInt())
                        val normal = plain?.targetFor(p.attendee.personId, date, occasion)?.kcal
                        if (normal != null && kotlin.math.abs(normal - p.target.kcal) >= Balancing.SHOW_FROM_KCAL) {
                            val change = p.target.kcal - normal
                            put("normalTargetKcal", normal.roundToInt())
                            put("balancing", "Calorie balancing: ${kotlin.math.abs(change).roundToInt()} kcal ${if (change < 0) "less" else "more"} at this meal, because they went ${if (change < 0) "over" else "under"} on earlier days. Only the portion size changes; the recipe and the batch are the same.")
                        }
                        putJsonArray("ingredients") { rp.lines.forEach { l -> add((l.quantity?.let { AmountFormat.format(it) + " " } ?: "") + l.name) } }
                    })
                } ?: add(buildJsonObject { put("note", "This recipe can't be portioned yet: its ingredients need foods.") })
            }
        }, "Read ${r.title}")
    }

    private fun searchFoods(a: JsonObject): ToolOutcome {
        val limit = (a.int("limit") ?: 8).coerceIn(1, 20)
        val hits = matching.matcher().rank(a.str("query"), limit).mapNotNull { catalog.food(it.foodId) }
        return ToolOutcome(buildJsonArray {
            hits.forEach { f ->
                add(buildJsonObject {
                    put("foodId", f.id); put("name", f.name); f.category?.let { put("category", it) }
                    putJsonObject("per100g") { nutrients(f.per100g) }
                    if (f.unitWeightsG.isNotEmpty()) putJsonObject("gramsPer") { f.unitWeightsG.forEach { (k, v) -> put(k, v.roundToInt()) } }
                })
            }
        }, "Searched foods for “${a.str("query")}”")
    }

    private fun saveRecipe(a: JsonObject): ToolOutcome {
        val o = a["recipe"] as? JsonObject ?: throw ToolInputError("recipe object is required")
        val parsed = runCatching { AppJson.decodeFromJsonElement(Recipe.serializer(), o) }
            .getOrElse { throw ToolInputError("recipe isn't valid BatchWise JSON: ${it.message?.take(300)}") }
        val parent = a.strOrNull("variant_of")?.let { store.recipe(it) ?: throw ToolInputError("no recipe $it to make a variation of") }
        if (parent != null && parent.id == parsed.id) throw ToolInputError("a variation needs its own id, not the original's")
        val category = a.strOrNull("category")?.let { MealCategory.parse(it) ?: throw ToolInputError("category is breakfast, main or snack") }
            ?: parent?.let { MealCategory.tagged(it.tags) }
        val label = a.strOrNull("variant_label")
        // Prep changes only when asked: the recipe's own field, or the prep argument. Otherwise it keeps what it had.
        val prep = a.strOrNull("prep")?.let { PrepStyle.parse(it) ?: throw ToolInputError("prep is bulk, fresh or ready_to_eat") }
            ?: parsed.prep.takeIf { "prep" in o } ?: store.recipe(parsed.id)?.prep ?: PrepStyle.BULK
        val recipe = parsed.copy(
            prep = prep,
            parentId = parent?.id ?: parsed.parentId,
            tags = parsed.tags.filterNot { t -> (label != null && t.startsWith(RecipeGroups.VARIANT_TAG)) || (category != null && MealCategory.entries.any { it.tag == t }) }.toSet() +
                listOfNotNull(label?.let { RecipeGroups.VARIANT_TAG + it }, category?.tag),
        )
        val unknown = recipe.ingredients.mapNotNull { it.foodId }.filter { catalog.food(it) == null }
        if (unknown.isNotEmpty()) throw ToolInputError("unknown foodId(s): ${unknown.joinToString()}; use search_foods")
        val id = store.commit(
            if (parent != null) "Assistant saved ${label ?: "a variation"} of ${parent.title}" else "Assistant saved recipe ${recipe.title}",
            listOf(Change.UpsertRecipe(recipe)),
        )
        val portionable = matching.isPortionable(recipe)
        return ToolOutcome(
            buildJsonObject { put("saved", recipe.id); put("portionable", portionable); parent?.let { put("variant_of", it.id) } },
            if (parent != null) "Saved ${label ?: recipe.title} as a version of ${parent.title}" else "Saved recipe ${recipe.title}", id,
        )
    }

    private fun setRecipePrep(a: JsonObject): ToolOutcome {
        val r = store.recipe(a.str("recipe_id")) ?: throw ToolInputError("no recipe ${a.str("recipe_id")}")
        val prep = PrepStyle.parse(a.str("prep")) ?: throw ToolInputError("prep is bulk, fresh or ready_to_eat")
        if (r.prep == prep) return ToolOutcome(buildJsonObject { put("recipeId", r.id); put("prep", prep.key); put("status", "unchanged") }, "${r.title} was already ${prep.label.lowercase()}")
        val id = store.commit("Assistant: ${r.title} ${prep.label.lowercase()}", listOf(Change.SetRecipePrep(r.id, prep)))
        return ToolOutcome(buildJsonObject { put("recipeId", r.id); put("prep", prep.key); put("status", "applied") }, "${r.title}: ${prep.label.lowercase()}", id)
    }

    private fun setMeal(a: JsonObject): ToolOutcome {
        val people = a.strings("people").sorted().ifEmpty { throw ToolInputError("people is required") }
        val h = store.household() ?: throw ToolInputError("no household")
        people.forEach { if (h.person(it) == null) throw ToolInputError("unknown person $it; call get_household") }
        // A trip plans, shops and cooks apart from the household: a meal can't put someone away at the table with people at home or on another trip.
        Trips.cannotShare(h, people)?.let { throw ToolInputError(it) }
        val recipeId = a.strOrNull("recipe_id")
        val external = a.strOrNull("external_name")
        if ((recipeId == null) == (external == null)) throw ToolInputError("give exactly one of recipe_id or external_name")
        val source = if (recipeId != null) {
            MealSource.FromRecipe(store.recipe(recipeId)?.id ?: throw ToolInputError("no recipe $recipeId"))
        } else MealSource.External(
            external!!,
            a.num("kcal")?.let { Nutrients(kcal = it, proteinG = a.num("protein_g") ?: 0.0, carbsTotalG = a.num("carbs_g") ?: 0.0, fatG = a.num("fat_g") ?: 0.0) },
        )
        val date = requireIsoDate(a.str("date"))
        val occasion = a.str("occasion")
        val split = a.int("split")?.also { if (it < 1) throw ToolInputError("split is a number of shares, 1 or more") }
        if (a.num("share") != null && split != null) throw ToolInputError("give split or share, not both")
        val each = a.num("share") ?: split?.let { 1.0 / it }
        if (each != null && (each <= 0 || each > 20)) throw ToolInputError("share is the part of the whole recipe each person has, above 0")
        if (each != null && recipeId == null) throw ToolInputError("split and share are for meals from a recipe_id; for a meal out give external_name with your estimate")
        val weight = a.num("weight") ?: 1.0
        if (weight <= 0) throw ToolInputError("weight is above 0")
        val replaces = a.strOrNull("replaces")?.also { id -> store.planEntry(id) ?: throw ToolInputError("there's no planned meal $id to replace; get_plan lists the ids") }
        val base = PlanEntry.idFor(date, occasion, people)
        val taken = store.planEntries(date, date).mapTo(mutableSetOf()) { it.id }.also { t -> replaces?.let { t -= it } }
        val entry = PlanEntry(
            PlanEntry.freeId(base, taken), date, occasion, source, people.map { Attendee(it, a.num("servings") ?: 1.0, share = each) }, a.strOrNull("note"), weight = weight,
        )
        val label = external ?: store.recipe(recipeId!!)?.title ?: recipeId
        // Logged after the fact: the eaten marks (and, for a recipe, cooked that day) go in the same undoable step.
        val eaten = if ((a["eaten"] as? JsonPrimitive)?.booleanOrNull == true) {
            // The recipe and the Kitchen too: a ready-to-eat recipe comes out of the inventory as it's eaten.
            val snapshot = Snapshot(
                library = BatchWiseDocument(recipes = listOfNotNull(recipeId?.let(store::recipe))),
                data = HouseholdData(household = h, plan = listOf(entry), inventory = store.inventory()),
            )
            var state = snapshot
            people.flatMap { pid -> Leftovers.eatenChanges(entry.copy(cookedOn = state.data.plan.first().cookedOn), pid, true, state, catalog).also { cs -> state = cs.fold(state) { acc, c -> c.apply(acc) } } }
        } else emptyList()
        // A recipe meal it takes the place of moves to a later day, in the same undoable step.
        val placed = Planning.place(store, listOf(entry), (if (replaces != null) "Assistant set" else if (eaten.isEmpty()) "Assistant added" else "Assistant logged") + " $occasion on $date: $label", replacing = replaces, today = today(), then = eaten)
        val moved = Planning.movedText(store, placed.moved)
        return ToolOutcome(
            buildJsonObject {
                put("entryId", entry.id); put("status", "applied")
                if (placed.moved.isNotEmpty()) putJsonArray("moved") {
                    placed.moved.forEach { m ->
                        addJsonObject {
                            put("entryId", m.to.id); put("title", (m.to.source as? MealSource.FromRecipe)?.recipeId?.let(store::recipe)?.title ?: "?")
                            put("fromDate", m.from.date); put("fromOccasion", m.from.occasionId); put("date", m.to.date); put("occasion", m.to.occasionId)
                            m.useBy?.let { put("useBy", it) }
                        }
                    }
                }
                moved?.let { put("movedMessage", it) }
            },
            listOfNotNull("Set $occasion on $date: $label", moved).joinToString(". "), placed.id,
        )
    }

    private fun moveMeal(a: JsonObject): ToolOutcome {
        val id = a.str("entry_id")
        val entry = store.planEntry(id) ?: throw ToolInputError("there's no planned meal $id; get_plan lists the ids")
        val date = a.strOrNull("date")?.let(::requireIsoDate)
        val occasion = a.str("occasion")
        val title = (entry.source as? MealSource.FromRecipe)?.recipeId?.let(store::recipe)?.title ?: (entry.source as? MealSource.External)?.name ?: entry.occasionId
        val undo = try {
            Planning.moveToOccasion(store, entry, occasion, title, date)
        } catch (e: IllegalArgumentException) {
            throw ToolInputError(e.message ?: "can't move that")
        }
        if (undo == null) return ToolOutcome(buildJsonObject { put("entryId", id); put("status", "unchanged") }, "$title is already there")
        val moved = store.planEntries(date ?: entry.date, date ?: entry.date).firstOrNull { it.occasionId == occasion && it.source == entry.source && it.attendees == entry.attendees && it.id != id }
        return ToolOutcome(buildJsonObject { put("entryId", moved?.id ?: id); put("status", "applied") }, "Moved $title to $occasion" + (date?.let { " on $it" } ?: ""), undo)
    }

    private fun getPlan(a: JsonObject): ToolOutcome {
        val from = requireIsoDate(a.str("from"))
        val to = a.strOrNull("to")?.let(::requireIsoDate) ?: from
        val entries = store.scopedPlanEntries(from, to, scopeOf(a))
        return ToolOutcome(buildJsonArray {
            entries.forEach { e ->
                add(buildJsonObject {
                    put("entryId", e.id); put("date", e.date); put("occasion", e.occasionId)
                    when (val s = e.source) {
                        is MealSource.FromRecipe -> { put("recipeId", s.recipeId); put("title", store.recipe(s.recipeId)?.title ?: "?") }
                        is MealSource.External -> { put("external", s.name); s.nutrients?.let { putJsonObject("perPersonPerServing") { nutrients(it) } } }
                        is MealSource.Leftover -> put("leftover", s.inventoryItemId)
                        MealSource.Skip -> put("skip", true)
                    }
                    putJsonArray("people") { e.attendees.forEach { at -> add("${at.personId}×${at.servings}" + (at.share?.let { s -> " (share $s of the recipe)" } ?: "")) } }
                    if (e.weight != 1.0) put("weight", e.weight)
                })
            }
        }, "Read the plan $from to $to")
    }

    private fun removeMeal(a: JsonObject): ToolOutcome {
        val id = a.str("entry_id")
        val date = id.substringBefore(':')
        store.planEntries(date, date).firstOrNull { it.id == id } ?: throw ToolInputError("no entry $id")
        val undo = store.commit("Assistant removed $id", listOf(Change.DeletePlanEntry(id)))
        return ToolOutcome(buildJsonObject { put("removed", id) }, "Removed $id", undo)
    }

    private fun shoppingList(a: JsonObject): ToolOutcome {
        val from = requireIsoDate(a.str("from"))
        val to = a.strOrNull("to")?.let(::requireIsoDate) ?: from
        val l = RangeList.build(store, catalog, from, to, scope = scopeOf(a))
        return ToolOutcome(buildJsonObject {
            putJsonObject("stores") {
                l.grouped().forEach { (store, sections) ->
                    putJsonObject(store) {
                        sections.forEach { (section, items) ->
                            putJsonArray(section) { items.forEach { i -> add(i.name + l.amount(i).let { if (it.isEmpty()) "" else ": $it" } + " [${i.key}]") } }
                        }
                    }
                }
            }
            putJsonArray("checkYouHave") { l.pantry.forEach { add(it.name) } }
            putJsonArray("fromHome") { l.fromHome.forEach { add(it.name + (it.product?.let { p -> ": ${p.name}" } ?: "")) } }
            putJsonArray("problems") { l.problems.forEach { add(it) } }
        }, "Built the shopping list $from to $to")
    }

    private fun pendingMatches(a: JsonObject): ToolOutcome {
        val limit = (a.int("limit") ?: 30).coerceIn(1, 100)
        val q = store.reviewQueue().filter { !it.skipped }.take(limit)
        return ToolOutcome(buildJsonArray {
            q.forEach { r -> add(buildJsonObject { put("name", r.displayName); put("occurrences", r.occurrences); putJsonArray("candidates") { r.candidates.forEach { cd -> add("${cd.foodId}: ${cd.name}") } } }) }
        }, "Listed ${q.size} unmatched ingredient names")
    }

    private fun confirmMatch(a: JsonObject): ToolOutcome {
        val name = a.str("name")
        val food = catalog.food(a.str("food_id")) ?: throw ToolInputError("no food ${a.str("food_id")}")
        val id = matching.confirm(name, food.id)
        return ToolOutcome(buildJsonObject { put("matched", IngredientMatcher.normalizeName(name)); put("foodId", food.id) }, "Matched “$name” → ${food.name}", id)
    }

    private fun confirmMatches(a: JsonObject): ToolOutcome {
        val pairs = (a["matches"] as? JsonArray).orEmpty().map { el ->
            val o = el as? JsonObject ?: throw ToolInputError("each match is an object")
            o.str("name") to o.str("food_id")
        }.ifEmpty { throw ToolInputError("matches is empty") }
        val check = buildJsonArray {
            pairs.forEach { (name, id) ->
                val f = catalog.food(id)
                add(buildJsonObject {
                    put("name", name); put("food_id", id)
                    if (f == null) put("error", "no such food") else { put("food", f.name); f.category?.let { put("category", it) }; put("kcalPer100g", f.per100g.kcal.roundToInt()) }
                })
            }
        }
        if ((a["dry_run"] as? JsonPrimitive)?.booleanOrNull == true) return ToolOutcome(buildJsonObject { put("dry_run", true); put("matches", check) }, "Checked ${pairs.size} matches")
        val unknown = pairs.filter { (_, id) -> catalog.food(id) == null }
        if (unknown.isNotEmpty()) throw ToolInputError("unknown food ids: ${unknown.joinToString { "${it.second} (for '${it.first}')" }}. Check them with get_foods or search_foods; nothing was saved.")
        val undo = matching.confirmAll(pairs)
        return ToolOutcome(buildJsonObject { put("matches", check); put("status", "applied") }, "Matched ${pairs.size} ingredient names", undo)
    }

    private fun getFoods(a: JsonObject): ToolOutcome {
        val ids = a.strings("ids").ifEmpty { throw ToolInputError("ids is empty") }
        return ToolOutcome(buildJsonArray {
            ids.forEach { id ->
                val f = catalog.food(id)
                add(buildJsonObject {
                    put("food_id", id)
                    if (f == null) { put("error", "no such food"); return@buildJsonObject }
                    put("name", f.name); f.category?.let { put("category", it) }; f.storeSection?.let { put("aisle", it) }
                    put("role", f.defaultRole.name); put("source", f.source?.kind ?: "household")
                    putJsonObject("per100g") { nutrients(f.per100g) }
                    if (f.unitWeightsG.isNotEmpty()) putJsonObject("gramsPer") { f.unitWeightsG.forEach { (k, v) -> put(k, v) } }
                    if (f.traits.isNotEmpty()) put("allergens", f.traits.joinToString { it.name } + if (f.traitsVerified) "" else " (unconfirmed)")
                })
            }
        }, "Looked up ${ids.size} food${if (ids.size == 1) "" else "s"}")
    }

    /** A household copy under the same id, for a USDA food: it takes precedence everywhere, and undo goes back to the database's. */
    private fun setFoodDetails(a: JsonObject): ToolOutcome {
        val food = catalog.food(a.str("food_id")) ?: throw ToolInputError("no food ${a.str("food_id")}")
        val role = a.strOrNull("role")?.let { r -> runCatching { io.github.wellnoted.batchwise.core.recipe.Role.valueOf(r.uppercase()) }.getOrElse { throw ToolInputError("role is PROTEIN, CARB, FAT, VEG, FLAVOR or FIXED") } }
        val gramsPer = (a["grams_per"] as? JsonObject)?.mapNotNull { (k, v) ->
            val unit = MeasureUnit.parse(k) ?: throw ToolInputError("unknown unit '$k' in grams_per")
            (v as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 }?.let { unit.key to it }
        }?.toMap().orEmpty()
        val edited = food.copy(
            storeSection = a.strOrNull("aisle") ?: food.storeSection,
            category = a.strOrNull("category") ?: food.category,
            defaultRole = role ?: food.defaultRole,
            unitWeightsG = food.unitWeightsG + gramsPer,
            densityGPerMl = a.num("density_g_per_ml") ?: food.densityGPerMl,
        )
        if (edited == food) throw ToolInputError("nothing to change")
        val undo = store.commit("Update ${food.name}", listOf(Change.UpsertFood(edited)))
        return ToolOutcome(
            buildJsonObject { put("food_id", edited.id); put("name", edited.name); edited.storeSection?.let { put("aisle", it) }; put("status", "applied") },
            "Updated ${food.name}" + (edited.storeSection?.takeIf { it != food.storeSection }?.let { " (aisle: $it)" } ?: ""), undo,
        )
    }

    private fun recordPrices(a: JsonObject): ToolOutcome {
        val defaultStore = a.strOrNull("store_id")
        val raw = (a["items"] as? JsonArray)?.takeIf { it.isNotEmpty() } ?: throw ToolInputError("items is required")
        val seen = raw.map { el ->
            val o = el as? JsonObject ?: throw ToolInputError("each item is an object")
            val unit = o.strOrNull("package_unit")?.let { MeasureUnit.parse(it) ?: throw ToolInputError("unknown unit '$it'") }
            PriceSeen(
                foodId = o.str("food_id"),
                storeId = o.strOrNull("store_id") ?: defaultStore ?: throw ToolInputError("store_id is required"),
                name = o.str("name"),
                priceCents = o.num("price_cents")?.roundToLong() ?: throw ToolInputError("price_cents is required"),
                packageQuantity = o.num("package_amount")?.takeIf { it > 0 }?.let { Quantity(it, unit ?: MeasureUnit.ITEM) },
                sku = o.strOrNull("sku"), seen = a.strOrNull("date"), source = a.strOrNull("source") ?: "receipt",
            )
        }
        val lines = runCatching { Prices.prepare(store, catalog, seen) }.getOrElse { throw ToolInputError(it.message ?: "couldn't read the prices") }
        return ToolOutcome(
            buildJsonObject { put("status", "waiting_for_approval"); put("lines", lines.size); put("note", "Shown to the person with checkboxes. Nothing is saved until they approve.") },
            "Read ${lines.size} price${if (lines.size == 1) "" else "s"}", prices = lines,
        )
    }

    private fun mapProduct(a: JsonObject): ToolOutcome {
        val foodId = a.str("food_id")
        val food = catalog.food(foodId) ?: throw ToolInputError("no food $foodId")
        val storeId = a.strOrNull("store_id") ?: "walmart"
        val raw = a.strOrNull("product")
        val sku = when {
            storeId == "walmart" -> io.github.wellnoted.batchwise.core.cart.WalmartLinkCart.itemIdFrom(raw ?: "") ?: throw ToolInputError("couldn't find a Walmart item id in '$raw'")
            else -> raw
        }
        val unit = a.strOrNull("package_unit")?.let { MeasureUnit.parse(it) ?: runCatching { MeasureUnit.valueOf(it.uppercase()) }.getOrNull() ?: throw ToolInputError("unknown unit $it") }
        val qty = if (storeId == Stores.HOME) Quantity(1.0, MeasureUnit.ITEM)
        else Quantity(a.num("package_amount") ?: throw ToolInputError("package_amount is required"), unit ?: throw ToolInputError("package_unit is required"))
        val price = a.int("price_cents")?.toLong()
        val product = Product(
            food.id, storeId, a.str("name"), qty, sku = sku, priceCents = price,
            priceSeen = price?.let { java.time.LocalDate.now().toString() }, priceSource = price?.let { "manual" },
        )
        val id = store.commit("Assistant mapped ${food.name} at $storeId", listOf(Change.UpsertProduct(product)))
        return ToolOutcome(buildJsonObject { put("mapped", food.id); put("store", storeId) }, "Mapped ${food.name} → ${product.name}", id)
    }

    private fun listStores(): ToolOutcome {
        val h = store.household() ?: Household()
        val all = Stores.all(h)
        val routed = Stores.foodsAt(h)
        return ToolOutcome(buildJsonObject {
            put("default_store_id", h.routing.defaultStoreId)
            put("stores", buildJsonArray {
                (all.map { it.id to it.name } + (Stores.HOME to Stores.HOME_NAME)).forEach { (id, name) ->
                    add(buildJsonObject {
                        put("store_id", id); put("name", name)
                        put("foods", buildJsonArray { routed[id].orEmpty().forEach { f -> add(buildJsonObject { put("food_id", f); put("name", catalog.food(f)?.name ?: f) }) } })
                    })
                }
            })
        }, "Listed ${all.size} stores")
    }

    private fun addStore(a: JsonObject): ToolOutcome {
        val name = a.str("name")
        val id = Stores.add(store, name)
        return ToolOutcome(buildJsonObject { put("store_id", id); put("name", name.trim()) }, "Added store ${name.trim()}")
    }

    private fun addToList(a: JsonObject): ToolOutcome {
        val raw = (a["items"] as? JsonArray)?.takeIf { it.isNotEmpty() } ?: throw ToolInputError("items is required")
        val items = raw.map { el ->
            val o = el as? JsonObject ?: throw ToolInputError("each item is an object")
            val unit = o.strOrNull("unit")?.let { MeasureUnit.parse(it) ?: runCatching { MeasureUnit.valueOf(it.uppercase()) }.getOrNull() ?: throw ToolInputError("unknown unit '$it'") } ?: MeasureUnit.ITEM
            ExtraItem(
                id = Extras.newId(), name = o.str("name"), foodId = o.strOrNull("food_id"),
                quantity = o.num("quantity")?.takeIf { it > 0 }?.let { Quantity(it, unit) },
                storeId = o.strOrNull("store_id"), section = o.strOrNull("section"), note = o.strOrNull("note"),
                keep = (o["keep"] as? JsonPrimitive)?.booleanOrNull == true, forDate = o.strOrNull("for_date"),
            )
        }
        val scope = scopeOf(a)
        val (added, undo) = runCatching { Extras.add(store, catalog, items, addedBy = "assistant", scope = scope) }.getOrElse { throw ToolInputError(it.message ?: "couldn't add") }
        return ToolOutcome(
            buildJsonObject { put("added", AppJson.encodeToJsonElement(ListSerializer(ExtraItem.serializer()), added)) },
            if (added.size == 1) "Added ${added[0].name} to the list" else "Added ${added.size} items to the list", undo,
        )
    }

    private fun addFood(a: JsonObject): ToolOutcome {
        val name = a.str("name").trim()
        val id = a.strOrNull("food_id") ?: HouseholdFoods.newId(store, name)
        val existing = store.food(id)
        if (a.strOrNull("food_id") != null && existing == null) throw ToolInputError("no household food '$id'; leave food_id out to add a new one")
        val role = a.strOrNull("role")?.let { r -> runCatching { io.github.wellnoted.batchwise.core.recipe.Role.valueOf(r.uppercase()) }.getOrElse { throw ToolInputError("role is PROTEIN, CARB, FAT, VEG, FLAVOR or FIXED") } }
        val traits = a.strings("allergens").map { t -> runCatching { io.github.wellnoted.batchwise.core.food.FoodTrait.valueOf(t.uppercase()) }.getOrElse { throw ToolInputError("unknown allergen '$t'") } }.toSet()
        val gramsPer = (a["grams_per"] as? JsonObject)?.mapNotNull { (k, v) ->
            val unit = MeasureUnit.parse(k) ?: throw ToolInputError("unknown unit '$k' in grams_per")
            (v as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 }?.let { unit.key to it }
        }?.toMap().orEmpty()
        val storeId = a.strOrNull("store_id")
        if (storeId != null && storeId != Stores.HOME && Stores.all(store.household() ?: Household()).none { it.id == storeId }) throw ToolInputError("no store $storeId; add it with add_store first")
        val food = io.github.wellnoted.batchwise.core.food.Food(
            id = id, name = name,
            per100g = Nutrients.of(a.num("kcal"), a.num("protein_g"), a.num("fat_g"), a.num("carbs_g"), a.num("fiber_g"), a.num("sugar_g"), a.num("sodium_mg")),
            densityGPerMl = a.num("density_g_per_ml") ?: existing?.densityGPerMl,
            unitWeightsG = existing?.unitWeightsG.orEmpty() + gramsPer,
            traits = traits.ifEmpty { existing?.traits.orEmpty() },
            defaultRole = role ?: existing?.defaultRole ?: io.github.wellnoted.batchwise.core.recipe.Role.FLAVOR,
            storeSection = a.strOrNull("store_section") ?: existing?.storeSection,
            category = a.strOrNull("category") ?: existing?.category,
            aliases = existing?.aliases.orEmpty(),
            source = io.github.wellnoted.batchwise.core.food.FoodSource("user"),
            traitsVerified = traits.isEmpty() && existing?.traitsVerified != false,
        )
        val undo = HouseholdFoods.save(store, food, a.strings("match_names"), storeId)
        return ToolOutcome(buildJsonObject {
            put("food_id", food.id); put("name", food.name)
            if (a.num("kcal") == null) put("note", "No calories given: recipes using it are sized from their stated nutrition until you add them.")
        }, "Added food ${food.name}", undo)
    }

    private fun routeFood(a: JsonObject): ToolOutcome {
        val food = catalog.food(a.str("food_id")) ?: throw ToolInputError("no food ${a.str("food_id")}")
        val h = store.household() ?: Household()
        val target = a.strOrNull("store_id")
        if (target != null && target != Stores.HOME && Stores.all(h).none { it.id == target })
            throw ToolInputError("no store $target; add it with add_store first")
        val id = Stores.route(store, food.id, food.name, target, h.routing.defaultStoreId)
        return ToolOutcome(buildJsonObject { put("food_id", food.id); put("store_id", target ?: h.routing.defaultStoreId) },
            if (target == null) "${food.name}: back to the default store" else "Buy ${food.name} at $target", id)
    }

    // ---- Kitchen ----

    private fun today() = java.time.LocalDate.now().toString()

    private fun location(s: String) = runCatching { StorageLocation.valueOf(s.trim().uppercase()) }.getOrElse { throw ToolInputError("location is fridge, freezer, pantry or other, not '$s'") }

    private fun level(s: String) = runCatching { StockLevel.valueOf(s.trim().uppercase()) }.getOrElse { throw ToolInputError("level is in_stock, opened, low or out, not '$s'") }

    private fun item(id: String) = store.inventory().firstOrNull { it.id == id } ?: throw ToolInputError("no inventory item $id; get_inventory lists the ids")

    private fun objects(a: JsonObject, k: String) = (a[k] as? JsonArray)?.map { it as? JsonObject ?: throw ToolInputError("each of $k is an object") }.orEmpty().ifEmpty { throw ToolInputError("$k is empty") }

    private fun commit(summary: String, changes: List<Change>, result: JsonElement = buildJsonObject { put("status", "applied") }) =
        ToolOutcome(result, summary, store.commit(summary, changes))

    private fun getInventory(a: JsonObject): ToolOutcome {
        val today = today()
        val loc = a.strOrNull("location")?.let(::location)
        val within = a.int("expiring_within_days")
        val includeOut = (a["include_out"] as? JsonPrimitive)?.booleanOrNull != false
        val h = store.household()
        val areas = store.storageAreas()
        val only = a.strOrNull("area")?.let { resolveArea(areas, it) }
        val rows = store.inventory()
            .filter { loc == null || it.location == loc }
            .filter { only == null || AreaEdits.areaOf(areas, it).id == only.id }
            .filter { includeOut && within == null || it.level != StockLevel.OUT }
            .map { it to ShelfLife.useBy(it, it.foodId?.let(catalog::food), it.recipeId?.let(store::recipe)) }
            .map { (item, useBy) -> Triple(item, useBy, if (item.inProgress) null else useBy.daysLeft(today)) }
            .filter { (_, _, d) -> within == null || d != null && d <= within }
            .sortedWith(compareBy<Triple<InventoryItem, UseBy, Int?>, Int?>(nullsLast()) { it.third }.thenBy { it.first.name.lowercase() })
        return ToolOutcome(buildJsonArray {
            rows.forEach { (item, useBy, days) ->
                add(JsonObject(AppJson.encodeToJsonElement(InventoryItem.serializer(), item).jsonObject + buildJsonObject {
                    useBy.date?.let { put("useBy", it) }; days?.let { put("daysLeft", it) }; put("basis", useBy.basis)
                    put("freshness", when { useBy.basis == "keeps" -> "ok"; days == null -> "unknown"; days < 0 -> "past"; days <= Kitchen.SOON_DAYS -> "soon"; else -> "ok" })
                    item.personId?.let { pid -> put("personName", h?.person(pid)?.name ?: pid) }
                    val area = AreaEdits.areaOf(areas, item)
                    put("areaId", area.id); put("area", buildJsonObject { put("id", area.id); put("name", area.name) })
                }))
            }
        }, "Checked the inventory (${rows.size})")
    }

    private fun addPurchase(a: JsonObject): ToolOutcome {
        val purchases = objects(a, "items").map { o ->
            val unit = o.strOrNull("unit")?.let { MeasureUnit.parse(it) ?: throw ToolInputError("unknown unit '$it'") } ?: MeasureUnit.ITEM
            Purchase(
                name = o.strOrNull("name") ?: throw ToolInputError("each item needs a name"), foodId = o.strOrNull("food_id"),
                quantity = Quantity(o.num("count")?.takeIf { it > 0 } ?: 1.0, unit),
                unitSize = o.num("unit_size")?.takeIf { it > 0 }?.let { Quantity(it, o.strOrNull("unit_size_unit")?.let { u -> MeasureUnit.parse(u) ?: throw ToolInputError("unknown unit '$u'") } ?: MeasureUnit.G) },
                location = o.strOrNull("location")?.let(::location), expires = o.strOrNull("expires")?.let(::requireIsoDate), note = o.strOrNull("note"),
            )
        }
        val matches = store.confirmedMatches()
        val changes = Purchases.changes(purchases.map { Kitchen.byWeight(it, catalog, matches) }, store.inventory(), catalog, today(), Kitchen::newId, matches, store.storageAreas())
        return commit(if (purchases.size == 1) "Add ${purchases[0].name}" else "Add ${purchases.size} things to the kitchen", changes, buildJsonObject { put("status", "applied"); put("added", purchases.size) })
    }

    private fun adjustInventory(a: JsonObject): ToolOutcome {
        val changes = objects(a, "items").map { o ->
            val item = item(o.str("id"))
            val by = o.num("by")?.takeIf { it != 0.0 } ?: throw ToolInputError("'by' is required and not 0")
            if (item.quantity == null && by < 0) throw ToolInputError("${item.name} isn't counted: set its level (opened, low, out) instead")
            Change.AdjustInventory(item.id, by, item.name)
        }
        return commit(if (changes.size == 1) changes[0].describe() else "Adjust ${changes.size} inventory items", changes)
    }

    private fun setLevels(a: JsonObject): ToolOutcome {
        val on = today()
        val changes = objects(a, "items").map { o -> item(o.str("id")).let { Change.SetInventoryLevel(it.id, level(o.str("level")), on, it.name) } }
        return commit(if (changes.size == 1) changes[0].describe() else "Update ${changes.size} inventory levels", changes)
    }

    private fun resolveArea(areas: List<io.github.wellnoted.batchwise.core.household.StorageArea>, ref: String) =
        try { io.github.wellnoted.batchwise.core.household.StorageAreas.resolve(areas, ref) } catch (e: IllegalArgumentException) { throw ToolInputError(e.message ?: "unknown storage area") }

    private fun listAreas(): ToolOutcome {
        val listing = AreaEdits.listing(store.household(), store.inventory())
        return ToolOutcome(buildJsonArray {
            listing.forEach { l -> add(buildJsonObject { put("id", l.area.id); put("name", l.area.name); put("type", l.area.type.name.lowercase()); put("items", l.count) }) }
        }, "Listed the storage areas")
    }

    private fun moveInventory(a: JsonObject): ToolOutcome {
        val item = item(a.str("id"))
        val areas = store.storageAreas()
        val named = a.strOrNull("area")?.let { resolveArea(areas, it) }
        val type = a.strOrNull("to")?.let(::location)
        if (named != null && type != null && named.type != type) throw ToolInputError("${named.name} is a ${named.type.name.lowercase()} area, not a ${type.name.lowercase()} one")
        val target = named ?: (type ?: throw ToolInputError("give area, or to (fridge, freezer, pantry or other)")).let { t ->
            io.github.wellnoted.batchwise.core.household.StorageAreas.onlyAreaOf(areas, t)
                ?: throw ToolInputError("there is more than one ${t.name.lowercase()} area, so say which one (area): " + io.github.wellnoted.batchwise.core.household.StorageAreas.describe(areas.filter { it.type == t }))
        }
        val to = target.type
        val count = a.num("count")
        val amount = item.quantity?.amount
        if (count != null) {
            if (count <= 0) throw ToolInputError("count must be positive")
            if (amount == null) throw ToolInputError("${item.name} isn't counted, so it moves as a whole: leave count out")
            if (count > amount + 1e-9) throw ToolInputError("there are only ${InventoryStock.fmt(amount)} of ${item.name}")
        }
        val partial = count != null && amount != null && count < amount - 1e-9
        if (!partial && AreaEdits.areaOf(areas, item).id == target.id) throw ToolInputError("${item.name} is already in ${target.name}")
        val change = AreaEdits.move(item, target, today(), count = count.takeIf { partial }, newId = if (partial) Kitchen.newId() else null)
        return commit(change.describe(), listOf(change))
    }

    private fun setUseBy(a: JsonObject): ToolOutcome {
        val item = item(a.str("id"))
        val date = a.strOrNull("date")?.takeIf { it != "null" }?.let(::requireIsoDate)
        val estimated = (a["estimated"] as? JsonPrimitive)?.booleanOrNull == true
        return commit(
            if (date == null) "Estimate when ${item.name} goes off" else "${item.name}: use by $date",
            listOf(Change.SetInventoryExpiry(item.id, date, estimated, item.name)),
        )
    }

    private fun thawPlan(a: JsonObject): ToolOutcome {
        val from = a.strOrNull("from")?.let(::requireIsoDate) ?: today()
        val to = a.strOrNull("to")?.let(::requireIsoDate) ?: java.time.LocalDate.parse(from).plusDays(2).toString()
        if (to < from) throw ToolInputError("to is before from")
        if (java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(from), java.time.LocalDate.parse(to)) > 31) throw ToolInputError("at most 31 days")
        val schedule = Thaw.load(store, catalog, from, to)
        return ToolOutcome(AppJson.encodeToJsonElement(ThawSchedule.serializer(), schedule), "Checked what to thaw (${schedule.steps.size})")
    }

    private fun recordCooking(a: JsonObject): ToolOutcome {
        val on = a.strOrNull("date")?.let(::requireIsoDate) ?: today()
        val grams = (a["cooked_grams"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 }?.let { k to it } }?.toMap().orEmpty()
        val recipeIds = a.strings("recipe_ids")
        val plan = when {
            a.strings("entry_ids").isNotEmpty() -> Cook.plan(store, catalog, a.strings("entry_ids"), on, grams)
            recipeIds.isNotEmpty() -> {
                val from = a.strOrNull("from")?.let(::requireIsoDate) ?: on
                val to = a.strOrNull("to")?.let(::requireIsoDate) ?: java.time.LocalDate.parse(from).plusDays(6).toString()
                val ids = store.planEntries(from, to).filter { e -> e.cookedOn == null && (e.source as? MealSource.FromRecipe)?.recipeId in recipeIds }.map { it.id }
                if (ids.isEmpty()) throw ToolInputError("no uncooked planned meals of those recipes between $from and $to")
                Cook.plan(store, catalog, ids, on, grams)
            }
            a.strOrNull("recipe_id") != null -> {
                val r = store.recipe(a.str("recipe_id")) ?: throw ToolInputError("no recipe ${a.str("recipe_id")}")
                Cook.planUnplanned(
                    store, catalog, r, on, servings = a.num("servings")?.takeIf { it > 0 } ?: r.servings, leftovers = a.int("leftovers") ?: 0,
                    location = a.strOrNull("leftover_location")?.let(::location) ?: StorageLocation.FRIDGE,
                )
            }
            else -> throw ToolInputError("give entry_ids, recipe_ids or recipe_id")
        }
        val apply = (a["apply"] as? JsonPrimitive)?.booleanOrNull != false
        val status = when { plan.changes.isEmpty() -> "nothing to do"; apply -> "applied"; else -> "preview" }
        val result = buildJsonObject {
            put("status", status)
            put("used", AppJson.encodeToJsonElement(ListSerializer(UsedLine.serializer()), plan.used))
            put("notTracked", buildJsonArray { plan.notTracked.forEach { add(it) } })
            put("leftovers", AppJson.encodeToJsonElement(ListSerializer(InventoryItem.serializer()), plan.leftovers))
            put("notes", buildJsonArray { plan.notes.forEach { add(it) } })
        }
        val summary = "Cooked: " + Cook.madeText(plan).replaceFirstChar { it.lowercase() }
        return if (status == "applied") ToolOutcome(result, summary, Cook.commit(store, plan, summary)) else ToolOutcome(result, if (apply) "Nothing to cook" else "Previewed cooking")
    }

    private fun markEaten(a: JsonObject): ToolOutcome {
        val entry = store.planEntry(a.str("entry_id")) ?: throw ToolInputError("no planned meal ${a.str("entry_id")}; get_plan lists the ids")
        val eaten = (a["eaten"] as? JsonPrimitive)?.booleanOrNull != false
        val people = a.strings("people").ifEmpty { entry.attendees.map { it.personId } }
        people.forEach { pid -> if (entry.attendees.none { it.personId == pid }) throw ToolInputError("$pid isn't at that meal") }
        // One logged change per person, as when each taps Eaten; the last one is offered for undo.
        val undo = people.map { pid -> Balance.setEaten(store, catalog, entry, pid, eaten) }.lastOrNull()
        return ToolOutcome(
            buildJsonObject { put("status", "applied"); put("people", buildJsonArray { people.forEach { add(it) } }); put("eaten", eaten) },
            (if (eaten) "Ate " else "Hadn't eaten ") + "${entry.occasionId} on ${entry.date}", undo,
        )
    }

    private fun batch(id: String) = Batches.item(store, id) ?: throw ToolInputError("no batch in progress $id; list_processes lists the ids")

    private fun startProcess(a: JsonObject): ToolOutcome {
        val recipe = a.strOrNull("recipe_id")?.let { store.recipe(it) ?: throw ToolInputError("no recipe $it") }
        val spec = when {
            recipe != null -> recipe.process ?: throw ToolInputError("${recipe.title} doesn't start a process; give template or kind")
            a.strOrNull("template") != null -> ProcessTemplates.byId(a.str("template")) ?: throw ToolInputError("no template '${a.str("template")}'; process_templates lists them")
            a.strOrNull("kind") != null -> ProcessTemplates.byId(a.str("kind"))
                ?: Batches.custom(a.str("kind"), a.int("min_days") ?: 3, a.int("max_days"), a.int("check_every_days"), a.int("keep_days"))
            else -> throw ToolInputError("give template, recipe_id or kind")
        }
        val change = Batches.startChange(spec, a.strOrNull("name") ?: recipe?.title ?: "", today(), a.strOrNull("vessel"), a.strOrNull("notes"), recipe?.id)
        return commit("Start ${change.item.name}", listOf(change), buildJsonObject { put("status", "applied"); put("id", change.item.id); put("name", change.item.name) })
    }

    // ---- Helpers ----

    private fun kotlinx.serialization.json.JsonObjectBuilder.nutrients(n: Nutrients) {
        put("kcal", n.kcal.roundToInt()); put("proteinG", n.proteinG.round1()); put("carbsG", n.carbsTotalG.round1()); put("fatG", n.fatG.round1())
        put("fiberG", n.fiberG.round1()); put("sugarG", n.sugarG.round1()); put("sodiumMg", n.sodiumMg.roundToInt())
    }

    private fun Double.round1() = kotlin.math.round(this * 10) / 10

    private fun JsonObject.strOrNull(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.str(k: String) = strOrNull(k) ?: throw ToolInputError("$k is required")
    private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.roundToInt() }
    private fun JsonObject.strings(k: String) = (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

    /** A small builder for JSON Schema objects. */
    private class SchemaBuilder {
        val props = linkedMapOf<String, JsonObject>()
        val required = mutableListOf<String>()
        private fun add(name: String, schema: JsonObject, req: Boolean) { props[name] = schema; if (req) required += name }
        fun str(n: String, d: String, required: Boolean = false) = add(n, buildJsonObject { put("type", "string"); put("description", d) }, required)
        fun num(n: String, d: String, required: Boolean = false) = add(n, buildJsonObject { put("type", "number"); put("description", d) }, required)
        fun int(n: String, d: String, required: Boolean = false) = add(n, buildJsonObject { put("type", "integer"); put("description", d) }, required)
        fun strArray(n: String, d: String, required: Boolean = false) =
            add(n, buildJsonObject { put("type", "array"); put("description", d); putJsonObject("items") { put("type", "string") } }, required)
        fun arr(n: String, d: String, required: Boolean = false) = add(n, buildJsonObject { put("type", "array"); put("description", d); put("items", buildJsonObject { put("type", "object") }) }, required)
        fun obj(n: String, d: String, required: Boolean = false) = add(n, buildJsonObject { put("type", "object"); put("description", d) }, required)
        fun bool(n: String, d: String, required: Boolean = false) = add(n, buildJsonObject { put("type", "boolean"); put("description", d) }, required)
    }

    private fun spec(name: String, description: String, build: SchemaBuilder.() -> Unit): ToolSpec {
        val b = SchemaBuilder().apply(build)
        return ToolSpec(name, description, buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { b.props.forEach { (k, v) -> put(k, v) } }
            if (b.required.isNotEmpty()) putJsonArray("required") { b.required.forEach { add(it) } }
        })
    }
}
