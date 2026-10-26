package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Recipes and foods invented for the test. */
class PlanGeneratorTest {
    private val chicken = Food("t:chicken", "Chicken breast", Nutrients(kcal = 120.0, proteinG = 22.5, fatG = 2.6), traits = setOf(FoodTrait.POULTRY), defaultRole = Role.PROTEIN)
    private val rice = Food("t:rice", "White rice, cooked", Nutrients(kcal = 130.0, proteinG = 2.7, fatG = 0.3, carbsTotalG = 28.2), defaultRole = Role.CARB)
    private val yogurt = Food("t:yogurt", "Greek yogurt", Nutrients(kcal = 97.0, proteinG = 9.0, fatG = 5.0, carbsTotalG = 4.0), traits = setOf(FoodTrait.DAIRY), defaultRole = Role.FAT)
    private val banana = Food("t:banana", "Banana", Nutrients(kcal = 89.0, proteinG = 1.1, fatG = 0.3, carbsTotalG = 23.0), defaultRole = Role.CARB)
    private val lentils = Food("t:lentils", "Lentils, cooked", Nutrients(kcal = 116.0, proteinG = 9.0, fatG = 0.4, carbsTotalG = 20.0), defaultRole = Role.PROTEIN)
    private val catalog = MapFoodCatalog(listOf(chicken, rice, yogurt, banana, lentils))

    private val chickenLine = RecipeIngredient("Chicken breast", chicken.id, 300.0, MeasureUnit.G, role = Role.PROTEIN)
    private val riceLine = RecipeIngredient("White rice, cooked", rice.id, 300.0, MeasureUnit.G, role = Role.CARB)
    private val yogurtLine = RecipeIngredient("Greek yogurt", yogurt.id, 200.0, MeasureUnit.G, role = Role.FAT)

    private fun main(id: String, title: String, vararg ing: RecipeIngredient, prep: Int? = 20) =
        Recipe(id, title, 2.0, ing.toList(), tags = setOf("meal:main"), prepMinutes = prep)

    private val library = listOf(
        main("m1", "Chicken rice", chickenLine, riceLine),
        main("m2", "Chicken rice bowl two", chickenLine, riceLine),
        main("m3", "Creamy chicken", chickenLine, yogurtLine), // milk: B can't eat it
        main("m4", "Mushroom rice", riceLine, RecipeIngredient("Mushroom", null, 100.0, MeasureUnit.G)),
        Recipe("b1", "Banana oats", 1.0, listOf(RecipeIngredient("Banana", banana.id, 120.0, MeasureUnit.G)), tags = setOf("meal:breakfast")),
    )

    private val household = Household(
        people = listOf(
            Person("a", "A", kcalOverride = 2200.0),
            Person("b", "B", kcalOverride = 1200.0, restrictions = listOf(Restriction(DietRule.ALLERGEN_MILK, Severity.ALLERGY))),
        ),
    )

    private fun generate(
        req: PlanRequest,
        recipes: List<Recipe> = library,
        household: Household = this.household,
        favorites: Set<String> = emptySet(),
        existing: List<PlanEntry> = emptyList(),
        recent: List<PlanEntry> = emptyList(),
    ): GeneratedPlan {
        val byId = recipes.associateBy { it.id }
        return PlanGenerator.generate(recipes.map(RecipeCandidate::of), byId::get, catalog, household, favorites, existing, recent, req)
    }

    private val sixDays = IsoDates.range("2026-10-26", "2026-10-31")

    @Test
    fun fillsDaysInBatchesAndRespectsAllergiesAndDislikes() {
        val plan = generate(
            PlanRequest(sixDays, listOf("lunch", "dinner"), mapOf("a" to listOf("lunch", "dinner"), "b" to listOf("dinner")), portionsPerCook = 3),
            household = household.copy(dislikes = listOf("mushroom")),
        )
        // Six days in batches of three: two recipes per occasion.
        assertEquals(4, plan.chunks.size, plan.notes.toString())
        assertTrue(plan.chunks.all { it.days.size == 3 })
        val dinner = plan.chunks.filter { it.occasionId == "dinner" }
        assertTrue(dinner.none { it.recipeId == "m3" }, "B is allergic to milk")
        assertTrue(plan.chunks.none { it.recipeId == "m4" }, "mushroom is disliked")
        assertEquals(listOf("a", "b"), dinner.first().people)
        assertEquals(listOf("a"), plan.chunks.first { it.occasionId == "lunch" }.people)
        // Only two recipes suit both eaters, so dinner repeats one, but never lunch's recipe on the same days.
        plan.chunks.filter { it.occasionId == "lunch" }.forEach { l -> assertTrue(dinner.none { d -> d.days == l.days && d.recipeId == l.recipeId }) }
        assertTrue(plan.notes.any { "repeat" in it }, plan.notes.toString())
        // Breakfast recipes stay out of lunch and dinner.
        assertTrue(plan.chunks.none { it.recipeId == "b1" })

        // Saving is one batch of entries, replacing nothing it didn't plan.
        val saved = plan.changes().fold(Snapshot()) { s, c -> c.apply(s) }
        assertEquals(6 * 2, saved.data.plan.size)
        assertEquals("Create plan: 4 recipes over 6 days", plan.summary())
    }

