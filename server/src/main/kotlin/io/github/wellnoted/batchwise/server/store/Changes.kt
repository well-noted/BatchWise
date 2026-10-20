package io.github.wellnoted.batchwise.server.store

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.Schedule
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.SubstitutionFeedback
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.server.auth.Domain
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * One atomic edit to server data. Every write, from a person or an agent,
 * goes through a Change. That's what makes proposals, auditing and undo
 * uniform.
 */
@Serializable
sealed interface Change {
    val domain: Domain
    fun describe(): String
    fun apply(s: Snapshot): Snapshot

    @Serializable @SerialName("upsert_recipe")
    data class UpsertRecipe(val recipe: Recipe) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Save recipe '${recipe.title}' (${recipe.id})"
        override fun apply(s: Snapshot) = s.copy(library = s.library.copy(recipes = s.library.recipes.upsert(recipe) { it.id }))
    }

    @Serializable @SerialName("delete_recipe")
    data class DeleteRecipe(val id: String) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Delete recipe $id"
        override fun apply(s: Snapshot) = s.copy(library = s.library.copy(recipes = s.library.recipes.filterNot { it.id == id }))
    }

    @Serializable @SerialName("upsert_food")
    data class UpsertFood(val food: Food) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Save food '${food.name}' (${food.id})"
        override fun apply(s: Snapshot) = s.copy(library = s.library.copy(foods = s.library.foods.upsert(food) { it.id }))
    }

    @Serializable @SerialName("substitution_feedback")
    data class AddSubstitutionFeedback(val feedback: SubstitutionFeedback) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Rate substitution ${feedback.substitutionId}: ${feedback.rating}"
        override fun apply(s: Snapshot) =
            s.copy(library = s.library.copy(substitutionFeedback = s.library.substitutionFeedback + feedback))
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
        override fun apply(s: Snapshot): Snapshot {
            val key = IngredientMatcher.normalizeName(name)
            val recipes = s.library.recipes.map { r ->
                if (r.ingredients.none { it.foodId == null && IngredientMatcher.normalizeName(it.name) == key }) r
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
    }

    @Serializable @SerialName("upsert_plan_entry")
    data class UpsertPlanEntry(val entry: PlanEntry) : Change {
        override val domain get() = Domain.PLAN
        override fun describe() = "Plan ${entry.date} ${entry.occasionId}: ${entry.source} for ${entry.attendees.joinToString { it.personId }}"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(plan = s.data.plan.upsert(entry) { it.id }))
    }

    @Serializable @SerialName("delete_plan_entry")
    data class DeletePlanEntry(val id: String) : Change {
        override val domain get() = Domain.PLAN
        override fun describe() = "Remove plan entry $id"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(plan = s.data.plan.filterNot { it.id == id }))
    }

    @Serializable @SerialName("upsert_inventory_item")
    data class UpsertInventoryItem(val item: InventoryItem) : Change {
        override val domain get() = Domain.INVENTORY
        override fun describe() = "Inventory: ${item.name} ${item.quantity?.let { "${it.amount} ${it.unit}" } ?: ""}".trim()
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(inventory = s.data.inventory.upsert(item) { it.id }))
    }

    @Serializable @SerialName("delete_inventory_item")
    data class DeleteInventoryItem(val id: String) : Change {
        override val domain get() = Domain.INVENTORY
        override fun describe() = "Remove inventory item $id"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(inventory = s.data.inventory.filterNot { it.id == id }))
    }

    @Serializable @SerialName("upsert_person")
    data class UpsertPerson(val person: Person) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Save person '${person.name}' (${person.kind})"
        override fun apply(s: Snapshot) =
            s.copy(data = s.data.copy(household = s.data.household.copy(people = s.data.household.people.upsert(person) { it.id })))
    }

    @Serializable @SerialName("set_schedule")
    data class SetSchedule(val personId: String, val schedule: Schedule) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Set day schedule for $personId"
        override fun apply(s: Snapshot) =
            s.copy(data = s.data.copy(household = s.data.household.copy(schedules = s.data.household.schedules + (personId to schedule))))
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
    }

    @Serializable @SerialName("route_food")
    data class RouteFood(val foodId: String, val storeId: String) : Change {
        override val domain get() = Domain.LISTS
        override fun describe() = "Always buy $foodId at $storeId"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            return s.copy(data = s.data.copy(household = h.copy(routing = h.routing.copy(byFood = h.routing.byFood + (foodId to storeId)))))
        }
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

@Serializable
data class AuditEvent(
    val at: String,
    val actorId: String,
    val actorName: String,
    val summary: String,
    val changes: List<String>,
    val proposalId: String? = null,
)
