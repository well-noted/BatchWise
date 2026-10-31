package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.cart.CartLine
import io.github.wellnoted.batchwise.core.cart.CartPush
import io.github.wellnoted.batchwise.core.cart.CartPushes
import io.github.wellnoted.batchwise.core.cart.CartRouting
import io.github.wellnoted.batchwise.core.cart.KrogerCart
import io.github.wellnoted.batchwise.core.cart.KrogerLocation
import io.github.wellnoted.batchwise.core.cart.merged
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder
import java.time.Instant

/** What the server says about Kroger (GET /api/kroger/status). */
@Serializable
data class KrogerStatusView(
    val configured: Boolean = false,
    val connected: Boolean = false,
    val locationId: String? = null,
    val locationName: String? = null,
    val message: String? = null,
)

/** How a Kroger cart send ended. */
enum class KrogerSendStatus { ADDED, NOTHING_NEW, NOT_CONNECTED, ERROR }

class KrogerSendResult(
    val status: KrogerSendStatus,
    /** What was (or would have been) added. */
    val lines: List<CartLine> = emptyList(),
    val unmapped: List<String> = emptyList(),
    val alreadyOver: List<CartLine> = emptyList(),
    val notes: List<String> = emptyList(),
)

/**
 * Turning stores on and off in Settings > Stores. A store is on when the household
 * lists it with a cart provider ([CartRouting]); that listing is what routes its
 * shopping-list group to a cart. Changes are synced, undoable store edits.
 */
object StoreSwitches {
    fun isOn(h: Household, id: String) = h.stores.any { it.id == id && it.cartProviderId != null }

    /** At least one cart store stays on, so the list always has somewhere to send items. */
    fun canTurnOff(h: Household, id: String) = isOn(h, id) && h.stores.count { it.cartProviderId != null } > 1

    /**
     * Turns [id] (walmart or kroger) on or off. Returns the change id for undo, or null when
     * nothing changed (already so, or it is the last cart store). Turning off the store that
     * is the default for unrouted foods hands the default to a store that stays on.
     */
    fun set(store: Store, id: String, on: Boolean): Long? {
        val h = store.household() ?: Household()
        val wanted = listOf(CartRouting.WALMART, CartRouting.KROGER).firstOrNull { it.id == id } ?: return null
        if (on) {
            if (isOn(h, id)) return null
            // Keep a name the household already gave an unconnected store with this id.
            val listed = h.stores.firstOrNull { it.id == id }
            return store.commit("Turn on ${wanted.name}", listOf(Change.UpsertStore((listed ?: wanted).copy(cartProviderId = wanted.cartProviderId))))
        }
        if (!canTurnOff(h, id)) return null
        val remaining = h.stores.firstOrNull { it.id != id && it.cartProviderId != null }
        val changes = buildList<Change> {
            add(Change.DeleteStore(id))
            if (h.routing.defaultStoreId == id && remaining != null) add(Change.SetDefaultStore(remaining.id))
        }
        return store.commit("Turn off ${wanted.name}", changes)
    }
}

/**
 * The phone's side of the Kroger cart. The phone works out the lines itself (package counts
 * and what was already sent, exactly as for Walmart) and the server, which holds the Kroger
 * sign-in, adds them to the shopper's cart.
 */
class KrogerClient(private val transport: SyncTransport) {
    fun status(): KrogerStatusView = AppJson.decodeFromString(KrogerStatusView.serializer(), transport.get("/kroger/status"))

    fun locations(zip: String): List<KrogerLocation> =
        AppJson.decodeFromString(ListSerializer(KrogerLocation.serializer()), transport.get("/kroger/locations?zip=" + URLEncoder.encode(zip.trim(), "UTF-8")))

    fun pickLocation(l: KrogerLocation): KrogerStatusView =
        AppJson.decodeFromString(
            KrogerStatusView.serializer(),
            transport.post("/kroger/location", AppJson.encodeToString(JsonObject.serializer(), buildJsonObject {
                put("locationId", JsonPrimitive(l.locationId)); put("name", JsonPrimitive(l.name))
            })),
        )

    /** The Kroger sign-in page to open in a browser. */
    fun authorizeUrl(): String = AppJson.parseToJsonElement(transport.post("/kroger/authorize", "{}")).jsonObject["url"]!!.jsonPrimitive.content

    fun disconnect(): KrogerStatusView = AppJson.decodeFromString(KrogerStatusView.serializer(), transport.post("/kroger/disconnect", "{}"))

    /**
     * Sends the Kroger part of [items] for the list [listKey]. [previous] is what an earlier send of the same
     * list added; [remember] records a successful send. A shopper who hasn't connected Kroger gets
     * [KrogerSendStatus.NOT_CONNECTED] and nothing is recorded.
     */
    fun send(items: List<ListItem>, listKey: String, previous: CartPush?, remember: (CartPush) -> Unit, now: () -> String = { Instant.now().toString() }): KrogerSendResult {
        val provider = KrogerCart()
        val (wanted, unmapped) = provider.linesFor(items.filter { !it.pantryCheck })
        val (toSend, alreadyOver) = CartPushes.delta(wanted, previous)
        val lines = toSend.merged()
        val over = if (alreadyOver.isEmpty()) emptyList() else alreadyOver
        if (lines.isEmpty()) {
            return KrogerSendResult(
                KrogerSendStatus.NOTHING_NEW, unmapped = unmapped, alreadyOver = over,
                notes = listOf("Nothing new to add. Items need a mapped Kroger product, and items already sent aren't sent again."),
            )
        }
        val body = AppJson.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("lines", buildJsonArray {
                    lines.forEach { l ->
                        add(buildJsonObject {
                            put("sku", JsonPrimitive(l.sku))
                            put("quantity", JsonPrimitive(l.quantity))
                            put("name", JsonPrimitive(l.name))
                        })
                    }
                })
            },
        )
        return try {
            transport.post("/kroger/cart", body)
            remember((previous ?: CartPush(provider.id, listKey, now(), emptyMap())).plus(lines, now()))
            KrogerSendResult(KrogerSendStatus.ADDED, lines, unmapped, over, listOf(ADDITIVE_NOTE))
        } catch (e: SyncHttpException) {
            when (e.code) {
                409 -> KrogerSendResult(KrogerSendStatus.NOT_CONNECTED, lines, unmapped, over, listOf("Connect your Kroger account to add items to your cart."))
                else -> KrogerSendResult(KrogerSendStatus.ERROR, lines, unmapped, over, listOf(e.message.orEmpty().take(300)))
            }
        } catch (e: java.io.IOException) {
            KrogerSendResult(KrogerSendStatus.ERROR, lines, unmapped, over, listOf("Couldn't reach the server: ${e.message ?: e}"))
        }
    }

    companion object {
        const val ADDITIVE_NOTE = "Kroger adds to what's already in your cart. Sending the same list again only adds what's new."

        /** A client for the server this phone is connected to, or null when none is. */
        fun configured(store: Store): KrogerClient? {
            val url = store.meta(SyncClient.META_URL)?.takeIf { it.isNotBlank() } ?: return null
            val token = store.meta(SyncClient.META_TOKEN)?.takeIf { it.isNotBlank() } ?: return null
            return KrogerClient(HttpTransport(url, token))
        }
    }
}
