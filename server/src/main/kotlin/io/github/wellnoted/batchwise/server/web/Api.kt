package io.github.wellnoted.batchwise.server.web

import io.github.wellnoted.batchwise.server.exportMeals
import io.github.wellnoted.batchwise.server.exportWorkbook
import io.github.wellnoted.batchwise.server.parseUnitSystem
import io.ktor.http.withCharset
import io.github.wellnoted.batchwise.core.cart.CartHandoff
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.CheckQuestion
import io.github.wellnoted.batchwise.core.inventory.Cookable
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.server.CookBody
import io.github.wellnoted.batchwise.server.DecisionAnswer
import io.github.wellnoted.batchwise.server.addPurchases
import io.github.wellnoted.batchwise.server.adjustInventory
import io.github.wellnoted.batchwise.server.answerDecisions
import io.github.wellnoted.batchwise.server.cook
import io.github.wellnoted.batchwise.server.cookable
import io.github.wellnoted.batchwise.server.InboxNotice
import io.github.wellnoted.batchwise.server.inbox
import io.github.wellnoted.batchwise.server.expiringSoon
import io.github.wellnoted.batchwise.server.inventoryCheck
import io.github.wellnoted.batchwise.server.inventoryView
import io.github.wellnoted.batchwise.server.AreaResult
import io.github.wellnoted.batchwise.server.AreaView
import io.github.wellnoted.batchwise.server.addArea
import io.github.wellnoted.batchwise.server.listAreas
import io.github.wellnoted.batchwise.server.removeArea
import io.github.wellnoted.batchwise.server.renameArea
import io.github.wellnoted.batchwise.server.thawPlan
import io.github.wellnoted.batchwise.server.AdvanceProcessBody
import io.github.wellnoted.batchwise.server.DiscardProcessBody
import io.github.wellnoted.batchwise.server.FinishProcessBody
import io.github.wellnoted.batchwise.server.LogProcessBody
import io.github.wellnoted.batchwise.server.StartProcessBody
import io.github.wellnoted.batchwise.server.advanceProcess
import io.github.wellnoted.batchwise.server.discardProcess
import io.github.wellnoted.batchwise.server.finishProcess
import io.github.wellnoted.batchwise.server.listProcesses
import io.github.wellnoted.batchwise.server.logProcess
import io.github.wellnoted.batchwise.server.processAttention
import io.github.wellnoted.batchwise.server.processTemplates
import io.github.wellnoted.batchwise.server.startProcess
import io.github.wellnoted.batchwise.core.inventory.ProcessSpec
import io.github.wellnoted.batchwise.core.inventory.ProcessStatus
import io.github.wellnoted.batchwise.server.linkInventory
import io.github.wellnoted.batchwise.server.lookupBarcode
import io.github.wellnoted.batchwise.server.markChecked
import io.github.wellnoted.batchwise.server.markEaten
import io.github.wellnoted.batchwise.server.moveInventory
import io.github.wellnoted.batchwise.server.pendingDecisions
import io.github.wellnoted.batchwise.server.saveInventoryItems
import io.github.wellnoted.batchwise.server.setInventoryLevels
import io.github.wellnoted.batchwise.server.setUseBy
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.importing.appexport.AppExportOptions
import io.github.wellnoted.batchwise.core.importing.appexport.AppExportImporter
import io.github.wellnoted.batchwise.core.importing.web.SchemaOrgRecipeParser
import io.github.wellnoted.batchwise.core.importing.web.WebImportResult
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.interchange.BatchWiseJson
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.server.BatchWiseService
import io.github.wellnoted.batchwise.server.Config
import io.github.wellnoted.batchwise.server.ServerVersion
import io.github.wellnoted.batchwise.server.ConflictException
import io.github.wellnoted.batchwise.server.CreatePlanBody
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.server.assistant.AssistantAgent
import io.github.wellnoted.batchwise.server.assistant.AssistantAvailability
import io.github.wellnoted.batchwise.server.assistant.AssistantException
import io.github.wellnoted.batchwise.server.assistant.AssistantService
import io.github.wellnoted.batchwise.server.assistant.AssistantTurnRequest
import io.github.wellnoted.batchwise.server.assistant.ClaudeCodeAgent
import io.github.wellnoted.batchwise.server.assistant.CodexAgent
import io.github.wellnoted.batchwise.server.assistant.DrinkSuggestions
import io.github.wellnoted.batchwise.server.assistant.PairingSuggestRequest
import io.github.wellnoted.batchwise.server.assistant.Launcher
import io.github.wellnoted.batchwise.server.DeviceView
import io.github.wellnoted.batchwise.server.Devices
import io.github.wellnoted.batchwise.server.OAuthService
import io.github.wellnoted.batchwise.server.planDays
import io.github.wellnoted.batchwise.server.BrowserSignIn
import io.github.wellnoted.batchwise.server.TooManyAttemptsException
import io.github.wellnoted.batchwise.server.ForbiddenException
import io.github.wellnoted.batchwise.core.state.ProposalView
import io.github.wellnoted.batchwise.core.state.SyncPush
import io.github.wellnoted.batchwise.server.NotFoundException
import io.github.wellnoted.batchwise.core.state.Domain
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.QrText
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.mcp.BatchWiseMcp
import io.github.wellnoted.batchwise.server.FoodChoice
import io.github.wellnoted.batchwise.server.UnmappedFood
import io.github.wellnoted.batchwise.server.foodChoice
import io.github.wellnoted.batchwise.server.PortionView
import io.github.wellnoted.batchwise.server.store.AuditEvent
import io.github.wellnoted.batchwise.server.store.ImageRejected
import io.github.wellnoted.batchwise.server.store.ImageStore
import io.github.wellnoted.batchwise.core.state.ImageHash
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.store.Proposal
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.head
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.install
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.plugins.origin
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.github.wellnoted.batchwise.server.prices.KrogerStatus
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.patch
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** JSON used by the REST API. It matches the on-disk format, so payloads round-trip with files. */
val ApiJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    classDiscriminator = "kind"
    prettyPrint = true
}

private val PrincipalKey = AttributeKey<Principal>("batchwise.principal")
val ApplicationCall.principal: Principal get() = attributes[PrincipalKey]

/** Resolves a bearer token to a principal. */
class TokenAuth(
    private val service: BatchWiseService,
    private val config: Config,
    private val assistant: AssistantService? = null,
    private val clock: java.time.Clock = java.time.Clock.systemUTC(),
) {
    /** [path] is the request path. A token issued through OAuth is bound to `/mcp` and works nowhere else. */
    fun authenticate(authorization: String?, path: String = "/mcp"): Principal? {
        val token = authorization?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim() ?: return null
        assistant?.let { if (it.owns(token)) return it.principal }
        config.adminToken?.let { if (Tokens.matches(token, Tokens.hash(it))) return Principal.admin("env-admin", "admin") }
        val record = service.store.tokens.firstOrNull { Tokens.matches(token, it.hash) } ?: return null
        if (record.expired(clock.instant())) return null
        if (record.resource != null && !(path == "/mcp" || path.startsWith("/mcp/"))) return null
        return Principal(record.id, record.name, record.scopes, record.admin, deviceId = if (record.browser) "web-${record.id}" else null)
    }
}

@Serializable
private data class ErrorBody(val error: String)

@Serializable
data class UrlImportRequest(val url: String)

