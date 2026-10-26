package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.food.MixedBatchSettings
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.planning.CompensationSettings
import io.github.wellnoted.batchwise.core.planning.DayTemplate
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.shopping.RoutingRules
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.shopping.Store
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** An ISO-8601 calendar date (`2026-10-19`). ISO strings sort chronologically. */
typealias IsoDate = String

private val ISO_DATE = Regex("""^\d{4}-\d{2}-\d{2}$""")

fun requireIsoDate(d: String): IsoDate = d.also { require(ISO_DATE.matches(it)) { "expected yyyy-MM-dd, got '$it'" } }

@Serializable
data class Attendee(val personId: String, val servings: Double = 1.0)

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

@Serializable
data class PlanEntry(
    val id: String,
    val date: IsoDate,
    val occasionId: String,
    val source: MealSource,
    val attendees: List<Attendee>,
    val note: String? = null,
) {
    init {
        requireIsoDate(date)
    }

    companion object {
        /** The id the phone and agents both use, so planning the same people in the same slot replaces the entry. */
        fun idFor(date: IsoDate, occasionId: String, personIds: List<String>) = "$date:$occasionId:${personIds.sorted().joinToString("+")}"

        fun ofRecipe(date: IsoDate, occasionId: String, recipeId: String, attendees: List<Attendee>) =
            PlanEntry(idFor(date, occasionId, attendees.map { it.personId }), date, occasionId, MealSource.FromRecipe(recipeId), attendees)
    }
}

@Serializable
enum class StorageLocation { FRIDGE, FREEZER, PANTRY, OTHER }

@Serializable
data class InventoryItem(
    val id: String,
    val name: String,
    val foodId: String? = null,
    val quantity: Quantity? = null,
    val location: StorageLocation = StorageLocation.PANTRY,
    val expires: IsoDate? = null,
    /** Set for batch-cook leftovers: the recipe this container came from. */
    val recipeId: String? = null,
    val note: String? = null,
)

/** Which day template each person follows: a default plus per-date overrides. */
@Serializable
data class Schedule(
    val defaultTemplateId: String = DayTemplate.STANDARD.id,
    val byDate: Map<IsoDate, String> = emptyMap(),
) {
    fun templateIdFor(date: IsoDate) = byDate[date] ?: defaultTemplateId
}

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
