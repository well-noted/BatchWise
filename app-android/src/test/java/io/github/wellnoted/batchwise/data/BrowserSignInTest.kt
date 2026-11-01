package io.github.wellnoted.batchwise.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrowserSignInTest {
    /** The same shape as the server's Pairing.browserUri. */
    private fun browserUri(url: String, id: String, code: String) =
        "batchwise://browser?v=1&url=${enc(url)}&id=${enc(id)}&code=${enc(code)}"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    @Test fun `reads the link the web app's sign-in page shows`() {
        val link = BrowserSignIn.parse(browserUri("https://nas.tail1234.ts.net/", "bl_abc123", "K7QD-M2XP"))
        assertEquals(BrowserLink("https://nas.tail1234.ts.net", "bl_abc123", "K7QD-M2XP"), link)
    }

    @Test fun `keeps a path prefix and decodes what was encoded`() {
        val link = BrowserSignIn.parse(browserUri("http://192.168.1.20:8080/batchwise", "id with space", "AB+CD"))!!
        assertEquals("http://192.168.1.20:8080/batchwise", link.serverUrl)
        assertEquals("id with space", link.loginId)
        assertEquals("AB+CD", link.code)
    }

    @Test fun `anything else isn't a browser sign-in`() {
        assertNull(BrowserSignIn.parse("batchwise://pair?v=1&url=https%3A%2F%2Fnas&code=ABC"))
        assertNull(BrowserSignIn.parse("https://nas.example/app/?id=x&code=y"))
        assertNull(BrowserSignIn.parse("batchwise://browser?v=1&url=ftp%3A%2F%2Fnas&id=x&code=y"))
        assertNull(BrowserSignIn.parse("batchwise://browser?v=1&url=https%3A%2F%2Fnas&code=y"))
        assertNull(BrowserSignIn.parse("batchwise://browser?v=1&url=https%3A%2F%2Fnas&id=x&code="))
        assertNull(BrowserSignIn.parse("not a link at all"))
        assertNull(BrowserSignIn.parse(""))
    }

    @Test fun `the same server written differently still matches`() {
        assertTrue(BrowserSignIn.sameServer("https://nas.tail1234.ts.net", "https://nas.tail1234.ts.net/"))
        assertTrue(BrowserSignIn.sameServer("https://NAS.tail1234.ts.net", "https://nas.tail1234.ts.net/api"))
        assertTrue(BrowserSignIn.sameServer("https://nas.example:443", "https://nas.example"))
        assertTrue(BrowserSignIn.sameServer("http://192.168.1.20:80", "http://192.168.1.20"))
        assertTrue(BrowserSignIn.sameServer("http://192.168.1.20:8080/batchwise", " http://192.168.1.20:8080/batchwise/api/ "))
    }

    @Test fun `another server is refused`() {
        assertFalse(BrowserSignIn.sameServer("https://evil.example", "https://nas.tail1234.ts.net"))
        assertFalse(BrowserSignIn.sameServer("https://nas.tail1234.ts.net.evil.example", "https://nas.tail1234.ts.net"))
        assertFalse(BrowserSignIn.sameServer("http://nas.example", "https://nas.example"))
        assertFalse(BrowserSignIn.sameServer("http://192.168.1.20:8081", "http://192.168.1.20:8080"))
        assertFalse(BrowserSignIn.sameServer("http://192.168.1.20:8080/other", "http://192.168.1.20:8080/batchwise"))
        assertFalse(BrowserSignIn.sameServer("https://user@nas.example", "https://other.example"))
        assertFalse(BrowserSignIn.sameServer("", "https://nas.example"))
        assertFalse(BrowserSignIn.sameServer("https://nas.example", ""))
    }

    private class Recording(private val answer: () -> String) : SyncTransport {
        val posts = mutableListOf<Pair<String, String>>()
        override fun get(path: String) = error("no GET expected")
        override fun post(path: String, body: String): String { posts += path to body; return answer() }
    }

    private val link = BrowserLink("https://nas.example", "bl_1", "K7QD-M2XP")

    @Test fun `approving as a member names them`() {
        val t = Recording { """{"status":"approved:p-ana"}""" }
        assertEquals("p-ana", BrowserSignIn.approve(t, link, BrowserProfile.Member("p-ana")))
        val (path, body) = t.posts.single()
        assertEquals("/web/login/bl_1/approve", path)
        val json = Json.parseToJsonElement(body).jsonObject
        assertEquals("K7QD-M2XP", json["code"]!!.jsonPrimitive.content)
        assertEquals("p-ana", json["personId"]!!.jsonPrimitive.content)
    }

    @Test fun `approving for the household sends no profile`() {
        val t = Recording { """{"status":"approved"}""" }
        assertNull(BrowserSignIn.approve(t, link, BrowserProfile.Household))
        val json = Json.parseToJsonElement(t.posts.single().second).jsonObject
        assertTrue(json["household"]!!.jsonPrimitive.boolean)
        assertNull(json["personId"])
    }

    @Test fun `the server's own words come back when it says no`() {
        val t = Recording { throw SyncHttpException(400, """HTTP 400 from /web/login/bl_1/approve: {"error":"no browser is waiting with that code; it may have expired"}""") }
        val e = assertFailsWith<BrowserSignInException> { BrowserSignIn.approve(t, link, BrowserProfile.Household) }
        assertEquals("No browser is waiting with that code; it may have expired.", e.message)
    }

    @Test fun `too many tries without a body still reads plainly`() {
        assertEquals("Too many tries. Wait a minute and scan again.", BrowserSignIn.errorMessage(429, "HTTP 429 from /web/login/x/approve: "))
        assertEquals("Too many sign-in attempts; wait a minute.", BrowserSignIn.errorMessage(429, """HTTP 429 from /x: {"error":"too many sign-in attempts; wait a minute"}"""))
    }
}
