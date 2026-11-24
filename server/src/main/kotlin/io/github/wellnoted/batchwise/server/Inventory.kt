package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.state.inScope
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageArea
import io.github.wellnoted.batchwise.core.household.StorageAreas
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.inventory.BarcodeProduct
import io.github.wellnoted.batchwise.core.inventory.BatchShare
import io.github.wellnoted.batchwise.core.inventory.Containers
import io.github.wellnoted.batchwise.core.inventory.DrinkProducts
import io.github.wellnoted.batchwise.core.inventory.CheckQuestion
import io.github.wellnoted.batchwise.core.inventory.Cookability
import io.github.wellnoted.batchwise.core.inventory.Cookable
import io.github.wellnoted.batchwise.core.inventory.CookPlan
import io.github.wellnoted.batchwise.core.inventory.Cooking
import io.github.wellnoted.batchwise.core.inventory.InventoryCheck
import io.github.wellnoted.batchwise.core.inventory.InventoryMatching
import io.github.wellnoted.batchwise.core.inventory.InventoryStock
import io.github.wellnoted.batchwise.core.inventory.Leftovers
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.inventory.Purchases
import io.github.wellnoted.batchwise.core.inventory.ShelfLife
import io.github.wellnoted.batchwise.core.inventory.ThawPlan
import io.github.wellnoted.batchwise.core.inventory.ThawSchedule
import io.github.wellnoted.batchwise.core.inventory.UsedLine
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.matching.MatchSource
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Domain
import io.github.wellnoted.batchwise.core.state.InventoryImages
import io.github.wellnoted.batchwise.core.inventory.CategoryList
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Access
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.foods.CompositeCatalog
import io.github.wellnoted.batchwise.server.web.ApiJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

// The inventory as the server offers it to agents and clients. The rules live
// in core (core/inventory); this file looks things up, checks them and submits.

/** Items within this many days of their use-by are "soon". */
const val SOON_DAYS = 3

/** An item's use-by and how it was worked out, worked out fresh on every read. */
@Serializable
data class ItemStatus(
    val useBy: String?,
    val daysLeft: Int?,
    /** False only for a date a person gave or that was printed on the pack. */
    val estimated: Boolean,
    /** "given", "estimate", "opened", where it's kept ("fridge", "freezer", "pantry"), "keeps" (it doesn't spoil: no date), or "unknown". */
    val basis: String,
    /** The kind of food its keeping time comes from, e.g. "leafy greens". */
    val kind: String,
    /** "past", "soon" (within [SOON_DAYS]), "ok", "unknown", or "in_progress" for a batch still being made (see process). */
    val freshness: String,
    val hint: String? = null,
    val foodName: String? = null,
    /** For leftovers, the recipe's title. */
    val recipeTitle: String? = null,
    /** It would keep longer frozen, freezing suits it, and it's not frozen yet. */
    val canFreeze: Boolean = false,
)

private fun freshness(daysLeft: Int?) = when {
    daysLeft == null -> "unknown"
    daysLeft < 0 -> "past"
    daysLeft <= SOON_DAYS -> "soon"
    else -> "ok"
}

fun BatchWiseService.inventoryItem(id: String, s: Snapshot = snapshot): InventoryItem =
    s.data.inventory.firstOrNull { it.id == id } ?: throw NotFoundException("inventory item $id; get_inventory lists the ids")

fun BatchWiseService.newInventoryId() = "inv-" + UUID.randomUUID().toString().take(8)

fun BatchWiseService.itemStatus(item: InventoryItem, s: Snapshot = snapshot, today: IsoDate = today()): ItemStatus {
    val catalog = catalog(s)
    val food = InventoryStock.foodIdOf(item, s.data.ingredientMatches)?.let(catalog::food)
    val recipe = item.recipeId?.let { id -> s.library.recipes.firstOrNull { it.id == id } }
    val u = ShelfLife.useBy(item, food, recipe)
    val days = u.daysLeft(today)
    // Only where freezing is a good idea: not eggs in shell, flour, sour cream, raw mushrooms and the like.
    val freezes = item.location != StorageLocation.FREEZER && u.category.freezesWell && ShelfLife.keepDays(u.category, food, recipe).freezer != null &&
        (recipe == null || recipe.storage.freezable)
    return ItemStatus(
        u.date, days, u.estimated, u.basis, u.category.label, if (item.inProgress) "in_progress" else if (u.basis == "keeps") "ok" else freshness(days), u.hint, food?.name, recipe?.title,
        freezes && !item.processActive,
    )
}

/**
 * A person's portion as a share of a cooked batch (see core [BatchShare]):
 * [text] is what to say ("about 35% of the batch: take about 310 g").
 */
@Serializable
data class BatchShareView(
    /** The leftover item it comes out of. */
    val itemId: String? = null,
    val percent: Int,
    /** Grams to take, when the batch has a weight; null otherwise. */
    val grams: Double? = null,
    /** The batch weight is an estimate, so [grams] is rougher. */
    val estimated: Boolean = false,
    /** It's all that's left of the container. */
    val rest: Boolean = false,
    /** In a single container: what's still in it. */
    val leftPercent: Int? = null,
    val leftGrams: Double? = null,
    val text: String,
)

fun BatchShare.view(itemId: String?) = BatchShareView(itemId, percent, grams, estimated, rest, leftPercent, leftGrams, text())

