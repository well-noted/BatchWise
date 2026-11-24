package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.Schedule
import io.github.wellnoted.batchwise.core.household.StoreCategoryDef
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.household.WaterSettings
import io.github.wellnoted.batchwise.core.inventory.CategoryList
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.people.Avatars
import io.github.wellnoted.batchwise.core.people.Body
import io.github.wellnoted.batchwise.core.people.Goal
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.planning.BalanceSettings
import io.github.wellnoted.batchwise.core.planning.DayTemplate
import io.github.wellnoted.batchwise.core.shopping.Store
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.TripChanges
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

// ---- What the server sends (server Devices.kt, web/Api.kt ProductQuoteView, BatchWiseService UnmappedFood) ----

@Serializable
data class DeviceInfo(
    val id: String,
    val name: String,
    val admin: Boolean,
    val createdAt: String,
    val personId: String? = null,
    val browser: Boolean = false,
)

@Serializable
data class PhonePairing(val code: String, val uri: String, val serverUrl: String, val expiresAt: String, val qrSvg: String? = null, val personId: String? = null)

@Serializable
data class ProductQuote(
    val sku: String,
    val name: String,
    val brand: String? = null,
    val priceCents: Long? = null,
    val unitPriceCents: Double? = null,
    val unitPriceUnit: String? = null,
    val packageAmount: Double? = null,
    val packageUnit: String? = null,
    val available: Boolean? = null,
    val url: String? = null,
)

@Serializable
data class UnmappedFood(val foodId: String, val name: String, val storeId: String, val recipes: Int, val plannedRecipes: Int = 0)

/** Which part of Settings is showing; the second part of the address. */
enum class SettingsTab(val path: String, val label: String) {
    PEOPLE("people", "People"),
    HOUSEHOLD("household", "Household"),
    STORES("stores", "Stores and categories"),
    PRODUCTS("products", "Products"),
    DEVICES("devices", "Devices"),
    ;

    companion object {
        fun of(path: String?) = entries.firstOrNull { it.path == path } ?: PEOPLE
    }
}

/**
 * One person's settings being edited, as the phone's person screen has them:
 * calories (typed, or worked out from the body), macro profile, plan type,
 * allergies and diets, calorie balancing and water, and avatar.
 */
data class PersonDraft(
    val id: String?,
    val name: String = "",
    val kind: PersonKind = PersonKind.MEMBER,
    val kcal: String = "2000",
    val body: Body? = null,
    val goal: Goal = Goal.MAINTAIN,
    val profileId: String = MacroProfile.BALANCED.id,
    val templateId: String = DayTemplate.STANDARD.id,
    val restrictions: List<Restriction> = emptyList(),
    val child: Boolean = false,
    val balancing: BalanceSettings = BalanceSettings(),
    val water: WaterSettings = WaterSettings(),
    /** Their picked emoji; null shows their default ([shownAvatar]). */
    val avatar: String? = null,
    /**
     * The trip a new person joins as a guest. Only used when adding; someone already saved keeps the trip
     * they're on, so saving a stale form never switches their travel mode back.
     */
    val tripId: String? = null,
) {
    val valid: Boolean get() = name.isNotBlank() && (kcal.toDoubleOrNull() ?: 0.0) > 0

    fun has(rule: DietRule) = restrictions.any { it.rule.id == rule.id }

    fun toggle(rule: DietRule, severity: Severity) =
        copy(restrictions = if (has(rule)) restrictions.filterNot { it.rule.id == rule.id } else restrictions + Restriction(rule, severity))

    /**
     * The emoji they're shown as: their pick, else their default, or for someone new
     * the first choice nobody in [h] has, as the phone picks.
     */
    fun shownAvatar(h: Household): String = avatar
        ?: id?.let { Avatars.default(h, it) }
        ?: Avatars.CHOICES.first { e -> h.people.none { Avatars.of(h, it.id) == e } }

    /** The changes that save it: the person, and their plan type when it changed. */
    fun changes(h: Household): List<Change> {
        val existing = id?.let(h::person)
        val personId = existing?.id ?: newPersonId(name.trim(), h)
        val profile = MacroProfile.PRESETS.firstOrNull { it.id == profileId } ?: existing?.macroProfile ?: MacroProfile.BALANCED
        val person = (existing ?: Person(personId, name.trim(), kind, kcalOverride = kcal.toDouble())).copy(
            name = name.trim(), kind = kind, kcalOverride = kcal.toDouble(), body = body, goal = goal, macroProfile = profile,
            restrictions = restrictions, child = child, balancing = balancing.normalized(), water = water.normalized(),
            avatar = if (existing == null) shownAvatar(h) else avatar,
            // Saving the form never flips travel mode (the record's own value, not the form's), unless it turns a member into a guest or back:
            // then they leave the trip they were on, since members and guests join trips differently.
            tripId = if (existing == null) tripId else if ((existing.kind == PersonKind.MEMBER) != (kind == PersonKind.MEMBER)) null else existing.tripId,
        )
        val schedule = (h.schedules[personId] ?: Schedule()).copy(defaultTemplateId = templateId)
        return listOfNotNull(
            Change.UpsertPerson(person).takeIf { person != existing },
            Change.SetSchedule(personId, schedule).takeIf { kind == PersonKind.MEMBER && schedule != (h.schedules[personId] ?: Schedule()) },
        )
    }

    companion object {
        fun of(p: Person, h: Household) = PersonDraft(
            p.id, p.name, p.kind, (p.kcalOverride ?: p.dailyKcal()).roundToInt().toString(), p.body, p.goal, p.macroProfile.id,
            (h.schedules[p.id] ?: Schedule()).defaultTemplateId, p.restrictions, p.child, p.balancing, p.water, p.avatar,
        )

        /** An id from the name, unused in [h], as the phone makes them. */
        fun newPersonId(name: String, h: Household): String {
            val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "person" }
            var id = base
            var n = 2
            while (h.person(id) != null) id = "$base-${n++}"
            return id
        }
    }
}

