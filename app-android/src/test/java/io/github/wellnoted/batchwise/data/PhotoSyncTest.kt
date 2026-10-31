package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A photo the server gives a recipe ends up in the app's images folder and as the recipe's picture. */
class PhotoSyncTest {
    private val dir: File = Files.createTempDirectory("bw-photos").toFile()

    private fun jpeg(seed: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), seed.toByte()) + ByteArray(32) { (it + seed).toByte() }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val bowl = Recipe("bowl", "Bowl", 2.0, listOf(RecipeIngredient("Rice", quantity = 200.0, unit = MeasureUnit.G)))
    private val soup = bowl.copy(id = "soup", title = "Soup")

    private val a = jpeg(1)
    private val b = jpeg(2)

    /** Serves photos by hash and counts the requests. */
    private class Server(vararg photos: ByteArray) {
        val files = photos.associateBy { sha(it) }.toMutableMap()
        val asked: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        var offline = false
        fun fetch(hash: String): ByteArray {
            asked += hash
            if (offline) throw IOException("no route to host")
            return files[hash] ?: throw SyncHttpException(404, "HTTP 404 from /images/$hash")
        }
        private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }

    private fun store() = memoryStore().apply { commit("Recipes", listOf(Change.UpsertRecipe(bowl), Change.UpsertRecipe(soup))) }

    @Test
    fun pulledPointerIsKeptAndTheFileBecomesThePicture() {
        val s = store()
        val keys = s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(a))))
        assertEquals(setOf("recipe-image:bowl"), keys)
        assertEquals(mapOf("bowl" to sha(a)), s.photoPointers())
        assertNull(s.imagePath("bowl"), "nothing is downloaded by applying the change")

        val result = PhotoSync.run(s, dir, Server(a)::fetch)
        assertEquals(1, result.downloaded)
        assertContentEquals(a, File(s.imagePath("bowl")!!).readBytes())
        assertTrue(PhotoSync.isServerFile(s.imagePath("bowl")!!))
        assertEquals(mapOf("bowl" to sha(a)), s.photoApplied())
        assertNull(s.imagePath("soup"))
    }

    @Test
    fun theSamePhotoIsNotFetchedTwice() {
        val s = store()
        val server = Server(a)
        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(a))))
        PhotoSync.run(s, dir, server::fetch)
        PhotoSync.run(s, dir, server::fetch)
        assertEquals(1, server.asked.size)
    }

    @Test
    fun aChangedPhotoReplacesTheOldFileAndCleansItUp() {
        val s = store()
        val server = Server(a, b)
        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(a))))
        PhotoSync.run(s, dir, server::fetch)
        val old = File(s.imagePath("bowl")!!)

        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(b))))
        PhotoSync.run(s, dir, server::fetch)
        assertContentEquals(b, File(s.imagePath("bowl")!!).readBytes())
        assertFalse(old.exists())
    }

    @Test
    fun anOldFileSharedByAnotherRecipeStays() {
        val s = store()
        val server = Server(a, b)
        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(a)), Change.SetRecipeImage("soup", sha(a))))
        PhotoSync.run(s, dir, server::fetch)
        val shared = File(s.imagePath("bowl")!!)
        assertEquals(shared.path, s.imagePath("soup"))

        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(b))))
        PhotoSync.run(s, dir, server::fetch)
        assertTrue(shared.exists())
        assertEquals(shared.path, s.imagePath("soup"))
    }

    @Test
    fun removingThePhotoOnTheServerRemovesTheServerCopy() {
        val s = store()
        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(a))))
        PhotoSync.run(s, dir, Server(a)::fetch)
        val file = File(s.imagePath("bowl")!!)

        s.applyRemote(listOf(Change.SetRecipeImage("bowl", null)))
        assertTrue(s.photoPointers().isEmpty())
        val result = PhotoSync.run(s, dir, Server()::fetch)
        assertEquals(1, result.removed)
        assertNull(s.imagePath("bowl"))
        assertFalse(file.exists())
        assertTrue(s.photoApplied().isEmpty())
    }

    @Test
    fun removingThePhotoOnTheServerKeepsAPhotoChosenOnThePhone() {
        val s = store()
        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(a))))
        PhotoSync.run(s, dir, Server(a)::fetch)
        val mine = File(dir, "chat-bowl-1.jpg").apply { writeBytes(b) }
        s.setImagePath("bowl", mine.path)

        s.applyRemote(listOf(Change.SetRecipeImage("bowl", null)))
        PhotoSync.run(s, dir, Server()::fetch)
        assertEquals(mine.path, s.imagePath("bowl"))
        assertTrue(mine.exists())
    }

    @Test
    fun aPhotoChosenOnThePhoneIsNotOverwrittenByTheServerPhotoAlreadyTaken() {
        val s = store()
        val server = Server(a)
        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(a))))
        PhotoSync.run(s, dir, server::fetch)
        val mine = File(dir, "chat-bowl-1.jpg").apply { writeBytes(b) }
        s.setImagePath("bowl", mine.path)

        PhotoSync.run(s, dir, server::fetch)
        assertEquals(mine.path, s.imagePath("bowl"))
        assertEquals(1, server.asked.size)
    }

    @Test
    fun offlineLeavesItForTheNextSyncAndStopsAfterTheFirstFailure() {
        val s = store()
        val server = Server(a, b).apply { offline = true }
        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(a)), Change.SetRecipeImage("soup", sha(b))))
        val result = PhotoSync.run(s, dir, server::fetch)
        assertTrue(result.failed >= 1)
        assertTrue(server.asked.size <= 6, "one window of photos at a time, then it stops: no timeout per photo")
        assertNull(s.imagePath("bowl"))
        assertEquals(2, s.photoPointers().size)

        server.offline = false
        PhotoSync.run(s, dir, server::fetch)
        assertContentEquals(a, File(s.imagePath("bowl")!!).readBytes())
        assertContentEquals(b, File(s.imagePath("soup")!!).readBytes())
    }

    @Test
    fun aMissingOrCorruptPhotoFailsOnlyThatRecipe() {
        val s = store()
        val server = Server(a)
        val corrupt = sha(b)
        server.files[corrupt] = jpeg(9)
        s.applyRemote(listOf(Change.SetRecipeImage("bowl", corrupt), Change.SetRecipeImage("soup", sha(a))))
        val result = PhotoSync.run(s, dir, server::fetch)
        assertEquals(1, result.failed)
        assertNull(s.imagePath("bowl"))
        assertContentEquals(a, File(s.imagePath("soup")!!).readBytes())

        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(jpeg(7)))))
        assertEquals(1, PhotoSync.run(s, dir, server::fetch).failed, "404 counts as failed and is retried later")
    }

    @Test
    fun aPointerForARecipeNotHereYetWaitsForIt() {
        val s = store()
        s.applyRemote(listOf(Change.SetRecipeImage("later", sha(a))))
        val server = Server(a)
        PhotoSync.run(s, dir, server::fetch)
        assertTrue(server.asked.isEmpty())

        s.applyRemote(listOf(Change.UpsertRecipe(bowl.copy(id = "later", title = "Later"))))
        PhotoSync.run(s, dir, server::fetch)
        assertContentEquals(a, File(s.imagePath("later")!!).readBytes())
    }

    @Test
    fun aRecipeEditKeepsThePicture() {
        val s = store()
        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(a))))
        PhotoSync.run(s, dir, Server(a)::fetch)
        val path = s.imagePath("bowl")
        s.applyRemote(listOf(Change.UpsertRecipe(bowl.copy(title = "Big bowl"))))
        assertEquals(path, s.imagePath("bowl"))
    }

    @Test
    fun theFirstFullPullStoresEveryPointer() {
        val s = memoryStore()
        val snapshot = Snapshot(
            library = io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument(recipes = listOf(bowl, soup)),
            data = io.github.wellnoted.batchwise.core.state.HouseholdData(recipeImages = mapOf("bowl" to sha(a), "soup" to sha(b))),
        )
        s.replaceWith(snapshot)
        assertEquals(snapshot.data.recipeImages, s.photoPointers())
        PhotoSync.run(s, dir, Server(a, b)::fetch)
        assertContentEquals(b, File(s.imagePath("soup")!!).readBytes())
    }

    @Test
    fun aLocalCommitOfThePointerIsUndoable() {
        val s = store()
        s.commit("Photo", listOf(Change.SetRecipeImage("bowl", sha(a))))
        assertEquals(mapOf("bowl" to sha(a)), s.photoPointers())
        s.commit("Photo", listOf(Change.SetRecipeImage("bowl", null)))
        assertTrue(s.photoPointers().isEmpty())
    }
}
