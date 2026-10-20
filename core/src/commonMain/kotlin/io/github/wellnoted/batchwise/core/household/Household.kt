package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.food.MixedBatchSettings
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.planning.CompensationSettings
import io.github.wellnoted.batchwise.core.planning.DayTemplate
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.shopping.RoutingRules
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
) {
    fun person(id: String) = people.firstOrNull { it.id == id }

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
}
