package io.github.wellnoted.batchwise.web

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.recipe.Recipe
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

private external fun encodeURIComponent(s: String): String

/** What the server answered. */
class HttpResult(val status: Int, val body: String)

/** Sends one request to the server this page came from. Swapped for a fake in tests. */
fun interface Transport {
    suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult
}

/** A request the server refused. [status] 401 means this browser isn't signed in (any more). */
class ApiException(val status: Int, message: String) : Exception(message)

/** The server's JSON settings (`ApiJson`): the same field names and `kind` discriminator as the phone and the files. */
val WebJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    classDiscriminator = "kind"
}

@Serializable
data class WebMe(
    val deviceId: String,
    val deviceName: String,
    val personId: String? = null,
    val personName: String? = null,
    val serverName: String,
    val today: String,
    val lastSeq: Long,
)

@Serializable
data class LoginStarted(val id: String, val code: String, val uri: String, val qrSvg: String, val expiresAt: String)

@Serializable
data class LoginStatus(val status: String)

@Serializable
data class SyncHead(val lastSeq: Long, val keys: List<String>, val truncated: Boolean, val pendingProposals: Int)

@Serializable
data class CodeOffer(val code: String, val expiresAt: String, val personId: String? = null)

@Serializable
data class ServerHealth(val status: String, val recipes: Int, val people: Int, val usdaFoods: Int, val warnings: List<String> = emptyList())

@Serializable
private data class CodeRequest(val code: String, val deviceName: String)

@Serializable
private data class LoginRequest(val deviceName: String)

@Serializable
private data class NewCode(val personId: String? = null)

@Serializable
private data class PurchasesBody(val items: List<io.github.wellnoted.batchwise.core.inventory.Purchase>)

@Serializable
private data class NewFeed(val name: String, val personId: String? = null)

@Serializable
private data class ErrorBody(val error: String)

@Serializable
private data class ChangeSetBody(val summary: String, val changes: List<io.github.wellnoted.batchwise.core.state.Change>)

@Serializable
private data class RenameBody(val name: String)

/**
 * The server's REST API as the browser uses it. The device token never passes
 * through here: it's in an HttpOnly cookie the browser sends by itself. Every
 * write carries the CSRF header the server requires of cookie requests.
 */
class BatchWiseApi(private val transport: Transport) {
    suspend fun me(): WebMe = get("/api/web/me", WebMe.serializer())

    suspend fun signInWithCode(code: String, deviceName: String): WebMe =
        send("POST", "/api/web/session", WebJson.encodeToString(CodeRequest.serializer(), CodeRequest(code.trim(), deviceName)), WebMe.serializer())

    suspend fun startQrLogin(deviceName: String): LoginStarted =
        send("POST", "/api/web/login", WebJson.encodeToString(LoginRequest.serializer(), LoginRequest(deviceName)), LoginStarted.serializer())

    /** "waiting" until a phone approves, then "signed-in" (and the session cookie is set). */
    suspend fun pollQrLogin(id: String): String = get("/api/web/login/${enc(id)}", LoginStatus.serializer()).status

    /** Revokes this browser's device token and clears its cookie. */
    suspend fun signOut() {
        send("DELETE", "/api/web/session", null, LoginStatus.serializer())
    }

    /** A short code to sign in another browser, optionally as [personId]'s profile. */
    suspend fun newBrowserCode(personId: String?): CodeOffer =
        send("POST", "/api/web/codes", WebJson.encodeToString(NewCode.serializer(), NewCode(personId)), CodeOffer.serializer())

    suspend fun head(after: Long): SyncHead = get("/api/sync/head?after=$after", SyncHead.serializer())

    suspend fun health(): ServerHealth = get("/api/health", ServerHealth.serializer())

    suspend fun household(): Household = get("/api/household", Household.serializer())

    /** The plan from [from] to [to]: a trip's when [trip] names one, else the household's at home. */
    suspend fun plan(from: String, to: String, trip: String? = null): List<PlanEntry> =
        get("/api/plan?from=$from&to=$to${tripParam(trip)}", ListSerializer(PlanEntry.serializer()))

    suspend fun recipe(id: String): Recipe = get("/api/recipes/${enc(id)}", Recipe.serializer())

    /** The plan from [from] to [to], with each person's portion and day totals. */
    suspend fun days(from: String, to: String, trip: String? = null): PlanDaysView = get("/api/days?from=$from&to=$to${tripParam(trip)}", PlanDaysView.serializer())

    suspend fun shoppingList(from: String, to: String, trip: String? = null): ShoppingList =
        get("/api/shopping-list?from=$from&to=$to${tripParam(trip)}", ShoppingList.serializer())

    private fun tripParam(trip: String?) = if (trip.isNullOrBlank()) "" else "&trip=${enc(trip)}"

    suspend fun areas(): List<AreaView> = get("/api/areas", ListSerializer(AreaView.serializer()))

    /** The kitchen, soonest use-by first; [within] keeps what should be used within that many days. */
    suspend fun inventory(within: Int?): List<KitchenItem> =
        get("/api/inventory/view" + (within?.let { "?within=$it" } ?: ""), ListSerializer(KitchenItem.serializer()))

    suspend fun cookable(): List<CookableView> = get("/api/cookable?limit=40", ListSerializer(CookableView.serializer()))

