package io.github.wellnoted.batchwise.data

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Brings the photos the server points recipes at ([io.github.wellnoted.batchwise.core.state.Change.SetRecipeImage],
 * kept by [Store.photoPointers]) onto this phone as each recipe's `image_path`.
 *
 * It runs after a sync and compares the pointers with what was last downloaded
 * ([Store.photoApplied]), so it can be run again at any time: whatever failed,
 * or named a recipe that isn't here yet, is picked up on the next run.
 *
 * Files from the server are named `server-<sha256>.<ext>`. A photo someone chose
 * on this phone has another name, and is only replaced when the server's photo
 * for that recipe changes, never removed.
 */
object PhotoSync {
    /** [reason] is why the first failure failed, in words a person can read. */
    class Result(val downloaded: Int, val removed: Int, val failed: Int, val reason: String? = null) {
        /** One plain line, e.g. "3 photos downloaded, 1 failed: HTTP 404 from /images/ab12". */
        fun describe(): String {
            val parts = buildList {
                if (downloaded > 0) add("${count(downloaded)} downloaded")
                if (removed > 0) add("${count(removed)} removed")
                if (failed > 0) add("$failed failed" + (reason?.let { ": $it" } ?: ""))
            }
            return if (parts.isEmpty()) "Photos are up to date" else parts.joinToString(", ")
        }

        private fun count(n: Int) = if (n == 1) "1 photo" else "$n photos"
    }

    fun isServerFile(path: String) = File(path).name.startsWith("server-")

    /** [fetch] returns the bytes of a photo by SHA-256. It throws an [IOException] when it can't. */
    fun run(store: Store, imagesDir: File, fetch: (String) -> ByteArray): Result {
        val wanted = store.photoPointers()
        val applied = store.photoApplied()
        var removed = 0
        var downloaded = 0
        var failed = 0
        var reason: String? = null
        fun fail(why: String) {
            failed++
            if (reason == null) reason = why
        }

        // The server dropped the photo: drop our copy of it, but not a photo chosen on this phone since.
        for ((id, _) in applied.filterKeys { it !in wanted }) {
            store.imagePath(id)?.takeIf(::isServerFile)?.let { path ->
                store.setImagePath(id, null)
                deleteIfUnused(store, path)
                removed++
            }
            store.setPhotoApplied(id, null)
        }

        val recipes = store.summaries().mapTo(hashSetOf()) { it.id }
        for ((id, sha) in wanted) {
            if (id !in recipes) continue
            val current = store.imagePath(id)
            if (applied[id] == sha && current != null) continue
            val bytes = try {
                fetch(sha)
            } catch (e: SyncHttpException) {
                fail(e.message ?: "HTTP ${e.code}")
                continue
            } catch (e: IOException) {
                // Offline or the server is down: don't wait out a timeout per photo.
                fail(e.message ?: "couldn't reach the server")
                break
            }
            val ext = extensionOf(bytes)
            if (ext == null || sha256(bytes) != sha) {
                fail("the server sent something that isn't the photo ${sha.take(8)}")
                continue
            }
            val file = File(imagesDir, "server-$sha.$ext")
            if (!file.isFile || file.length() != bytes.size.toLong()) {
                imagesDir.mkdirs()
                val tmp = File(imagesDir, "${file.name}.part")
                try {
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(file)) throw IOException("couldn't save ${file.name}")
                } catch (e: IOException) {
                    tmp.delete()
                    fail(e.message ?: "couldn't save the photo")
                    continue
                }
            }
            store.setImagePath(id, file.path)
            store.setPhotoApplied(id, sha)
            if (current != null && current != file.path && isServerFile(current)) deleteIfUnused(store, current)
            downloaded++
        }

        // Inventory pictures are only files: a row looks its photo up by hash ([inventoryFile]), so a
        // picture is "applied" once its file is here. Nothing about recipes depends on them.
        val inventoryShas = store.inventoryPhotoPointers().values.toSet()
        for (sha in inventoryShas) {
            if (inventoryFile(imagesDir, sha) != null) continue
            val bytes = try {
                fetch(sha)
            } catch (e: SyncHttpException) {
                fail(e.message ?: "HTTP ${e.code}")
                continue
            } catch (e: IOException) {
                fail(e.message ?: "couldn't reach the server")
                break
            }
            val ext = extensionOf(bytes)
            if (ext == null || sha256(bytes) != sha) {
                fail("the server sent something that isn't the photo ${sha.take(8)}")
                continue
            }
            imagesDir.mkdirs()
            val file = File(imagesDir, "server-$sha.$ext")
            val tmp = File(imagesDir, "${file.name}.part")
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) throw IOException("couldn't save ${file.name}")
                downloaded++
            } catch (e: IOException) {
                tmp.delete()
                fail(e.message ?: "couldn't save the photo")
            }
        }
        // A server photo no recipe and no inventory item points at any more is just taking space.
        val keep = wanted.values.toSet() + inventoryShas
        val inUse = store.summaries().mapNotNullTo(hashSetOf()) { it.imagePath }
        imagesDir.listFiles { f -> f.isFile && f.name.startsWith("server-") && !f.name.endsWith(".part") }?.forEach { f ->
            val sha = f.name.removePrefix("server-").substringBefore('.')
            if (sha !in keep && f.path !in inUse) f.delete()
        }
        return Result(downloaded, removed, failed, reason)
    }

    /** The downloaded file of the server photo [sha256], or null when this phone doesn't have it yet. */
    fun inventoryFile(imagesDir: File, sha256: String): File? =
        imagesDir.listFiles { f -> f.isFile && f.name.startsWith("server-$sha256.") && !f.name.endsWith(".part") }?.firstOrNull()

    /**
     * Makes this phone's photo pointers match [serverImages] (recipe id to SHA-256, what the
     * server has now), then downloads whatever differs. For when the sync feed can't be trusted
     * to have delivered them, e.g. a phone that moved past those events in a build that ignored
     * them. Nothing but photo pointers and server-named photo files changes.
     */
    fun reconcile(
        store: Store, imagesDir: File, serverImages: Map<String, String>, fetch: (String) -> ByteArray,
        inventoryImages: Map<String, String> = emptyMap(),
    ): Result {
        store.setPhotoPointers(serverImages)
        store.setInventoryPhotoPointers(inventoryImages)
        return run(store, imagesDir, fetch)
    }

    private fun deleteIfUnused(store: Store, path: String) {
        if (store.summaries().none { it.imagePath == path }) File(path).delete()
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** The server stores JPEG, PNG and WebP only. */
    private fun extensionOf(b: ByteArray): String? = when {
        b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "jpg"
        b.size > 4 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte() -> "png"
        b.size > 12 && String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> "webp"
        else -> null
    }
}