/** One planned portion that will come out of an item, with its share. */
@Serializable
data class PlannedShare(val entryId: String, val date: String, val occasion: String, val personId: String, val share: BatchShareView)

/**
 * The shares of the planned, uneaten meals from [today] on that come out of [item]'s batch, soonest first,
 * each as the person's solved portion (balanced when calorie balancing is on) over the batch.
 */
fun BatchWiseService.plannedShares(item: InventoryItem, s: Snapshot = snapshot, today: IsoDate = today()): List<PlannedShare> {
    if (item.batch == null) return emptyList()
    val recipeId = item.recipeId ?: return emptyList()
    val ate = s.data.eaten.map { it.entryId to it.personId }.toSet()
    val catalog = catalog(s)
    val calc = plateCalculator(s)
    return s.data.plan.filter { it.date >= today && (it.source as? MealSource.FromRecipe)?.recipeId == recipeId }.sortedBy { it.date }.flatMap { e ->
        val ep = runCatching { calc.portions(e) }.getOrNull() ?: return@flatMap emptyList()
        e.attendees.mapNotNull { a ->
            if ((e.id to a.personId) in ate) return@mapNotNull null
            if (BatchShare.itemFor(e, a.personId, s.data.inventory)?.id != item.id) return@mapNotNull null
            BatchShare.of(ep, a.personId, item, catalog)?.let { PlannedShare(e.id, e.date, e.occasionId, a.personId, it.view(item.id)) }
        }
    }
}

/**
 * `hasPhoto`, and when there is one `photoSha256`, `photoUrl` (GET it with the household token) and `photoScope`
 * ("item" for its own picture, "food" for the one every container of that food shares).
 */
internal fun photoFields(item: InventoryItem, s: Snapshot): Map<String, JsonElement> {
    val sha = InventoryImages.hashFor(s.data.inventoryImages, item) ?: return mapOf("hasPhoto" to JsonPrimitive(false))
    return mapOf(
        "hasPhoto" to JsonPrimitive(true), "photoSha256" to JsonPrimitive(sha), "photoUrl" to JsonPrimitive("/api/images/$sha"),
        "photoScope" to JsonPrimitive(InventoryImages.scopeFor(s.data.inventoryImages, item)),
    )
}

/**
 * `category` (an id: a built-in StoreCategory name or a household-made `cat-...`), `categoryLabel`, `categoryEmoji` and
 * `categorySource` ("override", "food", "kind", "name" or "default": which rule decided it, see StoreCategories).
 */
internal fun BatchWiseService.categoryFields(item: InventoryItem, s: Snapshot): Map<String, JsonElement> {
    val r = classifyItem(item, s)
    val def = CategoryList.display(s, r)
    return mapOf(
        "category" to JsonPrimitive(r.id), "categoryLabel" to JsonPrimitive(def.name), "categoryEmoji" to JsonPrimitive(def.emoji),
        "categorySource" to JsonPrimitive(r.source),
    )
}

/** The item's own fields plus its [ItemStatus], flat, the way agents read it best. A cooked batch also carries `batchLeft` and `plannedShares`. */
fun BatchWiseService.itemJson(item: InventoryItem, s: Snapshot = snapshot, today: IsoDate = today()): JsonObject {
    val area = StorageAreas.areaOf(s.data.household, item)
    // The item's own fields, with its area spelled out (an item with no area of its own sits in its type's default one).
    val fields = JsonObject(
        ApiJson.encodeToJsonElement(InventoryItem.serializer(), item).jsonObject + ("areaId" to JsonPrimitive(area.id)) +
            ("area" to buildJsonObject { put("id", area.id); put("name", area.name) }),
    )
    val status = ApiJson.encodeToJsonElement(ItemStatus.serializer(), itemStatus(item, s, today)).jsonObject +
        photoFields(item, s) + categoryFields(item, s)
    // Portions stored together: `together` lists them (whose, grams); these add what's in the container now.
    val together = buildMap<String, JsonElement> {
        if (item.together == null) return@buildMap
        Containers.totalGrams(item)?.let { put("containerGrams", JsonPrimitive(BatchShare.roundGrams(it))) }
        val shares = Containers.shares(item)
        if (shares.isNotEmpty()) put("containerShares", JsonArray(shares.map { sh ->
            buildJsonObject {
                put("personId", sh.personId?.let { JsonPrimitive(it) } ?: JsonNull)
                put("portions", sh.portions); put("percent", sh.percent)
                sh.grams?.let { put("grams", it) }
            }
        }))
    }
    val batch = item.batch ?: return JsonObject(fields + status + together)
    val extra = buildMap<String, JsonElement> {
        putAll(together)
        if (batch.single) {
            val left = (item.quantity?.amount ?: 1.0).coerceIn(0.0, 1.0)
            put("batchLeftPercent", JsonPrimitive(BatchShare.roundPercent(left)))
            batch.grams?.let { put("batchLeftGrams", JsonPrimitive(BatchShare.roundGrams(it * left))) }
        }
        val planned = plannedShares(item, s, today)
        if (planned.isNotEmpty()) put("plannedShares", ApiJson.encodeToJsonElement(ListSerializer(PlannedShare.serializer()), planned))
    }
    return JsonObject(fields + status + extra)
}

/**
 * Records a weight against a cooked batch: [totalGrams] the whole batch as cooked, [leftGrams] what's in the
 * container now (a single container's share left follows from it). [estimated] says it was guessed, not weighed.
 */
