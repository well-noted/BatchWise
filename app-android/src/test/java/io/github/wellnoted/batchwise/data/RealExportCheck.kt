package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.importing.AppExportImport
import org.junit.Assume.assumeTrue
import java.io.File
import java.sql.DriverManager
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import kotlin.test.Test

/**
 * Runs the import and matching pipeline over a real export on the JVM and
 * prints aggregates only. Skipped unless BATCHWISE_EXPORT points at an export
 * folder and BATCHWISE_FOODS at a foods.sqlite. Personal data never enters the repo.
 */
class RealExportCheck {
    @Test
    fun importAndMatch() {
        val export = System.getenv("BATCHWISE_EXPORT")?.let(::File)
        val foods = System.getenv("BATCHWISE_FOODS")?.let(::File)
        assumeTrue(export != null && foods != null && File(export, "recipes.json").exists() && foods.exists())
        val store = memoryStore()
        store.commit("Household", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1200.0))))
        val catalog = AppCatalog(store, UsdaDatabase(JdbcConnection(DriverManager.getConnection("jdbc:sqlite:${foods!!.path}"))))
        val matching = Matching(store, catalog)

        val (summary, photos) = AppExportImport(store).run(File(export, "recipes.json").bufferedReader(), store.household())
        println("IMPORT $summary photos=${photos.size}")
        val before = store.summaries().count { matching.isPortionable(store.recipe(it.id)!!) }
        println("PORTIONABLE_BEFORE_MATCH $before")
        val pass = matching.runFullPass()
        println("MATCH $pass")
        println("UNIT_PROBLEM_LINES ${store.unitProblems().sumOf { it.occurrences }} names=${store.unitProblems().map { it.name }.distinct().size}")
        val queue = store.reviewQueue()
        println("REVIEW names=${queue.size} lines=${queue.sumOf { it.occurrences }} top20lines=${queue.take(20).sumOf { it.occurrences }}")
        // Confirm the top 20 names with their best candidate, as a stand-in for a person doing it.
        val t0 = System.currentTimeMillis()
        queue.filter { it.candidates.isNotEmpty() }.take(20).forEach { matching.confirm(it.displayName, it.candidates.first().foodId) }
        println("CONFIRM20 ms=${System.currentTimeMillis() - t0}")
        val after = store.summaries().count { matching.isPortionable(store.recipe(it.id)!!) }
        val fully = store.summaries().count { it.unmatchedCount == 0 }
        println("PORTIONABLE_AFTER_20 $after fullyMatched=$fully of ${store.recipeCount()}")
        val (again, _) = AppExportImport(store).run(File(export, "recipes.json").bufferedReader(), store.household())
        println("REIMPORT changed=${again.changed} ms=${again.recipesMillis}")

        // First sync of this phone to an empty server, then what an agent would see there.
        val dir = java.nio.file.Files.createTempDirectory("bw-real-sync")
        val service = io.github.wellnoted.batchwise.server.BatchWiseService(
            io.github.wellnoted.batchwise.server.store.FileStore(dir),
            io.github.wellnoted.batchwise.server.foods.UsdaDatabase.open(foods.toPath()),
        )
        val port = java.net.ServerSocket(0).use { it.localPort }
        val config = io.github.wellnoted.batchwise.server.Config(dir, "127.0.0.1", port, listOf("127.0.0.1"), "bw_t", false, foods.toPath(), null, "Test")
        val engine = io.ktor.server.engine.embeddedServer(io.ktor.server.cio.CIO, host = "127.0.0.1", port = port) {
            batchWiseModule(service, config, PageFetcher(false))
        }.start(wait = false)
        try {
            println("OUTBOX ${store.outboxSize()} batches")
            val t1 = System.currentTimeMillis()
            val report = SyncClient(store, HttpTransport("http://127.0.0.1:$port", "bw_t"), "phone-a").sync()
            println("FIRST_PUSH ms=${System.currentTimeMillis() - t1} pushed=${report.pushedBatches} events=${service.store.lastSeq} skippedOwn=${report.skippedOwnEvents} pulled=${report.pulledEvents} serverRecipes=${service.snapshot.library.recipes.size}")
            val preview = kotlinx.coroutines.runBlocking { service.matchRecipes(io.github.wellnoted.batchwise.server.auth.Principal.admin("x", "x"), null, apply = false) }
            println("AGENT_VIEW needsReview=${preview.needsReview.size} unitProblems=${preview.unitProblems.size}")
            val t2 = System.currentTimeMillis()
            val b = memoryStore()
            val snap = SyncClient(b, HttpTransport("http://127.0.0.1:$port", "bw_t"), "phone-b").sync()
            println("SNAPSHOT ms=${System.currentTimeMillis() - t2} took=${snap.tookSnapshot} recipes=${b.recipeCount()}")
        } finally {
            engine.stop(100, 500)
        }
    }
}
