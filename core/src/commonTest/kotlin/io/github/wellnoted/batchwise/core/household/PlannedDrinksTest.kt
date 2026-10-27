package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Drinks
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.DrinkChanges
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Drinks on the plan and what each person had. People, foods and drinks are invented. */
class PlannedDrinksTest {
    private val vodka = Food("t:vodka", "Vodka", Nutrients(kcal = 231.0), densityGPerMl = 0.95, traits = setOf(FoodTrait.ALCOHOL))
    private val tomato = Food("t:tomato", "Tomato juice", Nutrients(kcal = 17.0, carbsTotalG = 4.0), densityGPerMl = 1.0)
    private val bacon = Food("t:bacon", "Bacon, cooked", Nutrients(kcal = 540.0, proteinG = 37.0, fatG = 42.0), traits = setOf(FoodTrait.PORK), defaultRole = Role.PROTEIN)
    private val catalog = MapFoodCatalog(listOf(vodka, tomato, bacon))
    private val bloodyMary = Recipe(
        "bloody-mary", "Bloody Mary with bacon", 1.0,
        listOf(
            RecipeIngredient("vodka", vodka.id, 45.0, MeasureUnit.ML),
            RecipeIngredient("tomato juice", tomato.id, 120.0, MeasureUnit.ML),
            RecipeIngredient("bacon", bacon.id, 15.0, MeasureUnit.G, role = Role.PROTEIN),
        ),
        tags = setOf("meal:drink"),
    )

