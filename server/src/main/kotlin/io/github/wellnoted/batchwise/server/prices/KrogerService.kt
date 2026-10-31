package io.github.wellnoted.batchwise.server.prices

import io.github.wellnoted.batchwise.core.cart.CartLine
import io.github.wellnoted.batchwise.core.cart.KrogerApi
import io.github.wellnoted.batchwise.core.cart.KrogerLocation
import io.github.wellnoted.batchwise.core.cart.PriceProvider
import io.github.wellnoted.batchwise.core.cart.ProductQuote
import io.github.wellnoted.batchwise.server.KrogerConfig
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.time.Clock
import java.util.Base64

/** The shopper hasn't connected a Kroger account (or the connection was revoked): they need to sign in again. */
class KrogerNotConnectedException(message: String) : RuntimeException(message)

/** What the phone shows in Settings > Stores. */
@Serializable
data class KrogerStatus(
    /** The server has a client id and secret. When false, nothing else works. */
    val configured: Boolean,
    /** A shopper has signed in, so items can be added to their cart. */
    val connected: Boolean = false,
    val locationId: String? = null,
    val locationName: String? = null,
    /** What to do next, in plain words. */
    val message: String? = null,
)

/** Persisted in `<data dir>/kroger.json`. Holds secrets (tokens), so it is never logged or sent anywhere. */
@Serializable
internal data class KrogerState(
    val locationId: String? = null,
    val locationName: String? = null,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    /** Epoch seconds when [accessToken] stops working. */
    val expiresAt: Long = 0,
) {
    override fun toString() = "KrogerState(locationId=$locationId, connected=${refreshToken != null || accessToken != null})"
}

/**
 * Kroger Public API: product search (client credentials), store lookup, and
 * adding to a signed-in shopper's cart (authorization code + refresh).
 *
 * Written against developer.kroger.com's documentation without a live key.
 * Everything here that is marked UNVERIFIED should be checked on the first
 * real call. Tokens and the client secret are never logged or returned; HTTP
 * errors quote at most 300 characters of Kroger's error body.
 */
