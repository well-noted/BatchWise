package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.BatchWiseService
import io.github.wellnoted.batchwise.server.Config
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A server back-fill gives thousands of recipes a photo in one change set. A second phone that was
 * already caught up, and a third that is new, must end up with every picture.
 */
class PhotoCatchUpTest {
    private val token = "bw_test_device_token"
    private val dir = Files.createTempDirectory("bw-catchup")
    private val service = BatchWiseService(FileStore(dir))
    private val port = ServerSocket(0).use { it.localPort }
    private val engine = run {
        val config = Config(dir, "127.0.0.1", port, listOf("localhost", "127.0.0.1"), token, false, dir.resolve("foods.sqlite"), null, "Test")
        embeddedServer(CIO, host = "127.0.0.1", port = port) { batchWiseModule(service, config, PageFetcher(false)) }.start(wait = false)
    }

    @AfterTest
    fun stop() = engine.stop(100, 500)

    private val admin = Principal.admin("x", "x")
    private fun jpeg(seed: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), (seed % 256).toByte(), (seed / 256).toByte()) + ByteArray(40) { (it * seed).toByte() }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun recipe(id: String) = Recipe(id, id, 2.0, listOf(RecipeIngredient("Rice", quantity = 100.0, unit = MeasureUnit.G)), imageRef = "images/$id.jpg")

    /** A transport that counts what the phone asks for. */
    private class Counting(val inner: SyncTransport) : SyncTransport {
        val downloads = mutableListOf<String>()
        override fun get(path: String) = inner.get(path)
        override fun post(path: String, body: String) = inner.post(path, body)
        override fun getBytes(path: String): ByteArray = inner.getBytes(path).also { synchronized(downloads) { downloads += path } }
        override fun putBytes(path: String, contentType: String, body: ByteArray) = inner.putBytes(path, contentType, body)
    }

    private fun phone(name: String): Triple<Store, SyncClient, Counting> {
        val store = memoryStore()
        val t = Counting(HttpTransport("http://127.0.0.1:$port", token))
        return Triple(store, SyncClient(store, t, name, Files.createTempDirectory("bw-ande").toFile()), t)
    }

    private val n = 400
    private val distinct = 150

    /** Recipes first; then, as the back-fill does, every photo stored and one change set pointing at them. */
    private fun backfill() {
        val shas = (0 until distinct).map { i -> jpeg(i + 1).also { Files.write(dir.resolve("images").resolve(sha(it)), it) } }.map(::sha)
        runBlocking { service.submit(admin, "Add photos to $n imported recipes", (0 until n).map { Change.SetRecipeImage("r$it", shas[it % distinct]) }) }
    }

    @Test
    fun aPhoneThatWasAlreadyCaughtUpGetsEveryPhotoFromOneBigChangeSet() {
        runBlocking { service.submit(admin, "Import", (0 until n).map { Change.UpsertRecipe(recipe("r$it")) }) }
        val (ande, sync, transport) = phone("ande")
        sync.sync()
        assertEquals(0, ande.photoPointers().size)
        Files.createDirectories(dir.resolve("images"))

        backfill()
        sync.sync()

        assertEquals(n, ande.photoPointers().size, "the pointers arrive through the feed")
        val missing = (0 until n).filter { ande.imagePath("r$it")?.let(::File)?.isFile != true }
        assertEquals(emptyList(), missing, "and the pictures come with them")
        assertContentEquals(jpeg(1), File(ande.imagePath("r0")!!).readBytes())
        assertEquals(distinct, transport.downloads.distinct().size)
        assertEquals(distinct, transport.downloads.size, "each distinct picture is fetched once, however many recipes share it")
        assertEquals("$n photos downloaded", SyncClient.photoStatus(ande))
    }

    @Test
    fun aBrandNewPhoneGetsThemFromTheSnapshot() {
        runBlocking { service.submit(admin, "Import", (0 until n).map { Change.UpsertRecipe(recipe("r$it")) }) }
        Files.createDirectories(dir.resolve("images"))
        backfill()
        val (third, sync, _) = phone("third")
        sync.sync()
        assertEquals(n, (0 until n).count { third.imagePath("r$it")?.let(::File)?.isFile == true })
    }

    @Test
    fun aRecipeWhoseSavedPhotoFileIsGoneGetsItBack() {
        runBlocking { service.submit(admin, "Import", (0 until 5).map { Change.UpsertRecipe(recipe("r$it")) }) }
        Files.createDirectories(dir.resolve("images"))
        val bytes = jpeg(7)
        Files.write(dir.resolve("images").resolve(sha(bytes)), bytes)
        runBlocking { service.submit(admin, "Photo", listOf(Change.SetRecipeImage("r1", sha(bytes)))) }
        val (ande, sync, _) = phone("ande")
        sync.sync()
        val file = File(ande.imagePath("r1")!!)
        assertTrue(file.delete(), "the phone lost the file but still has the path")

        sync.sync()

        assertContentEquals(bytes, File(assertNotNull(ande.imagePath("r1"))).readBytes())
    }

    @Test
    fun aMissingFileAnywhereElseDoesNotStopTheRest() {
        runBlocking { service.submit(admin, "Import", (0 until 3).map { Change.UpsertRecipe(recipe("r$it")) }) }
        Files.createDirectories(dir.resolve("images"))
        val a = jpeg(1)
        val c = jpeg(3)
        listOf(a, c).forEach { Files.write(dir.resolve("images").resolve(sha(it)), it) }
        // r1 points at a photo the server doesn't have.
        runBlocking { service.submit(admin, "Photos", listOf(Change.SetRecipeImage("r0", sha(a)), Change.SetRecipeImage("r1", sha(jpeg(2))), Change.SetRecipeImage("r2", sha(c)))) }
        val (ande, sync, _) = phone("ande")
        sync.sync()
        assertNotNull(ande.imagePath("r0"))
        assertNotNull(ande.imagePath("r2"))
        assertEquals(null, ande.imagePath("r1"))
        assertTrue(SyncClient.photoStatus(ande)!!.contains("1 failed"), SyncClient.photoStatus(ande))
    }

    @Test
    fun aLargeLibraryIsDownloadedOverSeveralRunsWithProgressAndAToGoCount() {
        val d = Files.createTempDirectory("bw-budget").toFile()
        val store = memoryStore()
        store.commit("Recipes", (0 until 30).map { Change.UpsertRecipe(recipe("r$it")) })
        val files = (0 until 30).associate { i -> jpeg(i + 1).let { sha(it) to it } }
        store.setPhotoPointers((0 until 30).associate { "r$it" to sha(jpeg(it + 1)) })
        var clock = 0L
        val seen = mutableListOf<Pair<Int, Int>>()
        // A run gets 3 seconds and every look at the clock costs one: a few windows of photos each.
        val first = PhotoSync.run(store, d, { files.getValue(it) }, 3000, { done, total -> seen += done to total }, { clock += 1000; clock })
        assertTrue(first.downloaded in 1..29, "some, not all: ${first.downloaded}")
        assertEquals(30 - first.downloaded, first.left)
        assertTrue(first.describe().endsWith("${first.left} to go"), first.describe())
        assertTrue(seen.isNotEmpty() && seen.all { it.second == 30 }, "progress says how many in all")

        var total = first.downloaded
        repeat(20) {
            clock = 0
            if (total < 30) total += PhotoSync.run(store, d, { files.getValue(it) }, 3000, null, { clock += 1000; clock }).downloaded
        }
        assertEquals(30, total)
        assertEquals(30, (0 until 30).count { store.imagePath("r$it")?.let(::File)?.isFile == true })
    }
}