    @Test
    fun keepsWhatsAlreadyPlannedAndPrefersFavourites() {
        val existing = listOf(PlanEntry.ofRecipe("2026-10-26", "lunch", "m1", listOf(Attendee("a"))))
        val plan = generate(
            PlanRequest(listOf("2026-10-26", "2026-10-27"), listOf("lunch"), mapOf("a" to listOf("lunch")), portionsPerCook = 1),
            favorites = setOf("m2"), existing = existing,
        )
        assertEquals(listOf(listOf("2026-10-27")), plan.chunks.map { it.days })
        assertEquals("m2", plan.chunks.single().recipeId, "the favourite comes first")
        assertTrue(plan.notes.any { "Kept 1" in it })
        assertTrue(plan.chunks.single().alternatives.isNotEmpty(), "swaps are offered")
    }

    @Test
    fun withoutKeepExistingItPlansEveryDayAndReplacesTheSameSlot() {
        val existing = listOf(PlanEntry.ofRecipe("2026-10-26", "lunch", "m4", listOf(Attendee("a"))))
        val plan = generate(
            PlanRequest(listOf("2026-10-26", "2026-10-27"), listOf("lunch"), mapOf("a" to listOf("lunch")), portionsPerCook = 2, keepExisting = false),
            existing = existing,
        )
        assertEquals(listOf("2026-10-26", "2026-10-27"), plan.chunks.single().days)
        assertTrue(plan.notes.none { "Kept" in it })
        val before = existing.fold(Snapshot()) { s, e -> io.github.wellnoted.batchwise.core.state.Change.UpsertPlanEntry(e).apply(s) }
        val after = plan.changes().fold(before) { s, c -> c.apply(s) }
        assertEquals(2, after.data.plan.size, "the existing slot is replaced, not doubled")
        assertEquals(plan.chunks.single().recipeId, (after.data.plan.first { it.date == "2026-10-26" }.source as io.github.wellnoted.batchwise.core.household.MealSource.FromRecipe).recipeId)
    }

    @Test
    fun restrictionsApplyOnlyToTheMealsEachPersonEats() {
        // Nine days in threes: A's lunches use all three chicken dishes, creamy one included; B's dinners never do.
        val plan = generate(
            PlanRequest(IsoDates.range("2026-10-26", "2026-11-03"), listOf("lunch", "dinner"), mapOf("a" to listOf("lunch", "dinner"), "b" to listOf("dinner")), portionsPerCook = 3),
            household = household.copy(dislikes = listOf("mushroom")),
        )
        assertEquals(setOf("m1", "m2", "m3"), plan.chunks.filter { it.occasionId == "lunch" }.map { it.recipeId }.toSet())
        assertTrue(plan.chunks.filter { it.occasionId == "dinner" }.none { it.recipeId == "m3" })
        assertTrue(plan.chunks.filter { it.occasionId == "dinner" }.flatMap { it.alternatives }.none { it == "m3" }, "no unsafe swaps offered")

        // A vegetarian at lunch rules out every chicken dish there.
        val veg = household.copy(people = household.people + Person("c", "C", kcalOverride = 1800.0, restrictions = listOf(Restriction(DietRule.VEGETARIAN, Severity.PREFERENCE))))
        val lunch = generate(PlanRequest(listOf("2026-10-26"), listOf("lunch"), mapOf("a" to listOf("lunch"), "c" to listOf("lunch")), portionsPerCook = 1), household = veg)
        assertEquals("m4", lunch.chunks.single().recipeId)
    }

