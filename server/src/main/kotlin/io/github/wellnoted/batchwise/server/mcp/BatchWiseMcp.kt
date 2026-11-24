package io.github.wellnoted.batchwise.server.mcp

import io.github.wellnoted.batchwise.server.exportMeals
import io.github.wellnoted.batchwise.server.exportWorkbook
import io.github.wellnoted.batchwise.server.parseUnitSystem
import io.github.wellnoted.batchwise.core.cart.CartHandoff
import io.github.wellnoted.batchwise.core.cart.ProductQuote
import io.github.wellnoted.batchwise.core.inventory.BeanPrep
import io.github.wellnoted.batchwise.core.units.UnitSystem
import io.github.wellnoted.batchwise.core.cart.WalmartLinkCart
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.planning.MealMoves
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.state.TripChanges
import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.CheckQuestion
import io.github.wellnoted.batchwise.core.inventory.Cookable
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.server.BarcodeLookupView
import io.github.wellnoted.batchwise.server.CookBody
import io.github.wellnoted.batchwise.server.CookResult
import io.github.wellnoted.batchwise.server.Decision
import io.github.wellnoted.batchwise.server.ExpiringSoon
import io.github.wellnoted.batchwise.server.LinkReport
import io.github.wellnoted.batchwise.server.PurchaseResult
import io.github.wellnoted.batchwise.server.addPurchases
import io.github.wellnoted.batchwise.server.adjustInventory
import io.github.wellnoted.batchwise.server.cook
import io.github.wellnoted.batchwise.server.markEatenChanges
import io.github.wellnoted.batchwise.server.BalanceView
import io.github.wellnoted.batchwise.server.balances
import io.github.wellnoted.batchwise.server.containerShares
import io.github.wellnoted.batchwise.server.setBalancing
import io.github.wellnoted.batchwise.server.WaterView
import io.github.wellnoted.batchwise.server.logWater
import io.github.wellnoted.batchwise.server.water
import io.github.wellnoted.batchwise.core.planning.BalanceSettings
import io.github.wellnoted.batchwise.server.cookable
import io.github.wellnoted.batchwise.server.expiringSoon
import io.github.wellnoted.batchwise.server.inventoryCheck
import io.github.wellnoted.batchwise.server.inventoryView
import io.github.wellnoted.batchwise.server.inventoryItem
import io.github.wellnoted.batchwise.server.AreaResult
import io.github.wellnoted.batchwise.server.AreaView
import io.github.wellnoted.batchwise.server.addArea
import io.github.wellnoted.batchwise.server.CategoryResult
import io.github.wellnoted.batchwise.server.CategoryView
import io.github.wellnoted.batchwise.server.addCategory
import io.github.wellnoted.batchwise.server.listCategories
import io.github.wellnoted.batchwise.server.removeCategory
import io.github.wellnoted.batchwise.server.setItemCategories
import io.github.wellnoted.batchwise.server.updateCategory
import io.github.wellnoted.batchwise.server.areaFor
import io.github.wellnoted.batchwise.server.listAreas
import io.github.wellnoted.batchwise.server.removeArea
import io.github.wellnoted.batchwise.server.renameArea
import io.github.wellnoted.batchwise.server.resolveArea
import io.github.wellnoted.batchwise.core.household.StorageAreas
import io.github.wellnoted.batchwise.server.linkInventory
import io.github.wellnoted.batchwise.server.lookupBarcode
import io.github.wellnoted.batchwise.server.markChecked
import io.github.wellnoted.batchwise.server.markEaten
import io.github.wellnoted.batchwise.server.weighBatch
import io.github.wellnoted.batchwise.server.moveInventory
import io.github.wellnoted.batchwise.server.newInventoryId
import io.github.wellnoted.batchwise.server.pendingDecisions
import io.github.wellnoted.batchwise.server.saveInventoryItems
import io.github.wellnoted.batchwise.server.setInventoryLevels
import io.github.wellnoted.batchwise.server.setUseBy
import io.github.wellnoted.batchwise.server.thawPlan
import io.github.wellnoted.batchwise.server.AdvanceProcessBody
import io.github.wellnoted.batchwise.server.DiscardProcessBody
import io.github.wellnoted.batchwise.server.FinishProcessBody
import io.github.wellnoted.batchwise.server.LogProcessBody
import io.github.wellnoted.batchwise.server.StartProcessBody
import io.github.wellnoted.batchwise.server.StartProcessResult
import io.github.wellnoted.batchwise.server.advanceProcess
import io.github.wellnoted.batchwise.server.discardProcess
import io.github.wellnoted.batchwise.server.finishProcess
import io.github.wellnoted.batchwise.server.listProcesses
import io.github.wellnoted.batchwise.server.logProcess
import io.github.wellnoted.batchwise.server.processAttention
import io.github.wellnoted.batchwise.server.setHomemadeBeans
import io.github.wellnoted.batchwise.server.setAppliance
import io.github.wellnoted.batchwise.server.setInstantPotBeans
import io.github.wellnoted.batchwise.server.equipmentJson
import io.github.wellnoted.batchwise.server.cookingTimesJson
import io.github.wellnoted.batchwise.server.upcomingPrep
import io.github.wellnoted.batchwise.server.processTemplates
import io.github.wellnoted.batchwise.server.startProcess
import io.github.wellnoted.batchwise.core.inventory.ProcessSpec
import io.github.wellnoted.batchwise.core.inventory.ProcessStatus
import io.github.wellnoted.batchwise.core.inventory.ThawSchedule
import io.github.wellnoted.batchwise.server.web.parseLevel
import io.github.wellnoted.batchwise.server.web.parseLocation
import io.github.wellnoted.batchwise.core.importing.web.SchemaOrgRecipeParser
import io.github.wellnoted.batchwise.core.importing.web.WebImportResult
import io.github.wellnoted.batchwise.core.interchange.ExistingRecipe
import io.github.wellnoted.batchwise.core.interchange.OnConflict
import io.github.wellnoted.batchwise.core.interchange.RecipeFiles
import io.github.wellnoted.batchwise.core.interchange.RecipeImport
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodSource
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.nutrition.Nutrient
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.ActivityLevel
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.people.Sex
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Drinks
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.recipe.SubstitutionFeedback
import io.github.wellnoted.batchwise.core.recipe.SubstitutionRating
import io.github.wellnoted.batchwise.core.record.MealRecords
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.shopping.Store
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.PortionResult
import io.github.wellnoted.batchwise.server.BatchWiseService
import io.github.wellnoted.batchwise.server.swapIngredient
import io.github.wellnoted.batchwise.server.Config
import io.github.wellnoted.batchwise.server.CreatePlanBody
import io.github.wellnoted.batchwise.server.PlanPreview
import io.github.wellnoted.batchwise.server.MatchReport
import io.github.wellnoted.batchwise.server.ForbiddenException
import io.github.wellnoted.batchwise.server.NotFoundException
import io.github.wellnoted.batchwise.server.UnmappedFamily
import io.github.wellnoted.batchwise.server.UnmappedFood
import io.github.wellnoted.batchwise.core.cart.ProductRule
import io.github.wellnoted.batchwise.core.cart.RankedProduct
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import kotlin.math.roundToLong
import io.github.wellnoted.batchwise.server.DishView
import io.github.wellnoted.batchwise.server.PriceSeen
import io.github.wellnoted.batchwise.server.PortionView
import io.github.wellnoted.batchwise.server.SubmitResult
import io.github.wellnoted.batchwise.server.DrinksView
import io.github.wellnoted.batchwise.server.UncategorizedDish
import io.github.wellnoted.batchwise.server.auth.Access
import io.github.wellnoted.batchwise.core.state.Domain
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.web.ApiJson
import io.github.wellnoted.batchwise.server.store.ImageStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.PrepSessionView
import io.github.wellnoted.batchwise.server.web.ShoppingListView
import io.github.wellnoted.batchwise.server.web.principal
import io.github.wellnoted.batchwise.server.web.respondJson
import io.ktor.server.request.receiveText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.application.pluginOrNull
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.modelcontextprotocol.kotlin.sdk.server.DnsRebindingProtection
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.ServerSession
import io.modelcontextprotocol.kotlin.sdk.server.StreamableHttpServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ListToolsRequest
import io.modelcontextprotocol.kotlin.sdk.types.ListToolsResult
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import io.modelcontextprotocol.kotlin.sdk.types.Method
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Files
import java.util.UUID

/** The most meals one set_meals call takes: a month of several meals a day for a household. */
private const val MAX_MEALS = 200

private const val INSTRUCTIONS = """
BatchWise is a household meal-prep planner. Use these tools to read and change its recipes, meal plan, inventory and shopping lists.
- Dates are ISO yyyy-MM-dd. Occasions are ids from the person's day template (get_household lists them), such as breakfast, lunch, dinner, snack1. You can also use a new id for an extra meal.
- Portions are computed per person from their calorie and macro targets. Never hand-scale recipes; ask get_recipe with people=… instead.
- Calorie balancing (set_balancing, off unless a person turns it on): a day someone went over or under is evened out over the coming days by making only their portions smaller or bigger, never the recipes or batches. A meal from a box is then a smaller or bigger share of it, and the rest stays as leftovers. get_recipe says when a portion is balanced. If set_balancing or get_household shows someone running over for two weeks, gently suggest working their calories out again; don't push.
- When someone says they had more or less than planned, record what they ate with set_portion: amounts for single ingredients ("4 eggs, same toast"), scale for the whole meal (a multiple of their portion), share when they had a part of the whole recipe (half the pizza). Never edit the recipe for it. get_recipe with people shows what each line of their portion was.
- Fast food, restaurant meals and meals from a photo stay set_meal with external_name and your real estimate of what was eaten, even when it's well over their target.
- When people split one whole recipe (a pizza shared with Ande, a cake, a pot of soup), plan or record it as a fixed share, never by hand-scaling: set_meal with split=N (equal shares, one for each person in people) or share=0.5 (each has that part of the whole recipe), or set_portion with share for someone who had X of it. They get that much of the recipe as written, its real calories and nutrients count in the day, nothing is squeezed to the occasion's share and nothing is taken from its other meals, so the day simply ends over target, with no warning to give. With calorie balancing on, the extra evens out over the coming days; with it off nothing else changes. The existing rule stands for food that isn't cooked from a recipe: fast food and meals out are set_meal with external_name and a real estimate.
- How much to make is the user's choice, not the plan's. A one-off bake or cook (a cake, a pizza) goes on the plan once, as one set_meal with split or share, which shops for and cooks exactly one batch. Spreading a recipe over several days is something the user opts into: ask, or follow what they said, and then use create_plan with portions_per_cook (batch=spread) or set one meal per day. Never default to a week of one recipe.
- An occasion can hold several meals for the same people (a main and a dessert, two snacks). set_meal and set_meals always add a meal beside what's there; nothing is replaced or pushed out. Each meal can carry a weight: the share of the occasion's calories it is sized to, against the other meals there (equal when unset, so two meals split it evenly). To swap a meal pass replaces=its entry id, or use remove_meal. move_meal puts a planned meal at another food occasion (dinner to a snack, lunch to breakfast) on the same or another day, keeping what was cooked, eaten and boxed; never into or out of drinks.
- Writes return status "applied" or "proposed". A proposal waits for a person to approve it in the app, so tell the user it's pending. A household can choose to approve assistants' changes automatically, so go by each result's status, not by your token.
- Travel mode (set_travel_mode, add_trip_guest, remove_trip_guest): a household member can plan, shop and cook apart from the household, alone or with the members who travel with them. get_household shows each person's tripId and travelMode and the parties under trips. A party's meals, shopping list, hand-added items and store-cart record are its own: pass trip=<trip id> to get_plan, build_shopping_list, prep_session, add_to_list, list_extra_items, walmart_cart_links and kroger_cart for a trip, and leave it out for the household (whose plan, list, thaw reminders and prep prompts leave the travellers out). Plan a trip's meals with only its party (the members travelling and its guests): a meal can't mix someone away with people at home or on another trip, and the write is refused. Guests: add_trip_guest (traveler is the member bringing them) with a count adds "Guest A", "Guest B" at a standard 2000 kcal; for someone known, give a name with sex, height_cm, weight_kg (calories come from the body) and any allergies or diets, and they're saved as a friend a later trip can bring back with saved_person. Switch travel mode on or off only when the user says so; turning it off for the last traveller ends the trip and removes its generic guests (Undo brings them back).
- A spreadsheet of the meals and ingredients for a date range ("send me the week as a spreadsheet", a trip's meals for the family): export_meals_csv returns CSV text with a file name for each table (meals, ingredients, totals; pass sheet for one). Pass trip for a travelling party, leave it out for the household. Amounts are oz and fl oz (units=us, the default) or g and ml, with a grams column always. Give the text as it is (it starts with a byte order mark for Excel); it is read-only and the portions are the ones the app shows. For a real spreadsheet file use export_meals_xlsx (formatted workbook, base64 in the result; only for tools that can save a file), or point the person to Settings > Export to a spreadsheet, whose one Download button makes it.
- Imported recipes must have ingredients linked to foods before they can be portioned. Run match_ingredients, then resolve what it can't decide with search_foods and confirm_ingredient_match.
- Recipes use the BatchWise JSON format: ingredient quantities are for the recipe's full `servings`, units are enum names (G, ML, TSP, TBSP, CUP, ITEM, CLOVE, …), and roles (PROTEIN, CARB, FAT, VEG, FLAVOR, FIXED) drive macro balancing.
- Recipe steps say what to do, never how much: "toast the bread", "crack the eggs", not "toast 2 slices". Amounts live only in the ingredient list, because each person's portion is scaled to their targets. Don't change servings or amounts to make the steps fit. Keep steps short, one action each.
- Inventory is kept the way people talk about it: whole units ("2 cans", "1 box") plus a level for partly used things (opened, low, out). Don't ask anyone to weigh anything, and never ask for expiry dates: use-by dates are estimated from the kind of food and when it was added, opened or frozen (get_inventory shows useBy, daysLeft, freshness and how it was worked out). Use set_use_by only when the user reads a date off a pack or corrects one, or with estimated=true when you know a food keeps differently.
- A cooked batch can carry a weight, but never ask anyone to weigh anything: record one only when the user gives it (or an estimate, with estimated=true) with weigh_batch. A recipe that's cooked and sitting in the kitchen has a share for each person: get_recipe with people (ofBatch) and get_inventory (plannedShares) say "about 35% of the batch" and, once the batch has a weight, "take about 310 g". Quote that text as given, keep "about", and say when the weight is an estimate. A lasagna, pizza or cake that stays in one container to cut portions from is recorded with record_cooking whole_dish=[recipe ids]; mark_eaten then takes the person's share off what's left, so the next portion adjusts. Don't invent a weight or a share.
- Never assume anything was eaten, used up or thrown out. Change the inventory only when the user says so: adjust_inventory for counts ("used 2 eggs" is by -2), set_inventory_level for opened, low or out, move_inventory to freeze or thaw something.
- Storage areas: the household names where it keeps food ("Garage freezer", "Kitchen fridge"), each with a type (fridge, freezer, pantry, other) that drives use-by estimates and freezing. list_areas shows them with their item counts (every household has at least Fridge, Freezer, Pantry and Other); get_inventory shows each item's area and filters by area; update_inventory, move_inventory, add_purchase and record_cooking (leftover_area) take an area by id or name (case-insensitive). When a household has several areas of one type (four freezers), ask which one rather than guess: a write that names only a location with several areas is refused with the choices listed. Add, rename and remove areas with add_area, rename_area and remove_area only when the user asks; renaming never changes where items are. remove_area refuses while the area still holds items: ask where they go and pass move_items_to (moving between types freezes or thaws them like move_inventory). Area writes are applied or proposed like any other; an area that is only proposed can't be used until it's approved.
- "I just bought…", a receipt or a scanned barcode: add_purchase, one call for the whole trip (give an area when it says where it goes). lookup_barcode says what a barcode is.
- When the user cooks, call record_cooking: it takes what the recipes used out of the inventory, marks the planned meals cooked, and boxes portions for later days as leftovers (frozen when they'd outlast the fridge). When they eat a meal cooked ahead or a leftover, call mark_eaten so its container comes out.
- A recipe meal the user tells you about after they've had it (made on the spot, or not cooked through the app): record it with set_meal and eaten=true, or mark_eaten if it's already planned. Either way it counts as made that day, so its ingredients stay off the shopping list. Outside meals (external_name) never add to the shopping list, so log them as before.
- "What can I make tonight?": what_can_i_cook (ready, or one or two things missing). Before planning, look at expiring_soon and favour recipes that use those items; create_plan does too, and fills meals from leftovers nobody has planned. Suggest freezing what won't be used in time.
- Thawing: thaw_plan lists what to move from the freezer to the fridge and by when (the evening before, earlier for a whole bird or a roast). Pass the user's local time as now. In the evening, or when asked "what do I need to take out?", tell them what's due; once they've moved it, apply each step with move_inventory (id, to, count). For a too_late step, pass on its quickThaw advice instead.
- Things being made (kombucha, sauerkraut, kimchi, hot sauce, yogurt, sprouts, cures, a sourdough starter) are inventory items with a process. Start one with start_process: a template (process_templates), a recipe that makes one, or a kind with its stages (day ranges, where it sits, how often to check or feed it). Don't invent stages the user didn't describe when a template fits.
- Once a day, or when asked "what needs doing?", run process_attention and mention what's due in one message: tasting, feeding, bottling, or anything past its longest time. Log what the user did with log_process (check, feed or note, with their taste words and pH if they give one; next_in_days for "try again in two days"), move it on with advance_process, and finish_process when it's done (it becomes ordinary stock in the fridge with a use-by). discard_process only when the user says it's gone wrong or is retired.
- Equipment: get_household lists the household's appliances (equipment; equipmentSet false means the standard kitchen is assumed) and instantPotBeans. When the user says what they cook with ("we have a double oven and an Instant Pot, two big burners"), call set_appliance for each (double_oven is its own kind, never two ovens) and, if they have an Instant Pot and want it, set_instant_pot_beans. Prep sessions follow it. cooking_times answers "how long do black beans take" from a built-in table.
- Homemade beans: if the household prefers cooking dried beans to buying canned (get_household: homemadeBeans, off unless a person turns it on; set_homemade_beans changes it only when the user asks), upcoming_prep lists the beans a planned meal will need and when to start them (start-by, an overnight soak included). Look at it when planning and once a day with process_attention, and tell the user what to start and when. Start one with the item's start_process call (template cook-dried-beans, a bean_type, the dry weight; no soak unless the user soaks, and pressure-cook times are typical Instant Pot times from dry), advance_process through the pressure cook, the release and the box, and finish_process only when the user says how much they got (amount, unit; food_id of the cooked beans; location fridge or freezer). Nothing is added to the inventory, or counted as eaten or used, until then. With it on, the shopping list leaves out canned beans a home batch covers and shows them under homeCooked; with it off nothing changes. Weights in upcoming_prep follow units (us default, or metric): use the user's.
- A recipe that starts a process has a process field (save_recipe with "process": {"template": "kombucha"}, or a kind and stages); start_process with its recipe_id takes its ingredients out of the inventory like cooking.
- Now and then (when planning, or when asked), run inventory_check and ask its few questions in one message. Apply the answers with mark_inventory_checked ("still have it"), set_inventory_level or adjust_inventory.
- Inventory items need a food to meet recipes and lists: link_inventory links the clear ones, and list_pending_matches shows what's left (recipe and inventory names together) for confirm_ingredient_matches.
- When something else should take a planned recipe meal's place (eating out instead, a different recipe, skipping it), use set_meal with replaces=its entry id: the planned meal isn't lost, it moves to a later free slot with its cook date and containers, since its food was bought or cooked. Tell the user where it went (moved in the result), and that it's past its use-by then when useBy is given. Without replaces, set_meal adds beside it. Use remove_meal only when they want the meal gone for good.
- When the user says which meals they want on several days ("tacos Monday, pasta Tuesday…"), set them all with one set_meals call, never one set_meal per meal.
- To plan several days, use create_plan: show the user the preview (recipes, days, people, notes), then call it again with apply=true and the same seed. Don't call set_meal day by day. Ask before applying unless the user said to go ahead. To change one recipe in the preview, pick from its alternatives and, after applying, use swap_plan_chunk.
- To talk someone through cooking several planned recipes at once, use prep_session.
- A recipe is prepped in bulk (cooked once and eaten over several days; the default), made fresh (cooked each time it's eaten, never ahead, like a fried egg on toast) or ready to eat (nothing to cook or prepare, like kimchi or yogurt eaten straight from the pack). get_recipe and search_recipes show which as prep. When the user says a recipe is made to order, cooked on the day, or not something they prep ahead, mark it with set_recipe_prep prep=fresh. When you save something eaten as it comes (a snack from the jar, a piece of fruit, a bought yogurt), save it with prep=ready_to_eat. Don't batch a fresh or ready-to-eat recipe when planning: create_plan already gives it one day each, so don't stretch it over days with set_meal or swap_plan_chunk either. Prep sessions leave both out, and record_cooking never boxes them for later days. A ready-to-eat recipe is never cooked, so it comes out of the inventory when it's marked eaten (mark_eaten, or set_meal with eaten=true).
- Recipes come in dishes: search_recipes returns one result per dish with its versions (diet or size variations, forks). To vary a dish, get_recipe it, change what differs and save it with save_recipe under a new id, with variant_of and variant_label.
- A dish's category (breakfast, main, snack or drink) only decides where it shows when browsing. Any recipe can be planned for any occasion, and is then portioned for that occasion's target. Drinks are never planned as meals.
- Drinks: suggest them only when the user asks, and never alcohol for anyone who avoids it (get_household: avoidsAlcohol, always true for a child).
- Drink pairings (set_recipe_pairings) are drinks with alcohol that go with a meal: wine, beer, cider, spirits, cocktails. Not tea, coffee or soft drinks. Give each one serving_ml, abv and kcal for one drink, your best estimate: a drink is counted by its calories and its alcohol, not by macros.
- A mixed drink is tied to a drink recipe, so its nutrition counts (a bloody mary with bacon has protein): search_recipes with category drink for a close match first; if there's none, save one with save_recipe, category drink, ingredients linked to foods so it draws on the inventory, then pair it by its recipe_id.
- Drinks on the day are each person's own, not the household's: add_drink puts a drink on one person's plan (person) as its own card, from a meal's pairing (entry_id and pairing) or any drink, alcoholic or not (tea, a smoothie recipe). When the user had or will have a drink that isn't tied to a meal, call add_drink with only date and the drink: no occasion, and never record it as a meal. One drink is one serving of its recipe. Different drinks get separate cards. Adding a drink counts one for each person it's for, and adding the same drink to the same day again counts one more. Each person changes how many they had with set_drink_count, for themselves only; 0 takes them off the drink, and the card goes when nobody's left; get_drinks shows drinks (onItsOwn for one not with a meal), counts, calories and alcohol per person and day. Nobody who avoids alcohol can be given or counted for a drink with alcohol.
- Water is each person's own and has no calories: "I drank a bottle of water" is log_water for that person (container glass or bottle, their own sizes, or an amount), never add_drink or a meal. get_water reads their day against their goal.
- "What did I eat this month?" for a doctor or dietitian: export_meal_record gives one person's meals marked eaten, drinks they counted and water they logged, with amounts, nutrients, day totals against targets and estimates flagged. Planned meals they didn't mark aren't in it.
- To move recipes between a phone, another household and you: export_recipes gives a recipe file (batchwise-recipes v1, what the phone's Share makes), import_recipes takes one. Recipes already there are kept beside them unless on_conflict=replace.
- A recipe with no nutrition yet (ingredients not linked to foods) is scaled by servings instead of portioned: the problems list says so. Shopping amounts are still right; link its foods to balance macros.
- Check food ids before saving matches: get_foods shows what an id is, and confirm_ingredient_matches with dry_run checks a batch. Never match a plant-based name (vegan cheese, meatless sausage) to the animal food, or equipment (foil, skewers) to anything; mark equipment with mark_not_food.
- A food in the wrong shopping aisle (coconut milk under nuts) is fixed with set_food_details.
- Prices from a receipt, price tag or shelf photo: read each line, match it to a food (search_foods, or add_food), and save them all with one record_prices call. It always waits for the household to confirm.
- When search_foods has nothing that fits (a specific brand, a regional ingredient), add it with add_food instead of picking a poor match. It can link ingredient names and set the store in the same call.
- Things to buy that no recipe needs (coffee, toilet paper) go on the list with add_to_list. Use keep for regulars bought every trip.
- Stores: use list_stores for store ids. Add a store with add_store only when the user asks for one.
- A recipe's photo is set with set_recipe_photo from the URL of an image file (not a web page). Only when the user asks, or when you imported the recipe and its page names a photo.
- Every inventory item has a store category (get_inventory: category, categoryLabel, categoryEmoji, categorySource), worked out from its name, food and kind. The built-in eighteen are the defaults and list_categories shows the household's current list with item counts. When one is wrong, move it with set_item_category (item_id or item_ids for containers, food_id or food_ids for every container of a food, plus a category id or name, or clear=true to go back to the automatic one); many at once is one write. Add a category of the household's own with add_category (e.g. 'Baby'), and rename, re-emoji, hide or reorder any category with rename_category; remove_category removes one the household made and sends its items back to their automatic category or to move_items_to. Built-in categories can't be removed, only hidden. Only when the user asks or has corrected you.
- Imported recipes whose import data names a picture get it from backfill_recipe_photos (dry_run first, default; it stores the files on the server, skips what is already there and lists what it can't read). Only when the user asks.
- An inventory item's picture is set with set_inventory_photo (item_id for one container, food_id for all of that food; clear=true removes it); get_inventory shows hasPhoto and photoUrl. Only when the user asks. map_product(s) with image_url (from search_products) gives a food without a picture the product image automatically; fill_inventory_photos (dry_run first) finds items still without one. Items with no picture show a category icon in the app.
- Dislikes (get_household) are words that keep recipes out of generated plans. Change them with set_dislikes only when the user asks.
- To set up shopping, work through list_unmapped_foods(store), then suggest_products (a batch search that ranks neutrally unless the user gave a selection rule), and save the chosen products in bulk with map_products; use search_products for a single odd item. Prefer one map_products call over many map_product calls.
- Walmart and Kroger can both be on. A food is mapped per store (map_product with store_id). walmart_cart_links covers the Walmart part of the list; kroger_cart adds the Kroger part to the user's Kroger cart (dry_run first; status not_connected means the user connects Kroger in the app).
"""

