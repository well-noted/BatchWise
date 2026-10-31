package io.github.wellnoted.batchwise.core.state

import io.github.wellnoted.batchwise.core.cart.CartPush
import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.household.WaterDay
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** The areas of data a change belongs to. Server tokens are scoped per domain. */
@Serializable
enum class Domain { RECIPES, PLAN, INVENTORY, HOUSEHOLD, LISTS }

/** Household-private state. The shareable library lives in [Snapshot.library]. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class HouseholdData(
    val household: Household = Household(),
    val plan: List<PlanEntry> = emptyList(),
    val inventory: List<InventoryItem> = emptyList(),
    /** What each shopping list has already sent to store carts. */
    val cartPushes: List<CartPush> = emptyList(),
    /** Confirmed ingredient name → food id choices, so each name is only asked about once. */
    val ingredientMatches: Map<String, String> = emptyMap(),
    /** Things to buy that no recipe asks for. */
    val extras: List<ExtraItem> = emptyList(),
    /** Planned meals people have said they ate, so every phone shows the same day. */
    val eaten: List<EatenMark> = emptyList(),
    /**
     * Recipe id → SHA-256 of its photo, for the photos the household has set. The bytes live
     * in the server's image store and each phone's cache, never in the snapshot.
     */
    val recipeImages: Map<String, String> = emptyMap(),
    /**
     * Inventory picture key (see [InventoryImages]) → SHA-256 of its photo, same store and phone
     * cache as [recipeImages]. Left out of the JSON when there are none, so older apps see no change.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val inventoryImages: Map<String, String> = emptyMap(),
    /**
     * A person's correction of an item's or food's store category: `item:<id>` / `food:<id>` (see
     * [io.github.wellnoted.batchwise.core.inventory.StoreCategories]) to a [io.github.wellnoted.batchwise.core.inventory.StoreCategory] id.
     * Left out of the JSON when there are none, so older apps see no change.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val itemCategories: Map<String, String> = emptyMap(),
    /** Drinks on the plan, each its own card on its day (see [PlannedDrink]). Left out of the JSON when there are none. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val drinks: List<PlannedDrink> = emptyList(),
    /** How many of each planned drink each person had: one record per person and drink. Left out when there are none. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val drinkCounts: List<DrinkCount> = emptyList(),
    /** The water each person logged, one record per person and day. No calories, no part of anyone's targets. Left out when there's none. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val water: List<WaterDay> = emptyList(),
)

/** [personId] ate plan entry [entryId], planned for [date] (kept so a day's marks can be found without the entry). */
@Serializable
data class EatenMark(val entryId: String, val personId: String, val date: String) {
    val key: String get() = "$entryId:$personId"
}

/**
 * Everything a household has: the same shape on the phone and on the server.
 * [Change]s are the only way to move from one snapshot to the next.
 */
data class Snapshot(val library: BatchWiseDocument = BatchWiseDocument(), val data: HouseholdData = HouseholdData())
