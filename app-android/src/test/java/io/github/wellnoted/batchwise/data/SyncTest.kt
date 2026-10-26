package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.BatchWiseService
import io.github.wellnoted.batchwise.server.Config
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.foods.UsdaDatabase as ServerUsda
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import java.nio.file.Files
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Two phones and an agent against the real server, over HTTP. */
class SyncTest {
    private val token = "bw_test_device_token"
    private val dir = Files.createTempDirectory("bw-sync")
    private val service: BatchWiseService = run {
        buildFoodsDb(dir.resolve("foods.sqlite"))
        BatchWiseService(FileStore(dir), ServerUsda.open(dir.resolve("foods.sqlite")))
    }
    private val port = ServerSocket(0).use { it.localPort }
    private val engine = run {
        val config = Config(dir, "127.0.0.1", port, listOf("localhost", "127.0.0.1"), token, false, dir.resolve("foods.sqlite"), null, "Test")
        embeddedServer(CIO, host = "127.0.0.1", port = port) { batchWiseModule(service, config, PageFetcher(false)) }.start(wait = false)
    }

    @AfterTest
    fun stop() = engine.stop(100, 500)

    private fun phone(name: String, clockStart: String = "2026-10-19T12:00:00Z"): Pair<Store, SyncClient> {
        val store = memoryStoreAt(clockStart)
        return store to SyncClient(store, HttpTransport("http://127.0.0.1:$port", token), name)
    }

    private val bowl = Recipe(
        "imp-1", "Test Bowl", 2.0,
        listOf(
            RecipeIngredient("Chicken breast", quantity = 400.0, unit = MeasureUnit.G),
            RecipeIngredient("Greek yogurt", quantity = 200.0, unit = MeasureUnit.G),
        ),
    )

    private fun dinner(date: String, recipeId: String = "imp-1") = PlanEntry(
        "$date:dinner:ande+thomas", date, "dinner", MealSource.FromRecipe(recipeId), listOf(Attendee("thomas"), Attendee("ande")),
    )

