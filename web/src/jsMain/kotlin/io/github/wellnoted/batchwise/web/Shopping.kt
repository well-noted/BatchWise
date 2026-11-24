package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.inventory.Purchase
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// ---- What the server sends (server/web/ShoppingListView.kt) ----

@Serializable
data class ListLine(
    val key: String,
    val name: String,
    val need: String? = null,
    val buy: String? = null,
    val sku: String? = null,
    val pantryCheck: Boolean = false,
    val notes: List<String> = emptyList(),
    val extraIds: List<String> = emptyList(),
    val atHome: List<String> = emptyList(),
    val foodId: String? = null,
)

@Serializable
data class HomeCookedLine(val name: String, val text: String)

@Serializable
data class ShoppingList(
    /** Store id → section → lines. */
    val stores: Map<String, Map<String, List<ListLine>>>,
    val coveredByInventory: List<String> = emptyList(),
    val problems: List<String> = emptyList(),
    val onHand: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
    val homeCooked: List<HomeCookedLine> = emptyList(),
)

/** What sending to a store's cart came back with. */
data class CartOutcome(val title: String, val urls: List<String>, val added: List<String>, val unmapped: List<String>, val notes: List<String>, val connectUrl: String? = null)

/** Where check-offs are kept until the household list syncs them (WEB_APP_PLAN.md section 12): this browser only. */
interface CheckStore {
    fun read(key: String): Set<String>
    fun write(key: String, keys: Set<String>)
}

/** `localStorage`, which can be missing or refuse (private windows); then check-offs last until the page closes. */
class LocalCheckStore : CheckStore {
    private val memory = mutableMapOf<String, Set<String>>()
    override fun read(key: String): Set<String> = try {
        kotlinx.browser.window.localStorage.getItem(key)?.split('\n')?.filter { it.isNotEmpty() }?.toSet() ?: memory[key].orEmpty()
    } catch (_: Throwable) {
        memory[key].orEmpty()
    }

    override fun write(key: String, keys: Set<String>) {
        memory[key] = keys
        try {
            if (keys.isEmpty()) kotlinx.browser.window.localStorage.removeItem(key) else kotlinx.browser.window.localStorage.setItem(key, keys.joinToString("\n"))
        } catch (_: Throwable) {
            // Kept in memory only.
        }
    }
}

/**
 * The Shopping screen: the list for a range of days, built by the server from the
 * plan and what's at home, grouped by store and section as on the phone.
 */
class ShoppingModel(private val api: BatchWiseApi, today: String, private val checks: CheckStore = LocalCheckStore(), private val trip: () -> String? = { null }) {
    var from by mutableStateOf(Week.monday(today))
        private set
    var to by mutableStateOf(IsoDates.plusDays(Week.monday(today), 6))
        private set
    var list: ShoppingList? by mutableStateOf(null)
        private set
    var checked: Set<String> by mutableStateOf(emptySet())
        private set
    var error: String? by mutableStateOf(null)
    var note: String? by mutableStateOf(null)
    var busy by mutableStateOf(false)
        private set

    /** The list is a trip's, not the household's: its meals and its own hand-added items, with nothing taken off for what's at home. */
    val onTrip: Boolean get() = trip() != null

    private val checkKey get() = "bw-checked:$from:$to${trip()?.let { ":$it" } ?: ""}"

    /** Every line, store and section included, in the list's order. */
    val lines: List<Triple<String, String, ListLine>>
        get() = list?.stores.orEmpty().flatMap { (store, sections) -> sections.flatMap { (section, ls) -> ls.map { Triple(store, section, it) } } }

    suspend fun load() {
        checked = checks.read(checkKey)
        guard { list = api.shoppingList(from, to, trip()) }
    }

    suspend fun range(newFrom: String, newTo: String) {
        require(newFrom <= newTo) { "from is after to" }
        from = newFrom
        to = newTo
        load()
    }

    suspend fun shiftWeeks(n: Int) = range(IsoDates.plusDays(from, 7 * n), IsoDates.plusDays(to, 7 * n))

    fun toggle(key: String) {
        checked = if (key in checked) checked - key else checked + key
        checks.write(checkKey, checked)
    }

    fun clearChecks() {
        checked = emptySet()
        checks.write(checkKey, checked)
    }

