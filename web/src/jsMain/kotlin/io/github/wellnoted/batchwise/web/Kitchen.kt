package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

// ---- What the server sends (server/Inventory.kt itemJson, Areas.kt, core Cookability and Processes) ----

@Serializable
data class AreaView(val id: String, val name: String, val type: String, val items: Int)

@Serializable
data class AreaRef(val id: String, val name: String)

/** An inventory item with its use-by estimate, as `GET /api/inventory/view` gives it. */
@Serializable
data class KitchenItem(
    val id: String,
    val name: String,
    val quantity: Quantity? = null,
    val location: StorageLocation = StorageLocation.PANTRY,
    val areaId: String? = null,
    val area: AreaRef? = null,
    val level: StockLevel = StockLevel.IN_STOCK,
    val note: String? = null,
    val recipeId: String? = null,
    val personId: String? = null,
    val useBy: String? = null,
    val daysLeft: Int? = null,
    val estimated: Boolean = false,
    val basis: String = "",
    /** fresh, soon, today or past (the phone colours by it). */
    val freshness: String = "",
    val hint: String? = null,
    val recipeTitle: String? = null,
    val canFreeze: Boolean = false,
    val hasPhoto: Boolean = false,
    val photoUrl: String? = null,
    val categoryLabel: String? = null,
    val categoryEmoji: String? = null,
    val batchLeftPercent: Double? = null,
) {
    /** "2 cans", "500 g", or nothing for an item kept by level only. */
    val countText: String? get() = quantity?.let { AmountFormat.format(it) }

    /** "3 days left", "Use today", "2 days past". */
    val useByText: String? get() = daysLeft?.let { d ->
        when {
            d < 0 -> "${-d} day${if (d == -1) "" else "s"} past"
            d == 0 -> "Use today"
            d == 1 -> "Use tomorrow"
            else -> "$d days left"
        }
    }
}

@Serializable
data class MissingLine(val name: String, val foodId: String? = null)

@Serializable
data class UsesItem(val itemId: String, val name: String, val daysLeft: Int? = null)

@Serializable
data class CookableView(
    val recipeId: String,
    val title: String,
    val readiness: String,
    val missing: List<MissingLine> = emptyList(),
    val uses: List<UsesItem> = emptyList(),
    val soonestDaysLeft: Int? = null,
    val check: List<String> = emptyList(),
)

@Serializable
data class ProcessView(
    val itemId: String,
    val name: String,
    val kind: String,
    val stage: String,
    val stageIndex: Int,
    val stages: Int,
    val day: Int,
    val minDays: Int,
    val maxDays: Int? = null,
    val overdueDays: Int? = null,
    val readyToMoveOn: Boolean = false,
    val pastLongest: Boolean = false,
    val nextStage: String? = null,
)

/** Which part of the Kitchen screen is showing. */
enum class KitchenView(val label: String) { ITEMS("Kitchen"), SOON("Use soon"), COOK("What can I cook"), BATCHES("Batches") }

/**
 * The Kitchen screen's data and actions. Each change is the server's own
 * targeted edit (adjust a count, set a level, move, set a use-by), so two
 * devices changing the same item both count, as on the phone.
 */
class KitchenModel(private val api: BatchWiseApi) {
    var view by mutableStateOf(KitchenView.ITEMS)
    /** The area shown; null is everything. */
    var area: String? by mutableStateOf(null)
    var areas: List<AreaView> by mutableStateOf(emptyList())
        private set
    var items: List<KitchenItem>? by mutableStateOf(null)
        private set
    var cookable: List<CookableView>? by mutableStateOf(null)
        private set
    var processes: List<ProcessView>? by mutableStateOf(null)
        private set
    var filter by mutableStateOf("")
    var error: String? by mutableStateOf(null)
    var note: String? by mutableStateOf(null)
    var busy by mutableStateOf(false)
        private set

    /** The items on screen: the chosen area (or all), matching the filter, out-of-stock ones last. */
    val shown: List<KitchenItem>
        get() = items.orEmpty()
            .filter { area == null || it.areaId == area }
            .filter { filter.isBlank() || it.name.contains(filter.trim(), ignoreCase = true) }
            .sortedWith(compareBy<KitchenItem> { it.level == StockLevel.OUT }.thenBy(nullsLast()) { it.daysLeft }.thenBy { it.name.lowercase() })

    suspend fun load() {
        guard {
            areas = api.areas()
            when (view) {
                KitchenView.ITEMS -> items = api.inventory(within = null)
                KitchenView.SOON -> items = api.inventory(within = 5)
                KitchenView.COOK -> cookable = api.cookable()
                KitchenView.BATCHES -> processes = api.processes()
            }
        }
    }

    suspend fun show(v: KitchenView) {
        view = v
        load()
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
            load()
        }
        return ok
    }

    suspend fun adjust(item: KitchenItem, by: Double) =
        act("${item.name}: ${if (by > 0) "+" else ""}${AmountFormat.number(by, false)}") { api.post("/api/inventory/${BatchWiseApi.enc(item.id)}/adjust", """{"by":$by}""") }

    suspend fun level(item: KitchenItem, level: StockLevel) =
        act("${item.name}: ${levelLabel(level).lowercase()}") { api.post("/api/inventory/${BatchWiseApi.enc(item.id)}/level", """{"level":"${level.name.lowercase()}"}""") }

    /** Moves [item] to another area (its type decides fridge, freezer or pantry), or [count] of it. */
    suspend fun move(item: KitchenItem, areaId: String, count: Double? = null) =
        act("Moved ${item.name}") { api.post("/api/inventory/${BatchWiseApi.enc(item.id)}/move", """{"area":${str(areaId)}${count?.let { ""","count":$it""" } ?: ""}}""") }

    /** The date on the pack; null goes back to an estimate. */
    suspend fun useBy(item: KitchenItem, date: String?) =
        act(if (date == null) "Use-by estimated again" else "Use-by set") { api.post("/api/inventory/${BatchWiseApi.enc(item.id)}/expiry", if (date == null) "{}" else """{"expires":${str(date)}}""") }

    suspend fun remove(item: KitchenItem) = act("Removed ${item.name}") { api.delete("/api/inventory/${BatchWiseApi.enc(item.id)}") }

    suspend fun removePhoto(item: KitchenItem) = act("Photo removed") { api.delete("/api/inventory/${BatchWiseApi.enc(item.id)}/photo") }

    suspend fun photo(upload: suspend () -> Unit) = act("Photo saved") { upload() }

    /** Puts a shop away: one change for the whole trip, as on the phone. */
    suspend fun putAway(purchases: List<Purchase>) = act("Put away ${purchases.size} thing${if (purchases.size == 1) "" else "s"}") { api.purchases(purchases) }

    suspend fun addArea(name: String, type: String) = act("Added $name") { api.post("/api/areas", """{"name":${str(name)},"type":${str(type)}}""") }

    suspend fun process(item: ProcessView, action: String) = act("${item.name}: $action") { api.post("/api/processes/${BatchWiseApi.enc(item.itemId)}/$action", "{}") }

    /** What a typed barcode is, or null (with [error] set) when the lookup failed. */
    suspend fun lookupBarcode(code: String): BarcodeInfo? {
        var found: BarcodeInfo? = null
        guard { found = api.barcode(code) }
        return found
    }

    private fun str(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()

    companion object {
        fun levelLabel(l: StockLevel) = when (l) {
            StockLevel.IN_STOCK -> "In stock"
            StockLevel.OPENED -> "Opened"
            StockLevel.LOW -> "Low"
            StockLevel.OUT -> "Out"
        }
    }
}