    @Test
    fun eatenMarksReachTheOtherPhone() = runBlocking {
        val (a, syncA) = phone("phone-a")
        a.commit("Set up household", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1200.0))))
        a.commit("Import", listOf(Change.UpsertRecipe(bowl)))
        val entry = dinner("2026-10-20")
        a.commit("Plan dinner", listOf(Change.UpsertPlanEntry(entry)))
        // A mark made before marks synced: shared once on the next sync.
        a.db.appQueries.markEaten(entry.id, "ande", entry.date)
        syncA.sync()
        assertTrue(service.snapshot.data.eaten.any { it.entryId == entry.id && it.personId == "ande" })

        val (b, syncB) = phone("phone-b", "2026-10-19T13:00:00Z")
        syncB.sync()
        assertEquals(setOf(entry.id to "ande"), b.eaten("2026-10-20", "2026-10-20"))

        // Thomas marks his dinner on phone B; phone A sees it after both sync.
        b.setEaten(entry, "thomas", true)
        syncB.sync(); syncA.sync()
        assertEquals(setOf(entry.id to "ande", entry.id to "thomas"), a.eaten("2026-10-20", "2026-10-20"))

        // And unmarking travels too.
        a.setEaten(entry, "ande", false)
        syncA.sync(); syncB.sync()
        assertEquals(setOf(entry.id to "thomas"), b.eaten("2026-10-20", "2026-10-20"))
    }

    @Test
    fun aPulledPageTicksOpenScreensOnce() = runBlocking {
        val (a, syncA) = phone("phone-a")
        a.commit("Set up household", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1200.0))))
        a.commit("Import", listOf(Change.UpsertRecipe(bowl)))
        syncA.sync()
        val (b, syncB) = phone("phone-b", "2026-10-19T13:00:00Z")
        syncB.sync()

        // Thirty batches from phone A, more than one page of events.
        (1..30).forEach { d -> a.commit("Plan day $d", listOf(Change.UpsertPlanEntry(dinner("2026-11-%02d".format(d))))) }
        syncA.sync()
        val before = b.changes.value
        val report = syncB.sync()
        assertEquals(30, report.pulledEvents)
        assertEquals(30, b.planEntries("2026-11-01", "2026-11-30").size)
        // Two pages, plus the sync's own bookkeeping, rather than two ticks per event.
        assertTrue(b.changes.value - before <= 5, "ticks: ${b.changes.value - before}")
    }

    @Test
    fun phonesAndAnAgentShareOneHousehold() = runBlocking {
        val (a, syncA) = phone("phone-a")
        a.commit("Set up household", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1200.0))))
        a.commit("Import", listOf(Change.UpsertRecipe(bowl), Change.UpsertRecipe(bowl.copy(id = "imp-2", title = "Other Bowl"))))
        a.commit("Plan dinner", listOf(Change.UpsertPlanEntry(dinner("2026-10-20"))))

        val first = syncA.sync()
        assertEquals(3, first.pushedBatches)
        assertEquals(3, first.skippedOwnEvents, "own events aren't downloaded again")
        assertEquals(0L, a.outboxSize())
        assertEquals(2, service.snapshot.library.recipes.size)
        assertNull(a.latestUndoable(), "pushed changes are undone on the server, not locally")

        // An agent with the default token proposes a match; the phone approves it and the pull applies it.
        val agent = Principal("agent", "claude", Tokens.DEFAULT_AGENT_SCOPES, admin = false)
        assertEquals("proposed", service.confirmMatch(agent, "Greek yogurt", "usda:5").status)
        val pending = syncA.pendingProposals()
        assertEquals(1, pending.size)
        assertEquals("claude", pending.single().actorName)
        syncA.decide(pending.single().id, approve = true)
        val afterApprove = syncA.sync()
        assertEquals(1, afterApprove.pulledEvents)
        assertEquals("usda:5", a.recipe("imp-1")!!.ingredients[1].foodId)
        assertEquals("usda:5", a.recipe("imp-2")!!.ingredients[1].foodId)
        assertEquals(mapOf("greek yogurt" to "usda:5"), a.confirmedMatches())

        // A fresh phone takes the snapshot.
        val (b, syncB) = phone("phone-b", "2026-10-19T13:00:00Z")
        assertTrue(syncB.sync().tookSnapshot)
        assertEquals(listOf("thomas", "ande"), b.household()!!.people.map { it.id })
        assertEquals("usda:5", b.recipe("imp-1")!!.ingredients[1].foodId)
        assertEquals(1, b.planEntries("2026-10-19", "2026-10-25").size)

        // B swaps Tuesday's dinner; A pulls it.
        b.commit("Swap dinner", listOf(Change.UpsertPlanEntry(dinner("2026-10-20", "imp-2"))))
        syncB.sync()
        syncA.sync()
        assertEquals("imp-2", (a.planEntries("2026-10-20", "2026-10-20").single().source as MealSource.FromRecipe).recipeId)

        // Both edit Wednesday offline. B's edit is newer, so A's is skipped by the server and replaced by B's.
        a.commit("A plans Wednesday", listOf(Change.UpsertPlanEntry(dinner("2026-10-21", "imp-1"))))
        b.commit("B plans Wednesday", listOf(Change.UpsertPlanEntry(dinner("2026-10-21", "imp-2"))))
        syncB.sync()
        val conflicted = syncA.sync()
        assertEquals(1, conflicted.conflicts.size, conflicted.toString())
        assertEquals("imp-2", (a.planEntries("2026-10-21", "2026-10-21").single().source as MealSource.FromRecipe).recipeId)
        assertEquals(0L, a.outboxSize())

        // A server-side undo comes down like any other event.
        val last = service.store.auditIndex.last { it.summary == "B plans Wednesday" }
        service.undo(Principal.admin("phone-b", "phone"), last.id)
        syncA.sync()
        assertTrue(a.planEntries("2026-10-21", "2026-10-21").isEmpty())
    }
}

/** A store whose clock starts at [start] and ticks a second per read. */
fun memoryStoreAt(start: String): Store {
    val driver = app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver(app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver.IN_MEMORY)
    io.github.wellnoted.batchwise.db.AppDatabase.Schema.create(driver)
    var t = Instant.parse(start)
    return Store(driver) { t.also { t = t.plusSeconds(1) } }
}
