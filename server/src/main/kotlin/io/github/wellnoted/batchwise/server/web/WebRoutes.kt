package io.github.wellnoted.batchwise.server.web

import io.github.wellnoted.batchwise.server.BatchWiseService
import io.github.wellnoted.batchwise.server.BrowserSignIn
import io.github.wellnoted.batchwise.server.Config
import io.github.wellnoted.batchwise.server.ForbiddenException
import io.github.wellnoted.batchwise.server.IssuedBrowser
import io.github.wellnoted.batchwise.server.auth.Pairing
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.QrText
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.Serializable
import java.net.URI

@Serializable
data class BrowserCodeRequest(val code: String, val deviceName: String = "browser")

@Serializable
data class BrowserLoginRequest(val deviceName: String = "browser")

@Serializable
data class BrowserLoginStarted(val id: String, val code: String, val uri: String, val qrSvg: String, val expiresAt: String)

@Serializable
data class BrowserLoginStatus(val status: String)

/** A phone approving the browser whose QR it scanned. [household] signs it in without a profile. */
@Serializable
data class BrowserApproval(val code: String, val personId: String? = null, val household: Boolean = false)

@Serializable
data class BrowserCodeOffer(val code: String, val expiresAt: String, val personId: String? = null)

@Serializable
data class NewBrowserCode(val personId: String? = null, val minutes: Long = 10)

/** Who this browser is: the device, and the profile it's signed in as (none for a household session). */
@Serializable
data class WebMe(
    val deviceId: String,
    val deviceName: String,
    val personId: String?,
    val personName: String?,
    val serverName: String,
    val today: String,
    val lastSeq: Long,
)

/** What changed since `after`: the record keys touched (not the changes themselves) and the pending proposals. */
@Serializable
data class SyncHead(val lastSeq: Long, val keys: List<String>, val truncated: Boolean, val pendingProposals: Int)

/**
 * The browser app: its files at `/app/`, and browser sign-in under `/api/web/`.
 * A signed-in browser holds its device token in the `bw_session` cookie, which
 * page scripts can't read. Requests that authenticate by that cookie get the
 * Host, Origin and CSRF checks in [checkBrowserRequest]; bearer requests don't
 * change.
 */
object WebRoutes {
    const val SESSION_COOKIE = "bw_session"
    private const val LOGIN_COOKIE = "bw_login"
    const val CSRF_HEADER = "X-BatchWise-Csrf"

    private val loginPoll = Regex("^/api/web/login/[A-Za-z0-9]{1,40}$")

    /** Sign-in requests that need no token. Everything else under `/api/web` does. */
    fun isPublic(method: HttpMethod, path: String): Boolean =
        (method == HttpMethod.Post && (path == "/api/web/session" || path == "/api/web/login")) ||
            (method == HttpMethod.Get && loginPoll.matches(path))

    // No inline scripts or styles, nothing from elsewhere. Imported recipe text is only ever set as text.
    private const val CSP = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob: data:; " +
        "connect-src 'self'; font-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'; object-src 'none'"

    /** The device token in this request's session cookie, if any. */
    fun cookieToken(call: ApplicationCall): String? = call.request.cookies[SESSION_COOKIE]?.takeIf { it.startsWith("bw_") }

    /**
     * Refuses a cookie-authenticated (or cookie-setting) request that could come from
     * another site: a Host outside `BATCHWISE_ALLOWED_HOSTS` (DNS rebinding), an
     * Origin other than this host, or a write without the CSRF header, which a
     * cross-site form can't add and a cross-site script can't without a CORS
     * preflight this server never grants. Null when the request is fine.
     */
    fun checkBrowserRequest(call: ApplicationCall, config: Config): String? {
        val host = call.request.header(HttpHeaders.Host)?.trim()?.lowercase() ?: return "missing Host header"
        if (config.dnsRebindingProtection) {
            val name = OAuthRoutes.hostName(host) ?: return "invalid Host header"
            if (config.allowedHosts.none { it.equals(name, ignoreCase = true) }) return "Host $name isn't in BATCHWISE_ALLOWED_HOSTS"
        }
        call.request.header(HttpHeaders.Origin)?.let { origin ->
            val authority = runCatching { URI(origin).rawAuthority?.lowercase() }.getOrNull()
            if (authority != host) return "cross-origin request refused"
        }
        val m = call.request.httpMethod
        if (m != HttpMethod.Get && m != HttpMethod.Head && call.request.header(CSRF_HEADER) != "1") return "missing $CSRF_HEADER header"
        return null
    }

