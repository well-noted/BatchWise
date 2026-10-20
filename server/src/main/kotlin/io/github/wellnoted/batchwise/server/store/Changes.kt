package io.github.wellnoted.batchwise.server.store

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.Schedule
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.SubstitutionFeedback
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.server.auth.Domain
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * One atomic edit to server data. Every write, from a person, an agent or a
 * syncing device, goes through a Change. That's what makes proposals,
 * auditing, undo and sync uniform.
 *
 * Every change can name the records it touches ([keys]), which is used for
 * undo safety and sync conflicts. It can also produce its exact inverse from
 * the state just before it ran ([inverse]).
 */
@Serializable
sealed interface Change {
    val domain: Domain
    fun describe(): String
    fun apply(s: Snapshot): Snapshot

    /** Record keys like `recipe:abc`, evaluated against the state before the change. */
    fun keys(before: Snapshot): Set<String>

    /** Changes that restore [before] once this change has been applied to it. */
    fun inverse(before: Snapshot): List<Change>

    @Serializable @SerialName("upsert_recipe")
    data class UpsertRecipe(val recipe: Recipe) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Save recipe '${recipe.title}' (${recipe.id})"
        override fun apply(s: Snapshot) = s.copy(library = s.library.copy(recipes = s.library.recipes.upsert(recipe) { it.id }))
        override fun keys(before: Snapshot) = setOf("recipe:${recipe.id}")
        override fun inverse(before: Snapshot) =
            listOf(before.library.recipes.firstOrNull { it.id == recipe.id }?.let(::UpsertRecipe) ?: DeleteRecipe(recipe.id))
    }

    @Serializable @SerialName("delete_recipe")
    data class DeleteRecipe(val id: String) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Delete recipe $id"
        override fun apply(s: Snapshot) = s.copy(library = s.library.copy(recipes = s.library.recipes.filterNot { it.id == id }))
        override fun keys(before: Snapshot) = setOf("recipe:$id")
        override fun inverse(before: Snapshot) = listOfNotNull(before.library.recipes.firstOrNull { it.id == id }?.let(::UpsertRecipe))
    }

    @Serializable @SerialName("upsert_food")
    data class UpsertFood(val food: Food) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Save food '${food.name}' (${food.id})"
        override fun apply(s: Snapshot) = s.copy(library = s.library.copy(foods = s.library.foods.upsert(food) { it.id }))
        override fun keys(before: Snapshot) = setOf("food:${food.id}")
        override fun inverse(before: Snapshot) =
            listOf(before.library.foods.firstOrNull { it.id == food.id }?.let(::UpsertFood) ?: DeleteFood(food.id))
    }

    @Serializable @SerialName("delete_food")
    data class DeleteFood(val id: String) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Delete food $id"
        override fun apply(s: Snapshot) = s.copy(library = s.library.copy(foods = s.library.foods.filterNot { it.id == id }))
        override fun keys(before: Snapshot) = setOf("food:$id")
        override fun inverse(before: Snapshot) = listOfNotNull(before.library.foods.firstOrNull { it.id == id }?.let(::UpsertFood))
    }

    @Serializable @SerialName("substitution_feedback")
    data class AddSubstitutionFeedback(val feedback: SubstitutionFeedback) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Rate substitution ${feedback.substitutionId}: ${feedback.rating}"
        override fun apply(s: Snapshot) =
            s.copy(library = s.library.copy(substitutionFeedback = s.library.substitutionFeedback + feedback))
        override fun keys(before: Snapshot) = setOf("substitution:${feedback.substitutionId}")
        override fun inverse(before: Snapshot) = listOf(RemoveSubstitutionFeedback(feedback))
    }

    @Serializable @SerialName("remove_substitution_feedback")
    data class RemoveSubstitutionFeedback(val feedback: SubstitutionFeedback) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Remove a rating of substitution ${feedback.substitutionId}"
        override fun apply(s: Snapshot): Snapshot {
            val list = s.library.substitutionFeedback
            val i = list.lastIndexOf(feedback)
            return if (i < 0) s else s.copy(library = s.library.copy(substitutionFeedback = list.filterIndexed { j, _ -> j != i }))
        }
        override fun keys(before: Snapshot) = setOf("substitution:${feedback.substitutionId}")
        override fun inverse(before: Snapshot) = if (feedback in before.library.substitutionFeedback) listOf(AddSubstitutionFeedback(feedback)) else emptyList()
    }

    /**
     * Remember that an ingredient name means a food, and apply it to every
     * recipe line with that name that has no food yet. [role] is the food's
     * default role, used for lines still at the import default (FLAVOR).
     */
    @Serializable @SerialName("remember_match")
    data class RememberMatch(val name: String, val foodId: String, val foodName: String, val role: Role) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Match '$name' → $foodName ($foodId)"
        private val key get() = IngredientMatcher.normalizeName(name)
        private fun touched(s: Snapshot) =
            s.library.recipes.filter { r -> r.ingredients.any { it.foodId == null && IngredientMatcher.normalizeName(it.name) == key } }

        override fun apply(s: Snapshot): Snapshot {
            val ids = touched(s).map { it.id }.toSet()
            val recipes = s.library.recipes.map { r ->
                if (r.id !in ids) r
                else r.copy(ingredients = r.ingredients.map { ing ->
                    if (ing.foodId == null && IngredientMatcher.normalizeName(ing.name) == key)
                        ing.copy(foodId = foodId, role = if (ing.role == Role.FLAVOR) role else ing.role)
                    else ing
                })
            }
            return s.copy(
                library = s.library.copy(recipes = recipes),
                data = s.data.copy(ingredientMatches = s.data.ingredientMatches + (key to foodId)),
            )
        }
        override fun keys(before: Snapshot) = setOf("match:$key") + touched(before).map { "recipe:${it.id}" }
        override fun inverse(before: Snapshot) =
            listOf(SetMatchMemory(name, before.data.ingredientMatches[key])) + touched(before).map(::UpsertRecipe)
    }

    /** Sets or clears ([foodId] = null) a remembered ingredient match without touching recipes. */
    @Serializable @SerialName("set_match_memory")
    data class SetMatchMemory(val name: String, val foodId: String?) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = if (foodId == null) "Forget match for '$name'" else "Remember '$name' → $foodId"
        private val key get() = IngredientMatcher.normalizeName(name)
        override fun apply(s: Snapshot) = s.copy(
            data = s.data.copy(ingredientMatches = if (foodId == null) s.data.ingredientMatches - key else s.data.ingredientMatches + (key to foodId)),
        )
        override fun keys(before: Snapshot) = setOf("match:$key")
        override fun inverse(before: Snapshot) = listOf(SetMatchMemory(name, before.data.ingredientMatches[key]))
    }

    @Serializable @SerialName("upsert_plan_entry")
    data class UpsertPlanEntry(val entry: PlanEntry) : Change {
        override val domain get() = Domain.PLAN
        override fun describe() = "Plan ${entry.date} ${entry.occasionId}: ${entry.source} for ${entry.attendees.joinToString { it.personId }}"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(plan = s.data.plan.upsert(entry) { it.id }))
        override fun keys(before: Snapshot) = setOf("plan:${entry.id}")
        override fun inverse(before: Snapshot) =
            listOf(before.data.plan.firstOrNull { it.id == entry.id }?.let(::UpsertPlanEntry) ?: DeletePlanEntry(entry.id))
    }

    @Serializable @SerialName("delete_plan_entry")
    data class DeletePlanEntry(val id: String) : Change {
        override val domain get() = Domain.PLAN
        override fun describe() = "Remove plan entry $id"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(plan = s.data.plan.filterNot { it.id == id }))
        override fun keys(before: Snapshot) = setOf("plan:$id")
        override fun inverse(before: Snapshot) = listOfNotNull(before.data.plan.firstOrNull { it.id == id }?.let(::UpsertPlanEntry))
    }

    @Serializable @SerialName("upsert_inventory_item")
    data class UpsertInventoryItem(val item: InventoryItem) : Change {
        override val domain get() = Domain.INVENTORY
        override fun describe() = "Inventory: ${item.name} ${item.quantity?.let { "${it.amount} ${it.unit}" } ?: ""}".trim()
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(inventory = s.data.inventory.upsert(item) { it.id }))
        override fun keys(before: Snapshot) = setOf("inventory:${item.id}")
        override fun inverse(before: Snapshot) =
            listOf(before.data.inventory.firstOrNull { it.id == item.id }?.let(::UpsertInventoryItem) ?: DeleteInventoryItem(item.id))
    }

    @Serializable @SerialName("delete_inventory_item")
    data class DeleteInventoryItem(val id: String) : Change {
        override val domain get() = Domain.INVENTORY
        override fun describe() = "Remove inventory item $id"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(inventory = s.data.inventory.filterNot { it.id == id }))
        override fun keys(before: Snapshot) = setOf("inventory:$id")
        override fun inverse(before: Snapshot) = listOfNotNull(before.data.inventory.firstOrNull { it.id == id }?.let(::UpsertInventoryItem))
    }

    @Serializable @SerialName("upsert_person")
    data class UpsertPerson(val person: Person) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Save person '${person.name}' (${person.kind})"
        override fun apply(s: Snapshot) =
            s.copy(data = s.data.copy(household = s.data.household.copy(people = s.data.household.people.upsert(person) { it.id })))
        override fun keys(before: Snapshot) = setOf("person:${person.id}")
        override fun inverse(before: Snapshot) =
            listOf(before.data.household.person(person.id)?.let(::UpsertPerson) ?: DeletePerson(person.id))
    }

    @Serializable @SerialName("delete_person")
    data class DeletePerson(val id: String) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Remove person $id"
        override fun apply(s: Snapshot) =
            s.copy(data = s.data.copy(household = s.data.household.copy(people = s.data.household.people.filterNot { it.id == id })))
        override fun keys(before: Snapshot) = setOf("person:$id")
        override fun inverse(before: Snapshot) = listOfNotNull(before.data.household.person(id)?.let(::UpsertPerson))
    }

    /** Sets a person's day schedule, or removes it when [schedule] is null. */
    @Serializable @SerialName("set_schedule")
    data class SetSchedule(val personId: String, val schedule: Schedule?) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Set day schedule for $personId"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            val next = if (schedule == null) h.schedules - personId else h.schedules + (personId to schedule)
            return s.copy(data = s.data.copy(household = h.copy(schedules = next)))
        }
        override fun keys(before: Snapshot) = setOf("schedule:$personId")
        override fun inverse(before: Snapshot) = listOf(SetSchedule(personId, before.data.household.schedules[personId]))
    }

    @Serializable @SerialName("upsert_product")
    data class UpsertProduct(val product: Product) : Change {
        override val domain get() = Domain.LISTS
        override fun describe() = "Map ${product.foodId} → ${product.name} at ${product.storeId}"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            val others = h.products.filterNot { it.foodId == product.foodId && it.storeId == product.storeId }
            return s.copy(data = s.data.copy(household = h.copy(products = others + product)))
        }
        override fun keys(before: Snapshot) = setOf("product:${product.storeId}:${product.foodId}")
        override fun inverse(before: Snapshot) = listOf(
            before.data.household.products.firstOrNull { it.foodId == product.foodId && it.storeId == product.storeId }
                ?.let(::UpsertProduct) ?: DeleteProduct(product.foodId, product.storeId),
        )
    }

    @Serializable @SerialName("delete_product")
    data class DeleteProduct(val foodId: String, val storeId: String) : Change {
        override val domain get() = Domain.LISTS
        override fun describe() = "Unmap $foodId at $storeId"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            return s.copy(data = s.data.copy(household = h.copy(products = h.products.filterNot { it.foodId == foodId && it.storeId == storeId })))
        }
        override fun keys(before: Snapshot) = setOf("product:$storeId:$foodId")
        override fun inverse(before: Snapshot) = listOfNotNull(
            before.data.household.products.firstOrNull { it.foodId == foodId && it.storeId == storeId }?.let(::UpsertProduct),
        )
    }

    /** Always buy [foodId] at [storeId]. Null removes the rule. */
    @Serializable @SerialName("route_food")
    data class RouteFood(val foodId: String, val storeId: String?) : Change {
        override val domain get() = Domain.LISTS
        override fun describe() = if (storeId == null) "Stop routing $foodId" else "Always buy $foodId at $storeId"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            val byFood = if (storeId == null) h.routing.byFood - foodId else h.routing.byFood + (foodId to storeId)
            return s.copy(data = s.data.copy(household = h.copy(routing = h.routing.copy(byFood = byFood))))
        }
        override fun keys(before: Snapshot) = setOf("route:$foodId")
        override fun inverse(before: Snapshot) = listOf(RouteFood(foodId, before.data.household.routing.byFood[foodId]))
    }
}

