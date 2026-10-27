package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

/** The recipe list, dishes and user foods [Store] keeps between writes. Every recipe here is invented. */
class StoreCacheTest {
    private fun r(id: String, title: String, parentId: String? = null) =
        Recipe(id, title, 2.0, listOf(RecipeIngredient("Rice", null, 100.0, MeasureUnit.G)), parentId = parentId)

    private fun Store.add(vararg rs: Recipe) = commit("Recipes", rs.map { Change.UpsertRecipe(it) })

    @Test
    fun indexIsKeptUntilARecipeChanges() {
        val s = memoryStore()
        s.add(r("a", "Bean Chili"), r("b", "Bean Chili"), r("c", "Oat Bowl"))
        val first = s.recipeIndex()
        assertSame(first, s.recipeIndex())
        assertSame(first.groups, s.recipeIndex().groups)

        // Writes that don't touch recipes keep it.
        s.setMeta("anything", "1")
        s.setChecked("list", "item", true)
        s.commit("Plan", listOf(Change.SetDislikes(listOf("olives"))))
        assertSame(first, s.recipeIndex())

        s.add(r("d", "Bean Chili (my way)", parentId = "a"))
        val second = s.recipeIndex()
        assertNotSame(first, second)
        assertEquals(listOf("a", "b", "d"), second.groupOf("d")!!.members.map { it.id })
    }

    @Test
    fun everyRecipeTableWriteDropsTheIndex() {
        val s = memoryStore()
        s.add(r("a", "Bean Chili"), r("b", "Oat Bowl"))

        s.recipeIndex()
        s.setImagePath("a", "/photos/a.jpg")
        assertEquals("/photos/a.jpg", s.summaries().first { it.id == "a" }.imagePath)

        s.recipeIndex()
        s.setVariants(mapOf("b" to "a"))
        assertEquals("a", s.summaries().first { it.id == "b" }.variantOf)
        assertEquals(1, s.recipeIndex().groups.size)

        s.recipeIndex()
        s.commit("Delete", listOf(Change.DeleteRecipe("b")))
        assertEquals(listOf("a"), s.summaries().map { it.id })
        assertNull(s.recipeIndex().groupOf("b"))

        s.recipeIndex()
        s.applyRemote(listOf(Change.UpsertRecipe(r("c", "Lentil Soup"))))
        assertEquals(listOf("a", "c"), s.summaries().map { it.id })

        s.recipeIndex()
        s.replaceWith(Snapshot(BatchWiseDocument(recipes = listOf(r("z", "Zucchini Bake")))))
        assertEquals(listOf("z"), s.summaries().map { it.id })
    }

    @Test
    fun groupOfMatchesCoreForEveryRecipe() {
        val s = memoryStore()
        s.add(
            r("a", "Bean Chili"), r("b", "bean chili "), r("c", "Smoky Chili", parentId = "a"),
            r("d", "Oat Bowl"), r("e", "Lentil Soup"), r("f", "Lentil Soup"), r("g", "Soup for Two", parentId = "missing"),
        )
        val index = s.recipeIndex()
        assertEquals(RecipeGroups.of(s.summaries()).map { g -> g.members.map { it.id } }, index.groups.map { g -> g.members.map { it.id } })
        for (id in listOf("a", "b", "c", "d", "e", "f", "g", "nope")) {
            assertEquals(RecipeGroups.groupOf(id, s.summaries())?.members?.map { it.id }, index.groupOf(id)?.members?.map { it.id }, id)
        }
    }

    @Test
    fun userFoodsAreKeptUntilAFoodChanges() {
        val s = memoryStore()
        val catalog = AppCatalog(s, null)
        val oats = Food(id = "user:oats", name = "Rolled oats", per100g = Nutrients(kcal = 380.0))
        s.commit("Food", listOf(Change.UpsertFood(oats)))
        val first = s.userFoodsById()
        assertEquals(oats, catalog.food("user:oats"))

        s.setMeta("anything", "1")
        s.add(r("a", "Oat Bowl"))
        assertSame(first, s.userFoodsById())

        s.commit("Aisle", listOf(Change.UpsertFood(oats.copy(storeSection = "Breakfast"))))
        assertEquals("Breakfast", catalog.food("user:oats")?.storeSection)

        s.commit("Remove", listOf(Change.DeleteFood("user:oats")))
        assertNull(catalog.food("user:oats"))
    }

    @Test
    fun householdAndMatchesAreKeptUntilTheyChange() {
        val s = memoryStore()
        assertNull(s.household())
        s.commit("People", listOf(Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1800.0))))
        val h = s.household()!!
        assertEquals(listOf("ande"), h.people.map { it.id })
        s.add(r("a", "Bean Chili"))
        s.setMeta("anything", "1")
        assertSame(h, s.household())

        s.applyRemote(listOf(Change.UpsertPerson(Person("sam", "Sam", kcalOverride = 2000.0))))
        assertEquals(listOf("ande", "sam"), s.household()!!.people.map { it.id })

        s.commit("Match", listOf(Change.SetMatchMemory("rice", "usda:2")))
        val m = s.confirmedMatches()
        assertEquals(mapOf("rice" to "usda:2"), m)
        s.commit("Plan", listOf(Change.SetDislikes(listOf("olives"))))
        assertSame(m, s.confirmedMatches())
        val forget = s.commit("Forget", listOf(Change.SetMatchMemory("rice", null)))!!
        assertEquals(emptyMap(), s.confirmedMatches())
        s.undo(forget)
        assertEquals(mapOf("rice" to "usda:2"), s.confirmedMatches())

        // A snapshot from the server replaces the matches.
        s.replaceWith(Snapshot())
        assertEquals(emptyMap(), s.confirmedMatches())
    }

    @Test
    fun batchedWritesTickOnceAndOnlyHoldBackTheirOwnThread() {
        val s = memoryStore()
        val v0 = s.changes.value
        s.batched {
            s.setMeta("a", "1")
            s.commit("Plan", listOf(Change.SetDislikes(listOf("olives"))))
            assertEquals(v0, s.changes.value)
            // An edit made meanwhile on another thread shows at once.
            kotlin.concurrent.thread { s.setMeta("b", "2") }.join()
            assertEquals(v0 + 1, s.changes.value)
        }
        assertEquals(v0 + 2, s.changes.value)
        assertEquals("1", s.meta("a"))
    }

    @Test
    fun aLoadOverlappingAWriteIsNotKept() {
        var source = "old"
        lateinit var cached: Cached<String>
        var loads = 0
        cached = Cached {
            loads++
            source.also {
                // A write lands while this load is reading.
                if (loads == 1) {
                    source = "new"
                    cached.invalidate()
                }
            }
        }
        assertEquals("old", cached.get())
        assertEquals("new", cached.get())
        assertEquals("new", cached.get())
        assertEquals(2, loads)
    }
}
