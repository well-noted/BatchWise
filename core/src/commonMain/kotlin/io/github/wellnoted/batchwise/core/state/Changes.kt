package io.github.wellnoted.batchwise.core.state

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.household.PortionAmounts
import io.github.wellnoted.batchwise.core.household.Schedule
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageArea
import io.github.wellnoted.batchwise.core.household.StoreCategoryDef
import io.github.wellnoted.batchwise.core.inventory.CategoryList
import io.github.wellnoted.batchwise.core.household.StorageAreas
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.household.Water
import io.github.wellnoted.batchwise.core.household.WaterDay
import io.github.wellnoted.batchwise.core.household.mayHave
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.inventory.ProcessLog
import io.github.wellnoted.batchwise.core.inventory.ProcessLogKind
import io.github.wellnoted.batchwise.core.inventory.ProcessNext
import io.github.wellnoted.batchwise.core.inventory.ProcessStep
import io.github.wellnoted.batchwise.core.inventory.Processes
import io.github.wellnoted.batchwise.core.inventory.StoreCategories
import io.github.wellnoted.batchwise.core.inventory.StoreCategory
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Drinks
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.SubstitutionFeedback
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.shopping.Store
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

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

    /**
     * True when this change edits part of a record in a way that merges, like
     * taking one can from a count. Two devices' mergeable changes to the same
     * record both apply, so sync doesn't treat them as conflicting.
     */
    val mergeable: Boolean get() = false

    /**
     * The same edit as whole-record upserts and deletes, from the state
     * [before] it. Every app version understands those, and applying one twice
     * does no harm, so the server's sync feed carries this form. Changes that
     * already write whole records return themselves.
     */
    fun wholeRecords(before: Snapshot): List<Change> = listOf(this)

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

    /**
     * Points an inventory item, or every container of a food, at a photo by SHA-256 (see
     * [ImageHash]), or clears it when [sha256] is null. Name exactly one of [itemId] and [foodId];
     * an item's own photo wins over its food's. An older app doesn't know this kind of change and
     * skips it, so it just shows no picture.
     */
    @Serializable @SerialName("set_inventory_image")
    data class SetInventoryImage(val itemId: String? = null, val foodId: String? = null, val sha256: String?) : Change {
        init {
            require((itemId == null) != (foodId == null)) { "name an item or a food, not both and not neither" }
            require(sha256 == null || ImageHash.isValid(sha256)) { "sha256 must be 64 lowercase hex characters" }
        }
        val key: String get() = if (itemId != null) InventoryImages.ofItem(itemId) else InventoryImages.ofFood(foodId!!)
        override val domain get() = Domain.INVENTORY
        override fun describe() = (if (itemId != null) "inventory item $itemId" else "food $foodId").let { if (sha256 == null) "Remove the photo of $it" else "Set the photo of $it" }
        override fun apply(s: Snapshot): Snapshot {
            val images = if (sha256 == null) s.data.inventoryImages - key else s.data.inventoryImages + (key to sha256)
            return s.copy(data = s.data.copy(inventoryImages = images))
        }
        override fun keys(before: Snapshot) = setOf("inventory-image:$key")
        override fun inverse(before: Snapshot) = listOf(SetInventoryImage(itemId, foodId, before.data.inventoryImages[key]))
    }

    /**
     * Sets the store category of an inventory item, or of every item of a food, or clears it when
     * [category] is null (a [io.github.wellnoted.batchwise.core.inventory.StoreCategory] id). Name exactly one of [itemId] and
     * [foodId]; an item's own setting wins over its food's. An older app doesn't know this kind of change
     * and skips it, so it just shows the category worked out from the name and the food.
     */
    @Serializable @SerialName("set_item_category")
    data class SetItemCategory(val itemId: String? = null, val foodId: String? = null, val category: String?) : Change {
        init {
            require((itemId == null) != (foodId == null)) { "name an item or a food, not both and not neither" }
            require(category == null || StoreCategory.fromId(category) != null || category.startsWith("cat-")) { "unknown category: $category" }
        }
        val key: String get() = if (itemId != null) StoreCategories.itemKey(itemId) else StoreCategories.foodKey(foodId!!)
        override val domain get() = Domain.INVENTORY
        override fun describe() = (if (itemId != null) "inventory item $itemId" else "food $foodId").let {
            if (category == null) "Clear the category of $it" else "Set the category of $it to ${StoreCategory.fromId(category)?.label ?: category}"
        }
        override fun apply(s: Snapshot): Snapshot {
            val map = if (category == null) s.data.itemCategories - key else s.data.itemCategories + (key to (StoreCategory.fromId(category)?.id ?: category))
            return s.copy(data = s.data.copy(itemCategories = map))
        }
        override fun keys(before: Snapshot) = setOf("item-category:$key")
        override fun inverse(before: Snapshot) = listOf(SetItemCategory(itemId, foodId, before.data.itemCategories[key]))
    }

    /**
     * Saves the drinks that go with a recipe: replaces its [Recipe.pairings]
     * with [pairings], or with [add], puts them after the ones it has,
     * skipping names already there (ignoring case). A missing recipe is left
     * alone. Undo puts the list back as it was.
     */
    @Serializable @SerialName("set_recipe_pairings")
    data class SetRecipePairings(val recipeId: String, val pairings: List<DrinkPairing>, val add: Boolean = false) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe(): String {
            val names = pairings.joinToString { it.name }
            return when {
                add -> "Pair recipe $recipeId with $names"
                pairings.isEmpty() -> "Remove the drinks paired with recipe $recipeId"
                else -> "Set the drinks for recipe $recipeId: $names"
            }
        }
        override fun apply(s: Snapshot): Snapshot {
            val i = s.library.recipes.indexOfFirst { it.id == recipeId }
            if (i < 0) return s
            val r = s.library.recipes[i]
            val next = if (add) Drinks.merge(r.pairings, pairings) else Drinks.distinct(pairings)
            if (next == r.pairings) return s
            return s.copy(library = s.library.copy(recipes = s.library.recipes.toMutableList().also { it[i] = r.copy(pairings = next) }))
        }
        override fun keys(before: Snapshot) = setOf("recipe:$recipeId")
        override fun inverse(before: Snapshot): List<Change> {
            val was = before.library.recipes.firstOrNull { it.id == recipeId } ?: return emptyList()
            return listOf(SetRecipePairings(recipeId, was.pairings))
        }
        override fun wholeRecords(before: Snapshot): List<Change> {
            val now = apply(before).library.recipes.firstOrNull { it.id == recipeId } ?: return emptyList()
            return if (now == before.library.recipes.firstOrNull { it.id == recipeId }) emptyList() else listOf(UpsertRecipe(now))
        }
    }

    /**
     * Marks a recipe prepped in bulk, made fresh each time it's eaten or ready to eat (see
     * [PrepStyle]). A missing recipe is left alone. Undo puts back the one it had.
     */
    @Serializable @SerialName("set_recipe_prep")
    data class SetRecipePrep(val recipeId: String, val prep: PrepStyle) : Change {
        override val domain get() = Domain.RECIPES
        override fun describe() = when (prep) {
            PrepStyle.BULK -> "Prep recipe $recipeId in bulk"
            PrepStyle.FRESH -> "Make recipe $recipeId fresh each time"
            PrepStyle.READY_TO_EAT -> "Mark recipe $recipeId ready to eat, no prep"
        }
        override fun apply(s: Snapshot): Snapshot {
            val i = s.library.recipes.indexOfFirst { it.id == recipeId }
            if (i < 0) return s
            val r = s.library.recipes[i]
            if (r.prep == prep) return s
            return s.copy(library = s.library.copy(recipes = s.library.recipes.toMutableList().also { it[i] = r.copy(prep = prep) }))
        }
        override fun keys(before: Snapshot) = setOf("recipe:$recipeId")
        override fun inverse(before: Snapshot): List<Change> {
            val was = before.library.recipes.firstOrNull { it.id == recipeId } ?: return emptyList()
            return listOf(SetRecipePrep(recipeId, was.prep))
        }
        override fun wholeRecords(before: Snapshot): List<Change> {
            val now = apply(before).library.recipes.firstOrNull { it.id == recipeId } ?: return emptyList()
            return if (now == before.library.recipes.firstOrNull { it.id == recipeId }) emptyList() else listOf(UpsertRecipe(now))
        }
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
        // A meal is stamped with the trip its people are on, so it stays on that trip's plan once they are home.
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(plan = s.data.plan.upsert(Trips.stamp(s.data.household, entry), position) { it.id }))
        override fun wholeRecords(before: Snapshot): List<Change> = listOf(copy(entry = Trips.stamp(before.data.household, entry)))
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

    /**
     * Puts a drink on a day's plan as its own card, or changes one. A drink
     * that [seems alcoholic][DrinkPairing.seemsAlcoholic] is stored marked
     * alcoholic and without anyone who avoids alcohol (see [PlannedDrink.forPeople]).
     * What people had is kept apart ([SetDrinkCount]) and isn't touched.
     */
    @Serializable @SerialName("upsert_planned_drink")
    data class UpsertPlannedDrink(val drink: PlannedDrink, val position: Int? = null) : Change {
        override val domain get() = Domain.PLAN
        override fun describe() = "Add ${drink.drink.name} to ${drink.date}" + if (drink.onItsOwn) "" else " ${drink.occasionId}"
        override fun apply(s: Snapshot) =
            s.copy(data = s.data.copy(drinks = s.data.drinks.upsert(drink.forPeople(s.data.household), position) { it.id }))
        override fun keys(before: Snapshot) = setOf("drink:${drink.id}")
        override fun inverse(before: Snapshot) =
            listOf(before.data.drinks.firstOrNull { it.id == drink.id }?.let(::UpsertPlannedDrink) ?: DeletePlannedDrink(drink.id))
    }

    /** Takes a drink off the plan, with what everyone had of it. Undo brings both back. */
    @Serializable @SerialName("delete_planned_drink")
    data class DeletePlannedDrink(val id: String) : Change {
        override val domain get() = Domain.PLAN
        override fun describe() = "Remove drink $id from the plan"
        override fun apply(s: Snapshot) = s.copy(
            data = s.data.copy(drinks = s.data.drinks.filterNot { it.id == id }, drinkCounts = s.data.drinkCounts.filterNot { it.drinkId == id }),
        )
        override fun keys(before: Snapshot) = setOf("drink:$id") + before.data.drinkCounts.filter { it.drinkId == id }.map { "drink-count:${it.key}" }
        override fun inverse(before: Snapshot) =
            before.data.drinks.restore { it.id == id }.map { (d, i) -> UpsertPlannedDrink(d, i) } +
                before.data.drinkCounts.filter { it.drinkId == id }.map { SetDrinkCount(it.drinkId, it.personId, it.count) }
    }

    /**
     * How many of planned drink [drinkId] [personId] had; 0 clears it. Each
     * person's count is its own record, so phones changing different people
     * never clash. Nothing changes for a drink that isn't there, a person who
     * isn't in the household, or a drink with alcohol and a person who avoids it.
     */
    @Serializable @SerialName("set_drink_count")
    data class SetDrinkCount(val drinkId: String, val personId: String, val count: Double) : Change {
        init {
            require(count >= 0 && count.isFinite() && count <= 100) { "a drink count is between 0 and 100" }
        }

        override val domain get() = Domain.PLAN
        override fun describe() = if (count == 0.0) "$personId had none of $drinkId" else "$personId had ${amount(count)} of $drinkId"
        private val key get() = "$drinkId:$personId"
        override fun apply(s: Snapshot): Snapshot {
            val drink = s.data.drinks.firstOrNull { it.id == drinkId } ?: return s
            val person = s.data.household.person(personId) ?: return s
            if (!person.mayHave(drink.drink)) return s
            val others = s.data.drinkCounts.filterNot { it.key == key }
            val next = if (count == 0.0) others else others + DrinkCount(drinkId, personId, count)
            return if (next == s.data.drinkCounts) s else s.copy(data = s.data.copy(drinkCounts = next))
        }
        override fun keys(before: Snapshot) = setOf("drink-count:$key")
        override fun inverse(before: Snapshot) = listOf(SetDrinkCount(drinkId, personId, before.data.drinkCounts.firstOrNull { it.key == key }?.count ?: 0.0))
    }

    /**
     * [personId] drank [ml] of water on [date]: one tap on a container, or
     * one thing said to an assistant. Water has no calories and counts toward
     * no target. Adds from two phones both apply ([mergeable]); undo takes
     * this one off again ([RemoveWater]). Nothing changes for a person who
     * isn't in the household, or a day that already has [Water.MOST_ADDS].
     */
    @Serializable @SerialName("add_water")
    data class AddWater(val personId: String, val date: IsoDate, val ml: Double) : Change {
        init {
            requireIsoDate(date)
            require(Water.validAdd(ml)) { "an add of water is more than 0 and at most ${Water.MOST_ML.toLong()} ml" }
        }

        override val domain get() = Domain.PLAN
        override fun describe() = "$personId drank ${amount(ml)} ml of water on $date"
        override fun apply(s: Snapshot): Snapshot {
            if (s.data.household.person(personId) == null) return s
            val was = s.data.water.firstOrNull { it.personId == personId && it.date == date }?.addsMl.orEmpty()
            if (was.size >= Water.MOST_ADDS) return s
            return s.withWater(WaterDay(personId, date, was + ml))
        }
        override fun keys(before: Snapshot) = setOf("water:$personId:$date")
        override fun inverse(before: Snapshot) = if (apply(before) == before) emptyList() else listOf(RemoveWater(personId, date, ml))
        override val mergeable get() = true
        override fun wholeRecords(before: Snapshot) = listOf(SetWater(personId, date, apply(before).waterOf(personId, date)))
    }

    /**
     * Takes the last add of [ml] off [personId]'s water on [date]: "take the
     * last one off", or undoing an [AddWater]. Nothing changes when there's none that size.
     */
    @Serializable @SerialName("remove_water")
    data class RemoveWater(val personId: String, val date: IsoDate, val ml: Double) : Change {
        override val domain get() = Domain.PLAN
        override fun describe() = "Take ${amount(ml)} ml of water off $personId's $date"
        override fun apply(s: Snapshot): Snapshot {
            val was = s.waterOf(personId, date)
            val i = was.indexOfLast { abs(it - ml) < 0.01 }
            if (i < 0) return s
            return s.withWater(WaterDay(personId, date, was.toMutableList().also { it.removeAt(i) }))
        }
        override fun keys(before: Snapshot) = setOf("water:$personId:$date")
        override fun inverse(before: Snapshot): List<Change> =
            before.waterOf(personId, date).lastOrNull { abs(it - ml) < 0.01 }?.let { listOf(AddWater(personId, date, it)) }.orEmpty()
        override val mergeable get() = true
        override fun wholeRecords(before: Snapshot) = listOf(SetWater(personId, date, apply(before).waterOf(personId, date)))
    }

    /** Replaces [personId]'s water on [date] with [addsMl]; empty clears the day. Undo brings back what was there. */
    @Serializable @SerialName("set_water")
    data class SetWater(val personId: String, val date: IsoDate, val addsMl: List<Double>) : Change {
        init {
            WaterDay(personId, date, addsMl)
        }

        override val domain get() = Domain.PLAN
        override fun describe() = if (addsMl.isEmpty()) "Clear $personId's water on $date" else "$personId drank ${amount(addsMl.sum())} ml of water on $date"
        override fun apply(s: Snapshot) = s.withWater(WaterDay(personId, date, addsMl))
        override fun keys(before: Snapshot) = setOf("water:$personId:$date")
        override fun inverse(before: Snapshot) = listOf(SetWater(personId, date, before.waterOf(personId, date)))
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

    /**
     * Records what [personId] actually had of single ingredients at plan entry
     * [entryId] (see [io.github.wellnoted.batchwise.core.household.Attendee.amounts]),
     * replacing what was recorded before. Empty clears them, back to the
     * solved portion. Its record is that one person's portion, so two phones
     * changing different people at the same meal don't clash. Check amounts
     * against the recipe with [io.github.wellnoted.batchwise.core.household.PortionAmounts.check]
     * before submitting; applying doesn't, so a later recipe edit can't break replay.
     */
    @Serializable @SerialName("set_attendee_amounts")
    data class SetAttendeeAmounts(val entryId: String, val personId: String, val amounts: Map<String, Quantity>) : Change {
        init {
            amounts.forEach { (k, q) ->
                require(PortionAmounts.index(k) != null) { "unknown ingredient '$k': use its position in the recipe, from 0" }
                require(q.amount >= 0 && q.amount.isFinite()) { "an amount can't be negative" }
            }
        }

        override val domain get() = Domain.PLAN
        override fun describe() = if (amounts.isEmpty()) "$personId had the planned portion of $entryId"
            else "$personId had different amounts at $entryId: " + amounts.entries.joinToString { (k, q) -> "line $k ${amount(q.amount)} ${q.unit.symbol}" }
        override fun apply(s: Snapshot): Snapshot {
            val i = s.data.plan.indexOfFirst { it.id == entryId }
            if (i < 0) return s
            val entry = s.data.plan[i]
            if (entry.attendees.none { it.personId == personId && it.amounts != amounts }) return s
            val next = entry.copy(attendees = entry.attendees.map { if (it.personId == personId) it.copy(amounts = amounts) else it })
            return s.copy(data = s.data.copy(plan = s.data.plan.toMutableList().also { it[i] = next }))
        }
        override fun keys(before: Snapshot) = setOf("portion:$entryId:$personId")
        override fun inverse(before: Snapshot): List<Change> {
            val was = before.data.plan.firstOrNull { it.id == entryId }?.attendees?.firstOrNull { it.personId == personId } ?: return emptyList()
            return listOf(SetAttendeeAmounts(entryId, personId, was.amounts))
        }
        override fun wholeRecords(before: Snapshot): List<Change> {
            val now = apply(before).data.plan.firstOrNull { it.id == entryId } ?: return emptyList()
            return if (now == before.data.plan.firstOrNull { it.id == entryId }) emptyList() else listOf(UpsertPlanEntry(now))
        }
    }

    /**
     * Marks planned meals as cooked on [on], or not cooked after all (null).
     * A cooked meal's ingredients are used, so shopping lists and prep
     * sessions leave it out, and on a later day it's eaten from a container.
     */
    @Serializable @SerialName("set_cooked")
    data class SetCooked(val entryIds: List<String>, val on: IsoDate?) : Change {
        init {
            on?.let(::requireIsoDate)
        }

        override val domain get() = Domain.PLAN
        override val mergeable get() = true
        override fun describe() = (if (on == null) "Not cooked: " else "Cooked on $on: ") + (if (entryIds.size == 1) entryIds[0] else "${entryIds.size} meals")
        override fun apply(s: Snapshot): Snapshot {
            val ids = entryIds.toSet()
            if (s.data.plan.none { it.id in ids && it.cookedOn != on }) return s
            return s.copy(data = s.data.copy(plan = s.data.plan.map { if (it.id in ids) it.copy(cookedOn = on) else it }))
        }
        override fun keys(before: Snapshot) = entryIds.map { "plan:$it" }.toSet()
        override fun inverse(before: Snapshot) = entryIds.distinct().mapNotNull { id -> before.data.plan.firstOrNull { it.id == id }?.let(::UpsertPlanEntry) }
        override fun wholeRecords(before: Snapshot): List<Change> {
            val after = apply(before)
            return entryIds.distinct().mapNotNull { id ->
                after.data.plan.firstOrNull { it.id == id }?.takeIf { it != before.data.plan.firstOrNull { b -> b.id == id } }?.let(::UpsertPlanEntry)
            }
        }
    }

    @Serializable @SerialName("upsert_inventory_item")
    data class UpsertInventoryItem(val item: InventoryItem, val position: Int? = null) : Change {
        override val domain get() = Domain.INVENTORY
        override fun describe() = "Inventory: ${item.name} ${item.quantity?.let { "${it.amount} ${it.unit}" } ?: ""}".trim()
        override fun apply(s: Snapshot): Snapshot {
            // A phone that doesn't know about storage areas saves an item without its area: it stays where it was while its type is the same.
            val was = s.data.inventory.firstOrNull { it.id == item.id }
            val kept = if (item.areaId == null && was?.areaId != null && was.location == item.location) item.copy(areaId = was.areaId) else item
            return s.copy(data = s.data.copy(inventory = s.data.inventory.upsert(kept, position) { it.id }))
        }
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

    /**
     * Takes units out of an item (negative [by]: "used a can") or puts them
     * in, in the item's own unit. It stops at zero, where the item is OUT, and
     * going up from zero brings it back in stock. Two phones' adjustments to
     * the same item both count, instead of one overwriting the other. [name]
     * is only for [describe].
     */
    @Serializable @SerialName("adjust_inventory")
    data class AdjustInventory(val id: String, val by: Double, val name: String? = null) : Change {
        override val domain get() = Domain.INVENTORY
        override val mergeable get() = true
        override fun describe() = (if (by < 0) "Use ${amount(-by)} of " else "Add ${amount(by)} to ") + (name ?: id)
        override fun apply(s: Snapshot) = s.editItem(id) { it.adjusted(by) }
        override fun keys(before: Snapshot) = setOf("inventory:$id")
        override fun inverse(before: Snapshot) = before.restoreEdited(id)
        override fun wholeRecords(before: Snapshot) = before.itemRecords(apply(before), id)
    }

    /** Says an item is opened, running low, out, or back in stock, as of [on]. Opening it shortens how long it keeps. */
    @Serializable @SerialName("set_inventory_level")
    data class SetInventoryLevel(val id: String, val level: StockLevel, val on: IsoDate, val name: String? = null) : Change {
        init {
            requireIsoDate(on)
        }

        override val domain get() = Domain.INVENTORY
        override val mergeable get() = true
        override fun describe() = when (level) {
            StockLevel.IN_STOCK -> "Back in stock: "
            StockLevel.OPENED -> "Opened: "
            StockLevel.LOW -> "Running low: "
            StockLevel.OUT -> "Out of: "
        } + (name ?: id)
        override fun apply(s: Snapshot) = s.editItem(id) { it.withLevel(level, on) }
        override fun keys(before: Snapshot) = setOf("inventory:$id")
        override fun inverse(before: Snapshot) = before.restoreEdited(id)
        override fun wholeRecords(before: Snapshot) = before.itemRecords(apply(before), id)
    }

    /**
     * Moves an item to [to], e.g. leftovers into the freezer, as of [on]: the
     * moved units' keeping time starts again there. With a [count] smaller
     * than the item holds, only that many units move, into item [newId] (a
     * copy, or added to when it exists and is counted in the same unit).
     */
    @Serializable @SerialName("move_inventory")
    data class MoveInventory(
        val id: String,
        val to: StorageLocation,
        val on: IsoDate,
        val count: Double? = null,
        val newId: String? = null,
        val name: String? = null,
        /** The storage area it goes into, whose type is [to]. Null: the default area of [to] (an older phone's move). */
        val area: String? = null,
    ) : Change {
        init {
            requireIsoDate(on)
        }

        override val domain get() = Domain.INVENTORY
        override val mergeable get() = true

        /** Where the moved units go when only some move. */
        val splitId: String get() = newId ?: "$id-${to.name.lowercase()}"

        /** The area the moved units are written with; null is the default area of [to]. */
        private fun targetArea(s: Snapshot): String? = area?.takeIf { id -> StorageAreas.list(s.data.household).any { it.id == id && it.type == to } }

        private fun sameSpot(s: Snapshot, src: InventoryItem): Boolean {
            val areas = StorageAreas.list(s.data.household)
            return src.location == to && StorageAreas.areaOf(areas, src).id == (targetArea(s) ?: StorageAreas.fallback(areas, to).id)
        }

        /** Whether only part of the item moves, in [s]. */
        private fun splits(s: Snapshot): Boolean {
            val q = s.item(id)?.quantity ?: return false
            return count != null && count > 0 && count < q.amount - 1e-9
        }

        override fun describe() = "Move " + (count?.let { "${amount(it)} of " } ?: "") + (name ?: id) + " to " +
            (area?.let { "area $it" } ?: "the ${to.name.lowercase()}")

        override fun apply(s: Snapshot): Snapshot {
            val src = s.item(id) ?: return s
            val target = targetArea(s)
            // Between two areas of one type the keeping clock carries on; only a change of type restarts it.
            if (!splits(s)) return if (sameSpot(s, src)) s else s.editItem(id) { it.copy(location = to, areaId = target, storedOn = if (it.location == to) it.storedOn else on) }
            val q = src.quantity!!
            val n = count!!
            val dest = s.item(splitId)
            // Units only join an item counted the same way.
            if (dest != null && dest.quantity?.unit != q.unit) return s
            val left = s.editItem(id) { it.copy(quantity = q.copy(amount = InventoryItem.roundAmount(q.amount - n))) }
            if (dest != null) {
                return left.editItem(splitId) {
                    it.copy(location = to, areaId = target, storedOn = on, quantity = q.copy(amount = InventoryItem.roundAmount(it.quantity!!.amount + n)),
                        level = if (it.level == StockLevel.OUT) StockLevel.IN_STOCK else it.level)
                }
            }
            val moved = src.copy(id = splitId, location = to, areaId = target, storedOn = if (src.location == to) src.storedOn else on, quantity = q.copy(amount = n), level = StockLevel.IN_STOCK, opened = null)
            return left.copy(data = left.data.copy(inventory = left.data.inventory + moved))
        }

        override fun keys(before: Snapshot) = setOf("inventory:$id") + if (splits(before)) setOf("inventory:$splitId") else emptySet()
        override fun inverse(before: Snapshot) =
            before.restoreEdited(id) + if (splits(before)) listOf(before.item(splitId)?.let(::UpsertInventoryItem) ?: DeleteInventoryItem(splitId)) else emptyList()
        override fun wholeRecords(before: Snapshot) = before.itemRecords(apply(before), id, splitId)
    }

    /**
     * Sets an item's use-by date: printed on the pack, a person's correction,
     * or, with [estimated], someone's estimate. Null clears it, so the
     * estimate from its kind of food and its dates applies again.
     */
    @Serializable @SerialName("set_inventory_expiry")
    data class SetInventoryExpiry(val id: String, val expires: IsoDate?, val estimated: Boolean = false, val name: String? = null) : Change {
        init {
            expires?.let(::requireIsoDate)
        }

        override val domain get() = Domain.INVENTORY
        override val mergeable get() = true
        override fun describe() = when {
            expires == null -> "Estimate when ${name ?: id} goes off"
            estimated -> "${name ?: id} probably keeps until $expires"
            else -> "${name ?: id}: use by $expires"
        }
        override fun apply(s: Snapshot) = s.editItem(id) { it.copy(expires = expires, expiresEstimated = expires != null && estimated) }
        override fun keys(before: Snapshot) = setOf("inventory:$id")
        override fun inverse(before: Snapshot) = before.restoreEdited(id)
        override fun wholeRecords(before: Snapshot) = before.itemRecords(apply(before), id)
    }

    /** A person checked on [on] that these items are still there, e.g. answering an inventory check. [names] are only for [describe]. */
    @Serializable @SerialName("mark_inventory_checked")
    data class MarkInventoryChecked(val ids: List<String>, val on: IsoDate, val names: List<String> = emptyList()) : Change {
        init {
            requireIsoDate(on)
        }

        override val domain get() = Domain.INVENTORY
        override val mergeable get() = true
        override fun describe() = "Still have " + (names.takeIf { it.size == ids.size }?.joinToString() ?: if (ids.size == 1) ids[0] else "${ids.size} items")
        override fun apply(s: Snapshot) = ids.distinct().fold(s) { acc, id -> acc.editItem(id) { it.copy(checked = on) } }
        override fun keys(before: Snapshot) = ids.map { "inventory:$it" }.toSet()
        override fun inverse(before: Snapshot) = ids.distinct().flatMap { before.restoreEdited(it) }
        override fun wholeRecords(before: Snapshot) = before.itemRecords(apply(before), *ids.toTypedArray())
    }

    /**
     * Starts something being made, e.g. a batch of kombucha: [item] is the
     * new inventory item, with its [InventoryItem.process] at its first stage
     * (see [io.github.wellnoted.batchwise.core.inventory.Processes.start]).
     */
    @Serializable @SerialName("start_process")
    data class StartProcess(val item: InventoryItem) : Change {
        init {
            require(item.process != null) { "a started batch needs its process" }
        }

        override val domain get() = Domain.INVENTORY
        override fun describe() = "Start ${item.process!!.kind}: ${item.name}"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(inventory = s.data.inventory.upsert(item) { it.id }))
        override fun keys(before: Snapshot) = setOf("inventory:${item.id}")
        override fun inverse(before: Snapshot) = UpsertInventoryItem(item).inverse(before)
        override fun wholeRecords(before: Snapshot) = listOf(UpsertInventoryItem(item))
    }

    /**
     * Logs a check, a feeding or a note ([type]) on a batch, as of [on], with optional
     * [notes], [ph] and [taste]. The next step is worked out again from the
     * stage's cadence, or set to [nextOn] ("taste it again in two days").
     * Two phones' log lines both count. [name] is only for [describe].
     */
    @Serializable @SerialName("log_process")
    data class LogProcess(
        val id: String,
        val type: ProcessLogKind,
        val on: IsoDate,
        val notes: String? = null,
        val ph: Double? = null,
        val taste: String? = null,
        val nextOn: IsoDate? = null,
        val name: String? = null,
    ) : Change {
        init {
            requireIsoDate(on)
            nextOn?.let(::requireIsoDate)
            require(type != ProcessLogKind.STAGE) { "stage lines are written by advance_process and finish_process" }
        }

        override val domain get() = Domain.INVENTORY
        override val mergeable get() = true
        override fun describe() = when (type) {
            ProcessLogKind.FEED -> "Fed "
            ProcessLogKind.CHECK -> "Checked "
            else -> "Note on "
        } + (name ?: id) + (taste?.let { ": $it" } ?: "") + (ph?.let { " (pH $it)" } ?: "")

        override fun apply(s: Snapshot) = s.editItem(id) { item ->
            val p = item.process ?: return@editItem item
            val logged = p.copy(log = p.log + ProcessLog(on, type, p.stage, notes?.trim()?.ifEmpty { null }, ph, taste?.trim()?.ifEmpty { null }))
            val computed = Processes.withNext(logged)
            val next = if (nextOn == null || !p.active) computed.next
            else if (type == ProcessLogKind.FEED) ProcessNext(ProcessStep.FEED, "Feed it", nextOn)
            else ProcessNext(ProcessStep.CHECK, p.current.check ?: "Check it", nextOn)
            item.copy(process = computed.copy(next = next))
        }
        override fun keys(before: Snapshot) = setOf("inventory:$id")
        override fun inverse(before: Snapshot) = before.restoreEdited(id)
        override fun wholeRecords(before: Snapshot) = before.itemRecords(apply(before), id)
    }

    /**
     * Moves a batch to stage [stage] as of [on]: on to the next one (bottling
     * kombucha), or any other (a starter back from the fridge to the
     * counter). It goes where that stage sits, and [quantity] can say what it
     * is now ("6 bottles"). Already at that stage, nothing changes, so
     * applying it twice is harmless.
     */
    @Serializable @SerialName("advance_process")
    data class AdvanceProcess(val id: String, val stage: Int, val on: IsoDate, val quantity: Quantity? = null, val name: String? = null) : Change {
        init {
            requireIsoDate(on)
        }

        override val domain get() = Domain.INVENTORY
        override val mergeable get() = true
        override fun describe() = "${name ?: id}: stage ${stage + 1}"
        override fun apply(s: Snapshot) = s.editItem(id) { item ->
            val p = item.process ?: return@editItem item
            if (!p.active || p.stage == stage || stage !in p.stages.indices) return@editItem item
            val to = p.stages[stage]
            val where = to.location ?: item.location
            val moved = p.copy(
                stage = stage, stageStarted = on,
                log = p.log + ProcessLog(on, ProcessLogKind.STAGE, stage, "Moved on to ${to.name.lowercase()}"),
            )
            item.copy(
                process = Processes.withNext(moved), location = where, storedOn = if (where != item.location) on else item.storedOn,
                quantity = quantity ?: item.quantity,
            )
        }
        override fun keys(before: Snapshot) = setOf("inventory:$id")
        override fun inverse(before: Snapshot) = before.restoreEdited(id)
        override fun wholeRecords(before: Snapshot) = before.itemRecords(apply(before), id)
    }

    /**
     * Finishes a batch on [on]: it becomes ordinary stock in [location] (by
     * default the process's finish place, else where it is), dated [on], in
     * stock and counted as [quantity] when given, under [itemName] and
     * [foodId] when given. Its use-by is [expires], or an estimate from the
     * process's keeping days. The process stays on the item as its history.
     */
    @Serializable @SerialName("finish_process")
    data class FinishProcess(
        val id: String,
        val on: IsoDate,
        val location: StorageLocation? = null,
        val quantity: Quantity? = null,
        val itemName: String? = null,
        val foodId: String? = null,
        val expires: IsoDate? = null,
        val name: String? = null,
    ) : Change {
        init {
            requireIsoDate(on)
            expires?.let(::requireIsoDate)
        }

        override val domain get() = Domain.INVENTORY
        override val mergeable get() = true
        override fun describe() = "Finished ${name ?: id}" + (location?.let { ", into the ${it.name.lowercase()}" } ?: "")
        override fun apply(s: Snapshot) = s.editItem(id) { item ->
            val p = item.process ?: return@editItem item
            if (!p.active) return@editItem item
            // Keeping days are for the fridge; a batch finished into the freezer is estimated from its food instead.
            val place = location ?: p.finishLocation ?: item.location
            val useBy = expires ?: p.keepDays?.takeIf { place != StorageLocation.FREEZER || p.finishLocation == StorageLocation.FREEZER }?.let { IsoDates.plusDays(on, it) }
            item.copy(
                name = itemName?.trim()?.ifEmpty { null } ?: item.name,
                foodId = foodId ?: item.foodId,
                quantity = quantity ?: item.quantity,
                location = location ?: p.finishLocation ?: item.location,
                level = StockLevel.IN_STOCK, added = on, storedOn = null, opened = null, checked = null,
                expires = useBy, expiresEstimated = expires == null && useBy != null,
                process = p.copy(finished = on, next = null, log = p.log + ProcessLog(on, ProcessLogKind.STAGE, p.stage, "Finished")),
            )
        }
        override fun keys(before: Snapshot) = setOf("inventory:$id")
        override fun inverse(before: Snapshot) = before.restoreEdited(id)
        override fun wholeRecords(before: Snapshot) = before.itemRecords(apply(before), id)
    }

    /** Throws a batch out (it went wrong, or a starter is retired), with an optional [reason]: the item goes. Undo brings it back. */
    @Serializable @SerialName("discard_process")
    data class DiscardProcess(val id: String, val on: IsoDate, val reason: String? = null, val name: String? = null) : Change {
        init {
            requireIsoDate(on)
        }

        override val domain get() = Domain.INVENTORY
        override fun describe() = "Discard ${name ?: id}" + (reason?.let { ": $it" } ?: "")
        override fun apply(s: Snapshot) = DeleteInventoryItem(id).apply(s)
        override fun keys(before: Snapshot) = setOf("inventory:$id")
        override fun inverse(before: Snapshot) = DeleteInventoryItem(id).inverse(before)
        override fun wholeRecords(before: Snapshot) = before.itemRecords(apply(before), id)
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

    /** Sets the household's time zone (an IANA id), or with null goes back to the server's. Changes no stored date. */
    @Serializable @SerialName("set_time_zone")
    data class SetTimeZone(val zone: String?) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = if (zone == null) "Use the server's time zone" else "Set time zone: $zone"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(household = s.data.household.copy(timeZone = zone)))
        override fun keys(before: Snapshot) = setOf("timeZone")
        override fun inverse(before: Snapshot) = listOf(SetTimeZone(before.data.household.timeZone))
    }

    /**
     * Adds a storage area, or renames one (its id, and so where its items sit, stays the same). The first
     * change to a household that still uses the built-in four writes them out with it, under their fixed ids.
     */
    @Serializable @SerialName("upsert_storage_area")
    data class UpsertStorageArea(val area: StorageArea, val position: Int? = null) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Save storage area '${area.name}' (${area.type.name.lowercase()})"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            val list = StorageAreas.list(h)
            // The type of an area never changes: items' locations follow it.
            val next = list.firstOrNull { it.id == area.id }?.let { area.copy(type = it.type) } ?: area
            return s.copy(data = s.data.copy(household = h.copy(storageAreas = list.upsert(next, position) { it.id })))
        }
        override fun keys(before: Snapshot) = setOf("area:${area.id}")
        override fun inverse(before: Snapshot) = listOf(SetStorageAreas(before.data.household.storageAreas))
    }

    /**
     * Removes a storage area. Items still naming it fall back to the default area of their type, so nothing is
     * lost; callers move them first ([StorageAreas.removal]).
     */
    @Serializable @SerialName("delete_storage_area")
    data class DeleteStorageArea(val id: String) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Remove storage area $id"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            return s.copy(data = s.data.copy(household = h.copy(storageAreas = StorageAreas.list(h).filterNot { it.id == id })))
        }
        override fun keys(before: Snapshot) = setOf("area:$id")
        override fun inverse(before: Snapshot) = listOf(SetStorageAreas(before.data.household.storageAreas))
    }

    /** Puts the storage area list back exactly as it was (the inverse of the two above; empty is the built-in four). */
    @Serializable @SerialName("set_storage_areas")
    data class SetStorageAreas(val areas: List<StorageArea>) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Set storage areas: " + areas.joinToString { it.name }.ifEmpty { "the defaults" }
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(household = s.data.household.copy(storageAreas = areas)))
        override fun keys(before: Snapshot) = setOf("areas") + before.data.household.storageAreas.map { "area:${it.id}" } + areas.map { "area:${it.id}" }
        override fun inverse(before: Snapshot) = listOf(SetStorageAreas(before.data.household.storageAreas))
    }

    /**
     * Adds a store category, or changes one: its name, emoji, whether it is hidden, or (with [position]) where it
     * sits in the order. A built-in category keeps its id, so renaming it is safe. The first change to a household
     * that still uses the built-in eighteen writes them out with it.
     */
    @Serializable @SerialName("upsert_store_category")
    data class UpsertStoreCategory(val category: StoreCategoryDef, val position: Int? = null) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Save store category '${category.name}'"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            val list = CategoryList.list(h)
            val at = list.indexOfFirst { it.id == category.id }
            val next = when {
                at < 0 -> list.toMutableList().also { it.add(position?.coerceIn(0, list.size) ?: list.size, category) }
                position == null -> list.toMutableList().also { it[at] = category }
                else -> list.toMutableList().also { it.removeAt(at); it.add(position.coerceIn(0, it.size), category) }
            }
            return s.copy(data = s.data.copy(household = h.copy(storeCategories = next)))
        }
        override fun keys(before: Snapshot) = setOf("store-category:${category.id}")
        override fun inverse(before: Snapshot) = listOf(SetStoreCategories(before.data.household.storeCategories))
    }

    /**
     * Removes a household-made store category. A built-in one stays (it is only renamed or hidden). Callers clear
     * or move what was put in it first ([CategoryList.removal]); anything left reads as where the rules put it.
     */
    @Serializable @SerialName("delete_store_category")
    data class DeleteStoreCategory(val id: String) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Remove store category $id"
        override fun apply(s: Snapshot): Snapshot {
            val h = s.data.household
            return s.copy(data = s.data.copy(household = h.copy(storeCategories = CategoryList.list(h).filterNot { it.id == id && !it.builtIn })))
        }
        override fun keys(before: Snapshot) = setOf("store-category:$id")
        override fun inverse(before: Snapshot) = listOf(SetStoreCategories(before.data.household.storeCategories))
    }

    /** Puts the store category list back exactly as it was (the inverse of the two above; empty is the built-in eighteen). */
    @Serializable @SerialName("set_store_categories")
    data class SetStoreCategories(val categories: List<StoreCategoryDef>) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "Set store categories: " + categories.joinToString { it.name }.ifEmpty { "the defaults" }
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(household = s.data.household.copy(storeCategories = categories)))
        override fun keys(before: Snapshot) = setOf("store-categories") + before.data.household.storeCategories.map { "store-category:${it.id}" } + categories.map { "store-category:${it.id}" }
        override fun inverse(before: Snapshot) = listOf(SetStoreCategories(before.data.household.storeCategories))
    }

    /** Whether assistants' changes apply without waiting for a person ([Household.autoApprove]). */
    @Serializable @SerialName("set_auto_approve")
    data class SetAutoApprove(val on: Boolean) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = if (on) "Approve assistants' changes automatically" else "Ask before applying assistants' changes"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(household = s.data.household.copy(autoApprove = on)))
        override fun keys(before: Snapshot) = setOf("auto-approve")
        override fun inverse(before: Snapshot) = listOf(SetAutoApprove(before.data.household.autoApprove))
    }

    /** Whether the household prefers cooking dried beans to buying canned ([Household.homemadeBeans]). */
    @Serializable @SerialName("set_homemade_beans")
    data class SetHomemadeBeans(val on: Boolean) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = if (on) "Prefer homemade beans to canned" else "Stop preferring homemade beans"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(household = s.data.household.copy(homemadeBeans = on)))
        override fun keys(before: Snapshot) = setOf("homemade-beans")
        override fun inverse(before: Snapshot) = listOf(SetHomemadeBeans(before.data.household.homemadeBeans))
    }

    /** How many of one kind of appliance the household has ([Household.appliances]); 0 removes it. Prep sessions are timed around them. */
    @Serializable @SerialName("set_appliance")
    data class SetAppliance(val type: io.github.wellnoted.batchwise.core.cooking.ApplianceType, val count: Int) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = if (count <= 0) "No ${type.label.lowercase()}" else "${type.label}: $count"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(household = s.data.household.let {
            it.copy(appliances = io.github.wellnoted.batchwise.core.cooking.Appliances.with(it.appliances, type, count))
        }))
        override fun keys(before: Snapshot) = setOf("appliance:${type.name}")
        override fun inverse(before: Snapshot) = listOf(SetAppliance(type, io.github.wellnoted.batchwise.core.cooking.Appliances.count(before.data.household.appliances, type)))
    }

    /** Whether the household always cooks dried beans and lentils in the Instant Pot ([Household.instantPotBeans]). */
    @Serializable @SerialName("set_instant_pot_beans")
    data class SetInstantPotBeans(val on: Boolean) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = if (on) "Always cook beans in the Instant Pot" else "Stop always cooking beans in the Instant Pot"
        override fun apply(s: Snapshot) = s.copy(data = s.data.copy(household = s.data.household.copy(instantPotBeans = on)))
        override fun keys(before: Snapshot) = setOf("instant-pot-beans")
        override fun inverse(before: Snapshot) = listOf(SetInstantPotBeans(before.data.household.instantPotBeans))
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

    /**
     * A change of a kind this build doesn't know, as a newer server or app can send. A Json built with
     * [ChangeJson.module] decodes any unknown `kind` into one of these instead of failing, and writes [raw]
     * back exactly as it came, so a stored or relayed batch is never altered. It changes nothing, which is
     * what makes skipping it safe: sync applies the changes it knows, moves past this one, and tells the
     * person to update. Not [Serializable] on purpose: [ChangeJson] reads and writes it.
     */
    data class Unknown(val kind: String, val raw: JsonObject) : Change {
        override val domain get() = Domain.HOUSEHOLD
        override fun describe() = "A change this version of BatchWise doesn't know ($kind)"
        override fun apply(s: Snapshot) = s
        override fun keys(before: Snapshot) = emptySet<String>()
        override fun inverse(before: Snapshot) = emptyList<Change>()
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

/** The water [personId] logged on [date], each add in ml. */
private fun Snapshot.waterOf(personId: String, date: IsoDate) = data.water.firstOrNull { it.personId == personId && it.date == date }?.addsMl.orEmpty()

/** [day] in place of that person's day; a day with nothing logged is no record. */
private fun Snapshot.withWater(day: WaterDay): Snapshot {
    val others = data.water.filterNot { it.key == day.key }
    val i = data.water.indexOfFirst { it.key == day.key }
    val next = when {
        day.addsMl.isEmpty() -> others
        i >= 0 -> data.water.toMutableList().also { it[i] = day }
        else -> data.water + day
    }
    return if (next == data.water) this else copy(data = data.copy(water = next))
}

private fun Snapshot.item(id: String) = data.inventory.firstOrNull { it.id == id }

/** [edit] applied to inventory item [id] in place. Unchanged when there's no such item. */
private fun Snapshot.editItem(id: String, edit: (InventoryItem) -> InventoryItem): Snapshot {
    val i = data.inventory.indexOfFirst { it.id == id }
    if (i < 0) return this
    val next = edit(data.inventory[i])
    if (next == data.inventory[i]) return this
    return copy(data = data.copy(inventory = data.inventory.toMutableList().also { it[i] = next }))
}

/** Restores inventory item [id] as it is in this (earlier) state, after an edit in place. */
private fun Snapshot.restoreEdited(id: String): List<Change> = item(id)?.let { listOf(Change.UpsertInventoryItem(it)) } ?: emptyList()

/** Whole-record changes taking inventory items [ids] from this state to [after]. */
private fun Snapshot.itemRecords(after: Snapshot, vararg ids: String): List<Change> = ids.distinct().mapNotNull { id ->
    val was = item(id)
    val now = after.item(id)
    when {
        now != null -> if (now == was) null else Change.UpsertInventoryItem(now)
        was != null -> Change.DeleteInventoryItem(id)
        else -> null
    }
}

/** 2, 0.5: amounts the way people write them. */
private fun amount(x: Double): String = if (x % 1.0 == 0.0) x.toLong().toString() else InventoryItem.roundAmount(x).toString()