    private suspend fun guard(block: suspend () -> Unit): Boolean = try {
        block()
        error = null
        true
    } catch (e: ApiException) {
        if (e.status == 401) throw e
        error = e.message
        false
    } catch (e: CancellationException) {
        throw e
    }

    private suspend fun act(done: String, block: suspend () -> Unit): Boolean {
        busy = true
        val ok = guard(block)
        busy = false
        if (ok) {
            note = done
            guard { list = api.shoppingList(from, to, trip()) }
        }
        return ok
    }

    /** Something to buy that no recipe asks for ("paper towels"). */
    suspend fun addExtra(name: String, note: String?) = act("Added $name") {
        // On a trip the item goes on the trip's own list, which the household's never shows.
        api.post("/api/lists/extras" + (trip()?.let { "?trip=${BatchWiseApi.enc(it)}" } ?: ""), buildJsonObject { put("id", ""); put("name", name.trim()); note?.trim()?.takeIf { it.isNotEmpty() }?.let { put("note", it) } }.let { "[$it]" })
    }

    suspend fun removeExtras(line: ListLine) = act("Removed ${line.name}") { line.extraIds.forEach { api.delete("/api/lists/extras/${BatchWiseApi.enc(it)}") } }

    /** Buy [line] at another store, or ([storeId] "home") keep it as something always at home. Null is the default store. */
    suspend fun route(line: ListLine, storeId: String?, label: String) = act(if (storeId == "home") "${line.name}: have at home" else "${line.name}: buy at $label") {
        api.tool("route_food", buildJsonObject { put("food_id", line.foodId!!); storeId?.let { put("store_id", it) } })
    }

    /** The checked lines go into the kitchen in one change, then off the list's check-offs. */
    suspend fun putAwayChecked(): Boolean {
        val chosen = lines.map { it.third }.filter { it.key in checked }
        if (chosen.isEmpty()) return false
        val ok = act("Put away ${chosen.size} thing${if (chosen.size == 1) "" else "s"}") {
            api.purchases(chosen.map { Purchase(it.name, foodId = it.foodId) })
        }
        if (ok) clearChecks()
        return ok
    }

    /** The list as plain text, to paste into a message. */
    fun asText(storeNames: Map<String, String>): String = list?.stores.orEmpty().entries.joinToString("\n\n") { (store, sections) ->
        (storeNames[store] ?: store) + "\n" + sections.entries.joinToString("\n") { (section, ls) ->
            "  $section\n" + ls.joinToString("\n") { l -> "  - " + l.name + ((l.buy ?: l.need)?.let { ": $it" } ?: "") + if (l.key in checked) " ✓" else "" }
        }
    }

    /** Walmart: links that put the list in your Walmart cart. Only what wasn't sent for these days already. */
    suspend fun walmart(): CartOutcome? {
        var out: CartOutcome? = null
        busy = true
        guard {
            val r = api.tool("walmart_cart_links", cartArgs()).jsonObject
            out = CartOutcome(
                "Walmart cart", r.strings("urls"),
                r["lines"]?.jsonArray?.map { l -> l.jsonObject.let { "${it["quantity"]?.jsonPrimitive?.content} × ${it["name"]?.jsonPrimitive?.content}" } }.orEmpty(),
                r.strings("unmapped"), r.strings("notes"),
            )
        }
        busy = false
        return out
    }

    /** Kroger: added through the server, which holds the Kroger sign-in. */
    suspend fun kroger(): CartOutcome? {
        var out: CartOutcome? = null
        busy = true
        guard {
            val r = api.tool("kroger_cart", cartArgs()).jsonObject
            out = CartOutcome(
                "Kroger cart", emptyList(),
                r["lines"]?.jsonArray?.map { l -> l.jsonObject.let { "${it["quantity"]?.jsonPrimitive?.content} × ${it["name"]?.jsonPrimitive?.content}" } }.orEmpty(),
                r.strings("unmapped"), r.strings("notes"),
                connectUrl = (r["authorize_url"] ?: r["authorizeUrl"])?.jsonPrimitive?.content,
            )
        }
        busy = false
        return out
    }

    /** The dates and, on a trip, the trip: its list and its cart record are its own. */
    private fun cartArgs() = buildJsonObject { put("from", from); put("to", to); trip()?.let { put("trip", it) } }

    private fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
}

internal fun storeLabel(stores: Map<String, String>, id: String) = stores[id] ?: if (id == "home") "At home" else id.replaceFirstChar { it.uppercase() }
