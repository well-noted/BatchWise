package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.state.Change
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Drink pairings are off unless turned on, and alcohol needs its own switch and a person who doesn't avoid it. */
class DrinksTest {
    @Test
    fun offByDefaultAndAlcoholOnlyWhenAllowed() {
        val store = memoryStore()
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0))))
        ThisPhone.set(store, "a")
        assertFalse(Drinks.on(store))
        assertFalse(Drinks.alcohol(store))

        Drinks.setAlcohol(store, true)
        assertFalse(Drinks.alcohol(store), "the alcohol switch does nothing with pairings off")
        Drinks.setOn(store, true)
        assertTrue(Drinks.alcohol(store))

        // Someone who avoids alcohol never gets it on their phone.
        val noAlcohol = DietRule("no_alcohol", "No alcohol", setOf(FoodTrait.ALCOHOL))
        store.commit("Avoid", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0, restrictions = listOf(Restriction(noAlcohol, Severity.PREFERENCE))))))
        assertTrue(Drinks.personAvoidsAlcohol(store))
        assertFalse(Drinks.alcohol(store))
    }

    @Test
    fun theQuestionFitsTheMealAndTheSetting() {
        val toast = Recipe("t", "Egg toast", 1.0, emptyList())
        val sober = Drinks.question(toast, MealCategory.BREAKFAST, alcohol = false)
        assertTrue("breakfast" in sober && "No alcohol at all" in sober)
        val brunch = Drinks.question(toast, MealCategory.BREAKFAST, alcohol = true)
        assertTrue("at least one non-alcoholic" in brunch)
    }
}
