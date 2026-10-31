package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.shopping.Store
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.roundToLong

/** A Kroger-family store a household can pick (from `/v1/locations`). */
@Serializable
data class KrogerLocation(
    val locationId: String,
    val name: String,
    /** KROGER, RALPHS, FRED_MEYER, … */
    val chain: String? = null,
    /** One line, e.g. "123 Main St, Mesa, AZ 85201". */
    val address: String? = null,
    val zip: String? = null,
)

/** OAuth token fields from the Kroger token endpoint. Never printed: [toString] hides both tokens. */
data class KrogerTokenReply(val accessToken: String, val refreshToken: String?, val expiresInSeconds: Long) {
    override fun toString() = "KrogerTokenReply(expiresInSeconds=$expiresInSeconds)"
}

/**
 * Pure helpers for the Kroger Public API (developer.kroger.com): URLs, request
 * bodies and response parsing. The HTTP and OAuth state live in the server.
 *
 * Written from the public API documentation without a live key, so every
 * response field is optional and unknown fields are ignored. Items marked
 * UNVERIFIED should be confirmed on the first call with real credentials.
 */
object KrogerApi {
    const val API_BASE = "https://api.kroger.com"
    const val TOKEN_PATH = "/v1/connect/oauth2/token"
    const val AUTHORIZE_PATH = "/v1/connect/oauth2/authorize"
    const val PRODUCTS_PATH = "/v1/products"
    const val LOCATIONS_PATH = "/v1/locations"
    const val CART_ADD_PATH = "/v1/cart/add"

    /** Scope for client-credentials calls (products, locations). */
    const val SCOPE_PRODUCTS = "product.compact"

    /** Scope for the signed-in shopper's cart (authorization-code flow). */
    const val SCOPE_CART = "cart.basic:write"

    /** `filter.limit` for products is 1..50 per the docs. */
    const val MAX_PRODUCTS = 50

    /** Items per cart-add request. UNVERIFIED: no documented cap, so we keep requests small. */
    const val MAX_CART_ITEMS = 50

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    private val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

    fun encode(s: String): String = buildString {
        for (b in s.encodeToByteArray()) {
            val c = b.toInt().toChar()
            if (b >= 0 && c in UNRESERVED) append(c)
            else append('%').append("0123456789ABCDEF"[(b.toInt() shr 4) and 0xF]).append("0123456789ABCDEF"[b.toInt() and 0xF])
        }
    }

    /** Where the shopper signs in and approves cart access; Kroger then redirects to [redirectUri] with `code` and [state]. */
    fun authorizeUrl(apiBase: String, clientId: String, redirectUri: String, state: String, scope: String = SCOPE_CART): String =
        apiBase.trimEnd('/') + AUTHORIZE_PATH + "?scope=" + encode(scope) + "&response_type=code&client_id=" + encode(clientId) +
            "&redirect_uri=" + encode(redirectUri) + "&state=" + encode(state)

    /** The body of `PUT /v1/cart/add`: `{"items":[{"upc":…,"quantity":…}]}`. */
    fun cartBody(lines: List<CartLine>): String = buildJsonObject {
        put("items", buildJsonArray {
            lines.forEach { l -> add(buildJsonObject { put("upc", l.sku); put("quantity", l.quantity) }) }
        })
    }.toString()

    /**
     * The 13-digit UPC Kroger's cart wants, from a UPC, a product id or a kroger.com product link
     * (`.../p/kroger-milk/0001111041700`). Shorter codes are zero-padded, as Kroger writes them.
     */
    fun upcFrom(input: String): String? {
        val digits = Regex("""\d{8,14}""").findAll(input).lastOrNull()?.value ?: return null
        return when {
            digits.length <= 13 -> digits.padStart(13, '0')
            digits.startsWith("0") -> digits.drop(1)
            else -> null
        }
    }

