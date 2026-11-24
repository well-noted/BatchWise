package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.inventory.BatchInfo
import io.github.wellnoted.batchwise.core.food.MixedBatchSettings
import io.github.wellnoted.batchwise.core.inventory.Process
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.planning.CompensationSettings
import io.github.wellnoted.batchwise.core.planning.DayTemplate
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.shopping.RoutingRules
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.shopping.Store
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** An ISO-8601 calendar date (`2026-10-19`). ISO strings sort chronologically. */
typealias IsoDate = String

private val ISO_DATE = Regex("""^\d{4}-\d{2}-\d{2}$""")

fun requireIsoDate(d: String): IsoDate = d.also { require(ISO_DATE.matches(it)) { "expected yyyy-MM-dd, got '$it'" } }

/**
 * One person at a planned meal. [servings] multiplies their target-sized
 * portion: 1.5 is half as much again of everything.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Attendee(
    val personId: String,
    val servings: Double = 1.0,
    /**
     * What this person actually had of single ingredients, when it differs
     * from their portion: 4 eggs where the portion had 3. Keyed by the
     * ingredient's position in the recipe's ingredient list, as a string
     * ("0" is the first line; see [PortionAmounts]). Each amount is the
     * total they ate of that line: it replaces the portion's amount and
     * isn't multiplied by [servings]. Lines not listed keep the portion's
     * amounts, times [servings]. Left out of the JSON when empty, so
     * entries look the same to apps that don't know about it.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val amounts: Map<String, Quantity> = emptyMap(),
    /**
     * A fixed share of the recipe's whole yield (0.5 is half the pizza),
     * instead of a portion sized to the occasion's calories. It bypasses the
     * portion solver: they get that much of the recipe as written, its real
     * calories and nutrients count in the day, and nothing is taken from the
     * occasion's other meals, so the day may end over target. [servings] still
     * multiplies it. Left out of the JSON when null.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val share: Double? = null,
) {
    init {
        require(share == null || (share > 0 && share.isFinite())) { "a share of a recipe is more than 0" }
    }
}

/** Where an eating occasion's food comes from. */
@Serializable
sealed interface MealSource {
    /** Cooked from a recipe, possibly in a batch session. */
    @Serializable
    @SerialName("recipe")
    data class FromRecipe(val recipeId: String) : MealSource

    /** A container already in the fridge or freezer. */
    @Serializable
    @SerialName("leftover")
    data class Leftover(val inventoryItemId: String) : MealSource

    /** Eating out, or anything not cooked from a recipe. */
    @Serializable
    @SerialName("external")
    data class External(val name: String, val nutrients: Nutrients? = null) : MealSource

    @Serializable
    @SerialName("skip")
    data object Skip : MealSource
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PlanEntry(
    val id: String,
    val date: IsoDate,
    val occasionId: String,
    val source: MealSource,
    val attendees: List<Attendee>,
    val note: String? = null,
    /**
     * When its recipe was cooked, e.g. in a prep session the Sunday before.
     * A cooked meal's ingredients are already used, so shopping lists leave
     * it out; on a later day it's eaten from its leftover containers.
     */
    val cookedOn: IsoDate? = null,
    /**
     * How big a part of the occasion's calorie target this meal is when the
     * occasion has several meals for the same person: its weight over the
     * weights of those meals. Equal weights (the default) split it evenly.
     * Meals eaten as a fixed share ([Attendee.share]) take no part of it.
     * Left out of the JSON when 1.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val weight: Double = 1.0,
    /**
     * The trip this meal belongs to, or null for the household at home. Stamped when the meal is saved
     * from who is eating it ([Trips.stamp]) so it stays on that trip's plan after the trip ends. Left out
     * of the JSON while null, so older apps see no change.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val tripId: String? = null,
) {
    init {
        require(weight > 0 && weight.isFinite()) { "a meal's weight is more than 0" }
        requireIsoDate(date)
        cookedOn?.let(::requireIsoDate)
    }

    /** Cooked ahead, so it's eaten from a container rather than straight from the pan. */
    val fromContainer: Boolean get() = cookedOn != null && cookedOn < date

    companion object {
        /**
         * The id of the first meal for these people at an occasion. Further
         * meals in the same slot get a suffix from [freeId], so ids saved
         * before an occasion could hold several meals stay as they are.
         */
        fun idFor(date: IsoDate, occasionId: String, personIds: List<String>) = "$date:$occasionId:${personIds.sorted().joinToString("+")}"

        /** [base] when nothing in [taken] has it, else [base] with `~2`, `~3`, ... for the first that's free. */
        fun freeId(base: String, taken: Collection<String>): String {
            if (base !in taken) return base
            var n = 2
            while ("$base~$n" in taken) n++
            return "$base~$n"
        }

        fun ofRecipe(date: IsoDate, occasionId: String, recipeId: String, attendees: List<Attendee>) =
            PlanEntry(idFor(date, occasionId, attendees.map { it.personId }), date, occasionId, MealSource.FromRecipe(recipeId), attendees)
    }
}

@Serializable
enum class StorageLocation { FRIDGE, FREEZER, PANTRY, OTHER }

/** How much is left, the way people say it. Nobody weighs what's in an open jar. */
@Serializable
enum class StockLevel {
    /** As counted, nothing opened. */
    IN_STOCK,

