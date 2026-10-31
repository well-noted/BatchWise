package io.github.wellnoted.batchwise.server.prices

import io.github.wellnoted.batchwise.core.cart.PriceProvider
import io.github.wellnoted.batchwise.core.cart.ProductQuote
import io.github.wellnoted.batchwise.core.cart.WalmartIoAuth
import io.github.wellnoted.batchwise.core.cart.WalmartIoItems
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Clock
import java.util.Base64

class PriceProviderException(message: String, val status: Int? = null) : RuntimeException(message)

/**
 * Product search and prices from the Walmart.io affiliate API, signed with the
 * household's own RSA key. The key never leaves this class and is never logged.
 */
class WalmartIoProvider(
    private val consumerId: String,
    private val keyVersion: String,
    private val privateKey: PrivateKey,
    private val publisherId: String? = null,
    private val baseUrl: String = WalmartIoItems.API_BASE,
    private val client: HttpClient = defaultClient(),
    private val clock: Clock = Clock.systemUTC(),
) : PriceProvider, AutoCloseable {
    override val id = "walmart"

    override suspend fun search(query: String, limit: Int): List<ProductQuote> {
        require(query.isNotBlank()) { "query is empty" }
        return get(WalmartIoItems.SEARCH_PATH) {
            parameter("query", query)
            parameter("numItems", limit.coerceIn(1, 25))
            parameter("format", "json")
        }
    }

    override suspend fun quotes(skus: List<String>): List<ProductQuote> =
        skus.distinct().chunked(WalmartIoItems.MAX_IDS_PER_CALL).flatMap { chunk ->
            get(WalmartIoItems.ITEMS_PATH) {
                parameter("ids", chunk.joinToString(","))
                parameter("format", "json")
            }
        }

    private suspend fun get(path: String, params: io.ktor.client.request.HttpRequestBuilder.() -> Unit): List<ProductQuote> {
        val headers = WalmartIoAuth.headers(consumerId, keyVersion, clock.millis(), ::sign)
        val response = client.get(baseUrl.trimEnd('/') + path) {
            headers.forEach { (k, v) -> header(k, v) }
            publisherId?.let { parameter("publisherId", it) }
            params()
        }
        val body = response.bodyAsText()
        if (!response.status.isSuccess()) {
            // Walmart's error bodies are short JSON messages without secrets. Cap them anyway.
            throw PriceProviderException("Walmart.io returned HTTP ${response.status.value}: ${body.take(300)}")
        }
        return WalmartIoItems.parse(body)
    }

    private fun sign(data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withRSA").run { initSign(privateKey); update(data); sign() }

    override fun close() = client.close()

    override fun toString() = "WalmartIoProvider(consumerId=$consumerId, keyVersion=$keyVersion)" // never the key

    companion object {
        fun defaultClient() = HttpClient(CIO) {
            expectSuccess = false
            install(HttpTimeout) { requestTimeoutMillis = 15_000; connectTimeoutMillis = 10_000 }
        }

        /**
         * Reads an unencrypted RSA private key in PEM form: PKCS#8
         * (`BEGIN PRIVATE KEY`, what OpenSSL 3 writes) or PKCS#1
         * (`BEGIN RSA PRIVATE KEY`, older `openssl genrsa`).
         */
        fun loadKey(path: Path): PrivateKey = parsePem(Files.readString(path))

        fun parsePem(pem: String): PrivateKey {
            if ("ENCRYPTED" in pem) throw IllegalArgumentException("the Walmart key is passphrase-protected; export it without a passphrase for the server")
            val pkcs1 = "BEGIN RSA PRIVATE KEY" in pem
            val b64 = pem.lineSequence().filterNot { it.startsWith("-----") }.joinToString("").trim()
            require(b64.isNotEmpty()) { "no key found in the PEM file" }
            val der = Base64.getMimeDecoder().decode(b64)
            val pkcs8 = if (pkcs1) wrapPkcs1(der) else der
            return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
        }

        /** PKCS#8 PrivateKeyInfo around a PKCS#1 RSAPrivateKey: version 0, rsaEncryption, OCTET STRING. */
        private fun wrapPkcs1(pkcs1: ByteArray): ByteArray {
            val version = byteArrayOf(0x02, 0x01, 0x00)
            val algorithm = byteArrayOf(0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00)
            val octets = byteArrayOf(0x04) + derLength(pkcs1.size) + pkcs1
            val body = version + algorithm + octets
            return byteArrayOf(0x30) + derLength(body.size) + body
        }

        private fun derLength(n: Int): ByteArray = when {
            n < 0x80 -> byteArrayOf(n.toByte())
            n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
            n < 0x10000 -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
            else -> byteArrayOf(0x83.toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
        }
    }
}
