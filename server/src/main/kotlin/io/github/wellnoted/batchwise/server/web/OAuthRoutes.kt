package io.github.wellnoted.batchwise.server.web

import io.github.wellnoted.batchwise.server.AuthorizeRequest
import io.github.wellnoted.batchwise.server.ClientRegistration
import io.github.wellnoted.batchwise.server.Config
import io.github.wellnoted.batchwise.server.OAuthException
import io.github.wellnoted.batchwise.server.OAuthService
import io.github.wellnoted.batchwise.server.TooManyAttemptsException
import io.github.wellnoted.batchwise.server.auth.OAuthClient
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.receiveParameters
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.modelcontextprotocol.kotlin.sdk.server.DnsRebindingProtection
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * OAuth 2.1 for remote MCP clients: discovery (RFC 9728, RFC 8414), client
 * registration (RFC 7591), an approval page that needs a code from the CLI, the
 * token endpoint and revocation (RFC 7009). The token it issues is an ordinary
 * BatchWise token bound to `/mcp`.
 */
object OAuthRoutes {
    /** The paths Funnel has to publish besides `/mcp`. None of them needs a bearer token. */
    val PUBLIC_PATHS = setOf(
        "/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp",
        "/.well-known/oauth-authorization-server", "/.well-known/openid-configuration",
        "/register", "/authorize", "/token", "/revoke",
    )

    /**
     * Where OAuth clients reach this server: `BATCHWISE_OAUTH_BASE_URL`, else the request's
     * own scheme and host, but only if that host is in `BATCHWISE_ALLOWED_HOSTS`. Null if neither.
     */
    fun baseUrl(call: ApplicationCall, config: Config): String? {
        config.oauthBaseUrl?.let { return it }
        val host = call.request.header(HttpHeaders.Host)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val name = hostName(host) ?: return null
        if (config.allowedHosts.none { it.equals(name, ignoreCase = true) }) return null
        val loopback = name in setOf("localhost", "127.0.0.1", "[::1]")
        val scheme = call.request.header("X-Forwarded-Proto")?.lowercase()?.takeIf { it == "http" || it == "https" }
            ?: if (loopback) "http" else "https"
        return "$scheme://${host.lowercase()}"
    }