    /**
     * Whether the browser reached this server over https. Tailscale serve proxies to
     * plain http on 127.0.0.1, so besides the request itself this trusts
     * `X-Forwarded-Proto`, and a host named by an https `BATCHWISE_PUBLIC_URL` or
     * `BATCHWISE_OAUTH_BASE_URL`.
     */
    fun isHttps(call: ApplicationCall, config: Config): Boolean {
        if (call.request.origin.scheme == "https" || call.request.header("X-Forwarded-Proto").equals("https", ignoreCase = true)) return true
        val name = call.request.header(HttpHeaders.Host)?.let(OAuthRoutes::hostName) ?: return false
        return listOfNotNull(config.publicUrl, config.oauthBaseUrl).any { u ->
            runCatching { URI(u) }.getOrNull()?.let { it.scheme == "https" && it.host.equals(name, ignoreCase = true) } == true
        }
    }

    fun install(app: Application, service: BatchWiseService, config: Config, signIn: BrowserSignIn) {
        val files = AppFiles()
        app.routing {
            // Open the server's address and land in the app, like any self-hosted web app.
            get("/") { call.respondRedirect("/app/") }
            get("/app") { call.respondRedirect("/app/") }

            get("/app/{path...}") {
                val path = call.parameters.getAll("path").orEmpty().joinToString("/")
                // Paths without a file extension are the app's own pages (/app/recipes/x): reloads and links land on index.html.
                val file = files.get(path) ?: if ('.' !in path.substringAfterLast('/')) files.get("index.html") else null
                if (file == null) return@get call.respondText("not found", status = HttpStatusCode.NotFound)
                call.response.header("Content-Security-Policy", CSP)
                call.response.header("X-Content-Type-Options", "nosniff")
                call.response.header("Referrer-Policy", "no-referrer")
                call.response.header("X-Frame-Options", "DENY")
                // File names carry no content hash, so the browser checks back each time; an unchanged file is a 304.
                call.response.header(HttpHeaders.CacheControl, "no-cache")
                call.response.header(HttpHeaders.ETag, file.etag)
                call.response.header(HttpHeaders.Vary, HttpHeaders.AcceptEncoding)
                val wanted = call.request.header(HttpHeaders.IfNoneMatch)?.split(',')?.map { it.trim().removePrefix("W/") }.orEmpty()
                if (file.etag in wanted || "*" in wanted) return@get call.respond(HttpStatusCode.NotModified)
                val gzip = file.gzip?.takeIf { call.request.header(HttpHeaders.AcceptEncoding)?.contains("gzip") == true }
                if (gzip != null) {
                    call.response.header(HttpHeaders.ContentEncoding, "gzip")
                    call.respondBytes(gzip, file.type)
                } else {
                    call.respondBytes(file.bytes, file.type)
                }
            }

            // ---- Sign-in (public: the code or the approved QR is the credential) ----

            post("/api/web/session") {
                call.requireBrowser(config)
                val req = call.receiveJson(BrowserCodeRequest.serializer())
                val issued = signIn.redeemCode(req.code, req.deviceName)
                call.setSession(issued, config)
                call.respondJson(HttpStatusCode.OK, me(service, config, issued.record.id, issued.record.name, issued.record.personId))
            }

            post("/api/web/login") {
                call.requireBrowser(config)
                val req = call.receiveJsonOrEmpty(BrowserLoginRequest.serializer())
                val started = signIn.startLogin(req.deviceName)
                val url = config.publicUrl ?: call.requestBaseUrl()
                val uri = Pairing.browserUri(url, started.id, started.code)
                call.response.cookies.append(
                    Cookie(LOGIN_COOKIE, started.secret, maxAge = 300, path = "/api/web/login", httpOnly = true, secure = isHttps(call, config), extensions = mapOf("SameSite" to "Strict")),
                )
                call.respondJson(HttpStatusCode.OK, BrowserLoginStarted(started.id, started.code, uri, QrText.svg(uri), started.expiresAt.toString()))
            }

            get("/api/web/login/{id}") {
                call.requireBrowser(config)
                val issued = signIn.collect(call.parameters["id"]!!, call.request.cookies[LOGIN_COOKIE])
                if (issued == null) return@get call.respondJson(HttpStatusCode.OK, BrowserLoginStatus("waiting"))
                call.setSession(issued, config)
                call.response.cookies.append(Cookie(LOGIN_COOKIE, "", maxAge = 0, path = "/api/web/login", httpOnly = true))
                call.respondJson(HttpStatusCode.OK, BrowserLoginStatus("signed-in"))
            }

            // ---- Signed in (device token, by cookie or bearer) ----

            // A phone that scanned the browser's QR. The browser takes the phone's profile unless another is named.
            post("/api/web/login/{id}/approve") {
                val p = call.principal
                requireDevice(p)
                val req = call.receiveJson(BrowserApproval.serializer())
                val ownPerson = service.store.tokens.firstOrNull { it.id == p.id }?.personId
                val login = signIn.approve(p.name, call.parameters["id"], req.code, req.personId, ownPerson, req.household)
                call.respondJson(HttpStatusCode.OK, BrowserLoginStatus(if (login.personId != null) "approved:${login.personId}" else "approved"))
            }

            // "Sign in a browser" from a browser or phone that's already in: a short code to type elsewhere.
            post("/api/web/codes") {
                val p = call.principal
                requireDevice(p)
                val req = call.receiveJsonOrEmpty(NewBrowserCode.serializer())
                req.personId?.let { id -> service.snapshot.data.household.person(id) ?: throw IllegalArgumentException("no household member '$id'") }
                val (code, expires) = signIn.createCode(p.name, req.personId, java.time.Duration.ofMinutes(req.minutes.coerceIn(1, 60)))
                call.respondJson(HttpStatusCode.OK, BrowserCodeOffer(code, expires.toString(), req.personId))
            }

            get("/api/web/me") {
                val p = call.principal
                requireDevice(p)
                val record = service.store.tokens.firstOrNull { it.id == p.id }
                call.respondJson(HttpStatusCode.OK, me(service, config, p.id, p.name, record?.personId))
            }

            // Sign out: this browser's token is revoked, not just forgotten.
            delete("/api/web/session") {
                val p = call.principal
                service.store.updateTokens { list -> list.filterNot { it.id == p.id } }
                call.response.cookies.append(Cookie(SESSION_COOKIE, "", maxAge = 0, path = "/", httpOnly = true, extensions = mapOf("SameSite" to "Strict")))
                call.respondJson(HttpStatusCode.OK, BrowserLoginStatus("signed-out"))
            }

            // What a browser polls to stay current: cheap, from the audit index, without change payloads.
            get("/api/sync/head") {
                requireDevice(call.principal)
                val after = call.request.queryParameters["after"]?.toLongOrNull() ?: 0
                val index = service.store.auditIndex
                val keys = LinkedHashSet<String>()
                var truncated = false
                for (e in index.asReversed()) {
                    if (e.seq <= after) break
                    if (keys.size + e.keys.size > MAX_HEAD_KEYS) { truncated = true; break }
                    keys += e.keys
                }
                val pending = service.store.proposals.count { it.status.name == "PENDING" }
                call.respondJson(HttpStatusCode.OK, SyncHead(service.store.lastSeq, keys.toList(), truncated, pending))
            }
        }
    }