    /** One unit has been opened and part of it used. The count includes it. */
    OPENED,

    /** Nearly gone: time to buy more. */
    LOW,

    /** None left. The item stays, so it can be restocked or put on the list. */
    OUT,
}

/**
 * Something in the fridge, freezer or pantry. Counts are whole units
 * ("2 cans", "1 box") with a [level] for partly used ones. Nobody needs to
 * weigh anything; a measured [quantity] ("500 g") is there for people who do.
 * Dates are stamped by the app ([added], [opened], [storedOn]), never asked
 * for; [io.github.wellnoted.batchwise.core.inventory.ShelfLife] estimates the
 * use-by date from them unless [expires] gives one.
 */
@Serializable
data class InventoryItem(
    val id: String,
    val name: String,
    val foodId: String? = null,
    /** How many units (2 CAN, 1 ITEM, 3 containers), or a measured amount. Null when nobody counted. */
    val quantity: Quantity? = null,
    val location: StorageLocation = StorageLocation.PANTRY,
    /**
     * The storage area it sits in (see [StorageArea]). Null means the default area of its [location], which is
     * what old data and older phones write. [location] is always the area's type; it drives use-by estimates and freezing.
     */
    val areaId: String? = null,
    /** A use-by date someone gave: printed on the pack, or a correction. It overrides the estimate. */
    val expires: IsoDate? = null,
    /** Set for batch-cook leftovers: the recipe this container came from. */
    val recipeId: String? = null,
    val note: String? = null,
    val level: StockLevel = StockLevel.IN_STOCK,
    /** The size of one unit when [quantity] is a count (one can holds 15 OZ), so counts offset recipe needs. */
    val unitSize: Quantity? = null,
    /** When it came into the house: bought, cooked or given. */
    val added: IsoDate? = null,
    /** When it went into its [location], if later than [added]: frozen, or thawed. */
    val storedOn: IsoDate? = null,
    /** When it was opened. Opened food keeps for less time. */
    val opened: IsoDate? = null,
    /** True when [expires] is someone's estimate (an agent's), not a printed date or a correction. */
    val expiresEstimated: Boolean = false,
    /** When a person last confirmed it's still there. */
    val checked: IsoDate? = null,
    /** Leftovers: whose portions these containers hold (sized to them). Null means anyone's. */
    val personId: String? = null,
    /** Leftovers: grams in one container, when the batch was weighed. */
    val portionGrams: Double? = null,
    /** Leftovers: the batch this came from (its weight, and whether it all sits in this one container), when known. See [io.github.wellnoted.batchwise.core.inventory.BatchShare]. */
    val batch: BatchInfo? = null,
    /**
     * Leftovers: several portions stored together in this one container, as they were put in (whose, and what each weighs).
     * [quantity] is how many are still in it. Null for an ordinary container. See [io.github.wellnoted.batchwise.core.inventory.Containers].
     */
    val together: List<io.github.wellnoted.batchwise.core.inventory.PackedPortion>? = null,
    /** The product's barcode, so scanning another one adds to this item. */
    val barcode: String? = null,
    /** A regular: it goes on the shopping list when it's low or out. */
    val restock: Boolean = false,
    /**
     * Set for something the household is making over days or weeks (a
     * ferment, a cure, a sourdough starter): its stages, log and next step.
     * Once finished it stays as the batch's history, and the item is ordinary
     * stock dated the day it was finished.
     */
    val process: Process? = null,
) {
    val isLeftover: Boolean get() = recipeId != null

    /** Being made, or kept going like a starter: not finished or discarded. */
    val processActive: Boolean get() = process?.active == true

    /**
     * Not ready to use: being made, in a stage that ends. Shopping, cooking,
     * use-by dates and checks leave it alone. A starter that's kept going
     * ([Process.ongoing]) is usable.
     */
    val inProgress: Boolean get() = processActive && !process!!.ongoing

    /** The day its current storage clock started. */
    val since: IsoDate? get() = storedOn ?: added

    /** Whole units on hand, or null when it's measured or not counted. */
    val count: Double? get() = quantity?.takeIf { it.unit.dimension == Dimension.COUNT }?.amount

    /** This item after taking [by] units out (negative) or putting them in, in its own unit. See [io.github.wellnoted.batchwise.core.state.Change.AdjustInventory]. */
    fun adjusted(by: Double): InventoryItem {
        val q = quantity
        if (q == null) {
            return if (by > 0) copy(quantity = Quantity(roundAmount(by), MeasureUnit.ITEM), level = if (level == StockLevel.OUT) StockLevel.IN_STOCK else level) else this
        }
        val amount = roundAmount((q.amount + by).coerceAtLeast(0.0))
        val next = when {
            amount <= 0.0 -> StockLevel.OUT
            level == StockLevel.OUT -> StockLevel.IN_STOCK
            else -> level
        }
        return copy(quantity = q.copy(amount = amount), level = next, opened = if (next == StockLevel.OUT) null else opened)
    }

    /**
     * This item at [to], said on [on]. Opening stamps the opened date; out
     * empties a counted item and anything else brings an empty one back to one
     * unit, so the count and the level never disagree.
     */
    fun withLevel(to: StockLevel, on: IsoDate): InventoryItem {
        val q = quantity
        val empty = q != null && q.amount <= 0.0
        return when (to) {
            StockLevel.OUT -> copy(level = to, opened = null, quantity = q?.copy(amount = 0.0))
            StockLevel.OPENED -> copy(level = to, opened = opened ?: on, quantity = if (empty) q!!.copy(amount = 1.0) else q)
            StockLevel.LOW -> copy(level = to, quantity = if (empty) q!!.copy(amount = 1.0) else q)
            StockLevel.IN_STOCK -> copy(level = to, opened = null, quantity = if (empty) q!!.copy(amount = 1.0) else q)
        }
    }

    companion object {
        /** Amounts kept to six decimals, so 0.1 + 0.2 doesn't leave dust behind. */
        fun roundAmount(x: Double): Double = kotlin.math.round(x * 1e6) / 1e6
    }
}

/** Which day template each person follows: a default plus per-date overrides. */
@Serializable
data class Schedule(
    val defaultTemplateId: String = DayTemplate.STANDARD.id,
    val byDate: Map<IsoDate, String> = emptyMap(),
) {
    fun templateIdFor(date: IsoDate) = byDate[date] ?: defaultTemplateId
}

/**
 * A store category as the household sees it: a built-in one (its [id] is a
 * [io.github.wellnoted.batchwise.core.inventory.StoreCategory] name, so it can be renamed, given another emoji,
 * reordered or hidden but not removed) or one the household made (`cat-<slug>`). A hidden category is not offered
 * as a chip or a choice while it is empty; items that belong in it stay in it.
 */
@Serializable
data class StoreCategoryDef(val id: String, val name: String, val emoji: String, val hidden: Boolean = false) {
    init {
        require(id.startsWith("cat-") || io.github.wellnoted.batchwise.core.inventory.StoreCategory.entries.any { it.name == id }) { "unknown category id: $id" }
    }
    val builtIn: Boolean get() = !id.startsWith("cat-")
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class Household(
    val people: List<Person> = emptyList(),
    val schedules: Map<String, Schedule> = emptyMap(),
    val dayTemplates: List<DayTemplate> = DayTemplate.PRESETS,
    val stores: List<Store> = listOf(Store("walmart", "Walmart", cartProviderId = "walmart")),
    val routing: RoutingRules = RoutingRules(defaultStoreId = "walmart"),
    val products: List<Product> = emptyList(),
    val mixedBatch: MixedBatchSettings = MixedBatchSettings(),
    val compensation: CompensationSettings = CompensationSettings(),
    /** Words that rule a recipe out of generated plans ("mushroom", "olives"), lowercase. */
    val dislikes: List<String> = emptyList(),
    /**
     * Assistants' changes apply at once instead of waiting for approval. Still
     * audited and undoable. Only a household device can switch it.
     */
    val autoApprove: Boolean = false,
    /**
     * The household's named storage areas. Empty means nobody has made any yet: the four default areas apply
     * (see [StorageAreas.list]), and the first change to the list writes them out together with the new one.
     */
    val storageAreas: List<StorageArea> = emptyList(),
    /**
     * The household's store categories in display order. Empty means nobody has changed them: the built-in
     * eighteen apply (see [io.github.wellnoted.batchwise.core.inventory.CategoryList.list]), and the first
     * change writes them out together with the new one. Left out of the JSON while empty, so older apps see no change.
     */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val storeCategories: List<StoreCategoryDef> = emptyList(),
    /**
     * The household's IANA time zone ("America/Phoenix"), which decides what "today" is for dates the server stamps.
     * Null until set: the server then uses its own zone, else UTC. Stored dates are never reinterpreted.
     */
    val timeZone: String? = null,
    /**
     * The household would rather cook dried beans than buy canned. Off means no prompts at all. On, a planned
     * recipe that needs beans with none cooked at home produces an upcoming prep item
     * ([io.github.wellnoted.batchwise.core.inventory.UpcomingPrep]), and shopping lists don't add canned beans
     * that a home-cooked batch can cover ([io.github.wellnoted.batchwise.core.inventory.HomemadeBeans]).
     */
    val homemadeBeans: Boolean = false,
    /**
     * The household's cooking equipment, which prep sessions are timed around (see [io.github.wellnoted.batchwise.core.cooking.kitchenSetup]).
     * Empty until someone lists it, when the standard kitchen is assumed; left out of the JSON then, so older apps see no change.
     */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val appliances: List<io.github.wellnoted.batchwise.core.cooking.Appliance> = emptyList(),
    /** Always cook dried beans and lentils in the Instant Pot (only meaningful with one in [appliances]). */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val instantPotBeans: Boolean = false,
) {
    fun person(id: String) = people.firstOrNull { it.id == id }

    /**
     * Every store the household uses: [stores], plus any store id a routing
     * rule, product or the default names without a listed store (named from
     * its id). Doesn't include the "home" pseudo-store.
     */
    fun knownStores(): List<Store> {
        val used = (listOf(routing.defaultStoreId) + routing.byFood.values + products.map { it.storeId })
            .distinct().filter { id -> id != ShoppingListBuilder.HOME_STORE && stores.none { it.id == id } }
        return stores + used.map { id -> Store(id, id.split('-', '_').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }) }
    }

