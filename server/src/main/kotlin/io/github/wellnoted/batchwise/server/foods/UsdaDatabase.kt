package io.github.wellnoted.batchwise.server.foods

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.food.UsdaFoodRow
import io.github.wellnoted.batchwise.core.food.UsdaFoods
import io.github.wellnoted.batchwise.core.food.UsdaPortionRow
import io.github.wellnoted.batchwise.core.matching.FoodSearch
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.util.concurrent.ConcurrentHashMap

/**
 * Read-only access to the bundled USDA `foods.sqlite` (built by
 * tools/usda-builder). Foods are turned into core [Food]s via [UsdaFoods],
 * the same way the app does it, and cached.
 */
class UsdaDatabase private constructor(private val conn: Connection) : FoodCatalog, FoodSearch, AutoCloseable {
    private val cache = ConcurrentHashMap<Long, Food>()

    val size: Int = conn.createStatement().use { st -> st.executeQuery("SELECT count(*) FROM food").use { it.next(); it.getInt(1) } }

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
            conn.prepareStatement("SELECT rowid FROM food_fts WHERE food_fts MATCH ? ORDER BY bm25(food_fts) LIMIT ?").use { st ->
                st.setString(1, query)
                st.setInt(2, limit)
                st.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getLong(1)) } }
            }
        }
        val missing = ids.filterNot { cache.containsKey(it) }
        if (missing.isNotEmpty()) synchronized(conn) { load(missing) }.forEach { cache[it.source!!.usdaFdcId!!] = it }
        return ids.mapNotNull { cache[it] }
    }

    private fun load(ids: List<Long>): List<Food> {
        if (ids.isEmpty()) return emptyList()
        val placeholders = ids.joinToString(",") { "?" }
        val rows = conn.prepareStatement("SELECT * FROM food WHERE fdc_id IN ($placeholders)").use { st ->
            ids.forEachIndexed { i, id -> st.setLong(i + 1, id) }
            st.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(
                        UsdaFoodRow(
                            rs.getLong("fdc_id"), rs.getString("name"), rs.getString("data_type"), rs.getString("category"),
                            rs.double("kcal"), rs.double("protein_g"), rs.double("fat_g"), rs.double("carbs_total_g"),
                            rs.double("fiber_g"), rs.double("sugar_g"), rs.double("sodium_mg"), rs.double("sat_fat_g"),
                        ),
                    )
                }
            }
        }
        val portions = conn.prepareStatement("SELECT * FROM portion WHERE fdc_id IN ($placeholders)").use { st ->
            ids.forEachIndexed { i, id -> st.setLong(i + 1, id) }
            st.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(
                        UsdaPortionRow(rs.getLong("fdc_id"), rs.getString("unit"), rs.getDouble("amount"), rs.getDouble("gram_weight"), rs.getString("modifier")),
                    )
                }
            }
        }.groupBy { it.fdcId }
        return rows.map { UsdaFoods.toFood(it, portions[it.fdcId].orEmpty()) }
    }

    private fun ResultSet.double(col: String): Double? = getDouble(col).let { if (wasNull()) null else it }

    override fun close() = conn.close()

    companion object {
        /** Opens the database read-only, or returns null if the file isn't there. */
        fun open(path: Path): UsdaDatabase? {
            if (!Files.exists(path)) return null
            val props = java.util.Properties().apply { setProperty("open_mode", "1") } // SQLITE_OPEN_READONLY
            return UsdaDatabase(DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}", props))
        }
    }
}

/** Library foods first (user-defined and overrides), then USDA. */
class CompositeCatalog(private val catalogs: List<FoodCatalog>) : FoodCatalog {
    override fun food(id: String): Food? = catalogs.firstNotNullOfOrNull { it.food(id) }
}
