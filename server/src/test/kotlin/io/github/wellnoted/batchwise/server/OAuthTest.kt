package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.state.Domain
import io.github.wellnoted.batchwise.server.auth.Access
import io.github.wellnoted.batchwise.server.auth.OAuthRules
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.HttpClient
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OAuthTest {
    private val base = "https://surface-studio.tailfdd689.ts.net"
    private val gemini = "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-1234-surface-studio.tailfdd689.ts.net"
    private val claude = "https://claude.ai/api/mcp/auth_callback"
    private val verifier = "a".repeat(20) + "-verifier-" + "b".repeat(20)

    /** [raw] sends no Host header of its own, for requests that set a different one. */
    private class Env(val dir: Path, val store: FileStore, val client: HttpClient, val raw: HttpClient)

    private fun withServer(env: Map<String, String> = mapOf("BATCHWISE_OAUTH_BASE_URL" to base), block: suspend ApplicationTestBuilder.(Env) -> Unit) {
        val dir: Path = Files.createTempDirectory("bw-oauth")
        val store = FileStore(dir)
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ALLOWED_HOSTS" to "surface-studio.tailfdd689.ts.net") + env)
        testApplication {
            application { batchWiseModule(BatchWiseService(store), config, PageFetcher()) }
            val c = createClient {
                followRedirects = false
                // The test client sends no Host header, and the allowed-hosts check needs one.
                defaultRequest { header(HttpHeaders.Host, "localhost") }
            }
            block(Env(dir, store, c, createClient { followRedirects = false }))
        }
    }

    private fun json(r: String) = Json.parseToJsonElement(r).jsonObject
    private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content

    private suspend fun HttpClient.register(redirect: String, name: String = "Gemini", method: String? = null): HttpResponse = post("/register") {
        contentType(ContentType.Application.Json)
        setBody(buildJsonObject {
            put("client_name", name)
            put("redirect_uris", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(redirect)) })
            method?.let { put("token_endpoint_auth_method", it) }
        }.toString())
    }

    private fun query(location: String): Map<String, String> =
        URI(location).rawQuery.split('&').associate { kv -> kv.substringBefore('=') to URLDecoder.decode(kv.substringAfter('='), Charsets.UTF_8) }

    /** Registers, approves with a code from "the CLI" and returns (client id, the redirect's query). */
    private suspend fun Env.authorize(
        redirect: String, resource: String? = "$base/mcp", planDirect: Boolean = false, clientId: String? = null,
    ): Pair<String, Map<String, String>> {
        val id = clientId ?: json(client.register(redirect).bodyAsText()).str("client_id")
        // `oauth code` runs as a separate process on the same data directory.
        val (code, _) = OAuthService(FileStore(dir)).createApprovalCode()
        val page = client.get("/authorize?response_type=code&client_id=$id&redirect_uri=${enc(redirect)}&code_challenge=${OAuthRules.s256(verifier)}&code_challenge_method=S256&state=xyz" +
            (resource?.let { "&resource=${enc(it)}" } ?: ""))
        assertEquals(HttpStatusCode.OK, page.status, page.bodyAsText())
        val html = page.bodyAsText()
        assertTrue("Gemini" in html || "claude" in html.lowercase() || "OAuth" in html, html)
        assertTrue(URI(redirect).host in html, "the page names the redirect host")
        val r = client.submitForm("/authorize", parameters {
            append("response_type", "code"); append("client_id", id); append("redirect_uri", redirect)
            append("code_challenge", OAuthRules.s256(verifier)); append("code_challenge_method", "S256"); append("state", "xyz")
            resource?.let { append("resource", it) }
            append("approval_code", code.lowercase()); append("decision", "approve")
            if (planDirect) append("plan_direct", "on")
        })
        assertEquals(HttpStatusCode.SeeOther, r.status, r.bodyAsText())
        val location = r.headers[HttpHeaders.Location]!!
        assertTrue(location.startsWith("$redirect?"), location)
        return id to query(location)
    }

    private suspend fun HttpClient.token(vararg form: Pair<String, String>) = submitForm("/token", parameters { form.forEach { (k, v) -> append(k, v) } })

    private suspend fun HttpClient.mcpStatus(token: String, path: String = "/mcp"): HttpStatusCode = post(path) {
        bearerAuth(token)
        contentType(ContentType.Application.Json)
        header("Accept", "application/json, text/event-stream")
        header("MCP-Protocol-Version", "2025-06-18")
        setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}""")
    }.status

    private fun enc(s: String) = java.net.URLEncoder.encode(s, Charsets.UTF_8)

    @Test
    fun discoveryDocumentsAndTheUnauthorizedHeader() = withServer { env ->
        val c = env.client
        for (path in listOf("/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp")) {
            val r = c.get(path)
            assertEquals(HttpStatusCode.OK, r.status, path)
            val doc = json(r.bodyAsText())
            assertEquals("$base/mcp", doc.str("resource"))
            assertEquals(listOf(base), doc["authorization_servers"]!!.jsonArray.map { it.jsonPrimitive.content })
        }
        for (path in listOf("/.well-known/oauth-authorization-server", "/.well-known/openid-configuration")) {
            val r = c.get(path)
            assertEquals(HttpStatusCode.OK, r.status, path)
            val doc = json(r.bodyAsText())
            assertEquals(base, doc.str("issuer"))
            assertEquals("$base/authorize", doc.str("authorization_endpoint"))
            assertEquals("$base/token", doc.str("token_endpoint"))
            assertEquals("$base/register", doc.str("registration_endpoint"))
            assertEquals("$base/revoke", doc.str("revocation_endpoint"))
            assertEquals(listOf("code"), doc["response_types_supported"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertEquals(listOf("authorization_code", "refresh_token"), doc["grant_types_supported"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertEquals(listOf("S256"), doc["code_challenge_methods_supported"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertEquals(setOf("none", "client_secret_post", "client_secret_basic"), doc["token_endpoint_auth_methods_supported"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
            assertEquals("true", doc.str("authorization_response_iss_parameter_supported"))
        }

        val denied = c.post("/mcp") { setBody("{}") }
        assertEquals(HttpStatusCode.Unauthorized, denied.status)
        assertEquals(
            "Bearer realm=\"batchwise\", resource_metadata=\"$base/.well-known/oauth-protected-resource\"",
            denied.headers[HttpHeaders.WWWAuthenticate],
        )
        // /api stays as it was: no OAuth hint, and nothing new became public.
        val api = c.get("/api/recipes")
        assertEquals(HttpStatusCode.Unauthorized, api.status)
        assertEquals("Bearer realm=\"batchwise\"", api.headers[HttpHeaders.WWWAuthenticate])
        assertEquals(HttpStatusCode.Unauthorized, c.get("/api/devices").status)

        // A Host that isn't allowed is refused here as on /mcp.
        assertEquals(HttpStatusCode.Forbidden, env.raw.get("/.well-known/oauth-authorization-server") { header(HttpHeaders.Host, "evil.example") }.status)
    }

    @Test
    fun withoutABaseUrlTheRequestHostIsUsedOnlyIfAllowed() = withServer(env = emptyMap()) { env ->
        val doc = json(env.raw.get("/.well-known/oauth-protected-resource") { header(HttpHeaders.Host, "surface-studio.tailfdd689.ts.net") }.bodyAsText())
        assertEquals("https://surface-studio.tailfdd689.ts.net/mcp", doc.str("resource"))
        val local = json(env.client.get("/.well-known/oauth-authorization-server").bodyAsText())
        assertEquals("http://localhost", local.str("issuer"))
        // A host outside BATCHWISE_ALLOWED_HOSTS never becomes the issuer, so the 401 carries no resource_metadata for it.
        val foreign = env.raw.post("/mcp") { header(HttpHeaders.Host, "evil.example"); setBody("{}") }
        assertEquals("Bearer realm=\"batchwise\"", foreign.headers[HttpHeaders.WWWAuthenticate])
    }

    @Test
    fun registrationAcceptsOnlyKnownRedirects() = withServer { env ->
        val refused = listOf(
            "https://evil.example/callback",
            "https://oauth-redirect.googleusercontent.com.evil.com/r/x",
            "https://oauth-redirect.googleusercontent.com/x/abc",
            "https://oauth-redirect.googleusercontent.com/r/",
            "https://oauth-redirect.googleusercontent.com/r/a/../../evil",
            "http://oauth-redirect.googleusercontent.com/r/abc",
            "https://claude.ai/api/mcp/auth_callback/extra",
            "https://claude.ai/api/mcp/auth_callback?x=1",
            "http://127.0.0.1.evil.com/cb",
            "https://127.0.0.1/cb",
            "http://localhost@evil.com/cb",
        )
        for (uri in refused) {
            val r = env.client.register(uri)
            assertEquals(HttpStatusCode.BadRequest, r.status, uri)
            assertEquals("invalid_redirect_uri", json(r.bodyAsText()).str("error"), uri)
        }
        val accepted = listOf(
            gemini,
            "https://oauth-redirect.googleusercontent.com/a/some-project",
            "https://oauth-redirect-sandbox.googleusercontent.com/r/some-project",
            "https://oauth-redirect-sandbox.googleusercontent.com/a/some-project",
            "https://oauth-redirect-test.googleusercontent.com/r/some-project",
            "https://oauth-redirect-test.googleusercontent.com/a/some-project",
            claude,
            "http://127.0.0.1:33418/callback",
            "http://localhost:6274/oauth/callback",
        )
        for (uri in accepted) {
            val r = env.client.register(uri)
            assertEquals(HttpStatusCode.Created, r.status, "$uri: ${r.bodyAsText()}")
            val body = json(r.bodyAsText())
            assertTrue(body.str("client_id").startsWith("bwc_"))
            assertNull(body["client_secret"], "no secret unless one is asked for")
        }
        // The hourly registration limit (10) is reached on the next one.
        assertEquals(HttpStatusCode.Created, env.client.register(claude).status)
        assertEquals(HttpStatusCode.TooManyRequests, env.client.register(claude).status)
    }

    @Test
    fun registrationRefusesOtherGrantsAndHashesSecrets() = withServer { env ->
        val implicit = env.client.post("/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"redirect_uris":["$claude"],"grant_types":["client_credentials"]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, implicit.status)
        val r = json(env.client.register(gemini, method = "client_secret_post").bodyAsText())
        val secret = r.str("client_secret")
        assertTrue(secret.startsWith("bwcs_"))
        val stored = Files.readString(env.dir.resolve("oauth.json"))
        assertFalse(secret in stored, "only the secret's hash is stored")
        assertTrue(Tokens.hash(secret) in stored)
    }

    @Test
    fun fullCodeFlowWithPkce() = withServer { env ->
        val (id, q) = env.authorize(gemini, planDirect = true)
        assertEquals("xyz", q["state"])
        assertEquals(base, q["iss"])
        val code = q["code"]!!

        val wrong = env.client.token("grant_type" to "authorization_code", "code" to code, "redirect_uri" to gemini, "client_id" to id, "code_verifier" to "x".repeat(43))
        assertEquals(HttpStatusCode.BadRequest, wrong.status)
        assertEquals("invalid_grant", json(wrong.bodyAsText()).str("error"))
        // A failed attempt burns the code.
        val again = env.client.token("grant_type" to "authorization_code", "code" to code, "redirect_uri" to gemini, "client_id" to id, "code_verifier" to verifier)
        assertEquals(HttpStatusCode.BadRequest, again.status)

        val (_, q2) = env.authorize(gemini, planDirect = true, clientId = id)
        val badRedirect = env.client.token("grant_type" to "authorization_code", "code" to q2["code"]!!, "redirect_uri" to "$gemini-x", "client_id" to id, "code_verifier" to verifier)
        assertEquals(HttpStatusCode.BadRequest, badRedirect.status)

        val (_, q3) = env.authorize(gemini, planDirect = true, clientId = id)
        val ok = env.client.token("grant_type" to "authorization_code", "code" to q3["code"]!!, "redirect_uri" to gemini, "client_id" to id, "code_verifier" to verifier)
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        assertEquals("no-store", ok.headers[HttpHeaders.CacheControl])
        val t = json(ok.bodyAsText())
        assertEquals("Bearer", t.str("token_type"))
        val access = t.str("access_token")
        assertTrue(access.startsWith("bw_"))
        assertEquals(OAuthService.ACCESS_TTL.seconds.toString(), t.str("expires_in"))

        // An ordinary BatchWise token: named after the client, with the chosen scopes, bound to /mcp.
        val record = env.store.tokens.single { Tokens.matches(access, it.hash) }
        assertEquals("oauth:Gemini", record.name)
        assertEquals(Access.DIRECT, record.scopes[Domain.PLAN])
        assertEquals(Access.PROPOSE, record.scopes[Domain.INVENTORY])
        assertEquals(Access.PROPOSE, record.scopes[Domain.RECIPES])
        assertEquals("$base/mcp", record.resource)
        assertFalse(record.admin)

        assertEquals(HttpStatusCode.OK, env.client.mcpStatus(access))
        assertEquals(HttpStatusCode.OK, env.client.mcpStatus(access, "/mcp/mobile"))
        assertEquals(HttpStatusCode.Unauthorized, env.client.get("/api/recipes") { bearerAuth(access) }.status, "OAuth tokens only work on /mcp")
    }

    @Test
    fun missingResourceDefaultsToMcpAndAnotherIsRefused() = withServer { env ->
        val (id, q) = env.authorize(claude, resource = null)
        val ok = env.client.token("grant_type" to "authorization_code", "code" to q["code"]!!, "redirect_uri" to claude, "client_id" to id, "code_verifier" to verifier)
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        val access = json(ok.bodyAsText()).str("access_token")
        assertEquals("$base/mcp", env.store.tokens.single { Tokens.matches(access, it.hash) }.resource)

        val other = env.client.get("/authorize?response_type=code&client_id=$id&redirect_uri=${enc(claude)}&code_challenge=${OAuthRules.s256(verifier)}&code_challenge_method=S256&state=s&resource=${enc("https://elsewhere.example/mcp")}")
        assertEquals(HttpStatusCode.Found, other.status)
        val back = query(other.headers[HttpHeaders.Location]!!)
        assertEquals("invalid_target", back["error"])
        assertEquals("s", back["state"])

        // Without PKCE there's no page either.
        val plain = env.client.get("/authorize?response_type=code&client_id=$id&redirect_uri=${enc(claude)}&state=s")
        assertEquals("invalid_request", query(plain.headers[HttpHeaders.Location]!!)["error"])
        // An unregistered redirect is never redirected to.
        val foreign = env.client.get("/authorize?response_type=code&client_id=$id&redirect_uri=${enc("https://evil.example/cb")}")
        assertEquals(HttpStatusCode.BadRequest, foreign.status)
        assertNull(foreign.headers[HttpHeaders.Location])
    }

    @Test
    fun googleRefreshTokensStayTheSameWhileClaudesRotate() = withServer { env ->
        suspend fun link(redirect: String): Triple<String, String, String> {
            val (id, q) = env.authorize(redirect)
            val t = json(env.client.token("grant_type" to "authorization_code", "code" to q["code"]!!, "redirect_uri" to redirect, "client_id" to id, "code_verifier" to verifier).bodyAsText())
            return Triple(id, t.str("access_token"), t.str("refresh_token"))
        }

        val (gid, gAccess, gRefresh) = link(gemini)
        val g1 = json(env.client.token("grant_type" to "refresh_token", "refresh_token" to gRefresh, "client_id" to gid).bodyAsText())
        assertEquals(gRefresh, g1.str("refresh_token"), "Google keeps its refresh token")
        assertNotEquals(gAccess, g1.str("access_token"))
        assertEquals(HttpStatusCode.Unauthorized, env.client.mcpStatus(gAccess), "the old access token is replaced")
        assertEquals(HttpStatusCode.OK, env.client.mcpStatus(g1.str("access_token")))
        val g2 = json(env.client.token("grant_type" to "refresh_token", "refresh_token" to gRefresh, "client_id" to gid).bodyAsText())
        assertEquals(gRefresh, g2.str("refresh_token"))
        assertEquals(1, env.store.tokens.count { it.name == "oauth:Gemini" }, "refreshing doesn't pile up tokens")

        val (cid, _, cRefresh) = link(claude)
        val c1 = json(env.client.token("grant_type" to "refresh_token", "refresh_token" to cRefresh, "client_id" to cid).bodyAsText())
        val rotated = c1.str("refresh_token")
        assertNotEquals(cRefresh, rotated, "claude.ai's refresh token rotates")
        val c2 = env.client.token("grant_type" to "refresh_token", "refresh_token" to rotated, "client_id" to cid)
        assertEquals(HttpStatusCode.OK, c2.status)
        val latest = json(c2.bodyAsText())
        // Replaying an old one means it leaked: the link is revoked.
        val replay = env.client.token("grant_type" to "refresh_token", "refresh_token" to rotated, "client_id" to cid)
        assertEquals(HttpStatusCode.BadRequest, replay.status)
        assertEquals(HttpStatusCode.Unauthorized, env.client.mcpStatus(latest.str("access_token")))

        // Another client can't use Gemini's refresh token.
        assertEquals(HttpStatusCode.BadRequest, env.client.token("grant_type" to "refresh_token", "refresh_token" to gRefresh, "client_id" to cid).status)
    }

    @Test
    fun confidentialClientsMustAuthenticate() = withServer { env ->
        val reg = json(env.client.register(gemini, method = "client_secret_basic").bodyAsText())
        val id = reg.str("client_id")
        val secret = reg.str("client_secret")
        val (_, q) = env.authorize(gemini, clientId = id)
        val noSecret = env.client.token("grant_type" to "authorization_code", "code" to q["code"]!!, "redirect_uri" to gemini, "client_id" to id, "code_verifier" to verifier)
        assertEquals(HttpStatusCode.Unauthorized, noSecret.status)
        val (_, q2) = env.authorize(gemini, clientId = id)
        val basic = java.util.Base64.getEncoder().encodeToString("$id:$secret".toByteArray())
        val ok = env.client.submitForm("/token", parameters {
            append("grant_type", "authorization_code"); append("code", q2["code"]!!); append("redirect_uri", gemini); append("code_verifier", verifier)
        }) { header(HttpHeaders.Authorization, "Basic $basic") }
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
    }

    @Test
    fun revokeUnlinksTheApp() = withServer { env ->
        val (id, q) = env.authorize(gemini)
        val t = json(env.client.token("grant_type" to "authorization_code", "code" to q["code"]!!, "redirect_uri" to gemini, "client_id" to id, "code_verifier" to verifier).bodyAsText())
        val access = t.str("access_token")
        assertEquals(HttpStatusCode.OK, env.client.mcpStatus(access))

        // A phone's token can't be revoked through /revoke.
        val phone = "bw_phone"
        env.store.updateTokens { it + TokenRecord("ph", "phone", Tokens.hash(phone), Tokens.parseScopes(listOf("all=direct")), admin = true, createdAt = "t") }
        assertEquals(HttpStatusCode.OK, env.client.submitForm("/revoke", parameters { append("token", phone) }).status)
        assertTrue(env.store.tokens.any { it.id == "ph" })

        val r = env.client.submitForm("/revoke", parameters { append("token", access); append("client_id", id) })
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals(HttpStatusCode.Unauthorized, env.client.mcpStatus(access))
        val refreshed = env.client.token("grant_type" to "refresh_token", "refresh_token" to t.str("refresh_token"), "client_id" to id)
        assertEquals(HttpStatusCode.BadRequest, refreshed.status, "revoking either token ends the link")
        assertEquals(HttpStatusCode.OK, env.client.submitForm("/revoke", parameters { append("token", "unknown") }).status)
    }

    @Test
    fun tokenRevokeFromTheCliAlsoEndsTheLink() = withServer { env ->
        val (id, q) = env.authorize(gemini)
        val t = json(env.client.token("grant_type" to "authorization_code", "code" to q["code"]!!, "redirect_uri" to gemini, "client_id" to id, "code_verifier" to verifier).bodyAsText())
        env.store.updateTokens { list -> list.filterNot { it.name == "oauth:Gemini" } }
        assertEquals(HttpStatusCode.BadRequest, env.client.token("grant_type" to "refresh_token", "refresh_token" to t.str("refresh_token"), "client_id" to id).status)
        val oauth = OAuthService(env.store)
        assertEquals(0, oauth.clients().single().linked)
        assertEquals(listOf("Gemini"), oauth.revokeClient("gemini").map { it.name })
        assertTrue(oauth.clients().isEmpty())
    }

    @Test
    fun approvalCodeIsSingleUseHashedAndThrottled() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("bw-oauth-code")
        val store = FileStore(dir)
        val oauth = OAuthService(store)
        val client = oauth.register(ClientRegistration(listOf(claude), "claude.ai"))
        val req = oauth.authorizeRequest(oauth.client(client.clientId, claude), claude, "code", OAuthRules.s256(verifier), "S256", null, null, "$base/mcp")

        val (code, _) = OAuthService(FileStore(dir)).createApprovalCode()
        assertFalse(code in Files.readString(dir.resolve("oauth.json")), "only the hash is stored")
        assertTrue(oauth.approve(req, code, Tokens.DEFAULT_AGENT_SCOPES).startsWith("bwac_"))
        assertFailsWith<OAuthException> { oauth.approve(req, code, Tokens.DEFAULT_AGENT_SCOPES) }

        val (fresh, _) = oauth.createApprovalCode()
        repeat(9) { assertFailsWith<OAuthException> { oauth.approve(req, "ZZZZ-ZZZZ", Tokens.DEFAULT_AGENT_SCOPES) } }
        assertFailsWith<TooManyAttemptsException> { oauth.approve(req, fresh, Tokens.DEFAULT_AGENT_SCOPES) }
    }

    @Test
    fun wrongApprovalCodeShowsThePageAgain() = withServer { env ->
        val id = json(env.client.register(gemini).bodyAsText()).str("client_id")
        val r = env.client.submitForm("/authorize", parameters {
            append("response_type", "code"); append("client_id", id); append("redirect_uri", gemini)
            append("code_challenge", OAuthRules.s256(verifier)); append("code_challenge_method", "S256")
            append("approval_code", "ABCD-EFGH"); append("decision", "approve")
        })
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertNull(r.headers[HttpHeaders.Location])
        assertTrue("oauth code" in r.bodyAsText())
        assertEquals("DENY", r.headers["X-Frame-Options"])

        val deny = env.client.submitForm("/authorize", parameters {
            append("response_type", "code"); append("client_id", id); append("redirect_uri", gemini)
            append("code_challenge", OAuthRules.s256(verifier)); append("code_challenge_method", "S256"); append("decision", "deny")
        })
        assertEquals("access_denied", query(deny.headers[HttpHeaders.Location]!!)["error"])
    }

    @Test
    fun existingBearerTokensStillWorkOnMcp() = withServer { env ->
        val old = "bw_claude_code"
        env.store.updateTokens { it + TokenRecord("cc", "claude", Tokens.hash(old), Tokens.DEFAULT_AGENT_SCOPES, createdAt = "2026-01-01T00:00:00Z") }
        assertEquals(HttpStatusCode.OK, env.client.mcpStatus(old))
        assertEquals(HttpStatusCode.OK, env.client.mcpStatus(old, "/mcp/mobile"))
        // And on /api, where they always worked.
        assertNotEquals(HttpStatusCode.Unauthorized, env.client.get("/api/recipes") { bearerAuth(old) }.status)
    }

    @Test
    fun expiredOAuthTokensAreRefused() = withServer { env ->
        val token = "bw_expired"
        env.store.updateTokens {
            it + TokenRecord("ex", "oauth:x", Tokens.hash(token), Tokens.DEFAULT_AGENT_SCOPES, createdAt = "t", expiresAt = "2020-01-01T00:00:00Z", resource = "$base/mcp")
        }
        assertEquals(HttpStatusCode.Unauthorized, env.client.mcpStatus(token))
    }
}