    /** Food ids always bought at each store (from routing rules), plus the ones kept at home. */
    fun foodsByStore(): Map<String, List<String>> {
        val home = ShoppingListBuilder.HOME_STORE
        val byStore = routing.byFood.entries.groupBy({ it.value }, { it.key }).toMutableMap()
        byStore[home] = (byStore[home].orEmpty() + products.filter { it.storeId == home }.map { it.foodId }).distinct()
        return byStore
    }

    /**
     * The combined kcal household members (not guests or friends) get at one
     * occasion. It's a natural "one serving" size for recipes imported without a
     * real yield. Returns null when there are no members.
     */
    fun memberOccasionKcal(date: IsoDate, occasionId: String = "dinner"): Double? {
        val members = people.filter { it.kind == PersonKind.MEMBER }
        if (members.isEmpty()) return null
        return members.sumOf { p -> templateFor(p.id, date).occasionTargets(p.dailyTarget())[occasionId]?.kcal ?: (p.dailyKcal() * 0.30) }
    }

    fun templateFor(personId: String, date: IsoDate): DayTemplate {
        val id = (schedules[personId] ?: Schedule()).templateIdFor(date)
        return dayTemplates.firstOrNull { it.id == id } ?: DayTemplate.STANDARD
    }

    companion object {
        /** [words] as stored in [dislikes]: trimmed, lowercase, without blanks or repeats. */
        fun cleanDislikes(words: List<String>): List<String> =
            words.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
    }
}
