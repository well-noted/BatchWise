package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecipeGroupsTest {
    private fun r(id: String, title: String, vararg ing: String, parent: String? = null, tags: Set<String> = emptySet()) =
        Recipe(id, title, 2.0, ing.map { RecipeIngredient(it, quantity = 1.0, unit = MeasureUnit.CUP) }, parentId = parent, tags = tags)

    private val library = listOf(
        r("lib-2", "chicken  tikka", "Chicken", "Yogurt"),
        r("lib-1", "Chicken Tikka", "Chicken", "Yogurt", "Cream"),
        r("mine-1", "Tikka, no dairy", "Chicken", "Coconut milk", parent = "lib-1", tags = setOf("variant:Dairy-free")),
        r("lib-3", "Protein Bars", "Oats", "Whey", tags = setOf("meal:breakfast")),
        r("lib-4", "Overnight oats", "Oats"),
    )
    private val byId = library.associateBy { it.id }

    @Test
    fun eachDishShowsOnceWithItsVersions() {
        val groups = RecipeGroups.of(library)
        assertEquals(listOf("Chicken Tikka", "Overnight oats", "Protein Bars"), groups.map { it.canonical.title })
        val tikka = groups.first()
        assertEquals("lib-1", tikka.canonical.id, "the lowest-numbered original leads")
        assertEquals(setOf("lib-1", "lib-2", "mine-1"), tikka.members.map { it.id }.toSet())

        val labels = RecipeGroups.labels(tikka, byId::get)
        assertEquals("Original", labels["lib-1"])
        assertEquals("Dairy-free", labels["mine-1"])
        assertEquals("lib-1", RecipeGroups.groupOf("mine-1", library)?.canonical?.id)
    }

    @Test
    fun categoriesAreTaggedOrGuessed() {
        val groups = RecipeGroups.of(library).associateBy { it.canonical.id }
        assertEquals(MealCategory.MAIN, groups["lib-1"]!!.category)
        assertNull(groups["lib-1"]!!.categorySet)
        assertEquals(MealCategory.BREAKFAST, groups["lib-3"]!!.category, "a tag beats the title guess (bars would be a snack)")
        assertEquals(MealCategory.SNACK, MealCategory.guess("Protein Bars"))
        assertEquals(MealCategory.BREAKFAST, groups["lib-4"]!!.category)
        assertEquals(MealCategory.MAIN, MealCategory.parse("Lunch/Dinner"))
        assertNull(MealCategory.parse("dessert"))
    }

    @Test
    fun categorizingCoversEveryVersion() {
        val changes = MealCategory.changes(RecipeGroups.of(library), listOf("mine-1"), MealCategory.MAIN, byId::get)
        assertEquals(setOf("lib-1", "lib-2", "mine-1"), changes.map { it.recipe.id }.toSet())
        assertTrue(changes.all { "meal:main" in it.recipe.tags })
        assertTrue(changes.first { it.recipe.id == "mine-1" }.recipe.tags.contains("variant:Dairy-free"))

        val cleared = MealCategory.changes(RecipeGroups.of(library), listOf("lib-3"), null, byId::get).single()
        assertTrue(cleared.recipe.tags.none { it.startsWith("meal:") })
        assertTrue(MealCategory.changes(RecipeGroups.of(library), listOf("lib-3"), MealCategory.BREAKFAST, byId::get).isEmpty(), "already filed")
    }
}
