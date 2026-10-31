package io.github.wellnoted.batchwise.server.mcp

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.store.ImageStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Gives imported recipes the pictures their import data points at ([Recipe.imageRef]), as server-hosted
 * photos the phones sync like any other. A reference is either a path inside the export folder
 * (`images/recipe_10.jpg`, found under [sourceDir]) or an http(s) address (fetched with the same address
 * checks as every other fetch). Recipes that already have a photo are never touched, so a run can be
 * repeated: it picks up where the last one stopped. Nothing is hotlinked and no photo is ever deleted.
 */
internal object PhotoBackfill {
    class Entry(val recipeId: String, val title: String, val ref: String, val status: String, val detail: String? = null, val sha256: String? = null)

    class Report(
        val dryRun: Boolean,
        /** Recipes with an image reference, with or without a photo already. */
        val withReference: Int,
        val alreadyHavePhoto: Int,
        val entries: List<Entry>,
        /** Recipes with a reference and no photo that this run did not get to (the limit). */
        val remaining: Int,
        val changes: List<Change.SetRecipeImage>,
    ) {
        fun count(status: String) = entries.count { it.status == status }
    }

    /** Fetches per run: each can take its full timeout, so a run never spends long on the network. */
    const val MAX_URL_FETCHES = 300

    fun isUrl(ref: String) = ref.startsWith("http://", ignoreCase = true) || ref.startsWith("https://", ignoreCase = true)

    /** The file for [ref] under [root], or null when it isn't there or would lie outside it. */
    fun locate(root: Path, ref: String): Path? {
        val real = runCatching { root.toRealPath() }.getOrNull() ?: return null
        val clean = ref.trim().replace('\\', '/').removePrefix("./").trimStart('/')
        if (clean.isEmpty()) return null
        val name = clean.substringAfterLast('/')
        for (candidate in listOf(clean, "images/$name", name)) {
            val p = runCatching { real.resolve(Paths.get(candidate)).normalize() }.getOrNull() ?: continue
            if (!p.startsWith(real) || !Files.isRegularFile(p)) continue
            val resolved = runCatching { p.toRealPath() }.getOrNull() ?: continue
            if (resolved.startsWith(real)) return resolved
        }
        return null
    }

    suspend fun run(
        recipes: List<Recipe>, existing: Map<String, String>, sourceDir: Path, fetcher: PageFetcher, store: ImageStore,
        apply: Boolean, limit: Int,
    ): Report {
        val withRef = recipes.filter { !it.imageRef.isNullOrBlank() }
        val todo = withRef.filter { it.id !in existing }
        val entries = mutableListOf<Entry>()
        val changes = mutableListOf<Change.SetRecipeImage>()
        var fetched = 0
        var handled = 0
        for (r in todo) {
            if (handled >= limit) break
            val ref = r.imageRef!!.trim()
            if (isUrl(ref)) {
                if (!apply) { entries += Entry(r.id, r.title, ref, "would_fetch"); handled++; continue }
                if (fetched >= MAX_URL_FETCHES) break
                fetched++
                handled++
                try {
                    val bytes = fetcher.fetchImage(ref, store.maxBytes)
                    val sha = keep(store, bytes)
                    changes += Change.SetRecipeImage(r.id, sha)
                    entries += Entry(r.id, r.title, ref, "fetched", sha256 = sha)
                } catch (e: NotAnImage) {
                    entries += Entry(r.id, r.title, ref, "not_image", e.message)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    entries += Entry(r.id, r.title, ref, if ("larger than" in (e.message ?: "")) "too_big" else "fetch_failed", e.message?.take(200))
                }
                continue
            }
            handled++
            val file = locate(sourceDir, ref)
            if (file == null) { entries += Entry(r.id, r.title, ref, "missing_file", "not found under $sourceDir"); continue }
            val size = Files.size(file)
            if (size > store.maxBytes) { entries += Entry(r.id, r.title, ref, "too_big", "$size bytes; the limit is ${store.maxBytes}"); continue }
            val head = Files.newInputStream(file).use { it.readNBytes(12) }
            if (ImageStore.sniff(head) == null) { entries += Entry(r.id, r.title, ref, "not_image", "not a JPEG, PNG or WebP"); continue }
            if (!apply) { entries += Entry(r.id, r.title, ref, "would_store", sha256 = null); continue }
            try {
                val sha = keep(store, Files.readAllBytes(file))
                changes += Change.SetRecipeImage(r.id, sha)
                entries += Entry(r.id, r.title, ref, "stored", sha256 = sha)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                entries += Entry(r.id, r.title, ref, "failed", e.message?.take(200))
            }
        }
        val reported = entries.map { it.recipeId }.toSet()
        return Report(!apply, withRef.size, withRef.size - todo.size, entries, todo.count { it.id !in reported }, changes)
    }

    private class NotAnImage(message: String) : RuntimeException(message)

    private fun keep(store: ImageStore, bytes: ByteArray): String {
        if (ImageStore.sniff(bytes) == null) throw NotAnImage("the reference did not return a JPEG, PNG or WebP image")
        return store.put(ImageStore.sha256(bytes), null, bytes).sha256
    }
}
