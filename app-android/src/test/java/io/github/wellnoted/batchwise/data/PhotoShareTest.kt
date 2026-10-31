package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.BatchWiseService
import io.github.wellnoted.batchwise.server.Config
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Photos only one phone has (picked there, or copied in by an import) go up to the server and
 * reach the other phone. Everything here is invented; the server is the real one, over HTTP.
 */
class PhotoShareTest {
    private val token = "bw_test_device_token"
    private val dir = Files.createTempDirectory("bw-share")
    private val service = BatchWiseService(FileStore(dir))
    private val port = ServerSocket(0).use { it.localPort }
    private val engine = run {
        val config = Config(dir, "127.0.0.1", port, listOf("localhost", "127.0.0.1"), token, false, dir.resolve("foods.sqlite"), null, "Test")
        embeddedServer(CIO, host = "127.0.0.1", port = port) { batchWiseModule(service, config, PageFetcher(false)) }.start(wait = false)
    }

    @AfterTest
    fun stop() = engine.stop(100, 500)

    private fun jpeg(seed: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), seed.toByte()) + ByteArray(40) { (it * seed).toByte() }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun recipe(id: String) = Recipe(id, id.replaceFirstChar { it.uppercase() }, 2.0, listOf(RecipeIngredient("Rice", quantity = 100.0, unit = MeasureUnit.G)))
    private fun phoneDir() = Files.createTempDirectory("bw-phone").toFile()

    private fun phone(name: String, images: File): Pair<Store, SyncClient> {
        val store = memoryStore()
        return store to SyncClient(store, HttpTransport("http://127.0.0.1:$port", token), name, images)
    }

    @Test
    fun aPhotoChosenOnOnePhoneAndAnImportedOneReachTheOtherPhone() {
        val aDir = phoneDir()
        val (a, syncA) = phone("phone-a", aDir)
        a.commit("Recipes", listOf("picked", "imported", "plain").map { Change.UpsertRecipe(recipe(it)) })
        // As the app leaves them: a fresh name for a picked photo, <recipe id>.jpg for an import.
        val picked = File(aDir, "picked-1700000000000.jpg").apply { writeBytes(jpeg(1)) }
        val imported = File(aDir, "imported.jpg").apply { writeBytes(jpeg(2)) }
        a.setImagePath("picked", picked.path)
        a.setImagePath("imported", imported.path)

        syncA.sync()

        assertEquals(mapOf("picked" to sha(jpeg(1)), "imported" to sha(jpeg(2))), service.snapshot.data.recipeImages, "the pointers are on the server")
        assertTrue(Files.isRegularFile(dir.resolve("images").resolve(sha(jpeg(1)))), "and the bytes")
        assertEquals(0L, a.outboxSize(), "nothing is left waiting to be pushed")
        assertEquals(picked.path, a.imagePath("picked"), "the phone keeps its own file")
        assertEquals("2 photos shared", SyncClient.shareStatus(a))

        val bDir = phoneDir()
        val (b, syncB) = phone("phone-b", bDir)
        syncB.sync()
        assertContentEquals(jpeg(1), File(b.imagePath("picked")!!).readBytes())
        assertContentEquals(jpeg(2), File(b.imagePath("imported")!!).readBytes())
        assertNull(b.imagePath("plain"))

        // Nothing more to do on either phone, and nothing is sent again.
        val seq = service.store.lastSeq
        syncA.sync(); syncB.sync()
        assertEquals(seq, service.store.lastSeq)
    }

    @Test
    fun aPhotoReplacedOnAPhoneThatAlreadyHadTheServersIsSharedToo() {
        val aDir = phoneDir()
        val (a, syncA) = phone("phone-a", aDir)
        a.commit("Recipes", listOf(Change.UpsertRecipe(recipe("soup"))))
        syncA.sync()
        runBlocking { service.submit(io.github.wellnoted.batchwise.server.auth.Principal.admin("x", "x"), "Agent photo", listOf(Change.SetRecipeImage("soup", sha(jpeg(5))))) }
        Files.write(dir.resolve("images").resolve(sha(jpeg(5))), jpeg(5))
        syncA.sync()
        assertTrue(File(a.imagePath("soup")!!).name.startsWith("server-"))

        // The user now picks their own photo for the recipe.
        val own = File(aDir, "soup-1700000000001.jpg").apply { writeBytes(jpeg(6)) }
        a.setImagePath("soup", own.path)
        syncA.sync()

        assertEquals(sha(jpeg(6)), service.snapshot.data.recipeImages["soup"])
        assertEquals(own.path, a.imagePath("soup"))
        assertEquals(0L, a.outboxSize())
    }

    // ---- the upload logic on its own, against a stand-in for the server ----

    private class FakeServer : PhotoSync.Uploader {
        val have = mutableSetOf<String>()
        val uploads = mutableListOf<String>()
        var down: String? = null
        var refuse = mapOf<String, Int>()

        override fun missing(hashes: List<String>): Set<String> {
            down?.let { throw IOException(it) }
            return hashes.filter { it !in have }.toSet()
        }

        override fun upload(sha256: String, mime: String, bytes: ByteArray) {
            down?.let { throw IOException(it) }
            refuse[sha256]?.let { throw SyncHttpException(it, "HTTP $it") }
            have += sha256
            uploads += sha256
        }
    }

    private fun phoneWith(vararg photos: Pair<String, ByteArray>): Pair<Store, File> {
        val d = phoneDir()
        val store = memoryStore()
        store.commit("Recipes", photos.map { Change.UpsertRecipe(recipe(it.first)) })
        photos.forEach { (id, bytes) -> store.setImagePath(id, File(d, "$id.jpg").apply { writeBytes(bytes) }.path) }
        return store to d
    }

    @Test
    fun theSamePictureOnTwoRecipesIsUploadedOnce() {
        val (store, _) = phoneWith("a" to jpeg(1), "b" to jpeg(1), "c" to jpeg(2))
        val server = FakeServer()
        val result = PhotoSync.shareLocal(store, server, 60_000)
        assertEquals(3, result.shared)
        assertEquals(2, server.uploads.size)
        assertEquals(mapOf("a" to sha(jpeg(1)), "b" to sha(jpeg(1)), "c" to sha(jpeg(2))), store.photoPointers())
    }

    @Test
    fun aPhotoTheServerAlreadyHasIsNotSentAgain() {
        val (store, _) = phoneWith("a" to jpeg(1))
        val server = FakeServer().apply { have += sha(jpeg(1)) }
        val result = PhotoSync.shareLocal(store, server, 60_000)
        assertEquals(1, result.shared)
        assertEquals(0, server.uploads.size)
    }

    @Test
    fun anUnreachableServerLeavesEverythingForTheNextSync() {
        val (store, _) = phoneWith("a" to jpeg(1), "b" to jpeg(2))
        val server = FakeServer().apply { down = "Unable to resolve host" }
        val first = PhotoSync.shareLocal(store, server, 60_000)
        assertEquals(0, first.shared)
        assertEquals(1, first.failed)
        assertEquals(2, first.left)
        assertTrue(store.photoPointers().isEmpty(), "no pointer without bytes on the server")
        assertEquals(1L, store.outboxSize(), "only the recipes are waiting")
        assertNotNull(store.imagePath("a"))

        server.down = null
        val second = PhotoSync.shareLocal(store, server, 60_000)
        assertEquals(2, second.shared)
        assertEquals(2, store.photoPointers().size)
    }

    @Test
    fun aServerThatDiesMidwayKeepsWhatWentUpAndFinishesLater() {
        val (store, _) = phoneWith("a" to jpeg(1), "b" to jpeg(2), "c" to jpeg(3))
        val flaky = object : PhotoSync.Uploader {
            val real = FakeServer()
            override fun missing(hashes: List<String>) = real.missing(hashes)
            override fun upload(sha256: String, mime: String, bytes: ByteArray) {
                if (real.uploads.size == 1) throw IOException("connection reset")
                real.upload(sha256, mime, bytes)
            }
        }
        val first = PhotoSync.shareLocal(store, flaky, 60_000)
        assertEquals(1, first.shared)
        assertEquals(2, first.left)
        val second = PhotoSync.shareLocal(store, flaky.real, 60_000)
        assertEquals(2, second.shared)
        assertEquals(3, store.photoPointers().size)
        assertEquals(3, flaky.real.uploads.size, "each picture went up once")
    }

    @Test
    fun aPhotoNoOneCanUseIsNotRetriedAndNothingIsDeleted() {
        val (store, d) = phoneWith("text" to "not a picture at all".toByteArray(), "refused" to jpeg(4))
        val server = FakeServer().apply { refuse = mapOf(sha(jpeg(4)) to 413) }
        val first = PhotoSync.shareLocal(store, server, 60_000)
        assertEquals(0, first.shared)
        assertEquals(2, first.skipped)
        val second = PhotoSync.shareLocal(store, server, 60_000)
        assertEquals(2, second.skipped)
        assertEquals(0, server.uploads.size)
        assertTrue(File(d, "text.jpg").isFile && File(d, "refused.jpg").isFile, "the phone's files stay")
        assertTrue(store.photoPointers().isEmpty())
    }

    @Test
    fun theServersPhotoForARecipeNotYetDownloadedWinsOverTheLocalOne() {
        val (store, _) = phoneWith("a" to jpeg(1))
        store.setPhotoPointers(mapOf("a" to sha(jpeg(9))))
        val server = FakeServer()
        val result = PhotoSync.shareLocal(store, server, 60_000)
        assertEquals(0, result.shared)
        assertEquals(0, server.uploads.size)
        assertEquals(sha(jpeg(9)), store.photoPointers()["a"])
    }

    @Test
    fun theTimeBudgetSpreadsALargeLibraryOverSeveralSyncs() {
        val (store, _) = phoneWith(*(1..12).map { "r$it" to jpeg(it) }.toTypedArray())
        val server = FakeServer()
        var clock = 0L
        // Every look at the clock costs a second, and a run gets 10 seconds.
        val tick = { clock += 1000; clock }
        var runs = 0
        var shared = 0
        while (shared < 12 && runs < 20) {
            clock = 0
            shared += PhotoSync.shareLocal(store, server, 10_000, tick).shared
            runs++
        }
        assertEquals(12, shared)
        assertTrue(runs > 1, "it took more than one run")
        assertEquals(12, server.uploads.size)
    }

    @Test
    fun aRecipeWithNoLocalFileOrAServerFileIsNotTouched() {
        val d = phoneDir()
        val store = memoryStore()
        store.commit("Recipes", listOf(Change.UpsertRecipe(recipe("a")), Change.UpsertRecipe(recipe("b")), Change.UpsertRecipe(recipe("c"))))
        store.setImagePath("a", File(d, "gone.jpg").path)
        store.setImagePath("b", File(d, "server-${sha(jpeg(1))}.jpg").apply { writeBytes(jpeg(1)) }.path)
        val result = PhotoSync.shareLocal(store, FakeServer(), 60_000)
        assertEquals(0, result.shared)
        assertEquals("", result.describe())
    }
}
