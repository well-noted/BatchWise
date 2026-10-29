package io.github.wellnoted.batchwise.server.foods

import io.github.wellnoted.batchwise.core.inventory.BarcodeProduct
import io.github.wellnoted.batchwise.core.inventory.Gtin
import io.github.wellnoted.batchwise.core.inventory.OpenFoodFacts
import io.github.wellnoted.batchwise.core.inventory.UpcItemDb
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import java.util.concurrent.ConcurrentHashMap

/** Finds a product by its barcode. Null when nobody knows it. */
fun interface ProductLookup {
    suspend fun lookup(barcode: String): BarcodeProduct?
}

class LookupFailedException(message: String) : RuntimeException(message)

/**
 * Barcode lookups against Open Food Facts (free, no key). Answers are kept
 * for the life of the server, so scanning the same can twice asks once.
 * Only the barcode is sent.
 */
class OpenFoodFactsLookup(
    private val urlFor: (String) -> String = OpenFoodFacts::url,
    private val maxCached: Int = 2000,
) : ProductLookup, AutoCloseable {
    private val client = HttpClient(CIO) {
        expectSuccess = false
        install(HttpTimeout) { requestTimeoutMillis = 10_000; connectTimeoutMillis = 5_000 }
    }
    private val cache = ConcurrentHashMap<String, Result<BarcodeProduct?>>()

    override suspend fun lookup(barcode: String): BarcodeProduct? {
        require(OpenFoodFacts.isBarcode(barcode)) { "a barcode is 8 to 14 digits" }
        cache[barcode]?.let { return it.getOrThrow() }
        val response = client.get(urlFor(barcode)) {
            // Open Food Facts asks apps to name themselves.
            header(HttpHeaders.UserAgent, "BatchWise/0.1 (self-hosted meal planner; https://github.com/well-noted/BatchWise)")
            header(HttpHeaders.Accept, "application/json")
        }
        val product = when {
            response.status == HttpStatusCode.NotFound -> null
            response.status.isSuccess() -> OpenFoodFacts.parse(response.bodyAsText())
            else -> throw LookupFailedException("Open Food Facts answered ${response.status.value}; try again later or add the item by name")
        }
        if (cache.size >= maxCached) cache.clear()
        cache[barcode] = Result.success(product)
        return product
    }

    override fun close() = client.close()
}

/**
 * Barcode lookups against UPCitemdb's keyless trial endpoint. Rate limited
 * (a few dozen a day per address), so it's the fallback after Open Food Facts.
 * Only the barcode is sent.
 */
class UpcItemDbLookup(
    private val urlFor: (String) -> String = UpcItemDb::url,
    private val maxCached: Int = 2000,
) : ProductLookup, AutoCloseable {
    private val client = HttpClient(CIO) {
        expectSuccess = false
        install(HttpTimeout) { requestTimeoutMillis = 10_000; connectTimeoutMillis = 5_000 }
    }
    private val cache = ConcurrentHashMap<String, BarcodeProduct?>()

    override suspend fun lookup(barcode: String): BarcodeProduct? {
        require(OpenFoodFacts.isBarcode(barcode)) { "a barcode is 8 to 14 digits" }
        if (cache.containsKey(barcode)) return cache[barcode]
        val response = client.get(urlFor(barcode)) {
            header(HttpHeaders.UserAgent, "BatchWise/0.1 (self-hosted meal planner; https://github.com/well-noted/BatchWise)")
            header(HttpHeaders.Accept, "application/json")
        }
        val product = when {
            response.status == HttpStatusCode.NotFound -> null
            response.status == HttpStatusCode.TooManyRequests -> throw LookupFailedException("UPCitemdb's daily limit is used up")
            response.status.isSuccess() -> UpcItemDb.parse(response.bodyAsText())
            else -> throw LookupFailedException("UPCitemdb answered ${response.status.value}")
        }
        if (cache.size >= maxCached) cache.clear()
        cache[barcode] = product
        return product
    }

    override fun close() = client.close()
}

/**
 * Asks each source in turn, trying every form of the code ([Gtin.candidates]:
 * UPC-A or EAN-13, and a case's single unit). The first product with a size
 * wins; one without a size is kept and topped up from the next source, so a
 * nameless or sizeless Open Food Facts record doesn't hide a better one. Only
 * when every source fails (and none found anything) is that an error: a source
 * that's down shouldn't stop the others from answering.
 */
class ChainedLookup(private val sources: List<ProductLookup>) : ProductLookup, AutoCloseable {
    override suspend fun lookup(barcode: String): BarcodeProduct? {
        var best: BarcodeProduct? = null
        var failure: LookupFailedException? = null
        for (source in sources) {
            for (code in Gtin.candidates(barcode)) {
                val found = try {
                    source.lookup(code)
                } catch (e: LookupFailedException) {
                    failure = e
                    break
                }
                if (found != null) {
                    best = best?.filledFrom(found) ?: found
                    if (best.unitSize != null) return best
                    break
                }
            }
        }
        return best ?: failure?.let { throw it }
    }

    override fun close() = sources.forEach { (it as? AutoCloseable)?.close() }
}