/** Runs [block]; a refusal becomes [onError]'s message, signing out (401) and cancelling go up. */
private suspend fun tryApi(onError: (String?) -> Unit, block: suspend () -> Unit): Boolean = try {
    block()
    true
} catch (e: ApiException) {
    if (e.status == 401) throw e
    onError(e.message)
    false
} catch (e: CancellationException) {
    throw e
}

/**
 * Settings: the household's people and preferences, stores and categories,
 * products, and the devices signed in. Edits go to the server as the same
 * changes a phone makes, one undoable change set each.
 */
class SettingsModel(private val api: BatchWiseApi) {
    var household: Household? by mutableStateOf(null)
        private set
    var devices: List<DeviceInfo>? by mutableStateOf(null)
        private set
    var pairing: PhonePairing? by mutableStateOf(null)
        private set
    var error: String? by mutableStateOf(null)
    var note: String? by mutableStateOf(null)
    var busy by mutableStateOf(false)
        private set

    suspend fun load() {
        tryApi({ error = it }) { household = api.household() }
    }

    suspend fun loadDevices() {
        tryApi({ error = it }) { devices = api.devices() }
    }

    private suspend fun act(done: String, reload: suspend () -> Unit = { load() }, block: suspend () -> Unit): Boolean {
        busy = true
        val ok = tryApi({ error = it }, block)
        busy = false
        if (ok) {
            error = null
            note = done
            reload()
        }
        return ok
    }

    private suspend fun submit(summary: String, changes: List<Change>): Boolean =
        if (changes.isEmpty()) true else act(summary) { api.changes(summary, changes) }

    // People

    suspend fun savePerson(d: PersonDraft): Boolean {
        val h = household ?: return false
        return submit(if (d.id == null) "Add ${d.name.trim()}" else "Edit ${d.name.trim()}", d.changes(h))
    }

    suspend fun removePerson(p: Person) = submit("Remove ${p.name}", listOf(Change.DeletePerson(p.id)))

    // Travel mode (core Trips): a member's own switch, who they travel with, and the guests on the trip.

    private suspend fun trip(summary: String, build: (Household) -> List<Change>): Boolean {
        val h = household ?: return false
        val changes = try { build(h) } catch (e: IllegalArgumentException) { error = e.message; return false }
        return submit(summary, changes)
    }