    private const val MAX_HEAD_KEYS = 500

    private fun me(service: BatchWiseService, config: Config, id: String, name: String, personId: String?): WebMe {
        val person = personId?.let { service.snapshot.data.household.person(it) }
        return WebMe(id, name, person?.id, person?.name, config.serverName, service.today(), service.store.lastSeq)
    }

    private fun requireDevice(p: Principal) {
        if (!p.admin) throw ForbiddenException("this needs a household device")
    }

    private fun ApplicationCall.requireBrowser(config: Config) {
        checkBrowserRequest(this, config)?.let { throw ForbiddenException(it) }
    }

    private fun ApplicationCall.setSession(issued: IssuedBrowser, config: Config) {
        // A year: the browser stays signed in until it signs out or is revoked, like a paired phone.
        response.cookies.append(
            Cookie(SESSION_COOKIE, issued.token, maxAge = 365 * 24 * 3600, path = "/", httpOnly = true, secure = isHttps(this, config), extensions = mapOf("SameSite" to "Strict")),
        )
    }

    private fun ApplicationCall.requestBaseUrl(): String = request.origin.let { o ->
        val default = (o.scheme == "https" && o.serverPort == 443) || (o.scheme == "http" && o.serverPort == 80)
        "${o.scheme}://${o.serverHost}" + if (default) "" else ":${o.serverPort}"
    }
}
