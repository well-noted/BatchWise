package io.github.wellnoted.batchwise.core.state

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.Schedule
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.SubstitutionFeedback
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.shopping.Store
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/**
 * One atomic edit to household data. Every write, on the phone or the server,
 * from a person, an agent or a syncing device, goes through a Change. That's
 * what makes proposals, auditing, undo and sync uniform. A phone records its
 * local edits as Changes, and syncing is sending them.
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
    data class UpsertRecipe(val recipe: Recipe, val position: Int? = null) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Save recipe '${recipe.title}' (${recipe.id})"
        override fun apply(s: Snapshot) = s.copy(library = s.library.copy(recipes = s.library.recipes.upsert(recipe, position) { it.id }))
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
        override fun inverse(before: Snapshot) = before.library.recipes.restore { it.id == id }.map { (r, i) -> UpsertRecipe(r, i) }
    }

    /**
     * Points a recipe at its photo by the SHA-256 of the image bytes (see [ImageHash]), or clears
     * it when [sha256] is null. A pointer of its own rather than [Recipe.imageRef], which holds
     * where an import found a picture and would be overwritten by any whole-recipe edit.
     */
    @Serializable @SerialName("set_recipe_image")
    data class SetRecipeImage(val recipeId: String, val sha256: String?) : Change {
        init {
            require(sha256 == null || ImageHash.isValid(sha256)) { "sha256 must be 64 lowercase hex characters" }
        }
        override val domain get() = Domain.RECIPES
        override fun describe() = if (sha256 == null) "Remove the photo of recipe $recipeId" else "Set the photo of recipe $recipeId"
        override fun apply(s: Snapshot): Snapshot {
            val images = if (sha256 == null) s.data.recipeImages - recipeId else s.data.recipeImages + (recipeId to sha256)
            return s.copy(data = s.data.copy(recipeImages = images))
        }
        override fun keys(before: Snapshot) = setOf("recipe-image:$recipeId")
        override fun inverse(before: Snapshot) = listOf(SetRecipeImage(recipeId, before.data.recipeImages[recipeId]))
    }

    @Serializable @SerialName("upsert_food")
    data class UpsertFood(val food: Food, val position: Int? = null) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Save food '${food.name}' (${food.id})"
        override fun apply(s: Snapshot) = s.copy(library = s.library.copy(foods = s.library.foods.upsert(food, position) { it.id }))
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
        override fun inverse(before: Snapshot) = before.library.foods.restore { it.id == id }.map { (f, i) -> UpsertFood(f, i) }
    }

    @Serializable @SerialName("substitution_feedback")
    data class AddSubstitutionFeedback(val feedback: SubstitutionFeedback, val position: Int? = null) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = "Rate substitution ${feedback.substitutionId}: ${feedback.rating}"
        override fun apply(s: Snapshot) =
            s.copy(library = s.library.copy(substitutionFeedback = s.library.substitutionFeedback.toMutableList().also {
                it.add(position?.coerceIn(0, it.size) ?: it.size, feedback)
            }))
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
        override fun inverse(before: Snapshot) = before.library.substitutionFeedback.lastIndexOf(feedback)
            .takeIf { it >= 0 }?.let { listOf(AddSubstitutionFeedback(feedback, it)) } ?: emptyList()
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
    data class UpsertPlanEntry(val entry: PlanEntry, val position: Int? = null) : Change {
        override val domain get() = Domain.PLAN
        override fun describe(): String {
            val what = when (val src = entry.source) {
                is MealSource.FromRecipe -> "recipe ${src.recipeId}"
                is MealSource.Leftover -> "leftover ${src.inventoryItemId}"
                is MealSource.External -> src.name + (src.nutrients?.let { " (${it.kcal.roundToInt()} kcal)" } ?: "")
                MealSource.Skip -> "skip"
            }
            val who = entry.attendees.joinToString { a -> if (a.servings == 1.0) a.personId else "${a.personId} ×${a.servings}" }
            return "Plan ${entry.date} ${entry.occasionId}: $what for $who"
        }
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(plan = s.data.plan.upsert(entry, position) { it.id }))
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
        override fun inverse(before: Snapshot) = before.data.plan.restore { it.id == id }.map { (e, i) -> UpsertPlanEntry(e, i) }
    }

    /** Marks a planned meal as eaten by one person, or unmarks it ([eaten] = false). */
    @Serializable @SerialName("set_eaten")
    data class SetEaten(val entryId: String, val personId: String, val date: String, val eaten: Boolean = true) : Change {
        override val domain get() = Domain.PLAN
        override fun describe() = if (eaten) "$personId ate $entryId" else "$personId hasn't eaten $entryId"
        private val mark get() = EatenMark(entryId, personId, date)
        override fun apply(s: Snapshot): Snapshot {
            val others = s.data.eaten.filterNot { it.key == mark.key }
            return s.copy(data = s.data.copy(eaten = if (eaten) others + mark else others))
        }
        override fun keys(before: Snapshot) = setOf("eaten:${mark.key}")
        override fun inverse(before: Snapshot): List<Change> {
            val was = before.data.eaten.firstOrNull { it.key == mark.key }
            return listOf(if (was != null) SetEaten(entryId, personId, was.date, true) else SetEaten(entryId, personId, date, false))
        }
    }

    @Serializable @SerialName("upsert_inventory_item")
    data class UpsertInventoryItem(val item: InventoryItem, val position: Int? = null) : Change {
        override val domain get() = Domain.INVENTORY
        override fun describe() = "Inventory: ${item.name} ${item.quantity?.let { "${it.amount} ${it.unit}" } ?: ""}".trim()
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(inventory = s.data.inventory.upsert(item, position) { it.id }))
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
        override fun inverse(before: Snapshot) = before.data.inventory.restore { it.id == id }.map { (x, i) -> UpsertInventoryItem(x, i) }
    }

    @Serializable @SerialName("upsert_person")
    data class UpsertPerson(val person: Person, val position: Int? = null) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Save person '${person.name}' (${person.kind})"
        override fun apply(s: Snapshot) =
            s.copy(data = s.data.copy(household = s.data.household.copy(people = s.data.household.people.upsert(person, position) { it.id })))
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
        override fun inverse(before: Snapshot) = before.data.household.people.restore { it.id == id }.map { (x, i) -> UpsertPerson(x, i) }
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

    /** Replaces the household's dislikes: words that keep recipes out of generated plans. */
    @Serializable @SerialName("set_dislikes")
    data class SetDislikes(val words: List<String>) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = if (words.isEmpty()) "Clear dislikes" else "Set dislikes: ${words.joinToString()}"
        override fun apply(s: Snapshot) =
            s.copy(data = s.data.copy(household = s.data.household.copy(dislikes = Household.cleanDislikes(words))))
        override fun keys(before: Snapshot) = setOf("dislikes")
        override fun inverse(before: Snapshot) = listOf(SetDislikes(before.data.household.dislikes))
    }

    @Serializable @SerialName("upsert_product")
    data class UpsertProduct(val product: Product, val position: Int? = null) : Change {
        override val domain get() = Domain.LISTS
        override fun describe() = "Map ${product.foodId} → ${product.name} at ${product.storeId}"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            return s.copy(data = s.data.copy(household = h.copy(products = h.products.upsert(product, position) { it.storeId + ":" + it.foodId })))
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
        override fun inverse(before: Snapshot) =
            before.data.household.products.restore { it.foodId == foodId && it.storeId == storeId }.map { (p, i) -> UpsertProduct(p, i) }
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

    /** Adds something to buy that no recipe asks for, or changes it. */
    @Serializable @SerialName("upsert_extra_item")
    data class UpsertExtraItem(val item: ExtraItem, val position: Int? = null) : Change {
        override val domain get() = Domain.LISTS
        override fun describe() = "Add ${item.quantity?.let { "${it.amount.let { a -> if (a % 1.0 == 0.0) a.toLong().toString() else a.toString() }} ${it.unit.key} " } ?: ""}${item.name} to the list"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(extras = s.data.extras.upsert(item, position) { it.id }))
        override fun keys(before: Snapshot) = setOf("extra:${item.id}")
        override fun inverse(before: Snapshot) =
            listOf(before.data.extras.firstOrNull { it.id == item.id }?.let(::UpsertExtraItem) ?: DeleteExtraItem(item.id))
    }

    /** Takes an item off the list, e.g. once it's bought (unless it's kept). */
    @Serializable @SerialName("delete_extra_item")
    data class DeleteExtraItem(val id: String) : Change {
        override val domain get() = Domain.LISTS
        override fun describe() = "Remove $id from the list"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(extras = s.data.extras.filterNot { it.id == id }))
        override fun keys(before: Snapshot) = setOf("extra:$id")
        override fun inverse(before: Snapshot) = before.data.extras.restore { it.id == id }.map { (x, i) -> UpsertExtraItem(x, i) }
    }

    /** Adds a store, or renames one. Its id, and so its routing rules and products, stay the same. */
    @Serializable @SerialName("upsert_store")
    data class UpsertStore(val store: Store, val position: Int? = null) : Change {
        override val domain get() = Domain.LISTS
        override fun describe() = "Save store '${store.name}' (${store.id})"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            return s.copy(data = s.data.copy(household = h.copy(stores = h.stores.upsert(store, position) { it.id })))
        }
        override fun keys(before: Snapshot) = setOf("store:${store.id}")
        override fun inverse(before: Snapshot) =
            listOf(before.data.household.stores.firstOrNull { it.id == store.id }?.let(::UpsertStore) ?: DeleteStore(store.id))
    }

    /**
     * Removes a store from the list. Routing rules and products that name it
     * are left alone, so undo is exact and a re-added store gets them back.
     */
    @Serializable @SerialName("delete_store")
    data class DeleteStore(val id: String) : Change {
        override val domain get() = Domain.LISTS
        override fun describe() = "Remove store $id"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            return s.copy(data = s.data.copy(household = h.copy(stores = h.stores.filterNot { it.id == id })))
        }
        override fun keys(before: Snapshot) = setOf("store:$id")
        override fun inverse(before: Snapshot) = before.data.household.stores.restore { it.id == id }.map { (x, i) -> UpsertStore(x, i) }
    }

    /** Where foods without a routing rule are bought. */
    @Serializable @SerialName("set_default_store")
    data class SetDefaultStore(val storeId: String) : Change {
        override val domain get() = Domain.LISTS
        override fun describe() = "Buy everything else at $storeId"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            return s.copy(data = s.data.copy(household = h.copy(routing = h.routing.copy(defaultStoreId = storeId))))
        }
        override fun keys(before: Snapshot) = setOf("default-store")
        override fun inverse(before: Snapshot) = listOf(SetDefaultStore(before.data.household.routing.defaultStoreId))
    }
}

/** Replaces the item with the same key in place, or inserts it at [position] (the end when null). */
private fun <T> List<T>.upsert(item: T, position: Int? = null, key: (T) -> String): List<T> {
    val k = key(item)
    val i = indexOfFirst { key(it) == k }
    if (i >= 0) return toMutableList().also { it[i] = item }
    val at = position?.coerceIn(0, size) ?: size
    return toMutableList().also { it.add(at, item) }
}

/** The first matching item with its index, for restoring a deleted record where it was. */
private fun <T> List<T>.restore(match: (T) -> Boolean): List<Pair<T, Int>> =
    indexOfFirst(match).takeIf { it >= 0 }?.let { listOf(this[it] to it) } ?: emptyList()