    suspend fun setTravel(p: Person, on: Boolean) =
        trip(if (on) "${p.name} is travelling" else "${p.name} is home") { h -> if (on) TripChanges.start(h, p.id) else TripChanges.leave(h, p.id) }

    suspend fun travelWith(p: Person, other: Person) = trip("${p.name} travels with ${other.name}") { TripChanges.travelWith(it, p.id, other.id) }

    suspend fun travelApart(p: Person) = trip("${p.name} travels on their own") { TripChanges.apart(it, p.id) }

    /** A guest nothing is known about: "Guest A", planned at 2000 kcal a day. */
    suspend fun addGenericGuest(tripId: String) = trip("Bring a guest") { h -> TripChanges.addGuest(h, tripId, Trips.genericGuest(h, tripId)) }

    suspend fun addSavedGuest(tripId: String, friend: Person) = trip("Bring ${friend.name}") { TripChanges.addSaved(it, tripId, friend.id) }

    suspend fun removeGuest(guest: Person) = trip("Take ${guest.name} off the trip") { TripChanges.removeGuest(it, guest.id) }

    // Household preferences

    suspend fun setAutoApprove(on: Boolean) = submit(Change.SetAutoApprove(on).describe(), listOf(Change.SetAutoApprove(on)))

    suspend fun setAppliance(type: io.github.wellnoted.batchwise.core.cooking.ApplianceType, count: Int) =
        submit(Change.SetAppliance(type, count).describe(), listOf(Change.SetAppliance(type, count)))

    suspend fun setInstantPotBeans(on: Boolean) = submit(Change.SetInstantPotBeans(on).describe(), listOf(Change.SetInstantPotBeans(on)))

    suspend fun setHomemadeBeans(on: Boolean) = submit(Change.SetHomemadeBeans(on).describe(), listOf(Change.SetHomemadeBeans(on)))

    /** Comma- or line-separated words, lowercased, as the household's dislikes. */
    suspend fun setDislikes(text: String): Boolean {
        val words = text.split(',', '\n').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        if (words == household?.dislikes) return true
        return submit(Change.SetDislikes(words).describe(), listOf(Change.SetDislikes(words)))
    }

    /** The server checks the zone name. Empty goes back to the server's own zone. */
    suspend fun setTimeZone(zone: String) = act(if (zone.isBlank()) "Using the server's time zone" else "Time zone set to ${zone.trim()}") {
        api.tool("set_time_zone", buildJsonObject { put("zone", zone.trim()) })
    }

    // Stores

    suspend fun addStore(name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        val h = household ?: return false
        var id = Store.idFor(clean)
        var n = 2
        while (h.stores.any { it.id == id }) id = Store.idFor(clean) + "-" + n++
        return submit("Add store $clean", listOf(Change.UpsertStore(Store(id, clean))))
    }

    /** Store ids that foods are routed to or have products at, but that aren't in the store list. */
    val missingStores: List<String>
        get() = household?.let { h ->
            (h.routing.byFood.values + h.products.map { it.storeId } + h.routing.defaultStoreId)
                .filter { id -> id != "home" && h.stores.none { it.id == id } }.distinct().sorted()
        }.orEmpty()

    /** Puts a store back under the id the routing already uses, so what's routed to it shows up there. */
    suspend fun restoreStore(id: String, name: String) =
        if (name.isBlank()) false else submit("Add store ${name.trim()}", listOf(Change.UpsertStore(Store(id, name.trim()))))

    suspend fun renameStore(s: Store, name: String) =
        if (name.isBlank() || name.trim() == s.name) true else submit("Rename ${s.name} to ${name.trim()}", listOf(Change.UpsertStore(s.copy(name = name.trim()))))

    suspend fun removeStore(s: Store) = submit("Remove store ${s.name}", listOf(Change.DeleteStore(s.id)))

    suspend fun setDefaultStore(s: Store) = submit("Buy everything else at ${s.name}", listOf(Change.SetDefaultStore(s.id)))

    // Store categories

    val categories: List<StoreCategoryDef> get() = household?.let(CategoryList::list).orEmpty()

    suspend fun saveCategory(c: StoreCategoryDef) = submit("Save category ${c.name}", listOf(Change.UpsertStoreCategory(c)))