private fun <T> List<T>.upsert(item: T, key: (T) -> String): List<T> {
    val k = key(item)
    val i = indexOfFirst { key(it) == k }
    return if (i < 0) this + item else toMutableList().also { it[i] = item }
}

@Serializable
enum class ProposalStatus { PENDING, APPROVED, REJECTED }

@Serializable
data class Proposal(
    val id: String,
    val actorId: String,
    val actorName: String,
    val summary: String,
    val changes: List<Change>,
    val status: ProposalStatus = ProposalStatus.PENDING,
    val createdAt: String,
    val decidedAt: String? = null,
    val decidedBy: String? = null,
)

/**
 * One applied batch of changes. It's the audit log, the undo record and the
 * sync feed in one: [seq] increases by one per event, [applied] holds the
 * changes exactly as applied, and [inverse] reverses them.
 */
@Serializable
data class AuditEvent(
    val at: String,
    val actorId: String,
    val actorName: String,
    val summary: String,
    /** Human-readable descriptions of [applied]. */
    val changes: List<String>,
    val proposalId: String? = null,
    val id: String = "",
    val seq: Long = 0,
    val applied: List<Change> = emptyList(),
    val inverse: List<Change> = emptyList(),
    val keys: List<String> = emptyList(),
    /** Set when this event undid another one. */
    val undoOf: String? = null,
    /** The device that originated the change, for sync. Null for server-side writes. */
    val deviceId: String? = null,
)