    suspend fun processes(): List<ProcessView> = get("/api/processes", ListSerializer(ProcessView.serializer()))

    suspend fun purchases(items: List<io.github.wellnoted.batchwise.core.inventory.Purchase>) {
        send("POST", "/api/inventory/purchases", WebJson.encodeToString(PurchasesBody.serializer(), PurchasesBody(items)), JsonObject.serializer())
    }

    /** A write whose answer is a submit result the caller doesn't need. */
    suspend fun post(path: String, body: String) {
        send("POST", path, body, kotlinx.serialization.json.JsonElement.serializer())
    }

    suspend fun delete(path: String) {
        send("DELETE", path, null, kotlinx.serialization.json.JsonElement.serializer())
    }

    suspend fun removeRecipePhoto(id: String) {
        send("DELETE", "/api/recipes/${enc(id)}/photo", null, JsonObject.serializer())
    }

    /** The household's own edits as whole changes, one change set ([summary] is how History names it). */
    suspend fun changes(summary: String, changes: List<io.github.wellnoted.batchwise.core.state.Change>) {
        send("POST", "/api/changes", WebJson.encodeToString(ChangeSetBody.serializer(), ChangeSetBody(summary, changes)), JsonObject.serializer())
    }

    suspend fun devices(): List<DeviceInfo> = get("/api/devices", ListSerializer(DeviceInfo.serializer()))

    suspend fun renameDevice(id: String, name: String) {
        send("PATCH", "/api/devices/${enc(id)}", WebJson.encodeToString(RenameBody.serializer(), RenameBody(name)), JsonObject.serializer())
    }

    suspend fun revokeDevice(id: String) {
        send("DELETE", "/api/devices/${enc(id)}", null, JsonObject.serializer())
    }

    suspend fun pairPhone(personId: String?): PhonePairing =
        send("POST", "/api/pairing" + (personId?.let { "?person=${enc(it)}" } ?: ""), "{}", PhonePairing.serializer())

    suspend fun unmappedFoods(): List<UnmappedFood> = get("/api/foods/unmapped?limit=200", ListSerializer(UnmappedFood.serializer()))

    suspend fun searchProducts(query: String, store: String): List<ProductQuote> =
        get("/api/products/search?q=${enc(query)}&store=${enc(store)}&limit=12", ListSerializer(ProductQuote.serializer()))

    suspend fun barcode(code: String): BarcodeInfo = get("/api/barcode/${enc(code)}", BarcodeInfo.serializer())

    suspend fun assistant(): AssistantAvailability = get("/api/assistant", AssistantAvailability.serializer())

    suspend fun startTurn(turn: AssistantTurn): TurnStatus =
        send("POST", "/api/assistant/turns", WebJson.encodeToString(AssistantTurn.serializer(), turn), TurnStatus.serializer())

    suspend fun turn(id: String): TurnStatus = get("/api/assistant/turns/${enc(id)}", TurnStatus.serializer())

    suspend fun inbox(): List<InboxNotice> = get("/api/inbox", ListSerializer(InboxNotice.serializer()))

    /** Proposals, with [status] pending, approved or rejected; null for all of them. */
    suspend fun proposals(status: String?): List<io.github.wellnoted.batchwise.core.state.ProposalView> =
        get("/api/proposals" + (status?.let { "?status=$it" } ?: ""), ListSerializer(io.github.wellnoted.batchwise.core.state.ProposalView.serializer()))

    suspend fun audit(limit: Int): List<AuditView> = get("/api/audit?limit=$limit", ListSerializer(AuditView.serializer()))

    suspend fun calendarFeeds():List<CalendarFeed> = get("/api/calendar/feeds", ListSerializer(CalendarFeed.serializer()))

    suspend fun createCalendarFeed(name: String, personId: String?): CalendarFeed =
        send("POST", "/api/calendar/feeds", WebJson.encodeToString(NewFeed.serializer(), NewFeed(name, personId)), CalendarFeed.serializer())

    suspend fun revokeCalendarFeed(id: String) {
        send("DELETE", "/api/calendar/feeds/${enc(id)}", null, JsonObject.serializer())
    }

    /** Runs one of the server's tools (the ones agents use over MCP) and returns its result. */
    suspend fun tool(name: String, arguments: JsonObject): JsonElement =
        send("POST", "/api/tools/${enc(name)}", WebJson.encodeToString(JsonObject.serializer(), arguments), JsonObject.serializer())["result"] ?: JsonNull

    private suspend fun <T> get(path: String, serializer: KSerializer<T>): T = send("GET", path, null, serializer)

    private suspend fun <T> send(method: String, path: String, body: String?, serializer: KSerializer<T>): T {
        val headers = buildMap {
            put("Accept", "application/json")
            if (body != null) put("Content-Type", "application/json")
            if (method != "GET" && method != "HEAD") put(CSRF_HEADER, "1")
        }
        val r = transport.send(method, path, body, headers)
        if (r.status !in 200..299) {
            val message = runCatching { WebJson.decodeFromString(ErrorBody.serializer(), r.body).error }.getOrNull()
                ?: "the server answered ${r.status}"
            throw ApiException(r.status, message)
        }
        return WebJson.decodeFromString(serializer, r.body)
    }

    companion object {
        const val CSRF_HEADER = "X-BatchWise-Csrf"

        fun enc(s: String): String = encodeURIComponent(s)
    }
}
