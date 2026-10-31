package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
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

/** A picture the server gives an inventory item or food reaches the phone's kitchen rows, and its absence never hurts. */
class InventoryPhotoSyncTest {
    private val dir: File = Files.createTempDirectory("bw-inv-photos").toFile()
    private val today = "2026-10-30"

    private fun jpeg(seed: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), seed.toByte()) + ByteArray(32) { (it + seed).toByte() }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private val a = jpeg(1)
    private val b = jpeg(2)

    private class Server(vararg photos: ByteArray) {
        val files = photos.associateBy { MessageDigest.getInstance("SHA-256").digest(it).joinToString("") { b -> "%02x".format(b) } }
        val asked = mutableListOf<String>()
        var offline = false
        fun fetch(hash: String): ByteArray {
            asked += hash
            if (offline) throw IOException("no route to host")
            return files[hash] ?: throw SyncHttpException(404, "HTTP 404 from /images/$hash")
        }
    }

    private fun stocked(): Store = memoryStore().apply {
        commit(
            "Stock",
            listOf(
                Change.UpsertInventoryItem(InventoryItem("r1", "Rice", foodId = "usda:2", quantity = Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.PANTRY, added = today)),
                Change.UpsertInventoryItem(InventoryItem("r2", "Rice", foodId = "usda:2", quantity = Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.PANTRY, added = today)),
                Change.UpsertInventoryItem(InventoryItem("z", "Zorp", quantity = Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.PANTRY, added = today)),
            ),
        )
    }

    private fun photoOf(store: Store, id: String): String? =
        Kitchen.load(store, AppCatalog(store, testFoods()), today, dir).byLocation.values.flatten().first { it.item.id == id }.imagePath

    @Test
    fun aPulledPointerIsKeptAndDownloadedAndShowsOnItsRowsOnly() {
        val s = stocked()
        val keys = s.applyRemote(listOf(Change.SetInventoryImage(itemId = "r1", sha256 = sha(a)), Change.SetInventoryImage(foodId = "usda:2", sha256 = sha(b))))
        assertEquals(setOf("inventory-image:item:r1", "inventory-image:food:usda:2"), keys)
        assertEquals(mapOf("item:r1" to sha(a), "food:usda:2" to sha(b)), s.inventoryPhotoPointers())
        assertNull(photoOf(s, "r1"), "applying the change downloads nothing, and a row without its file just has no picture")

        val result = PhotoSync.run(s, dir, Server(a, b)::fetch)
        assertEquals(2, result.downloaded)
        assertContentEquals(a, File(photoOf(s, "r1")!!).readBytes(), "the item's own picture wins")
        assertContentEquals(b, File(photoOf(s, "r2")!!).readBytes(), "the food's picture covers the other container")
        assertNull(photoOf(s, "z"))
    }

    @Test
    fun theChainPicksItemThenFoodAndAnItemWithNoPhotoGetsItsCategoryTileNotABlank() {
        val s = stocked()
        s.applyRemote(listOf(Change.SetInventoryImage(foodId = "usda:2", sha256 = sha(b))))
        PhotoSync.run(s, dir, Server(a, b)::fetch)
        fun row(id: String) = Kitchen.load(s, AppCatalog(s, testFoods()), today, dir).byLocation.values.flatten().first { it.item.id == id }
        assertEquals(Kitchen.Picture.PHOTO, row("r1").picture, "a food picture, such as a retailer's product image, covers every container")
        assertContentEquals(b, File(row("r2").imagePath!!).readBytes())
        val bare = row("z")
        assertNull(bare.imagePath)
        assertEquals(Kitchen.Picture.ICON, bare.picture, "nothing to show means the category tile")

        s.applyRemote(listOf(Change.SetInventoryImage(itemId = "r1", sha256 = sha(a))))
        PhotoSync.run(s, dir, Server(a, b)::fetch)
        assertContentEquals(a, File(row("r1").imagePath!!).readBytes(), "a person's own item photo still wins over the food's")
    }

    @Test
    fun theSameFileIsFetchedOnceAndNotAgain() {
        val s = stocked()
        val server = Server(a)
        s.applyRemote(listOf(Change.SetInventoryImage(itemId = "r1", sha256 = sha(a)), Change.SetInventoryImage(itemId = "r2", sha256 = sha(a))))
        PhotoSync.run(s, dir, server::fetch)
        PhotoSync.run(s, dir, server::fetch)
        assertEquals(1, server.asked.size)
    }

    @Test
    fun clearingOrReplacingAPhotoTidiesUpTheFile() {
        val s = stocked()
        val server = Server(a, b)
        s.applyRemote(listOf(Change.SetInventoryImage(itemId = "r1", sha256 = sha(a))))
        PhotoSync.run(s, dir, server::fetch)
        val old = File(photoOf(s, "r1")!!)

        s.applyRemote(listOf(Change.SetInventoryImage(itemId = "r1", sha256 = sha(b))))
        PhotoSync.run(s, dir, server::fetch)
        assertFalse(old.exists())
        assertContentEquals(b, File(photoOf(s, "r1")!!).readBytes())

        s.applyRemote(listOf(Change.SetInventoryImage(itemId = "r1", sha256 = null)))
        assertTrue(s.inventoryPhotoPointers().isEmpty())
        PhotoSync.run(s, dir, server::fetch)
        assertNull(photoOf(s, "r1"))
        assertEquals(0, dir.listFiles()!!.count { it.name.startsWith("server-") })
    }

    @Test
    fun aFailedDownloadLeavesTheRowPlainAndTheNextRunFillsIt() {
        val s = stocked()
        val server = Server(a)
        s.applyRemote(listOf(Change.SetInventoryImage(itemId = "r1", sha256 = sha(a))))
        server.offline = true
        val down = PhotoSync.run(s, dir, server::fetch)
        assertEquals(1, down.failed)
        assertNull(photoOf(s, "r1"))
        server.offline = false
        assertEquals(1, PhotoSync.run(s, dir, server::fetch).downloaded)
        assertTrue(photoOf(s, "r1") != null)
    }

    @Test
    fun reconcileTakesTheServersListAndAServerWithoutInventoryPhotosClearsNothingElse() {
        val s = stocked()
        s.applyRemote(listOf(Change.SetRecipeImage("bowl", sha(b))))
        PhotoSync.reconcile(s, dir, mapOf("bowl" to sha(b)), Server(a, b)::fetch, mapOf("item:r1" to sha(a)))
        assertEquals(mapOf("item:r1" to sha(a)), s.inventoryPhotoPointers())
        // An older server's answer has no inventory list: the pointers go, the recipe pointer stays.
        PhotoSync.reconcile(s, dir, mapOf("bowl" to sha(b)), Server(a, b)::fetch)
        assertTrue(s.inventoryPhotoPointers().isEmpty())
        assertEquals(mapOf("bowl" to sha(b)), s.photoPointers())
    }

    @Test
    fun aFirstSyncSnapshotBringsThePointers() {
        val s = memoryStore()
        val data = io.github.wellnoted.batchwise.core.state.HouseholdData(inventoryImages = mapOf("item:r1" to sha(a)))
        s.replaceWith(io.github.wellnoted.batchwise.core.state.Snapshot(data = data))
        assertEquals(mapOf("item:r1" to sha(a)), s.inventoryPhotoPointers())
    }
}