suspend fun BatchWiseService.weighBatch(p: Principal, id: String, totalGrams: Double?, leftGrams: Double?, estimated: Boolean): SubmitResult {
    val item = inventoryItem(id)
    val changes = BatchShare.weighed(item, totalGrams, leftGrams, estimated)
    return submit(p, "Weigh ${item.name}", changes)
}

/**
 * Inventory with use-by estimates, soonest first. [withinDays] keeps what
 * should be used within that many days (or is past it); out-of-stock items
 * are left out unless [includeOut].
 */
fun BatchWiseService.inventoryView(
    location: StorageLocation? = null, withinDays: Int? = null, includeOut: Boolean = true, area: String? = null,
): List<JsonObject> {
    val s = snapshot
    val today = today()
    val areas = StorageAreas.list(s.data.household)
    val only = area?.let { resolveArea(it, s) }
    return s.data.inventory
        .filter { location == null || it.location == location }
        .filter { only == null || StorageAreas.areaOf(areas, it).id == only.id }
        .filter { includeOut && withinDays == null || it.level != StockLevel.OUT }
        .map { it to itemStatus(it, s, today) }
        .filter { (_, st) -> withinDays == null || st.daysLeft != null && st.daysLeft <= withinDays }
        .sortedWith(compareBy<Pair<InventoryItem, ItemStatus>, Int?>(nullsLast()) { it.second.daysLeft }.thenBy { it.first.name.lowercase() })
        .map { (item, _) -> itemJson(item, s, today) }
}

// ---- Edits: each a targeted change, so a proposal approved later only touches what it says ----

suspend fun BatchWiseService.adjustInventory(p: Principal, by: List<Pair<String, Double>>): SubmitResult {
    require(by.isNotEmpty()) { "nothing to adjust" }
    val changes = by.map { (id, n) ->
        val item = inventoryItem(id)
        require(n != 0.0) { "by must not be 0 for ${item.name}" }
        require(item.quantity != null || n > 0) { "${item.name} isn't counted: give it a count with update_inventory, or set its level (opened, low, out)" }
        Change.AdjustInventory(id, n, item.name)
    }
    return submit(p, if (changes.size == 1) changes[0].describe() else "Adjust ${changes.size} inventory items", changes)
}

suspend fun BatchWiseService.setInventoryLevels(p: Principal, levels: List<Pair<String, StockLevel>>): SubmitResult {
    require(levels.isNotEmpty()) { "no levels given" }
    val on = today()
    val changes = levels.map { (id, level) -> Change.SetInventoryLevel(id, level, on, inventoryItem(id).name) }
    return submit(p, if (changes.size == 1) changes[0].describe() else "Update ${changes.size} inventory levels", changes)
}

/**
 * Moves an item, or [count] of its units, to [to]. Units moved into a place
 * that already holds the same thing (same food or leftover batch, counted the
 * same way) join it.
 */
suspend fun BatchWiseService.moveInventory(p: Principal, id: String, to: StorageLocation?, count: Double? = null, area: String? = null): SubmitResult {
    val s = snapshot
    val item = inventoryItem(id, s)
    val areas = StorageAreas.list(s.data.household)
    // Where it goes: the named area (whose type says fridge, freezer…), or the only area of the location asked for.
    val target = when {
        area != null -> resolveArea(area, s).also { a -> require(to == null || a.type == to) { "${a.name} is a ${a.type.name.lowercase()} area, not a ${to!!.name.lowercase()} one" } }
        to != null -> areaFor(to, null, s)
        else -> throw IllegalArgumentException("say where it goes: to (fridge, freezer, pantry, other) or area")
    }
    val to = target.type
    val here = StorageAreas.areaOf(areas, item)
    val amount = item.quantity?.amount
    val partial = count != null && amount != null && count < amount - 1e-9
    if (count != null) {
        require(count > 0) { "count must be positive" }
        require(amount != null) { "${item.name} isn't counted, so it moves as a whole: leave count out" }
        require(count <= amount + 1e-9) { "there ${if (amount == 1.0) "is" else "are"} only ${InventoryStock.fmt(amount)} of ${item.name}" }
    }
    require(partial || here.id != target.id) { "${item.name} is already in " + if (target.id == StorageAreas.defaultId(to)) "the ${to.name.lowercase()}" else target.name }
    val newId = if (!partial) null else {
        val same = s.data.inventory.firstOrNull { other ->
            other.id != item.id && other.location == to && StorageAreas.areaOf(areas, other).id == target.id && other.quantity?.unit == item.quantity?.unit &&
                (item.isLeftover && other.recipeId == item.recipeId && other.personId == item.personId ||
                    !item.isLeftover && !other.isLeftover && other.foodId != null && other.foodId == item.foodId)
        }
        val place = if (target.id == StorageAreas.defaultId(to)) to.name.lowercase() else target.id.removePrefix("area-")
        same?.id ?: generateSequence(1) { it + 1 }.map { n -> "${item.id}-$place" + if (n == 1) "" else "-$n" }
            .first { candidate -> s.data.inventory.none { it.id == candidate } }
    }
    val change = Change.MoveInventory(id, to, today(), count?.takeIf { partial }, newId, item.name, area = target.id)
    return submit(p, change.describe(), listOf(change))
}

suspend fun BatchWiseService.setUseBy(p: Principal, id: String, date: IsoDate?, estimated: Boolean): SubmitResult {
    date?.let(::requireIsoDate)
    val item = inventoryItem(id)
    val change = Change.SetInventoryExpiry(id, date, estimated, item.name)
    return submit(p, change.describe(), listOf(change))
}