class KrogerService(
    private val config: KrogerConfig,
    private val stateFile: Path,
    private val client: HttpClient = WalmartIoProvider.defaultClient(),
    private val clock: Clock = Clock.systemUTC(),
) : PriceProvider, AutoCloseable {
    override val id = "kroger"

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private val random = SecureRandom()

    /** Sign-in attempts we started: state → when it expires (epoch seconds). Lost on restart, which just means signing in again. */
    private val pendingStates = HashMap<String, Long>()

    private var appToken: String? = null
    private var appTokenExpires = 0L

    private fun nowSec() = clock.millis() / 1000

    // ---- State file ----

    private fun readState(): KrogerState =
        if (Files.exists(stateFile)) runCatching { json.decodeFromString(KrogerState.serializer(), Files.readString(stateFile)) }.getOrDefault(KrogerState()) else KrogerState()

    private fun writeState(s: KrogerState) {
        Files.createDirectories(stateFile.toAbsolutePath().parent)
        val tmp = stateFile.resolveSibling(stateFile.fileName.toString() + ".tmp")
        Files.writeString(tmp, json.encodeToString(KrogerState.serializer(), s))
        runCatching { tmp.toFile().setReadable(false, false); tmp.toFile().setReadable(true, true); tmp.toFile().setWritable(true, true) }
        Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING)
    }

    fun status(): KrogerStatus {
        val s = readState()
        val connected = s.refreshToken != null || s.accessToken != null
        return KrogerStatus(
            configured = true, connected = connected, locationId = s.locationId, locationName = s.locationName,
            message = when {
                s.locationId == null -> "Pick your Kroger store to see prices."
                !connected -> "Connect your Kroger account to add items to your cart."
                else -> null
            },
        )
    }

    suspend fun setLocation(locationId: String, name: String?): KrogerStatus {
        require(locationId.isNotBlank()) { "locationId is empty" }
        lock.withLock { writeState(readState().copy(locationId = locationId.trim(), locationName = name?.trim()?.ifEmpty { null })) }
        return status()
    }

    suspend fun disconnect(): KrogerStatus {
        lock.withLock { writeState(readState().copy(accessToken = null, refreshToken = null, expiresAt = 0)) }
        return status()
    }

    // ---- Product search and stores (client credentials) ----

    override suspend fun search(query: String, limit: Int): List<ProductQuote> {
        require(query.isNotBlank()) { "query is empty" }
        val location = readState().locationId
        val body = appGet(KrogerApi.PRODUCTS_PATH) {
            parameter("filter.term", query)
            parameter("filter.limit", limit.coerceIn(1, KrogerApi.MAX_PRODUCTS))
            // Without a store, Kroger returns no prices or stock.
            location?.let { parameter("filter.locationId", it) }
        }
        return KrogerApi.parseProducts(body)
    }

    /** UNVERIFIED: `filter.productId` taking a comma-separated list of UPCs, per the products docs. */
    override suspend fun quotes(skus: List<String>): List<ProductQuote> {
        val location = readState().locationId
        return skus.distinct().chunked(20).flatMap { chunk ->
            KrogerApi.parseProducts(appGet(KrogerApi.PRODUCTS_PATH) {
                parameter("filter.productId", chunk.joinToString(","))
                location?.let { parameter("filter.locationId", it) }
            })
        }
    }

    suspend fun locations(zip: String, limit: Int = 10): List<KrogerLocation> {
        require(Regex("""\d{5}""").matches(zip.trim())) { "zip must be five digits" }
        return KrogerApi.parseLocations(appGet(KrogerApi.LOCATIONS_PATH) {
            parameter("filter.zipCode.near", zip.trim())
            parameter("filter.limit", limit.coerceIn(1, 50))
        })
    }

    private suspend fun appGet(path: String, params: HttpRequestBuilder.() -> Unit): String {
        repeat(2) { attempt ->
            val token = appAccessToken(forceNew = attempt == 1)
            val response = client.get(config.apiBase.trimEnd('/') + path) { bearerAuth(token); header("Accept", "application/json"); params() }
            if (response.status == HttpStatusCode.Unauthorized && attempt == 0) return@repeat
            return checked(response, "Kroger")
        }
        throw PriceProviderException("Kroger rejected the server's credentials. Check KROGER_CLIENT_ID and KROGER_CLIENT_SECRET.")
    }

    private suspend fun appAccessToken(forceNew: Boolean): String = lock.withLock {
        val cached = appToken
        if (!forceNew && cached != null && appTokenExpires - 60 > nowSec()) return@withLock cached
        val reply = tokenRequest(Parameters.build { append("grant_type", "client_credentials"); append("scope", KrogerApi.SCOPE_PRODUCTS) })
        appToken = reply.accessToken
        appTokenExpires = nowSec() + reply.expiresInSeconds
        reply.accessToken
    }

    // ---- Shopper sign-in and cart (authorization code) ----

    /** The Kroger page to open in a browser so the shopper can approve cart access. */
    suspend fun authorizeUrl(): String {
        val redirect = config.redirectUri
            ?: throw IllegalArgumentException("KROGER_REDIRECT_URI isn't set on the server (it must match the redirect URI registered with the Kroger app, e.g. https://<server>/api/kroger/callback)")
        val state = ByteArray(24).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        lock.withLock {
            val now = nowSec()
            pendingStates.entries.removeIf { it.value < now }
            pendingStates[state] = now + 600
        }
        return KrogerApi.authorizeUrl(config.apiBase, config.clientId, redirect, state)
    }

    /** Finishes sign-in from Kroger's redirect. Throws [IllegalArgumentException] for an unknown or expired [state]. */
    suspend fun completeAuthorization(code: String, state: String): KrogerStatus {
        val redirect = config.redirectUri ?: throw IllegalArgumentException("KROGER_REDIRECT_URI isn't set on the server")
        lock.withLock {
            val expires = pendingStates.remove(state)
            require(expires != null && expires >= nowSec()) { "This sign-in link expired or wasn't started here. Start again from the app." }
        }
        val reply = lock.withLock {
            tokenRequest(Parameters.build { append("grant_type", "authorization_code"); append("code", code); append("redirect_uri", redirect) })
        }
        lock.withLock { writeState(readState().withTokens(reply)) }
        return status()
    }

    private fun KrogerState.withTokens(t: io.github.wellnoted.batchwise.core.cart.KrogerTokenReply) =
        copy(accessToken = t.accessToken, refreshToken = t.refreshToken ?: refreshToken, expiresAt = nowSec() + t.expiresInSeconds)

    /** A shopper token that works for at least a minute, refreshed when needed. */
    private suspend fun shopperToken(forceRefresh: Boolean): String = lock.withLock {
        val s = readState()
        if (s.accessToken == null && s.refreshToken == null) throw KrogerNotConnectedException("Kroger isn't connected. Connect your Kroger account first.")
        if (!forceRefresh && s.accessToken != null && s.expiresAt - 60 > nowSec()) return@withLock s.accessToken
        val refresh = s.refreshToken ?: run {
            writeState(s.copy(accessToken = null, expiresAt = 0))
            throw KrogerNotConnectedException("Your Kroger sign-in expired. Connect your Kroger account again.")
        }
        val reply = try {
            tokenRequest(Parameters.build { append("grant_type", "refresh_token"); append("refresh_token", refresh) })
        } catch (e: PriceProviderException) {
            if ((e.status ?: 0) in 400..401) {
                writeState(s.copy(accessToken = null, refreshToken = null, expiresAt = 0))
                throw KrogerNotConnectedException("Your Kroger sign-in expired or was revoked. Connect your Kroger account again.")
            }
            throw e
        }
        val next = s.withTokens(reply)
        writeState(next)
        next.accessToken!!
    }

    /**
     * Adds [lines] to the shopper's Kroger cart (`PUT /v1/cart/add`, scope cart.basic:write).
     * Each line's sku must be the product UPC. Kroger answers 204 with no body.
     * The call adds to what is already in the cart, like Walmart's links. The
     * request has no `modality` (PICKUP/DELIVERY): UNVERIFIED whether Kroger
     * requires one; if it does, add it to [KrogerApi.cartBody].
     */
    suspend fun addToCart(lines: List<CartLine>) {
        if (lines.isEmpty()) return
        for (chunk in lines.chunked(KrogerApi.MAX_CART_ITEMS)) {
            var forceRefresh = false
            for (attempt in 0..1) {
                val token = shopperToken(forceRefresh)
                val response = client.put(config.apiBase.trimEnd('/') + KrogerApi.CART_ADD_PATH) {
                    bearerAuth(token)
                    contentType(ContentType.Application.Json)
                    header("Accept", "application/json")
                    setBody(KrogerApi.cartBody(chunk))
                }
                if (response.status == HttpStatusCode.Unauthorized) {
                    if (attempt == 0) { forceRefresh = true; continue }
                    throw KrogerNotConnectedException("Kroger rejected the saved sign-in. Connect your Kroger account again.")
                }
                checked(response, "Kroger cart")
                break
            }
        }
    }

    // ---- HTTP ----

    private suspend fun tokenRequest(form: Parameters): io.github.wellnoted.batchwise.core.cart.KrogerTokenReply {
        val basic = Base64.getEncoder().encodeToString("${config.clientId}:${config.clientSecret}".toByteArray())
        val response = client.submitForm(config.apiBase.trimEnd('/') + KrogerApi.TOKEN_PATH, form) { header("Authorization", "Basic $basic") }
        val body = checked(response, "Kroger sign-in")
        return try {
            KrogerApi.parseToken(body)
        } catch (e: Exception) {
            throw PriceProviderException("Kroger sign-in returned a reply this server couldn't read")
        }
    }

    private suspend fun checked(response: HttpResponse, what: String): String {
        val body = response.bodyAsText()
        if (!response.status.isSuccess()) throw PriceProviderException("$what returned HTTP ${response.status.value}: ${body.take(300)}", response.status.value)
        return body
    }

    override fun close() = client.close()

    override fun toString() = "KrogerService(clientId=${config.clientId})" // never the secret or tokens

    companion object {
        /** `<data dir>/kroger.json`. */
        fun stateFileIn(dataDir: Path): Path = dataDir.resolve("kroger.json")
    }
}
