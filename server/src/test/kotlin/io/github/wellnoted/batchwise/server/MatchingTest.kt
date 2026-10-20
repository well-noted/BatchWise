package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.foods.UsdaDatabase
import io.github.wellnoted.batchwise.server.store.Change
import io.github.wellnoted.batchwise.server.store.FileStore
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Builds a tiny foods.sqlite with the exact tools/usda-builder schema. Values are rounded generic figures. */
fun buildFoodsDb(path: Path) {
    DriverManager.getConnection("jdbc:sqlite:$path").use { c ->
        c.createStatement().use { st ->
            st.executeUpdate(
                """CREATE TABLE food (fdc_id INTEGER PRIMARY KEY, name TEXT NOT NULL, data_type TEXT NOT NULL, category TEXT,
                   kcal REAL, protein_g REAL, fat_g REAL, carbs_total_g REAL, fiber_g REAL, sugar_g REAL, sodium_mg REAL, sat_fat_g REAL)""",
            )
            st.executeUpdate("CREATE TABLE portion (fdc_id INTEGER NOT NULL REFERENCES food(fdc_id), unit TEXT NOT NULL, amount REAL NOT NULL, gram_weight REAL NOT NULL, modifier TEXT)")
            st.executeUpdate("CREATE VIRTUAL TABLE food_fts USING fts5(name, content='food', content_rowid='fdc_id')")
        }
        val foods = listOf(
            arrayOf<Any?>(1, "Chicken, broilers or fryers, breast, meat only, raw", "sr_legacy", "Poultry Products", 120.0, 22.5, 2.6, 0.0, 0.0, 0.0, 45.0, 0.6),
            arrayOf<Any?>(2, "Rice, white, long-grain, regular, cooked", "sr_legacy", "Cereal Grains and Pasta", 130.0, 2.7, 0.3, 28.2, 0.4, 0.1, 1.0, 0.1),
            arrayOf<Any?>(3, "Oil, olive, salad or cooking", "sr_legacy", "Fats and Oils", 884.0, 0.0, 100.0, 0.0, 0.0, 0.0, 2.0, 13.8),
            arrayOf<Any?>(4, "Spices, paprika", "sr_legacy", "Spices and Herbs", 282.0, 14.1, 12.9, 54.0, 34.9, 10.3, 68.0, null),
            arrayOf<Any?>(5, "Yogurt, Greek, plain, nonfat", "sr_legacy", "Dairy and Egg Products", 59.0, 10.3, 0.4, 3.6, 0.0, 3.2, 36.0, 0.1),
            arrayOf<Any?>(6, "Yogurt, Greek, plain, whole milk", "sr_legacy", "Dairy and Egg Products", 97.0, 9.0, 5.0, 4.0, 0.0, 4.0, 35.0, 2.4),
        )
        c.prepareStatement("INSERT INTO food VALUES (?,?,?,?,?,?,?,?,?,?,?,?)").use { st ->
            for (row in foods) {
                row.forEachIndexed { i, v -> if (v == null) st.setNull(i + 1, java.sql.Types.REAL) else st.setObject(i + 1, v) }
                st.executeUpdate()
            }
        }
        c.prepareStatement("INSERT INTO portion VALUES (?,?,?,?,?)").use { st ->
            listOf(arrayOf<Any?>(3, "tbsp", 1.0, 13.5, null), arrayOf<Any?>(4, "tsp", 1.0, 2.3, null), arrayOf<Any?>(2, "cup", 1.0, 158.0, null)).forEach { row ->
                row.forEachIndexed { i, v -> if (v == null) st.setNull(i + 1, java.sql.Types.VARCHAR) else st.setObject(i + 1, v) }
                st.executeUpdate()
            }
        }
        c.createStatement().use { it.executeUpdate("INSERT INTO food_fts(food_fts) VALUES('rebuild')") }
    }
}

class MatchingTest {
    private val admin = Principal.admin("a", "admin")

    private fun service(): BatchWiseService {
        val dir = Files.createTempDirectory("bw-match")
        buildFoodsDb(dir.resolve("foods.sqlite"))
        val usda = UsdaDatabase.open(dir.resolve("foods.sqlite"))!!
        val service = BatchWiseService(FileStore(dir), usda)
        runBlocking {
            service.submit(
                admin, "seed",
                listOf(
                    Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                    Change.UpsertRecipe(
                        Recipe(
                            "imp-1", "Imported Bowl", 2.0,
                            listOf(
                                RecipeIngredient("Chicken breast", quantity = 400.0, unit = MeasureUnit.G),
                                RecipeIngredient("White rice, cooked", quantity = 400.0, unit = MeasureUnit.G),
                                RecipeIngredient("Olive oil", quantity = 10.0, unit = MeasureUnit.ML),
                                RecipeIngredient("Smoked paprika", quantity = 1.0, unit = MeasureUnit.TSP),
                                RecipeIngredient("Greek yogurt", quantity = 100.0, unit = MeasureUnit.G),
                            ),
                        ),
                    ),
                ),
            )
        }
        return service
    }

    @Test
    fun loadsUsdaFoodsWithDensityAndRoles() {
        val s = service()
        val oil = s.catalog().food("usda:3")!!
        assertEquals(13.5 / 14.78676478125, oil.densityGPerMl!!, 1e-9)
        assertEquals(Role.FAT, oil.defaultRole)
        assertTrue(s.catalog().food("usda:4")!!.per100g.missing.isNotEmpty(), "paprika's sat fat is unknown, not zero")
        assertNull(s.catalog().food("usda:999"))
        assertEquals("Spices, paprika", s.searchFoods("smoked paprika").first().name)
    }

    @Test
    fun matchesConfirmsAndThenPortions() = runBlocking<Unit> {
        val s = service()
        // Before matching, the recipe has no resolvable energy.
        assertTrue(runCatching { s.portions("imp-1", listOf("thomas"), "2026-10-19", "dinner") }.isFailure ||
            s.portions("imp-1", listOf("thomas"), "2026-10-19", "dinner").first!!.portions.isEmpty())

        val report = s.matchRecipes(admin, null, apply = true)
        assertEquals("applied", report.status)
        assertEquals(3, report.linesMatched)
        // USDA only has plain paprika, and plain "Greek yogurt" could be either fat level, so a person decides both.
        assertEquals(setOf("Smoked paprika", "Greek yogurt"), report.needsReview.map { it.name }.toSet())
        assertEquals("usda:4", report.needsReview.first { it.name == "Smoked paprika" }.candidates.first().foodId)
        val recipe = s.recipe("imp-1")
        assertEquals("usda:1", recipe.ingredients[0].foodId)
        assertEquals(Role.PROTEIN, recipe.ingredients[0].role)
        assertEquals(Role.CARB, recipe.ingredients[1].role)

        // Confirming applies everywhere and is remembered.
        assertEquals("applied", s.confirmMatch(admin, "Greek yogurt", "usda:5").status)
        s.confirmMatch(admin, "Smoked paprika", "usda:4")
        assertEquals("usda:5", s.recipe("imp-1").ingredients[4].foodId)
        assertEquals("usda:5", s.snapshot.data.ingredientMatches["greek yogurt"])
        assertTrue(s.matchRecipes(admin, null, apply = false).needsReview.isEmpty())

        val (ep, problems) = s.portions("imp-1", listOf("thomas"), "2026-10-19", "dinner")
        assertTrue(problems.isEmpty(), problems.toString())
        val portion = assertNotNull(ep).portions.single()
        assertEquals(660.0, portion.solution.nutrients.kcal, 660 * 0.03)
    }
}
