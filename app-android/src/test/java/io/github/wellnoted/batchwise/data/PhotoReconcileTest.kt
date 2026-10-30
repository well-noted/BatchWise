package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A phone whose sync position is already past the server's photo changes (it ran a build that
 * ignored them) still gets the photos: the first sync after the upgrade, and "Check photos now",
 * ask the server what it has.
 */
class PhotoReconcileTest {
    private val dir: File = Files.createTempDirectory("bw-reconcile").toFile()

    private fun jpeg(seed: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), seed.toByte()) + ByteArray(32) { (it + seed).toByte() }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val bowl = Recipe("bowl", "Bowl", 2.0, listOf(RecipeIngredient("Rice", quantity = 200.0, unit = MeasureUnit.G)))
    private val soup = bowl.copy(id = "soup", title = "Soup")
    private val a = jpeg(1)
    private val b = jpeg(2)

    /** A server that has [images], serves the feed empty (everything already seen) and the photos by hash. */
    private class Server(var images: Map<String, String>, val files: MutableMap<String, ByteArray>, val seq: Long = 50) : SyncTransport {
        val requested = mutableListOf<String>()
        var photosEndpoint = true
        var down: String? = null

        override fun get(path: String): String {
            requested += path
            down?.let { throw java.io.IOException(it) }
            return when {
                path == "/sync/photos" -> if (photosEndpoint) """{"seq":$seq,"recipeImages":{${images.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" }}}}""" else throw SyncHttpException(404, "HTTP 404 from /sync/photos")
                path == "/sync/snapshot" -> """{"seq":$seq,"library":{"recipes":[],"foods":[]},"data":{"recipeImages":{${images.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" }}}}}"""
                path.startsWith("/sync/changes") -> """{"events":[],"lastSeq":$seq}"""
                else -> throw SyncHttpException(404, "HTTP 404 from $path")
            }
        }

        override fun post(path: String, body: String) = throw SyncHttpException(404, "HTTP 404 from $path")

        override fun getBytes(path: String): ByteArray {
            requested += path
            val hash = path.removePrefix("/images/")
            if (hash == path) throw SyncHttpException(404, "HTTP 404 from $path")
            return files[hash] ?: throw SyncHttpException(404, "HTTP 404 from $path")
        }
    }

    private fun serving(vararg photos: ByteArray) = photos.associateBy { sha(it) }.toMutableMap()

    /** A phone that has the recipes and has already read the feed up to 50 without photo pointers. */
    private fun stalePhone() = memoryStore().apply {
        commit("Recipes", listOf(Change.UpsertRecipe(bowl), Change.UpsertRecipe(soup)))
        markPushed(outbox(100).map { it.localId to 1L })
        setMeta(SyncClient.META_LAST_SEQ, "50")
    }

    @Test
    fun aPhoneAlreadyPastThePhotoChangesGetsThePhotosOnItsNextSync() {
        val phone = stalePhone()
        val server = Server(mapOf("bowl" to sha(a), "soup" to sha(b)), serving(a, b))

        val report = SyncClient(phone, server, "phone-1", dir).sync()

        assertEquals(false, report.tookSnapshot)
        assertEquals(0, report.pulledEvents, "the feed has nothing for it: the changes are behind lastSeq")
        assertContentEquals(a, File(phone.imagePath("bowl")!!).readBytes())
        assertContentEquals(b, File(phone.imagePath("soup")!!).readBytes())
        assertEquals("2 photos downloaded", SyncClient.photoStatus(phone))
        assertEquals("1", phone.meta(SyncClient.META_PHOTOS_CHECKED))
        assertTrue("/images/${sha(a)}" in server.requested, "photos come from /images/<sha256>")
    }

    @Test
    fun theCheckHappensOnceAndNotAgainWhileThePhoneHasPointers() {
        val phone = stalePhone()
        val server = Server(mapOf("bowl" to sha(a)), serving(a))
        val client = SyncClient(phone, server, "phone-1", dir)
        client.sync()
        server.requested.clear()

        client.sync()

        assertTrue("/sync/photos" !in server.requested, "marked done: no second look")
        assertTrue(server.requested.none { it.startsWith("/images/") }, "and nothing to download again")
    }

    @Test
    fun emptyPointersWhileTheServerHasPhotosCheckAgainEvenAfterTheOneTimeCheck() {
        val phone = stalePhone()
        val server = Server(emptyMap(), serving())
        val client = SyncClient(phone, server, "phone-1", dir)
        client.sync()
        assertEquals("1", phone.meta(SyncClient.META_PHOTOS_CHECKED))

        // Later the server has a photo whose event this phone never applied.
        server.images = mapOf("bowl" to sha(a))
        server.files[sha(a)] = a
        client.sync()

        assertNotNull(phone.imagePath("bowl"))
        assertEquals(mapOf("bowl" to sha(a)), phone.photoPointers())
    }

    @Test
    fun onlyPhotosChange() {
        val phone = stalePhone()
        val mine = File(dir, "chat-soup-1.jpg").apply { writeBytes(b) }
        phone.setImagePath("soup", mine.path)
        val before = phone.summaries().map { it.id to it.title }.sortedBy { it.first }
        val server = Server(mapOf("bowl" to sha(a)), serving(a))

        SyncClient(phone, server, "phone-1", dir).checkPhotos()

        assertEquals(before, phone.summaries().map { it.id to it.title }.sortedBy { it.first })
        assertEquals(mine.path, phone.imagePath("soup"), "a photo chosen on the phone stays")
        assertEquals("50", phone.meta(SyncClient.META_LAST_SEQ), "the sync position isn't touched")
        assertNotNull(phone.imagePath("bowl"))
    }

    @Test
    fun aPhotoThatDiffersFromTheServersIsReplacedAndOneItNoLongerHasIsRemoved() {
        val phone = stalePhone()
        val first = Server(mapOf("bowl" to sha(a), "soup" to sha(b)), serving(a, b))
        SyncClient(phone, first, "phone-1", dir).checkPhotos()
        val oldBowl = File(phone.imagePath("bowl")!!)

        val second = Server(mapOf("bowl" to sha(b)), serving(b))
        val line = SyncClient(phone, second, "phone-1", dir).checkPhotos()

        assertContentEquals(b, File(phone.imagePath("bowl")!!).readBytes())
        assertNull(phone.imagePath("soup"))
        assertEquals(false, oldBowl.exists())
        assertEquals("1 photo downloaded, 1 photo removed", line)
    }

    @Test
    fun whenEverythingMatchesItSaysSo() {
        val phone = stalePhone()
        val server = Server(mapOf("bowl" to sha(a)), serving(a))
        val client = SyncClient(phone, server, "phone-1", dir)
        client.checkPhotos()

        assertEquals("Photos are up to date (1 on the server)", client.checkPhotos())
        assertEquals("Photos are up to date (1 on the server)", SyncClient.photoStatus(phone))
    }

    @Test
    fun failuresAreInTheStatusLineWithTheReason() {
        val phone = stalePhone()
        val server = Server(mapOf("bowl" to sha(a), "soup" to sha(b)), serving(a))

        val line = SyncClient(phone, server, "phone-1", dir).checkPhotos()

        assertEquals("1 photo downloaded, 1 failed: HTTP 404 from /images/${sha(b)}", line)
        assertEquals(line, SyncClient.photoStatus(phone))
        assertNotNull(phone.imagePath("bowl"))
        assertNull(phone.imagePath("soup"))
        // The failed one is still wanted, so the next sync retries it.
        assertEquals(mapOf("bowl" to sha(a), "soup" to sha(b)), phone.photoPointers())
    }

    @Test
    fun anUnreachableServerSaysSoAndRetriesLater() {
        val phone = stalePhone()
        val server = Server(mapOf("bowl" to sha(a)), serving(a)).apply { down = "Unable to resolve host" }
        val client = SyncClient(phone, server, "phone-1", dir)

        assertEquals("Couldn't check photos: Unable to resolve host", client.checkPhotos())
        assertNull(phone.meta(SyncClient.META_PHOTOS_CHECKED), "not done until the server has answered")

        server.down = null
        assertEquals("1 photo downloaded", client.checkPhotos())
        assertEquals("1", phone.meta(SyncClient.META_PHOTOS_CHECKED))
    }

    @Test
    fun anOlderServerWithoutThePhotosEndpointIsAskedForTheSnapshotInstead() {
        val phone = stalePhone()
        val server = Server(mapOf("bowl" to sha(a)), serving(a)).apply { photosEndpoint = false }

        assertEquals("1 photo downloaded", SyncClient(phone, server, "phone-1", dir).checkPhotos())
        assertTrue("/sync/snapshot" in server.requested)
        assertEquals("50", phone.meta(SyncClient.META_LAST_SEQ), "only the photo map is taken from it")
    }

    @Test
    fun aPhotoNamingARecipeNotOnThePhoneWaits() {
        val phone = stalePhone()
        val server = Server(mapOf("bowl" to sha(a), "later" to sha(b)), serving(a, b))
        val client = SyncClient(phone, server, "phone-1", dir)
        assertEquals("1 photo downloaded", client.checkPhotos())

        phone.commit("Recipe", listOf(Change.UpsertRecipe(bowl.copy(id = "later", title = "Later"))))
        assertEquals("1 photo downloaded", client.checkPhotos())
        assertNotNull(phone.imagePath("later"))
    }
}
