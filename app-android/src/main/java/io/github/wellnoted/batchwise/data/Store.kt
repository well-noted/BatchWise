package io.github.wellnoted.batchwise.data

import app.cash.sqldelight.db.SqlDriver
import io.github.wellnoted.batchwise.core.cart.CartPush
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.household.WaterDay
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.inventory.Leftovers
import io.github.wellnoted.batchwise.core.matching.Candidate
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.EatenMark
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.db.AppDatabase
import io.github.wellnoted.batchwise.db.AppQueries
import io.github.wellnoted.batchwise.db.Match_review
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.time.Instant
import io.github.wellnoted.batchwise.db.Recipe as RecipeRow

/** A recipe as the browse list needs it, without decoding the JSON. */
data class RecipeSummary(
    override val id: String,
    override val title: String,
    override val searchText: String,
    override val tags: Set<String>,
    override val unmatchedCount: Int,
    val imagePath: String?,
    override val prepMinutes: Int?,
    override val variantOf: String?,
    /** Set when this recipe is a fork or variation of another ([io.github.wellnoted.batchwise.core.recipe.Recipe.parentId]). */
    override val parentId: String? = null,
) : io.github.wellnoted.batchwise.core.planning.PlanCandidate

@Serializable
data class StoredCandidate(val foodId: String, val name: String, val score: Double)

/** One name in the review queue. */
data class ReviewItem(
    val name: String,
    val displayName: String,
    val occurrences: Int,
    /** NEEDS_REVIEW or NO_CANDIDATES. */
    val status: String,
    val candidates: List<StoredCandidate>,
    val skipped: Boolean,
)

data class UnitProblem(val name: String, val unit: String, val occurrences: Int)

/** One applied batch in the local change log. */
data class LoggedBatch(val localId: Long, val at: String, val summary: String, val pushed: Boolean, val undoOf: Long?)

class UndoRefused(message: String) : Exception(message)

object DrinkCounts {
    /** A count as people say it: "1", "2", "1.5". */
    fun text(count: Double): String = if (count % 1.0 == 0.0) count.toLong().toString() else count.toString()
}

/**
 * Everything the app keeps on the device.
 *
 * Household data changes only through [commit], which applies core [Change]s
 * the way the server's `FileStore.commit` does and logs each batch with its
 * inverse in `change_log` (the undo history and future sync outbox). Engine
 * models are stored as JSON via [AppJson].
 *
 * Device bookkeeping (list checkoffs, cart pushes, photo paths, the matching
 * review queue) is written directly and isn't logged.
 *
 * [changes] ticks after every write so screens can reload. What screens and
 * sync read over and over (the recipe list and its dishes, user foods, the
 * household, confirmed matches) is kept between writes and dropped only when
 * its own table changes.
 */
class Store(driver: SqlDriver, private val clock: () -> Instant = Instant::now) {
    val db = AppDatabase(driver)
    private val q: AppQueries = db.appQueries

    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes.asStateFlow()