    @Test
    fun dislikesMatchIngredientsToo() {
        val plan = generate(
            PlanRequest(IsoDates.range("2026-10-26", "2026-10-29"), listOf("lunch"), mapOf("a" to listOf("lunch")), portionsPerCook = 1),
            household = household.copy(dislikes = listOf("yogurt")),
        )
        assertTrue(plan.chunks.none { it.recipeId == "m3" }, "Creamy chicken has Greek yogurt")
        assertTrue(plan.chunks.flatMap { it.alternatives }.none { it == "m3" })
    }

    @Test
    fun avoidsTheSameRecipeAtLunchAndDinnerOnOneDay() {
        val two = listOf(main("r1", "Lentil rice", RecipeIngredient("Lentils", lentils.id, 300.0, MeasureUnit.G, role = Role.PROTEIN), riceLine), main("r2", "Chicken rice", chickenLine, riceLine))
        val plan = generate(
            PlanRequest(IsoDates.range("2026-10-26", "2026-10-29"), listOf("lunch", "dinner"), mapOf("a" to listOf("lunch", "dinner")), portionsPerCook = 1),
            recipes = two,
        )
        assertEquals(8, plan.chunks.size)
        plan.chunks.groupBy { it.days.single() }.forEach { (day, cs) ->
            assertNotEquals(cs.first { it.occasionId == "lunch" }.recipeId, cs.first { it.occasionId == "dinner" }.recipeId, day)
        }
        assertTrue(plan.notes.any { "repeat" in it })
    }

    @Test
    fun aPrepTimeLimitLeavesOutSlowAndUntimedRecipes() {
        val recipes = listOf(
            main("quick", "Quick chicken rice", chickenLine, riceLine, prep = 15),
            main("slow", "Slow chicken rice", chickenLine, riceLine, prep = 90),
            main("untimed", "Chicken rice, untimed", chickenLine, riceLine, prep = null),
        )
        val req = PlanRequest(IsoDates.range("2026-10-26", "2026-10-28"), listOf("dinner"), mapOf("a" to listOf("dinner")), portionsPerCook = 1, maxPrepMinutes = 30)
        val plan = generate(req, recipes = recipes)
        assertEquals(setOf("quick"), plan.chunks.map { it.recipeId }.toSet())
        assertTrue(plan.notes.any { "repeat" in it })

        val none = generate(req.copy(maxPrepMinutes = 10), recipes = recipes)
        assertTrue(none.chunks.isEmpty())
        assertTrue(none.notes.single().contains("prep-time limit"), none.notes.toString())
    }

    @Test
    fun recentlyEatenRecipesComeLast() {
        assertEquals("2026-10-19" to "2026-10-25", PlanGenerator.recentWindow(listOf("2026-10-27", "2026-10-26")))
        val recent = listOf(PlanEntry.ofRecipe("2026-10-22", "dinner", "m1", listOf(Attendee("a"))))
        val req = PlanRequest(listOf("2026-10-26"), listOf("dinner"), mapOf("a" to listOf("dinner")), portionsPerCook = 1)
        for (seed in 0L..20L) {
            val plan = generate(req.copy(seed = seed), recent = recent, household = household.copy(dislikes = listOf("mushroom", "creamy")))
            assertEquals("m2", plan.chunks.single().recipeId, "seed $seed")
            assertEquals(listOf("m1"), plan.chunks.single().alternatives)
        }
        // A favourite outweighs having eaten it last week.
        val fav = generate(req, recent = recent, favorites = setOf("m1"), household = household.copy(dislikes = listOf("mushroom", "creamy")))
        assertEquals("m1", fav.chunks.single().recipeId)
    }

    @Test
    fun theSameSeedGivesTheSamePlanAndItSerializes() {
        val req = PlanRequest(sixDays, listOf("lunch", "dinner"), mapOf("a" to listOf("lunch", "dinner"), "b" to listOf("dinner")), portionsPerCook = 2, seed = 42)
        val one = generate(req)
        assertEquals(one, generate(req))
        val json = Json.encodeToString(GeneratedPlan.serializer(), one)
        assertEquals(one, Json.decodeFromString(GeneratedPlan.serializer(), json))
        assertEquals(req, Json.decodeFromString(PlanRequest.serializer(), Json.encodeToString(PlanRequest.serializer(), req)))
        assertEquals(listOf("Pick at least one day."), generate(req.copy(days = emptyList())).notes)
    }
}