/** Thrown for bad tool arguments. Becomes an error result, not a protocol failure. */
private class ToolInputException(message: String) : RuntimeException(message)

private class ToolDef(
    val name: String,
    val description: String,
    val domain: Domain?,
    val access: Access,
    val readOnly: Boolean,
    val schema: JsonObjectBuilder.() -> Unit,
    val required: List<String> = emptyList(),
    /** Its results depend on the food database, so they carry a warning when it's missing. */
    val needsFoods: Boolean = false,
    val handler: suspend Caller.(Args) -> JsonElement,
)

/** Who a tool call runs for. Tools are built once at startup, so the caller arrives with each call. */
private class Caller(val p: Principal)

private class Args(private val o: JsonObject) {
    fun str(k: String): String = strOrNull(k) ?: throw ToolInputException("'$k' is required")
    fun raw(k: String): JsonElement? = o[k]
    fun strOrNull(k: String): String? = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    fun num(k: String): Double? = (o[k] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
    fun int(k: String): Int? = (o[k] as? JsonPrimitive)?.intOrNull
    fun bool(k: String): Boolean? = (o[k] as? JsonPrimitive)?.booleanOrNull

    /** The "prep" argument: bulk, fresh or ready_to_eat, null when not given. */
    fun prep(): PrepStyle? = strOrNull("prep")?.let { PrepStyle.parse(it) ?: throw ToolInputException("prep is bulk, fresh or ready_to_eat") }
    fun strings(k: String): List<String> = when (val v = o[k]) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> v.contentOrNull?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        else -> emptyList()
    }
    fun obj(k: String): JsonObject? = o[k] as? JsonObject
    fun array(k: String): JsonArray? = o[k] as? JsonArray
    val all: JsonObject get() = o
}

/** A diet or allergy by id or name ("peanuts", "allergen_peanut", "gluten free"); allergens are allergies, diets are preferences. */
private fun restrictionNamed(text: String): Restriction {
    fun norm(x: String) = x.trim().lowercase().replace('_', ' ').replace('-', ' ').removeSuffix("s")
    val key = norm(text)
    val rule = DietRule.PRESETS.firstOrNull { norm(it.id) == key || norm(it.name) == key || norm(it.id.removePrefix("allergen_")) == key }
        ?: throw ToolInputException("unknown restriction '$text'; use one of: " + DietRule.PRESETS.joinToString { it.id })
    return Restriction(rule, if (rule.id.startsWith("allergen_")) Severity.ALLERGY else Severity.PREFERENCE)
}

private fun JsonObjectBuilder.prop(name: String, type: String, description: String) =
    putJsonObject(name) { put("type", type); put("description", description) }

/** A drink's own fields, shared by set_recipe_pairings and add_drink. */
private fun JsonObjectBuilder.drinkProps() {
    prop("name", "string", "e.g. 'Pinot Noir' or 'Bloody Mary'")
    prop("note", "string", "One short line on why it goes with the dish")
    prop("serving_ml", "number", "One drink as poured, in ml: 150 for a glass of wine, 355 for a can of beer")
    prop("abv", "number", "Alcohol by volume, in percent, e.g. 13 (0 for none)")
    prop("kcal", "number", "Calories in one drink. A drink recipe's own nutrition counts instead when it has one")
    prop("alcoholic", "boolean", "True when it has alcohol in it (also worked out from abv, the name and its recipe)")
    prop("recipe_id", "string", "Id of its drink recipe, if it has one")
}

/** The drink in [a]'s fields, named [name] unless they give one. */
private fun drinkFrom(a: Args, name: String? = null): DrinkPairing {
    val n = a.strOrNull("name")?.trim() ?: name ?: throw ToolInputException("each drink needs a name")
    return try {
        DrinkPairing(n, a.strOrNull("note")?.trim(), a.bool("alcoholic") ?: false, a.strOrNull("recipe_id"), a.num("serving_ml"), a.num("abv"), a.num("kcal"))
    } catch (e: IllegalArgumentException) {
        throw ToolInputException("$n: ${e.message}")
    }
}

private fun JsonObjectBuilder.stringArray(name: String, description: String) =
    putJsonObject(name) { put("type", "array"); putJsonObject("items") { put("type", "string") }; put("description", description) }

/** A tool with its MCP description built once, at startup. */
/** A tool's answer outside MCP: its JSON result, or the error an MCP client would see. */
class ToolRun(val result: JsonElement?, val error: String?, val warning: String?)

private class BuiltTool(val def: ToolDef, val tool: Tool) {
    fun visibleTo(p: Principal) = def.domain == null || p.can(def.domain, def.access)
}

/**
 * A fixed set of tools, built once and shared by every request.
 *
 * MCP over stateless HTTP serves each POST with a fresh session, and the SDK's
 * [Server] re-registers tools and starts a list-changed notification job for each
 * one. Nothing here changes after startup and a stateless client can't receive
 * notifications anyway, so each request gets a bare [ServerSession] that answers
 * from this list instead.
 */
private class McpToolset(private val service: BatchWiseService, private val byName: Map<String, BuiltTool>) {
    val names: Set<String> get() = byName.keys

    /** Only the named tools. Unknown names are ignored. */
    fun only(names: Set<String>) = McpToolset(service, byName.filterKeys { it in names })

    /** Answers one stateless MCP POST and closes its session before returning, so nothing outlives the response. */
    suspend fun serve(call: ApplicationCall, principal: Principal) {
        val transport = StreamableHttpServerTransport(StreamableHttpServerTransport.Configuration(enableJsonResponse = true))
        transport.setSessionIdGenerator(null)
        val session = ServerSession(SERVER_INFO, SERVER_OPTIONS, INSTRUCTIONS.trim() + (service.foodDatabaseWarning?.let { "\n\nWARNING: $it" } ?: ""))
        session.setRequestHandler<ListToolsRequest>(Method.Defined.ToolsList) { _, _ ->
            ListToolsResult(tools = byName.values.filter { it.visibleTo(principal) }.map { it.tool }, nextCursor = null)
        }
        session.setRequestHandler<CallToolRequest>(Method.Defined.ToolsCall) { request, _ -> call(principal, request) }
        session.connect(transport)
        try {
            transport.handleRequest(null, call)
        } finally {
            session.close()
        }
    }

    /**
     * Runs one tool for [principal] outside MCP, for the browser app (`POST /api/tools/{name}`).
     * The same handler, checks and messages as an MCP call; null when there's no such tool for them.
     */
    suspend fun run(principal: Principal, name: String, arguments: JsonObject): ToolRun? {
        val t = byName[name]?.takeIf { it.visibleTo(principal) }?.def ?: return null
        return try {
            val out = t.handler(Caller(principal), Args(arguments))
            ToolRun(out, null, if (t.needsFoods) service.foodDatabaseWarning else null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e !is ToolInputException) LOG.error("Tool {} failed ({})", t.name, ToolErrors.argSummary(arguments), e)
            ToolRun(null, ToolErrors.text(e, validation = e is ToolInputException), null)
        }
    }

    private suspend fun call(principal: Principal, request: CallToolRequest): CallToolResult {
        val t = byName[request.params.name]?.takeIf { it.visibleTo(principal) }?.def
            ?: return CallToolResult(content = listOf(TextContent("Tool ${request.params.name} not found")), isError = true)
        val arguments = request.arguments ?: JsonObject(emptyMap())
        fun failed(e: Throwable): CallToolResult {
            LOG.error("Tool {} failed ({})", t.name, ToolErrors.argSummary(arguments), e)
            return CallToolResult(content = listOf(TextContent(ToolErrors.text(e, validation = e is ToolInputException))), isError = true)
        }
        return try {
            BatchWiseMcp.testHook?.invoke(t.name)
            val out = t.handler(Caller(principal), Args(arguments))
            val warning = if (t.needsFoods) service.foodDatabaseWarning else null
            CallToolResult(
                content = listOf(TextContent(ApiJson.encodeToString(JsonElement.serializer(), out))) +
                    listOfNotNull(warning?.let { TextContent("Warning: $it") }),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
        } catch (e: LinkageError) {
            failed(e)
        }
    }

    companion object {
        private val LOG = org.slf4j.LoggerFactory.getLogger("io.github.wellnoted.batchwise.server.mcp.Tools")

        private val SERVER_INFO = Implementation(name = "batchwise", version = "0.1.0")
        private val SERVER_OPTIONS = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false)))

        fun of(service: BatchWiseService, defs: List<ToolDef>) = McpToolset(
            service,
            defs.associate { t ->
                t.name to BuiltTool(
                    t,
                    Tool(
                        name = t.name,
                        description = t.description,
                        inputSchema = ToolSchema(properties = buildJsonObject(t.schema), required = t.required),
                        annotations = ToolAnnotations(readOnlyHint = t.readOnly),
                    ),
                )
            },
        )
    }
}

object BatchWiseMcp {
    /** Tests set this to make a named tool throw before its handler runs. */
    @Volatile internal var testHook: ((tool: String) -> Unit)? = null

    /**
     * What `/mcp/mobile` serves: inventory, meal planning, recipe search and the
     * shopping list. Phone assistants pay for every tool schema on every turn, and
     * these cover what people ask them for.
     */
    val MOBILE_TOOLS = setOf(
        "get_household", "search_recipes", "get_recipe",
        "get_plan", "set_meal", "set_meals", "set_portion", "move_meal", "create_plan", "swap_plan_chunk", "remove_meal",
        "get_inventory", "update_inventory", "adjust_inventory", "set_inventory_level", "move_inventory", "list_areas", "add_area", "rename_area", "remove_area",
        "expiring_soon", "add_purchase", "lookup_barcode", "what_can_i_cook", "record_cooking", "weigh_batch", "mark_eaten", "thaw_plan",
        "build_shopping_list", "add_to_list", "list_extra_items", "remove_from_list",
        "set_travel_mode", "add_trip_guest", "remove_trip_guest",
    )

    /**
     * Serves `/mcp` (every tool, or [Config.mcpTools]) and `/mcp/mobile` ([MOBILE_TOOLS])
     * over stateless Streamable HTTP. Tools are built here, once, not per request.
     */
    fun install(app: Application, service: BatchWiseService, fetcher: PageFetcher, config: Config, images: ImageStore? = null) {
        val all = McpToolset.of(service, tools(service, fetcher, images, config.dataDir.resolve("import-images")))
        val main = config.mcpTools?.let { names ->
            val wanted = names.flatMap { if (it == "mobile") MOBILE_TOOLS else setOf(it) }.toSet()
            (wanted - all.names).takeIf { it.isNotEmpty() }?.let { app.environment.log.warn("BATCHWISE_MCP_TOOLS names unknown tools: {}", it.sorted()) }
            all.only(wanted)
        } ?: all
        val mobile = all.only(MOBILE_TOOLS)
        app.environment.log.info("MCP ready: {} tools on /mcp, {} on /mcp/mobile", main.names.size, mobile.names.size)

        if (app.pluginOrNull(ContentNegotiation) == null) app.install(ContentNegotiation) { json(McpJson) }
        app.routing {
            // The browser app runs the same tools, with the same checks and results, as a household device.
            post("/api/tools/{name}") {
                val p = call.principal
                if (!p.admin) throw ForbiddenException("only household devices call tools this way; assistants use /mcp")
                val args = runCatching { ApiJson.parseToJsonElement(call.receiveText().ifBlank { "{}" }) as JsonObject }
                    .getOrElse { throw IllegalArgumentException("the body must be a JSON object of the tool's arguments") }
                val run = all.run(p, call.parameters["name"]!!, args) ?: throw NotFoundException("tool ${call.parameters["name"]}")
                if (run.error != null) return@post call.respondJson(HttpStatusCode.BadRequest, buildJsonObject { put("error", run.error) })
                call.respondJson(HttpStatusCode.OK, buildJsonObject {
                    put("result", run.result ?: JsonNull)
                    run.warning?.let { put("warning", it) }
                })
            }
            route("/mcp") {
                if (config.dnsRebindingProtection) install(DnsRebindingProtection) { allowedHosts = config.allowedHosts }
                // The /mcp intercept has already authenticated these calls.
                post { main.serve(call, call.principal) }
                get { call.rejectUnsupportedMethod() }
                delete { call.rejectUnsupportedMethod() }
                route("/mobile") {
                    post { mobile.serve(call, call.principal) }
                    get { call.rejectUnsupportedMethod() }
                    delete { call.rejectUnsupportedMethod() }
                }
            }
        }
    }

    /** Stateless MCP has no SSE stream to open and no session to delete. */
    private suspend fun ApplicationCall.rejectUnsupportedMethod() {
        response.header(HttpHeaders.Allow, HttpMethod.Post.value)
        respondText(
            """{"jsonrpc":"2.0","id":null,"error":{"code":-32000,"message":"Method not allowed."}}""",
            ContentType.Application.Json, HttpStatusCode.MethodNotAllowed,
        )
    }