suspend fun BatchWiseService.markChecked(p: Principal, ids: List<String>): SubmitResult {
    require(ids.isNotEmpty()) { "no items given" }
    val items = ids.distinct().map { inventoryItem(it) }
    val change = Change.MarkInventoryChecked(items.map { it.id }, today(), items.map { it.name })
    return submit(p, change.describe(), listOf(change))
}

/**
 * Saves whole items (update_inventory, PUT /api/inventory/{id}) and removes
 * others. New items are dated today, items without a food get one when the
 * name has a remembered or confident match, and food ids must exist.
 */
suspend fun BatchWiseService.saveInventoryItems(p: Principal, items: List<InventoryItem>, removeIds: List<String> = emptyList()): SubmitResult {
    val s = snapshot
    val catalog = catalog(s)
    val matcher = matcher(s)
    val today = today()
    val existing = s.data.inventory.associateBy { it.id }
    val upserts = items.map { raw ->
        require(raw.name.isNotBlank()) { "every item needs a name" }
        listOfNotNull(raw.expires, raw.added, raw.opened, raw.storedOn, raw.checked).forEach(::requireIsoDate)
        raw.foodId?.let { require(catalog.food(it) != null) { "no food '$it' for '${raw.name}'; search_foods or add_food first" } }
        raw.areaId?.let { ref ->
            val a = resolveArea(ref, s)
            require(a.type == raw.location) { "${a.name} is a ${a.type.name.lowercase()} area, but '${raw.name}' is set to ${raw.location.name.lowercase()}" }
        }
        val dated = if (raw.id !in existing && raw.added == null) raw.copy(added = today) else raw
        Change.UpsertInventoryItem(InventoryMatching.linked(dated.copy(name = dated.name.trim()), matcher))
    }
    val removals = removeIds.distinct().map { id -> inventoryItem(id, s); Change.DeleteInventoryItem(id) }
    // A whole item saved without its process (an older client) keeps it: processes change through their own changes.
    val all = keepProcesses(upserts, s) + removals
    require(all.isNotEmpty()) { "nothing to update" }
    val summary = when {
        removals.isEmpty() && upserts.size == 1 -> "Inventory: ${upserts[0].item.name}"
        upserts.isEmpty() && removals.size == 1 -> "Remove ${existing[removals[0].id]?.name ?: removals[0].id} from the inventory"
        else -> "Update inventory (${all.size} changes)"
    }
    return submit(p, summary, all)
}

/** What [addPurchases] put away. */
@Serializable
data class PurchaseResult(
    /** Items as they are after the purchase, joined or new. */
    val items: List<InventoryItem>,
    /** Household foods made from barcode lookups. */
    val newFoods: List<String>,
    val notes: List<String>,
    val result: SubmitResult,
)

/**
 * Puts purchases away as one change ("I just bought…", a scanned barcode, a
 * shopping trip). A barcode finds the household food made for it before, or
 * looks the product up and makes one; names get a food when they have a
 * remembered or confident match. See core [Purchases] for joining and dates.
 */
suspend fun BatchWiseService.addPurchases(p: Principal, purchases: List<Purchase>): PurchaseResult {
    require(purchases.isNotEmpty()) { "no purchases given" }
    val s = snapshot
    val today = today()
    val matcher = matcher(s)
    val notes = mutableListOf<String>()
    val newFoods = linkedMapOf<String, Food>()
    // Beer, wine and spirits also become known drinks (a one-serving drink recipe), never counted as drunk.
    val newDrinks = linkedMapOf<String, DrinkProducts.Made>()
    val resolved = purchases.map { raw ->
        var pur = raw
        pur.barcode?.let { code ->
            require(io.github.wellnoted.batchwise.core.inventory.OpenFoodFacts.isBarcode(code)) { "'$code' isn't a barcode (8 to 14 digits)" }
            val known = (s.library.foods + newFoods.values).firstOrNull { it.source?.barcode == code }
            val product = if (known == null && pur.foodId == null) runCatching { products?.lookup(code) }.getOrElse {
                notes += "Couldn't look up $code: ${it.message}"; null
            } else null
            val food = known ?: product?.let { pr ->
                newFoods[code] ?: run {
                    val base = newFoodId(pr.displayName)
                    val id = generateSequence(1) { it + 1 }.map { n -> if (n == 1) base else "$base-$n" }.first { c -> newFoods.values.none { it.id == c } }
                    val plain = pr.toFood(id)
                    val made = DrinkProducts.make(pr, plain)
                    if (made != null) {
                        newDrinks[code] = made
                        notes += "Added ${DrinkProducts.describe(made)} to the known drinks"
                    }
                    // Wine has no food of its own: it links to the shared one for its colour.
                    (if (made != null) made.food else plain)?.also { newFoods[code] = it }
                }
            }
            // Named once by a person: the item already in the house remembers its barcode.
            val before = if (known == null && product == null) s.data.inventory.firstOrNull { it.barcode == code } else null
            if (known == null && product == null && before == null && pur.foodId == null) notes += "No product found for $code" + if (products == null) " (barcode lookups are off)" else ""
            pur = pur.copy(
                name = pur.name.ifBlank { product?.displayName ?: known?.name ?: before?.name ?: "" },
                foodId = pur.foodId ?: food?.id ?: newDrinks[code]?.linkFoodId ?: before?.foodId,
                unitSize = pur.unitSize ?: product?.unitSize ?: before?.unitSize,
                quantity = pur.quantity ?: product?.packCount?.takeIf { it > 1 }?.let { Quantity(it.toDouble(), MeasureUnit.ITEM) },
            )
        }
        require(pur.name.isNotBlank()) { "every purchase needs a name (or a barcode that's found)" }
        if (pur.foodId == null) pur = pur.copy(foodId = matcher.match(pur.name).foodId?.takeIf { it != IngredientMatcher.NOT_FOOD })
        pur.foodId?.let { id -> require(newFoods.values.any { it.id == id } || catalog(s).food(id) != null) { "no food '$id' for '${pur.name}'" } }
        pur.expires?.let(::requireIsoDate)
        pur
    }
    val catalog = CompositeCatalog(listOf(MapFoodCatalog(newFoods.values), catalog(s)))
    val changes = newFoods.values.map { Change.UpsertFood(it) } + newDrinks.values.map { it.recipe }.distinctBy { it.id }.filter { r -> s.library.recipes.none { it.id == r.id } }.map { Change.UpsertRecipe(it) } +
        Purchases.changes(resolved, s.data.inventory, catalog, today, { newInventoryId() }, s.data.ingredientMatches, StorageAreas.list(s.data.household))
    val after = changes.fold(s) { acc, c -> c.apply(acc) }
    val touched = changes.mapNotNull {
        when (it) {
            is Change.UpsertInventoryItem -> it.item.id
            is Change.AdjustInventory -> it.id
            is Change.SetInventoryLevel -> it.id
            else -> null
        }
    }.distinct()
    val summary = if (resolved.size == 1) "Bought ${resolved[0].name}" else "Bought ${resolved.size} things"
    val result = submit(p, summary, changes)
    return PurchaseResult(touched.mapNotNull { id -> after.data.inventory.firstOrNull { it.id == id } }, newFoods.values.map { it.id }, notes, result)
}