@Serializable
data class ConfirmMatchRequest(val name: String, val foodId: String)

@Serializable
data class PairRequest(
    val code: String,
    val deviceName: String = "phone",
    /** True returns the whole household with the token, so the phone syncs in the same round trip. */
    val includeSnapshot: Boolean = false,
)

@Serializable
data class RenameDevice(val name: String)

@Serializable
data class ChangeSet(val summary: String, val changes: List<Change>)

@Serializable
data class ImageUploaded(val sha256: String, val size: Int, val created: Boolean)

/** The photo hashes a phone holds (`have`), asking which of them the server lacks. */
@Serializable
data class ImageHave(val have: List<String>)

@Serializable
data class ImageMissing(val missing: List<String>)

private const val MAX_HAVE_QUERY = 200
private const val MAX_HAVE_BODY = 20_000

@Serializable
data class AdjustRequest(val by: Double)

/** [level]: in_stock, opened, low or out. */
@Serializable
data class LevelRequest(val level: String)

/** [to]: fridge, freezer, pantry or other; or [area] (id or name). Without [count] the whole item moves. */
@Serializable
data class MoveRequest(val to: String? = null, val count: Double? = null, val area: String? = null)

@Serializable
data class AreaRequest(val name: String, val type: String? = null)

/** Null [expires] goes back to the estimate. */
@Serializable
data class ExpiryRequest(val expires: String? = null, val estimated: Boolean = false)

@Serializable
data class IdsRequest(val ids: List<String>)

@Serializable
data class PurchasesRequest(val items: List<Purchase>)

/** Without [people], everyone at the meal. */
@Serializable
data class EatenRequest(val people: List<String> = emptyList(), val eaten: Boolean = true)

@Serializable
data class AnswersRequest(val answers: List<DecisionAnswer>)

fun parseLevel(s: String): StockLevel = runCatching { StockLevel.valueOf(s.trim().uppercase().replace(' ', '_').replace('-', '_')) }
    .getOrElse { throw IllegalArgumentException("level is in_stock, opened, low or out") }

fun parseLocation(s: String): StorageLocation = runCatching { StorageLocation.valueOf(s.trim().uppercase()) }
    .getOrElse { throw IllegalArgumentException("location is fridge, freezer, pantry or other") }

// The Kroger callback is where Kroger's sign-in page sends the shopper's browser back; its one-use `state` is the credential.
// The OAuth paths sit outside /api and /mcp, so the bearer check skips them anyway; they're listed so that stays true if that changes.
private val PUBLIC_PATHS = setOf("/api/health", "/api/pair", "/health", "/api/kroger/callback") + OAuthRoutes.PUBLIC_PATHS

/** What the phone sends to `POST /api/kroger/cart`: lines it already worked out (UPC, packages), like the Walmart link it would otherwise open. */
@Serializable
data class KrogerCartRequest(val lines: List<KrogerCartLine>)

@Serializable
data class KrogerCartLine(val sku: String, val quantity: Int, val name: String = "")

@Serializable
data class KrogerLocationRequest(val locationId: String, val name: String? = null)

@Serializable
data class KrogerAuthorizeReply(val url: String)

private fun krogerPage(title: String, message: String): String =
    "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>BatchWise</title></head>" +
        "<body style=\"font-family:sans-serif;max-width:32rem;margin:3rem auto;padding:0 1rem\"><h1>" + title.htmlEscaped() + "</h1><p>" + message.htmlEscaped() + "</p></body></html>"

private fun String.htmlEscaped() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** Builds the assistant from config, or null when no agent CLI is configured. */
fun defaultAssistant(config: Config, log: (String) -> Unit = {}): AssistantService? {
    val a = config.assistant
    fun launcher(name: String, executable: String?): List<String>? = executable?.let {
        runCatching { Launcher.resolve(it) }
            .onSuccess { cmd -> log("$name: ${cmd.joinToString(" ")}") }
            .onFailure { e -> log("$name: off. ${e.message}") }
            .getOrNull()
    }
    val agents = buildMap<String, AssistantAgent> {
        launcher("Claude Code", a.claude)?.let { put("claude-code", ClaudeCodeAgent(it, a.timeoutSeconds, a.claudeArgs, a.claudeModel, a.claudeModels)) }
        launcher("Codex", a.codex)?.let { put("codex", CodexAgent(it, a.timeoutSeconds, a.codexArgs, a.codexModel)) }
    }
    if (agents.isEmpty()) return null
    // The agents run on this machine, so they reach MCP over loopback, which DNS-rebinding protection allows.
    return AssistantService(agents, "http://127.0.0.1:${config.port}/mcp")
}

@Serializable
data class ProductQuoteView(
    val sku: String, val name: String, val brand: String?, val storeBrand: Boolean, val priceCents: Long?,
    val unitPriceCents: Double?, val unitPriceUnit: String?, val packageAmount: Double?, val packageUnit: String?,
    val available: Boolean?, val url: String?,
) {
    companion object {
        fun of(q: io.github.wellnoted.batchwise.core.cart.ProductQuote) = ProductQuoteView(
            q.sku, q.name, q.brand, q.storeBrand, q.priceCents, q.unitPriceCents, q.unitPriceUnit?.label,
            q.packageQuantity?.amount, q.packageQuantity?.unit?.name, q.available, q.url,
        )
    }
}

fun Proposal.view() = ProposalView(
    id, actorName, summary, status.name.lowercase(), createdAt, decidedAt, decidedBy,
    changes.map { it.describe() }.let { d -> if (d.size > 50) d.take(50) + "… and ${d.size - 50} more" else d },
)

/** An audit event without its (possibly huge) payload. */
@Serializable
data class AuditView(
    val id: String, val seq: Long, val at: String, val actorName: String, val summary: String,
    val changes: List<String>, val proposalId: String?, val undoOf: String?, val undone: Boolean, val undoable: Boolean,
    /** Made through the API or MCP rather than synced from a household phone: an assistant's change, or an approved proposal. */
    val byAssistant: Boolean = false,
) {
    companion object {
        fun of(e: AuditEvent, undone: Boolean) = AuditView(
            e.id, e.seq, e.at, e.actorName, e.summary,
            e.changes.let { d -> if (d.size > 50) d.take(50) + "… and ${d.size - 50} more" else d },
            e.proposalId, e.undoOf, undone, undoable = !undone && e.inverse.isNotEmpty(),
            byAssistant = e.deviceId == null && e.undoOf == null,
        )
    }
}

@Serializable
private data class LiveHealth(val status: String, val version: String)

@Serializable
private data class Health(
    val status: String,
    val recipes: Int,
    val people: Int,
    /** USDA foods available to the server; 0 means the food database is missing. */
    val usdaFoods: Int,
    /** Things the phone should show, e.g. a missing food database. */
    val warnings: List<String> = emptyList(),
)

