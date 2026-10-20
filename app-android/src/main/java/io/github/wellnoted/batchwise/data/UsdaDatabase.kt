package io.github.wellnoted.batchwise.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.food.UsdaFoodRow
import io.github.wellnoted.batchwise.core.food.UsdaFoods
import io.github.wellnoted.batchwise.core.food.UsdaPortionRow
import io.github.wellnoted.batchwise.core.matching.FoodSearch
import java.util.concurrent.ConcurrentHashMap

/**
 * Read-only access to the bundled USDA `foods.sqlite` (built by
 * tools/usda-builder). A port of the server's `UsdaDatabase` to androidx.sqlite,
 * so the app and server turn rows into [Food]s the same way, via [UsdaFoods].
 *
 * The connection must come from a SQLite build with FTS5 (the bundled driver
 * on Android; Android's system SQLite doesn't have it).
 */
class UsdaDatabase(private val conn: SQLiteConnection) : FoodCatalog, FoodSearch, AutoCloseable {
    private val cache = ConcurrentHashMap<Long, Food>()

    val size: Int = synchronized(conn) { conn.prepare("SELECT count(*) FROM food").use { it.step(); it.getLong(0).toInt() } }

    override fun food(id: String): Food? {
        val fdc = id.removePrefix("usda:").takeIf { id.startsWith("usda:") }?.toLongOrNull() ?: return null
        cache[fdc]?.let { return it }
        return synchronized(conn) { load(listOf(fdc)) }.firstOrNull()?.also { cache[fdc] = it }
    }

    override fun candidates(tokens: List<String>, limit: Int): List<Food> {
        if (tokens.isEmpty()) return emptyList()
        // Prefix match on each token, OR-ed together. The matcher does the real ranking.
        val query = tokens.distinct().joinToString(" OR ") { "\"" + it.replace("\"", "") + "\"*" }
        val ids = synchronized(conn) {
            conn.prepare("SELECT rowid FROM food_fts WHERE food_fts MATCH ? ORDER BY bm25(food_fts) LIMIT ?").use { st ->
                st.bindText(1, query)
                st.bindLong(2, limit.toLong())
                buildList { while (st.step()) add(st.getLong(0)) }
            }
        }
        val missing = ids.filterNot { cache.containsKey(it) }
        if (missing.isNotEmpty()) synchronized(conn) { load(missing) }.forEach { cache[it.source!!.usdaFdcId!!] = it }
        return ids.mapNotNull { cache[it] }
    }

    private fun load(ids: List<Long>): List<Food> {
        if (ids.isEmpty()) return emptyList()
        // SQLite's default variable limit is 999 on older builds.
        return ids.chunked(500).flatMap(::loadChunk)
    }

    private fun loadChunk(ids: List<Long>): List<Food> {
        val placeholders = ids.joinToString(",") { "?" }
        val rows = conn.prepare(
            "SELECT fdc_id, name, data_type, category, kcal, protein_g, fat_g, carbs_total_g, fiber_g, sugar_g, sodium_mg, sat_fat_g " +
                "FROM food WHERE fdc_id IN ($placeholders)",
        ).use { st ->
            ids.forEachIndexed { i, id -> st.bindLong(i + 1, id) }
            buildList {
                while (st.step()) add(
                    UsdaFoodRow(
                        st.getLong(0), st.getText(1), st.getText(2), st.textOrNull(3),
                        st.double(4), st.double(5), st.double(6), st.double(7),
                        st.double(8), st.double(9), st.double(10), st.double(11),
                    ),
                )
            }
        }
        val portions = conn.prepare("SELECT fdc_id, unit, amount, gram_weight, modifier FROM portion WHERE fdc_id IN ($placeholders)").use { st ->
            ids.forEachIndexed { i, id -> st.bindLong(i + 1, id) }
            buildList {
                while (st.step()) add(UsdaPortionRow(st.getLong(0), st.getText(1), st.getDouble(2), st.getDouble(3), st.textOrNull(4)))
            }
        }.groupBy { it.fdcId }
        return rows.map { withSection(UsdaFoods.toFood(it, portions[it.fdcId].orEmpty())) }
    }

    private fun SQLiteStatement.double(i: Int): Double? = if (isNull(i)) null else getDouble(i)
    private fun SQLiteStatement.textOrNull(i: Int): String? = if (isNull(i)) null else getText(i)

    override fun close() = synchronized(conn) { conn.close() }

    companion object {
        /**
         * Store aisle for a USDA category, so shopping lists group by aisle.
         * TODO(core): UsdaFoods.toFood leaves storeSection null. This belongs in core so the server agrees.
         */
        fun sectionFor(category: String?): String? {
            val c = category?.lowercase() ?: return null
            return when {
                "vegetable" in c || "fruit" in c -> "Produce"
                "poultry" in c || "beef" in c || "pork" in c || "lamb" in c || "sausages" in c || "game" in c -> "Meat"
                "finfish" in c || "shellfish" in c -> "Seafood"
                "dairy" in c -> "Dairy & eggs"
                "baked" in c -> "Bakery"
                "cereal grains" in c || "breakfast cereals" in c -> "Grains, pasta & cereal"
                "spices" in c -> "Spices"
                "fats and oils" in c || "soups, sauces" in c -> "Oils & condiments"
                "nut and seed" in c -> "Nuts & seeds"
                "legume" in c -> "Canned & dry goods"
                "beverages" in c -> "Beverages"
                "sweets" in c || "snacks" in c -> "Snacks & sweets"
                else -> null
            }
        }

        private fun withSection(f: Food): Food = if (f.storeSection != null) f else f.copy(storeSection = sectionFor(f.category))
    }
}