fun BatchWiseService.inventoryCheck(limit: Int = 8): List<CheckQuestion> {
    val s = snapshot
    val recipes = s.library.recipes.associateBy { it.id }
    return InventoryCheck.questions(s.data.inventory, catalog(s), recipes::get, today(), limit.coerceIn(1, 50))
}

/** Recipes cooked or eaten in the last [Cookability.RECENT_DAYS] days, for variety. */
fun BatchWiseService.recentRecipes(s: Snapshot = snapshot, today: IsoDate = today()): Set<String> {
    val from = IsoDates.plusDays(today, -Cookability.RECENT_DAYS)
    return s.data.plan.filter { e -> e.date in from..today && e.date < today || e.cookedOn.let { it != null && it >= from } }
        .mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.toSet()
}

/**
 * "What can I cook?": ready and almost-ready recipes, one per dish, best
 * first (see core [Cookability.rank]). With [people], only recipes everyone
 * can eat (diets and allergies), sized for that many servings.
 */
fun BatchWiseService.cookable(people: List<String> = emptyList(), servings: Double? = null, limit: Int = 20, includeNotReady: Boolean = false): List<Cookable> {
    val s = snapshot
    val catalog = catalog(s)
    val household = s.data.household
    people.forEach { id -> require(household.person(id) != null) { "no person '$id'; get_household lists the household" } }
    val rules = people.mapNotNull { household.person(it) }.flatMap { it.restrictions }.map { it.rule }
    val recipes = s.library.recipes.filter { r ->
        rules.isEmpty() || ResolvedRecipe.resolve(r, catalog).lines.none { l -> l.food?.let { f -> rules.any { !it.allows(f) } } == true }
    }
    val dishOf = RecipeGroups.of(recipes).flatMap { g -> g.members.map { it.id to g.canonical.id } }.toMap()
    val pantry = Cookability.Pantry(s.data.inventory, catalog, household, s.data.ingredientMatches, today())
    return Cookability.rank(recipes, pantry, recentRecipes(s), servings ?: people.size.takeIf { it > 0 }?.toDouble(), includeNotReady, limit = Int.MAX_VALUE)
        .distinctBy { dishOf[it.recipeId] ?: it.recipeId }
        .take(limit.coerceIn(1, 200))
}

@Serializable
data class ExpiringSoon(
    /** Items to use within the window, soonest first, with their status. */
    val items: List<JsonObject>,
    /** Recipes that use them, ready ones first. */
    val recipes: List<Cookable>,
    /** Things to do before they're lost, e.g. freezing. */
    val suggestions: List<String>,
)

/** What should be used within [days] days, recipes that use it, and what to freeze. */
fun BatchWiseService.expiringSoon(days: Int = 5, limit: Int = 10): ExpiringSoon {
    val s = snapshot
    val today = today()
    val soon = s.data.inventory.filter { it.level != StockLevel.OUT }.map { it to itemStatus(it, s, today) }
        .filter { (_, st) -> st.daysLeft != null && st.daysLeft <= days }
        .sortedBy { it.second.daysLeft }
    val ids = soon.map { it.first.id }.toSet()
    val recipes = if (ids.isEmpty()) emptyList()
    else cookable(limit = Int.MAX_VALUE, includeNotReady = true).filter { c -> c.uses.any { it.itemId in ids } && c.readiness != io.github.wellnoted.batchwise.core.inventory.Readiness.NOT_READY }.take(limit)
    val suggestions = soon.filter { (_, st) -> st.canFreeze && (st.daysLeft ?: 0) >= 0 }.map { (item, st) ->
        "Freeze the ${item.name.lowercase()} if it won't be used by ${st.useBy}."
    } + soon.filter { (_, st) -> (st.daysLeft ?: 0) < 0 }.map { (item, _) -> "Check the ${item.name.lowercase()}: it's past its use-by." }
    return ExpiringSoon(soon.map { (item, _) -> itemJson(item, s, today) }, recipes, suggestions)
}