fun Application.batchWiseModule(
    service: BatchWiseService,
    config: Config,
    fetcher: PageFetcher,
    assistant: AssistantService? = defaultAssistant(config),
) {
    val auth = TokenAuth(service, config, assistant)
    val devices = Devices(service.store)
    val images = ImageStore(config.dataDir.resolve("images"), config.maxImageBytes)

    install(StatusPages) {
        exception<ForbiddenException> { call, e -> call.respondJson(HttpStatusCode.Forbidden, ErrorBody(e.message ?: "forbidden")) }
        exception<AssistantException> { call, e -> call.respondJson(HttpStatusCode.fromValue(e.status), ErrorBody(e.message ?: "assistant error")) }
        exception<TooManyAttemptsException> { call, e -> call.respondJson(HttpStatusCode.TooManyRequests, ErrorBody(e.message ?: "slow down")) }
        exception<ConflictException> { call, e -> call.respondJson(HttpStatusCode.Conflict, ErrorBody(e.message ?: "conflict")) }
        exception<NotFoundException> { call, e -> call.respondJson(HttpStatusCode.NotFound, ErrorBody(e.message ?: "not found")) }
        exception<IllegalArgumentException> { call, e -> call.respondJson(HttpStatusCode.BadRequest, ErrorBody(e.message ?: "bad request")) }
        exception<ImageRejected> { call, e -> call.respondJson(HttpStatusCode.fromValue(e.status), ErrorBody(e.message ?: "image refused")) }
        exception<FetchRefusedException> { call, e -> call.respondJson(HttpStatusCode.UnprocessableEntity, ErrorBody(e.message ?: "fetch refused")) }
    }

    // Every /api and /mcp request needs a token, except the health check.
    intercept(ApplicationCallPipeline.Plugins) {
        val call = context
        val path = call.request.path()
        if (path in PUBLIC_PATHS || !(path.startsWith("/api") || path.startsWith("/mcp"))) return@intercept
        if (WebRoutes.isPublic(call.request.httpMethod, path)) return@intercept
        val bearer = call.request.header(HttpHeaders.Authorization)
        // A browser's device token comes in its session cookie, never on /mcp, and only with the browser checks.
        val cookie = if (bearer == null && path.startsWith("/api")) WebRoutes.cookieToken(call) else null
        if (cookie != null) {
            WebRoutes.checkBrowserRequest(call, config)?.let { reason ->
                call.respondJson(HttpStatusCode.Forbidden, ErrorBody(reason))
                finish()
                return@intercept
            }
        }
        val p = auth.authenticate(bearer ?: cookie?.let { "Bearer $it" }, path)
        if (p == null) {
            // MCP clients that sign in with OAuth (Gemini, claude.ai) start from resource_metadata.
            val metadata = if (path == "/mcp" || path.startsWith("/mcp/")) OAuthRoutes.baseUrl(call, config)?.let { ", resource_metadata=\"$it/.well-known/oauth-protected-resource\"" } else null
            call.response.header(HttpHeaders.WWWAuthenticate, "Bearer realm=\"batchwise\"" + metadata.orEmpty())
            call.respondJson(HttpStatusCode.Unauthorized, ErrorBody("missing or invalid bearer token"))
            finish()
            return@intercept
        }
        call.attributes.put(PrincipalKey, p)
    }

    routing {
        // For container and load-balancer health checks: no token, no data, just "up" and which build.
        get("/health") {
            call.respondJson(HttpStatusCode.OK, LiveHealth("ok", ServerVersion.current))
        }

        get("/api/health") {
            val s = service.snapshot
            call.respondJson(
                HttpStatusCode.OK,
                Health("ok", s.library.recipes.size, s.data.household.people.size, service.usda?.size ?: 0, listOfNotNull(service.foodDatabaseWarning)),
            )
        }

        // A new phone redeems the code from a pairing QR here. Public: the code is the credential.
        post("/api/pair") {
            val req = call.receiveJson(PairRequest.serializer())
            val paired = devices.redeem(req.code, req.deviceName, config.serverName)
            val person = paired.personId?.let { service.snapshot.data.household.person(it) }
            val snapshot = if (req.includeSnapshot) service.syncSnapshot(Principal.admin(paired.deviceId, paired.deviceName)) else null
            call.respondJson(HttpStatusCode.OK, paired.copy(personId = person?.id, personName = person?.name, snapshot = snapshot))
        }

        route("/api") {
            // An already-paired phone shows this as a QR code to add another phone.
            post("/pairing") {
                requireAdmin(call.principal)
                val minutes = call.request.queryParameters["minutes"]?.toLongOrNull() ?: 10
                // A household invite: the QR also says which member the new phone belongs to.
                val person = call.request.queryParameters["person"]?.let { id ->
                    service.snapshot.data.household.person(id) ?: throw IllegalArgumentException("no household member '$id'")
                }
                val url = config.publicUrl ?: call.request.origin.let { o ->
                    val default = (o.scheme == "https" && o.serverPort == 443) || (o.scheme == "http" && o.serverPort == 80)
                    "${o.scheme}://${o.serverHost}" + if (default) "" else ":${o.serverPort}"
                }
                val offer = devices.createPairing(call.principal.name, url, config.serverName, java.time.Duration.ofMinutes(minutes), person?.id)
                call.respondJson(HttpStatusCode.OK, offer.copy(qrSvg = QrText.svg(offer.uri)))
            }
            // The phone's chat with a local agent CLI (Claude Code or Codex) that works through the MCP tools.
            get("/assistant") {
                requireAdmin(call.principal)
                call.respondJson(HttpStatusCode.OK, assistant?.availability() ?: AssistantAvailability(emptyList()))
            }
            post("/assistant/turn") {
                requireAdmin(call.principal)
                val a = assistant ?: throw AssistantException("no assistant is configured on this server", status = 404)
                call.respondJson(HttpStatusCode.OK, a.turn(call.receiveJson(AssistantTurnRequest.serializer())))
            }
            // The same turn in the background: answers at once with a turn id to check back on,
            // so a phone whose connection drops during a long turn still gets the reply.
            post("/assistant/turns") {
                requireAdmin(call.principal)
                val a = assistant ?: throw AssistantException("no assistant is configured on this server", status = 404)
                call.respondJson(HttpStatusCode.Accepted, a.start(call.principal.id, call.receiveJson(AssistantTurnRequest.serializer())))
            }
            get("/assistant/turns/{id}") {
                requireAdmin(call.principal)
                val a = assistant ?: throw AssistantException("no assistant is configured on this server", status = 404)
                call.respondJson(HttpStatusCode.OK, a.status(call.principal.id, call.parameters["id"]!!) ?: throw NotFoundException("turn"))
            }

            // Drinks for one recipe without a chat: the agent answers once and the server saves them on the recipe,
            // where they stay until someone asks again. Saved on the server, so a dropped connection loses nothing.
            post("/recipes/{id}/pairings/suggest") {
                requireAdmin(call.principal)
                val a = assistant ?: throw AssistantException("no assistant is configured on this server", status = 404)
                val req = call.receiveJson(PairingSuggestRequest.serializer())
                call.respondJson(HttpStatusCode.OK, DrinkSuggestions(a, service).suggest(call.principal, call.parameters["id"]!!, req))
            }

            get("/devices") {
                requireAdmin(call.principal)
                call.respondJson(HttpStatusCode.OK, devices.list(), ListSerializer(DeviceView.serializer()))
            }
            // `me` is the calling device, so a phone can rename itself from its settings.
            patch("/devices/{id}") {
                val id = call.parameters["id"]!!.let { if (it == "me") call.principal.id else it }
                val req = call.receiveJson(RenameDevice.serializer())
                call.respondJson(HttpStatusCode.OK, devices.rename(call.principal, id, req.name) ?: throw NotFoundException("device"))
            }
            delete("/devices/{id}") {
                val removed = devices.revoke(call.principal, call.parameters["id"]!!)
                if (!removed) throw NotFoundException("device")
                call.respondJson(HttpStatusCode.OK, buildJsonObject { put("revoked", call.parameters["id"]) })
            }

            // Recipe photos, addressed by the SHA-256 of their bytes (docs/SERVER.md). Device tokens only.
            put("/images/{sha256}") {
                requireAdmin(call.principal)
                val declared = ImageStore.kindOfMime(call.request.header(HttpHeaders.ContentType))
                    ?: throw ImageRejected(415, "Content-Type must be image/jpeg, image/png or image/webp")
                val max = images.maxBytes
                if ((call.request.header(HttpHeaders.ContentLength)?.toLongOrNull() ?: 0L) > max) {
                    throw ImageRejected(413, "photos can be at most ${max / 1024} KB")
                }
                val bytes = call.receiveChannel().readRemaining(max + 1L).readByteArray()
                val put = withContext(Dispatchers.IO) { images.put(call.parameters["sha256"]!!, declared, bytes) }
                call.respondJson(if (put.created) HttpStatusCode.Created else HttpStatusCode.OK, ImageUploaded(put.sha256, put.size, put.created))
            }
            get("/images/{sha256}") {
                requireAdmin(call.principal)
                val sha = call.parameters["sha256"]!!
                val kind = images.kind(sha) ?: throw NotFoundException("image $sha")
                call.response.header(HttpHeaders.CacheControl, IMAGE_CACHE)
                call.response.header(HttpHeaders.ETag, "\"$sha\"")
                call.response.header("X-Content-Type-Options", "nosniff")
                if (call.request.header(HttpHeaders.IfNoneMatch)?.contains(sha) == true) {
                    call.respond(HttpStatusCode.NotModified)
                    return@get
                }
                val bytes = withContext(Dispatchers.IO) { images.path(sha)?.let(java.nio.file.Files::readAllBytes) } ?: throw NotFoundException("image $sha")
                call.respondBytes(bytes, ContentType.parse(kind.mime))
            }
            head("/images/{sha256}") {
                requireAdmin(call.principal)
                val sha = call.parameters["sha256"]!!
                val kind = images.kind(sha)
                val size = images.size(sha)
                if (kind == null || size == null) {
                    call.respond(HttpStatusCode.NotFound)
                    return@head
                }
                call.response.header(HttpHeaders.CacheControl, IMAGE_CACHE)
                call.response.header(HttpHeaders.ETag, "\"$sha\"")
                call.respond(object : OutgoingContent.NoContent() {
                    override val status = HttpStatusCode.OK
                    override val contentLength = size
                    override val contentType = ContentType.parse(kind.mime)
                })
            }
            // A recipe's photo from the browser: the server hashes and stores the bytes, then points the recipe at them,
            // the two steps a phone does with PUT /images and a set_recipe_image change. (Hashing in the browser would need
            // Web Crypto, which plain http on the LAN doesn't have.)
            post("/recipes/{id}/photo") {
                requireAdmin(call.principal)
                val recipe = service.recipe(call.parameters["id"]!!)
                val sha = call.receivePhoto(images)
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, "Set the photo of ${recipe.title}", listOf(Change.SetRecipeImage(recipe.id, sha))))
            }
            // An inventory item's photo from the browser, the same way: stored, then pointed at (item:<id>, so it's this item's own).
            post("/inventory/{id}/photo") {
                requireAdmin(call.principal)
                val item = service.snapshot.data.inventory.firstOrNull { it.id == call.parameters["id"] } ?: throw NotFoundException("inventory item")
                val sha = call.receivePhoto(images)
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, "Set the photo of ${item.name}", listOf(Change.SetInventoryImage(itemId = item.id, sha256 = sha))))
            }
            delete("/inventory/{id}/photo") {
                requireAdmin(call.principal)
                val item = service.snapshot.data.inventory.firstOrNull { it.id == call.parameters["id"] } ?: throw NotFoundException("inventory item")
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, "Remove the photo of ${item.name}", listOf(Change.SetInventoryImage(itemId = item.id, sha256 = null))))
            }
            delete("/recipes/{id}/photo") {
                requireAdmin(call.principal)
                val recipe = service.recipe(call.parameters["id"]!!)
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, "Remove the photo of ${recipe.title}", listOf(Change.SetRecipeImage(recipe.id, null))))
            }
            // Which of the photos a phone holds the server lacks, so a back-fill uploads only those.
            get("/images/missing") {
                requireAdmin(call.principal)
                val have = call.request.queryParameters["have"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                call.respondJson(HttpStatusCode.OK, missingImages(images, have, MAX_HAVE_QUERY))
            }
            post("/images/missing") {
                requireAdmin(call.principal)
                call.respondJson(HttpStatusCode.OK, missingImages(images, call.receiveJson(ImageHave.serializer()).have, MAX_HAVE_BODY))
            }

            // A household device's own edits as whole changes, the ones a phone syncs (people, stores, settings):
            // one audited, undoable change set. The browser uses it where no narrower route or tool fits.
            post("/changes") {
                requireAdmin(call.principal)
                val req = call.receiveJson(ChangeSet.serializer())
                require(req.changes.isNotEmpty()) { "changes is empty" }
                require(req.summary.isNotBlank()) { "summary is required" }
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, req.summary.trim().take(200), req.changes))
            }
            get("/household") {
                service.requireRead(call.principal, Domain.HOUSEHOLD)
                call.respondJson(HttpStatusCode.OK, service.snapshot.data.household)
            }

            get("/recipes") {
                service.requireRead(call.principal, Domain.RECIPES)
                val q = call.request.queryParameters
                val found = service.searchRecipes(q["q"], q["tag"], q["limit"]?.toIntOrNull() ?: 50)
                call.respondJson(HttpStatusCode.OK, found, ListSerializer(Recipe.serializer()))
            }
            get("/recipes/{id}") {
                service.requireRead(call.principal, Domain.RECIPES)
                call.respondJson(HttpStatusCode.OK, service.recipe(call.parameters["id"]!!))
            }
            get("/recipes/{id}/portions") {
                service.requireRead(call.principal, Domain.RECIPES)
                service.requireRead(call.principal, Domain.HOUSEHOLD)
                val q = call.request.queryParameters
                val people = q["people"].orEmpty().split(',').filter { it.isNotBlank() }
                require(people.isNotEmpty()) { "people=id1,id2 is required" }
                val (ep, problems) = service.portions(call.parameters["id"]!!, people, q["date"] ?: service.today(), q["occasion"] ?: "dinner")
                call.respondJson(HttpStatusCode.OK, buildJsonObject {
                    put("portions", ApiJson.encodeToJsonElement(ListSerializer(PortionView.serializer()), ep?.let(service::portionViews).orEmpty()))
                    put("problems", problems.joinToString("; ") { it.describe() })
                })
            }
            post("/recipes") {
                val recipe = call.receiveJson(Recipe.serializer())
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, "Save recipe ${recipe.title}", listOf(Change.UpsertRecipe(recipe))))
            }
            delete("/recipes/{id}") {
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, "Delete recipe", listOf(Change.DeleteRecipe(call.parameters["id"]!!))))
            }

            post("/import/url") {
                val req = call.receiveJson(UrlImportRequest.serializer())
                val result = SchemaOrgRecipeParser.parse(fetcher.fetch(req.url), req.url)
                if (result !is WebImportResult.Found) {
                    call.respondJson(HttpStatusCode.UnprocessableEntity, ErrorBody("no schema.org recipe data on that page"))
                    return@post
                }
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, "Import ${req.url}", result.recipes.map { Change.UpsertRecipe(it) }))
            }
            // Streams another app's export recipes.json in the request body, e.g.
            //   curl -H "Authorization: Bearer …" --data-binary @recipes.json "…/api/import/app-export"
            post("/import/app-export") {
                val q = call.request.queryParameters
                // One serving = the household's combined dinner, unless the caller says otherwise.
                val servingKcal = q["servingKcal"]?.toDoubleOrNull()
                    ?: service.snapshot.data.household.memberOccasionKcal(service.today())
                    ?: 660.0
                val importer = AppExportImporter(AppExportOptions(servingKcal = servingKcal))
                val recipes = mutableListOf<Recipe>()
                withContext(Dispatchers.IO) {
                    call.receiveChannel().toInputStream().reader(Charsets.UTF_8).use { reader ->
                        val buf = CharArray(64 * 1024)
                        while (true) {
                            val n = reader.read(buf)
                            if (n < 0) break
                            recipes += importer.feed(java.nio.CharBuffer.wrap(buf, 0, n))
                        }
                    }
                }
                val report = importer.finish()
                val library = service.snapshot.library.recipes.associateBy { it.id }
                val earlier = AppExportImporter.earlierCopies(library.keys, library::get)
                val result = if (recipes.isEmpty()) null else service.submit(
                    call.principal, "Import ${recipes.size} recipes from another app",
                    recipes.map { Change.UpsertRecipe(AppExportImporter.underEarlierId(it, earlier)) },
                )
                call.respondJson(HttpStatusCode.OK, buildJsonObject {
                    put("imported", report.recipes)
                    put("failed", report.failed.size)
                    put("truncated", report.truncated)
                    put("skippedEmpty", report.skippedEmpty)
                    put("atwaterOutliers", report.atwaterOutliers.size)
                    put("servingKcal", servingKcal)
                    put("status", result?.status ?: "nothing imported")
                    result?.proposalId?.let { put("proposalId", it) }
                })
            }

            get("/library/export") {
                requireAdmin(call.principal)
                call.respondText(BatchWiseJson.encode(service.snapshot.library), ContentType.Application.Json)
            }
            post("/library/import") {
                val doc = BatchWiseJson.decode(call.receiveText())
                call.respondJson(HttpStatusCode.OK, service.importLibrary(call.principal, doc))
            }

            get("/foods/search") {
                service.requireRead(call.principal, Domain.RECIPES)
                val q = call.request.queryParameters["q"] ?: throw IllegalArgumentException("q is required")
                call.respondJson(HttpStatusCode.OK, service.searchFoods(q, call.request.queryParameters["limit"]?.toIntOrNull() ?: 10)
                    .map { foodChoice(it.foodId, it.name, service.catalog()) }, ListSerializer(FoodChoice.serializer()))
            }
            get("/foods/{id}") {
                service.requireRead(call.principal, Domain.RECIPES)
                call.respondJson(HttpStatusCode.OK, service.catalog().food(call.parameters["id"]!!) ?: throw NotFoundException("food"),
                    io.github.wellnoted.batchwise.core.food.Food.serializer())
            }
            get("/products/search") {
                service.requireRead(call.principal, Domain.LISTS)
                val q = call.request.queryParameters
                val quotes = service.priceProvider(q["store"] ?: io.github.wellnoted.batchwise.core.cart.CartRouting.primarySearchStore(service.snapshot.data.household)).search(q["q"] ?: throw IllegalArgumentException("q is required"), q["limit"]?.toIntOrNull() ?: 10)
                call.respondJson(HttpStatusCode.OK, quotes.map(ProductQuoteView::of), ListSerializer(ProductQuoteView.serializer()))
            }
            get("/foods/unmapped") {
                service.requireRead(call.principal, Domain.LISTS)
                val q = call.request.queryParameters
                call.respondJson(HttpStatusCode.OK, service.unmappedFoods(q["from"], q["to"], q["limit"]?.toIntOrNull() ?: 100), ListSerializer(UnmappedFood.serializer()))
            }
            // Match unmatched ingredients. ?apply=false previews. ?recipe=id limits it to one recipe.
            post("/match") {
                val q = call.request.queryParameters
                if (q["apply"] == "false") service.requireRead(call.principal, Domain.RECIPES)
                val report = service.matchRecipes(call.principal, q["recipe"]?.let(::listOf), apply = q["apply"] != "false")
                call.respondJson(HttpStatusCode.OK, report)
            }
            post("/match/confirm") {
                val req = call.receiveJson(ConfirmMatchRequest.serializer())
                call.respondJson(HttpStatusCode.OK, service.confirmMatch(call.principal, req.name, req.foodId))
            }

            get("/plan") {
                service.requireRead(call.principal, Domain.PLAN)
                val q = call.request.queryParameters
                // `trip` names a trip's plan (an id from the household's people); without it, the household at home.
                call.respondJson(HttpStatusCode.OK, service.plan(q["from"] ?: service.today(), q["to"] ?: q["from"] ?: service.today(), service.scope(q["trip"])), ListSerializer(PlanEntry.serializer()))
            }
            // The Week and Day screens: meals with each person's portion, and day totals.
            get("/days") {
                service.requireRead(call.principal, Domain.PLAN)
                val q = call.request.queryParameters
                val from = q["from"] ?: service.today()
                call.respondJson(HttpStatusCode.OK, service.planDays(from, q["to"] ?: from, service.scope(q["trip"])))
            }
            post("/plan/generate") {
                call.respondJson(HttpStatusCode.OK, service.createPlan(call.principal, call.receiveJson(CreatePlanBody.serializer())))
            }
            put("/plan/{id}") {
                val entry = call.receiveJson(PlanEntry.serializer()).copy(id = call.parameters["id"]!!)
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, "Plan ${entry.date}", listOf(Change.UpsertPlanEntry(entry))))
            }
            delete("/plan/{id}") {
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, "Remove plan entry", listOf(Change.DeletePlanEntry(call.parameters["id"]!!))))
            }
            // Marks a meal eaten, taking each person's container when it was cooked ahead or is a leftover.
            post("/plan/{id}/eaten") {
                val req = call.receiveJson(EatenRequest.serializer())
                call.respondJson(HttpStatusCode.OK, service.markEaten(call.principal, call.parameters["id"]!!, req.people, req.eaten))
            }

            // Storage areas: named places with a type (fridge, freezer, pantry, other).
            get("/areas") {
                service.requireRead(call.principal, Domain.INVENTORY)
                call.respondJson(HttpStatusCode.OK, service.listAreas(), ListSerializer(AreaView.serializer()))
            }
            post("/areas") {
                val req = call.receiveJson(AreaRequest.serializer())
                call.respondJson(HttpStatusCode.OK, service.addArea(call.principal, req.name, parseLocation(req.type ?: throw IllegalArgumentException("type is fridge, freezer, pantry or other"))), AreaResult.serializer())
            }
            put("/areas/{id}") {
                val req = call.receiveJson(AreaRequest.serializer())
                call.respondJson(HttpStatusCode.OK, service.renameArea(call.principal, call.parameters["id"]!!, req.name), AreaResult.serializer())
            }
            delete("/areas/{id}") {
                call.respondJson(HttpStatusCode.OK, service.removeArea(call.principal, call.parameters["id"]!!, call.request.queryParameters["moveItemsTo"]), AreaResult.serializer())
            }
            get("/inventory") {
                service.requireRead(call.principal, Domain.INVENTORY)
                call.respondJson(HttpStatusCode.OK, service.snapshot.data.inventory, ListSerializer(InventoryItem.serializer()))
            }
            // Items with their use-by estimates, soonest first.
            get("/inventory/view") {
                service.requireRead(call.principal, Domain.INVENTORY)
                val q = call.request.queryParameters
                val items = service.inventoryView(q["location"]?.let(::parseLocation), q["within"]?.toIntOrNull(), q["includeOut"] != "false", q["area"])
                call.respondJson(HttpStatusCode.OK, items, ListSerializer(JsonObject.serializer()))
            }
            put("/inventory/{id}") {
                val item = call.receiveJson(InventoryItem.serializer()).copy(id = call.parameters["id"]!!)
                call.respondJson(HttpStatusCode.OK, service.saveInventoryItems(call.principal, listOf(item)))
            }
            delete("/inventory/{id}") {
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, "Remove inventory item", listOf(Change.DeleteInventoryItem(call.parameters["id"]!!))))
            }
            post("/inventory/{id}/adjust") {
                val req = call.receiveJson(AdjustRequest.serializer())
                call.respondJson(HttpStatusCode.OK, service.adjustInventory(call.principal, listOf(call.parameters["id"]!! to req.by)))
            }
            post("/inventory/{id}/level") {
                val req = call.receiveJson(LevelRequest.serializer())
                call.respondJson(HttpStatusCode.OK, service.setInventoryLevels(call.principal, listOf(call.parameters["id"]!! to parseLevel(req.level))))
            }
            post("/inventory/{id}/move") {
                val req = call.receiveJson(MoveRequest.serializer())
                call.respondJson(HttpStatusCode.OK, service.moveInventory(call.principal, call.parameters["id"]!!, req.to?.let(::parseLocation), req.count, req.area))
            }
            post("/inventory/{id}/expiry") {
                val req = call.receiveJson(ExpiryRequest.serializer())
                call.respondJson(HttpStatusCode.OK, service.setUseBy(call.principal, call.parameters["id"]!!, req.expires, req.estimated))
            }
            post("/inventory/checked") {
                call.respondJson(HttpStatusCode.OK, service.markChecked(call.principal, call.receiveJson(IdsRequest.serializer()).ids))
            }
            post("/inventory/purchases") {
                call.respondJson(HttpStatusCode.OK, service.addPurchases(call.principal, call.receiveJson(PurchasesRequest.serializer()).items))
            }
            // Link unlinked items to foods. ?apply=false previews.
            post("/inventory/link") {
                call.respondJson(HttpStatusCode.OK, service.linkInventory(call.principal, apply = call.request.queryParameters["apply"] != "false"))
            }
            get("/inventory/check") {
                service.requireRead(call.principal, Domain.INVENTORY)
                val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 8
                call.respondJson(HttpStatusCode.OK, service.inventoryCheck(limit), ListSerializer(CheckQuestion.serializer()))
            }
            get("/inventory/expiring") {
                service.requireRead(call.principal, Domain.INVENTORY)
                service.requireRead(call.principal, Domain.RECIPES)
                call.respondJson(HttpStatusCode.OK, service.expiringSoon(call.request.queryParameters["days"]?.toIntOrNull() ?: 5))
            }
            // What to move out of the freezer, and when, for the planned meals in a range.
            get("/thaw-plan") {
                val q = call.request.queryParameters
                call.respondJson(HttpStatusCode.OK, service.thawPlan(call.principal, q["from"], q["to"], q["now"]))
            }
            // Things being made: ferments, cures, starters.
            get("/processes/templates") {
                service.requireRead(call.principal, Domain.INVENTORY)
                call.respondJson(HttpStatusCode.OK, service.processTemplates(), ListSerializer(ProcessSpec.serializer()))
            }
            get("/processes") {
                call.respondJson(HttpStatusCode.OK, service.listProcesses(call.principal, call.request.queryParameters["all"] == "true"), ListSerializer(ProcessStatus.serializer()))
            }
            get("/processes/attention") {
                val within = call.request.queryParameters["within"]?.toIntOrNull() ?: 0
                call.respondJson(HttpStatusCode.OK, service.processAttention(call.principal, within), ListSerializer(ProcessStatus.serializer()))
            }
            post("/processes") {
                call.respondJson(HttpStatusCode.OK, service.startProcess(call.principal, call.receiveJson(StartProcessBody.serializer())))
            }
            post("/processes/{id}/log") {
                call.respondJson(HttpStatusCode.OK, service.logProcess(call.principal, call.parameters["id"]!!, call.receiveJsonOrEmpty(LogProcessBody.serializer())))
            }
            post("/processes/{id}/advance") {
                call.respondJson(HttpStatusCode.OK, service.advanceProcess(call.principal, call.parameters["id"]!!, call.receiveJsonOrEmpty(AdvanceProcessBody.serializer())))
            }
            post("/processes/{id}/finish") {
                call.respondJson(HttpStatusCode.OK, service.finishProcess(call.principal, call.parameters["id"]!!, call.receiveJsonOrEmpty(FinishProcessBody.serializer())))
            }
            post("/processes/{id}/discard") {
                call.respondJson(HttpStatusCode.OK, service.discardProcess(call.principal, call.parameters["id"]!!, call.receiveJsonOrEmpty(DiscardProcessBody.serializer())))
            }
            get("/cookable") {
                service.requireRead(call.principal, Domain.INVENTORY)
                service.requireRead(call.principal, Domain.RECIPES)
                val q = call.request.queryParameters
                val people = q["people"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val found = service.cookable(people, q["servings"]?.toDoubleOrNull(), q["limit"]?.toIntOrNull() ?: 20, q["all"] == "true")
                call.respondJson(HttpStatusCode.OK, found, ListSerializer(Cookable.serializer()))
            }
            post("/cook") {
                call.respondJson(HttpStatusCode.OK, service.cook(call.principal, call.receiveJson(CookBody.serializer())))
            }
            get("/barcode/{code}") {
                service.requireRead(call.principal, Domain.INVENTORY)
                call.respondJson(HttpStatusCode.OK, service.lookupBarcode(call.parameters["code"]!!.trim()))
            }
            // Names the matcher couldn't settle, across recipes and the inventory, each with candidates.
            get("/decisions") {
                val q = call.request.queryParameters
                call.respondJson(HttpStatusCode.OK, service.pendingDecisions(call.principal, q["limit"]?.toIntOrNull() ?: 50, q["offset"]?.toIntOrNull() ?: 0))
            }
            post("/decisions") {
                call.respondJson(HttpStatusCode.OK, service.answerDecisions(call.principal, call.receiveJson(AnswersRequest.serializer()).answers))
            }

            get("/shopping-list") {
                service.requireRead(call.principal, Domain.LISTS)
                service.requireRead(call.principal, Domain.PLAN)
                val q = call.request.queryParameters
                val from = q["from"] ?: service.today()
                val result = service.shoppingList(from, q["to"] ?: from, q["subtractInventory"] != "false", service.scope(q["trip"]))
                call.respondJson(HttpStatusCode.OK, ShoppingListView.of(result))
            }
            // Meals and ingredients as CSV for a spreadsheet: /export/meals.csv, /export/ingredients.csv or /export/totals.csv, for
            // from..to (default today) as the household at home or, with trip=<trip id>, one trip's party. units=us|metric.
            // The same as one formatted workbook (xlsx): Meals, Ingredients, Per person, Totals and Info sheets.
            get("/export/workbook.xlsx") {
                service.requireRead(call.principal, Domain.PLAN)
                service.requireRead(call.principal, Domain.RECIPES)
                val q = call.request.queryParameters
                val from = q["from"] ?: service.today()
                val (name, bytes) = service.exportWorkbook(from, q["to"] ?: from, service.scope(q["trip"]), parseUnitSystem(q["units"]))
                call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"$name\"")
                call.respondBytes(bytes, ContentType.parse("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"), HttpStatusCode.OK)
            }
            get("/export/{file}") {
                service.requireRead(call.principal, Domain.PLAN)
                service.requireRead(call.principal, Domain.RECIPES)
                val sheet = io.github.wellnoted.batchwise.core.export.ExportSheet.parse(call.parameters["file"]?.removeSuffix(".csv"))
                    ?: throw NotFoundException("export ${call.parameters["file"]}; meals.csv, ingredients.csv or totals.csv")
                val q = call.request.queryParameters
                val from = q["from"] ?: service.today()
                val export = service.exportMeals(from, q["to"] ?: from, service.scope(q["trip"]), parseUnitSystem(q["units"]))
                call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${export.fileName(sheet)}\"")
                call.respondText(export.sheet(sheet), ContentType.Text.CSV.withCharset(Charsets.UTF_8), HttpStatusCode.OK)
            }
            // Things to buy that no recipe asks for. The list endpoints above include them.
            get("/lists/extras") {
                service.requireRead(call.principal, Domain.LISTS)
                // The household's hand-added items, or a trip's own with `trip=<trip id>`.
                val scope = service.scope(call.request.queryParameters["trip"])
                call.respondJson(HttpStatusCode.OK, service.snapshot.data.extras.filter { it.isOn(scope) }, ListSerializer(ExtraItem.serializer()))
            }
            post("/lists/extras") {
                val items = call.receiveJson(ListSerializer(ExtraItem.serializer())).map { if (it.id.isBlank()) it.copy(id = service.newExtraId()) else it }
                // `trip=<trip id>` puts every item on that trip's list; without it each item keeps its own `tripId` (the household's when none).
                val scope = call.request.queryParameters["trip"]?.let(service::scope)
                call.respondJson(HttpStatusCode.OK, service.addExtras(call.principal, items, scope).second)
            }
            delete("/lists/extras/{id}") {
                val id = call.parameters["id"]!!
                if (service.snapshot.data.extras.none { it.id == id }) throw NotFoundException("list item")
                call.respondJson(HttpStatusCode.OK, service.submit(call.principal, "Remove an item from the list", listOf(Change.DeleteExtraItem(id))))
            }
            // ---- Kroger: status, store pick, account connection and cart ----
            get("/kroger/status") {
                service.requireRead(call.principal, Domain.LISTS)
                call.respondJson(
                    HttpStatusCode.OK,
                    service.kroger?.status() ?: KrogerStatus(
                        configured = false,
                        message = "Kroger isn't set up on the server. Set KROGER_CLIENT_ID and KROGER_CLIENT_SECRET (an app from developer.kroger.com), then restart it.",
                    ),
                )
            }
            get("/kroger/locations") {
                service.requireRead(call.principal, Domain.LISTS)
                val kroger = service.kroger ?: throw NotFoundException("Kroger isn't set up on the server")
                val zip = call.request.queryParameters["zip"] ?: throw IllegalArgumentException("zip is required")
                call.respondJson(HttpStatusCode.OK, kroger.locations(zip), ListSerializer(io.github.wellnoted.batchwise.core.cart.KrogerLocation.serializer()))
            }
            post("/kroger/location") {
                requireAdmin(call.principal)
                val kroger = service.kroger ?: throw NotFoundException("Kroger isn't set up on the server")
                val req = call.receiveJson(KrogerLocationRequest.serializer())
                call.respondJson(HttpStatusCode.OK, kroger.setLocation(req.locationId, req.name))
            }
            // The phone opens the returned URL in a browser; Kroger then redirects to /api/kroger/callback.
            post("/kroger/authorize") {
                requireAdmin(call.principal)
                val kroger = service.kroger ?: throw NotFoundException("Kroger isn't set up on the server")
                call.respondJson(HttpStatusCode.OK, KrogerAuthorizeReply(kroger.authorizeUrl()))
            }
            get("/kroger/callback") {
                val kroger = service.kroger
                val q = call.request.queryParameters
                val page = when {
                    kroger == null -> HttpStatusCode.NotFound to krogerPage("Kroger isn't set up", "This server has no Kroger app configured.")
                    q["error"] != null -> HttpStatusCode.BadRequest to krogerPage("Kroger wasn't connected", "Kroger reported: ${q["error_description"] ?: q["error"]}. Go back to the app and try again.")
                    q["code"] == null || q["state"] == null -> HttpStatusCode.BadRequest to krogerPage("Kroger wasn't connected", "This page needs the sign-in reply from Kroger. Start again from the app.")
                    else -> try {
                        kroger.completeAuthorization(q["code"]!!, q["state"]!!)
                        HttpStatusCode.OK to krogerPage("Kroger connected", "You can close this page and go back to BatchWise.")
                    } catch (e: IllegalArgumentException) {
                        HttpStatusCode.BadRequest to krogerPage("Kroger wasn't connected", e.message ?: "Start again from the app.")
                    } catch (e: io.github.wellnoted.batchwise.server.prices.PriceProviderException) {
                        HttpStatusCode.BadGateway to krogerPage("Kroger wasn't connected", e.message ?: "Kroger refused the sign-in.")
                    }
                }
                call.respondText(page.second, ContentType.Text.Html, page.first)
            }
            post("/kroger/disconnect") {
                requireAdmin(call.principal)
                val kroger = service.kroger ?: throw NotFoundException("Kroger isn't set up on the server")
                call.respondJson(HttpStatusCode.OK, kroger.disconnect())
            }
            // Adds lines (UPC + packages) to the connected shopper's cart. 409 with `not_connected` when nobody has signed in.
            post("/kroger/cart") {
                service.requireRead(call.principal, Domain.LISTS)
                if (!call.principal.can(Domain.LISTS, io.github.wellnoted.batchwise.server.auth.Access.PROPOSE)) throw ForbiddenException("${call.principal.name} may not change lists")
                val kroger = service.kroger ?: throw NotFoundException("Kroger isn't set up on the server")
                val req = call.receiveJson(KrogerCartRequest.serializer())
                val lines = req.lines.map { l ->
                    require(l.sku.isNotBlank() && l.quantity > 0) { "each line needs a sku and a positive quantity" }
                    io.github.wellnoted.batchwise.core.cart.CartLine(l.sku, l.quantity, l.name.ifBlank { l.sku })
                }
                try {
                    kroger.addToCart(lines)
                    call.respondJson(HttpStatusCode.OK, buildJsonObject { put("status", "added"); put("count", lines.size) })
                } catch (e: io.github.wellnoted.batchwise.server.prices.KrogerNotConnectedException) {
                    call.respondJson(HttpStatusCode.Conflict, buildJsonObject { put("status", "not_connected"); put("error", e.message ?: "Kroger isn't connected") })
                } catch (e: io.github.wellnoted.batchwise.server.prices.PriceProviderException) {
                    call.respondJson(HttpStatusCode.BadGateway, ErrorBody(e.message ?: "Kroger refused the request"))
                }
            }
            get("/carts/walmart") {
                service.requireRead(call.principal, Domain.LISTS)
                service.requireRead(call.principal, Domain.PLAN)
                val q = call.request.queryParameters
                val from = q["from"] ?: service.today()
                val to = q["to"] ?: from
                // A trip's list is its own: `trip=<trip id>` builds, records and resets under the trip's key.
                val scope = service.scope(q["trip"])
                if (q["reset"] == "true") service.resetCartPushes(from, to, scope)
                when (val h = service.walmartLinks(call.principal, from, to, onlyNew = q["onlyNew"] != "false", markPushed = q["markPushed"] != "false", scope = scope)) {
                    is CartHandoff.OpenUrls -> call.respondJson(HttpStatusCode.OK, buildJsonObject {
                        put("urls", ApiJson.encodeToJsonElement(ListSerializer(String.serializer()), h.urls))
                        put("unmapped", ApiJson.encodeToJsonElement(ListSerializer(String.serializer()), h.unmapped))
                        put("notes", ApiJson.encodeToJsonElement(ListSerializer(String.serializer()), h.notes))
                    })
                    is CartHandoff.Unsupported -> call.respondJson(HttpStatusCode.UnprocessableEntity, ErrorBody(h.reason))
                }
            }

            get("/proposals") {
                val status = call.request.queryParameters["status"]?.uppercase()
                val mine = service.store.proposals
                    .filter { call.principal.admin || it.actorId == call.principal.id }
                    .filter { status == null || it.status.name == status }
                call.respondJson(HttpStatusCode.OK, mine.map { it.view() }, ListSerializer(ProposalView.serializer()))
            }
            get("/proposals/{id}") {
                val p = service.store.proposals.firstOrNull { it.id == call.parameters["id"] } ?: throw NotFoundException("proposal")
                if (!call.principal.admin && p.actorId != call.principal.id) throw ForbiddenException("not your proposal")
                call.respondJson(HttpStatusCode.OK, p, Proposal.serializer())
            }
            post("/proposals/{id}/approve") {
                val force = call.request.queryParameters["force"] == "true"
                call.respondJson(HttpStatusCode.OK, service.decide(call.principal, call.parameters["id"]!!, approve = true, force = force))
            }
            post("/proposals/{id}/reject") {
                call.respondJson(HttpStatusCode.OK, service.decide(call.principal, call.parameters["id"]!!, approve = false))
            }
            post("/proposals/{id}/reopen") {
                call.respondJson(HttpStatusCode.OK, service.reopen(call.principal, call.parameters["id"]!!))
            }
            get("/inbox") {
                requireAdmin(call.principal)
                call.respondJson(HttpStatusCode.OK, service.inbox(call.principal), ListSerializer(InboxNotice.serializer()))
            }
            get("/audit") {
                requireAdmin(call.principal)
                val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 100
                val undone = service.store.auditIndex.mapNotNull { it.undoOf }.toSet()
                val events = service.store.readAudit(limit).map { AuditView.of(it, it.id in undone) }
                call.respondJson(HttpStatusCode.OK, events, ListSerializer(AuditView.serializer()))
            }
            post("/audit/{id}/undo") {
                val force = call.request.queryParameters["force"] == "true"
                call.respondJson(HttpStatusCode.OK, service.undo(call.principal, call.parameters["id"]!!, force))
            }

            get("/sync/snapshot") {
                call.respondJson(HttpStatusCode.OK, service.syncSnapshot(call.principal))
            }
            get("/sync/photos") {
                call.respondJson(HttpStatusCode.OK, service.syncPhotos(call.principal))
            }
            get("/sync/changes") {
                val q = call.request.queryParameters
                call.respondJson(HttpStatusCode.OK, service.syncChanges(call.principal, q["after"]?.toLongOrNull() ?: 0, q["limit"]?.toIntOrNull() ?: 200))
            }
            post("/sync/push") {
                call.respondJson(HttpStatusCode.OK, service.syncPush(call.principal, call.receiveJson(SyncPush.serializer())))
            }
        }
    }

    OAuthRoutes.install(this, OAuthService(service.store), config)
    WebRoutes.install(this, service, config, BrowserSignIn(service.store))
    CalendarRoutes.install(this, service, config)
    BatchWiseMcp.install(this, service, fetcher, config, images)
}