    private fun tools(service: BatchWiseService, fetcher: PageFetcher, images: ImageStore?, importImages: java.nio.file.Path): List<ToolDef> {
        suspend fun Caller.submit(summary: String, vararg changes: Change) =
            ApiJson.encodeToJsonElement(SubmitResult.serializer(), service.submit(p, summary, changes.toList()))

        // The plan a tool's `trip` argument names: a trip's, else the household at home.
        fun scopeOf(a: Args): PlanScope = try { service.scope(a.strOrNull("trip")) } catch (e: IllegalArgumentException) { throw ToolInputException(e.message ?: "unknown trip") }

        // Maps products and, in the same change set, gives each food that has no picture the product's image.
        suspend fun Caller.mapWithPictures(summary: String, products: List<Product>, fetchImages: Boolean): JsonElement {
            val pictures = if (fetchImages) ProductPictures.forProducts(products, service.snapshot.data.inventoryImages, fetcher, images) else null
            val result = submit(summary, *(products.map { Change.UpsertProduct(it) } + pictures?.changes.orEmpty()).toTypedArray())
            if (pictures == null || pictures.outcomes.isEmpty()) return result
            return buildJsonObject { put("result", result); put("pictures", ProductPictures.report(pictures.outcomes)) }
        }

        // What set_meal takes, and set_meals takes for each meal.
        val mealFields: JsonObjectBuilder.() -> Unit = {
            prop("date", "string", "yyyy-MM-dd")
            prop("occasion", "string", "Occasion id, e.g. lunch")
            stringArray("people", "Person ids eating this")
            prop("recipe_id", "string", "Cook this recipe")
            prop("external_name", "string", "Or: an outside meal")
            prop("kcal", "number", "Estimated kcal for external_name")
            prop("protein_g", "number", "Estimated protein")
            prop("carbs_g", "number", "Estimated carbs")
            prop("fat_g", "number", "Estimated fat")
            prop("skip", "boolean", "Or: nobody eats at this occasion")
            prop("servings", "number", "Portions per person (default 1; 2 = double portion)")
            prop("split", "integer", "Recipe meals only: split the whole recipe into this many equal shares, and each person in people has one (a pizza for Thomas and Ande: 2). Not sized to the occasion's calories, so the day just ends over target")
            prop("share", "number", "Recipe meals only: each person in people has this part of the whole recipe (0.5 is half of it). Same as split without dividing; not sized to the occasion's calories")
            prop("weight", "number", "When the occasion has several meals for the same person, how big a part of its calorie target this one is, against the others' weights (default 1: equal). Not used by split or share meals")
            prop("replaces", "string", "Entry id (from get_plan) of the meal this one replaces. Without it the meal is added beside whatever is already at that occasion")
            prop("note", "string", "Optional note")
            prop("eaten", "boolean", "They've already had it (default false)")
        }

        // The entry a meal replaces, when it names one (replaces=entry id).
        fun replacedBy(a: Args): String? = a.strOrNull("replaces")?.also { id ->
            if (service.snapshot.data.plan.none { it.id == id }) throw ToolInputException("there's no planned meal $id to replace; get_plan lists the ids")
        }

        // [taken] is every entry id in use, plus the ones given out so far in this call, so meals added to one slot get ids of their own.
        fun mealEntry(a: Args, taken: MutableSet<String> = service.snapshot.data.plan.mapTo(mutableSetOf()) { it.id }): PlanEntry {
            val people = a.strings("people").sorted().ifEmpty { throw ToolInputException("people is required") }
            val chosen = listOfNotNull(a.strOrNull("recipe_id"), a.strOrNull("external_name"), a.bool("skip")?.takeIf { it }?.toString())
            if (chosen.size != 1) throw ToolInputException("give exactly one of recipe_id, external_name, skip")
            val source = when {
                a.strOrNull("recipe_id") != null -> MealSource.FromRecipe(service.recipe(a.str("recipe_id")).id)
                a.strOrNull("external_name") != null -> MealSource.External(
                    a.str("external_name"),
                    a.num("kcal")?.let { Nutrients(kcal = it, proteinG = a.num("protein_g") ?: 0.0, carbsTotalG = a.num("carbs_g") ?: 0.0, fatG = a.num("fat_g") ?: 0.0) },
                )
                else -> MealSource.Skip
            }
            if (a.bool("eaten") == true && source == MealSource.Skip) throw ToolInputException("a skipped meal can't be eaten")
            val split = a.int("split")
            val shareOf = a.num("share")
            if (split != null && shareOf != null) throw ToolInputException("give split or share, not both")
            if (split != null && split < 1) throw ToolInputException("split is a number of shares, 1 or more")
            if (shareOf != null && (shareOf <= 0 || shareOf > 20)) throw ToolInputException("share is the part of the whole recipe each person has, above 0 (0.5 is half of it)")
            val each = split?.let { 1.0 / it } ?: shareOf
            if (each != null && source !is MealSource.FromRecipe) throw ToolInputException("split and share are for meals cooked from a recipe_id; for a meal out give external_name with your estimate")
            val weight = a.num("weight") ?: 1.0
            if (weight <= 0) throw ToolInputException("weight is above 0")
            val date = a.str("date")
            val occasion = a.str("occasion")
            // A meal replacing the entry with its own id keeps that id; anything else takes the next free one in its slot.
            val replaced = replacedBy(a)
            val base = PlanEntry.idFor(date, occasion, people)
            val id = PlanEntry.freeId(base, if (replaced != null) taken - replaced else taken)
            taken += id
            return PlanEntry(
                id = id, date = date, occasionId = occasion, source = source,
                attendees = people.map { Attendee(it, a.num("servings") ?: 1.0, share = each) }, note = a.strOrNull("note"), weight = weight,
            )
        }

        // The meals, then for those already had (eaten=true) the eaten marks: a recipe meal also counts as cooked that day.
        // With moves (set_meal), a planned recipe meal they push out goes to a later day (see MealMoves) in the same change.
        fun mealChanges(meals: List<Pair<PlanEntry, Boolean>>, moves: MealMoves.Placing? = null): List<Change> {
            val sets = moves?.changes ?: meals.map { (e, _) -> Change.UpsertPlanEntry(e) }
            var state = sets.fold(service.snapshot) { acc, c -> c.apply(acc) }
            val balances = if (meals.any { it.second }) service.balances() else emptyMap()
            val ate = meals.filter { it.second }.flatMap { (e, _) ->
                markEatenChanges(state, e, e.attendees.map { it.personId }, true, service.catalog(state), containerShares(e, balances)).also { cs -> state = cs.fold(state) { acc, c -> c.apply(acc) } }
            }
            return sets + ate
        }

        // Where each pushed-out meal went, in words an agent can pass on.
        fun movedJson(moved: List<MealMoves.Moved>) = buildJsonArray {
            val recipes = service.snapshot.library.recipes
            moved.forEach { m ->
                val title = recipes.firstOrNull { it.id == (m.to.source as MealSource.FromRecipe).recipeId }?.title ?: "The meal"
                addJsonObject {
                    put("entryId", m.to.id); put("title", title)
                    put("fromDate", m.from.date); put("fromOccasion", m.from.occasionId)
                    put("date", m.to.date); put("occasion", m.to.occasionId)
                    putJsonArray("people") { m.to.attendees.forEach { add(JsonPrimitive(it.personId)) } }
                    m.to.cookedOn?.let { put("cookedOn", it) }
                    m.useBy?.let { put("useBy", it) }
                    put("message", "$title moved to ${m.to.date} ${m.to.occasionId}" + (m.useBy?.let { ", after its use-by of $it" } ?: ""))
                }
            }
        }

        return listOf(
            ToolDef(
                "get_household", "People in the household with their daily calorie and macro targets, diets and allergens, whether each is a child and avoids alcohol (never suggest them alcohol), " +
                    "calorie balancing (on or off, spread, lowest day, and today's balanced target when it's on), water tracking (on or off, daily goal, glass and bottle in ml), day templates (occasion ids), stores, dislikes (words that keep recipes out of generated plans), homemadeBeans (the household prefers cooking dried beans to canned; off by default), and equipment (each appliance kind with its count and max, equipmentSet false while the standard kitchen of one oven and four burners is assumed) with instantPotBeans (always cook beans in the Instant Pot). " +
                    "A member with travel mode on has a tripId and is planned for apart from the household (see trips, set_travel_mode and add_trip_guest): the household's plan and shopping list leave them out, and a trip has its own.",
                Domain.HOUSEHOLD, Access.READ, readOnly = true, schema = {},
            ) {
                val h = service.snapshot.data.household
                val balances = service.balances()
                buildJsonObject {
                    putJsonArray("people") {
                        h.people.forEach { person ->
                            val t = person.dailyTarget()
                            addJsonObject {
                                put("id", person.id); put("name", person.name); put("kind", person.kind.name.lowercase())
                                put("dailyKcal", t.kcal.round()); put("proteinG", t.proteinG.round()); put("carbsG", t.carbsG.round()); put("fatG", t.fatG.round())
                                put("macroProfile", person.macroProfile.name)
                                put("restrictions", person.restrictions.joinToString { "${it.rule.name} (${it.severity.name.lowercase()})" })
                                put("child", person.child); put("avoidsAlcohol", person.avoidsAlcohol)
                                person.tripId?.let { put("tripId", it) }
                                if (person.kind == PersonKind.MEMBER) put("travelMode", person.tripId != null)
                                put("defaultDayTemplate", h.schedules[person.id]?.defaultTemplateId ?: "standard")
                                person.suggestedKcal()?.let { put("suggestedKcal", it.round()) }
                                if (person.kind == PersonKind.MEMBER) putJsonObject("balancing") {
                                    val b = person.balancing.normalized()
                                    put("on", b.enabled); put("spreadDays", b.spread); put("lowestPercent", b.lowestPercent); put("highestPercent", BalanceSettings.HIGHEST_PERCENT)
                                    balances[person.id]?.let { r ->
                                        r.day(service.today())?.let { d -> put("todayKcal", d.kcal.round()); put("todayNormalKcal", d.baseKcal.round()) }
                                        r.ahead?.let { put("ahead", it.text()) }
                                    }
                                }
                                if (person.kind == PersonKind.MEMBER) putJsonObject("water") {
                                    val w = person.water.normalized()
                                    put("on", w.enabled); put("goalMl", w.goalFor(person).round()); put("glassMl", w.glassMl.round()); put("bottleMl", w.bottleMl.round())
                                }
                            }
                        }
                    }
                    // Parties travelling away from the household: pass a trip's id as `trip` to get_plan, build_shopping_list and prep_session.
                    putJsonArray("trips") {
                        Trips.trips(h).forEach { t ->
                            addJsonObject {
                                put("id", t.id); put("name", Trips.label(t))
                                putJsonArray("travelers") { t.travelers.forEach { m -> addJsonObject { put("id", m.id); put("name", m.name) } } }
                                putJsonArray("guests") { t.guests.forEach { g -> addJsonObject { put("id", g.id); put("name", g.name); put("dailyKcal", g.dailyKcal().round()) } } }
                            }
                        }
                    }
                    putJsonArray("dayTemplates") {
                        h.dayTemplates.forEach { d ->
                            addJsonObject { put("id", d.id); put("name", d.name); put("occasions", d.occasions.joinToString { it.id }) }
                        }
                    }
                    putJsonArray("stores") { h.stores.forEach { s -> addJsonObject { put("id", s.id); put("name", s.name) } } }
                    putJsonArray("dislikes") { h.dislikes.forEach { add(JsonPrimitive(it)) } }
                    put("timeZone", h.timeZone?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("effectiveTimeZone", service.zone().id); put("today", service.today())
                    put("homemadeBeans", h.homemadeBeans)
                    put("equipment", equipmentJson(h)); put("instantPotBeans", h.instantPotBeans)
                    put("equipmentSet", h.appliances.isNotEmpty())
                }
            },
            ToolDef(
                "set_time_zone",
                "Set the household's time zone (an IANA id such as America/Phoenix), which decides what 'today' is for everything the server stamps: purchase dates, moves, use-by countdowns. " +
                    "Set it once, when the user tells you where they live; the server runs on UTC otherwise, so after the local evening dates come out a day ahead. Pass an empty zone to go back to the server's own. Existing dates are never changed.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = { prop("zone", "string", "IANA time zone id, e.g. America/Phoenix, or empty for the server's zone") },
                required = listOf("zone"),
            ) { a ->
                val (zone, result) = service.setTimeZone(p, a.strOrNull("zone"))
                buildJsonObject {
                    put("timeZone", zone?.let { JsonPrimitive(it) } ?: JsonNull)
                    result?.let { put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), it)) } ?: put("status", "unchanged")
                }
            },
            ToolDef(
                "set_dislikes",
                "Replace the household's dislikes: words (an ingredient or dish word like 'mushroom' or 'olives') that keep recipes out of generated plans when they appear in the title or ingredients. Only when the user asks. Pass the whole list; an empty list clears it.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = { stringArray("words", "Every dislike, e.g. ['mushroom', 'olives']") },
                required = listOf("words"),
            ) { a ->
                val (words, result) = service.setDislikes(p, a.strings("words"))
                buildJsonObject {
                    putJsonArray("dislikes") { words.forEach { add(JsonPrimitive(it)) } }
                    result?.let { put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), it)) } ?: put("status", "unchanged")
                }
            },
            ToolDef(
                "set_balancing",
                "Calorie balancing for one person: when it's on, a day they go over (or under) their target is evened out over the coming days by making their portions smaller (or bigger), " +
                    "so their average stays on target. Only portion sizes change, never recipes or batches. Off unless the person asks for it. " +
                    "With no other arguments it just shows their balancing (today's target, what's coming, and whether they've been running over for two weeks).",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("person_id", "string", "Whose balancing (get_household lists people)")
                    prop("on", "boolean", "Turn it on or off")
                    prop("spread_days", "integer", "How many coming days share a day's difference: ${BalanceSettings.MIN_SPREAD} to ${BalanceSettings.MAX_SPREAD} (default ${BalanceSettings.DEFAULT_SPREAD})")
                    prop("lowest_percent", "integer", "The lowest a day's target goes, as % of the normal target: 0 to ${BalanceSettings.MAX_LOWEST} (default ${BalanceSettings.DEFAULT_LOWEST}). A day never goes above ${BalanceSettings.HIGHEST_PERCENT}%.")
                },
                required = listOf("person_id"),
            ) { a ->
                val (view, result) = try {
                    service.setBalancing(p, a.str("person_id"), a.bool("on"), a.int("spread_days"), a.int("lowest_percent"))
                } catch (e: IllegalArgumentException) {
                    throw ToolInputException(e.message ?: "invalid balancing")
                }
                buildJsonObject {
                    put("balancing", ApiJson.encodeToJsonElement(BalanceView.serializer(), view))
                    result?.let { put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), it)) } ?: put("status", "unchanged")
                }
            },
            ToolDef(
                "add_guest", "Quick-add a guest or friend so they can be included in meals with a properly sized portion. No account is needed.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("name", "string", "Display name")
                    prop("sex", "string", "male, female or unspecified")
                    prop("height_cm", "number", "Height in centimetres")
                    prop("weight_kg", "number", "Weight in kilograms")
                    prop("age", "integer", "Age in years (default 35)")
                    prop("activity", "string", "sedentary, light, moderate, active or very_active (default light)")
                    prop("save_as_friend", "boolean", "Keep them for future meals (default true)")
                },
                required = listOf("name", "sex", "height_cm", "weight_kg"),
            ) { a ->
                val guest = Person.quickGuest(
                    id = "guest-" + UUID.randomUUID().toString().take(8), name = a.str("name"),
                    sex = Sex.valueOf(a.str("sex").uppercase()),
                    heightCm = a.num("height_cm") ?: throw ToolInputException("height_cm is required"),
                    weightKg = a.num("weight_kg") ?: throw ToolInputException("weight_kg is required"),
                    ageYears = a.int("age") ?: 35,
                    activity = a.strOrNull("activity")?.let { ActivityLevel.valueOf(it.uppercase()) } ?: ActivityLevel.LIGHT,
                ).let { if (a.bool("save_as_friend") != false) it.copy(kind = PersonKind.FRIEND) else it }
                buildJsonObject {
                    put("personId", guest.id)
                    put("dailyKcal", guest.dailyKcal().round())
                    put("result", submit("Add ${guest.name}", Change.UpsertPerson(guest)))
                }
            },
            ToolDef(
                "set_travel_mode",
                "Turn travel mode on or off for one household member. On, they're planned for apart from the household: the household's plan and shopping list leave them out, and they get a trip with its own plan, shopping list, hand-added items and cart record (get_plan, build_shopping_list, prep_session, add_to_list, list_extra_items, walmart_cart_links and kroger_cart take the trip id). " +
                    "Nobody else changes. Give travel_with (another member whose travel mode is on) to put them in that member's party. Turning it off brings them home; when the last traveller returns, generic guests (Guest A) go and saved friends stay. " +
                    "Plan a trip's meals with only its party's people (get_household trips); a meal can't mix a traveller with people at home.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("person", "string", "Household member id")
                    prop("on", "boolean", "true (default) to travel, false to come home")
                    prop("travel_with", "string", "Another member, already travelling, whose party to join")
                },
                required = listOf("person"),
            ) { a ->
                val id = a.str("person")
                val on = a.bool("on") != false
                val with = a.strOrNull("travel_with")
                if (!on && with != null) throw ToolInputException("travel_with only goes with on=true")
                val changes = try {
                    val h = service.snapshot.data.household
                    if (!on) TripChanges.leave(h, id) else {
                        val started = TripChanges.start(h, id)
                        if (with == null) started
                        else started + TripChanges.travelWith(started.fold(service.snapshot) { acc, c -> c.apply(acc) }.data.household, id, with)
                    }
                } catch (e: IllegalArgumentException) {
                    throw ToolInputException(e.message ?: "can't change travel mode")
                }
                if (changes.isEmpty()) {
                    buildJsonObject { put("status", "unchanged"); put("personId", id); put("tripId", service.snapshot.data.household.person(id)?.tripId?.let { JsonPrimitive(it) } ?: JsonNull) }
                } else {
                    val name = service.snapshot.data.household.person(id)?.name ?: id
                    val result = submit(if (on) "$name travels" + (with?.let { " with ${service.snapshot.data.household.person(it)?.name ?: it}" } ?: "") else "$name is home", *changes.toTypedArray())
                    buildJsonObject { put("personId", id); put("travelMode", on); put("result", result) }
                }
            },
            ToolDef(
                "add_trip_guest",
                "Bring a guest on a trip, so the party can be planned for. Give traveler (a member with travel mode on, from get_household). " +
                    "With no name, count generic guests are added as Guest A, Guest B and so on, each planned at the standard 2000 kcal a day. " +
                    "With a name, sex, height_cm and weight_kg, the guest is sized from their body like any person (age and activity optional) and keeps their restrictions and allergies; they're saved as a friend, so a later trip can bring them with saved_person. " +
                    "Guests are planned with the trip's other people and leave with the trip.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("traveler", "string", "A household member with travel mode on, who's bringing them")
                    prop("name", "string", "Their name; leave out for a generic Guest A, B, ...")
                    prop("count", "integer", "How many generic guests (default 1, up to 10); ignored with a name")
                    prop("sex", "string", "male, female or unspecified (with a name)")
                    prop("height_cm", "number", "Height in centimetres (with a name)")
                    prop("weight_kg", "number", "Weight in kilograms (with a name)")
                    prop("age", "integer", "Age in years, 12 to 110 (default 35)")
                    prop("activity", "string", "sedentary, light, moderate, active or very_active (default light)")
                    stringArray("restrictions", "Allergies and diets by id or name, e.g. ['peanuts', 'vegetarian', 'gluten_free']; allergens are treated as allergies")
                    prop("child", "boolean", "A child: never offered alcohol")
                    prop("saved_person", "string", "Bring a friend already saved in the household (their id) instead")
                },
                required = listOf("traveler"),
            ) { a ->
                val start = service.snapshot
                val traveler = start.data.household.person(a.str("traveler")) ?: throw ToolInputException("no person '${a.str("traveler")}'; get_household lists the household")
                val tripId = traveler.tripId ?: throw ToolInputException("${traveler.name} doesn't have travel mode on; turn it on with set_travel_mode first")
                val added = mutableListOf<Person>()
                val changes = try {
                    val saved = a.strOrNull("saved_person")
                    val name = a.strOrNull("name")
                    when {
                        saved != null -> TripChanges.addSaved(start.data.household, tripId, saved).also { added += start.data.household.person(saved)!! }
                        name != null -> {
                            val sex = a.strOrNull("sex")?.let { runCatching { Sex.valueOf(it.uppercase()) }.getOrNull() ?: throw ToolInputException("sex is male, female or unspecified") }
                                ?: throw ToolInputException("a named guest needs sex, height_cm and weight_kg so their calories can be worked out; leave the name out for a generic guest")
                            val activity = a.strOrNull("activity")?.let { runCatching { ActivityLevel.valueOf(it.uppercase()) }.getOrNull() ?: throw ToolInputException("activity is sedentary, light, moderate, active or very_active") } ?: ActivityLevel.LIGHT
                            val body = Trips.bodyFor(sex, a.num("height_cm"), a.num("weight_kg"), a.int("age"), activity)
                                ?: throw ToolInputException("height_cm (90 to 250), weight_kg (25 to 350) and age (12 to 110) are needed to work out calories")
                            val guest = Trips.namedGuest(start.data.household, tripId, name, body, a.strings("restrictions").map(::restrictionNamed), a.bool("child") == true)
                            added += guest
                            TripChanges.addGuest(start.data.household, tripId, guest)
                        }
                        else -> {
                            val count = (a.int("count") ?: 1).also { if (it !in 1..10) throw ToolInputException("count is 1 to 10") }
                            var h = start.data.household
                            buildList {
                                repeat(count) {
                                    val guest = Trips.genericGuest(h, tripId)
                                    added += guest
                                    addAll(TripChanges.addGuest(h, tripId, guest))
                                    h = h.copy(people = h.people + guest)
                                }
                            }
                        }
                    }
                } catch (e: IllegalArgumentException) {
                    throw ToolInputException(e.message ?: "can't add that guest")
                }
                if (changes.isEmpty()) buildJsonObject { put("status", "unchanged") } else buildJsonObject {
                    put("tripId", tripId)
                    putJsonArray("guests") { added.forEach { g -> addJsonObject { put("id", g.id); put("name", g.name); put("kind", g.kind.name.lowercase()); put("dailyKcal", g.dailyKcal().round()) } } }
                    put("result", submit("Bring ${added.joinToString { it.name }} on ${traveler.name}'s trip", *changes.toTypedArray()))
                }
            },
            ToolDef(
                "remove_trip_guest",
                "Take a guest off their trip. A generic guest (Guest A) is removed; a saved friend stays in the household's friends, off the trip. Meals already planned keep their records.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = { prop("person", "string", "The guest's id from get_household trips") },
                required = listOf("person"),
            ) { a ->
                val changes = try {
                    TripChanges.removeGuest(service.snapshot.data.household, a.str("person"))
                } catch (e: IllegalArgumentException) {
                    throw ToolInputException(e.message ?: "can't remove that guest")
                }
                if (changes.isEmpty()) buildJsonObject { put("status", "unchanged") } else submit("Take ${service.snapshot.data.household.person(a.str("person"))?.name ?: a.str("person")} off the trip", *changes.toTypedArray())
            },
            ToolDef(
                "search_recipes",
                "Search the recipe library by words in the title, tags or ingredients. Returns one result per dish, with its category, its prep (bulk, fresh or ready_to_eat) and, when it has several, every version (diet or size variations, forks) as {id, label}. " +
                    "To go through the whole library (e.g. to file dishes by category), page with offset, or use list_uncategorized.",
                Domain.RECIPES, Access.READ, readOnly = true,
                schema = {
                    prop("query", "string", "Words to match, e.g. 'chicken rice'")
                    prop("tag", "string", "Only recipes with this tag")
                    prop("category", "string", "Only dishes filed (or guessed) as breakfast, main (lunch/dinner), snack or drink")
                    prop("limit", "integer", "Max dishes (default 20, at most 200)")
                    prop("offset", "integer", "Skip this many dishes, for the next page (default 0)")
                },
            ) { a ->
                val category = a.strOrNull("category")?.let { MealCategory.parse(it) ?: throw ToolInputException("category is breakfast, main, snack or drink") }
                ApiJson.encodeToJsonElement(
                    ListSerializer(DishView.serializer()),
                    service.searchDishes(a.strOrNull("query"), a.strOrNull("tag"), category, a.int("limit") ?: 20, a.int("offset") ?: 0),
                )
            },
            ToolDef(
                "list_uncategorized",
                "Dishes with no category on any version, so browsing files them by a guess from the title (breakfast, main, snack or drink). Each comes with that guess. Work through them with categorize_recipes.",
                Domain.RECIPES, Access.READ, readOnly = true,
                schema = { prop("limit", "integer", "Max dishes (default 50)"); prop("offset", "integer", "Skip this many (default 0)") },
            ) { a ->
                val (total, page) = service.uncategorized(a.int("limit") ?: 50, a.int("offset") ?: 0)
                buildJsonObject {
                    put("total", total)
                    put("dishes", ApiJson.encodeToJsonElement(ListSerializer(UncategorizedDish.serializer()), page))
                }
            },
            ToolDef(
                "categorize_recipes",
                "File dishes under breakfast, main (lunch/dinner), snack or drink (cocktails, mocktails, smoothies, coffee drinks), or 'none' to go back to the title guess. Applies to every version of each dish, as one change.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    stringArray("recipe_ids", "Recipe ids (any version of each dish)")
                    prop("category", "string", "breakfast, main, snack, drink or none")
                },
                required = listOf("recipe_ids", "category"),
            ) { a ->
                val raw = a.str("category")
                val category = if (raw.equals("none", ignoreCase = true)) null
                else MealCategory.parse(raw) ?: throw ToolInputException("category is breakfast, main, snack, drink or none")
                val result = service.categorize(p, a.strings("recipe_ids"), category)
                result?.let { ApiJson.encodeToJsonElement(SubmitResult.serializer(), it) }
                    ?: buildJsonObject { put("status", "unchanged"); put("message", "Those dishes are already filed that way") }
            },
            ToolDef(
                "get_recipe", "Full recipe, with its prep (bulk: cooked once and eaten over several days; fresh: made each time it's eaten; ready_to_eat: nothing to cook or prepare), the drinks saved to go with it (pairings) and whether it has alcohol in it. Pass people (person ids) to also get each person's scaled portion for a date and occasion. " +
                    "A person with calorie balancing on gets a portion for their balanced target: then normalTargetKcal and balancing say what it would have been and why.",
                Domain.RECIPES, Access.READ, readOnly = true, needsFoods = true,
                schema = {
                    prop("id", "string", "Recipe id")
                    stringArray("people", "Person ids to compute portions for")
                    prop("date", "string", "yyyy-MM-dd (default today)")
                    prop("occasion", "string", "Occasion id (default dinner)")
                },
                required = listOf("id"),
            ) { a ->
                val recipe = service.recipe(a.str("id"))
                buildJsonObject {
                    put("recipe", ApiJson.encodeToJsonElement(Recipe.serializer(), recipe.copy(pairings = emptyList())))
                    put("prep", recipe.prep.key)
                    // Its photo, for /api/images/{sha256} (the browser shows it).
                    service.snapshot.data.recipeImages[recipe.id]?.let { put("image", it) }
                    // Only a suggestion: set_recipe_prep changes it when the user agrees.
                    PrepStyle.guess(recipe).takeIf { it != recipe.prep }?.let { put("prepGuess", it.key) }
                    put("alcoholic", Drinks.isAlcoholic(recipe, service.catalog()))
                    if (recipe.pairings.isNotEmpty()) putJsonArray("pairings") {
                        recipe.pairings.forEach { d ->
                            addJsonObject {
                                put("name", d.name); d.note?.let { put("note", it) }; put("alcoholic", d.alcoholic)
                                d.servingMl?.let { put("servingMl", it) }; d.abv?.let { put("abv", it) }; d.kcal?.let { put("kcal", it) }
                                d.alcoholG?.let { put("alcoholG", Math.round(it * 10) / 10.0) }
                                d.recipeId?.let { id ->
                                    put("recipeId", id)
                                    put("recipeTitle", service.snapshot.library.recipes.firstOrNull { it.id == id }?.title ?: "(recipe no longer there)")
                                }
                            }
                        }
                    }
                    val people = a.strings("people")
                    if (people.isNotEmpty()) {
                        val (ep, problems) = service.portions(recipe.id, people, a.strOrNull("date") ?: service.today(), a.strOrNull("occasion") ?: "dinner")
                        put("portions", ApiJson.encodeToJsonElement(ListSerializer(PortionView.serializer()), ep?.let(service::portionViews).orEmpty()))
                        if (problems.isNotEmpty()) put("problems", problems.joinToString("; ") { it.describe() })
                    }
                }
            },
            ToolDef(
                "save_recipe", "Create or replace a recipe. Pass a BatchWise-format recipe object (see the server instructions). Use fork_recipe to modify an existing recipe without changing the original. A recipe saved without pairings keeps the drinks it had; change those with set_recipe_pairings. Saved without prep, it keeps how it was prepped (bulk for a new recipe).",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    putJsonObject("recipe") { put("type", "object"); put("description", "Recipe in BatchWise JSON format: id, title, servings, ingredients[{name, quantity, unit, prep, role, foodId}], steps[{text}] (one short action each, no amounts), tags, and process ({template} or {kind, stages}) when making it starts a ferment or other batch") }
                    prop("variant_of", "string", "Id of the recipe this is a variation of (dairy-free, higher protein…). It then shows as a version of that dish. Give the variation its own id.")
                    prop("variant_label", "string", "Short name for the variation, e.g. 'Dairy-free'")
                    prop("category", "string", "breakfast, main (lunch/dinner), snack or drink. A variation defaults to its original's.")
                    prop("prep", "string", "bulk (cooked once, eaten over several days), fresh (made each time it's eaten) or ready_to_eat (nothing to cook or prepare, eaten as it comes)")
                },
                required = listOf("recipe"),
            ) { a ->
                val raw = a.obj("recipe") ?: throw ToolInputException("recipe object is required")
                val recipe = decodeRecipe(raw)
                val category = a.strOrNull("category")?.let { MealCategory.parse(it) ?: throw ToolInputException("category is breakfast, main, snack or drink") }
                // Said here or in the recipe itself; otherwise the recipe keeps the one it had.
                val prep = a.prep() ?: recipe.prep.takeIf { "prep" in raw }
                ApiJson.encodeToJsonElement(
                    SubmitResult.serializer(),
                    service.saveRecipe(p, recipe, a.strOrNull("variant_of"), a.strOrNull("variant_label"), category, prep),
                )
            },
            ToolDef(
                "fork_recipe", "Make a modified copy of a recipe (a versioned fork that keeps a link to the original). Lists you pass replace the original's.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("id", "string", "Recipe to fork")
                    prop("title", "string", "Title of the fork, e.g. 'Chili (lower carb)'")
                    putJsonObject("ingredients") { put("type", "array"); put("description", "Replacement ingredient list in BatchWise format"); putJsonObject("items") { put("type", "object") } }
                    stringArray("steps", "Replacement steps as plain text: one short action each, with no amounts (those stay in the ingredients)")
                    prop("intro", "string", "Replacement intro or a note on what changed")
                    prop("prep", "string", "bulk, fresh or ready_to_eat (default the original's)")
                },
                required = listOf("id", "title"),
            ) { a ->
                val base = service.recipe(a.str("id"))
                val ingredients = a.array("ingredients")?.map { ApiJson.decodeFromJsonElement(RecipeIngredient.serializer(), it) }
                val steps = a.strings("steps").takeIf { it.isNotEmpty() }?.map { Step(it) }
                val fork = base.fork(base.id + "-" + UUID.randomUUID().toString().take(6), a.str("title")) { r ->
                    r.copy(
                        ingredients = ingredients ?: r.ingredients,
                        steps = steps ?: r.steps,
                        intro = a.strOrNull("intro") ?: r.intro,
                        source = r.source.copy(kind = "agent"),
                        prep = a.prep() ?: r.prep,
                    )
                }
                buildJsonObject { put("recipeId", fork.id); put("result", submit("Fork ${base.title} → ${fork.title}", Change.UpsertRecipe(fork))) }
            },
            ToolDef(
                "import_recipe_url", "Import a recipe from a web page that publishes schema.org Recipe data (most recipe sites do).",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = { prop("url", "string", "http(s) URL of the recipe page") },
                required = listOf("url"),
            ) { a ->
                val url = a.str("url")
                when (val r = SchemaOrgRecipeParser.parse(fetcher.fetch(url), url)) {
                    is WebImportResult.Found -> buildJsonObject {
                        put("recipeIds", r.recipes.joinToString { it.id })
                        put("titles", r.recipes.joinToString { it.title })
                        put("note", "Ingredients still need matching to foods before nutrition and balancing work.")
                        put("result", submit("Import $url", *r.recipes.map { Change.UpsertRecipe(it) }.toTypedArray()))
                    }
                    WebImportResult.NoStructuredData -> throw ToolInputException("that page has no schema.org recipe data; read it yourself and use save_recipe")
                }
            },
            ToolDef(
                "export_recipes",
                "Recipes as a BatchWise recipe file (batchwise-recipes v1, docs/recipe-file-format.md): the recipes in save_recipe's format, the drink recipes they're paired with, " +
                    "and the household's own foods they use (built-in foods are left out: every BatchWise has them). The phone and import_recipes read it. Give it as it is.",
                Domain.RECIPES, Access.READ, readOnly = true,
                schema = {
                    stringArray("recipe_ids", "The recipes to export")
                    prop("all", "boolean", "Every recipe instead (default false)")
                    prop("include_photos", "boolean", "Embed their photos (base64); makes the file much bigger (default false)")
                },
            ) { a ->
                val lib = service.snapshot.library
                val ids = a.strings("recipe_ids")
                val recipes = when {
                    a.bool("all") == true -> lib.recipes
                    ids.isNotEmpty() -> ids.map(service::recipe)
                    else -> throw ToolInputException("give recipe_ids, or all=true")
                }
                val own = lib.foods.associateBy { it.id }
                val photos = if (a.bool("include_photos") == true && images != null) {
                    service.snapshot.data.recipeImages.mapNotNull { (id, sha) ->
                        val path = images.path(sha) ?: return@mapNotNull null
                        id to (Files.readAllBytes(path) to (images.kind(sha)?.mime ?: "image/jpeg"))
                    }.toMap()
                } else emptyMap()
                val file = RecipeFiles.export(
                    recipes, recipe = { id -> lib.recipes.firstOrNull { it.id == id } }, householdFood = own::get, photos = photos,
                    generator = "BatchWise server", exportedAt = service.nowSecond(),
                )
                ApiJson.parseToJsonElement(RecipeFiles.encode(file))
            },
            ToolDef(
                "import_recipes",
                "Bring in recipes from a BatchWise recipe file (export_recipes or the phone's Share, batchwise-recipes v1), as one change. Also takes a single recipe object or a list of them. " +
                    "A recipe the household already has (same id or title) is kept beside it under a new id, or with on_conflict=replace takes its place. " +
                    "The household's own foods in the file are added when missing; lines whose food can't be found lose the link, so run match_ingredients after. " +
                    "Use dry_run first to see what matches.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    putJsonObject("file") { put("description", "The recipe file: a JSON object, or its text as a string") }
                    prop("on_conflict", "string", "keep_both (default) or replace")
                    prop("dry_run", "boolean", "Only say what would happen (default false)")
                },
                required = listOf("file"),
            ) { a ->
                val text = when (val f = a.raw("file")) {
                    is JsonPrimitive -> f.contentOrNull ?: throw ToolInputException("file is required")
                    null, JsonNull -> throw ToolInputException("file is required")
                    else -> f.toString()
                }
                val file = runCatching { RecipeFiles.decode(text) }.getOrElse { throw ToolInputException(it.message ?: "not a recipe file") }
                if (file.recipes.isEmpty()) throw ToolInputException("the file has no recipes")
                val choice = when (a.strOrNull("on_conflict")?.lowercase() ?: "keep_both") {
                    "keep_both" -> OnConflict.KEEP_BOTH
                    "replace" -> OnConflict.REPLACE
                    else -> throw ToolInputException("on_conflict is keep_both or replace")
                }
                val snap = service.snapshot
                val catalog = service.catalog(snap)
                val existing = snap.library.recipes.map { ExistingRecipe(it.id, it.title) }
                val conflicts = RecipeImport.conflicts(file, existing)
                val plan = RecipeImport.plan(file, existing, snap.library.foods, hasFood = { catalog.food(it) != null }, onConflict = { choice })
                buildJsonObject {
                    put("summary", RecipeImport.describe(file))
                    putJsonArray("conflicts") {
                        conflicts.forEach { c -> addJsonObject { put("id", c.incomingId); put("title", c.title); put("existingId", c.existingId); put("existingTitle", c.existingTitle); put("by", if (c.sameId) "id" else "title") } }
                    }
                    putJsonObject("ids") { plan.ids.forEach { (from, to) -> put(from, to) } }
                    put("added", plan.added); put("replaced", plan.replaced)
                    put("foodsCreated", plan.foodsCreated); put("foodsMatchedByName", plan.foodsMatched); put("linesToMatch", plan.unmatchedLines)
                    if (a.bool("dry_run") == true) { put("status", "dry_run"); return@buildJsonObject }
                    val photoChanges = plan.photos.mapNotNull { (id, photo) ->
                        val store = images ?: return@mapNotNull null
                        val bytes = runCatching { photo.bytes() }.getOrNull() ?: return@mapNotNull null
                        // A photo that's too big or isn't an image is left out; the recipe still comes in.
                        runCatching { store.put(ImageStore.sha256(bytes), null, bytes) }.getOrNull()?.let { Change.SetRecipeImage(id, it.sha256) }
                    }
                    put("photos", photoChanges.size)
                    put("result", submit("Import ${RecipeImport.describe(file, limit = 2)}", *(plan.changes + photoChanges).toTypedArray()))
                    if (plan.recipes.any { r -> r.ingredients.any { it.foodId == null } }) put("note", "Some ingredients aren't linked to foods yet: run match_ingredients.")
                }
            },
            ToolDef(
                "set_recipe_photo", "Set a recipe's photo from an image URL. The server downloads it (a JPEG, PNG or WebP, public http(s) addresses only) and every phone in the household shows it after its next sync.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = { prop("recipe_id", "string", "The recipe to give the photo to"); prop("url", "string", "http(s) URL of the image itself, not of a page that contains it") },
                required = listOf("recipe_id", "url"),
            ) { a ->
                val store = images ?: throw ToolInputException("this server has no photo storage")
                val recipe = service.recipe(a.str("recipe_id"))
                val bytes = fetcher.fetchImage(a.str("url"), store.maxBytes)
                if (ImageStore.sniff(bytes) == null) throw ToolInputException("that URL did not return a JPEG, PNG or WebP image")
                val stored = store.put(ImageStore.sha256(bytes), null, bytes)
                buildJsonObject {
                    put("recipeId", recipe.id)
                    put("sha256", stored.sha256)
                    put("result", submit("Set the photo of ${recipe.title}", Change.SetRecipeImage(recipe.id, stored.sha256)))
                }
            },
            ToolDef(
                "backfill_recipe_photos",
                "Gives imported recipes the pictures their import data points at, as photos kept on the server that every phone then shows. " +
                    "A reference is a file path from the export (images/recipe_10.jpg, looked for under source_dir) or an http(s) link (fetched, never hotlinked). " +
                    "Recipes that already have a photo are skipped, so run it again to continue. dry_run (the default) only reports what it would do and what can't be done: " +
                    "files that are missing, over the photo limit or not JPEG, PNG or WebP. With dry_run=false the photos are stored and every recipe gets its pointer in one change set. Only when the user asks.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("source_dir", "string", "Folder holding the export's images (default: import-images inside the server's data directory)")
                    prop("dry_run", "boolean", "Report only (default true)")
                    prop("limit", "number", "Most recipes to look at in this run (default 5000)")
                },
            ) { a ->
                val store = images ?: throw ToolInputException("this server has no photo storage")
                val dry = a.bool("dry_run") != false
                val dir = a.strOrNull("source_dir")?.let { java.nio.file.Paths.get(it) } ?: importImages
                val report = PhotoBackfill.run(
                    service.snapshot.library.recipes, service.snapshot.data.recipeImages, dir, fetcher, store,
                    apply = !dry, limit = (a.int("limit") ?: 5000).coerceIn(1, 20_000),
                )
                buildJsonObject {
                    put("dryRun", report.dryRun)
                    put("sourceDir", dir.toString())
                    put("sourceDirExists", java.nio.file.Files.isDirectory(dir))
                    put("recipesWithImageReference", report.withReference)
                    put("alreadyHavePhoto", report.alreadyHavePhoto)
                    putJsonObject("counts") {
                        report.entries.groupingBy { it.status }.eachCount().toSortedMap().forEach { (k, v) -> put(k, v) }
                    }
                    put("remaining", report.remaining)
                    // Everything that went right is in the counts; list what a person has to look at.
                    putJsonArray("problems") {
                        report.entries.filter { it.status !in setOf("would_store", "would_fetch", "stored", "fetched") }.take(100).forEach { e ->
                            addJsonObject { put("recipeId", e.recipeId); put("title", e.title); put("reference", e.ref); put("status", e.status); e.detail?.let { put("detail", it) } }
                        }
                    }
                    if (!dry && report.changes.isNotEmpty()) {
                        put("result", submit("Add photos to ${report.changes.size} imported recipes", *report.changes.toTypedArray()))
                    }
                    if (dry) put("note", "Nothing was stored. Run again with dry_run=false to apply.")
                    else if (report.remaining > 0) put("note", "${report.remaining} more to go: run it again.")
                }
            },
            ToolDef(
                "set_inventory_photo",
                "Attach, replace or remove a picture on an inventory item. Give the image as url (a public http(s) link to the image file, not a page) or image_base64 (JPEG, PNG or WebP bytes, up to the server's photo limit, 500 px wide is plenty); " +
                    "or clear=true to remove it. Name item_id to picture one container, or food_id to give every container of that food the same picture (an item's own picture wins). " +
                    "get_inventory then says hasPhoto, photoScope (item or food), photoSha256 and photoUrl, and phones show it on the item after their next sync. Only when the user asks.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("item_id", "string", "The inventory item to picture (get_inventory)")
                    prop("food_id", "string", "Instead of item_id: a food, so all its containers share the picture")
                    prop("url", "string", "http(s) URL of the image itself")
                    prop("image_base64", "string", "The image bytes, base64 (a data: URL prefix is fine)")
                    prop("clear", "boolean", "Remove the picture instead of setting one")
                },
            ) { a ->
                val itemId = a.strOrNull("item_id")
                val foodId = a.strOrNull("food_id")
                if ((itemId == null) == (foodId == null)) throw ToolInputException("give item_id or food_id, not both")
                val target = if (itemId != null) service.inventoryItem(itemId).name else (service.catalog().food(foodId!!)?.name ?: foodId)
                if (a.bool("clear") == true) {
                    buildJsonObject {
                        put("result", submit("Remove the photo of $target", Change.SetInventoryImage(itemId, foodId, null)))
                    }
                } else {
                    val store = images ?: throw ToolInputException("this server has no photo storage")
                    val url = a.strOrNull("url")
                    val encoded = a.strOrNull("image_base64")
                    if ((url == null) == (encoded == null)) throw ToolInputException("give url or image_base64 (or clear=true)")
                    val bytes = if (url != null) fetcher.fetchImage(url, store.maxBytes) else {
                        val raw = encoded!!.substringAfter("base64,").filterNot { it.isWhitespace() }
                        if (raw.length / 4 * 3 > store.maxBytes + 3) throw ToolInputException("photos can be at most ${store.maxBytes / 1024} KB")
                        try { java.util.Base64.getDecoder().decode(raw) } catch (e: IllegalArgumentException) { throw ToolInputException("image_base64 isn't valid base64") }
                    }
                    if (bytes.size > store.maxBytes) throw ToolInputException("photos can be at most ${store.maxBytes / 1024} KB")
                    if (ImageStore.sniff(bytes) == null) throw ToolInputException("that isn't a JPEG, PNG or WebP image")
                    val stored = store.put(ImageStore.sha256(bytes), null, bytes)
                    buildJsonObject {
                        itemId?.let { put("itemId", it) }
                        foodId?.let { put("foodId", it) }
                        put("sha256", stored.sha256)
                        put("result", submit("Set the photo of $target", Change.SetInventoryImage(itemId, foodId, stored.sha256)))
                    }
                }
            },
            ToolDef(
                "list_categories",
                "The household's store categories in display order: id (what the other category tools take; or use the name), name, emoji, order, built_in, hidden and how many inventory items are in each. " +
                    "The built-in eighteen (Produce, Meat, Dairy and eggs, Alcohol, Asian, Other ...) are the defaults; a household can rename them, add its own, reorder and hide them.",
                Domain.INVENTORY, Access.READ, readOnly = true,
                schema = {},
            ) { _ -> buildJsonObject { put("categories", ApiJson.encodeToJsonElement(ListSerializer(CategoryView.serializer()), service.listCategories())) } },
            ToolDef(
                "add_category",
                "Add a store category of the household's own, e.g. 'Baby' or 'Pet'. Names are unique (ignoring case). It goes before Other unless you give a 1-based position. Then put things in it with set_item_category. Only when the user asks.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("name", "string", "e.g. 'Baby'")
                    prop("emoji", "string", "One emoji for its chip and icon (default a label)")
                    prop("position", "integer", "Where in the order, 1 is first (default: before Other)")
                },
                required = listOf("name"),
            ) { a -> ApiJson.encodeToJsonElement(CategoryResult.serializer(), service.addCategory(p, a.str("name"), a.strOrNull("emoji"), a.int("position"))) },
            ToolDef(
                "rename_category",
                "Change a store category (id or current name): give a new name, an emoji, hidden (true hides it while it is empty, false shows it) and/or a 1-based position to reorder it. Works on built-in categories too. " +
                    "Its id and everything in it stay the same. Only when the user asks.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("category", "string", "Category id or current name")
                    prop("name", "string", "The new name, unique among categories")
                    prop("emoji", "string", "A new emoji")
                    prop("hidden", "boolean", "Hide or show it")
                    prop("position", "integer", "Move it to this place in the order, 1 is first")
                },
                required = listOf("category"),
            ) { a -> ApiJson.encodeToJsonElement(CategoryResult.serializer(), service.updateCategory(p, a.str("category"), a.strOrNull("name"), a.strOrNull("emoji"), a.bool("hidden"), a.int("position"))) },
            ToolDef(
                "remove_category",
                "Remove a category the household made (id or name). Nothing is deleted: what was put in it goes to move_items_to when you name one, else back to the category its rules give. " +
                    "A built-in category can't be removed (rename_category hidden=true hides it). Only when the user asks.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = { prop("category", "string", "Category id or name"); prop("move_items_to", "string", "Category id or name that takes what was put in it (default: back to the automatic one)") },
                required = listOf("category"),
            ) { a -> ApiJson.encodeToJsonElement(CategoryResult.serializer(), service.removeCategory(p, a.str("category"), a.strOrNull("move_items_to"))) },
            ToolDef(
                "set_item_category",
                "Move inventory items between store categories (get_inventory shows category and categorySource; list_categories gives the ids and names). " +
                    "Name item_id or item_ids to move those containers, or food_id or food_ids to move every container of those foods (an item's own setting wins over its food's). Give category (id or name, built-in or your own from add_category), " +
                    "or clear=true to remove the correction so the automatic category applies again. Many at once is one write: use the lists for bulk moves. " +
                    "Only when the user asks or has corrected you; a wrong category is better fixed here than by renaming the item.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("item_id", "string", "One inventory item to move (get_inventory)")
                    stringArray("item_ids", "Several inventory items to move together")
                    prop("food_id", "string", "A food, so all its containers move")
                    stringArray("food_ids", "Several foods to move together")
                    prop("category", "string", "Category id or name from list_categories, e.g. ASIAN or 'Baby'")
                    prop("clear", "boolean", "Remove the correction instead of setting one")
                },
            ) { a ->
                val clear = a.bool("clear") == true
                val category = a.strOrNull("category")
                if (clear == (category != null)) throw ToolInputException("give a category, or clear=true to remove the correction")
                val itemIds = listOfNotNull(a.strOrNull("item_id")) + a.strings("item_ids")
                val foodIds = listOfNotNull(a.strOrNull("food_id")) + a.strings("food_ids")
                ApiJson.encodeToJsonElement(CategoryResult.serializer(), service.setItemCategories(p, itemIds, foodIds, category))
            },
            ToolDef(
                "fill_inventory_photos",
                "Find inventory items that have no picture and give them one from the image of the store product their food is mapped to (map_product with the imageUrl from search_products). " +
                    "dry_run (default true) only says what it would do; with dry_run=false the pictures are fetched and attached as food pictures in one change set. Items with their own or their food's picture, and leftovers whose recipe has a photo, are never touched. " +
                    "Items it cannot picture are listed under skipped with why; the app shows a category icon for those. No outside image service is called.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = { prop("dry_run", "boolean", "Default true: report only") },
            ) { a ->
                val dry = a.bool("dry_run") != false
                val s = service.snapshot
                val missing = ProductPictures.withoutPicture(s.data.inventory, s.data.inventoryImages, s.data.recipeImages)
                val skipped = mutableListOf<Pair<InventoryItem, String>>()
                val chosen = linkedMapOf<String, Product>()
                for (item in missing) {
                    val foodId = item.foodId
                    if (foodId == null) { skipped += item to "no food linked"; continue }
                    val product = chosen[foodId] ?: s.data.household.products.firstOrNull { it.foodId == foodId && it.imageUrl != null }?.also { chosen[foodId] = it }
                    if (product == null) skipped += item to "its food has no mapped product with an image (search_products, then map_product with image_url)"
                }
                val pictures = ProductPictures.forProducts(chosen.values.toList(), s.data.inventoryImages, fetcher, images, apply = !dry)
                val covered = pictures.outcomes.filter { it.status == "attached" || it.status == "would_attach" }.map { it.foodId }.toSet()
                val failed = pictures.outcomes.filter { it.status == "failed" || it.status == "skipped" }.associate { it.foodId to (it.detail ?: it.status) }
                buildJsonObject {
                    put("dry_run", dry)
                    put("itemsWithoutPicture", missing.size)
                    putJsonArray("pictures") { pictures.outcomes.forEach { o ->
                        addJsonObject {
                            put("foodId", o.foodId); put("status", o.status)
                            o.detail?.let { put("source", it) }; o.sha256?.let { put("sha256", it) }
                            putJsonArray("items") { missing.filter { it.foodId == o.foodId }.forEach { add(JsonPrimitive(it.id)) } }
                        }
                    } }
                    putJsonArray("skipped") {
                        skipped.forEach { (item, why) -> addJsonObject { put("itemId", item.id); put("name", item.name); put("reason", why) } }
                        missing.filter { it.foodId in failed }.forEach { item -> addJsonObject { put("itemId", item.id); put("name", item.name); put("reason", failed[item.foodId]!!) } }
                    }
                    if (!dry && pictures.changes.isNotEmpty()) {
                        put("result", submit("Add product pictures to ${pictures.changes.size} foods", *pictures.changes.toTypedArray()))
                    } else if (!dry) put("status", "nothing_to_apply")
                    if (covered.isEmpty() && skipped.isNotEmpty()) put("note", "Nothing to attach yet: map foods to store products (search_products, map_product) so there are product images, or set photos by hand with set_inventory_photo.")
                }
            },
            ToolDef(
                "set_recipe_pairings",
                "Save the drinks with alcohol that go with a recipe (wine, beer, cider, spirits, cocktails; not tea, coffee or soft drinks), so the app shows them on it without asking again. " +
                    "Replaces its drinks, or with add=true adds to them (a name already there is skipped). Give each one serving_ml, abv and kcal for one drink. " +
                    "A mixed drink points at its drink recipe with recipe_id: find a close one first, else save one with save_recipe (category drink). An empty list without add removes them all.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("recipe_id", "string", "The recipe the drinks go with")
                    putJsonObject("pairings") {
                        put("type", "array")
                        put("description", "Drinks: [{name, note? (why it goes with the dish), serving_ml?, abv?, kcal?, recipe_id? (a drink recipe)}]")
                        putJsonObject("items") {
                            put("type", "object")
                            putJsonObject("properties") { drinkProps() }
                            putJsonArray("required") { add(JsonPrimitive("name")) }
                        }
                    }
                    prop("add", "boolean", "Add to the drinks already saved instead of replacing them (default false)")
                },
                required = listOf("recipe_id", "pairings"),
            ) { a ->
                val recipe = service.recipe(a.str("recipe_id"))
                val pairings = (a.array("pairings") ?: throw ToolInputException("pairings is a list of drinks: [{name, note?, serving_ml?, abv?, kcal?, recipe_id?}]")).map { el ->
                    drinkFrom(Args(el as? JsonObject ?: throw ToolInputException("each pairing is an object with a name")))
                }
                val result = service.setPairings(p, recipe.id, pairings, a.bool("add") ?: false)
                buildJsonObject {
                    put("recipeId", recipe.id)
                    putJsonArray("pairings") { service.recipe(recipe.id).pairings.forEach { add(ApiJson.encodeToJsonElement(DrinkPairing.serializer(), it)) } }
                    result?.let { put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), it)) } ?: put("status", "unchanged")
                }
            },
            ToolDef(
                "add_drink",
                "Put a drink on the day's plan as its own card. A drink on its own, not with a meal, needs only date and the drink (name, or recipe_id of a drink recipe, with serving_ml, abv, kcal for one drink); " +
                    "give occasion only to tie it to a meal slot. From a meal: entry_id and pairing (the name of one of its recipe's pairings), or entry_id with any drink. Drinks without alcohol are fine here. " +
                    "A drink is one person's own: give person, whose drink it is (it can be left out only when the meal or household has one person). " +
                    "One drink is one serving of its recipe, and adding it counts one for them; set_drink_count changes that. A drink with alcohol is refused for someone who avoids alcohol. " +
                    "Adding the same drink to the same day again counts one more rather than making a second card.",
                Domain.PLAN, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("entry_id", "string", "The plan entry of the meal it goes with")
                    prop("pairing", "string", "With entry_id: the name of a pairing saved on that meal's recipe")
                    prop("date", "string", "yyyy-MM-dd, when it isn't with a meal")
                    prop("occasion", "string", "Only to tie a drink without entry_id to a meal slot, e.g. dinner. Leave it out for a drink on its own")
                    prop("person", "string", "Person id: whose drink it is. Each person keeps their own drinks")
                    drinkProps()
                },
            ) { a ->
                val person = a.strOrNull("person")
                val (planned, result) = when {
                    a.strOrNull("pairing") != null -> service.addPairingToMeal(p, a.strOrNull("entry_id") ?: throw ToolInputException("pairing needs the entry_id of its meal"), a.str("pairing"), person)
                    else -> {
                        val named = a.strOrNull("name") ?: a.strOrNull("recipe_id")?.let { service.recipe(it).title } ?: throw ToolInputException("give the drink's name, a recipe_id, or a pairing")
                        val drink = drinkFrom(a, named)
                        service.addDrink(p, drink, a.strOrNull("entry_id"), a.strOrNull("date"), a.strOrNull("occasion"), person)
                    }
                }
                buildJsonObject {
                    put("drinkId", planned.id); put("name", planned.drink.name); put("alcoholic", planned.drink.alcoholic)
                    put("person", planned.people.single())
                    put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), result))
                }
            },
            ToolDef(
                "set_drink_count",
                "Record how many of a drink on the plan one person had. 0 takes them off the drink, and the drink comes off the plan when nobody's left. Only for the person themself: each person's count is theirs. Refused for a drink with alcohol and someone who avoids it.",
                Domain.PLAN, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("drink_id", "string", "From add_drink or get_drinks")
                    prop("person", "string", "Person id")
                    prop("count", "number", "How many they had, e.g. 2 or 1.5")
                },
                required = listOf("drink_id", "person", "count"),
            ) { a ->
                val result = service.setDrinkCount(p, a.str("drink_id"), a.str("person"), a.num("count") ?: throw ToolInputException("count is a number"))
                result?.let { ApiJson.encodeToJsonElement(SubmitResult.serializer(), it) } ?: buildJsonObject { put("status", "unchanged") }
            },
            ToolDef(
                "remove_drink", "Take a drink off the plan, with what everyone had of it. Undoable.",
                Domain.PLAN, Access.PROPOSE, readOnly = false,
                schema = { prop("drink_id", "string", "From add_drink or get_drinks") },
                required = listOf("drink_id"),
            ) { a ->
                val id = a.str("drink_id")
                if (service.snapshot.data.drinks.none { it.id == id }) throw ToolInputException("there's no drink $id on the plan")
                submit("Remove a drink from the plan", Change.DeletePlannedDrink(id))
            },
            ToolDef(
                "get_drinks",
                "Drinks on the plan between two dates: each with its calories, protein and alcohol per drink, who it's for and how many each person had, then each person's totals per day (drinks, kcal, alcohol in grams and US standard drinks).",
                Domain.PLAN, Access.READ, readOnly = true, needsFoods = true,
                schema = { prop("from", "string", "yyyy-MM-dd"); prop("to", "string", "yyyy-MM-dd (default = from)") },
                required = listOf("from"),
            ) { a ->
                val from = a.str("from")
                ApiJson.encodeToJsonElement(DrinksView.serializer(), service.drinks(from, a.strOrNull("to") ?: from))
            },
            ToolDef(
                "log_water",
                "Log plain water one person drank: \"I drank a bottle of water\" is container=bottle, \"two glasses\" is container=glass with count=2, \"300 ml\" is amount=300 with unit=ml. " +
                    "Glass and bottle are that person's own sizes (get_water shows them). Each one is its own add, so it can be taken off on its own; remove_last=true takes the last add off. " +
                    "Water has no calories and counts toward no target: never log it as a drink or a meal. Only for the person themself. Returns their day: total, goal and each add.",
                Domain.PLAN, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("person", "string", "Person id")
                    prop("date", "string", "yyyy-MM-dd (default today)")
                    prop("container", "string", "glass or bottle (default glass when there's no amount)")
                    prop("count", "integer", "How many of the container, or of the amount (default 1)")
                    prop("amount", "number", "An amount instead of a container, in unit")
                    prop("unit", "string", "ml (default), l, fl_oz or cup")
                    prop("remove_last", "boolean", "Take the last add off instead of adding")
                },
                required = listOf("person"),
            ) { a ->
                val (view, result) = service.logWater(
                    p, a.str("person"), a.strOrNull("date") ?: service.today(), a.strOrNull("container"), a.int("count"), a.num("amount"), a.strOrNull("unit"), a.bool("remove_last") == true,
                )
                buildJsonObject {
                    put("water", ApiJson.encodeToJsonElement(WaterView.serializer(), view))
                    result?.let { put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), it)) } ?: put("status", "unchanged")
                }
            },
            ToolDef(
                "get_water",
                "One person's water on a day: total and goal in ml, the same in words in litres and in fl oz, each add, their glass and bottle sizes, and whether their water card is on.",
                Domain.PLAN, Access.READ, readOnly = true,
                schema = { prop("person", "string", "Person id"); prop("date", "string", "yyyy-MM-dd (default today)") },
                required = listOf("person"),
            ) { a ->
                ApiJson.encodeToJsonElement(WaterView.serializer(), service.water(a.str("person"), a.strOrNull("date") ?: service.today()))
            },
            ToolDef(
                "export_meal_record",
                "What one person ate and drank between two dates, for a doctor or dietitian to read: each meal marked eaten (and outside meals logged with nutrition) " +
                    "with its amounts for that person's portion and its nutrients, each drink they counted, the plain water they logged each day, day totals against their targets, and estimates flagged. " +
                    "Meals only planned are left out and counted. The format is versioned (batchwise-meal-record v1) and described in docs/meal-record-format.md. " +
                    "Give the JSON as it is; don't summarise it unless asked.",
                Domain.PLAN, Access.READ, readOnly = true, needsFoods = true,
                schema = {
                    prop("person_id", "string", "Whose record (get_household lists people)")
                    prop("from", "string", "yyyy-MM-dd, first day")
                    prop("to", "string", "yyyy-MM-dd, last day, inclusive (default = from; at most 366 days)")
                    prop("format", "string", "json (default) or csv: one row per meal or drink, without ingredients")
                },
                required = listOf("person_id", "from"),
            ) { a ->
                val from = a.str("from")
                val record = service.mealRecord(a.str("person_id"), from, a.strOrNull("to") ?: from)
                when (a.strOrNull("format")?.lowercase() ?: "json") {
                    "json" -> MealRecords.json.parseToJsonElement(MealRecords.toJson(record))
                    "csv" -> buildJsonObject { put("format", "csv"); put("csv", MealRecords.toCsv(record)) }
                    else -> throw ToolInputException("format is json or csv")
                }
            },
            ToolDef(
                "set_recipe_prep",
                "Say how a recipe is made: bulk (the default: cooked once and eaten over several days, so prep sessions cook it ahead and cooking boxes later days), " +
                    "fresh (made each time it's eaten, never ahead, like a fried egg on toast) or ready_to_eat (nothing to cook or prepare, like kimchi from the jar or a bought yogurt). " +
                    "Use fresh when the user says a recipe is made to order, cooked on the day, or not prepped ahead; ready_to_eat when it's eaten as it comes. " +
                    "Plans then give either one day each; prep sessions, thawing and record_cooking never cook or box them ahead; and a ready-to-eat recipe comes out of the inventory when it's marked eaten. " +
                    "Both still count for nutrition and the shopping list.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("recipe_id", "string", "The recipe")
                    prop("prep", "string", "bulk, fresh or ready_to_eat")
                },
                required = listOf("recipe_id", "prep"),
            ) { a ->
                val recipe = service.recipe(a.str("recipe_id"))
                val prep = a.prep() ?: throw ToolInputException("prep is bulk, fresh or ready_to_eat")
                val result = service.setPrep(p, recipe.id, prep)
                buildJsonObject {
                    put("recipeId", recipe.id)
                    put("prep", prep.key)
                    result?.let { put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), it)) } ?: put("status", "unchanged")
                }
            },
            ToolDef(
                "search_foods", "Search the food database (USDA plus household foods) by name. Use it to find a food_id for an ingredient.",
                Domain.RECIPES, Access.READ, readOnly = true, needsFoods = true,
                schema = { prop("query", "string", "e.g. 'greek yogurt nonfat'"); prop("limit", "integer", "Max results (default 10)") },
                required = listOf("query"),
            ) { a ->
                buildJsonArray {
                    service.searchFoods(a.str("query"), a.int("limit") ?: 10).forEach { c ->
                        val food = service.catalog().food(c.foodId)
                        addJsonObject {
                            put("foodId", c.foodId); put("name", c.name)
                            food?.let { f ->
                                put("kcalPer100g", f.per100g.kcal); put("proteinPer100g", f.per100g.proteinG)
                                put("category", f.category ?: ""); put("defaultRole", f.defaultRole.name)
                            }
                        }
                    }
                }
            },
            ToolDef(
                "match_ingredients",
                "Link recipe ingredients to foods so they can be portioned. Confident matches are applied; ambiguous names come back with candidates. Resolve those with confirm_ingredient_match.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("recipe_id", "string", "Only this recipe (default: all recipes)")
                    prop("apply", "boolean", "Save confident matches (default true); false previews")
                },
            ) { a ->
                val report = service.matchRecipes(p, a.strOrNull("recipe_id")?.let(::listOf), apply = a.bool("apply") != false)
                ApiJson.encodeToJsonElement(MatchReport.serializer(), report.copy(needsReview = report.needsReview.take(50)))
            },
            ToolDef(
                "add_food",
                "Add a household food for something search_foods can't find (a brand of curry paste, a local bakery's bread), so it gets a food_id for routing, products and recipes. " +
                    "Give per-100 g nutrition from the label when you know it; leave it out rather than guess, and recipes then fall back to their stated nutrition. " +
                    "Optionally link ingredient names to it (match_names) and set its store (store_id) in the same change. Pass an existing household food_id to update it.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("name", "string", "What it is, e.g. 'Mae Ploy red curry paste'")
                    prop("food_id", "string", "Only to update an existing household food")
                    prop("kcal", "number", "kcal per 100 g"); prop("protein_g", "number", "Protein g per 100 g")
                    prop("carbs_g", "number", "Total carbs g per 100 g"); prop("fat_g", "number", "Fat g per 100 g")
                    prop("fiber_g", "number", "Fiber g per 100 g"); prop("sugar_g", "number", "Sugar g per 100 g"); prop("sodium_mg", "number", "Sodium mg per 100 g")
                    prop("role", "string", "PROTEIN, CARB, FAT, VEG, FLAVOR (default) or FIXED: how portioning may scale it")
                    prop("store_section", "string", "Aisle for shopping lists, e.g. 'International'")
                    prop("category", "string", "e.g. 'Sauces and condiments'")
                    stringArray("allergens", "Any of DAIRY, EGG, GLUTEN, WHEAT, TREE_NUT, PEANUT, SOY, SESAME, FISH, SHELLFISH, RED_MEAT, PORK, POULTRY, OTHER_ANIMAL, HONEY, ALCOHOL. Shown as unconfirmed until a person checks.")
                    putJsonObject("grams_per") { put("type", "object"); put("description", "Weight of one count unit in grams, e.g. {\"can\": 400, \"item\": 50}, so recipe amounts like '1 can' convert") }
                    prop("density_g_per_ml", "number", "Grams per ml, so cups and spoons convert")
                    stringArray("match_names", "Ingredient names (as in recipes) that mean this food")
                    prop("store_id", "string", "Store it's always bought at (from list_stores), or 'home'")
                },
                required = listOf("name"),
            ) { a ->
                val name = a.str("name").trim()
                val id = a.strOrNull("food_id") ?: service.newFoodId(name)
                val existing = service.snapshot.library.foods.firstOrNull { it.id == id }
                if (a.strOrNull("food_id") != null && existing == null) throw ToolInputException("no household food '$id'; leave food_id out to add a new one")
                val per100g = Nutrients.of(a.num("kcal"), a.num("protein_g"), a.num("fat_g"), a.num("carbs_g"), a.num("fiber_g"), a.num("sugar_g"), a.num("sodium_mg"))
                val role = a.strOrNull("role")?.let { r -> runCatching { Role.valueOf(r.uppercase()) }.getOrElse { throw ToolInputException("role is PROTEIN, CARB, FAT, VEG, FLAVOR or FIXED") } }
                val traits = a.strings("allergens").map { t -> runCatching { FoodTrait.valueOf(t.uppercase()) }.getOrElse { throw ToolInputException("unknown allergen '$t'") } }.toSet()
                val gramsPer = a.obj("grams_per")?.mapNotNull { (k, v) ->
                    val unit = MeasureUnit.parse(k) ?: throw ToolInputException("unknown unit '$k' in grams_per")
                    (v as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 }?.let { unit.key to it }
                }?.toMap().orEmpty()
                val food = Food(
                    id = id, name = name, per100g = per100g,
                    densityGPerMl = a.num("density_g_per_ml") ?: existing?.densityGPerMl,
                    unitWeightsG = existing?.unitWeightsG.orEmpty() + gramsPer,
                    traits = traits.ifEmpty { existing?.traits.orEmpty() },
                    defaultRole = role ?: existing?.defaultRole ?: Role.FLAVOR,
                    storeSection = a.strOrNull("store_section") ?: existing?.storeSection,
                    category = a.strOrNull("category") ?: existing?.category,
                    aliases = existing?.aliases.orEmpty(),
                    source = FoodSource("user"),
                    traitsVerified = traits.isEmpty() && existing?.traitsVerified != false,
                )
                val (saved, result) = service.addFood(p, food, a.strings("match_names"), a.strOrNull("store_id"))
                buildJsonObject {
                    put("food_id", saved.id); put("name", saved.name)
                    if (!saved.per100g.isKnown(Nutrient.KCAL)) put("note", "No calories given: recipes using it are sized from their stated nutrition until you add them.")
                    put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), result))
                }
            },
            ToolDef(
                "confirm_ingredient_match", "Say which food an ingredient name means. Applies to every recipe using that name and is remembered for future imports.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = { prop("name", "string", "Ingredient name exactly as in the recipe"); prop("food_id", "string", "Food id from search_foods or match_ingredients") },
                required = listOf("name", "food_id"),
            ) { a -> ApiJson.encodeToJsonElement(SubmitResult.serializer(), service.confirmMatch(p, a.str("name"), a.str("food_id"))) },
            ToolDef(
                "list_pending_matches",
                "Names that still need a food, from recipes and the inventory together, most used first: each with how many recipe lines and inventory items use it and candidate foods (kcal and protein per 100 g, category, data type). " +
                    "Resolve them in bulk with confirm_ingredient_matches; each answer is remembered and fills in every recipe line and inventory item with that name.",
                Domain.RECIPES, Access.READ, readOnly = true,
                schema = { prop("limit", "integer", "Max names (default 50)"); prop("offset", "integer", "Skip this many (for paging)") },
            ) { a ->
                val d = service.pendingDecisions(p, a.int("limit") ?: 50, a.int("offset") ?: 0)
                buildJsonObject {
                    put("total", d.total)
                    put("names", ApiJson.encodeToJsonElement(ListSerializer(Decision.serializer()), d.decisions))
                    put("note", "Confident matches aren't listed. Run match_ingredients (recipes) and link_inventory (inventory) to apply those.")
                }
            },
            ToolDef(
                "confirm_ingredient_matches",
                "Confirm many ingredient names at once, as one change (a single approval with a propose-only token). Each applies to every recipe using that name and is remembered.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    putJsonObject("matches") {
                        put("type", "array"); put("description", "[{name, food_id}]: the ingredient name exactly as in recipes, and the chosen food id")
                        putJsonObject("items") { put("type", "object") }
                    }
                    prop("dry_run", "boolean", "Only check: show what each id is (name, category, kcal) without saving, so the choices can be verified first")
                },
                required = listOf("matches"),
            ) { a ->
                val pairs = a.array("matches").orEmpty().map { el -> Args(el.jsonObject).let { it.str("name") to it.str("food_id") } }
                if (pairs.isEmpty()) throw ToolInputException("matches is empty")
                val catalog = service.catalog()
                val check = buildJsonArray {
                    pairs.forEach { (name, id) ->
                        val f = catalog.food(id)
                        addJsonObject {
                            put("name", name); put("food_id", id)
                            if (f == null) put("error", "no such food") else { put("food", f.name); f.category?.let { put("category", it) }; put("kcalPer100g", f.per100g.kcal) }
                        }
                    }
                }
                val unknown = pairs.filter { (_, id) -> catalog.food(id) == null }
                when {
                    a.bool("dry_run") == true -> buildJsonObject { put("dry_run", true); put("matches", check) }
                    unknown.isNotEmpty() -> throw ToolInputException("unknown food ids: ${unknown.joinToString { "${it.second} (for '${it.first}')" }}. Check them with get_foods or search_foods; nothing was saved.")
                    else -> buildJsonObject {
                        put("matches", check)
                        put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), service.confirmMatches(p, pairs)))
                    }
                }
            },
            ToolDef(
                "swap_ingredient",
                "Replace one food with another across many recipes in one call (whole wheat spaghetti → Banza chickpea spaghetti). Every ingredient line that uses the old food, including lines already linked to it, is relinked to the new food so nutrition and portions come from the new food, and the line keeps its amount and unit. " +
                    "Unlinked lines with the old name are linked too. With rename_text (default true) the line name, the recipe title and any mention in the steps take the new name (steps never get amounts). " +
                    "dry_run defaults to TRUE: it saves nothing and lists every recipe, line and text edit it would make, plus everything it skips and why (two lines for the old food, a name that is part of another thing like 'spaghetti sauce', an amount the new food can't use such as cups without a density, a recipe that already has the new food). " +
                    "For anything beyond a recipe or two, show the dry run to the user, then call again with dry_run=false: all changes go in as ONE change set, applied or proposed (go by result.status; a proposal waits for a person to approve it in the app). " +
                    "Scope is exactly one of all, recipe_ids or search. exclude leaves recipes alone by id, and by text: a pattern in a recipe's title skips that recipe, in an ingredient line's name skips that line only (for example 'lasagna').",
                Domain.RECIPES, Access.PROPOSE, readOnly = false, needsFoods = true,
                schema = {
                    prop("old_food", "string", "The food to replace: a food id, or its exact name (an inexact name is refused with candidates; find ids with search_foods)")
                    prop("new_food", "string", "The food to use instead: a food id or exact name")
                    prop("all", "boolean", "Scope: every recipe")
                    stringArray("recipe_ids", "Scope: just these recipes (a recipe that doesn't use the old food is listed as skipped)")
                    prop("search", "string", "Scope: recipes matching this search, as in search_recipes")
                    stringArray("exclude_recipe_ids", "Recipes to leave alone")
                    stringArray("exclude_text", "Case-insensitive patterns: found in a recipe title the recipe is skipped; found in an ingredient line's name only that line is skipped. Mentions of them in steps are never rewritten")
                    prop("new_name", "string", "How recipes should write the new food (default: the new food's name; set it when that name is a long database name)")
                    prop("rename_text", "boolean", "Rename the lines and rewrite the title and steps to the new name (default true); false only relinks")
                    prop("dry_run", "boolean", "Default true: only report. Pass false to apply or propose")
                },
                required = listOf("old_food", "new_food"),
            ) { a ->
                val scopes = listOfNotNull(
                    if (a.bool("all") == true) io.github.wellnoted.batchwise.server.SwapScope.All else null,
                    a.strings("recipe_ids").takeIf { it.isNotEmpty() }?.let { io.github.wellnoted.batchwise.server.SwapScope.Ids(it) },
                    a.strOrNull("search")?.let { io.github.wellnoted.batchwise.server.SwapScope.Search(it) },
                )
                val scope = scopes.singleOrNull() ?: throw ToolInputException("give exactly one scope: all=true, recipe_ids, or search")
                val report = service.swapIngredient(
                    p, a.str("old_food"), a.str("new_food"), scope,
                    io.github.wellnoted.batchwise.core.recipe.SwapExclusions(a.strings("exclude_recipe_ids").toSet(), a.strings("exclude_text")),
                    a.strOrNull("new_name"), a.bool("rename_text") != false, a.bool("dry_run") != false,
                )
                ApiJson.encodeToJsonElement(io.github.wellnoted.batchwise.server.SwapReport.serializer(), report)
            },
            ToolDef(
                "mark_not_food",
                "Say ingredient names aren't food (foil, parchment, skewers, 'garnish of choice'), so they leave the match queue for good. Equipment like foil is recognised already.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = { stringArray("names", "Ingredient names exactly as in recipes") },
                required = listOf("names"),
            ) { a -> ApiJson.encodeToJsonElement(SubmitResult.serializer(), service.markNotFood(p, a.strings("names"))) },
            ToolDef(
                "get_foods", "Look up foods by id, to check what an id really is before using it: name, category, aisle, role, and nutrition per 100 g.",
                Domain.RECIPES, Access.READ, readOnly = true, needsFoods = true,
                schema = { stringArray("ids", "Food ids") },
                required = listOf("ids"),
            ) { a ->
                val catalog = service.catalog()
                buildJsonArray {
                    a.strings("ids").forEach { id ->
                        val f = catalog.food(id)
                        addJsonObject {
                            put("food_id", id)
                            if (f == null) { put("error", "no such food"); return@addJsonObject }
                            put("name", f.name); f.category?.let { put("category", it) }; f.storeSection?.let { put("aisle", it) }
                            put("role", f.defaultRole.name); put("source", f.source?.kind ?: "household")
                            putJsonObject("per100g") {
                                put("kcal", f.per100g.kcal); put("protein_g", f.per100g.proteinG); put("carbs_g", f.per100g.carbsTotalG); put("fat_g", f.per100g.fatG)
                            }
                            if (f.unitWeightsG.isNotEmpty()) putJsonObject("gramsPer") { f.unitWeightsG.forEach { (k, v) -> put(k, v) } }
                            if (f.traits.isNotEmpty()) put("allergens", f.traits.joinToString { it.name } + if (f.traitsVerified) "" else " (unconfirmed)")
                        }
                    }
                }
            },
            ToolDef(
                "set_food_details",
                "Fix how any food (USDA or household) is filed or measured: its aisle on shopping lists (e.g. coconut milk under 'International', not 'Nuts & seeds'), category, role, or unit weights. Nutrition isn't changed here.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("food_id", "string", "Food id")
                    prop("aisle", "string", "Shopping list section, e.g. 'International', 'Canned & dry goods', 'Produce'")
                    prop("category", "string", "Category")
                    prop("role", "string", "PROTEIN, CARB, FAT, VEG, FLAVOR or FIXED")
                    putJsonObject("grams_per") { put("type", "object"); put("description", "Weight of one count unit in grams, e.g. {\"can\": 400}") }
                    prop("density_g_per_ml", "number", "Grams per ml")
                },
                required = listOf("food_id"),
            ) { a ->
                val role = a.strOrNull("role")?.let { r -> runCatching { Role.valueOf(r.uppercase()) }.getOrElse { throw ToolInputException("role is PROTEIN, CARB, FAT, VEG, FLAVOR or FIXED") } }
                val gramsPer = a.obj("grams_per")?.mapNotNull { (k, v) ->
                    val unit = MeasureUnit.parse(k) ?: throw ToolInputException("unknown unit '$k' in grams_per")
                    (v as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 }?.let { unit.key to it }
                }?.toMap().orEmpty()
                val (food, result) = service.setFoodDetails(p, a.str("food_id")) { f ->
                    f.copy(
                        storeSection = a.strOrNull("aisle") ?: f.storeSection,
                        category = a.strOrNull("category") ?: f.category,
                        defaultRole = role ?: f.defaultRole,
                        unitWeightsG = f.unitWeightsG + gramsPer,
                        densityGPerMl = a.num("density_g_per_ml") ?: f.densityGPerMl,
                    )
                }
                buildJsonObject {
                    put("food_id", food.id); put("name", food.name); food.storeSection?.let { put("aisle", it) }
                    put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), result))
                }
            },
            ToolDef(
                "get_plan", "Planned meals between two dates (inclusive), including past days.",
                Domain.PLAN, Access.READ, readOnly = true,
                schema = {
                    prop("from", "string", "yyyy-MM-dd"); prop("to", "string", "yyyy-MM-dd (default = from)")
                    prop("trip", "string", "A trip id from get_household trips, for that travelling party's meals. Leave out for the household at home, which doesn't include anyone who is travelling")
                },
                required = listOf("from"),
            ) { a ->
                val from = a.str("from")
                ApiJson.encodeToJsonElement(ListSerializer(PlanEntry.serializer()), service.plan(from, a.strOrNull("to") ?: from, scopeOf(a)))
            },
            ToolDef(
                "set_meal",
                "Add a meal for some people at one occasion on a date. Give exactly one of recipe_id, external_name (eating out, e.g. 'McDonald's: McDouble and medium fries' with estimated macros), or skip=true. " +
                    "It is added beside whatever is already at that occasion (an occasion can hold several meals, each a part of its calorie target by weight), so nothing is replaced or pushed out. The result's entryId is the new meal's. " +
                    "To swap a meal instead, pass replaces=its entry id: a planned recipe meal it replaces (from today on, not eaten, a different recipe) isn't dropped: its food was bought or cooked, so it moves to the next free slot of the same occasion in the plan, " +
                    "else the next free lunch or dinner (snack for a snack), else just after the plan's last day, keeping its cook date and containers. moved says where each went, with useBy when its containers go off before then: tell the user. " +
                    "To take a meal off for good, use remove_meal; to put it at another occasion, move_meal. " +
                    "For a whole pizza or cake that people split, pass split (equal shares) or share instead of scaling anything: each person's portion is that part of the recipe as written, its real calories count in the day, and nothing is taken from the occasion's other meals. " +
                    "For a meal already had, pass eaten=true: it's marked eaten by everyone in people, and a recipe meal counts as cooked that day, so its ingredients stay off the shopping list. " +
                    "For more than one meal, use set_meals.",
                Domain.PLAN, Access.PROPOSE, readOnly = false,
                schema = mealFields,
                required = listOf("date", "occasion", "people"),
            ) { a ->
                val entry = mealEntry(a)
                val replaces = listOfNotNull(replacedBy(a))
                val moves = MealMoves.place(service.snapshot, listOf(entry), service.today(), replaces)
                val changes = mealChanges(listOf(entry to (a.bool("eaten") == true)), moves)
                val summary = (if (replaces.isEmpty()) "Add a meal at " else "Set ") + "${entry.occasionId} on ${entry.date}" + moves.moved.joinToString("") { ", moving ${it.from.occasionId} to ${it.to.date} ${it.to.occasionId}" }
                buildJsonObject {
                    put("entryId", entry.id)
                    if (moves.moved.isNotEmpty()) put("moved", movedJson(moves.moved))
                    put("result", submit(summary, *changes.toTypedArray()))
                }
            },
            ToolDef(
                "set_meals",
                "Set many meals in one change, such as the dinners the user lists for the week. Each meal takes set_meal's fields and is added beside whatever is at its occasion; pass replaces (an entry id) on a meal to swap that entry out. Unlike set_meal, nothing it replaces moves to another day, because you're choosing every slot. " +
                    "people at the top is used for every meal that doesn't list its own. Every meal is checked first: if any is wrong, nothing is set and the error names it. " +
                    "Use this instead of calling set_meal once per meal. To have BatchWise pick the recipes, use create_plan.",
                Domain.PLAN, Access.PROPOSE, readOnly = false,
                schema = {
                    putJsonObject("meals") {
                        put("type", "array")
                        put("description", "The meals, at most $MAX_MEALS")
                        putJsonObject("items") {
                            put("type", "object")
                            putJsonObject("properties", mealFields)
                            putJsonArray("required") { add(JsonPrimitive("date")); add(JsonPrimitive("occasion")) }
                        }
                    }
                    stringArray("people", "Person ids for the meals that don't list their own")
                },
                required = listOf("meals"),
            ) { a ->
                val meals = a.array("meals")?.takeIf { it.isNotEmpty() } ?: throw ToolInputException("'meals' is required")
                if (meals.size > MAX_MEALS) throw ToolInputException("at most $MAX_MEALS meals at a time, got ${meals.size}")
                val people = a.all["people"]
                val taken = service.snapshot.data.plan.mapTo(mutableSetOf()) { it.id }
                val replacing = mutableListOf<String>()
                val parsed = meals.mapIndexed { i, el ->
                    val o = el as? JsonObject ?: throw ToolInputException("meal ${i + 1} is not an object")
                    val withPeople = if (o["people"] == null && people != null) JsonObject(o + ("people" to people)) else o
                    try {
                        replacedBy(Args(withPeople))?.let { replacing += it }
                        mealEntry(Args(withPeople), taken) to ((o["eaten"] as? JsonPrimitive)?.booleanOrNull == true)
                    } catch (e: Exception) {
                        val what = listOfNotNull((o["date"] as? JsonPrimitive)?.contentOrNull, (o["occasion"] as? JsonPrimitive)?.contentOrNull).joinToString(" ")
                        val why = if (e is NotFoundException) "no ${e.message}" else e.message
                        throw ToolInputException("meal ${i + 1}${if (what.isEmpty()) "" else " ($what)"}: $why")
                    }
                }
                val eaten = parsed.associate { (e, had) -> e.id to had }
                val entries = parsed.map { it.first }
                val replaced = replacing.distinct().filter { r -> entries.none { it.id == r } }.map { Change.DeletePlanEntry(it) }
                val dates = entries.map { it.date }.sorted()
                val span = if (dates.first() == dates.last()) dates.first() else "${dates.first()} to ${dates.last()}"
                buildJsonObject {
                    putJsonArray("entries") {
                        entries.forEach { e -> addJsonObject { put("date", e.date); put("occasion", e.occasionId); put("entryId", e.id) } }
                    }
                    put("result", submit("Set ${entries.size} meal${if (entries.size == 1) "" else "s"}, $span", *(replaced + mealChanges(entries.map { it to (eaten[it.id] == true) })).toTypedArray()))
                }
            },
            ToolDef(
                "set_portion",
                "Record how much of a planned meal one person actually had, when it differs from their portion. Calories eaten follow it; the others at the meal keep theirs. " +
                    "amounts changes single ingredients and leaves the rest of the portion as it was: give what they had in total of each (4 eggs where the portion had 3). Ingredients not named keep what was recorded; amounts=[] clears them all. " +
                    "scale changes the whole portion as a multiple of it (1 is the portion sized to their targets, 1.5 half as much again). " +
                    "share (or split) makes their portion a fixed part of the whole recipe instead of one sized to their targets: 0.5 is half of it, split 2 is the same; 0 goes back to a sized portion. Its real calories count and the day just ends over. " +
                    "get_recipe with people shows each line of a portion. Returns that person's portion and nutrients as they now stand.",
                Domain.PLAN, Access.PROPOSE, readOnly = false, needsFoods = true,
                schema = {
                    prop("entry_id", "string", "Entry id from get_plan")
                    prop("person", "string", "Person id")
                    prop("scale", "number", "Multiple of their whole portion, e.g. 1.5 for half as much again")
                    prop("share", "number", "The part of the whole recipe they had, e.g. 0.5 for half the pizza; 0 goes back to a portion sized to their targets")
                    prop("split", "integer", "They had one of this many equal shares of the whole recipe (same as share = 1/split)")
                    putJsonObject("amounts") {
                        put("type", "array")
                        put("description", "What they had of single ingredients: [{ingredient (its name, or its index from get_recipe's lines), quantity (the total they had), unit (e.g. item, slice, g)}]")
                        putJsonObject("items") { put("type", "object") }
                    }
                },
                required = listOf("entry_id", "person"),
            ) { a ->
                val amounts = a.array("amounts")?.map { el ->
                    val o = Args(el as? JsonObject ?: throw ToolInputException("each amount is an object"))
                    val quantity = o.num("quantity") ?: throw ToolInputException("'quantity' is required")
                    o.str("ingredient") to Quantity(quantity, unit(o.str("unit")))
                }
                if (a.num("share") != null && a.int("split") != null) throw ToolInputException("give share or split, not both")
                val split = a.int("split")?.also { if (it < 1) throw ToolInputException("split is a number of shares, 1 or more") }
                val r = service.setPortion(p, a.str("entry_id"), a.str("person"), a.num("scale"), amounts, a.num("share") ?: split?.let { 1.0 / it })
                ApiJson.encodeToJsonElement(PortionResult.serializer(), r)
            },
            ToolDef(
                "move_meal",
                "Move a planned meal to another food occasion (a dinner to a snack, lunch to breakfast), on its own day or, with date, another. It stays the same meal: cooked state, who has eaten it, its weight, share, containers and the drinks added to it all go with it, and it joins any meals already at that occasion. " +
                    "Drinks can't be moved this way: nothing goes into or out of the 'drinks' occasion. Use occasion ids from get_household. To swap a meal for a different one use set_meal with replaces.",
                Domain.PLAN, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("entry_id", "string", "Plan entry id from get_plan")
                    prop("occasion", "string", "The occasion id to move it to, e.g. snack1")
                    prop("date", "string", "yyyy-MM-dd: another day to move it to (default: its own day)")
                },
                required = listOf("entry_id", "occasion"),
            ) { a ->
                val id = a.str("entry_id")
                val changes = try {
                    MealMoves.moveToOccasion(service.snapshot, id, a.str("occasion"), a.strOrNull("date"))
                } catch (e: IllegalArgumentException) {
                    throw ToolInputException(e.message ?: "can't move that")
                }
                if (changes.isEmpty()) buildJsonObject { put("entryId", id); put("status", "unchanged") }
                else {
                    val to = changes.filterIsInstance<Change.UpsertPlanEntry>().first().entry
                    buildJsonObject {
                        put("entryId", to.id)
                        put("result", submit("Move meal to ${to.occasionId} on ${to.date}", *changes.toTypedArray()))
                    }
                }
            },
            ToolDef(
                "create_plan",
                "Plan several days at once: picks recipes for each occasion that suit everyone eating it (diets, allergies, the household's dislikes), batch-cooked so one recipe covers portions_per_cook days in a row. A recipe made fresh is never batched: it comes back as one chunk per day, each marked fresh and cooked on its day. " +
                    "Prefers recipes that can be portioned and weren't eaten last week, and never repeats lunch's recipe at dinner on the same days if it can help it. " +
                    "With apply=false (the default) it only returns the preview: chunks with titles, days, people and alternatives, plus notes. apply=true with the same arguments and seed saves every entry as one change.",
                Domain.PLAN, Access.READ, readOnly = false, needsFoods = true,
                schema = {
                    stringArray("days", "yyyy-MM-dd dates to plan (or give from and to)")
                    prop("from", "string", "yyyy-MM-dd first day"); prop("to", "string", "yyyy-MM-dd last day (default = from)")
                    stringArray("occasions", "Occasion ids to fill, e.g. ['lunch', 'dinner']")
                    putJsonObject("people") { put("type", "object"); put("description", "Person id → the occasions they eat, e.g. {\"thomas\": [\"lunch\", \"dinner\"], \"ande\": [\"dinner\"]}") }
                    prop("portions_per_cook", "integer", "Cook once, eat this many days (1 to 7, default 3): spreading a recipe over days is the user's choice, so set it to what they asked for. Fresh recipes are cooked every day whatever this says.")
                    prop("batch", "string", "'once' makes every pick a single cook for one day (portions_per_cook 1), 'spread' spreads each over portions_per_cook days. Leave out to use portions_per_cook as given.")
                    prop("keep_existing", "boolean", "Leave meals already planned alone and fill only empty slots (default true)")
                    prop("favorites_first", "boolean", "Prefer the favorites given (default true)")
                    stringArray("favorites", "Recipe ids the user likes best")
                    prop("max_prep_minutes", "integer", "Only recipes this quick, e.g. 30")
                    prop("seed", "integer", "Same seed, same plan; another seed shuffles (default 0)")
                    prop("apply", "boolean", "Save it (default false: preview only)")
                },
                required = listOf("occasions", "people"),
            ) { a ->
                val body = runCatching { ApiJson.decodeFromJsonElement(CreatePlanBody.serializer(), a.all) }
                    .getOrElse { throw ToolInputException("bad create_plan arguments: ${it.message?.take(200)}") }
                ApiJson.encodeToJsonElement(PlanPreview.serializer(), service.createPlan(p, body))
            },
            ToolDef(
                "swap_plan_chunk",
                "Change the recipe of one chunk of an applied plan: puts recipe_id on all its days at one occasion for the same people, as one change. Use a chunk's alternatives from create_plan.",
                Domain.PLAN, Access.PROPOSE, readOnly = false,
                schema = {
                    stringArray("days", "yyyy-MM-dd dates the chunk covers")
                    prop("occasion", "string", "Occasion id")
                    stringArray("people", "Person ids eating it")
                    prop("recipe_id", "string", "The recipe to cook instead")
                },
                required = listOf("days", "occasion", "people", "recipe_id"),
            ) { a ->
                ApiJson.encodeToJsonElement(
                    SubmitResult.serializer(),
                    service.swapPlanChunk(p, a.strings("days"), a.str("occasion"), a.strings("people"), a.str("recipe_id")),
                )
            },
            ToolDef(
                "prep_session",
                "A cooking session for several planned recipes at once, cooked for all their entries between from and to: what to gather (merged across recipes), prep grouped by food (chop all the onions at once), " +
                    "one timeline that starts slow hands-free steps first (start/end minutes, recipe, text, passive), steps off the timeline (dayBefore: overnight steps to start the day before; overnightAfter: overnight steps left going after the session; atServing: reheating or garnishing, done when each meal is eaten), and each person's containers for splitting each batch. Recipes made fresh are left out (they're cooked on the day), and a note names them; ready-to-eat ones are left out without a note. Use it to talk someone through a cook.",
                Domain.PLAN, Access.READ, readOnly = true, needsFoods = true,
                schema = {
                    stringArray("recipe_ids", "Recipes to cook together")
                    prop("from", "string", "yyyy-MM-dd first day of the meals being cooked for")
                    prop("to", "string", "yyyy-MM-dd last day (default from + 6 days)")
                    prop("trip", "string", "A trip id from get_household trips, to cook for that party; leave out for the household at home")
                },
                required = listOf("recipe_ids", "from"),
            ) { a ->
                service.requireRead(p, Domain.RECIPES)
                val from = a.str("from")
                val session = service.prepSession(a.strings("recipe_ids"), from, a.strOrNull("to") ?: IsoDates.plusDays(from, 6), scopeOf(a))
                ApiJson.encodeToJsonElement(PrepSessionView.serializer(), PrepSessionView.of(session))
            },
            ToolDef(
                "remove_meal",
                "Take a meal off the plan for good, by entry id; nothing moves into its place. A meal already cooked stays in the inventory as leftover containers; one not cooked just leaves the plan, and its ingredients leave the shopping list. " +
                    "When the user only can't have it then (eating out, plans changed), use set_meal for what they do have instead, and the planned meal moves to a later day.",
                Domain.PLAN, Access.PROPOSE, readOnly = false,
                schema = { prop("entry_id", "string", "Plan entry id from get_plan") }, required = listOf("entry_id"),
            ) { a -> submit("Remove meal", Change.DeletePlanEntry(a.str("entry_id"))) },
            ToolDef(
                "list_areas",
                "The household's storage areas: id, name, type (fridge, freezer, pantry, other) and how many inventory items sit in each. Every household has at least Fridge, Freezer, Pantry and Other. " +
                    "Use the ids or names with get_inventory, update_inventory, move_inventory, add_purchase and record_cooking.",
                Domain.INVENTORY, Access.READ, readOnly = true,
                schema = {},
            ) { _ -> ApiJson.encodeToJsonElement(ListSerializer(AreaView.serializer()), service.listAreas()) },
            ToolDef(
                "add_area",
                "Add a named storage area of a type, e.g. 'Garage freezer' (freezer). Names are unique (ignoring case). Only when the user asks. The type decides use-by estimates and freezing and can't change later.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = { prop("name", "string", "e.g. 'Garage freezer'"); prop("type", "string", "fridge, freezer, pantry or other") },
                required = listOf("name", "type"),
            ) { a -> ApiJson.encodeToJsonElement(AreaResult.serializer(), service.addArea(p, a.str("name"), location(a.str("type")))) },
            ToolDef(
                "rename_area",
                "Rename a storage area (id or current name). Its id and everything in it stay the same. Only when the user asks.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = { prop("area", "string", "Area id or current name"); prop("name", "string", "The new name, unique among areas") },
                required = listOf("area", "name"),
            ) { a -> ApiJson.encodeToJsonElement(AreaResult.serializer(), service.renameArea(p, a.str("area"), a.str("name"))) },
            ToolDef(
                "remove_area",
                "Remove a storage area (id or name). Refused while it still holds items: the error gives the count and the other areas, so ask the user where the items go and pass move_items_to. " +
                    "They move in the same write; moving to an area of another type freezes or thaws them like move_inventory. The last area of a type can only go once nothing of that type is in it. Only when the user asks.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = { prop("area", "string", "Area id or name"); prop("move_items_to", "string", "Area id or name that takes its items (required when it holds any)") },
                required = listOf("area"),
            ) { a -> ApiJson.encodeToJsonElement(AreaResult.serializer(), service.removeArea(p, a.str("area"), a.strOrNull("move_items_to"))) },
            ToolDef(
                "get_inventory",
                "What's in the fridge, freezer and pantry, leftovers included, soonest to use first. Each item has its count and level (in_stock, opened, low, out), the storage area it's in (area: id and name; location is that area's type) and an estimated useBy with daysLeft, " +
                    "freshness (past, soon, ok, unknown), basis (given, estimate, opened, or where it's kept), kind (the food type the estimate comes from) and canFreeze. " +
                    "category (an id from list_categories, e.g. DAIRY_EGGS, with categoryLabel) and categorySource (override, food, kind, name or default) say what shelf of a shop it is; fix a wrong one with set_item_category. Filter by area to see one freezer.",
                Domain.INVENTORY, Access.READ, readOnly = true,
                schema = {
                    prop("location", "string", "fridge, freezer, pantry or other (a type: every area of it)")
                    prop("area", "string", "Only this storage area, by id or name (list_areas)")
                    prop("expiring_within_days", "integer", "Only items to use within this many days (past their use-by included)")
                    prop("include_out", "boolean", "Include items that are out (default true)")
                },
            ) { a ->
                val loc = a.strOrNull("location")?.let(::location)
                ApiJson.encodeToJsonElement(
                    ListSerializer(JsonObject.serializer()),
                    service.inventoryView(loc, a.int("expiring_within_days"), a.bool("include_out") != false, a.strOrNull("area")),
                )
            },
            ToolDef(
                "update_inventory",
                "Add or edit inventory items in full, and remove items. To change a count, a level, a place or a date, prefer adjust_inventory, set_inventory_level, move_inventory or set_use_by: they only touch that. " +
                    "Fields you leave out of an existing item keep their values. New items are dated today; names get a food when one clearly matches. " +
                    "Say where it is with area (a storage area, by id or name); with only a location, a household with several areas of that type has to say which.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    putJsonObject("items") {
                        put("type", "array")
                        put(
                            "description",
                            "Items: {id? (reuse to edit), name, food_id?, amount? (a count, e.g. 2), unit? (ITEM, CAN, … or G, ML for people who weigh; default ITEM), " +
                                "unit_size? and unit_size_unit? (one unit's size, e.g. 15 OZ per can), level? (in_stock, opened, low, out), location? (fridge, freezer, pantry, other), area? (storage area id or name, from list_areas; its type sets the location), " +
                                "expires? (yyyy-MM-dd, only a printed or given date), restock? (a regular: list it when low or out), note?}",
                        )
                        putJsonObject("items") { put("type", "object") }
                    }
                    stringArray("remove_ids", "Inventory item ids to remove")
                },
            ) { a ->
                val existing = service.snapshot.data.inventory.associateBy { it.id }
                val items = a.array("items").orEmpty().map { el ->
                    val o = Args(el as? JsonObject ?: throw ToolInputException("each item is an object"))
                    val old = o.strOrNull("id")?.let(existing::get)
                    val unit = o.strOrNull("unit")?.let(::unit)
                    val sizeUnit = o.strOrNull("unit_size_unit")?.let(::unit)
                    val snap = service.snapshot
                    val areaRef = o.strOrNull("area")
                    val namedLocation = o.strOrNull("location")?.let(::location)
                    val where = namedLocation ?: old?.location ?: StorageLocation.PANTRY
                    val (itemLocation, itemArea) = when {
                        areaRef != null -> service.resolveArea(areaRef, snap).let { a ->
                            if (namedLocation != null && namedLocation != a.type) throw ToolInputException("${a.name} is a ${a.type.name.lowercase()} area, not a ${namedLocation.name.lowercase()} one")
                            a.type to a.id
                        }
                        old != null && where == old.location -> where to old.areaId
                        else -> try {
                            service.areaFor(where, null, snap).let { a -> where to a.id.takeIf { id -> StorageAreas.list(snap.data.household).any { it.id == id } } }
                        } catch (e: IllegalArgumentException) { throw ToolInputException(e.message ?: "pick an area") }
                    }
                    InventoryItem(
                        id = o.strOrNull("id") ?: service.newInventoryId(),
                        name = o.strOrNull("name") ?: old?.name ?: throw ToolInputException("'name' is required for a new item"),
                        foodId = o.strOrNull("food_id") ?: old?.foodId,
                        quantity = o.num("amount")?.let { amt -> Quantity(amt, unit ?: old?.quantity?.unit ?: MeasureUnit.ITEM) } ?: old?.quantity,
                        unitSize = o.num("unit_size")?.let { Quantity(it, sizeUnit ?: MeasureUnit.G) } ?: old?.unitSize,
                        level = o.strOrNull("level")?.let(::level) ?: old?.level ?: StockLevel.IN_STOCK,
                        location = itemLocation, areaId = itemArea,
                        expires = o.strOrNull("expires") ?: old?.expires,
                        restock = o.bool("restock") ?: old?.restock ?: false,
                        note = o.strOrNull("note") ?: old?.note,
                    ).let { item ->
                        // Everything else (dates, leftovers' recipe and person, barcode, a batch's process) carries over.
                        old?.let { prev ->
                            item.copy(
                                recipeId = prev.recipeId, personId = prev.personId, portionGrams = prev.portionGrams, batch = prev.batch, added = prev.added, process = prev.process,
                                storedOn = prev.storedOn, opened = prev.opened, checked = prev.checked, barcode = prev.barcode,
                                expiresEstimated = prev.expiresEstimated && o.strOrNull("expires") == null,
                            )
                        } ?: item
                    }
                }
                val result = service.saveInventoryItems(p, items, a.strings("remove_ids"))
                buildJsonObject {
                    putJsonArray("ids") { items.forEach { add(JsonPrimitive(it.id)) } }
                    put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), result))
                }
            },
            ToolDef(
                "adjust_inventory",
                "Change counts by how many units were used or added, as one change: {id, by} with by -1 for 'used a can', +6 for 'bought six'. A count stops at zero, where the item is out. " +
                    "Two people's adjustments both count. Only when the user says something was used, bought or thrown out.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    putJsonObject("items") {
                        put("type", "array"); put("description", "[{id, by}]: the item id (get_inventory) and units to add (positive) or take (negative)")
                        putJsonObject("items") { put("type", "object") }
                    }
                },
                required = listOf("items"),
            ) { a ->
                val by = a.array("items").orEmpty().map { el ->
                    val o = Args(el as? JsonObject ?: throw ToolInputException("each item is an object"))
                    o.str("id") to (o.num("by") ?: throw ToolInputException("'by' is required"))
                }
                encodeResult(service.adjustInventory(p, by))
            },
            ToolDef(
                "set_inventory_level",
                "Say items are opened, running low, out, or back in stock (in_stock), as one change. Opening something shortens how long it keeps; out empties its count.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    putJsonObject("items") {
                        put("type", "array"); put("description", "[{id, level}]: level is in_stock, opened, low or out")
                        putJsonObject("items") { put("type", "object") }
                    }
                },
                required = listOf("items"),
            ) { a ->
                val levels = a.array("items").orEmpty().map { el ->
                    val o = Args(el as? JsonObject ?: throw ToolInputException("each item is an object"))
                    o.str("id") to level(o.str("level"))
                }
                encodeResult(service.setInventoryLevels(p, levels))
            },
            ToolDef(
                "move_inventory",
                "Move an item to another storage area, or to the fridge, freezer, pantry or other, e.g. freezing leftovers, thawing something for tomorrow or taking it to the other freezer. " +
                    "Name the place with area (id or name, from list_areas), or with to (a type) when the household has only one area of it; with several, ask which and pass area. " +
                    "Moving to a different type starts its keeping time again there (freezing or thawing); moving between two areas of one type doesn't. " +
                    "With count, only that many units move (into the same thing already there, or a new item).",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("id", "string", "Item id"); prop("to", "string", "fridge, freezer, pantry or other (optional when area is given)")
                    prop("area", "string", "Storage area id or name to move it into")
                    prop("count", "number", "Units to move (default all)")
                },
                required = listOf("id"),
            ) { a ->
                if (a.strOrNull("to") == null && a.strOrNull("area") == null) throw ToolInputException("give area, or to (fridge, freezer, pantry or other)")
                encodeResult(service.moveInventory(p, a.str("id"), a.strOrNull("to")?.let(::location), a.num("count"), a.strOrNull("area")))
            },
            ToolDef(
                "set_use_by",
                "Set an item's use-by date: one printed on the pack or a correction from the user, or with estimated=true your own estimate when you know a food keeps differently. Leave date out to go back to the automatic estimate. Never ask the user for dates.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("id", "string", "Item id"); prop("date", "string", "yyyy-MM-dd, or leave out to clear")
                    prop("estimated", "boolean", "It's an estimate, not a printed or given date (default false)")
                },
                required = listOf("id"),
            ) { a -> encodeResult(service.setUseBy(p, a.str("id"), a.strOrNull("date")?.takeIf { it != "null" }, a.bool("estimated") == true)) },
            ToolDef(
                "mark_inventory_checked",
                "Record that the user confirmed items are still there (answering inventory_check), as one change, so they aren't asked about again for a while.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = { stringArray("ids", "Item ids") },
                required = listOf("ids"),
            ) { a -> encodeResult(service.markChecked(p, a.strings("ids"))) },
            ToolDef(
                "thaw_plan",
                "What to take out of the freezer, and when, for the meals planned from `from` to `to`: raw ingredients recipes need (after what's already in the fridge) and frozen leftover containers planned as meals. " +
                    "Each step has the item id, the meals it's for, how much to move (count, or null for all of it), moveBy (yyyy-MM-ddTHH:mm: the evening before, earlier for slow things like a whole bird), " +
                    "latest, thawHours and status (planned, due, too_late, with a quickThaw suggestion). fromFrozen lists frozen food that goes in without thawing. " +
                    "When the user has moved something, apply it with move_inventory (id, to, count).",
                Domain.INVENTORY, Access.READ, readOnly = true,
                schema = {
                    prop("from", "string", "First day, yyyy-MM-dd (default today)")
                    prop("to", "string", "Last day, yyyy-MM-dd (default two days after from; at most 31 days)")
                    prop("now", "string", "The user's local time, yyyy-MM-ddTHH:mm, so due and too-late are right (default the server's clock)")
                },
            ) { a -> ApiJson.encodeToJsonElement(ThawSchedule.serializer(), service.thawPlan(p, a.strOrNull("from"), a.strOrNull("to"), a.strOrNull("now"))) },
            ToolDef(
                "process_templates",
                "The built-in things to make (kombucha, sauerkraut, sourdough-starter, cook-dried-beans): each template's stages with their day ranges (and hours, for a soak or a cook, with optional for a stage that can be skipped), where each sits, how often to check or feed it, and how long the finished batch keeps. " +
                    "Anything else (kimchi, hot sauce, yogurt, sprouts, a cure) is a kind with its own stages.",
                Domain.INVENTORY, Access.READ, readOnly = true, schema = {},
            ) { ApiJson.encodeToJsonElement(ListSerializer(ProcessSpec.serializer()), service.processTemplates()) },
            ToolDef(
                "list_processes",
                "Things being made (ferments, cures, sprouts, a sourdough starter), the ones needing something soonest first: kind, stage, day in the stage, its day range, where it is, the next action (check, feed, advance or finish) and when, " +
                    "readyToMoveOn (it's had its shortest time), pastLongest, and the last log line.",
                Domain.INVENTORY, Access.READ, readOnly = true,
                schema = { prop("include_finished", "boolean", "Also list finished batches still in the inventory (default false)") },
            ) { a -> ApiJson.encodeToJsonElement(ListSerializer(ProcessStatus.serializer()), service.listProcesses(p, a.bool("include_finished") == true)) },
            ToolDef(
                "process_attention",
                "What needs doing today to things being made: a ferment due to be tasted, a starter to feed, a batch ready to bottle or move on, anything past its longest time. Most overdue first. Bring these up once a day, in one message. Prep to start ahead of a planned meal (soaking beans) is upcoming_prep, not here.",
                Domain.INVENTORY, Access.READ, readOnly = true,
                schema = { prop("within_days", "integer", "Also what's due within this many days (default 0: today and overdue)") },
            ) { a -> ApiJson.encodeToJsonElement(ListSerializer(ProcessStatus.serializer()), service.processAttention(p, a.int("within_days") ?: 0)) },
            ToolDef(
                "upcoming_prep",
                "Prep to do ahead of planned meals, soonest start first. Today that is cooking dried beans in the Instant Pot: when a planned recipe needs beans (canned or dried lines, matched by food) and there are no cooked or canned beans at home to cover them, " +
                    "each item says what it's for (for_recipe_id, for_recipe_name, meal_date, occasion, meal_at), needed_by (when the recipe starts cooking: the meal's time less the recipe's prep time, 60 minutes if it has none, so the beans are ready before anyone waits on them) " +
                    "and start_by (needed_by minus the pressure cook from dry, typical for the bean type, plus the natural release (release_minutes, default 20) and a 5 minute buffer; with soak=true, the overnight soak too; a start in the small hours moves to 9 pm the evening before), " +
                    "status (overdue: start_by has passed; due_soon: within 24 hours; upcoming), how many beans (needed_cooked_grams, dry_grams, needed_text and dry_text in the units asked for, at_home_grams already counted), also_for (later meals the same batch covers), " +
                    "a sentence in reason, and start_process: the tool and arguments that begin it. Nothing is stored; items go away when the plan changes or the beans are cooked. " +
                    "Empty, with enabled=false, unless the household prefers homemade beans (get_household homemadeBeans). Meals already past, already cooked, or beyond days_ahead aren't included.",
                Domain.INVENTORY, Access.READ, readOnly = true,
                schema = {
                    prop("days_ahead", "integer", "Meals up to this many days from today (default 7, at most 31)")
                    prop("now", "string", "The user's local time, yyyy-MM-ddTHH:mm, so overdue and due soon are right (default the server's clock)")
                    prop("units", "string", "us (default) or metric: the units in needed_text, dry_text and reason")
                    prop("soak", "boolean", "Plan for an overnight soak first (default false: beans go in dry)")
                    prop("release_minutes", "integer", "Natural pressure release in minutes (default 20, 0 to 60)")
                },
            ) { a ->
                val system = if (a.strOrNull("units")?.lowercase() == "metric") UnitSystem.METRIC else UnitSystem.US
                service.upcomingPrep(p, a.int("days_ahead") ?: 7, a.strOrNull("now"), system, a.bool("soak") == true, a.int("release_minutes") ?: BeanPrep.DEFAULT_RELEASE_MINUTES)
            },
            ToolDef(
                "set_homemade_beans",
                "Turn prefer-homemade-beans on or off for the household. On: planned meals that need beans get upcoming_prep warnings, and the shopping list stops adding canned beans a home-cooked batch can cover (they show under homeCooked). " +
                    "Off by default; off means no prompts. Only when the user asks.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = { prop("on", "boolean", "true to prefer homemade beans, false to stop") },
                required = listOf("on"),
            ) { a -> encodeResult(service.setHomemadeBeans(p, a.bool("on") ?: throw ToolInputException("on is true or false"))) },
            ToolDef(
                "set_appliance",
                "Set how many of one appliance the household cooks with (get_household equipment lists the kinds and maximums): oven, double_oven (its own kind, not two ovens), large_burner, instant_pot, slow_cooker, air_fryer, microwave. 0 removes it. " +
                    "Prep sessions are timed around it: a double oven takes two same-temperature dishes put in staggered so they finish together, no more pans run than large burners, one Instant Pot cooks one batch at a time. Only when the user says what they have.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = { prop("type", "string", "oven, double_oven, large_burner, instant_pot, slow_cooker, air_fryer or microwave"); prop("count", "integer", "How many they have (0 to remove)") },
                required = listOf("type", "count"),
            ) { a -> encodeResult(service.setAppliance(p, a.str("type"), a.int("count") ?: throw ToolInputException("count is a whole number"))) },
            ToolDef(
                "set_instant_pot_beans",
                "Turn on or off 'always cook beans in the Instant Pot' for the household. On (it needs an Instant Pot in the equipment): dried beans and lentils in recipes are timed as a hands-free pressure cook in prep sessions, and the step says the pressure and release times. Only when the user asks.",
                Domain.HOUSEHOLD, Access.PROPOSE, readOnly = false,
                schema = { prop("on", "boolean", "true to always use the Instant Pot for dried beans and lentils") },
                required = listOf("on"),
            ) { a -> encodeResult(service.setInstantPotBeans(p, a.bool("on") ?: throw ToolInputException("on is true or false"))) },
            ToolDef(
                "cooking_times",
                "Typical cooking times from the built-in reference for beans, lentils, rice, grains and pasta: stovetop minutes, and Instant Pot high-pressure and natural-release minutes. Pass a food or kind ('black beans', 'brown rice', 'lentil', 'pasta'), or nothing for the whole table. Typical figures, not promises: the packet wins.",
                Domain.RECIPES, Access.READ, readOnly = true,
                schema = { prop("query", "string", "A food or kind to look up; empty for all") },
            ) { a -> cookingTimesJson(a.strOrNull("query")) },
            ToolDef(
                "start_process",
                "Start something that takes days or weeks, as one undoable change: from a template, from a recipe that makes one (its ingredients come out of the inventory, like cooking), or a kind with its own stages. " +
                    "The batch goes in the inventory where its first stage sits (the counter is location other).",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("template", "string", "kombucha, sauerkraut, sourdough-starter or cook-dried-beans (process_templates)")
                    prop("bean_type", "string", "cook-dried-beans: chickpea, black, kidney, pinto, white or lima (sets the soak and cook times)")
                    prop("soak", "boolean", "cook-dried-beans: soak overnight first (default false: dried beans and water straight into the pot)")
                    prop("release_minutes", "integer", "cook-dried-beans: minutes of natural pressure release after the cook (default 20, 0 to 60)")
                    prop("recipe_id", "string", "A recipe that starts a process, or any recipe with template or kind and stages")
                    prop("kind", "string", "What's being made, for anything without a template: kimchi, hot sauce, yogurt")
                    putJsonObject("stages") {
                        put("type", "array")
                        put("description", "With kind: [{name, minDays, maxDays? (none: it carries on), location? (FRIDGE, OTHER for the counter, …), checkEveryDays?, checkFromDay?, check? (what a check is), feedEveryDays?, action? (what moving on means), instructions?}]")
                        putJsonObject("items") { put("type", "object") }
                    }
                    prop("name", "string", "The batch's name (default the recipe's title or the kind)")
                    prop("amount", "number", "How much, e.g. 1 (jar). For cook-dried-beans it is the dry weight (unit G, KG, OZ or LB); it is kept in the note, and nothing is added to the inventory until finish_process says how much came out")
                    prop("unit", "string", "ITEM (default), L, G, …")
                    prop("vessel", "string", "What it's in: 3 L jar"); prop("notes", "string", "Anything to remember")
                    prop("started", "string", "yyyy-MM-dd (default today)")
                    prop("location", "string", "Where it sits, if not where its first stage says")
                    prop("keep_days", "integer", "Days the finished batch keeps in the fridge, for its use-by")
                    prop("use_ingredients", "boolean", "From a recipe: take its ingredients out of the inventory (default true)")
                    prop("servings", "number", "From a recipe: servings made (default the recipe's)")
                },
            ) { a ->
                val body = runCatching { ApiJson.decodeFromJsonElement(StartProcessBody.serializer(), a.all) }
                    .getOrElse { throw ToolInputException("bad start_process arguments: ${it.message?.take(200)}") }
                ApiJson.encodeToJsonElement(StartProcessResult.serializer(), service.startProcess(p, body))
            },
            ToolDef(
                "log_process",
                "Log a check, a feeding or a note on something being made, with optional notes, pH and taste. The next check or feed is worked out from its stage, or set with next_in_days (\"taste it again in two days\").",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("id", "string", "The batch's item id (list_processes)")
                    prop("type", "string", "check (default), feed or note")
                    prop("notes", "string", "What was done or seen"); prop("ph", "number", "pH, if measured"); prop("taste", "string", "How it tastes, in the user's words")
                    prop("next_in_days", "integer", "Check or feed it again in this many days")
                    prop("date", "string", "yyyy-MM-dd (default today)")
                },
                required = listOf("id"),
            ) { a -> encodeResult(service.logProcess(p, a.str("id"), decode(LogProcessBody.serializer(), a, "log_process"))) },
            ToolDef(
                "advance_process",
                "Move a batch on to its next stage (bottling kombucha for its second ferment), or to a named stage (a starter between the counter and the fridge). It moves where that stage sits; amount says what it is now (6 bottles).",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("id", "string", "The batch's item id"); prop("stage", "string", "The stage's name (default the next one)")
                    prop("amount", "number", "What it is now, e.g. 6"); prop("unit", "string", "ITEM (default), L, …"); prop("date", "string", "yyyy-MM-dd (default today)")
                },
                required = listOf("id"),
            ) { a -> encodeResult(service.advanceProcess(p, a.str("id"), decode(AdvanceProcessBody.serializer(), a, "advance_process"))) },
            ToolDef(
                "finish_process",
                "A batch is done: it becomes ordinary stock (by default in the fridge), dated today, with a use-by estimated from how long it keeps. Its log stays with it. Give amount for what it made (for cooked beans: the weight or count the user got, never a guess), food_id to link it to a food, and location (fridge, or freezer for beans boxed to freeze).",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("id", "string", "The batch's item id"); prop("location", "string", "fridge (default for templates), freezer, pantry or other")
                    prop("amount", "number", "What it made, e.g. 6 (bottles)"); prop("unit", "string", "ITEM (default), L, G, …")
                    prop("name", "string", "A new name for the finished batch"); prop("food_id", "string", "The food it is, so recipes and lists find it")
                    prop("expires", "string", "yyyy-MM-dd, only a date the user gives"); prop("date", "string", "yyyy-MM-dd (default today)")
                },
                required = listOf("id"),
            ) { a -> encodeResult(service.finishProcess(p, a.str("id"), decode(FinishProcessBody.serializer(), a, "finish_process"))) },
            ToolDef(
                "discard_process",
                "Throw a batch out (mould, a failed ferment, a starter that's retired): it leaves the inventory, with the reason in the history. Undo brings it back. Only when the user says so.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = { prop("id", "string", "The batch's item id"); prop("reason", "string", "Why, briefly"); prop("date", "string", "yyyy-MM-dd (default today)") },
                required = listOf("id"),
            ) { a -> encodeResult(service.discardProcess(p, a.str("id"), decode(DiscardProcessBody.serializer(), a, "discard_process"))) },
            ToolDef(
                "inventory_check",
                "A short inventory check: the few questions worth asking now (past its use-by, open a while, not seen in a while), most pressing first, each with its item id and a question to put to the user. Ask them together, then apply the answers.",
                Domain.INVENTORY, Access.READ, readOnly = true,
                schema = { prop("limit", "integer", "Most questions (default 8)") },
            ) { a -> ApiJson.encodeToJsonElement(ListSerializer(CheckQuestion.serializer()), service.inventoryCheck(a.int("limit") ?: 8)) },
            ToolDef(
                "expiring_soon",
                "What should be used within a few days (or is past its use-by), recipes that use those items (ready or nearly), and suggestions such as what to freeze. Check it before planning or suggesting meals.",
                Domain.INVENTORY, Access.READ, readOnly = true, needsFoods = true,
                schema = { prop("days", "integer", "Window in days (default 5)"); prop("limit", "integer", "Most recipes (default 10)") },
            ) { a ->
                service.requireRead(p, Domain.RECIPES)
                ApiJson.encodeToJsonElement(ExpiringSoon.serializer(), service.expiringSoon(a.int("days") ?: 5, a.int("limit") ?: 10))
            },
            ToolDef(
                "add_purchase",
                "Put things just bought (or given, or scanned) into the inventory, as one change for the whole trip. Each joins the same item when it keeps (more cans) or becomes a new item dated today " +
                    "in the usual place for its kind. A barcode finds or creates its food from Open Food Facts. Counts default to one item.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    putJsonObject("items") {
                        put("type", "array")
                        put(
                            "description",
                            "[{name (may be left out with a barcode), food_id?, barcode?, count? (default 1), unit? (ITEM, CAN, … default ITEM), unit_size? and unit_size_unit? (one unit's size, e.g. 15 OZ), " +
                                "location? (default: where it usually goes), area? (storage area id or name, from list_areas; with several areas of the location, say which), expires? (only a date printed on the pack), note?}]",
                        )
                        putJsonObject("items") { put("type", "object") }
                    }
                },
                required = listOf("items"),
            ) { a ->
                val purchases = a.array("items").orEmpty().map { el ->
                    val o = Args(el as? JsonObject ?: throw ToolInputException("each item is an object"))
                    val unit = o.strOrNull("unit")?.let(::unit) ?: MeasureUnit.ITEM
                    val snap = service.snapshot
                    val namedLocation = o.strOrNull("location")?.let(::location)
                    val areaRef = o.strOrNull("area")
                    val area = try {
                        when {
                            areaRef != null -> service.resolveArea(areaRef, snap).also { a ->
                                if (namedLocation != null && namedLocation != a.type) throw IllegalArgumentException("${a.name} is a ${a.type.name.lowercase()} area, not a ${namedLocation.name.lowercase()} one")
                            }
                            namedLocation != null -> service.areaFor(namedLocation, null, snap)
                            else -> null
                        }
                    } catch (e: IllegalArgumentException) { throw ToolInputException(e.message ?: "pick an area") }
                    val listedArea = area?.takeIf { a -> StorageAreas.list(snap.data.household).any { it.id == a.id } }
                    Purchase(
                        name = o.strOrNull("name") ?: "", foodId = o.strOrNull("food_id"), barcode = o.strOrNull("barcode"),
                        quantity = o.num("count")?.takeIf { it > 0 }?.let { Quantity(it, unit) } ?: o.strOrNull("unit")?.let { Quantity(1.0, unit) },
                        unitSize = o.num("unit_size")?.takeIf { it > 0 }?.let { Quantity(it, o.strOrNull("unit_size_unit")?.let(::unit) ?: MeasureUnit.G) },
                        location = area?.type ?: namedLocation, areaId = listedArea?.id, expires = o.strOrNull("expires"), note = o.strOrNull("note"),
                    )
                }
                ApiJson.encodeToJsonElement(PurchaseResult.serializer(), service.addPurchases(p, purchases))
            },
            ToolDef(
                "lookup_barcode",
                "What a product barcode (EAN/UPC) is: the household's own food for it if one was made before, inventory items with it, and the Open Food Facts product (name, brand, pack size, categories, nutrition, allergens). Use add_purchase with the barcode to put it away.",
                Domain.INVENTORY, Access.READ, readOnly = true,
                schema = { prop("barcode", "string", "8 to 14 digits") },
                required = listOf("barcode"),
            ) { a -> ApiJson.encodeToJsonElement(BarcodeLookupView.serializer(), service.lookupBarcode(a.str("barcode").trim())) },
            ToolDef(
                "what_can_i_cook",
                "Recipes that can be cooked from what's at home: ready (nothing missing) or almost (one or two things missing, listed), one per dish, best first: ready before almost, then ones that use up items going off soon, recently cooked ones later, then the quickest. " +
                    "Staples kept at home, optional and to-taste lines never count as missing. Use the missing lines to suggest add_to_list, or plan it with set_meal so the list picks them up.",
                Domain.INVENTORY, Access.READ, readOnly = true, needsFoods = true,
                schema = {
                    stringArray("people", "Person ids eating, so recipes suit their diets and allergies and are sized for them")
                    prop("servings", "number", "Servings to check amounts for (default: one per person, or the recipe's own)")
                    prop("limit", "integer", "Most recipes (default 10)")
                    prop("include_not_ready", "boolean", "Also list recipes missing more (default false)")
                },
            ) { a ->
                service.requireRead(p, Domain.RECIPES)
                ApiJson.encodeToJsonElement(
                    ListSerializer(Cookable.serializer()),
                    service.cookable(a.strings("people"), a.num("servings"), a.int("limit") ?: 10, a.bool("include_not_ready") == true),
                )
            },
            ToolDef(
                "record_cooking",
                "Record that the user cooked, as one undoable change: what the recipes used comes out of the inventory (whole units, opening the next one for part of one), planned meals are marked cooked, " +
                    "and portions for later days are boxed as leftovers per person (frozen when they'd outlast the fridge and the recipe freezes). A recipe made fresh or ready to eat is never boxed: only its meals up to the cook date are cooked, and later ones are left for their own day, with a note. Give entry_ids (planned meals), or recipe_ids with from/to for a prep session, or recipe_id with servings for something unplanned. " +
                    "apply=false previews. Meals already cooked are skipped.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false, needsFoods = true,
                schema = {
                    stringArray("entry_ids", "Planned meals cooked (get_plan ids)")
                    stringArray("recipe_ids", "Or: recipes cooked for every uncooked planned meal between from and to")
                    prop("from", "string", "yyyy-MM-dd (with recipe_ids; default the cook date)"); prop("to", "string", "yyyy-MM-dd (default from + 6 days)")
                    prop("recipe_id", "string", "Or: a recipe cooked without a plan")
                    prop("servings", "number", "With recipe_id: servings cooked (default the recipe's)")
                    prop("leftovers", "integer", "With recipe_id: portions boxed for later")
                    prop("leftover_location", "string", "With recipe_id: fridge (default) or freezer")
                    prop("leftover_area", "string", "Storage area (id or name) for the boxed leftovers of its type, e.g. a particular freezer; its type picks fridge or freezer with recipe_id. Others go in their type's default area, and the result says so")
                    prop("date", "string", "yyyy-MM-dd it was cooked (default today)")
                    putJsonObject("cooked_grams") { put("type", "object"); put("description", "Recipe id → weight of the finished batch in grams, to size each container and tell each person's share in grams. Only when the user gives it") }
                    stringArray("whole_dish", "Recipe ids boxed as one container to cut portions from (a lasagna, a pizza, a cake) instead of a container per portion; each portion is then a share of what's left")
                    prop("apply", "boolean", "Save it (default true); false previews")
                },
            ) { a ->
                val body = runCatching { ApiJson.decodeFromJsonElement(CookBody.serializer(), a.all) }
                    .getOrElse { throw ToolInputException("bad record_cooking arguments: ${it.message?.take(200)}") }
                ApiJson.encodeToJsonElement(CookResult.serializer(), service.cook(p, body))
            },
            ToolDef(
                "weigh_batch",
                "Record a weight against a cooked batch (a leftover item, from get_inventory), only when the user gives one or an estimate: total_grams is the whole batch as cooked, left_grams what's in the container now. " +
                    "It lets get_recipe (ofBatch) and get_inventory (plannedShares) say how many grams to take for each person's portion. Weighing what's left of a single container (whole_dish) sets how much of it remains. Never ask anyone to weigh food.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("item_id", "string", "The leftover item's id from get_inventory")
                    prop("total_grams", "number", "Weight of the whole batch as cooked, in grams")
                    prop("left_grams", "number", "Weight of what's in the container now, in grams")
                    prop("estimated", "boolean", "True when the weight is a guess, not a scale reading: shares are then said to be rough")
                },
                required = listOf("item_id"),
            ) { a -> encodeResult(service.weighBatch(p, a.str("item_id"), a.num("total_grams"), a.num("left_grams"), a.bool("estimated") == true)) },
            ToolDef(
                "mark_eaten",
                "Record that people ate a planned meal (or didn't, with eaten=false). For a meal cooked ahead or a leftover, each person's container comes out of the fridge; the last one removes the batch. From a whole dish in one container (whole_dish), each person's share comes off what's left. A ready-to-eat recipe's food comes out of the inventory.",
                Domain.PLAN, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("entry_id", "string", "Plan entry id from get_plan")
                    stringArray("people", "Who ate it (default everyone at the meal)")
                    prop("eaten", "boolean", "Default true")
                },
                required = listOf("entry_id"),
            ) { a -> encodeResult(service.markEaten(p, a.str("entry_id"), a.strings("people"), a.bool("eaten") != false)) },
            ToolDef(
                "link_inventory",
                "Link inventory items that have no food to the food their name clearly means (or a name already confirmed), so recipes, lists and what_can_i_cook find them. Names it can't settle come back with candidates; confirm them with confirm_ingredient_matches.",
                Domain.INVENTORY, Access.PROPOSE, readOnly = false,
                schema = { prop("apply", "boolean", "Save the links (default true); false previews") },
            ) { a -> ApiJson.encodeToJsonElement(LinkReport.serializer(), service.linkInventory(p, a.bool("apply") != false)) },
            ToolDef(
                "build_shopping_list", "Shopping list for all meals planned between two dates (past days allowed), minus inventory, plus items added by hand (add_to_list), grouped by store and aisle.",
                Domain.LISTS, Access.READ, readOnly = true, needsFoods = true,
                schema = {
                    prop("from", "string", "yyyy-MM-dd"); prop("to", "string", "yyyy-MM-dd (default = from)")
                    prop("subtract_inventory", "boolean", "Subtract what's already at home (default true)")
                    prop("trip", "string", "A trip id from get_household trips, for that party's list: just its meals, nothing taken off for what's at home. Leave out for the household's list")
                },
                required = listOf("from"),
            ) { a ->
                service.requireRead(p, Domain.PLAN)
                val from = a.str("from")
                ApiJson.encodeToJsonElement(ShoppingListView.serializer(), ShoppingListView.of(service.shoppingList(from, a.strOrNull("to") ?: from, a.bool("subtract_inventory") != false, scopeOf(a))))
            },
            ToolDef(
                "export_meals_csv",
                "Meals and ingredients for a date range as CSV text for a spreadsheet, for the household at home or, with trip, one travelling party's own meals (people and meals follow the trip, as get_plan does). " +
                    "Three tables: meals (one row per meal and person: date, occasion, meal, recipe_id, person, kcal, protein_g, carbs_g, fat_g, servings, cooked_on, eaten, note), " +
                    "ingredients (one row per meal, person and ingredient: amount, unit, and grams) and totals (each ingredient's total over the range, like the shopping list before anything at home is taken off). " +
                    "Portions are the ones the app shows. Amounts are in oz and fl oz (units=us, the default) or g and ml (units=metric); the grams column is always grams. " +
                    "Each file starts with a UTF-8 byte order mark so Excel reads accents: save `csv` as it is under `file_name`. Give sheet for one table; leave it out for all three.",
                Domain.PLAN, Access.READ, readOnly = true, needsFoods = true,
                schema = {
                    prop("from", "string", "yyyy-MM-dd"); prop("to", "string", "yyyy-MM-dd (default = from)")
                    prop("trip", "string", "A trip id from get_household trips, for that party's meals. Leave out for the household's")
                    prop("sheet", "string", "meals, ingredients or totals; leave out for all three")
                    prop("units", "string", "us (default; oz and fl oz) or metric (g and ml)")
                },
                required = listOf("from"),
            ) { a ->
                service.requireRead(p, Domain.PLAN)
                service.requireRead(p, Domain.RECIPES)
                val from = a.str("from")
                val sheets = a.strOrNull("sheet")?.let { listOf(io.github.wellnoted.batchwise.core.export.ExportSheet.parse(it) ?: throw ToolInputException("sheet is meals, ingredients or totals")) }
                    ?: io.github.wellnoted.batchwise.core.export.ExportSheet.entries
                val system = try { parseUnitSystem(a.strOrNull("units")) } catch (e: IllegalArgumentException) { throw ToolInputException(e.message ?: "units is us or metric") }
                val export = try { service.exportMeals(from, a.strOrNull("to") ?: from, scopeOf(a), system) } catch (e: IllegalArgumentException) { throw ToolInputException(e.message ?: "can't export that range") }
                buildJsonObject {
                    put("from", export.from); put("to", export.to)
                    if (export.scopeLabel.isNotEmpty()) put("scope", export.scopeLabel)
                    putJsonArray("files") {
                        sheets.forEach { s ->
                            addJsonObject {
                                val csv = export.sheet(s)
                                put("sheet", s.key); put("file_name", export.fileName(s))
                                put("rows", csv.trimEnd().lines().size - 1)
                                put("csv", csv)
                            }
                        }
                    }
                }
            },
            ToolDef(
                "export_meals_xlsx",
                "The same meals and ingredients as export_meals_csv, as one formatted spreadsheet file (xlsx) that opens clean in Excel, Google Sheets and Numbers with nothing to resize or colour: " +
                    "sheets Meals, Ingredients (each meal's ingredients added up for everyone at it), Per person, Totals (each ingredient over the range in one unit) and Info, with frozen coloured header rows, filters, real dates and numbers. " +
                    "A tool result is text, so the file comes back as base64 in `base64` with its `file_name`: decode it and save it under that name. Only a tool that can write files can use that; otherwise give the person `download`, " +
                    "the path on this server (same sign-in as these tools) or tell them Settings > Export to a spreadsheet. Same `from`, `to`, `trip` and `units` (us default, or metric) as export_meals_csv; amounts follow units and every Grams column is grams.",
                Domain.PLAN, Access.READ, readOnly = true, needsFoods = true,
                schema = {
                    prop("from", "string", "yyyy-MM-dd"); prop("to", "string", "yyyy-MM-dd (default = from)")
                    prop("trip", "string", "A trip id from get_household trips, for that party's meals. Leave out for the household's")
                    prop("units", "string", "us (default; oz, lb, cups) or metric (g, kg, ml, l)")
                },
                required = listOf("from"),
            ) { a ->
                service.requireRead(p, Domain.PLAN)
                service.requireRead(p, Domain.RECIPES)
                val from = a.str("from")
                val to = a.strOrNull("to") ?: from
                val system = try { parseUnitSystem(a.strOrNull("units")) } catch (e: IllegalArgumentException) { throw ToolInputException(e.message ?: "units is us or metric") }
                val scope = scopeOf(a)
                val (name, bytes) = try { service.exportWorkbook(from, to, scope, system) } catch (e: IllegalArgumentException) { throw ToolInputException(e.message ?: "can't export that range") }
                buildJsonObject {
                    put("file_name", name)
                    put("content_type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                    put("size_bytes", bytes.size)
                    put("download", "/api/export/workbook.xlsx?from=$from&to=$to&units=${if (system == io.github.wellnoted.batchwise.core.units.UnitSystem.US) "us" else "metric"}" + (scope.tripId?.let { "&trip=$it" } ?: ""))
                    put("base64", java.util.Base64.getEncoder().encodeToString(bytes))
                }
            },
            ToolDef(
                "add_to_list",
                "Add things to buy that no recipe asks for (decaf coffee, toilet paper, birthday candles), as one change. They show on the shopping list with recipe needs. " +
                    "Give a food_id (search_foods, or add_food for household goods) when you want it to merge with recipe needs and use mapped products for cart links.",
                Domain.LISTS, Access.PROPOSE, readOnly = false,
                schema = {
                    putJsonObject("items") {
                        put("type", "array")
                        put("description", "Items: {name, quantity?, unit? (ITEM, LB, G, …; default ITEM), food_id?, store_id?, section? (aisle, e.g. 'Household'), note?, keep? (stays after it's bought, for regulars), for_date? (yyyy-MM-dd: only on lists covering that day)}")
                        putJsonObject("items") { put("type", "object") }
                    }
                    prop("trip", "string", "A trip id from get_household trips, to add the items to that party's own shopping list (the household's list never shows them). Leave out for the household's list")
                },
                required = listOf("items"),
            ) { a ->
                val scope = scopeOf(a)
                val items = a.array("items").orEmpty().map { el ->
                    val o = Args(el as? JsonObject ?: throw ToolInputException("each item is an object"))
                    val unit = o.strOrNull("unit")?.let { MeasureUnit.parse(it) ?: throw ToolInputException("unknown unit '$it'") } ?: MeasureUnit.ITEM
                    ExtraItem(
                        id = service.newExtraId(), name = o.str("name"), foodId = o.strOrNull("food_id"),
                        quantity = o.num("quantity")?.takeIf { it > 0 }?.let { Quantity(it, unit) },
                        storeId = o.strOrNull("store_id"), section = o.strOrNull("section"), note = o.strOrNull("note"),
                        keep = o.bool("keep") == true, forDate = o.strOrNull("for_date"),
                    )
                }
                val (added, result) = service.addExtras(p, items, scope)
                buildJsonObject {
                    put("added", ApiJson.encodeToJsonElement(ListSerializer(ExtraItem.serializer()), added))
                    put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), result))
                }
            },
            ToolDef(
                "list_extra_items", "Everything added to the household's shopping list by hand, with ids, including items kept between trips and ones for later dates. With `trip`, the items on that trip's own list instead.",
                Domain.LISTS, Access.READ, readOnly = true,
                schema = { prop("trip", "string", "A trip id from get_household trips, for that party's hand-added items. Leave out for the household's") },
            ) { a -> val scope = scopeOf(a); ApiJson.encodeToJsonElement(ListSerializer(ExtraItem.serializer()), service.snapshot.data.extras.filter { it.isOn(scope) }) },
            ToolDef(
                "remove_from_list", "Take hand-added items off the shopping list by id (from list_extra_items or a list line's extraIds), as one change.",
                Domain.LISTS, Access.PROPOSE, readOnly = false,
                schema = { stringArray("ids", "Extra item ids") },
                required = listOf("ids"),
            ) { a ->
                val ids = a.strings("ids").ifEmpty { throw ToolInputException("ids is empty") }
                val known = service.snapshot.data.extras.map { it.id }.toSet()
                ids.firstOrNull { it !in known }?.let { throw ToolInputException("no list item '$it'") }
                submit(if (ids.size == 1) "Remove an item from the list" else "Remove ${ids.size} items from the list", *ids.map { Change.DeleteExtraItem(it) }.toTypedArray())
            },
            ToolDef(
                "record_prices",
                "Save prices read from a receipt, price tag or shelf label, for stores without a price API. Match each line to a food first (search_foods, or add_food for things the database lacks), and skip lines you can't read. " +
                    "This always goes to the household for confirmation, so list everything from one receipt in one call.",
                Domain.LISTS, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("store_id", "string", "Store (from list_stores) for every item, unless an item says otherwise")
                    prop("date", "string", "yyyy-MM-dd the prices were seen (the receipt's date; default today)")
                    prop("source", "string", "receipt, price tag or shelf (default receipt)")
                    putJsonObject("items") {
                        put("type", "array")
                        put("description", "{food_id, name (as sold, e.g. 'Mae Ploy Red Curry Paste 14 oz'), price_cents (for one package), package_amount?, package_unit? (OZ, LB, G, FL_OZ, ITEM…), sku?, store_id?}. For an item bought several times, give the price of one.")
                        putJsonObject("items") { put("type", "object") }
                    }
                },
                required = listOf("items"),
            ) { a ->
                val defaultStore = a.strOrNull("store_id")
                val seen = a.array("items").orEmpty().map { el ->
                    val o = Args(el as? JsonObject ?: throw ToolInputException("each item is an object"))
                    val unit = o.strOrNull("package_unit")?.let { MeasureUnit.parse(it) ?: throw ToolInputException("unknown unit '$it'") }
                    PriceSeen(
                        foodId = o.str("food_id"),
                        storeId = o.strOrNull("store_id") ?: defaultStore ?: throw ToolInputException("store_id is required"),
                        name = o.str("name"),
                        priceCents = o.num("price_cents")?.toLong() ?: throw ToolInputException("price_cents is required"),
                        packageQuantity = o.num("package_amount")?.takeIf { it > 0 }?.let { Quantity(it, unit ?: MeasureUnit.ITEM) },
                        sku = o.strOrNull("sku"), seen = a.strOrNull("date"), source = a.strOrNull("source") ?: "receipt",
                    )
                }
                ApiJson.encodeToJsonElement(SubmitResult.serializer(), service.recordPrices(p, seen, null))
            },
            ToolDef(
                "walmart_cart_links", "Add-to-cart links for the Walmart part of the shopping list. Opening a link adds the items to the user's Walmart cart, each link item as ID|QUANTITY where QUANTITY is the number of packages: the list amount still needed after inventory divided by the mapped product's package size, rounded up (a multipack's size is its total count). `lines` shows each item's sku and quantity. A line with `quantity_uncertain` could not be worked out (package size unknown or in units that can't be compared with the recipe amount), so it was sent as 1: fix the product's size with map_product, or pass `quantities`. Items without a mapped Walmart product are listed as unmapped; use map_product for them.",
                Domain.LISTS, Access.READ, readOnly = true,
                schema = {
                    prop("from", "string", "yyyy-MM-dd"); prop("to", "string", "yyyy-MM-dd (default = from)")
                    putJsonObject("quantities") {
                        put("type", "object"); put("description", "Override packages per line: {food_id or item name: number of packages}. 0 leaves the line out.")
                        putJsonObject("additionalProperties") { put("type", "integer") }
                    }
                    prop("only_new", "boolean", "Leave out quantities already sent for this date range (default true). Walmart adds to the existing cart, so re-sending doubles items.")
                    prop("mark_pushed", "boolean", "Record these links as sent (default true)")
                    prop("trip", "string", "A trip id from get_household trips, for that party's own list and cart record: what was sent for a trip and for the household over the same dates never subtract from each other. Leave out for the household's")
                },
                required = listOf("from"),
            ) { a ->
                service.requireRead(p, Domain.PLAN)
                val from = a.str("from")
                val overrides = a.obj("quantities")?.mapValues { (k, v) ->
                    (v as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it >= 0 && it == Math.floor(it) }?.toInt()
                        ?: throw ToolInputException("quantities.$k must be a whole number of packages")
                }.orEmpty()
                when (val h = service.walmartLinks(p, from, a.strOrNull("to") ?: from, onlyNew = a.bool("only_new") != false, markPushed = a.bool("mark_pushed") != false, overrides = overrides, scope = scopeOf(a))) {
                    is CartHandoff.OpenUrls -> buildJsonObject {
                        putJsonArray("urls") { h.urls.forEach { add(JsonPrimitive(it)) } }
                        putJsonArray("lines") {
                            h.lines.forEach { l ->
                                addJsonObject {
                                    put("sku", l.sku); put("name", l.name); put("quantity", l.quantity)
                                    l.uncertain?.let { put("quantity_uncertain", it) }
                                }
                            }
                        }
                        putJsonArray("unmapped") { h.unmapped.forEach { add(JsonPrimitive(it)) } }
                        putJsonArray("notes") { h.notes.forEach { add(JsonPrimitive(it)) } }
                    }
                    is CartHandoff.Unsupported -> throw ToolInputException(h.reason)
                }
            },
            ToolDef(
                "kroger_cart",
                "Adds the Kroger part of the shopping list to the user's Kroger cart, the Kroger counterpart of walmart_cart_links (which is unchanged). Unlike Walmart there is no link: the server adds the items itself, as the user signed in to Kroger, so call with dry_run=true first and show `lines` (sku = UPC, name, quantity in packages, quantity_uncertain with a reason when 1 was sent as a guess) before sending for real. Quantities work like walmart_cart_links: amount still needed after inventory / package size, rounded up; fix uncertain lines with map_product (store_id kroger, package_amount and package_unit) or pass `quantities`. Items without a mapped Kroger product are `unmapped`. `status` is added, dry_run, nothing_new (everything was already sent), not_connected (the user must connect Kroger in the app under Settings > Stores; authorize_url opens the sign-in page) or kroger_off (the household has Kroger turned off). Kroger adds to the cart, so keep only_new on when re-sending.",
                Domain.LISTS, Access.READ, readOnly = false,
                schema = {
                    prop("from", "string", "yyyy-MM-dd"); prop("to", "string", "yyyy-MM-dd (default = from)")
                    putJsonObject("quantities") {
                        put("type", "object"); put("description", "Override packages per line: {food_id or item name: number of packages}. 0 leaves the line out.")
                        putJsonObject("additionalProperties") { put("type", "integer") }
                    }
                    prop("only_new", "boolean", "Leave out quantities already sent for this date range (default true)")
                    prop("dry_run", "boolean", "Show what would be added without touching the cart (default false)")
                    prop("mark_pushed", "boolean", "Record what was sent (default true)")
                    prop("trip", "string", "A trip id from get_household trips, for that party's own list and cart record: what was sent for a trip and for the household over the same dates never subtract from each other. Leave out for the household's")
                },
                required = listOf("from"),
            ) { a ->
                service.requireRead(p, Domain.PLAN)
                val from = a.str("from")
                val overrides = a.obj("quantities")?.mapValues { (k, v) ->
                    (v as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it >= 0 && it == Math.floor(it) }?.toInt()
                        ?: throw ToolInputException("quantities.$k must be a whole number of packages")
                }.orEmpty()
                val dryRun = a.bool("dry_run") == true
                // Filling a real cart is an outside effect: a token below direct access may only preview it.
                if (!dryRun && !p.can(Domain.LISTS, Access.DIRECT)) throw ToolInputException("this token may only preview the Kroger cart (dry_run=true); sending it needs direct access to lists")
                val r = service.krogerCart(p, from, a.strOrNull("to") ?: from, onlyNew = a.bool("only_new") != false, record = a.bool("mark_pushed") != false, dryRun = dryRun, overrides = overrides, scope = scopeOf(a))
                buildJsonObject {
                    put("status", r.status)
                    putJsonArray("lines") {
                        r.lines.forEach { l ->
                            addJsonObject {
                                put("sku", l.sku); put("name", l.name); put("quantity", l.quantity)
                                l.uncertain?.let { put("quantity_uncertain", it) }
                            }
                        }
                    }
                    putJsonArray("unmapped") { r.unmapped.forEach { add(JsonPrimitive(it)) } }
                    putJsonArray("notes") { r.notes.forEach { add(JsonPrimitive(it)) } }
                    r.authorizeUrl?.let { put("authorize_url", it) }
                }
            },
            ToolDef(
                "search_products",
                "Search a store's catalog (walmart or kroger) for products; pass store, otherwise the household's primary enabled store is used. Kroger results have the same shape, with sku = the product UPC, and carry prices and stock only for the Kroger store chosen in the app's Settings > Stores. Each result has the package size (size.amount, size.unit, size.text), price (priceCents), unit price normalized so sizes of the same item compare directly (unitPrice: valueCents per oz for weight, with perLbCents, per fl oz for volume, per count for countable; text is in the chosen units), inStock, whether it's the store brand, priceRecordedAt (yyyy-MM-dd) and stale (true when the price is more than 14 days old). " +
                    "When unitPrice is null the size wasn't recognised: don't guess, and never compare unit prices of different kinds (weight vs volume vs count). " +
                    "sort=unit_price puts the cheapest per unit first; group_sizes=true returns {groups:[{line, bestValueSku, sizes}]} with every size of a product line together, cheapest unit price first, and bestValue on the best in-stock size. " +
                    "Cheapest per unit is not always the right buy: pick the cheapest size the household will use before it spoils (check get_inventory, the plan and shelf life), skip out-of-stock sizes, and re-check stale prices. " +
                    "Pass food_id to include prices the household already recorded for that food (source recorded) next to live results. Use it to pick products for map_product or map_products, e.g. 'store brand when available, otherwise cheapest per unit'.",
                Domain.LISTS, Access.READ, readOnly = true,
                schema = {
                    prop("query", "string", "What to search for, e.g. 'large eggs' or 'long grain white rice'")
                    prop("store", "string", "walmart or kroger (default: the household's primary enabled store, normally walmart). store_id means the same")
                    prop("store_id", "string", "Same as store")
                    prop("limit", "integer", "Max results (default 10, max 25; Kroger allows 50)")
                    prop("sort", "string", "relevance (default) or unit_price (cheapest per oz / fl oz / count first; sizes without a unit price last)")
                    prop("group_sizes", "boolean", "Group all sizes of the same product line together (default false)")
                    prop("units", "string", "us (default) or metric: the units used in the size and unit price text")
                    prop("food_id", "string", "Also list the prices recorded for this food (record_prices, map_product), with when they were recorded")
                },
                required = listOf("query"),
            ) { a ->
                val named = a.strOrNull("store") ?: a.strOrNull("store_id")
                val storeId = named ?: io.github.wellnoted.batchwise.core.cart.CartRouting.primarySearchStore(service.snapshot.data.household)
                val foodId = a.strOrNull("food_id")
                val today = service.today()
                val live = try {
                    service.priceProvider(storeId).search(a.str("query"), a.int("limit") ?: 10).map { ProductCandidate(it, today, "live") }
                } catch (e: NotFoundException) {
                    if (foodId == null) throw e
                    emptyList() // no store search, but recorded prices can still answer
                }
                val recorded = foodId?.let { f ->
                    service.snapshot.data.household.products.filter { it.foodId == f && (named == null || it.storeId == storeId) }.map {
                        ProductCandidate(
                            ProductQuote(it.sku ?: it.name, it.name, it.priceCents, packageQuantity = it.packageQuantity),
                            it.priceSeen.orEmpty(), "recorded",
                        )
                    }
                }.orEmpty()
                val system = if (a.strOrNull("units")?.lowercase() == "metric") UnitSystem.METRIC else UnitSystem.US
                ProductSearchView.render(live + recorded, a.strOrNull("sort") == "unit_price", a.bool("group_sizes") == true, system, today)
            },
            ToolDef(
                "map_product",
                "Remember which store product to buy for a food: a Walmart item (its walmart.com link or item id), another store's SKU, or store_id 'home' for staples that are always on hand and never bought. Used for package rounding, prices and cart links.",
                Domain.LISTS, Access.PROPOSE, readOnly = false,
                schema = { productSchema() },
                required = listOf("food_id"),
            ) { a ->
                val product = productFrom(a)
                mapWithPictures("Map ${product.foodId} to ${product.name}", listOf(product), a.bool("fetch_image") != false)
            },
            ToolDef(
                "map_products",
                "Map many foods to products at once, as one change (the last step of list_unmapped_foods -> suggest_products -> map_products; suggest_products returns ready-made items). With a propose-only token that's a single approval instead of one per food. Each item takes the same fields as map_product.",
                Domain.LISTS, Access.PROPOSE, readOnly = false,
                schema = {
                    putJsonObject("items") {
                        put("type", "array"); put("description", "Mappings: {food_id, store_id?, product?, name?, package_amount?, package_unit?, price_cents?}")
                        putJsonObject("items") { put("type", "object") }
                    }
                    prop("fetch_image", "boolean", "Set false to skip fetching pictures from the products' image_url (default true)")
                },
                required = listOf("items"),
            ) { a ->
                val items = a.array("items").orEmpty()
                if (items.isEmpty()) throw ToolInputException("items is empty")
                val products = items.mapIndexed { i, el ->
                    runCatching { productFrom(Args(el.jsonObject)) }.getOrElse { throw ToolInputException("item $i: ${it.message}") }
                }
                mapWithPictures("Map ${products.size} foods to products", products, a.bool("fetch_image") != false)
            },
            ToolDef(
                "list_unmapped_foods",
                "Foods that recipes use but that have no product at the store they'd be bought from. The efficient mapping workflow is: list_unmapped_foods(store) -> suggest_products -> map_products (one change set). " +
                    "Without from/to the list is ranked by the household's planned meals (next 14 days: plannedRecipes), then by recipes in the whole library; pass rank=library to rank by the library only, or from/to to count only recipes planned in that range. " +
                    "store=walmart|kroger|<store id> asks 'what is unmapped at this store?' for every food that is bought at all (not at home) and has no product there, including foods routed to another store (routedHere=false); routed_only=true keeps just the foods routed there. Without store, each food is checked at the store it is routed to today. " +
                    "Each food carries its family (the same thing in other forms or brands), its form (raw, cooked, canned, ...) and brandLocked (a scanned brand). A cooked or brand-locked food is not what a store sells: map its buyable sibling instead. " +
                    "include_variants=true returns {families:[{family, recipes, plannedRecipes, searchQuery, buyableFoodId, members}]}: five soy sauces are one line. Map one product for a whole family only when the household says so (map_products takes one item per food id, so repeat the product for each member).",
                Domain.LISTS, Access.READ, readOnly = true, needsFoods = true,
                schema = {
                    prop("store", "string", "walmart, kroger or another store id from list_stores: what is unmapped at that store (default: each food at the store it is routed to)")
                    prop("from", "string", "yyyy-MM-dd (optional)"); prop("to", "string", "yyyy-MM-dd (optional)")
                    prop("rank", "string", "plan (default when from/to are not passed): planned meals first; library: by recipes in the whole library")
                    prop("routed_only", "boolean", "With store: only foods routed to that store (default false)")
                    prop("include_variants", "boolean", "Group variants of the same thing into families (default false)")
                    prop("limit", "integer", "Max foods, or families with include_variants (default 100)")
                },
            ) { a ->
                val rank = a.strOrNull("rank")?.lowercase() ?: if (a.strOrNull("from") != null) "library" else "plan"
                val limit = a.int("limit") ?: 100
                val store = a.strOrNull("store")
                try {
                    if (a.bool("include_variants") == true) {
                        buildJsonObject {
                            put("families", ApiJson.encodeToJsonElement(ListSerializer(UnmappedFamily.serializer()),
                                service.unmappedFamilies(a.strOrNull("from"), a.strOrNull("to"), limit, store, rank, a.bool("routed_only") == true)))
                        }
                    } else {
                        ApiJson.encodeToJsonElement(
                            ListSerializer(UnmappedFood.serializer()),
                            service.unmappedFoods(a.strOrNull("from"), a.strOrNull("to"), limit, store, rank, a.bool("routed_only") == true),
                        )
                    }
                } catch (e: IllegalArgumentException) {
                    throw ToolInputException(e.message ?: "bad arguments")
                }
            },
            ToolDef(
                "suggest_products",
                "Batch search that proposes store products for many foods at once, ready for map_products. Workflow: list_unmapped_foods(store, include_variants) -> suggest_products -> review -> map_products. " +
                    "Pass food_ids, or omit them to take the foods unmapped at the store (plan-ranked, up to max_foods; one_per_family=true takes just the buyable member of each family). " +
                    "Each food is searched once at the store (the same search as search_products) and returns its top per_food candidates with size, price, unit price, imageUrl, inStock and 'why' (the reasons it ranked there), plus map_item: exactly the object for map_products items. ready_items has the first mappable candidate of each food. " +
                    "Ranking is neutral by default: the store's search relevance, with out-of-stock products moved down. The selection rule is the household's, never yours: pass prefer only when the user told you a rule (for example 'store brand, else cheapest per unit'). " +
                    "prefer examples: {\"brand\":\"store\"} (store brand first, if any); {\"sort\":\"unit_price\"}; {\"brand\":\"store\",\"sort\":\"unit_price\"}; {\"max_package\":{\"amount\":32,\"unit\":\"oz\"}} or \"32 oz\"; {\"min_package\":\"2 lb\"}; {\"in_stock\":true}; {\"brand\":\"Heinz\"}. " +
                    "Unit prices of different kinds (weight, volume, count) are never compared; products without a unit price rank last. A cooked or scanned-brand food is searched by its plain name. " +
                    "At most max_foods foods are searched per call (default 15, max 40). If the store errors or rate-limits, foods already searched keep their results, the failing food has status error and the rest are not_searched: call again with just those. " +
                    "Dry run by default. apply=true (needs a prefer rule, and propose access to lists) maps each food's first mappable candidate as one change set. Check candidates against the household's wishes first: size, spoilage and the plan matter as much as price.",
                Domain.LISTS, Access.READ, readOnly = false,
                schema = {
                    putJsonObject("food_ids") { put("type", "array"); put("description", "Foods to find products for (ids from list_unmapped_foods). Omit to use the foods unmapped at the store"); putJsonObject("items") { put("type", "string") } }
                    prop("store", "string", "walmart, kroger or another store with a search (default: the household's primary enabled store)")
                    putJsonObject("prefer") { put("type", "object"); put("description", "The caller's selection rule, optional: {brand?: 'store' or a brand name, sort?: 'unit_price', max_package?: {amount, unit} or '32 oz', min_package?, in_stock?: true}. Omitted = neutral ranking") }
                    prop("per_food", "integer", "Candidates per food (default 3, max 8)")
                    prop("max_foods", "integer", "Most foods to search in this call (default 15, max 40)")
                    prop("one_per_family", "boolean", "When choosing foods automatically: only the buyable member of each family (default false)")
                    prop("from", "string", "With automatic food choice: count only recipes planned from this date (yyyy-MM-dd)"); prop("to", "string", "... to this date")
                    prop("rank", "string", "With automatic food choice: plan (default) or library")
                    prop("routed_only", "boolean", "With automatic food choice: only foods routed to the store")
                    prop("apply", "boolean", "Map the first mappable candidate of each food as one change set (needs prefer; default false = dry run)")
                    prop("units", "string", "us (default) or metric: the units used in size and unit price text")
                    prop("fetch_image", "boolean", "With apply: set false to skip fetching pictures (default true)")
                },
                needsFoods = true,
            ) { a ->
                val storeId = a.strOrNull("store") ?: a.strOrNull("store_id") ?: io.github.wellnoted.batchwise.core.cart.CartRouting.primarySearchStore(service.snapshot.data.household)
                val rule = preferRule(a.obj("prefer"))
                val apply = a.bool("apply") == true
                if (apply && rule.isNeutral) throw ToolInputException("apply needs a prefer rule from the user; without one, review the candidates and call map_products")
                if (apply && !p.can(Domain.LISTS, Access.PROPOSE)) throw ToolInputException("this token cannot change the shopping setup; leave apply off and pass ready_items to map_products")
                val maxFoods = (a.int("max_foods") ?: 15).coerceIn(1, 40)
                val perFood = (a.int("per_food") ?: 3).coerceIn(1, 8)
                val notes = mutableListOf<String>()
                val explicit = a.strings("food_ids")
                val ids = if (explicit.isNotEmpty()) explicit else try {
                    val rank = a.strOrNull("rank")?.lowercase() ?: if (a.strOrNull("from") != null) "library" else "plan"
                    val routedOnly = a.bool("routed_only") == true
                    val picked = if (a.bool("one_per_family") == true) {
                        val families = service.unmappedFamilies(a.strOrNull("from"), a.strOrNull("to"), 1000, storeId, rank, routedOnly)
                        families.filter { it.buyableFoodId == null }.takeIf { it.isNotEmpty() }?.let { skipped ->
                            notes += "${skipped.size} families have only cooked or scanned-brand members and were left out: ${skipped.take(10).joinToString { it.family }}"
                        }
                        families.mapNotNull { it.buyableFoodId }
                    } else service.unmappedFoods(a.strOrNull("from"), a.strOrNull("to"), 1000, storeId, rank, routedOnly).map { it.foodId }
                    if (picked.size > maxFoods) notes += "${picked.size - maxFoods} more unmapped foods are not in this call; run it again after mapping these"
                    picked.take(maxFoods)
                } catch (e: IllegalArgumentException) {
                    throw ToolInputException(e.message ?: "bad arguments")
                }
                val system = if (a.strOrNull("units")?.lowercase() == "metric") UnitSystem.METRIC else UnitSystem.US
                val today = service.today()
                val results = service.suggestProducts(ids, storeId, rule, perFood, maxFoods)
                fun mapItem(foodId: String, c: RankedProduct) = c.quote.packageQuantity?.takeIf { c.quote.sku.isNotBlank() }?.let { q ->
                    buildJsonObject {
                        put("food_id", foodId); put("store_id", storeId); put("product", c.quote.sku); put("name", c.quote.name)
                        put("package_amount", q.amount); put("package_unit", q.unit.name)
                        c.quote.priceCents?.let { put("price_cents", it) }
                        c.quote.imageUrl?.let { put("image_url", it) }
                    }
                }
                val chosen = results.mapNotNull { r -> r.candidates.firstOrNull { mapItem(r.foodId, it) != null }?.let { r.foodId to it } }
                val applied = if (apply && chosen.isNotEmpty()) {
                    val products = chosen.map { (foodId, c) ->
                        Product(foodId, storeId, c.quote.name, c.quote.packageQuantity!!, sku = c.quote.sku, priceCents = c.quote.priceCents, imageUrl = c.quote.imageUrl?.takeIf { it.startsWith("https://") })
                    }
                    mapWithPictures("Map ${products.size} foods to $storeId products", products, a.bool("fetch_image") != false)
                } else null
                buildJsonObject {
                    put("store", storeId)
                    putJsonObject("rule") {
                        put("neutral", rule.isNeutral)
                        put("note", if (rule.isNeutral) "no selection rule: search relevance, out-of-stock moved down" else "the caller's rule, not a household default")
                    }
                    put("searched", results.count { it.status != "not_searched" })
                    put("partial", results.any { it.status == "error" || it.status == "not_searched" })
                    putJsonArray("notes") { notes.forEach { add(JsonPrimitive(it)) } }
                    putJsonArray("results") {
                        results.forEach { r ->
                            addJsonObject {
                                put("food_id", r.foodId); put("name", r.name); put("query", r.query); put("status", r.status)
                                r.message?.let { put("message", it) }
                                putJsonArray("candidates") {
                                    r.candidates.forEachIndexed { i, c ->
                                        add(buildJsonObject {
                                            put("rank", i + 1)
                                            ProductSearchView.productJson(ProductCandidate(c.quote, today, "live"), system, today).forEach { (k, v) -> put(k, v) }
                                            putJsonArray("why") { c.reasons.forEach { add(JsonPrimitive(it)) } }
                                            val item = mapItem(r.foodId, c)
                                            if (item != null) put("map_item", item) else put("map_item_note", "no recognised size or sku, so it can't be mapped from here")
                                        })
                                    }
                                }
                            }
                        }
                    }
                    putJsonArray("ready_items") { chosen.forEach { (f, c) -> mapItem(f, c)?.let { add(it) } } }
                    if (apply) put("applied", applied ?: buildJsonObject { put("status", "nothing to map") }) else put("dry_run", true)
                }
            },
            ToolDef(
                "list_stores", "The household's stores, the default store, and which foods are always bought at each. 'home' holds things the household grows or always has.",
                Domain.LISTS, Access.READ, readOnly = true, schema = {},
            ) {
                val h = service.snapshot.data.household
                val catalog = service.catalog()
                val foods = h.foodsByStore()
                buildJsonObject {
                    put("default_store_id", h.routing.defaultStoreId)
                    putJsonArray("stores") {
                        (h.knownStores().map { it.id to it.name } + (ShoppingListBuilder.HOME_STORE to "From home")).forEach { (id, name) ->
                            addJsonObject {
                                put("store_id", id); put("name", name)
                                putJsonArray("foods") {
                                    foods[id].orEmpty().forEach { f -> addJsonObject { put("food_id", f); put("name", catalog.food(f)?.name ?: f) } }
                                }
                            }
                        }
                    }
                }
            },
            ToolDef(
                "add_store", "Add a store the household shops at, e.g. 'H Mart' or 'Costco', or rename one. Returns its store_id for route_food and map_product. Only when the user asks.",
                Domain.LISTS, Access.PROPOSE, readOnly = false,
                schema = { prop("name", "string", "Store name"); prop("store_id", "string", "To rename an existing store: its id") },
                required = listOf("name"),
            ) { a ->
                val name = a.str("name").trim()
                val id = a.strOrNull("store_id") ?: Store.idFor(name)
                require(id != ShoppingListBuilder.HOME_STORE) { "'home' is built in" }
                val h = service.snapshot.data.household
                val existing = h.stores.firstOrNull { it.id == id }
                val result = if (existing?.name == name) null
                else service.submit(p, if (existing == null) "Add store $name" else "Rename store ${existing.name} to $name", listOf(Change.UpsertStore(Store(id, name, existing?.cartProviderId))))
                buildJsonObject {
                    put("store_id", id); put("name", name)
                    result?.let { put("result", ApiJson.encodeToJsonElement(SubmitResult.serializer(), it)) } ?: put("status", "unchanged")
                }
            },
            ToolDef(
                "route_food",
                "Always buy a food at a particular store (store_id from list_stores or add_store), or 'home' to never buy it. Omit store_id (or pass 'none') to go back to the default store.",
                Domain.LISTS, Access.PROPOSE, readOnly = false,
                schema = { prop("food_id", "string", "Food id"); prop("store_id", "string", "Store id, 'home', or omit for the default store") },
                required = listOf("food_id"),
            ) { a ->
                val foodId = a.str("food_id")
                val h = service.snapshot.data.household
                val store = a.strOrNull("store_id")?.takeUnless { it == "none" || it == h.routing.defaultStoreId }
                if (store != null && store != ShoppingListBuilder.HOME_STORE && h.knownStores().none { it.id == store }) {
                    throw ToolInputException("no store '$store'; list_stores shows the household's stores, and add_store adds one if the user asks")
                }
                submit(if (store == null) "Buy $foodId at the default store" else "Buy $foodId at $store", Change.RouteFood(foodId, store))
            },
            ToolDef(
                "rate_substitution", "Record how a substitution worked out, so future suggestions improve.",
                Domain.RECIPES, Access.PROPOSE, readOnly = false,
                schema = {
                    prop("substitution_id", "string", "Substitution id")
                    prop("rating", "string", "worked, meh or failed")
                    prop("recipe_id", "string", "Recipe it was used in")
                    prop("note", "string", "What happened")
                },
                required = listOf("substitution_id", "rating"),
            ) { a ->
                val fb = SubstitutionFeedback(
                    a.str("substitution_id"), SubstitutionRating.valueOf(a.str("rating").uppercase()),
                    a.strOrNull("recipe_id"), by = "agent:${p.name}", note = a.strOrNull("note"),
                )
                submit("Rate substitution", Change.AddSubstitutionFeedback(fb))
            },
            ToolDef(
                "list_my_proposals", "Status of changes this agent proposed (pending, approved or rejected).",
                null, Access.NONE, readOnly = true, schema = {},
            ) {
                buildJsonArray {
                    service.store.proposals.filter { it.actorId == p.id }.takeLast(50).forEach { pr ->
                        addJsonObject { put("id", pr.id); put("summary", pr.summary); put("status", pr.status.name.lowercase()); put("createdAt", pr.createdAt) }
                    }
                }
            },
        )
    }

    private fun JsonObjectBuilder.productSchema() {
        prop("food_id", "string", "Food id (from a recipe ingredient's foodId)")
        prop("store_id", "string", "Store id (default walmart): walmart, kroger, or another store. A food can be mapped at several stores. 'home' means always on hand, never bought")
        prop("product", "string", "A walmart.com product URL or item id; for store_id kroger the product's UPC (the sku from search_products) or a kroger.com product link; or another store's SKU. Not needed for 'home'")
        prop("name", "string", "Product name as sold")
        prop("package_amount", "number", "Package size amount, e.g. 2.5")
        prop("package_unit", "string", "Package size unit, e.g. LB, OZ, FL_OZ, G, ITEM")
        prop("price_cents", "integer", "Shelf price in cents, e.g. from search_products")
        prop("image_url", "string", "The product's imageUrl from search_products. Kept on the product, and fetched once as the food's picture unless the food already has one")
        prop("fetch_image", "boolean", "Set false to keep image_url as a reference without fetching a picture (default true)")
    }

    /** The caller's suggest_products rule. Absent or empty = neutral. */
    private fun preferRule(o: JsonObject?): ProductRule {
        if (o == null) return ProductRule()
        fun size(k: String): Quantity? {
            val v = o[k] ?: return null
            if (v is JsonPrimitive) return io.github.wellnoted.batchwise.core.cart.PackageSize.parse(v.contentOrNull) ?: throw ToolInputException("$k: couldn't read a size from '${v.contentOrNull}' (try '32 oz')")
            val obj = v as? JsonObject ?: throw ToolInputException("$k is {amount, unit} or text like '32 oz'")
            val u = (obj["unit"] as? JsonPrimitive)?.contentOrNull ?: throw ToolInputException("$k.unit is required")
            val unit = MeasureUnit.parse(u) ?: runCatching { MeasureUnit.valueOf(u.uppercase()) }.getOrNull() ?: throw ToolInputException("$k: unknown unit '$u'")
            val amount = (obj["amount"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 } ?: throw ToolInputException("$k.amount must be a positive number")
            return Quantity(amount, unit)
        }
        (o.keys - setOf("brand", "sort", "max_package", "min_package", "in_stock")).firstOrNull()
            ?.let { throw ToolInputException("unknown prefer field '$it'; use brand, sort, max_package, min_package or in_stock") }
        val sort = (o["sort"] as? JsonPrimitive)?.contentOrNull?.lowercase()
        if (sort != null && sort != "unit_price" && sort != "relevance") throw ToolInputException("prefer.sort is unit_price or relevance")
        return ProductRule(
            brand = (o["brand"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && !it.equals("any", true) },
            sort = sort?.takeIf { it == "unit_price" },
            maxPackage = size("max_package"), minPackage = size("min_package"),
            inStock = (o["in_stock"] as? JsonPrimitive)?.booleanOrNull == true,
        )
    }

    private fun productFrom(a: Args): Product {
        val store = a.strOrNull("store_id") ?: "walmart"
        val foodId = a.str("food_id")
        if (store == ShoppingListBuilder.HOME_STORE) {
            return Product(foodId, store, a.strOrNull("name") ?: "Always on hand", Quantity(1.0, MeasureUnit.ITEM))
        }
        val raw = a.str("product")
        val sku = when (store) {
            "walmart" -> WalmartLinkCart.itemIdFrom(raw) ?: throw ToolInputException("couldn't find a Walmart item id in '$raw'")
            "kroger" -> io.github.wellnoted.batchwise.core.cart.KrogerApi.upcFrom(raw) ?: throw ToolInputException("couldn't find a Kroger UPC in '$raw' (use the sku from search_products)")
            else -> raw
        }
        val unit = a.str("package_unit").let { MeasureUnit.parse(it) ?: runCatching { MeasureUnit.valueOf(it.uppercase()) }.getOrNull() }
            ?: throw ToolInputException("unknown package_unit '${a.str("package_unit")}'")
        val amount = a.num("package_amount")?.takeIf { it > 0 } ?: throw ToolInputException("package_amount must be a positive number")
        val price = a.num("price_cents")?.let { require(it >= 0) { "price_cents must not be negative" }; it.roundToLong() }
        return Product(foodId, store, a.str("name"), Quantity(amount, unit), sku = sku, priceCents = price, imageUrl = a.strOrNull("image_url")?.takeIf { it.startsWith("https://") })
    }

    private fun encodeResult(r: SubmitResult) = ApiJson.encodeToJsonElement(SubmitResult.serializer(), r)

    private fun <T> decode(serializer: kotlinx.serialization.KSerializer<T>, a: Args, tool: String): T =
        runCatching { ApiJson.decodeFromJsonElement(serializer, a.all) }.getOrElse { throw ToolInputException("bad $tool arguments: ${it.message?.take(200)}") }

    private fun unit(s: String): MeasureUnit = MeasureUnit.parse(s) ?: throw ToolInputException("unknown unit '$s'")

    private fun level(s: String): StockLevel = runCatching { parseLevel(s) }.getOrElse { throw ToolInputException(it.message ?: "bad level") }

    private fun location(s: String): StorageLocation = runCatching { parseLocation(s) }.getOrElse { throw ToolInputException(it.message ?: "bad location") }

    private fun decodeRecipe(o: JsonObject): Recipe =
        runCatching { ApiJson.decodeFromJsonElement(Recipe.serializer(), o) }
            .getOrElse { throw ToolInputException("recipe is not valid BatchWise JSON: ${it.message?.take(300)}") }

    private fun Double.round(): Double = kotlin.math.round(this * 10) / 10
}