/** The body of record_cooking and `POST /api/cook`. Give [entryIds], or [recipeIds] with [from]/[to], or one [recipeId]. */
@Serializable
data class CookBody(
    /** Planned meals cooked. */
    @SerialName("entry_ids") val entryIds: List<String> = emptyList(),
    /** Or: every uncooked planned meal of these recipes between [from] and [to], like prep_session. */
    @SerialName("recipe_ids") val recipeIds: List<String> = emptyList(),
    val from: String? = null,
    val to: String? = null,
    /** Or: a recipe cooked without a plan, [servings] of it. */
    @SerialName("recipe_id") val recipeId: String? = null,
    val servings: Double? = null,
    /** For an unplanned recipe: portions boxed for later. */
    val leftovers: Int = 0,
    @SerialName("leftover_location") val leftoverLocation: String? = null,
    /** A storage area (id or name) for the boxed leftovers whose type matches it; others go in their type's default area. */
    @SerialName("leftover_area") val leftoverArea: String? = null,
    /** When it was cooked (default today). */
    val date: String? = null,
    /** Recipe id → weight of the finished batch in grams, to size each container. */
    @SerialName("cooked_grams") val cookedGrams: Map<String, Double> = emptyMap(),
    /** Recipe ids boxed as one container to cut portions from (a lasagna, a pizza), instead of a container per portion. */
    @SerialName("whole_dish") val wholeDish: List<String> = emptyList(),
    /** Save it (default); false only previews. */
    val apply: Boolean = true,
)

@Serializable
data class CookResult(
    val used: List<UsedLine>,
    val notTracked: List<String>,
    val leftovers: List<InventoryItem>,
    val notes: List<String>,
    /** "applied", "proposed", "preview" or "nothing to do". */
    val status: String,
    val changes: List<String>,
    val result: SubmitResult? = null,
)

/** Records cooking: what came out of the inventory, the cooked marks, and leftovers (see core [Cooking]). */
suspend fun BatchWiseService.cook(p: Principal, body: CookBody): CookResult {
    requireRead(p, Domain.RECIPES)
    val s = snapshot
    val on = body.date?.let(::requireIsoDate) ?: today()
    val catalog = catalog(s)
    val (plan: CookPlan, summary) = when {
        body.recipeId != null -> {
            val recipe = recipe(body.recipeId)
            val chosen = body.leftoverArea?.let { resolveArea(it, s) }
            val named = body.leftoverLocation?.let { StorageLocation.valueOf(it.uppercase()) }
            require(chosen == null || named == null || chosen.type == named) { "${chosen!!.name} is a ${chosen.type.name.lowercase()} area, not a ${named!!.name.lowercase()} one" }
            val where = chosen?.type ?: named ?: StorageLocation.FRIDGE
            Cooking.cookRecipe(recipe, body.servings ?: recipe.servings, on, s, catalog, body.leftovers.coerceAtLeast(0), where, recipe.id in body.wholeDish, body.cookedGrams[recipe.id]) to "Cooked ${recipe.title}"
        }
        body.entryIds.isNotEmpty() || body.recipeIds.isNotEmpty() -> {
            val ids = body.entryIds.ifEmpty {
                val from = body.from?.let(::requireIsoDate) ?: on
                val to = body.to?.let(::requireIsoDate) ?: IsoDates.plusDays(from, 6)
                body.recipeIds.forEach { recipe(it) }
                // Whoever's plan a meal is on, cooking its recipe cooks it: this reads the whole plan, not one scope's.
                s.data.plan.filter { it.date in from..to && (it.source as? MealSource.FromRecipe)?.recipeId in body.recipeIds && it.cookedOn == null }.map { it.id }
            }
            require(ids.isNotEmpty()) { "no uncooked planned meals of those recipes in that range" }
            val titles = ids.mapNotNull { id -> s.data.plan.firstOrNull { it.id == id }?.source as? MealSource.FromRecipe }
                .map { src -> s.library.recipes.firstOrNull { it.id == src.recipeId }?.title ?: src.recipeId }.distinct()
            Cooking.cookEntries(ids, on, s, catalog, body.cookedGrams, body.wholeDish.toSet()) to "Cooked ${titles.joinToString()}"
        }
        else -> throw IllegalArgumentException("give entry_ids (planned meals), recipe_ids with from/to, or recipe_id")
    }
    // Boxed leftovers go in the area asked for (when their type matches), else the default area of their type.
    val area = body.leftoverArea?.let { resolveArea(it, s) }
    val placed = if (area == null) plan.changes else plan.changes.map { c ->
        if (c is Change.UpsertInventoryItem && c.item.isLeftover && c.item.areaId == null && c.item.location == area.type && s.data.inventory.none { it.id == c.item.id }) {
            c.copy(item = c.item.copy(areaId = area.id))
        } else c
    }
    val leftoverNotes = if (area != null && plan.leftovers.any { it.location != area.type }) {
        listOf("${area.name} is a ${area.type.name.lowercase()} area: leftovers that went in the ${if (area.type == StorageLocation.FRIDGE) "freezer" else "fridge"} are in its default area; move_inventory puts them elsewhere.")
    } else emptyList()
    val result = if (body.apply && placed.isNotEmpty()) submit(p, summary, placed) else null
    return CookResult(
        plan.used, plan.notTracked, plan.leftovers.map { l -> placed.firstNotNullOfOrNull { (it as? Change.UpsertInventoryItem)?.item?.takeIf { i -> i.id == l.id } } ?: l }, plan.notes + leftoverNotes,
        status = result?.status ?: if (plan.changes.isEmpty()) "nothing to do" else "preview",
        changes = placed.map { it.describe() }, result = result,
    )
}