private const val IMAGE_CACHE = "private, max-age=31536000, immutable"

private fun missingImages(images: ImageStore, have: List<String>, max: Int): ImageMissing {
    require(have.size <= max) { "at most $max hashes at a time" }
    have.firstOrNull { !ImageHash.isValid(it) }?.let { throw IllegalArgumentException("'${it.take(80)}' is not a lowercase SHA-256 in hex") }
    return ImageMissing(images.missing(have))
}

/**
 * Reads a photo upload (JPEG, PNG or WebP, as its Content-Type says), stores it and returns its SHA-256.
 * The image store checks the bytes are what the header claims.
 */
private suspend fun ApplicationCall.receivePhoto(images: ImageStore): String {
    val declared = ImageStore.kindOfMime(request.header(HttpHeaders.ContentType))
        ?: throw ImageRejected(415, "Content-Type must be image/jpeg, image/png or image/webp")
    val max = images.maxBytes
    if ((request.header(HttpHeaders.ContentLength)?.toLongOrNull() ?: 0L) > max) throw ImageRejected(413, "photos can be at most ${max / 1024} KB")
    val bytes = receiveChannel().readRemaining(max + 1L).readByteArray()
    if (bytes.size > max) throw ImageRejected(413, "photos can be at most ${max / 1024} KB")
    val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    withContext(Dispatchers.IO) { images.put(sha, declared, bytes) }
    return sha
}

private fun requireAdmin(p: Principal) {
    if (!p.admin) throw ForbiddenException("this needs a household device token")
}

suspend fun <T> ApplicationCall.respondJson(status: HttpStatusCode, value: T, serializer: KSerializer<T>) =
    respondText(ApiJson.encodeToString(serializer, value), ContentType.Application.Json, status)

suspend inline fun <reified T> ApplicationCall.respondJson(status: HttpStatusCode, value: T) =
    respondText(ApiJson.encodeToString(kotlinx.serialization.serializer<T>(), value), ContentType.Application.Json, status)

suspend fun <T> ApplicationCall.receiveJson(serializer: KSerializer<T>): T =
    runCatching { ApiJson.decodeFromString(serializer, receiveText()) }
        .getOrElse { throw IllegalArgumentException("invalid request body: ${it.message?.take(300)}") }

/** Like [receiveJson], with no body read as `{}`, for requests whose fields are all optional. */
suspend fun <T> ApplicationCall.receiveJsonOrEmpty(serializer: KSerializer<T>): T =
    runCatching { ApiJson.decodeFromString(serializer, receiveText().ifBlank { "{}" }) }
        .getOrElse { throw IllegalArgumentException("invalid request body: ${it.message?.take(300)}") }

