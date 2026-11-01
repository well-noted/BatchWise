package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.HttpClient
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebAppTest {
    private class Env(val dir: Path, val store: FileStore, val client: HttpClient, val raw: HttpClient)

    private val phoneToken = "bw_thomas_phone"

    private fun withServer(env: Map<String, String> = emptyMap(), block: suspend ApplicationTestBuilder.(Env) -> Unit) {
        val dir = Files.createTempDirectory("bw-web")
        val store = FileStore(dir)
        val service = BatchWiseService(store)
        runBlocking {
            service.submit(Principal.admin("x", "x"), "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1800.0)),
            ))
            // Thomas's paired phone, which knows it's his.
            store.updateTokens {
                it + TokenRecord("phone1", "Thomas's Pixel", Tokens.hash(phoneToken), Tokens.parseScopes(listOf("all=direct")), admin = true, createdAt = "t", personId = "thomas")
            }
        }
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ALLOWED_HOSTS" to "surface-studio.tailfdd689.ts.net") + env)
        testApplication {
            application { batchWiseModule(service, config, PageFetcher()) }
            val c = createClient {
                followRedirects = false
                // The test client sends no Host header; the browser checks need one.
                defaultRequest { header(HttpHeaders.Host, "localhost:8484") }
            }
            block(Env(dir, store, c, createClient { followRedirects = false }))
        }
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    /** The value a response sets for [name], from its Set-Cookie headers. */
    private fun HttpResponse.cookie(name: String): String? =
        headers.getAll(HttpHeaders.SetCookie).orEmpty().firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.substringBefore(';')

    private fun HttpResponse.setCookie(name: String): String =
        headers.getAll(HttpHeaders.SetCookie).orEmpty().first { it.startsWith("$name=") }

    private suspend fun HttpClient.write(path: String, body: String, cookies: String? = null, csrf: Boolean = true) = post(path) {
        if (csrf) header("X-BatchWise-Csrf", "1")
        cookies?.let { header(HttpHeaders.Cookie, it) }
        setBody(body)
    }

    private suspend fun Env.signInWithCode(person: String? = null, name: String = "Firefox on Windows"): String {
        val (code, _) = BrowserSignIn(FileStore(dir)).createCode("cli", person)
        val r = client.write("/api/web/session", """{"code":"$code","deviceName":"$name"}""")
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return r.cookie("bw_session")!!
    }

    @Test
    fun theAppIsServedWithoutATokenAndApiStillNeedsOne() = withServer { env ->
        val c = env.client
        val root = c.get("/")
        assertEquals(HttpStatusCode.Found, root.status)
        assertEquals("/app/", root.headers[HttpHeaders.Location])

        val index = c.get("/app/")
        assertEquals(HttpStatusCode.OK, index.status)
        val html = index.bodyAsText()
        assertTrue("/app/batchwise-web.mjs" in html, html)
        val csp = index.headers["Content-Security-Policy"]!!
        assertTrue("script-src 'self'" in csp && "frame-ancestors 'none'" in csp, csp)
        assertEquals("nosniff", index.headers["X-Content-Type-Options"])
        assertTrue(index.headers[HttpHeaders.CacheControl]!!.contains("no-cache"))

        // Deep links and reloads land on the app.
        val deep = c.get("/app/recipes/some-recipe")
        assertEquals(HttpStatusCode.OK, deep.status)
        assertTrue("/app/batchwise-web.mjs" in deep.bodyAsText())

        val script = c.get("/app/batchwise-web.mjs")
        assertEquals(HttpStatusCode.OK, script.status)
        assertTrue(script.headers[HttpHeaders.ContentType]!!.startsWith("text/javascript"), script.headers[HttpHeaders.ContentType])
        val etag = script.headers[HttpHeaders.ETag]
        assertNotNull(etag)
        assertEquals(HttpStatusCode.NotModified, c.get("/app/batchwise-web.mjs") { header(HttpHeaders.IfNoneMatch, etag) }.status)
        // A copy from an older build: its ETag differs, and its date (jar entries are all 1980) must not win.
        val stale = c.get("/app/batchwise-web.mjs") {
            header(HttpHeaders.IfNoneMatch, "\"0000\"")
            header(HttpHeaders.IfModifiedSince, "Fri, 01 Feb 1980 07:00:00 GMT")
        }
        assertEquals(HttpStatusCode.OK, stale.status, "a rebuilt app must reach browsers that cached the last one")
        // Missing files are missing; only extension-less paths are the app's pages.
        assertEquals(HttpStatusCode.NotFound, c.get("/app/nothing-here.mjs").status)
        assertEquals(HttpStatusCode.NotFound, c.get("/app/..%2Ftokens.json").status)

        val gz = c.get("/app/app.css") { header(HttpHeaders.AcceptEncoding, "gzip") }
        assertEquals("gzip", gz.headers[HttpHeaders.ContentEncoding])
        assertTrue(String(GZIPInputStream(ByteArrayInputStream(gz.readRawBytes())).readBytes()).contains("--primary: #1F8A4C"))

        assertEquals(HttpStatusCode.Unauthorized, c.get("/api/household").status)
        assertEquals(HttpStatusCode.Unauthorized, c.get("/api/web/me").status)
        assertEquals(HttpStatusCode.Unauthorized, c.post("/api/web/codes") { header("X-BatchWise-Csrf", "1") }.status)
    }

    @Test
    fun aCodeSignsABrowserInAsItsOwnDevice() = withServer { env ->
        val (code, _) = BrowserSignIn(FileStore(env.dir)).createCode("cli", "ande")
        val r = env.client.write("/api/web/session", """{"code":"${code.lowercase()}","deviceName":"Firefox on Windows"}""")
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        val set = r.setCookie("bw_session")
        assertTrue("HttpOnly" in set && "SameSite=Strict" in set && "Path=/" in set, set)
        assertFalse("Secure" in set, "plain http on localhost can't keep a Secure cookie")
        val cookie = "bw_session=${r.cookie("bw_session")}"

        val me = json(env.client.get("/api/web/me") { header(HttpHeaders.Cookie, cookie) }.bodyAsText())
        assertEquals("ande", me["personId"]!!.jsonPrimitive.content)
        assertEquals("Firefox on Windows", me["deviceName"]!!.jsonPrimitive.content)

        // A household device: it reads and lists devices, and shows up there by itself.
        val record = env.store.tokens.single { it.name == "Firefox on Windows" }
        assertTrue(record.admin)
        assertEquals("ande", record.personId)
        val devices = env.client.get("/api/devices") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
        assertTrue("Firefox on Windows" in devices)
        assertFalse(code in Files.readString(env.dir.resolve("pairing.json")), "only the code's hash is stored")

        // Once only.
        assertEquals(HttpStatusCode.BadRequest, env.client.write("/api/web/session", """{"code":"$code"}""").status)
        // The phone's /api/pair doesn't take browser codes.
        val (other, _) = BrowserSignIn(FileStore(env.dir)).createCode("cli")
        assertEquals(HttpStatusCode.BadRequest, env.client.post("/api/pair") { setBody("""{"code":"$other"}""") }.status)
    }

    @Test
    fun wrongCodesAreThrottled() = withServer { env ->
        repeat(10) { assertEquals(HttpStatusCode.BadRequest, env.client.write("/api/web/session", """{"code":"ZZZZ-ZZZZ"}""").status) }
        assertEquals(HttpStatusCode.TooManyRequests, env.client.write("/api/web/session", """{"code":"ZZZZ-ZZZZ"}""").status)
    }

    @Test
    fun aPastedPairingLinkSignsInToo() = withServer { env ->
        val offer = Devices(FileStore(env.dir)).createPairing("cli", "https://surface-studio.tailfdd689.ts.net:8443", "Home")
        val r = env.client.write("/api/web/session", """{"code":"${offer.uri}","deviceName":"Edge on Windows"}""")
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertNotNull(r.cookie("bw_session"))
    }

    @Test
    fun cookieRequestsFromElsewhereAreRefused() = withServer { env ->
        val cookie = "bw_session=${env.signInWithCode()}"
        val c = env.client
        assertEquals(HttpStatusCode.OK, c.get("/api/household") { header(HttpHeaders.Cookie, cookie) }.status)
        // Same origin is fine.
        assertEquals(HttpStatusCode.OK, c.get("/api/household") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.Origin, "http://localhost:8484") }.status)

        val foreignOrigin = c.get("/api/household") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.Origin, "https://evil.example") }
        assertEquals(HttpStatusCode.Forbidden, foreignOrigin.status)
        val foreignHost = env.raw.get("/api/household") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.Host, "evil.example") }
        assertEquals(HttpStatusCode.Forbidden, foreignHost.status)
        // A write without the CSRF header, as a cross-site form would send it.
        val noCsrf = c.write("/api/web/codes", "{}", cookies = cookie, csrf = false)
        assertEquals(HttpStatusCode.Forbidden, noCsrf.status)
        assertTrue("X-BatchWise-Csrf" in noCsrf.bodyAsText())
        assertEquals(HttpStatusCode.OK, c.write("/api/web/codes", "{}", cookies = cookie).status)
        // The cookie never works on /mcp; MCP clients use bearer tokens.
        assertEquals(HttpStatusCode.Unauthorized, c.post("/mcp") { header(HttpHeaders.Cookie, cookie); setBody("{}") }.status)
        // Sign-in requests get the same checks.
        assertEquals(HttpStatusCode.Forbidden, c.post("/api/web/login") { header("X-BatchWise-Csrf", "1"); header(HttpHeaders.Origin, "https://evil.example") }.status)
        assertEquals(HttpStatusCode.Forbidden, c.post("/api/web/session") { setBody("""{"code":"x"}""") }.status)
    }

    @Test
    fun bearerTokensWorkAsBefore() = withServer { env ->
        val agent = "bw_claude_code"
        env.store.updateTokens { it + TokenRecord("cc", "claude", Tokens.hash(agent), Tokens.DEFAULT_AGENT_SCOPES, createdAt = "t") }
        // No Host, Origin or CSRF checks for bearer requests: the phones reach /api by LAN address.
        assertEquals(HttpStatusCode.OK, env.raw.get("/api/household") { bearerAuth(phoneToken); header(HttpHeaders.Host, "192.168.86.31:8484") }.status)
        assertEquals(HttpStatusCode.OK, env.raw.get("/api/household") { bearerAuth(agent); header(HttpHeaders.Host, "192.168.86.31:8484") }.status)
        assertEquals(HttpStatusCode.OK, env.client.post("/api/web/codes") { bearerAuth(phoneToken); setBody("{}") }.status)
        val mcp = env.client.post("/mcp") {
            bearerAuth(agent)
            header(HttpHeaders.ContentType, "application/json")
            header("Accept", "application/json, text/event-stream")
            header("MCP-Protocol-Version", "2025-06-18")
            setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}""")
        }
        assertEquals(HttpStatusCode.OK, mcp.status)
    }

    @Test
    fun aPhoneScansTheBrowsersQr() = withServer { env ->
        val c = env.client
        val start = c.write("/api/web/login", """{"deviceName":"Firefox on Windows"}""")
        assertEquals(HttpStatusCode.OK, start.status, start.bodyAsText())
        val login = json(start.bodyAsText())
        val id = login["id"]!!.jsonPrimitive.content
        val code = login["code"]!!.jsonPrimitive.content
        assertTrue(login["uri"]!!.jsonPrimitive.content.startsWith("batchwise://browser?v=1&url="))
        assertTrue(login["qrSvg"]!!.jsonPrimitive.content.startsWith("<svg"))
        val loginCookie = "bw_login=${start.cookie("bw_login")!!}"
        assertTrue("HttpOnly" in start.setCookie("bw_login"))

        assertEquals("waiting", json(c.get("/api/web/login/$id") { header(HttpHeaders.Cookie, loginCookie) }.bodyAsText())["status"]!!.jsonPrimitive.content)
        // Only the browser that started it can collect it.
        assertEquals(HttpStatusCode.Forbidden, c.get("/api/web/login/$id").status)

        // Approving needs a device; a wrong code is refused.
        assertEquals(HttpStatusCode.Unauthorized, c.write("/api/web/login/$id/approve", """{"code":"$code"}""").status)
        assertEquals(HttpStatusCode.BadRequest, c.post("/api/web/login/$id/approve") { bearerAuth(phoneToken); setBody("""{"code":"WRNG-CODE"}""") }.status)
        val approved = c.post("/api/web/login/$id/approve") { bearerAuth(phoneToken); setBody("""{"code":"$code"}""") }
        assertEquals(HttpStatusCode.OK, approved.status, approved.bodyAsText())

        val done = c.get("/api/web/login/$id") { header(HttpHeaders.Cookie, loginCookie) }
        assertEquals("signed-in", json(done.bodyAsText())["status"]!!.jsonPrimitive.content)
        val session = done.cookie("bw_session")!!
        // The browser takes the phone's profile by default.
        val me = json(c.get("/api/web/me") { header(HttpHeaders.Cookie, "bw_session=$session") }.bodyAsText())
        assertEquals("thomas", me["personId"]!!.jsonPrimitive.content)
        assertEquals("Thomas", me["personName"]!!.jsonPrimitive.content)
        // Used up.
        assertEquals(HttpStatusCode.NotFound, c.get("/api/web/login/$id") { header(HttpHeaders.Cookie, loginCookie) }.status)
    }

    @Test
    fun theCliCanApproveForTheHousehold() = withServer { env ->
        val start = env.client.write("/api/web/login", "{}")
        val login = json(start.bodyAsText())
        val loginCookie = "bw_login=${start.cookie("bw_login")!!}"
        // `pair --approve CODE` runs as its own process on the same data directory.
        BrowserSignIn(FileStore(env.dir)).approve("cli", null, login["code"]!!.jsonPrimitive.content, null, null, household = true)
        val done = env.client.get("/api/web/login/${login["id"]!!.jsonPrimitive.content}") { header(HttpHeaders.Cookie, loginCookie) }
        val me = json(env.client.get("/api/web/me") { header(HttpHeaders.Cookie, "bw_session=${done.cookie("bw_session")}") }.bodyAsText())
        assertNull(me["personId"])
    }

    @Test
    fun signingOutRevokesTheBrowser() = withServer { env ->
        val cookie = "bw_session=${env.signInWithCode(name = "Laptop")}"
        assertTrue(env.store.tokens.any { it.name == "Laptop" })
        val out = env.client.delete("/api/web/session") { header(HttpHeaders.Cookie, cookie); header("X-BatchWise-Csrf", "1") }
        assertEquals(HttpStatusCode.OK, out.status)
        assertTrue(out.setCookie("bw_session").contains("Max-Age=0"))
        assertFalse(env.store.tokens.any { it.name == "Laptop" })
        assertEquals(HttpStatusCode.Unauthorized, env.client.get("/api/web/me") { header(HttpHeaders.Cookie, cookie) }.status)
        // The phone is untouched.
        assertTrue(env.store.tokens.any { it.id == "phone1" })
    }

    @Test
    fun aSignedInBrowserCanSignInAnother() = withServer { env ->
        val cookie = "bw_session=${env.signInWithCode()}"
        val offer = json(env.client.write("/api/web/codes", """{"personId":"ande"}""", cookies = cookie).bodyAsText())
        val code = offer["code"]!!.jsonPrimitive.content
        val r = env.client.write("/api/web/session", """{"code":"$code","deviceName":"Ande's laptop"}""")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("ande", env.store.tokens.single { it.name == "Ande's laptop" }.personId)
        assertEquals(HttpStatusCode.BadRequest, env.client.write("/api/web/codes", """{"personId":"nobody"}""", cookies = cookie).status)
    }

    @Test
    fun theHeadSaysWhatChanged() = withServer { env ->
        val cookie = "bw_session=${env.signInWithCode()}"
        val before = json(env.client.get("/api/sync/head?after=0") { header(HttpHeaders.Cookie, cookie) }.bodyAsText())
        val seq = before["lastSeq"]!!.jsonPrimitive.content.toLong()
        assertTrue("person:thomas" in before["keys"]!!.jsonArray.map { it.jsonPrimitive.content })
        BatchWiseService(env.store).submit(Principal.admin("x", "x"), "rename", listOf(Change.UpsertPerson(Person("ande", "Ande B", kcalOverride = 1800.0))))
        val after = json(env.client.get("/api/sync/head?after=$seq") { header(HttpHeaders.Cookie, cookie) }.bodyAsText())
        assertEquals(seq + 1, after["lastSeq"]!!.jsonPrimitive.content.toLong())
        assertEquals(listOf("person:ande"), after["keys"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(0, after["pendingProposals"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun theCookieIsSecureOverTheTailnet() = withServer(mapOf("BATCHWISE_PUBLIC_URL" to "https://surface-studio.tailfdd689.ts.net:8443")) { env ->
        val (code, _) = BrowserSignIn(FileStore(env.dir)).createCode("cli")
        // Tailscale serve proxies https on 8443 to plain http on 127.0.0.1, keeping the Host.
        val r = env.raw.post("/api/web/session") {
            header(HttpHeaders.Host, "surface-studio.tailfdd689.ts.net:8443")
            header("X-BatchWise-Csrf", "1")
            setBody("""{"code":"$code"}""")
        }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertTrue("Secure" in r.setCookie("bw_session"))
    }
}
