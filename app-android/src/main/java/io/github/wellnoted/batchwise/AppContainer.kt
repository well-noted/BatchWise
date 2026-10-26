package io.github.wellnoted.batchwise

import android.app.Application
import android.content.Context
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import io.github.wellnoted.batchwise.data.AppCatalog
import io.github.wellnoted.batchwise.data.AppSchema
import io.github.wellnoted.batchwise.data.Matching
import io.github.wellnoted.batchwise.data.Store
import io.github.wellnoted.batchwise.data.SyncClient
import io.github.wellnoted.batchwise.data.SyncWorker
import io.github.wellnoted.batchwise.data.UsdaDatabase
import java.io.File

/** The app's singletons, built once per process. */
class AppContainer(context: Context) {
    private val app = context.applicationContext

    val store = Store(AndroidSqliteDriver(AppSchema, app, "batchwise.db"))

    val usda: UsdaDatabase? = runCatching { openFoods(app) }.getOrNull()

    val catalog = AppCatalog(store, usda)

    val matching = Matching(store, catalog)

    val imagesDir = File(app.filesDir, "images")

    /** The in-app assistant's conversation, kept while the app runs. */
    val agent by lazy { io.github.wellnoted.batchwise.agent.AgentSession(store, catalog, matching) }

    init {
        // Every logged edit goes to the server shortly after, when sync is set up.
        store.onCommit = { if (syncConfigured()) SyncWorker.soon(app) }
    }

    fun syncConfigured() = !store.meta(SyncClient.META_URL).isNullOrBlank() && !store.meta(SyncClient.META_TOKEN).isNullOrBlank()

    /** Called once per process start. */
    fun onStart() {
        // Store names typed on this phone in earlier builds become synced stores.
        Thread {
            runCatching { io.github.wellnoted.batchwise.data.Stores.migrateLocalNames(store) }
            // Dislikes kept on this phone in earlier builds become household data.
            runCatching { io.github.wellnoted.batchwise.data.PlanGenerator.migrateLocalDislikes(store) }
        }.start()
        if (syncConfigured()) {
            SyncWorker.schedulePeriodic(app)
            SyncWorker.soon(app, 0)
        }
    }

    companion object {
        private const val FOODS_ASSET = "foods.sqlite"

        /**
         * Copies the bundled USDA database out of the APK on first run, or when
         * a new app version ships a different one, and opens it read-only.
         */
        fun openFoods(context: Context): UsdaDatabase {
            val dest = context.getDatabasePath(FOODS_ASSET)
            val assetLength = context.assets.openFd(FOODS_ASSET).use { it.length }
            if (!dest.exists() || dest.length() != assetLength) {
                dest.parentFile?.mkdirs()
                val tmp = File(dest.parentFile, "$FOODS_ASSET.tmp")
                context.assets.open(FOODS_ASSET).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                if (!tmp.renameTo(dest)) {
                    dest.delete()
                    check(tmp.renameTo(dest)) { "couldn't install $FOODS_ASSET" }
                }
            }
            return UsdaDatabase(BundledSQLiteDriver().open(dest.path, SQLITE_OPEN_READONLY))
        }
    }
}

class BatchWiseApplication : Application() {
    val container by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Thread { runCatching { container.onStart() } }.start()
    }
}

val Context.container: AppContainer get() = (applicationContext as BatchWiseApplication).container