    suspend fun addCategory(name: String, emoji: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        val base = "cat-" + clean.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "category" }
        var id = base
        var n = 2
        while (categories.any { it.id == id }) id = "$base-${n++}"
        return saveCategory(StoreCategoryDef(id, clean, emoji.trim().ifEmpty { "🛒" }))
    }

    suspend fun removeCategory(c: StoreCategoryDef) = submit("Remove category ${c.name}", listOf(Change.DeleteStoreCategory(c.id)))

    /** Moves [c] up (-1) or down (+1) one place. */
    suspend fun moveCategory(c: StoreCategoryDef, by: Int): Boolean {
        val list = categories.toMutableList()
        val i = list.indexOfFirst { it.id == c.id }
        val j = i + by
        if (i < 0 || j !in list.indices) return false
        list.add(j, list.removeAt(i))
        return submit("Move category ${c.name}", listOf(Change.SetStoreCategories(list)))
    }

    // Devices

    suspend fun renameDevice(d: DeviceInfo, name: String) =
        if (name.isBlank() || name.trim() == d.name) true else act("Renamed to ${name.trim()}", { loadDevices() }) { api.renameDevice(d.id, name.trim()) }

    suspend fun revokeDevice(d: DeviceInfo) = act("Signed out ${d.name}", { loadDevices() }) { api.revokeDevice(d.id) }

    /** A QR for a new phone to scan; with [personId] the phone belongs to that member. */
    suspend fun pairPhone(personId: String?) = act("Scan the code with the new phone", { loadDevices() }) { pairing = api.pairPhone(personId) }

    fun closePairing() {
        pairing = null
    }
}

/** Mapping foods to store products: what's still unmapped, a store search, and the mapping itself. */
class ProductsModel(private val api: BatchWiseApi) {
    var unmapped: List<UnmappedFood>? by mutableStateOf(null)
        private set
    var food: UnmappedFood? by mutableStateOf(null)
        private set
    var query by mutableStateOf("")
    var store by mutableStateOf("walmart")
    var results: List<ProductQuote>? by mutableStateOf(null)
        private set
    var error: String? by mutableStateOf(null)
    var note: String? by mutableStateOf(null)
    var busy by mutableStateOf(false)
        private set

    suspend fun load() {
        if (tryApi({ error = it }) { unmapped = api.unmappedFoods() }) error = null
    }

    /** Opens [f] with a search for its name at the store it's bought from. */
    suspend fun pick(f: UnmappedFood) {
        food = f
        query = f.name
        store = if (f.storeId == "kroger") "kroger" else "walmart"
        search()
    }

    suspend fun search() {
        if (query.isBlank()) return
        busy = true
        results = null
        if (tryApi({ error = it }) { results = api.searchProducts(query.trim(), store) }) error = null
        busy = false
    }

    /** Remembers [q] as what to buy for the open food at the searched store. */
    suspend fun map(q: ProductQuote): Boolean {
        val f = food ?: return false
        busy = true
        val ok = tryApi({ error = it }) {
            api.tool("map_product", buildJsonObject {
                put("food_id", f.foodId)
                put("store_id", store)
                put("product", q.sku)
                put("name", q.name)
                q.packageAmount?.let { put("package_amount", it) }
                q.packageUnit?.let { put("package_unit", it) }
                q.priceCents?.let { put("price_cents", it) }
            })
        }
        busy = false
        if (ok) {
            error = null
            note = "${f.name}: ${q.name}"
            food = null
            results = null
            load()
        }
        return ok
    }

    /** "Always at home": never bought, so it leaves the list. */
    suspend fun keepAtHome(f: UnmappedFood): Boolean {
        val ok = tryApi({ error = it }) { api.tool("map_product", buildJsonObject { put("food_id", f.foodId); put("store_id", "home") }) }
        if (ok) {
            note = "${f.name}: always at home"
            if (food == f) food = null
            load()
        }
        return ok
    }

    fun close() {
        food = null
        results = null
    }
}

/** "$3.48", "48¢ / oz". */
fun money(cents: Long) = "$" + (cents / 100) + "." + (cents % 100).toString().padStart(2, '0')