/**
 * Marks a planned meal eaten (or not) by [people] (default everyone at it),
 * taking each person's container out of the fridge when it was cooked ahead
 * or is a leftover, as one change. A recipe meal nobody cooked yet counts as
 * cooked on its day.
 */
suspend fun BatchWiseService.markEaten(p: Principal, entryId: String, people: List<String>, eaten: Boolean): SubmitResult {
    val s = snapshot
    val entry = s.data.plan.firstOrNull { it.id == entryId } ?: throw NotFoundException("plan entry $entryId; get_plan lists them")
    val summary = (if (eaten) "Ate " else "Didn't eat ") + "${entry.occasionId} on ${entry.date}"
    return submit(p, summary, markEatenChanges(s, entry, people, eaten, catalog(s), containerShares(entry, balances(s))))
}

/**
 * [Leftovers.eatenChanges] for each of [people] (default everyone at [entry]) in turn, each seeing the ones before.
 * With [catalog], a ready-to-eat recipe comes out of the inventory as it's eaten.
 * [share] is how much of a container each person's serving is (calorie balancing; see [containerShares]).
 */
internal fun markEatenChanges(s: Snapshot, entry: PlanEntry, people: List<String>, eaten: Boolean, catalog: FoodCatalog? = null, share: (String) -> Double = { 1.0 }): List<Change> {
    val who = people.ifEmpty { entry.attendees.map { it.personId } }.distinct()
    who.forEach { pid -> require(entry.attendees.any { it.personId == pid }) { "$pid isn't at ${entry.id}" } }
    var state = s
    return who.flatMap { pid ->
        // Re-read the entry, so the cook date the first person's mark set isn't set again.
        val now = state.data.plan.firstOrNull { it.id == entry.id } ?: entry
        Leftovers.eatenChanges(now, pid, eaten, state, catalog, share(pid)).also { cs -> state = cs.fold(state) { acc, c -> c.apply(acc) } }
    }
}

/** Thaw plans cover at most this many days. */
const val MAX_THAW_DAYS = 31

/**
 * What to move out of the freezer, and when, for the meals planned from
 * [from] (default today) to [to] (default two days after [from]), as of
 * [now] (the household's local time, `yyyy-MM-ddTHH:mm`; default the
 * server's clock). See core [ThawPlan]. Acting on a step is [moveInventory].
 */
fun BatchWiseService.thawPlan(p: Principal, from: IsoDate? = null, to: IsoDate? = null, now: String? = null): ThawSchedule {
    requireRead(p, Domain.INVENTORY)
    requireRead(p, Domain.PLAN)
    val at = now?.trim()?.takeIf { it.isNotEmpty() } ?: nowMinute()
    ThawPlan.parse(at)
    val start = from?.let(::requireIsoDate) ?: at.take(10)
    val end = to?.let(::requireIsoDate) ?: IsoDates.plusDays(start, 2)
    require(start <= end) { "from must not be after to" }
    require(IsoDates.daysBetween(start, end) < MAX_THAW_DAYS) { "a thaw plan covers at most $MAX_THAW_DAYS days" }
    val s = snapshot.inScope(PlanScope.Home)
    return ThawPlan.forRange(start, end, s, catalog(s), at)
}

@Serializable
data class BarcodeLookupView(
    val barcode: String,
    val found: Boolean,
    val product: BarcodeProduct? = null,
    /** The household food made for this barcode before, if any. */
    val foodId: String? = null,
    /** Inventory items with this barcode: adding one more joins them. */
    val itemIds: List<String> = emptyList(),
    val note: String? = null,
)

/** What a barcode is: the household's own record of it first, then Open Food Facts. */
suspend fun BatchWiseService.lookupBarcode(code: String): BarcodeLookupView {
    require(io.github.wellnoted.batchwise.core.inventory.OpenFoodFacts.isBarcode(code)) { "a barcode is 8 to 14 digits" }
    val s = snapshot
    val food = s.library.foods.firstOrNull { it.source?.barcode == code }
    val items = s.data.inventory.filter { it.barcode == code }.map { it.id }
    val product = products?.lookup(code)
    return BarcodeLookupView(
        code, product != null || food != null, product, food?.id, items,
        note = when {
            product == null && food == null && products == null -> "Barcode lookups are off on this server; add it by name."
            product == null && food == null && items.isNotEmpty() -> "No database knows this product, but it's in the house already; adding it joins that item."
            product == null && food == null -> "Open Food Facts and UPCitemdb don't know this product; add it by name once and BatchWise will remember the barcode."
            else -> null
        },
    )
}