    private val recipeCache = object : LinkedHashMap<String, Recipe>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Recipe>?) = size > 256
    }

    private val index = Cached { RecipeIndex(loadSummaries()) }
    private val userFoodMap = Cached { userFoods().associateBy { it.id } }
    private val householdRow = Cached { q.householdJson().executeAsOneOrNull()?.let { AppJson.decodeFromString(Household.serializer(), it) } }
    private val matches = Cached { q.allMatches().executeAsList().associate { it.name to it.food_id } }

    /** Caches this thread's open write has dropped, to drop again once it ends. */
    private val dropped = ThreadLocal.withInitial { mutableSetOf<Cached<*>>() }
    private val writeDepth = ThreadLocal.withInitial { 0 }

    private val batchDepth = ThreadLocal.withInitial { 0 }
    private val batchChanged = ThreadLocal.withInitial { false }

    private fun changed() {
        if (batchDepth.get() > 0) batchChanged.set(true) else _changes.update { it + 1 }
    }

    /**
     * Runs [block] with one [changes] tick for all its writes, at the end,
     * rather than one per write. Only writes on this thread wait: a person's
     * edit on another thread still shows at once. A sync applies each page of
     * events this way, so open screens reload once a page instead of twice an event.
     */
    fun <T> batched(block: () -> T): T {
        batchDepth.set(batchDepth.get() + 1)
        try {
            return block()
        } finally {
            batchDepth.set(batchDepth.get() - 1)
            if (batchDepth.get() == 0 && batchChanged.get()) {
                batchChanged.set(false)
                _changes.update { it + 1 }
            }
        }
    }

    /** Called on each write that changes what [cache] was worked out from. */
    private fun drop(cache: Cached<*>) {
        cache.invalidate()
        dropped.get() += cache
    }

    private fun <T> write(body: () -> T): T = writeThen(null, body)

    private fun <T> writeThen(after: (() -> Unit)?, body: () -> T): T {
        writeDepth.set(writeDepth.get() + 1)
        val result = try {
            db.transactionWithResult { body() }
        } finally {
            writeDepth.set(writeDepth.get() - 1)
            // Again now the transaction has ended: another thread may have cached the rows from before the commit.
            if (writeDepth.get() == 0) dropped.get().apply { forEach { it.invalidate() }; clear() }
        }
        changed()
        after?.invoke()
        return result
    }

    /** Called after each logged commit, e.g. to schedule a sync. */
    @Volatile var onCommit: (() -> Unit)? = null

    // ---- Changes ----

    /**
     * Applies [changes] in one transaction: for each change, its keys and
     * inverse are computed against the state just before it, then it's applied.
     * The touched rows are written and one `change_log` row is appended.
     * Returns the log id, or null when [changes] is empty.
     */
    fun commit(summary: String, changes: List<Change>, undoOf: Long? = null): Long? {
        if (changes.isEmpty()) return null
        return writeThen(onCommit) {
            val before = narrowSnapshot(changes)
            var s = before
            val inverses = mutableListOf<List<Change>>()
            val keys = linkedSetOf<String>()
            for (c in changes) {
                keys += c.keys(s)
                inverses += c.inverse(s)
                s = c.apply(s)
            }
            persist(before, s)
            q.appendChange(
                at = clock().toString(),
                summary = summary,
                changes_json = AppJson.encodeToString(CHANGES, changes),
                inverse_json = AppJson.encodeToString(CHANGES, inverses.asReversed().flatten()),
                keys = AppJson.encodeToString(KEYS, keys.toList()),
                undo_of = undoOf,
            )
            q.lastChangeId().executeAsOne()
        }
    }

    /**
     * The records [changes] can read, loaded into a [Snapshot]. Building the
     * whole household (4,600 recipes) per edit would be slow, and each change
     * only reads the records it names, plus the household and match memory.
     *
     * TODO(core): this mirrors what each Change reads. A `Change.reads()` (or
     * keys before state) helper in core would let the app load exactly that
     * without knowing each change type. List positions aren't kept: the tables
     * have no order, so `position` on restore is ignored.
     */
    private fun narrowSnapshot(changes: List<Change>): Snapshot {
        val recipeIds = linkedSetOf<String>()
        val foodIds = linkedSetOf<String>()
        val planIds = linkedSetOf<String>()
        val inventoryIds = linkedSetOf<String>()
        val extraIds = linkedSetOf<String>()
        val eatenKeys = linkedSetOf<Pair<String, String>>()
        val drinkIds = linkedSetOf<String>()
        // A deleted drink takes all its counts with it; a set count is one person's.
        val drinkCountsOf = linkedSetOf<String>()
        val drinkCountKeys = linkedSetOf<Pair<String, String>>()
        val waterKeys = linkedSetOf<Pair<String, String>>()
        val recipes = linkedMapOf<String, Recipe>()
        val imageIds = linkedSetOf<String>()
        val inventoryImageKeys = linkedSetOf<String>()
        val itemCategoryKeys = linkedSetOf<String>()
        for (c in changes) when (c) {
            is Change.UpsertRecipe -> recipeIds += c.recipe.id
            is Change.SetRecipePairings -> recipeIds += c.recipeId
            is Change.SetRecipePrep -> recipeIds += c.recipeId
            is Change.DeleteRecipe -> recipeIds += c.id
            is Change.UpsertFood -> foodIds += c.food.id
            is Change.DeleteFood -> foodIds += c.id
            is Change.UpsertPlanEntry -> planIds += c.entry.id
            is Change.DeletePlanEntry -> planIds += c.id
            is Change.UpsertInventoryItem -> inventoryIds += c.item.id
            is Change.DeleteInventoryItem -> inventoryIds += c.id
            // Targeted inventory edits and batches in progress: the items they touch.
            // A partial move may add to (or create) the item at newId.
            is Change.AdjustInventory -> inventoryIds += c.id
            is Change.SetInventoryLevel -> inventoryIds += c.id
            is Change.MoveInventory -> { inventoryIds += c.id; c.newId?.let { inventoryIds += it } }
            is Change.SetInventoryExpiry -> inventoryIds += c.id
            is Change.MarkInventoryChecked -> inventoryIds += c.ids
            is Change.StartProcess -> inventoryIds += c.item.id
            is Change.LogProcess -> inventoryIds += c.id
            is Change.AdvanceProcess -> inventoryIds += c.id
            is Change.FinishProcess -> inventoryIds += c.id
            is Change.DiscardProcess -> inventoryIds += c.id
            is Change.SetCooked -> planIds += c.entryIds
            is Change.SetAttendeeAmounts -> planIds += c.entryId
            is Change.UpsertExtraItem -> extraIds += c.item.id
            is Change.DeleteExtraItem -> extraIds += c.id
            is Change.SetEaten -> eatenKeys += c.entryId to c.personId
            is Change.UpsertPlannedDrink -> drinkIds += c.drink.id
            is Change.DeletePlannedDrink -> { drinkIds += c.id; drinkCountsOf += c.id }
            is Change.SetDrinkCount -> { drinkIds += c.drinkId; drinkCountKeys += c.drinkId to c.personId }
            is Change.AddWater -> waterKeys += c.personId to c.date
            is Change.RemoveWater -> waterKeys += c.personId to c.date
            is Change.SetWater -> waterKeys += c.personId to c.date
            is Change.RememberMatch -> {
                // Every recipe with an unmatched line of this name. search_text holds normalised names.
                val key = IngredientMatcher.normalizeName(c.name)
                q.recipesMentioning(key).executeAsList().forEach { json ->
                    val r = decodeRecipe(json)
                    if (r.ingredients.any { it.foodId == null && IngredientMatcher.normalizeName(it.name) == key }) recipes[r.id] = r
                }
            }
            is Change.AddSubstitutionFeedback, is Change.RemoveSubstitutionFeedback ->
                throw UnsupportedOperationException("substitution feedback isn't stored on the device yet")
            is Change.SetMatchMemory, is Change.UpsertPerson, is Change.DeletePerson, is Change.SetSchedule,
            is Change.UpsertProduct, is Change.DeleteProduct, is Change.RouteFood,
            is Change.UpsertStore, is Change.DeleteStore, is Change.SetDefaultStore, is Change.SetDislikes, is Change.SetTimeZone, is Change.SetAutoApprove, is Change.SetHomemadeBeans, is Change.SetAppliance, is Change.SetInstantPotBeans,
            is Change.UpsertStorageArea, is Change.DeleteStorageArea, is Change.SetStorageAreas,
            is Change.UpsertStoreCategory, is Change.DeleteStoreCategory, is Change.SetStoreCategories -> Unit
            // A kind from a newer version: it reads nothing and applies as nothing, so it never needs a record loaded.
            is Change.Unknown -> Unit
            is Change.SetRecipeImage -> imageIds += c.recipeId
            is Change.SetInventoryImage -> inventoryImageKeys += c.key
            is Change.SetItemCategory -> itemCategoryKeys += c.key
        }
        recipeIds.forEach { id -> if (id !in recipes) q.recipeJson(id).executeAsOneOrNull()?.let { recipes[id] = decodeRecipe(it) } }
        return Snapshot(
            library = BatchWiseDocument(
                recipes = recipes.values.toList(),
                foods = foodIds.mapNotNull { food(it) },
            ),
            data = HouseholdData(
                household = household() ?: Household(),
                plan = planIds.mapNotNull { id -> q.planEntryJson(id).executeAsOneOrNull()?.let { AppJson.decodeFromString(PlanEntry.serializer(), it) } },
                inventory = inventoryIds.mapNotNull { id -> q.inventoryJson(id).executeAsOneOrNull()?.let { AppJson.decodeFromString(InventoryItem.serializer(), it) } },
                ingredientMatches = confirmedMatches(),
                recipeImages = imageIds.mapNotNull { id -> q.meta(PHOTO_SERVER + id).executeAsOneOrNull()?.let { id to it } }.toMap(),
                inventoryImages = inventoryImageKeys.mapNotNull { key -> q.meta(INVENTORY_PHOTO_SERVER + key).executeAsOneOrNull()?.let { key to it } }.toMap(),
                itemCategories = itemCategoryKeys.mapNotNull { key -> q.meta(ITEM_CATEGORY + key).executeAsOneOrNull()?.let { key to it } }.toMap(),
                extras = extraIds.mapNotNull { id -> q.extraJson(id).executeAsOneOrNull()?.let { AppJson.decodeFromString(ExtraItem.serializer(), it) } },
                eaten = eatenKeys.mapNotNull { (entry, person) -> q.eatenMark(entry, person).executeAsOneOrNull()?.let { EatenMark(it.entry_id, it.person_id, it.date) } },
                drinks = drinkIds.mapNotNull { id -> q.plannedDrinkJson(id).executeAsOneOrNull()?.let { AppJson.decodeFromString(PlannedDrink.serializer(), it) } },
                drinkCounts = (
                    drinkCountsOf.flatMap { id -> q.drinkCountsFor(id).executeAsList().map { DrinkCount(it.drink_id, it.person_id, it.count) } } +
                        drinkCountKeys.mapNotNull { (drink, person) -> q.drinkCount(drink, person).executeAsOneOrNull()?.let { DrinkCount(it.drink_id, it.person_id, it.count) } }
                    ).distinctBy { it.key },
                water = waterKeys.mapNotNull { (person, date) -> q.waterDay(person, date).executeAsOneOrNull()?.let { WaterDay(it.person_id, it.date, decodeAdds(it.adds)) } },
            ),
        )
    }

    /** Writes the rows that differ between two narrow snapshots. */
    private fun persist(before: Snapshot, after: Snapshot) {
        diff(before.library.recipes, after.library.recipes, { it.id }, ::putRecipe) { id ->
            q.deleteRecipe(id)
            synchronized(recipeCache) { recipeCache.remove(id) }
            drop(index)
        }
        diff(before.library.foods, after.library.foods, { it.id }, { q.upsertFood(it.id, AppJson.encodeToString(Food.serializer(), it)); drop(userFoodMap) }) { id ->
            q.deleteFood(id)
            drop(userFoodMap)
        }
        diff(before.data.plan, after.data.plan, { it.id }, { q.upsertPlanEntry(it.id, it.date, it.occasionId, AppJson.encodeToString(PlanEntry.serializer(), it)) }, q::deletePlanEntry)
        diff(before.data.inventory, after.data.inventory, { it.id }, { q.upsertInventory(it.id, AppJson.encodeToString(InventoryItem.serializer(), it)) }, q::deleteInventory)
        diff(before.data.extras, after.data.extras, { it.id }, { q.upsertExtra(it.id, AppJson.encodeToString(ExtraItem.serializer(), it)) }, q::deleteExtra)
        diff(before.data.eaten, after.data.eaten, { it.key }, { q.markEaten(it.entryId, it.personId, it.date) }) { key ->
            before.data.eaten.firstOrNull { it.key == key }?.let { q.unmarkEaten(it.entryId, it.personId) }
        }
        diff(before.data.drinks, after.data.drinks, { it.id }, { q.upsertPlannedDrink(it.id, it.date, AppJson.encodeToString(PlannedDrink.serializer(), it)) }, q::deletePlannedDrink)
        diff(before.data.drinkCounts, after.data.drinkCounts, { it.key }, { q.setDrinkCount(it.drinkId, it.personId, it.count) }) { key ->
            before.data.drinkCounts.firstOrNull { it.key == key }?.let { q.clearDrinkCount(it.drinkId, it.personId) }
        }
        diff(before.data.water, after.data.water, { it.key }, { q.setWaterDay(it.personId, it.date, AppJson.encodeToString(ADDS, it.addsMl)) }) { key ->
            before.data.water.firstOrNull { it.key == key }?.let { q.clearWaterDay(it.personId, it.date) }
        }
        if (after.data.household != before.data.household) {
            q.setHousehold(AppJson.encodeToString(Household.serializer(), after.data.household))
            drop(householdRow)
        }
        val p0 = before.data.recipeImages
        val p1 = after.data.recipeImages
        (p0.keys - p1.keys).forEach { q.deleteMeta(PHOTO_SERVER + it) }
        p1.forEach { (id, sha) -> if (p0[id] != sha) q.setMeta(PHOTO_SERVER + id, sha) }
        val n0 = before.data.inventoryImages
        val n1 = after.data.inventoryImages
        (n0.keys - n1.keys).forEach { q.deleteMeta(INVENTORY_PHOTO_SERVER + it) }
        n1.forEach { (key, sha) -> if (n0[key] != sha) q.setMeta(INVENTORY_PHOTO_SERVER + key, sha) }
        val k0 = before.data.itemCategories
        val k1 = after.data.itemCategories
        (k0.keys - k1.keys).forEach { q.deleteMeta(ITEM_CATEGORY + it) }
        k1.forEach { (key, id) -> if (k0[key] != id) q.setMeta(ITEM_CATEGORY + key, id) }
        val m0 = before.data.ingredientMatches
        val m1 = after.data.ingredientMatches
        (m0.keys - m1.keys).forEach { q.forgetMatch(it); drop(matches) }
        m1.forEach { (name, foodId) ->
            if (m0[name] != foodId) {
                q.confirmMatch(name, foodId)
                q.deleteReview(name)
                drop(matches)
            }
        }
    }

    private fun <T> diff(before: List<T>, after: List<T>, id: (T) -> String, put: (T) -> Unit, delete: (String) -> Unit) {
        val old = before.associateBy(id)
        val new = after.associateBy(id)
        (old.keys - new.keys).forEach(delete)
        new.forEach { (k, v) -> if (old[k] != v) put(v) }
    }

    /**
     * Undoes a logged batch by committing its inverse as a new batch. Refuses
     * when a later batch touched the same records, as the server does, since
     * undoing would silently clobber that later work.
     */
    fun undo(localId: Long): Long? {
        val entry = q.changeEntry(localId).executeAsOneOrNull() ?: throw UndoRefused("No such change")
        val undone = q.undoneIds().executeAsList().filterNotNull().toSet()
        if (localId in undone) throw UndoRefused("Already undone")
        val keys = AppJson.decodeFromString(KEYS, entry.keys).toSet()
        val touching = q.changesAfter(localId).executeAsList().filter { l -> AppJson.decodeFromString(KEYS, l.keys).any(keys::contains) }
        // A later change and its own undo cancel out, so neither blocks.
        val later = touching.filter { l -> l.local_id !in undone && touching.none { it.local_id == l.undo_of } }
        if (later.isNotEmpty()) throw UndoRefused("Later changes touched the same things: " + later.joinToString("; ") { it.summary } + ". Undo those first.")
        val inverse = AppJson.decodeFromString(CHANGES, entry.inverse_json)
        return commit("Undo: ${entry.summary}", inverse, undoOf = localId)
    }

    /** The newest batch that can still be undone: not an undo itself, not undone, not yet pushed. */
    fun latestUndoable(): LoggedBatch? {
        val undone = q.undoneIds().executeAsList().filterNotNull().toSet()
        return recentChanges(50).firstOrNull { !it.pushed && it.undoOf == null && it.localId !in undone }
    }

    fun recentChanges(limit: Long): List<LoggedBatch> =
        q.recentChanges(limit).executeAsList().map { LoggedBatch(it.local_id, it.at, it.summary, it.pushed != 0L, it.undo_of) }

    fun loggedChanges(localId: Long): List<Change> =
        q.changeEntry(localId).executeAsOneOrNull()?.let { AppJson.decodeFromString(CHANGES, it.changes_json) }.orEmpty()

    // ---- Sync ----

    /**
     * Applies changes that came from the server (another device, an agent, an
     * approved proposal or a server-side undo). Same path as [commit], but not
     * logged: they aren't this device's edits, so they're neither undone nor pushed.
     */
    fun applyRemote(changes: List<Change>): Set<String> {
        if (changes.isEmpty()) return emptySet()
        return write {
            val before = narrowSnapshot(changes)
            var s = before
            val keys = linkedSetOf<String>()
            for (c in changes) {
                keys += c.keys(s)
                s = c.apply(s)
            }
            persist(before, s)
            keys
        }
    }

    /** One logged batch waiting to be pushed. */
    data class OutboxBatch(val localId: Long, val at: String, val summary: String, val changes: List<Change>)

    fun outbox(limit: Long): List<OutboxBatch> =
        q.unpushed(limit).executeAsList().map { OutboxBatch(it.local_id, it.at, it.summary, AppJson.decodeFromString(CHANGES, it.changes_json)) }

    fun outboxSize(): Long = q.unpushedCount().executeAsOne()

    /** Marks batches as pushed. [serverSeq] is null for a batch the server skipped in a conflict. */
    fun markPushed(results: List<Pair<Long, Long?>>) = write { results.forEach { (localId, seq) -> q.markPushed(seq, localId) } }

    /** The record keys of this device's batch that became server event [seq], or null if it isn't ours. */
    fun keysForServerSeq(seq: Long): Set<String>? =
        q.keysForServerSeq(seq).executeAsList().takeIf { it.isNotEmpty() }?.flatMap { AppJson.decodeFromString(KEYS, it) }?.toSet()

    /** True when there's nothing here yet, so a first sync can simply take the server's state. */
    fun isEmpty(): Boolean = recipeCount() == 0L && q.changeLogCount().executeAsOne() == 0L && household() == null

    /** Replaces all household data with a server snapshot (first sync on an empty device). */
    fun replaceWith(snapshot: Snapshot) = write {
        q.wipeRecipes(); q.wipeFoods(); q.wipePlan(); q.wipeInventory(); q.wipeExtras(); q.wipeMatches(); q.wipeEaten(); q.wipeDrinks(); q.wipeDrinkCounts(); q.wipeWater()
        q.deleteMetaLike("$PHOTO_SERVER%")
        q.deleteMetaLike("$INVENTORY_PHOTO_SERVER%")
        q.deleteMetaLike("$ITEM_CATEGORY%")
        synchronized(recipeCache) { recipeCache.clear() }
        listOf(index, userFoodMap, matches).forEach(::drop)
        persist(Snapshot(), snapshot)
        // Every Eaten mark now came from the server, so there's nothing local left to share back.
        q.setMeta(META_EATEN_SHARED, "1")
    }

    // ---- Recipes ----

    private fun decodeRecipe(json: String) = AppJson.decodeFromString(Recipe.serializer(), json)

    fun recipe(id: String): Recipe? {
        synchronized(recipeCache) { recipeCache[id]?.let { return it } }
        val r = q.recipeJson(id).executeAsOneOrNull()?.let(::decodeRecipe) ?: return null
        synchronized(recipeCache) { recipeCache[id] = r }
        return r
    }

    private fun putRecipe(recipe: Recipe) {
        val existing = q.recipeRow(recipe.id).executeAsOneOrNull()
        q.upsertRecipe(
            RecipeRow(
                id = recipe.id,
                title = recipe.title,
                search_text = searchText(recipe),
                tags = recipe.tags.sorted().joinToString("|", prefix = "|", postfix = "|"),
                source_kind = recipe.source.kind,
                external_id = recipe.source.externalId,
                unmatched_count = recipe.ingredients.count { it.foodId == null }.toLong(),
                // Device-local bookkeeping survives a recipe edit.
                image_path = existing?.image_path,
                prep_minutes = recipe.prepMinutes?.toLong(),
                variant_of = existing?.variant_of,
                json = AppJson.encodeToString(Recipe.serializer(), recipe),
                parent_id = recipe.parentId,
            ),
        )
        synchronized(recipeCache) { recipeCache[recipe.id] = recipe }
        drop(index)
    }

    /** Recipes from one source kind (e.g. AppExportImporter.SOURCE_KIND), by id. */
    fun recipesBySource(kind: String): Map<String, Recipe> =
        q.recipesBySource(kind).executeAsList().associate { it.id to decodeRecipe(it.json) }

    /** Visits every recipe without holding them all decoded at once. */
    fun forEachRecipe(block: (Recipe) -> Unit) {
        q.recipeIds().executeAsList().forEach { id -> q.recipeJson(id).executeAsOneOrNull()?.let { block(decodeRecipe(it)) } }
    }

    /** Visits recipes that have an ingredient line with this normalised name. */
    fun forEachRecipeMentioning(key: String, block: (Recipe) -> Unit) {
        q.recipesContaining(key).executeAsList().map(::decodeRecipe)
            .filter { r -> r.ingredients.any { IngredientMatcher.normalizeName(it.name) == key } }
            .forEach(block)
    }

    fun recipeCount(): Long = q.recipeCount().executeAsOne()

    /** Every recipe as the browse list needs it, sorted by title. Kept until a recipe changes. */
    fun summaries(): List<RecipeSummary> = index.get().summaries

    /** [summaries] and the dishes they make. Kept until a recipe changes. */
    fun recipeIndex(): RecipeIndex = index.get()

    private fun loadSummaries(): List<RecipeSummary> = q.recipeSummaries().executeAsList().map {
        RecipeSummary(
            id = it.id, title = it.title, searchText = it.search_text,
            tags = it.tags.split('|').filter(String::isNotEmpty).toSet(),
            unmatchedCount = it.unmatched_count.toInt(), imagePath = it.image_path,
            prepMinutes = it.prep_minutes?.toInt(), variantOf = it.variant_of, parentId = it.parent_id,
        )
    }

    fun imagePath(id: String): String? = q.imagePath(id).executeAsOneOrNull()?.image_path

    fun setImagePath(id: String, path: String?) = write {
        q.setImagePath(path, id)
        drop(index)
    }

    /**
     * Recipe id to the SHA-256 of the photo the server has for it ([Change.SetRecipeImage]),
     * whether or not this phone has downloaded it yet. See [PhotoSync].
     */
    fun photoPointers(): Map<String, String> = q.metaLike("$PHOTO_SERVER%").executeAsList().associate { it.name.removePrefix(PHOTO_SERVER) to it.content }

    /** Makes the pointers exactly [pointers] (what the server has now). Nothing else is touched. */
    fun setPhotoPointers(pointers: Map<String, String>) = write {
        val have = photoPointers()
        (have.keys - pointers.keys).forEach { q.deleteMeta(PHOTO_SERVER + it) }
        pointers.forEach { (id, sha) -> if (have[id] != sha) q.setMeta(PHOTO_SERVER + id, sha) }
    }

    /** Inventory picture key ([io.github.wellnoted.batchwise.core.state.InventoryImages]) to the SHA-256 of the server's photo for it. */
    fun inventoryPhotoPointers(): Map<String, String> =
        q.metaLike("$INVENTORY_PHOTO_SERVER%").executeAsList().associate { it.name.removePrefix(INVENTORY_PHOTO_SERVER) to it.content }

    /** Makes the inventory pointers exactly [pointers] (what the server has now). */
    fun setInventoryPhotoPointers(pointers: Map<String, String>) = write {
        val have = inventoryPhotoPointers()
        (have.keys - pointers.keys).forEach { q.deleteMeta(INVENTORY_PHOTO_SERVER + it) }
        pointers.forEach { (key, sha) -> if (have[key] != sha) q.setMeta(INVENTORY_PHOTO_SERVER + key, sha) }
    }

    /**
     * The household's store-category corrections, `item:<id>` / `food:<id>` to a StoreCategory id
     * (see [io.github.wellnoted.batchwise.core.inventory.StoreCategories.overrideFor]).
     */
    fun itemCategories(): Map<String, String> = q.metaLike("$ITEM_CATEGORY%").executeAsList().associate { it.name.removePrefix(ITEM_CATEGORY) to it.content }

    /** Recipe id to the server photo this phone last downloaded for it. */
    fun photoApplied(): Map<String, String> = q.metaLike("$PHOTO_APPLIED%").executeAsList().associate { it.name.removePrefix(PHOTO_APPLIED) to it.content }

    fun setPhotoApplied(id: String, sha256: String?) = write {
        if (sha256 == null) q.deleteMeta(PHOTO_APPLIED + id) else q.setMeta(PHOTO_APPLIED + id, sha256)
    }

    /** Replaces all size-variant links: variant id → canonical id. */
    fun setVariants(links: Map<String, String>) = write {
        q.clearVariants()
        links.forEach { (variant, canonical) -> q.setVariantOf(canonical, variant) }
        drop(index)
    }

    // ---- Foods (user-defined and overrides) ----

    fun food(id: String): Food? = q.foodJson(id).executeAsOneOrNull()?.let { AppJson.decodeFromString(Food.serializer(), it) }

    fun userFoods(): List<Food> = q.allFoodJson().executeAsList().map { AppJson.decodeFromString(Food.serializer(), it) }

    /** [userFoods] by id. Kept until a food changes. */
    fun userFoodsById(): Map<String, Food> = userFoodMap.get()

    // ---- Matching ----

    /** Confirmed matches, keyed by [IngredientMatcher.normalizeName]. */
    fun confirmedMatches(): Map<String, String> = matches.get()

    fun reviewQueue(): List<ReviewItem> = q.reviewQueue().executeAsList().map {
        ReviewItem(
            it.name, it.display_name, it.occurrences.toInt(), it.status,
            AppJson.decodeFromString(ListSerializer(StoredCandidate.serializer()), it.candidates_json), it.skipped != 0L,
        )
    }

    fun unitProblems(): List<UnitProblem> = q.unitProblems().executeAsList().map { UnitProblem(it.name, it.unit, it.occurrences.toInt()) }

    fun skipReview(name: String) = write { q.skipReview(IngredientMatcher.normalizeName(name)) }

    /** Replaces the review queue and unit problems with a fresh pass's results. Skips are kept. */
    fun replaceReview(items: List<ReviewItem>, problems: List<UnitProblem>) = write {
        val skipped = q.skippedNames().executeAsList().toSet()
        q.clearReview()
        items.forEach {
            q.insertReview(
                Match_review(
                    it.name, it.displayName, it.occurrences.toLong(), it.status,
                    AppJson.encodeToString(ListSerializer(StoredCandidate.serializer()), it.candidates),
                    if (it.skipped || it.name in skipped) 1L else 0L,
                ),
            )
        }
        q.clearUnitProblems()
        problems.forEach { q.insertUnitProblem(it.name, it.unit, it.occurrences.toLong()) }
    }

    /** Adds or replaces unit problems without clearing the others. */
    fun putUnitProblems(problems: List<UnitProblem>) = write {
        problems.forEach { q.insertUnitProblem(it.name, it.unit, it.occurrences.toLong()) }
    }

    // ---- Household ----

    /** Kept until the household changes: nearly every screen reads it. */
    fun household(): Household? = householdRow.get()

    /** The household's storage areas (the four built-in ones until it makes its own). */
    fun storageAreas(): List<io.github.wellnoted.batchwise.core.household.StorageArea> =
        io.github.wellnoted.batchwise.core.household.StorageAreas.list(household() ?: Household())

    // ---- Plan ----

    fun planEntries(from: IsoDate, to: IsoDate): List<PlanEntry> =
        q.planEntriesBetween(from, to).executeAsList().map { AppJson.decodeFromString(PlanEntry.serializer(), it) }

    /**
     * Whose plan this phone shows: its person's trip when their travel mode is on, else the household at
     * home (see core [io.github.wellnoted.batchwise.core.household.Trips]). A phone with no person shows the household's.
     */
    fun myScope(): io.github.wellnoted.batchwise.core.household.PlanScope {
        val h = household() ?: return io.github.wellnoted.batchwise.core.household.PlanScope.Home
        return io.github.wellnoted.batchwise.core.household.Trips.scopeOf(h, ThisPhone.personId(this, h))
    }

    /**
     * The meals in the range that [scope] (default [myScope]) sees: a trip's own meals, or the household's without
     * the people who are away. For showing plans and building lists; code that adds or changes meals reads [planEntries],
     * so it never misses an entry that's on another plan.
     */
    fun scopedPlanEntries(from: IsoDate, to: IsoDate, scope: io.github.wellnoted.batchwise.core.household.PlanScope = myScope()): List<PlanEntry> {
        val raw = planEntries(from, to)
        val h = household() ?: return raw
        return io.github.wellnoted.batchwise.core.household.Trips.inScope(h, raw, scope)
    }

    fun planEntry(id: String): PlanEntry? = q.planEntryJson(id).executeAsOneOrNull()?.let { AppJson.decodeFromString(PlanEntry.serializer(), it) }

    /** Drinks on the plan in the range, by date. */
    fun plannedDrinks(from: IsoDate, to: IsoDate): List<PlannedDrink> =
        q.plannedDrinksBetween(from, to).executeAsList().map { AppJson.decodeFromString(PlannedDrink.serializer(), it) }

    /** How many of each drink in the range each person had. */
    fun drinkCounts(from: IsoDate, to: IsoDate): List<DrinkCount> =
        q.drinkCountsBetween(from, to).executeAsList().map { DrinkCount(it.drink_id, it.person_id, it.count) }

    /**
     * Records how many of a planned drink [personId] had, as a logged change that syncs and can be undone.
     * None takes them off the drink, and the drink off the plan when nobody's left who had any.
     */
    fun setDrinkCount(drink: PlannedDrink, personId: String, count: Double): Long? {
        val name = household()?.person(personId)?.name ?: personId
        val summary = if (count == 0.0) "$name had no ${drink.drink.name}" else "$name had ${DrinkCounts.text(count)} ${drink.drink.name}"
        return commit(summary, io.github.wellnoted.batchwise.core.state.DrinkChanges.setCount(drink, drinkCounts(drink.date, drink.date), personId, count))
    }

    /** The water each person logged from [from] to [to], one record per person and day. */
    fun water(from: IsoDate, to: IsoDate): List<WaterDay> =
        q.waterBetween(from, to).executeAsList().map { WaterDay(it.person_id, it.date, decodeAdds(it.adds)) }

    private fun decodeAdds(json: String): List<Double> = AppJson.decodeFromString(ADDS, json)

    // ---- Extra list items ----

    /** Things to buy that no recipe needs, for every list they apply to. */
    fun extras(): List<ExtraItem> = q.allExtraJson().executeAsList().map { AppJson.decodeFromString(ExtraItem.serializer(), it) }

    // ---- Inventory ----

    fun inventory(): List<InventoryItem> = q.allInventoryJson().executeAsList().map { AppJson.decodeFromString(InventoryItem.serializer(), it) }

    // ---- Shopping (device bookkeeping) ----

    fun checkedItems(listKey: String): Set<String> = q.checksFor(listKey).executeAsList().toSet()

    fun setChecked(listKey: String, itemKey: String, checked: Boolean) = write { q.setCheck(listKey, itemKey, if (checked) 1L else 0L) }

    fun cartPush(providerId: String, listKey: String): CartPush? =
        q.cartPush(providerId, listKey).executeAsOneOrNull()?.let { AppJson.decodeFromString(CartPush.serializer(), it) }

    fun setCartPush(p: CartPush) = write { q.setCartPush(p.providerId, p.listKey, AppJson.encodeToString(CartPush.serializer(), p)) }

    fun resetCartPush(providerId: String, listKey: String) = write { q.deleteCartPush(providerId, listKey) }

    // ---- Personal touches (avatars sync on the person; the rest is device-local, TODO(core): Changes so they sync) ----

    /**
     * Emoji per person id: the pick saved on the household ([Person.avatar]), else one
     * picked on this phone before picks synced. Falls back to [PlanView.defaultAvatar].
     */
    fun avatars(): Map<String, String> =
        localAvatars() + household()?.people.orEmpty().mapNotNull { p -> p.avatar?.let { p.id to it } }

    /** Picks kept on this phone by builds before picks synced. */
    private fun localAvatars(): Map<String, String> = q.avatars().executeAsList().associate { it.person_id to it.emoji }

    /** Keeps a pick on this phone only, as earlier builds did. */
    fun setAvatar(personId: String, emoji: String) = write { q.setAvatar(personId, emoji) }

    /**
     * Earlier builds kept avatar picks on the phone only. Saves each one on its person,
     * once, for anyone who hasn't a pick on the household yet. Run against an up-to-date
     * household (after a sync, when sync is set up), since each change is the whole person.
     */
    fun migrateLocalAvatars() {
        if (meta(META_AVATARS_SHARED) == "1") return
        val h = household() ?: return
        val local = localAvatars()
        val changes = h.people.filter { it.avatar == null && it.id in local }.map { Change.UpsertPerson(it.copy(avatar = local.getValue(it.id))) }
        if (changes.isNotEmpty()) commit("Share avatars picked on this phone", changes)
        setMeta(META_AVATARS_SHARED, "1")
    }

    fun favorites(): Set<String> = q.favorites().executeAsList().toSet()

    fun setFavorite(recipeId: String, on: Boolean) = write { if (on) q.addFavorite(recipeId) else q.removeFavorite(recipeId) }

    /** (entry id, person id) pairs marked eaten in the range. */
    fun eaten(from: IsoDate, to: IsoDate): Set<Pair<String, String>> =
        q.eatenBetween(from, to).executeAsList().map { it.entry_id to it.person_id }.toSet()

    /**
     * Marks a meal eaten (or not) as a logged change, so it syncs to the household's other phones and can be undone.
     * A meal cooked ahead takes its container out of the fridge too (core's [Leftovers.eatenChanges]); unmarking puts it back.
     * With [catalog], a recipe that's ready to eat (kimchi from the jar) comes out of the Kitchen as it's eaten.
     */
    /** [share] is how much of a container the serving is when it comes from a box (calorie balancing; see [Balance.setEaten]). */
    fun setEaten(entry: PlanEntry, personId: String, on: Boolean, catalog: io.github.wellnoted.batchwise.core.food.FoodCatalog? = null, share: Double = 1.0): Long? {
        // The stored entry, so a cook since the screen loaded counts.
        val current = planEntry(entry.id) ?: entry
        val recipe = (current.source as? io.github.wellnoted.batchwise.core.household.MealSource.FromRecipe)?.let { recipe(it.recipeId) }
        val snapshot = Snapshot(
            library = BatchWiseDocument(recipes = listOfNotNull(recipe)),
            data = HouseholdData(
                household = household() ?: Household(),
                plan = listOf(current),
                inventory = inventory(),
                eaten = listOfNotNull(q.eatenMark(current.id, personId).executeAsOneOrNull()?.let { EatenMark(it.entry_id, it.person_id, it.date) }),
                ingredientMatches = confirmedMatches(),
            ),
        )
        // Core also marks a never-cooked recipe meal cooked that day, so its ingredients leave the shopping list.
        val changes = Leftovers.eatenChanges(current, personId, on, snapshot, catalog, share)
        val tookOut = changes.any { it is Change.AdjustInventory || it is Change.DeleteInventoryItem || it is Change.SetInventoryLevel }
        val ready = recipe?.prep == io.github.wellnoted.batchwise.core.recipe.PrepStyle.READY_TO_EAT
        val container = when {
            !tookOut -> ""
            ready -> " from the Kitchen"
            on -> " from a container"
            else -> ", container back"
        }
        return commit((if (on) "Ate ${current.occasionId} on ${current.date}" else "Hadn't eaten ${current.occasionId} on ${current.date}") + container, changes)
    }

    /**
     * Marks made before they synced lived only on this phone. Logs them once as changes so
     * the next sync shares them. Returns the log id, or null when there was nothing to share.
     */
    fun shareLocalEaten(): Long? {
        if (meta(META_EATEN_SHARED) != null) return null
        val marks = q.allEaten().executeAsList()
        setMeta(META_EATEN_SHARED, "1")
        if (marks.isEmpty()) return null
        return commit("Share Eaten marks from this phone", marks.map { Change.SetEaten(it.entry_id, it.person_id, it.date, true) })
    }

    // ---- Meta ----

    fun meta(key: String): String? = q.meta(key).executeAsOneOrNull()

    fun setMeta(key: String, value: String) = write { q.setMeta(key, value) }

    companion object {
        private val CHANGES = ListSerializer(Change.serializer())
        private val KEYS = ListSerializer(String.serializer())
        private val ADDS = ListSerializer(Double.serializer())
        private const val META_EATEN_SHARED = "eaten_shared"
        private const val META_AVATARS_SHARED = "avatars_shared"

        /** Meta key prefixes for server photos: the pointer from the server, and what this phone downloaded. */
        private const val PHOTO_SERVER = "photo-server:"
        private const val INVENTORY_PHOTO_SERVER = "inv-photo-server:"
        private const val ITEM_CATEGORY = "item-category:"
        private const val PHOTO_APPLIED = "photo-applied:"

        /** The recipe's title plus its ingredient names, each normalised like [IngredientMatcher.normalizeName]. */
        fun searchText(r: Recipe): String =
            (listOf(r.title) + r.ingredients.map { it.name }).joinToString(" ") { IngredientMatcher.normalizeName(it) }

        fun candidates(cs: List<Candidate>) = cs.map { StoredCandidate(it.foodId, it.name, it.score) }
    }
}