    /** The host name of a Host header, without its port, lower-cased. Null if it isn't a plain host name or address. */
    internal fun hostName(host: String): String? = when {
        host.startsWith("[") -> host.substringBefore(']', "").takeIf { it.isNotEmpty() }?.plus("]")
        else -> host.substringBefore(':').takeIf { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '-' } }
    }?.lowercase()

    fun install(app: Application, oauth: OAuthService, config: Config) {
        app.routing {
            // The same Host (and Origin) check as /mcp, so a rebound DNS name can't drive these either.
            fun Route.guarded(path: String, build: Route.() -> Unit) = route(path) {
                if (config.dnsRebindingProtection) install(DnsRebindingProtection) { allowedHosts = config.allowedHosts }
                build()
            }

            guarded("/.well-known") {
                val resource: suspend ApplicationCall.() -> Unit = {
                    withBase(config) { base ->
                        respondJsonText(buildJsonObject {
                            put("resource", "$base/mcp")
                            put("authorization_servers", buildJsonArray { add(JsonPrimitive(base)) })
                            put("bearer_methods_supported", buildJsonArray { add(JsonPrimitive("header")) })
                            put("resource_name", config.serverName)
                        }.toString())
                    }
                }
                get("/oauth-protected-resource") { call.resource() }
                get("/oauth-protected-resource/mcp") { call.resource() }
                // Gemini takes the first discovery URL that answers and doesn't try the others, so both answer 200 with the same document.
                val server: suspend ApplicationCall.() -> Unit = { withBase(config) { base -> respondJsonText(serverMetadata(base)) } }
                get("/oauth-authorization-server") { call.server() }
                get("/openid-configuration") { call.server() }
            }

            guarded("/register") {
                post {
                    call.oauthErrors {
                        val body = runCatching { ApiJson.decodeFromString(ClientRegistration.serializer(), call.receiveText()) }
                            .getOrElse { throw OAuthException("invalid_client_metadata", "the body must be a JSON client registration") }
                        val registered = oauth.register(body)
                        call.noStore()
                        call.respondText(ApiJson.encodeToString(io.github.wellnoted.batchwise.server.RegisteredClient.serializer(), registered), ContentType.Application.Json, HttpStatusCode.Created)
                    }
                }
            }

            guarded("/authorize") {
                get { call.withBase(config) { base -> authorize(oauth, base, request.queryParameters, posted = false) } }
                post { call.withBase(config) { base -> authorize(oauth, base, receiveParameters(), posted = true) } }
            }

            guarded("/token") {
                post {
                    call.oauthErrors {
                        val form = call.receiveParameters()
                        val client = call.clientFrom(oauth, form) ?: throw OAuthException("invalid_client", "client_id is required", 401)
                        val tokens = when (form["grant_type"]) {
                            "authorization_code" -> oauth.exchangeCode(client, form["code"], form["redirect_uri"], form["code_verifier"], form["resource"])
                            "refresh_token" -> oauth.refresh(client, form["refresh_token"], form["resource"])
                            else -> throw OAuthException("unsupported_grant_type", "grant_type must be authorization_code or refresh_token")
                        }
                        call.noStore()
                        call.respondJsonText(ApiJson.encodeToString(io.github.wellnoted.batchwise.server.OAuthTokens.serializer(), tokens))
                    }
                }
            }

            guarded("/revoke") {
                post {
                    call.oauthErrors {
                        val form = call.receiveParameters()
                        oauth.revoke(call.clientFrom(oauth, form), form["token"])
                        // RFC 7009: 200 whether or not the token was known.
                        call.noStore()
                        call.respondText("", ContentType.Application.Json, HttpStatusCode.OK)
                    }
                }
            }
        }
    }

    private fun serverMetadata(base: String): String {
        fun list(vararg v: String) = buildJsonArray { v.forEach { add(JsonPrimitive(it)) } }
        return buildJsonObject {
            put("issuer", base)
            put("authorization_endpoint", "$base/authorize")
            put("token_endpoint", "$base/token")
            put("registration_endpoint", "$base/register")
            put("revocation_endpoint", "$base/revoke")
            put("response_types_supported", list("code"))
            put("grant_types_supported", list("authorization_code", "refresh_token"))
            put("code_challenge_methods_supported", list("S256"))
            put("token_endpoint_auth_methods_supported", list("none", "client_secret_post", "client_secret_basic"))
            put("revocation_endpoint_auth_methods_supported", list("none", "client_secret_post", "client_secret_basic"))
            put("authorization_response_iss_parameter_supported", true)
        }.toString()
    }

    /** The approval page (GET) and its form post (POST). */
    private suspend fun ApplicationCall.authorize(oauth: OAuthService, base: String, p: Parameters, posted: Boolean) {
        val client = try {
            oauth.client(p["client_id"], p["redirect_uri"])
        } catch (e: OAuthException) {
            // Never redirect to a URI the client didn't register.
            return respondPage(HttpStatusCode.BadRequest, errorPage("This sign-in link isn't valid: ${e.message}. Start again from the app."))
        }
        val redirect = p["redirect_uri"]!!
        val req = try {
            oauth.authorizeRequest(client, redirect, p["response_type"], p["code_challenge"], p["code_challenge_method"], p["resource"], p["state"], "$base/mcp")
        } catch (e: OAuthException) {
            return redirectBack(redirect, base, p["state"], posted, "error" to e.error, "error_description" to (e.message ?: e.error))
        }
        if (!posted) return respondPage(HttpStatusCode.OK, approvalPage(req, p, null))
        if (p["decision"] != "approve") return redirectBack(redirect, base, req.state, true, "error" to "access_denied", "error_description" to "the owner declined")
        val scopes = OAuthService.scopes(planDirect = p["plan_direct"] == "on", inventoryDirect = p["inventory_direct"] == "on")
        val code = try {
            oauth.approve(req, p["approval_code"].orEmpty(), scopes)
        } catch (e: TooManyAttemptsException) {
            return respondPage(HttpStatusCode.TooManyRequests, approvalPage(req, p, e.message))
        } catch (e: OAuthException) {
            return respondPage(HttpStatusCode.BadRequest, approvalPage(req, p, e.message))
        }
        redirectBack(redirect, base, req.state, true, "code" to code)
    }

    private suspend fun ApplicationCall.redirectBack(redirect: String, base: String, state: String?, posted: Boolean, vararg values: Pair<String, String>) {
        val query = (values.toList() + listOfNotNull(state?.let { "state" to it }) + ("iss" to base))
            .joinToString("&") { (k, v) -> "$k=${enc(v)}" }
        response.header(HttpHeaders.Location, redirect + (if ('?' in redirect) "&" else "?") + query)
        noStore()
        respondText("", ContentType.Text.Plain, if (posted) HttpStatusCode.SeeOther else HttpStatusCode.Found)
    }

    private fun redirectHost(uri: String): String = runCatching {
        val u = URI(uri)
        u.host + if (u.port > 0) ":${u.port}" else ""
    }.getOrDefault(uri)

    private fun approvalPage(req: AuthorizeRequest, p: Parameters, error: String?): String {
        val hidden = listOf("client_id", "redirect_uri", "response_type", "code_challenge", "code_challenge_method", "state", "resource", "scope")
            .mapNotNull { k -> p[k]?.let { "<input type=\"hidden\" name=\"$k\" value=\"${it.esc()}\">" } }.joinToString("")
        val host = redirectHost(req.redirectUri)
        val loopback = host.startsWith("127.0.0.1") || host.startsWith("localhost")
        val checked = { k: String -> if (p[k] == "on") " checked" else "" }
        return page(
            "Allow ${req.client.name}?",
            (error?.let { "<p class=\"err\">${it.esc()}</p>" } ?: "") +
                "<p><b>${req.client.name.esc()}</b> wants to use BatchWise through <code>${req.resource.esc()}</code>.</p>" +
                "<p>It will send you back to <b>${host.esc()}</b>" + (if (loopback) " (a program on the computer you're using)" else "") + ".</p>" +
                "<p>Writes become proposals you approve in the app, unless you tick below.</p>" +
                "<form method=\"post\" action=\"/authorize\">$hidden" +
                "<label>Approval code<br><input name=\"approval_code\" autocomplete=\"off\" autocapitalize=\"characters\" spellcheck=\"false\" required placeholder=\"XXXX-XXXX\"></label>" +
                "<p class=\"hint\">Run <code>batchwise-server oauth code</code> on the server to get one.</p>" +
                "<label class=\"c\"><input type=\"checkbox\" name=\"plan_direct\"${checked("plan_direct")}> Change the meal plan directly</label>" +
                "<label class=\"c\"><input type=\"checkbox\" name=\"inventory_direct\"${checked("inventory_direct")}> Change the inventory directly</label>" +
                "<p><button name=\"decision\" value=\"approve\">Allow</button> " +
                "<button name=\"decision\" value=\"deny\" formnovalidate class=\"no\">Deny</button></p></form>",
        )
    }

    private fun errorPage(message: String) = page("Can't sign in", "<p>${message.esc()}</p>")

    private fun page(title: String, body: String) =
        "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>BatchWise</title>" +
            "<style>body{font-family:sans-serif;max-width:32rem;margin:2rem auto;padding:0 1rem;line-height:1.4}input[name=approval_code]{font-size:1.4rem;letter-spacing:.1em;width:12rem;margin:.3rem 0}" +
            "label.c{display:block;margin:.4rem 0}button{font-size:1rem;padding:.5rem 1.2rem}.err{color:#b00020}.hint{color:#555;font-size:.9rem}</style></head>" +
            "<body><h1>${title.esc()}</h1>$body</body></html>"

    private suspend fun ApplicationCall.respondPage(status: HttpStatusCode, html: String) {
        noStore()
        response.header("X-Frame-Options", "DENY")
        response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'")
        response.header("Referrer-Policy", "no-referrer")
        respondText(html, ContentType.Text.Html.withParameter("charset", "utf-8"), status)
    }

    /** The client calling `/token` or `/revoke`: HTTP Basic, or client_id (and client_secret) in the form. Null if none was named. */
    private fun ApplicationCall.clientFrom(oauth: OAuthService, form: Parameters): OAuthClient? {
        val basic = request.header(HttpHeaders.Authorization)?.takeIf { it.startsWith("Basic ", ignoreCase = true) }?.let { h ->
            val decoded = runCatching { String(Base64.getDecoder().decode(h.substring(6).trim()), Charsets.UTF_8) }
                .getOrElse { throw OAuthException("invalid_client", "malformed Basic credentials", 401) }
            if (':' !in decoded) throw OAuthException("invalid_client", "malformed Basic credentials", 401)
            dec(decoded.substringBefore(':')) to dec(decoded.substringAfter(':'))
        }
        val id = basic?.first ?: form["client_id"] ?: return null
        return oauth.authenticateClient(id, basic?.second ?: form["client_secret"])
    }

    private suspend fun ApplicationCall.withBase(config: Config, block: suspend ApplicationCall.(String) -> Unit) {
        val base = baseUrl(this, config)
            ?: return respondJsonText(
                """{"error":"server_error","error_description":"set BATCHWISE_OAUTH_BASE_URL, or add this host to BATCHWISE_ALLOWED_HOSTS"}""",
                HttpStatusCode.InternalServerError,
            )
        block(base)
    }

    private suspend fun ApplicationCall.oauthErrors(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: OAuthException) {
            if (e.status == 401 && request.header(HttpHeaders.Authorization)?.startsWith("Basic ", ignoreCase = true) == true) {
                response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"batchwise\"")
            }
            noStore()
            respondJsonText(oauthError(e.error, e.message), HttpStatusCode.fromValue(e.status))
        } catch (e: TooManyAttemptsException) {
            respondJsonText(oauthError("slow_down", e.message), HttpStatusCode.TooManyRequests)
        }
    }

    private fun oauthError(error: String, description: String?) = buildJsonObject {
        put("error", error)
        description?.let { put("error_description", it) }
    }.toString()

    private fun ApplicationCall.noStore() {
        response.header(HttpHeaders.CacheControl, "no-store")
        response.header(HttpHeaders.Pragma, "no-cache")
    }

    private suspend fun ApplicationCall.respondJsonText(json: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respondText(json, ContentType.Application.Json, status)

    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
    private fun dec(s: String) = URLDecoder.decode(s, Charsets.UTF_8)
    private fun String.esc() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
}
