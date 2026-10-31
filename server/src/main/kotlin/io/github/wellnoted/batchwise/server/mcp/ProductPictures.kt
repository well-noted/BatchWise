package io.github.wellnoted.batchwise.server.mcp

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.InventoryImages
import io.github.wellnoted.batchwise.server.store.ImageStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put

/**
 * Food-level pictures from the product image a retailer gave. The bytes are fetched once into the
 * [ImageStore] (same size and type limits as set_inventory_photo) and attached as `food:<id>`, so every
 * container of that food shows it. A picture a person set, on the food or on the item, is never replaced.
 */
internal object ProductPictures {
    class Outcome(val foodId: String, val status: String, val detail: String? = null, val sha256: String? = null)
    class Result(val changes: List<Change.SetInventoryImage>, val outcomes: List<Outcome>)

    suspend fun fetchInto(url: String, fetcher: PageFetcher, store: ImageStore): String {
        require(url.startsWith("https://")) { "only https image links are fetched" }
        val bytes = fetcher.fetchImage(url, store.maxBytes)
        require(ImageStore.sniff(bytes) != null) { "the link did not return a JPEG, PNG or WebP image" }
        return store.put(ImageStore.sha256(bytes), null, bytes).sha256
    }

    /** Changes for the products that carry an image link, skipping foods that already have a picture. Fetch failures are reported, not thrown. */
    suspend fun forProducts(products: List<Product>, existing: Map<String, String>, fetcher: PageFetcher, store: ImageStore?, apply: Boolean = true): Result {
        val changes = mutableListOf<Change.SetInventoryImage>()
        val outcomes = mutableListOf<Outcome>()
        val done = mutableSetOf<String>()
        for (p in products) {
            val url = p.imageUrl ?: continue
            if (InventoryImages.ofFood(p.foodId) in existing) { outcomes += Outcome(p.foodId, "kept", "the food already has a picture"); continue }
            if (!done.add(p.foodId)) continue
            if (!apply) { outcomes += Outcome(p.foodId, "would_attach", url); continue }
            if (store == null) { outcomes += Outcome(p.foodId, "skipped", "this server has no photo storage"); continue }
            try {
                val sha = fetchInto(url, fetcher, store)
                changes += Change.SetInventoryImage(foodId = p.foodId, sha256 = sha)
                outcomes += Outcome(p.foodId, "attached", sha256 = sha)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                outcomes += Outcome(p.foodId, "failed", e.message?.take(200))
            }
        }
        return Result(changes, outcomes)
    }

    /** Items nothing pictures yet: no item or food picture. Leftover containers show their recipe's photo instead. */
    fun withoutPicture(items: List<InventoryItem>, images: Map<String, String>, recipeImages: Map<String, String>): List<InventoryItem> =
        items.filter { InventoryImages.hashFor(images, it) == null && !(it.recipeId != null && it.recipeId in recipeImages) }

    fun report(outcomes: List<Outcome>): JsonArray = buildJsonArray {
        outcomes.forEach { o ->
            addJsonObject {
                put("foodId", o.foodId); put("status", o.status)
                o.detail?.let { put("detail", it) }
                o.sha256?.let { put("sha256", it) }
            }
        }
    }
}
