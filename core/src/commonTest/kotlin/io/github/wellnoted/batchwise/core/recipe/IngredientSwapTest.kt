package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class IngredientSwapTest {
    private val wheat = Food("f:wws", "Whole wheat spaghetti", Nutrients(kcal = 350.0), densityGPerMl = 0.4, unitWeightsG = mapOf("item" to 100.0))
    private val banza = Food("f:banza", "Banza chickpea spaghetti", Nutrients(kcal = 360.0), densityGPerMl = 0.4, unitWeightsG = mapOf("item" to 100.0))
    private val banzaNoVolume = banza.copy(densityGPerMl = null, unitWeightsG = emptyMap())

    private fun line(name: String, food: String? = null, q: Double? = 200.0, unit: MeasureUnit? = MeasureUnit.G) =
        RecipeIngredient(name, food, q, unit, role = Role.CARB)

    private fun recipe(id: String, title: String, ingredients: List<RecipeIngredient>, vararg steps: String) =
        Recipe(id, title, 4.0, ingredients, steps.map { Step(it) })

    private val bolognese = recipe(
        "bolognese", "Whole Wheat Spaghetti with Meat Sauce",
        listOf(line("whole wheat spaghetti", wheat.id), line("ground turkey", "f:turkey")),
        "Boil the whole wheat spaghetti until tender.", "Toss the Spaghetti with the sauce.", "Serve hot.",
    )

    private fun plan(vararg recipes: Recipe, to: Food = banza, exclude: SwapExclusions = SwapExclusions(), rename: Boolean = true, unused: Boolean = false) =
        IngredientSwap.plan(recipes.toList(), wheat, to, exclude, renameText = rename, reportUnused = unused)

    @Test
    fun relinksRenamesAndRewritesTitleAndSteps() {
        val p = plan(bolognese)
        assertEquals(1, p.recipesChanged)
        assertEquals(1, p.linesChanged)
        val r = p.swaps.single().recipe
        assertEquals("Banza Chickpea Spaghetti with Meat Sauce", r.title)
        assertEquals(banza.id, r.ingredients[0].foodId)
        assertEquals("Banza chickpea spaghetti", r.ingredients[0].name)
        assertEquals(200.0, r.ingredients[0].quantity)
        assertEquals(MeasureUnit.G, r.ingredients[0].unit)
        assertEquals(Role.CARB, r.ingredients[0].role)
        assertEquals("Boil the Banza chickpea spaghetti until tender.", r.steps[0].text)
        assertEquals("Toss the Banza chickpea spaghetti with the sauce.", r.steps[1].text)
        assertEquals("Serve hot.", r.steps[2].text)
        assertEquals(listOf(null, 0, 1), p.swaps.single().edits.map { it.stepIndex })
        assertEquals("f:turkey", r.ingredients[1].foodId)
        assertTrue(p.skipped.isEmpty())
    }

    @Test
    fun linesAlreadyLinkedToTheOldFoodAreRelinkedEvenWithADifferentName() {
        val r = recipe("r", "Noodle bowl", listOf(line("noodles", wheat.id)), "Boil the noodles.")
        val p = plan(r)
        val line = p.swaps.single().recipe.ingredients[0]
        assertEquals(banza.id, line.foodId)
        assertEquals("Banza chickpea spaghetti", line.name)
        assertEquals(false, p.swaps.single().lines[0].wasUnlinked)
    }

    @Test
    fun anUnlinkedLineWithTheOldNameIsLinkedToo() {
        val r = recipe("r", "Pasta night", listOf(line("Whole Wheat Spaghetti", null)))
        val s = plan(r).swaps.single()
        assertEquals(true, s.lines[0].wasUnlinked)
        assertEquals(banza.id, s.recipe.ingredients[0].foodId)
    }

    @Test
    fun aLineLinkedToAnotherFoodIsNotTouched() {
        val r = recipe("r", "Rice", listOf(line("whole wheat spaghetti", "f:other")))
        assertEquals(0, plan(r).recipesChanged)
    }

    @Test
    fun pluralsAndHyphensMatchButPartialWordsDoNot() {
        val r = recipe(
            "r", "Pasta", listOf(line("whole-wheat spaghetti", wheat.id)),
            "Cook the whole wheat spaghettis.", "Add whole-wheat spaghetti.", "Stir the superspaghetti and spaghettini.",
        )
        val s = plan(r).swaps.single().recipe
        assertEquals("Cook the Banza chickpea spaghettis.", s.steps[0].text)
        assertEquals("Add Banza chickpea spaghetti.", s.steps[1].text)
        assertEquals("Stir the superspaghetti and spaghettini.", s.steps[2].text)
    }

    @Test
    fun theBareNameInAStepIsRewrittenButNotInAnUnrelatedPhrase() {
        val r = recipe(
            "r", "Dinner", listOf(line("whole wheat spaghetti", wheat.id), line("spaghetti sauce", "f:sauce", 1.0, MeasureUnit.CAN)),
            "Boil the spaghetti.", "Warm the spaghetti sauce.", "Toss spaghetti with spaghetti sauce.", "Save the spaghetti squash.",
        )
        val p = plan(r)
        val steps = p.swaps.single().recipe.steps.map { it.text }
        assertEquals("Boil the Banza chickpea spaghetti.", steps[0])
        assertEquals("Warm the spaghetti sauce.", steps[1])
        assertEquals("Toss Banza chickpea spaghetti with spaghetti sauce.", steps[2])
        assertEquals("Save the spaghetti squash.", steps[3])
        assertEquals("spaghetti sauce", p.swaps.single().recipe.ingredients[1].name)
        assertTrue(p.skipped.any { it.where == "step 4" && "squash" in it.reason })
    }

    @Test
    fun stepsNeverGainAnAmount() {
        val s = plan(bolognese).swaps.single().recipe
        assertTrue(s.steps.none { st -> st.text.any { it.isDigit() } })
    }

    @Test
    fun thisIsIdempotentAndNeverDoublesTheNewName() {
        val first = plan(bolognese).swaps.single().recipe
        val second = IngredientSwap.plan(listOf(first), banza, banza.copy(id = "f:other", name = "Other pasta"), renameText = true)
        // Swapping the new food onward renames cleanly from the new name.
        assertEquals("Other pasta", second.swaps.single().recipe.ingredients[0].name)
        // The text that already says the new name is not rewritten by an old-food swap.
        val mixed = recipe("m", "Mixed", listOf(line("whole wheat spaghetti", wheat.id)), "Boil the Banza chickpea spaghetti, then the spaghetti.")
        assertEquals("Boil the Banza chickpea spaghetti, then the Banza chickpea spaghetti.", plan(mixed).swaps.single().recipe.steps[0].text)
    }

    @Test
    fun excludedRecipeIdsAndTextPatternsAreSkippedWithAReason() {
        val lasagna = recipe("lasagna", "Lasagna", listOf(line("lasagna sheets", wheat.id)), "Layer the lasagna sheets.")
        val sheets = recipe("bake", "Veggie bake", listOf(line("whole wheat spaghetti", wheat.id), line("lasagna sheets", wheat.id)))
        val p = plan(bolognese, lasagna, sheets, exclude = SwapExclusions(recipeIds = setOf("bolognese"), textPatterns = listOf("lasagna")))
        // "bake" keeps its lasagna line but its other line still swaps; the other two are skipped whole.
        assertEquals(listOf("bake"), p.swaps.map { it.recipe.id })
        assertEquals(setOf("bolognese", "lasagna", "bake"), p.skipped.map { it.recipeId }.toSet())
        assertTrue(p.skipped.first { it.recipeId == "bolognese" }.reason.contains("id"))
        assertTrue(p.skipped.first { it.recipeId == "lasagna" }.reason.contains("title"))
    }

    @Test
    fun aPatternOnOneLineLeavesThatLineAloneButSwapsTheRest() {
        val r = recipe("bake", "Veggie bake", listOf(line("whole wheat spaghetti", wheat.id), line("lasagna sheets", wheat.id)))
        val p = plan(r, exclude = SwapExclusions(textPatterns = listOf("lasagna")))
        val saved = p.swaps.single().recipe
        assertEquals(banza.id, saved.ingredients[0].foodId)
        assertEquals(wheat.id, saved.ingredients[1].foodId)
        assertEquals("lasagna sheets", saved.ingredients[1].name)
        assertEquals(1, p.skipped.single().lineIndex)
    }

    @Test
    fun twoLinesForTheOldFoodMakeTheRecipeSkipped() {
        val r = recipe("two", "Two pastas", listOf(line("whole wheat spaghetti", wheat.id), line("spaghetti for kids", wheat.id)))
        val p = plan(r)
        assertEquals(0, p.recipesChanged)
        assertTrue(p.skipped.single().reason.contains("2 lines"))
    }

    @Test
    fun aRecipeThatAlreadyHasTheNewFoodIsSkipped() {
        val r = recipe("dup", "Dup", listOf(line("whole wheat spaghetti", wheat.id), line("banza", banza.id)))
        assertTrue(plan(r).skipped.single().reason.contains("twice"))
    }

    @Test
    fun anAmountTheNewFoodCantUseIsSkippedWithAReason() {
        val cups = recipe("cups", "Cups", listOf(line("whole wheat spaghetti", wheat.id, 2.0, MeasureUnit.CUP)))
        val p = plan(cups, to = banzaNoVolume)
        assertEquals(0, p.recipesChanged)
        assertTrue(p.skipped.single().reason.contains("density"))
        // Grams carry over to any food, and so does a line with no amount.
        assertEquals(1, plan(recipe("g", "G", listOf(line("whole wheat spaghetti", wheat.id))), to = banzaNoVolume).recipesChanged)
        assertEquals(1, plan(recipe("n", "N", listOf(line("whole wheat spaghetti", wheat.id, null, null))), to = banzaNoVolume).recipesChanged)
        val items = recipe("items", "Items", listOf(line("whole wheat spaghetti", wheat.id, 3.0, MeasureUnit.ITEM)))
        assertTrue(plan(items, to = banzaNoVolume).skipped.single().reason.contains("item"))
    }

    @Test
    fun renameTextFalseOnlyRelinks() {
        val s = plan(bolognese, rename = false).swaps.single()
        assertEquals(banza.id, s.recipe.ingredients[0].foodId)
        assertEquals("whole wheat spaghetti", s.recipe.ingredients[0].name)
        assertEquals(bolognese.title, s.recipe.title)
        assertEquals(bolognese.steps, s.recipe.steps)
        assertTrue(s.edits.isEmpty())
    }

    @Test
    fun recipesThatDontUseTheOldFoodAreOnlyListedWhenAsked() {
        val other = recipe("o", "Salad", listOf(line("lettuce", "f:lettuce")))
        assertTrue(plan(other).skipped.isEmpty())
        assertEquals("it doesn't use Whole wheat spaghetti", plan(other, unused = true).skipped.single().reason)
    }

    @Test
    fun theSameFoodTwiceIsRefused() {
        assertFailsWith<IllegalArgumentException> { IngredientSwap.plan(listOf(bolognese), wheat, wheat) }
    }

    @Test
    fun aNewNameOverridesTheFoodsOwn() {
        val p = IngredientSwap.plan(listOf(bolognese), wheat, banza, newName = "Banza pasta")
        assertEquals("Banza Pasta with Meat Sauce", p.swaps.single().recipe.title)
        assertEquals("Banza pasta", p.swaps.single().recipe.ingredients[0].name)
    }
}
