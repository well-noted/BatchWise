package io.github.wellnoted.batchwise.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.wellnoted.batchwise.db.AppDatabase
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.Instant

fun memoryStore(): Store {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    AppDatabase.Schema.create(driver)
    var t = Instant.parse("2026-10-19T12:00:00Z")
    return Store(driver) { t.also { t = t.plusSeconds(1) } }
}

/** androidx.sqlite over JDBC, so the app's UsdaDatabase runs on the JVM. xerial's SQLite has FTS5. */
class JdbcConnection(private val c: Connection) : SQLiteConnection {
    override fun prepare(sql: String): SQLiteStatement = JdbcStatement(c.prepareStatement(sql))
    override fun close() = c.close()
}

private class JdbcStatement(private val st: PreparedStatement) : SQLiteStatement {
    private var rs: ResultSet? = null
    override fun bindBlob(index: Int, value: ByteArray) = st.setBytes(index, value)
    override fun bindDouble(index: Int, value: Double) = st.setDouble(index, value)
    override fun bindLong(index: Int, value: Long) = st.setLong(index, value)
    override fun bindText(index: Int, value: String) = st.setString(index, value)
    override fun bindNull(index: Int) = st.setNull(index, java.sql.Types.NULL)
    override fun getBlob(index: Int): ByteArray = rs!!.getBytes(index + 1)
    override fun getDouble(index: Int) = rs!!.getDouble(index + 1)
    override fun getLong(index: Int) = rs!!.getLong(index + 1)
    override fun getText(index: Int): String = rs!!.getString(index + 1)
    override fun isNull(index: Int) = rs!!.getObject(index + 1) == null
    override fun getColumnCount() = rs!!.metaData.columnCount
    override fun getColumnName(index: Int): String = rs!!.metaData.getColumnName(index + 1)
    override fun getColumnType(index: Int) = rs!!.metaData.getColumnType(index + 1)
    override fun step(): Boolean {
        if (rs == null) rs = st.executeQuery()
        return rs!!.next()
    }
    override fun reset() {
        rs?.close(); rs = null
    }
    override fun clearBindings() = st.clearParameters()
    override fun close() {
        rs?.close(); st.close()
    }
}

/** A tiny foods.sqlite with the tools/usda-builder schema (as in the server's MatchingTest). Values are rounded generic figures. */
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
            arrayOf<Any?>(7, "Bananas, raw", "sr_legacy", "Fruits and Fruit Juices", 89.0, 1.1, 0.3, 22.8, 2.6, 12.2, 1.0, 0.1),
            arrayOf<Any?>(8, "Beans, black, mature seeds, canned", "sr_legacy", "Legumes and Legume Products", 91.0, 6.0, 0.3, 16.6, 6.9, 0.3, 384.0, 0.1),
        )
        c.prepareStatement("INSERT INTO food VALUES (?,?,?,?,?,?,?,?,?,?,?,?)").use { st ->
            for (row in foods) {
                row.forEachIndexed { i, v -> if (v == null) st.setNull(i + 1, java.sql.Types.REAL) else st.setObject(i + 1, v) }
                st.executeUpdate()
            }
        }
        c.prepareStatement("INSERT INTO portion VALUES (?,?,?,?,?)").use { st ->
            listOf(
                arrayOf<Any?>(3, "tbsp", 1.0, 13.5, null), arrayOf<Any?>(4, "tsp", 1.0, 2.3, null), arrayOf<Any?>(2, "cup", 1.0, 158.0, null),
                arrayOf<Any?>(7, "item", 1.0, 118.0, "medium (7\" to 7-7/8\" long)"),
            ).forEach { row ->
                row.forEachIndexed { i, v -> if (v == null) st.setNull(i + 1, java.sql.Types.VARCHAR) else st.setObject(i + 1, v) }
                st.executeUpdate()
            }
        }
        c.createStatement().use { it.executeUpdate("INSERT INTO food_fts(food_fts) VALUES('rebuild')") }
    }
}

fun testFoods(): UsdaDatabase {
    val path = Files.createTempDirectory("bw-foods").resolve("foods.sqlite")
    buildFoodsDb(path)
    return UsdaDatabase(JdbcConnection(DriverManager.getConnection("jdbc:sqlite:$path")))
}
