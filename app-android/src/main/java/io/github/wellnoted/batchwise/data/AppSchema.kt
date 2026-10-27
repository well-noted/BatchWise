package io.github.wellnoted.batchwise.data

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import io.github.wellnoted.batchwise.db.AppDatabase

/**
 * The app database schema with versioned upgrades.
 *
 * Version 1 databases come from early builds whose tables changed without a
 * version bump, so the upgrade to 2 repairs whatever is missing rather than
 * assuming an exact starting point. Every step is safe to run twice.
 *
 * Later changes: bump [VERSION] and add a step to [migrate].
 */
object AppSchema : SqlSchema<QueryResult.Value<Unit>> {
    const val VERSION = 6L

    override val version: Long = VERSION

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> = AppDatabase.Schema.create(driver)

    override fun migrate(driver: SqlDriver, oldVersion: Long, newVersion: Long, vararg callbacks: AfterVersion): QueryResult.Value<Unit> {
        if (oldVersion < 2) repairToV2(driver)
        if (oldVersion < 3) upgradeToV3(driver)
        if (oldVersion < 4) driver.execute(null, "CREATE TABLE IF NOT EXISTS extra_item (id TEXT NOT NULL PRIMARY KEY, json TEXT NOT NULL)", 0)
        if (oldVersion < 5) upgradeToV5(driver)
        if (oldVersion < 6) driver.execute(null, "CREATE TABLE IF NOT EXISTS water_day (person_id TEXT NOT NULL, date TEXT NOT NULL, adds TEXT NOT NULL, PRIMARY KEY (person_id, date))", 0)
        callbacks.filter { it.afterVersion in oldVersion until newVersion }.forEach { it.block(driver) }
        return QueryResult.Unit
    }

    /** Brings any early (version 1) database up to the version 2 tables and columns. */
    fun repairToV2(driver: SqlDriver) {
        val statements = listOf(
            """CREATE TABLE IF NOT EXISTS inventory_item (id TEXT NOT NULL PRIMARY KEY, json TEXT NOT NULL)""",
            """CREATE TABLE IF NOT EXISTS change_log (
                local_id INTEGER PRIMARY KEY AUTOINCREMENT, at TEXT NOT NULL, summary TEXT NOT NULL,
                changes_json TEXT NOT NULL, inverse_json TEXT NOT NULL, keys TEXT NOT NULL,
                pushed INTEGER NOT NULL DEFAULT 0, undo_of INTEGER, server_seq INTEGER)""",
            """CREATE TABLE IF NOT EXISTS avatar (person_id TEXT NOT NULL PRIMARY KEY, emoji TEXT NOT NULL)""",
            """CREATE TABLE IF NOT EXISTS favorite (recipe_id TEXT NOT NULL PRIMARY KEY)""",
            """CREATE TABLE IF NOT EXISTS eaten (entry_id TEXT NOT NULL, person_id TEXT NOT NULL, date TEXT NOT NULL, PRIMARY KEY (entry_id, person_id))""",
            """CREATE INDEX IF NOT EXISTS eaten_date ON eaten(date)""",
            """CREATE TABLE IF NOT EXISTS meta (key TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)""",
        )
        statements.forEach { driver.execute(null, it, 0) }
        addColumnIfMissing(driver, "change_log", "undo_of", "INTEGER")
        addColumnIfMissing(driver, "change_log", "server_seq", "INTEGER")
    }

    /** Version 3: recipe.parent_id, filled from each recipe's json. */
    fun upgradeToV3(driver: SqlDriver) {
        addColumnIfMissing(driver, "recipe", "parent_id", "TEXT")
        driver.execute(null, "UPDATE recipe SET parent_id = json_extract(json, '$.parentId') WHERE parent_id IS NULL", 0)
    }

    /** Version 5: drinks on the plan and how many each person had. */
    fun upgradeToV5(driver: SqlDriver) {
        listOf(
            "CREATE TABLE IF NOT EXISTS planned_drink (id TEXT NOT NULL PRIMARY KEY, date TEXT NOT NULL, json TEXT NOT NULL)",
            "CREATE INDEX IF NOT EXISTS planned_drink_date ON planned_drink(date)",
            "CREATE TABLE IF NOT EXISTS drink_count (drink_id TEXT NOT NULL, person_id TEXT NOT NULL, count REAL NOT NULL, PRIMARY KEY (drink_id, person_id))",
        ).forEach { driver.execute(null, it, 0) }
    }

    private fun addColumnIfMissing(driver: SqlDriver, table: String, column: String, type: String) {
        val columns = driver.executeQuery(null, "PRAGMA table_info($table)", { c ->
            val names = mutableListOf<String>()
            while (c.next().value) c.getString(1)?.let(names::add)
            QueryResult.Value(names)
        }, 0).value
        if (column !in columns) driver.execute(null, "ALTER TABLE $table ADD COLUMN $column $type", 0)
    }
}
