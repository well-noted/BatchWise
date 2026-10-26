package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.FileStore
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuditLogTest {
    private val admin = Principal.admin("phone", "phone")

    /** A recipe big enough that a few dozen saves make a log worth rotating. */
    private fun bigRecipe(i: Int) = Recipe(
        "r$i", "Batch $i", 4.0,
        (1..40).map { RecipeIngredient("Ingredient $it for batch $i", quantity = it.toDouble(), unit = MeasureUnit.G) },
    )

    private fun seeded(events: Int): Pair<Path, BatchWiseService> {
        val dir = Files.createTempDirectory("bw-audit")
        val s = BatchWiseService(FileStore(dir))
        runBlocking { repeat(events) { s.submit(admin, "Save batch $it", listOf(Change.UpsertRecipe(bigRecipe(it)))) } }
        return dir to s
    }

    @Test
    fun rotatedEventsStayReadableUndoableAndSynced() = runBlocking<Unit> {
        val (dir, s) = seeded(30)
        val before = s.store.auditIndex
        val pulled = s.syncChanges(admin, 0, 500).events
        val log = dir.resolve("audit.jsonl")
        val size = Files.size(log)

        val r = assertNotNull(s.store.rotateAudit(over = size / 2, keep = size / 4))
        assertTrue(r.archived in 1 until 30, "kept the newest events live: ${r.archived}")
        assertTrue(Files.size(log) < size / 3, "live file shrank: ${Files.size(log)} of $size")
        assertTrue(Files.readAllLines(log).first().startsWith("""{"auditArchivedThrough":${r.archived}}"""))
        val archived = GZIPInputStream(Files.newInputStream(r.archive)).bufferedReader().readLines()
        assertEquals(r.archived, archived.size)
        assertTrue(archived.first().contains("Save batch 0"), "events move unchanged")

        // A restart reads the same history, and phones pull the same events.
        val again = BatchWiseService(FileStore(dir))
        assertEquals(before, again.store.auditIndex)
        assertEquals(pulled, again.syncChanges(admin, 0, 500).events)
        assertEquals(listOf(5L, 6L), again.syncChanges(admin, 4, 2).events.map { it.seq })

        // The oldest event lives in the archive now and can still be undone; numbering carries on.
        val first = before.first()
        assertEquals("Save batch 0", again.store.auditEvent(first.id)!!.summary)
        again.undo(admin, first.id, force = true)
        assertNull(again.snapshot.library.recipes.firstOrNull { it.id == "r0" })
        assertEquals(31L, again.store.lastSeq)
        assertEquals(31L, BatchWiseService(FileStore(dir)).store.lastSeq)

        // Below the threshold nothing happens.
        assertNull(FileStore(dir).rotateAudit(over = Files.size(log) + 1))
    }

    @Test
    fun rotatingTwiceKeepsEverything() = runBlocking<Unit> {
        val (dir, s) = seeded(20)
        val size = Files.size(dir.resolve("audit.jsonl"))
        assertNotNull(s.store.rotateAudit(over = 1, keep = size / 3))
        runBlocking { repeat(10) { s.submit(admin, "More $it", listOf(Change.UpsertRecipe(bigRecipe(100 + it)))) } }
        assertNotNull(FileStore(dir).rotateAudit(over = 1, keep = 1))
        assertEquals(2, Files.list(dir.resolve("audit-archive")).use { f -> f.filter { it.toString().endsWith(".gz") }.count() })
        val after = BatchWiseService(FileStore(dir))
        assertEquals((1L..30L).toList(), after.syncChanges(admin, 0, 500).events.map { it.seq })
        assertEquals("More 9", after.store.readAudit(1).single().summary)
        assertEquals(listOf("Save batch 18", "Save batch 19", "More 0"), after.store.readAudit(12).take(3).map { it.summary })
    }

    @Test
    fun anInterruptedRotationIsUndoneOnLoad() = runBlocking<Unit> {
        val (dir, s) = seeded(10)
        val before = s.store.auditIndex
        // An archive written before the crash, which the live file never came to point at.
        val archive = dir.resolve("audit-archive").also { Files.createDirectories(it) }
        Files.write(archive.resolve("0-6.jsonl.gz"), byteArrayOf(31, -117, 8, 0))
        Files.writeString(archive.resolve("0-6.index.jsonl"), "")
        val again = FileStore(dir)
        assertEquals(before, again.auditIndex)
        assertFalse(Files.exists(archive.resolve("0-6.jsonl.gz")), "the leftover archive is removed")
        assertEquals(10, again.auditAfter(0, 500).size)
    }

    @Test
    fun aMissingArchiveIndexIsRebuilt() = runBlocking<Unit> {
        val (dir, s) = seeded(12)
        val before = s.store.auditIndex
        val r = assertNotNull(s.store.rotateAudit(over = 1, keep = 1))
        Files.delete(r.archive.resolveSibling(r.archive.fileName.toString().replace(".jsonl.gz", ".index.jsonl")))
        val again = FileStore(dir)
        assertEquals(before, again.auditIndex)
        assertEquals("Save batch 3", again.auditEvent(before[3].id)!!.summary)
    }

    @Test
    fun oldUnnumberedEventsAreNumberedAndFoundById() = runBlocking<Unit> {
        // Lines from before events had numbers or ids, then a blank line, then a numbered one.
        val dir = Files.createTempDirectory("bw-legacy")
        Files.writeString(dir.resolve("audit.jsonl"),
            """{"at":"2026-01-01T00:00:00Z","actorId":"p","actorName":"phone","summary":"Old one","changes":["a"]}""" + "\n\n" +
                """{"at":"2026-01-02T00:00:00Z","actorId":"p","actorName":"phone","summary":"Old two","changes":["b"],"applied":[{"kind":"upsert_inventory_item","item":{"id":"i1","name":"Rice"}}]}""" + "\n" +
                "not json\n" +
                """{"at":"2026-02-01T00:00:00Z","actorId":"p","actorName":"phone","summary":"New","changes":["c"],"id":"e9","seq":7}""" + "\n")
        val store = FileStore(dir)
        assertEquals(listOf(1L, 2L, 7L), store.auditIndex.map { it.seq })
        assertEquals(listOf("legacy-1", "legacy-2", "e9"), store.auditIndex.map { it.id })
        assertEquals("Old two", store.auditEvent("legacy-2")!!.summary)
        assertEquals(listOf(2L, 7L), store.auditAfter(1, 10).map { it.seq })

        // They survive rotation too, numbered the same.
        assertNotNull(store.rotateAudit(over = 1, keep = 1))
        val again = FileStore(dir)
        assertEquals(listOf(1L, 2L, 7L), again.auditIndex.map { it.seq })
        assertEquals("Old two", again.auditEvent("legacy-2")!!.summary)
        assertEquals(1, again.auditEvent("legacy-2")!!.applied.size)
        BatchWiseService(again).submit(admin, "Next", listOf(Change.UpsertInventoryItem(InventoryItem("i2", "Oats"))))
        assertEquals(8L, FileStore(dir).lastSeq)
    }
}