    fun parseToken(body: String): KrogerTokenReply {
        val o = json.parseToJsonElement(body).jsonObject
        val access = o["access_token"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("the Kroger token reply has no access_token")
        return KrogerTokenReply(access, o["refresh_token"]?.jsonPrimitive?.content, o["expires_in"]?.jsonPrimitive?.content?.toLongOrNull() ?: 1800)
    }

    private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
    private fun JsonElement?.arr(): JsonArray? = this as? JsonArray
    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content?.trim()?.ifEmpty { null }
    private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.doubleOrNull
    private fun JsonElement?.flag(): Boolean? = (this as? JsonPrimitive)?.content?.toBooleanStrictOrNull()

    /**
     * Products from `/v1/products`. The cart needs the UPC, so [ProductQuote.sku]
     * is the 13-digit `upc` (falling back to `productId`). Price and stock only
     * come back when the request had a `filter.locationId`; without one they are
     * null. A promo price (when above zero) wins over the regular price.
     * "soldBy": "WEIGHT" items are priced per pound at the shelf (UNVERIFIED), so
     * they get no package size from the price alone.
     */
    fun parseProducts(body: String, storeId: String = "kroger"): List<ProductQuote> {
        val data = json.parseToJsonElement(body).obj()?.get("data").arr() ?: return emptyList()
        return data.mapNotNull { el ->
            val p = el.obj() ?: return@mapNotNull null
            val sku = p["upc"].text() ?: p["productId"].text() ?: return@mapNotNull null
            val title = clean(p["description"].text() ?: return@mapNotNull null)
            val item = p["items"].arr()?.firstNotNullOfOrNull { it.obj() }
            val price = item?.get("price").obj()
            val dollars = price?.get("promo").num()?.takeIf { it > 0 } ?: price?.get("regular").num()?.takeIf { it > 0 }
            val cents = dollars?.let { (it * 100).roundToLong() }
            val size = item?.get("size").text()
            val soldByWeight = item?.get("soldBy").text().equals("WEIGHT", ignoreCase = true)
            val pkg = if (soldByWeight) null else PackageSize.parse(size) ?: PackageSize.parse(title)
            val unit = if (cents != null && pkg != null) UnitPrice.of(cents, pkg) else null
            val stock = item?.get("inventory").obj()?.get("stockLevel").text()?.uppercase()
            val fulfillment = item?.get("fulfillment").obj()
            val available = when {
                stock != null -> !stock.contains("OUT")
                fulfillment != null -> listOf("curbside", "delivery", "inStore", "shipToHome").any { fulfillment[it].flag() == true }
                else -> null
            }
            val brand = p["brand"].text()?.let(::clean)
            val image = productImage(p["images"].arr())
            ProductQuote(
                sku = sku, name = title, priceCents = cents, available = available,
                url = null, brand = brand, packageQuantity = pkg, unitPriceCents = unit?.first, unitPriceUnit = unit?.second,
                storeBrand = StoreBrands.isStoreBrand(storeId, brand, title), imageUrl = image,
            )
        }
    }

    /** The featured front picture, medium size when there is one, else any front picture. Only https links. */
    private fun productImage(images: JsonArray?): String? {
        val objs = images?.mapNotNull { it.obj() }.orEmpty()
        val pick = objs.firstOrNull { it["perspective"].text() == "front" && it["featured"].flag() == true }
            ?: objs.firstOrNull { it["perspective"].text() == "front" } ?: objs.firstOrNull() ?: return null
        val sizes = pick["sizes"].arr()?.mapNotNull { it.obj() }.orEmpty()
        val url = (sizes.firstOrNull { it["size"].text() == "medium" } ?: sizes.firstOrNull { it["size"].text() == "large" } ?: sizes.firstOrNull())?.get("url").text()
        return url?.takeIf { it.startsWith("https://") }
    }

    fun parseLocations(body: String): List<KrogerLocation> {
        val data = json.parseToJsonElement(body).obj()?.get("data").arr() ?: return emptyList()
        return data.mapNotNull { el ->
            val l = el.obj() ?: return@mapNotNull null
            val id = l["locationId"].text() ?: return@mapNotNull null
            val a = l["address"].obj()
            val zip = a?.get("zipCode").text()
            val line = listOfNotNull(
                a?.get("addressLine1").text(), a?.get("city").text(),
                listOfNotNull(a?.get("state").text(), zip).joinToString(" ").ifEmpty { null },
            ).joinToString(", ").ifEmpty { null }
            KrogerLocation(id, l["name"].text() ?: l["chain"].text() ?: "Kroger", l["chain"].text(), line, zip)
        }
    }

    /** Kroger descriptions carry ® and ™ marks and HTML-ish noise that shouldn't reach a shopping list. */
    private fun clean(s: String) = s.replace("®", "").replace("™", "").replace("&amp;", "&").replace(Regex("\\s+"), " ").trim()
}

/**
 * Kroger has a cart API, not a link scheme, so nothing is opened on the phone:
 * the server adds the lines to the shopper's cart (see [KrogerApi.cartBody]).
 * Line building (package counts, overrides, unmapped products) is shared with Walmart.
 */
class KrogerCart : CartProvider {
    override val id = "kroger"
    override val displayName = "Kroger"

    override fun handoff(lines: List<CartLine>, unmapped: List<String>): CartHandoff =
        CartHandoff.Unsupported("Kroger items are added to your Kroger cart through the server, not by link.")
}

/** The ways a shopping-list store's items reach a cart. */
enum class CartRoute { WALMART_LINKS, KROGER_API }

/**
 * Which stores are on and where each list's cart button goes. A store is "on"
 * when the household lists it (Settings > Stores adds or removes it). The route
 * comes from the listed store's [Store.cartProviderId]; a list for a store that
 * is off, has no cart provider, or is another store (H Mart) has no route.
 */
object CartRouting {
    val WALMART = Store("walmart", "Walmart", cartProviderId = "walmart")
    val KROGER = Store("kroger", "Kroger", cartProviderId = "kroger")

    fun routeFor(storeId: String, stores: List<Store>): CartRoute? = when (stores.firstOrNull { it.id == storeId }?.cartProviderId) {
        "walmart" -> CartRoute.WALMART_LINKS
        "kroger" -> CartRoute.KROGER_API
        else -> null
    }

    fun routeFor(storeId: String, household: Household) = routeFor(storeId, household.stores)

    /** The stores in [items] whose lists have a cart button, in the given order, with where each goes. */
    fun cartStores(items: List<ListItem>, household: Household): List<Pair<Store, CartRoute>> =
        items.filter { !it.pantryCheck }.map { it.storeId }.distinct().mapNotNull { id ->
            val store = household.stores.firstOrNull { it.id == id } ?: return@mapNotNull null
            routeFor(id, household.stores)?.let { store to it }
        }

    fun isOn(household: Household, id: String) = household.stores.any { it.id == id }

    /**
     * The store product search uses when none is named: the household's default
     * store if it has a provider, else the first listed store with one, else Walmart
     * (which is what searching did before Kroger existed).
     */
    fun primarySearchStore(household: Household): String {
        val withProvider = household.stores.filter { it.cartProviderId != null }
        return withProvider.firstOrNull { it.id == household.routing.defaultStoreId }?.id ?: withProvider.firstOrNull()?.id ?: "walmart"
    }
}