// ---- Decisions: names that need a person (or an agent) to say which food they are ----

@Serializable
data class Decision(
    /** Only "food_match" so far. */
    val kind: String,
    val name: String,
    /** Recipe lines with this name. */
    val recipeLines: Int,
    /** Inventory items with this name. */
    val inventoryItems: Int,
    val candidates: List<FoodChoice>,
)

@Serializable
data class Decisions(val total: Int, val decisions: List<Decision>)

@Serializable
data class DecisionAnswer(
    val name: String,
    /** The chosen food, or "none" when it isn't food. */
    val foodId: String,
)

/**
 * Names neither the matcher nor anyone has settled, across recipes and the
 * inventory, most used first. The matcher's ranked candidates make most of
 * them one tap for a person; an agent can work through them too.
 */
suspend fun BatchWiseService.pendingDecisions(p: Principal, limit: Int = 50, offset: Int = 0): Decisions {
    requireRead(p, Domain.RECIPES)
    val s = snapshot
    val catalog = catalog(s)
    val recipeReview = matchRecipes(p, null, apply = false).needsReview
    val inventoryReview = if (p.can(Domain.INVENTORY, Access.READ)) InventoryMatching.link(s.data.inventory, matcher(s)).review else emptyList()
    val items = s.data.inventory.filter { it.foodId == null && !it.isLeftover }.groupingBy { IngredientMatcher.normalizeName(it.name) }.eachCount()
    val byName = linkedMapOf<String, Decision>()
    recipeReview.forEach { r ->
        val key = IngredientMatcher.normalizeName(r.name)
        byName[key] = Decision("food_match", r.name, r.occurrences, items[key] ?: 0, r.candidates)
    }
    inventoryReview.forEach { m ->
        val key = IngredientMatcher.normalizeName(m.name)
        if (key !in byName) byName[key] = Decision("food_match", m.name, 0, items[key] ?: 1, m.candidates.map { foodChoice(it.foodId, it.name, catalog) })
    }
    val all = byName.values.sortedByDescending { it.recipeLines + it.inventoryItems }
    return Decisions(all.size, all.drop(offset.coerceAtLeast(0)).take(limit.coerceIn(1, 200)))
}

/** Settles decisions as one change: each name is remembered, and its recipe lines and inventory items get the food. */
suspend fun BatchWiseService.answerDecisions(p: Principal, answers: List<DecisionAnswer>): SubmitResult {
    require(answers.isNotEmpty()) { "no answers given" }
    val (notFood, foods) = answers.partition { it.foodId == IngredientMatcher.NOT_FOOD }
    val catalog = catalog()
    foods.forEach { a -> catalog.food(a.foodId) ?: throw NotFoundException("food ${a.foodId} (for '${a.name}')") }
    val changes = foods.map { a -> catalog.food(a.foodId)!!.let { f -> Change.RememberMatch(a.name, f.id, f.name, f.defaultRole) } } +
        notFood.map { Change.SetMatchMemory(it.name, IngredientMatcher.NOT_FOOD) } +
        inventoryLinks(p, foods.map { it.name to it.foodId })
    val summary = if (answers.size == 1) "Settle '${answers[0].name}'" else "Settle ${answers.size} names"
    return submit(p, summary, changes)
}

/**
 * Inventory items named like confirmed matches, linked to their food. Only
 * when the caller may change the inventory at least as freely as recipes, so
 * confirming a match never turns a direct edit into a proposal.
 */
internal fun BatchWiseService.inventoryLinks(p: Principal, pairs: List<Pair<String, String>>): List<Change> {
    val allowed = p.can(Domain.INVENTORY, Access.DIRECT) || p.can(Domain.INVENTORY, Access.PROPOSE) && !p.can(Domain.RECIPES, Access.DIRECT)
    if (!allowed) return emptyList()
    val byName = pairs.associate { (name, foodId) -> IngredientMatcher.normalizeName(name) to foodId }
    return snapshot.data.inventory.filter { it.foodId == null && !it.isLeftover }.mapNotNull { item ->
        byName[IngredientMatcher.normalizeName(item.name)]?.let { Change.UpsertInventoryItem(item.copy(foodId = it)) }
    }
}

@Serializable
data class LinkReport(val linked: Int, val needsReview: List<Decision>, val status: String, val result: SubmitResult? = null)

/** Links unlinked inventory items to foods (see core [InventoryMatching]); ambiguous names come back as decisions. */
suspend fun BatchWiseService.linkInventory(p: Principal, apply: Boolean): LinkReport {
    requireRead(p, Domain.INVENTORY)
    val s = snapshot
    val catalog = catalog(s)
    val r = InventoryMatching.link(s.data.inventory, matcher(s))
    val counts = s.data.inventory.filter { it.foodId == null && !it.isLeftover }.groupingBy { IngredientMatcher.normalizeName(it.name) }.eachCount()
    val review = r.review.filter { it.source != MatchSource.NOT_FOOD }.map { m ->
        Decision("food_match", m.name, 0, counts[IngredientMatcher.normalizeName(m.name)] ?: 1, m.candidates.map { foodChoice(it.foodId, it.name, catalog) })
    }
    val result = if (apply && r.changes.isNotEmpty()) submit(p, "Link ${r.linked} inventory item${if (r.linked == 1) "" else "s"} to foods", r.changes) else null
    return LinkReport(r.linked, review, result?.status ?: if (apply) "nothing to apply" else "preview", result)
}