    private val seeded = listOf(
        Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
        Change.UpsertPerson(Person("kid", "Kid", kcalOverride = 1400.0, child = true)),
        Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1600.0, restrictions = listOf(Restriction(DietRule.NO_ALCOHOL, Severity.PREFERENCE)))),
        Change.UpsertRecipe(bloodyMary),
    ).fold(Snapshot()) { s, c -> c.apply(s) }

    private val pinot = DrinkPairing("Pinot Noir", servingMl = 150.0, abv = 13.0, kcal = 125.0)
    private val wine = PlannedDrink("d1", "2026-10-26", "dinner", pinot, listOf("thomas", "kid", "ande"), entryId = "2026-10-26:dinner:ande+kid+thomas")

    @Test
    fun aDrinkWithAlcoholIsNeverForSomeoneWhoAvoidsIt() {
        val s = Change.UpsertPlannedDrink(wine).apply(seeded)
        val stored = s.data.drinks.single()
        assertEquals(listOf("thomas"), stored.people, "the child and the person with No alcohol are left out")
        assertTrue(stored.drink.alcoholic, "Pinot Noir at 13% is stored as alcoholic, whatever it was labelled")

        assertEquals(s, Change.SetDrinkCount("d1", "kid", 1.0).apply(s), "a child can't be counted")
        assertEquals(s, Change.SetDrinkCount("d1", "ande", 1.0).apply(s))
        assertEquals(s, Change.SetDrinkCount("d1", "nobody", 1.0).apply(s))
        assertEquals(s, Change.SetDrinkCount("gone", "thomas", 1.0).apply(s))

        // Something without alcohol is for everyone it's given to.
        val tea = PlannedDrink("d2", "2026-10-26", "dinner", DrinkPairing("Iced tea", kcal = 5.0), listOf("thomas", "kid"))
        val withTea = Change.UpsertPlannedDrink(tea).apply(s)
        assertEquals(listOf("thomas", "kid"), withTea.data.drinks.last().people)
        assertEquals(1.0, Change.SetDrinkCount("d2", "kid", 1.0).apply(withTea).data.drinkCounts.single().count)
    }

    @Test
    fun eachPersonCountsTheirOwnAndItAllUndoes() {
        val s = Change.UpsertPlannedDrink(wine).apply(seeded)
        val two = Change.SetDrinkCount("d1", "thomas", 2.0)
        assertEquals(setOf("drink-count:d1:thomas"), two.keys(s), "one record per person")
        val after = two.apply(s)
        assertEquals(listOf(DrinkCount("d1", "thomas", 2.0)), after.data.drinkCounts)
        assertEquals(s, two.inverse(s).fold(after) { acc, c -> c.apply(acc) })

        // Changing the drink leaves the counts alone; removing it takes them, and undo brings both back.
        val edited = Change.UpsertPlannedDrink(wine.copy(drink = pinot.copy(note = "Light, for the salmon"))).apply(after)
        assertEquals(after.data.drinkCounts, edited.data.drinkCounts)
        val delete = Change.DeletePlannedDrink("d1")
        assertEquals(setOf("drink:d1", "drink-count:d1:thomas"), delete.keys(after))
        val gone = delete.apply(after)
        assertTrue(gone.data.drinks.isEmpty() && gone.data.drinkCounts.isEmpty())
        assertEquals(after, delete.inverse(after).fold(gone) { acc, c -> c.apply(acc) })
        assertEquals(s, Change.SetDrinkCount("d1", "thomas", 0.0).apply(after), "0 clears it")
        assertFailsWith<IllegalArgumentException> { Change.SetDrinkCount("d1", "thomas", -1.0) }
    }

    @Test
    fun aDrinkCountsItsCaloriesAndAlcoholOrItsRecipe() {
        assertEquals(15.4, pinot.alcoholG!!, 0.05) // 150 ml × 13% × 0.789
        assertEquals(1.1, pinot.standardDrinks!!, 0.01)

        val mary = DrinkPairing("Bloody Mary with bacon", recipeId = "bloody-mary", servingMl = 200.0, abv = 9.0, kcal = 999.0)
        val per = Drinks.perDrink(mary, bloodyMary, catalog)
        assertTrue(per.proteinG > 5, "the bacon's protein counts: $per")
        assertTrue(per.kcal < 300, "the recipe's calories win over the estimate: $per")
        assertTrue(Drinks.hasAlcohol(DrinkPairing("Bloody Mary with bacon", recipeId = "bloody-mary"), bloodyMary, catalog))
        assertEquals(Nutrients(kcal = 125.0), Drinks.perDrink(pinot, null, catalog), "no recipe: calories, not macros")

        val s = listOf(
            Change.UpsertPlannedDrink(wine),
            Change.UpsertPlannedDrink(PlannedDrink("d2", "2026-10-26", "dinner", mary, listOf("thomas"))),
            Change.UpsertPlannedDrink(PlannedDrink("d3", "2026-10-27", "dinner", pinot, listOf("thomas"))),
            Change.SetDrinkCount("d1", "thomas", 2.0), Change.SetDrinkCount("d2", "thomas", 1.0), Change.SetDrinkCount("d3", "thomas", 1.0),
        ).fold(seeded) { acc, c -> c.apply(acc) }
        val recipes = s.library.recipes.associateBy { it.id }
        val day = DrinkIntake.of("thomas", "2026-10-26", s.data.drinks, s.data.drinkCounts, recipes::get, catalog)
        assertEquals(3.0, day.drinks)
        assertEquals(250.0 + per.kcal, day.nutrients.kcal, 1e-6)
        assertEquals(2 * pinot.alcoholG!! + mary.alcoholG!!, day.alcoholG, 1e-6)
        assertEquals(DrinkIntake.NONE, DrinkIntake.of("kid", "2026-10-26", s.data.drinks, s.data.drinkCounts, recipes::get, catalog))
    }

    @Test
    fun drinksOnTheirOwnCountLikeAnyOther() {
        assertEquals("drinks", PlannedDrink.ON_ITS_OWN, "the phone already stores this value")
        val mary = DrinkPairing("Bloody Mary with bacon", recipeId = "bloody-mary", servingMl = 200.0, abv = 9.0)
        val own = PlannedDrink(PlannedDrink.idFor("2026-10-26", PlannedDrink.ON_ITS_OWN, mary.name), "2026-10-26", PlannedDrink.ON_ITS_OWN, mary, listOf("thomas"))
        val wineOnItsOwn = PlannedDrink(PlannedDrink.idFor("2026-10-26", PlannedDrink.ON_ITS_OWN, pinot.name), "2026-10-26", PlannedDrink.ON_ITS_OWN, pinot, listOf("thomas"))
        assertTrue(own.onItsOwn && !wine.onItsOwn)
        assertEquals("Add Pinot Noir to 2026-10-26", Change.UpsertPlannedDrink(wineOnItsOwn).describe())
        assertEquals("Add Pinot Noir to 2026-10-26 dinner", Change.UpsertPlannedDrink(wine).describe())

        val s = listOf(
            Change.UpsertPlannedDrink(own), Change.UpsertPlannedDrink(wineOnItsOwn),
            Change.SetDrinkCount(own.id, "thomas", 1.0), Change.SetDrinkCount(wineOnItsOwn.id, "thomas", 2.0),
        ).fold(seeded) { acc, c -> c.apply(acc) }
        assertEquals(2, s.data.drinks.size)
        val recipes = s.library.recipes.associateBy { it.id }
        val day = DrinkIntake.of("thomas", "2026-10-26", s.data.drinks, s.data.drinkCounts, recipes::get, catalog)
        assertEquals(3.0, day.drinks)
        assertEquals(250.0 + Drinks.perDrink(mary, bloodyMary, catalog).kcal, day.nutrients.kcal, 1e-6)
        assertEquals(2 * pinot.alcoholG!! + mary.alcoholG!!, day.alcoholG, 1e-6)
    }

    @Test
    fun drinksTravelAndOldDataDecodesWithout() {
        val wire = Json { classDiscriminator = "kind"; encodeDefaults = true }
        for (c in listOf<Change>(Change.UpsertPlannedDrink(wine), Change.DeletePlannedDrink("d1"), Change.SetDrinkCount("d1", "thomas", 1.5))) {
            assertEquals(c, wire.decodeFromString(Change.serializer(), wire.encodeToString(Change.serializer(), c)))
        }
        val empty = wire.encodeToString(HouseholdData.serializer(), HouseholdData())
        assertFalse("drinks" in empty || "drinkCounts" in empty, "households without drinks look as they did")
        assertEquals(HouseholdData(), wire.decodeFromString(HouseholdData.serializer(), "{}"))
        assertFailsWith<IllegalArgumentException> { DrinkPairing("Rocket fuel", abv = 120.0) }
        assertEquals("2026-10-26:dinner:drink:pinot-noir", PlannedDrink.idFor("2026-10-26", "dinner", " Pinot Noir "))
    }

    private fun Snapshot.after(changes: List<Change>) = changes.fold(this) { acc, c -> c.apply(acc) }
    /** [changes] made here and then undone, each by its inverse against the state it was applied to, last first. */
    private fun Snapshot.madeAndUndone(changes: List<Change>): Snapshot {
        val steps = changes.runningFold(this) { acc, c -> c.apply(acc) }
        return changes.indices.reversed().fold(steps.last()) { acc, i -> changes[i].inverse(steps[i]).fold(acc) { a, c -> c.apply(a) } }
    }

    /** The same drinks and counts, whatever order the counts came back in. */
    private fun assertSameDrinks(expected: Snapshot, actual: Snapshot) {
        assertEquals(expected.data.drinks, actual.data.drinks)
        assertEquals(expected.data.drinkCounts.toSet(), actual.data.drinkCounts.toSet())
    }

    @Test
    fun addingADrinkCountsOneAndAddingItAgainOneMore() {
        val tea = PlannedDrink("d2", "2026-10-26", PlannedDrink.ON_ITS_OWN, DrinkPairing("Iced tea", kcal = 5.0), listOf("thomas"))
        val once = seeded.after(DrinkChanges.add(tea, null, emptyList()))
        assertEquals(listOf(DrinkCount("d2", "thomas", 1.0)), once.data.drinkCounts)

        val again = DrinkChanges.add(tea.copy(people = listOf("thomas", "kid")), once.data.drinks.single(), once.data.drinkCounts)
        val twice = once.after(again)
        assertEquals(1, twice.data.drinks.size, "one card")
        assertEquals(listOf("thomas", "kid"), twice.data.drinks.single().people)
        assertEquals(setOf(DrinkCount("d2", "thomas", 2.0), DrinkCount("d2", "kid", 1.0)), twice.data.drinkCounts.toSet())
        assertSameDrinks(once, once.madeAndUndone(again))

        // A drink from before adding counted, with nobody counted, reads as one each and goes up from there.
        val old = Change.UpsertPlannedDrink(tea).apply(seeded)
        assertEquals(listOf(DrinkCount("d2", "thomas", 1.0)), DrinkCount.withDefaults(old.data.drinks, old.data.drinkCounts))
        assertEquals(2.0, old.after(DrinkChanges.add(tea, old.data.drinks.single(), emptyList())).data.drinkCounts.single().count)
    }

    @Test
    fun countingDownToNoneTakesThePersonOffAndTheLastOneTakesTheDrinkOff() {
        val tea = PlannedDrink("d2", "2026-10-26", PlannedDrink.ON_ITS_OWN, DrinkPairing("Iced tea", kcal = 5.0), listOf("thomas", "kid"))
        val s = seeded.after(DrinkChanges.add(tea, null, emptyList()))
        val kidOff = DrinkChanges.setCount(s.data.drinks.single(), s.data.drinkCounts, "kid", 0.0)
        val one = s.after(kidOff)
        assertEquals(listOf("thomas"), one.data.drinks.single().people)
        assertEquals(listOf(DrinkCount("d2", "thomas", 1.0)), one.data.drinkCounts)
        assertSameDrinks(s, s.madeAndUndone(kidOff))

        val last = DrinkChanges.setCount(one.data.drinks.single(), one.data.drinkCounts, "thomas", 0.0)
        val none = one.after(last)
        assertTrue(none.data.drinks.isEmpty() && none.data.drinkCounts.isEmpty())
        assertSameDrinks(one, one.madeAndUndone(last))

        // Counting someone who isn't on it puts them on it.
        val back = one.after(DrinkChanges.setCount(one.data.drinks.single(), one.data.drinkCounts, "kid", 2.0))
        assertEquals(listOf("thomas", "kid"), back.data.drinks.single().people)
        assertEquals(2.0, back.data.drinkCounts.single { it.personId == "kid" }.count)
    }
}
