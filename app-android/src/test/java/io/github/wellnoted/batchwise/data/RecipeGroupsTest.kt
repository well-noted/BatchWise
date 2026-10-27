package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.importing.appexport.AppExportImporter
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.RecipeSource
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.db.AppDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Every recipe here is invented for the test. */
class RecipeGroupsTest {
    private fun ing(name: String, g: Double) = RecipeIngredient(name, null, g, MeasureUnit.G)
    private fun imported(id: Long, title: String, servings: Double, vararg ings: RecipeIngredient) =
        Recipe("r-$id", title, servings, ings.toList(), source = RecipeSource(AppExportImporter.SOURCE_KIND, id.toString()))

    private fun library(store: Store) = store.commit(
        "Recipes",
        listOf(
            imported(10, "Berry Yogurt Bowl", 1.0, ing("Greek yogurt", 200.0), ing("Berries", 80.0)),
            imported(11, "Berry Yogurt Bowl", 1.0, ing("Greek yogurt", 300.0), ing("Berries", 120.0)), // size
            imported(12, "Berry yogurt bowl ", 1.0, ing("Coconut yogurt", 200.0), ing("Berries", 80.0)), // diet
            imported(20, "Bean Chili", 4.0, ing("Black beans", 400.0)),
        ).map { Change.UpsertRecipe(it) },
    )

    @Test
    fun sameTitlesAndVariationsShowAsOneDish() {
        val store = memoryStore()
        library(store)
        // A variation made in BatchWise, with its own title, linked by parentId.
        store.commit("Variation", listOf(Change.UpsertRecipe(Recipe("v1", "Smoky Bean Chili", 4.0, listOf(ing("Black beans", 400.0), ing("Chipotle", 5.0)), parentId = "r-20", tags = setOf("variant:Smoky")))))

        val groups = RecipeGroups.of(store.summaries())
        assertEquals(2, groups.size)
        val bowl = groups.first { it.canonical.id == "r-10" }
        assertEquals(listOf("r-10", "r-11", "r-12"), bowl.members.map { it.id })
        val chili = RecipeGroups.groupOf("v1", store.summaries())!!
        assertEquals("r-20", chili.canonical.id)

        val labels = RecipeGroups.labels(bowl, store::recipe)
        assertEquals(listOf("Original", "Other amounts", "With coconut yogurt"), labels.values.toList())
        assertEquals("Smoky", RecipeGroups.labels(chili, store::recipe)["v1"])
    }

    @Test
    fun aCategoryAppliesToEveryVersionAndUndoes() {
        val store = memoryStore()
        library(store)
        assertEquals(MealCategory.MAIN, MealCategory.of(store.recipe("r-12")!!.tags, "Berry Yogurt Bowl"))
        val ids = Categories.set(store, listOf("r-10"), MealCategory.BREAKFAST)
        listOf("r-10", "r-11", "r-12").forEach { assertEquals(MealCategory.BREAKFAST, MealCategory.tagged(store.recipe(it)!!.tags), it) }
        assertNull(MealCategory.tagged(store.recipe("r-20")!!.tags))
        // Changing it again replaces the tag rather than adding a second one.
        Categories.set(store, listOf("r-11"), MealCategory.SNACK)
        assertEquals(setOf("meal:snack"), store.recipe("r-12")!!.tags)
        store.undo(store.latestUndoable()!!.localId)
        ids.reversed().forEach { store.undo(it) }
        assertTrue(store.recipe("r-10")!!.tags.isEmpty())
    }

    @Test
    fun theAssistantSavesAVariationAndFilesDishes() {
        val store = memoryStore()
        library(store)
        val catalog = AppCatalog(store, testFoods())
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

        val saved = tools.execute("save_recipe", obj("""{"recipe":{"id":"chili-hp","title":"Bean Chili","servings":4,"ingredients":[{"name":"Black beans","quantity":400,"unit":"G"},{"name":"Turkey mince","quantity":300,"unit":"G"}]},"variant_of":"r-20","variant_label":"High protein","category":"main"}"""))
        assertTrue(!saved.isError, saved.result.toString())
        val v = store.recipe("chili-hp")!!
        assertEquals("r-20", v.parentId)
        assertEquals(setOf("variant:High protein", "meal:main"), v.tags)

        val found = tools.execute("search_recipes", obj("""{"query":"chili"}""")).result.jsonArray
        assertEquals(1, found.size, "one result per dish")
        assertEquals(listOf("Original", "High protein"), found[0].jsonObject["versions"]!!.jsonArray.map { it.jsonObject["label"]!!.jsonPrimitive.content })

        val open = tools.execute("list_uncategorized", obj("{}")).result.jsonObject
        assertEquals(1, open["total"]!!.jsonPrimitive.content.toInt()) // the bowl; the chili now has a category
        assertEquals("main", open["dishes"]!!.jsonArray[0].jsonObject["guess"]!!.jsonPrimitive.content)
        val filed = tools.execute("categorize_recipes", obj("""{"recipe_ids":["r-10"],"category":"breakfast"}"""))
        assertTrue(!filed.isError && filed.undoId != null)
        assertEquals(0, tools.execute("list_uncategorized", obj("{}")).result.jsonObject["total"]!!.jsonPrimitive.content.toInt())
        assertTrue(tools.execute("categorize_recipes", obj("""{"recipe_ids":["r-10"],"category":"brunch"}""")).isError)
    }

    @Test
    fun upgradingFillsParentIdsFromTheRecipes() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        AppDatabase.Schema.create(driver)
        val store = Store(driver)
        store.commit("Fork", listOf(Change.UpsertRecipe(Recipe("a", "A", 1.0, emptyList())), Change.UpsertRecipe(Recipe("b", "B", 1.0, emptyList(), parentId = "a"))))
        // A version 2 database: no parent_id column yet.
        driver.execute(null, "ALTER TABLE recipe DROP COLUMN parent_id", 0)
        AppSchema.upgradeToV3(driver)
        AppSchema.upgradeToV3(driver) // safe twice
        assertEquals("a", Store(driver).summaries().first { it.id == "b" }.parentId)
    }
}
