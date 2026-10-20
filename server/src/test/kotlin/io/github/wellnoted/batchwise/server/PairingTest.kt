package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.server.auth.QrText
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PairingTest {
    private fun params(uri: String): Map<String, String> =
        URI(uri).rawQuery.split('&').associate { kv -> kv.substringBefore('=') to URLDecoder.decode(kv.substringAfter('='), Charsets.UTF_8) }

    @Test
    fun codeWorksOnceAndExpires() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("bw-pair")
        val start = Instant.parse("2026-10-20T12:00:00Z")
        val devices = Devices(FileStore(dir), Clock.fixed(start, ZoneOffset.UTC))
        val offer = devices.createPairing("cli", "https://nas.tail1234.ts.net/", "Home", Duration.ofMinutes(10))

        assertTrue(offer.uri.startsWith("batchwise://pair?v=1&"))
        val p = params(offer.uri)
        assertEquals("https://nas.tail1234.ts.net", p["url"])
        assertEquals(offer.code, p["code"])
        assertEquals("Home", p["name"])
        assertTrue(Files.readString(dir.resolve("pairing.json")).contains("hash") && !Files.readString(dir.resolve("pairing.json")).contains(offer.code),
            "only the hash is stored")

        val paired = devices.redeem(offer.code, "Ande's Pixel", "Home")
        assertTrue(paired.token.startsWith("bw_"))
        assertEquals("Ande's Pixel", paired.deviceName)
        assertFailsWith<IllegalArgumentException> { devices.redeem(offer.code, "again", "Home") }

        val late = devices.createPairing("cli", "https://nas", "Home", Duration.ofMinutes(10))
        val later = Devices(FileStore(dir), Clock.fixed(start.plus(Duration.ofMinutes(11)), ZoneOffset.UTC))
        assertFailsWith<IllegalArgumentException> { later.redeem(late.code, "slow phone", "Home") }
    }

    @Test
    fun failedAttemptsAreThrottled() = runBlocking<Unit> {
        val devices = Devices(FileStore(Files.createTempDirectory("bw-throttle")))
        repeat(10) { assertFailsWith<IllegalArgumentException> { devices.redeem("bwp_nope", "x", "Home") } }
        assertFailsWith<TooManyAttemptsException> { devices.redeem("bwp_nope", "x", "Home") }
    }

    @Test
    fun cliTokensAreSeenByARunningServer() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("bw-reload")
        val server = FileStore(dir)
        assertTrue(server.tokens.isEmpty())
        // The CLI is a separate process with its own FileStore on the same directory.
        Thread.sleep(5)
        FileStore(dir).updateTokens { it + TokenRecord("t1", "claude", Tokens.hash("bw_x"), Tokens.DEFAULT_AGENT_SCOPES, createdAt = "t") }
        assertEquals(listOf("claude"), server.tokens.map { it.name })
    }

    @Test
    fun pairOverHttpThenRevoke() {
        val dir = Files.createTempDirectory("bw-pair-http")
        val store = FileStore(dir)
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_bootstrap", "BATCHWISE_NAME" to "Home"))
        testApplication {
            application { batchWiseModule(BatchWiseService(store), config, PageFetcher()) }

            assertEquals(HttpStatusCode.Unauthorized, client.post("/api/pairing").status)
            val offer = Json.parseToJsonElement(client.post("/api/pairing") { bearerAuth("bw_bootstrap") }.bodyAsText()).jsonObject
            val uri = offer["uri"]!!.jsonPrimitive.content
            assertTrue(params(uri)["url"]!!.startsWith("http://localhost"), uri) // derived from the request when no public URL is set
            assertTrue(offer["qrSvg"]!!.jsonPrimitive.content.startsWith("<svg"))

            // The new phone has no token yet; /api/pair is public.
            val code = params(uri)["code"]!!
            val paired = Json.parseToJsonElement(
                client.post("/api/pair") { setBody("""{"code":"$code","deviceName":"Thomas's phone"}""") }.bodyAsText(),
            ).jsonObject
            val token = paired["token"]!!.jsonPrimitive.content
            assertEquals("Home", paired["serverName"]!!.jsonPrimitive.content)
            assertEquals(HttpStatusCode.OK, client.get("/api/sync/snapshot") { bearerAuth(token) }.status, "paired phones are household devices")

            val list = client.get("/api/devices") { bearerAuth(token) }.bodyAsText()
            assertTrue(list.contains("Thomas's phone"))
            val id = paired["deviceId"]!!.jsonPrimitive.content
            assertEquals(HttpStatusCode.OK, client.delete("/api/devices/$id") { bearerAuth("bw_bootstrap") }.status)
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/devices") { bearerAuth(token) }.status)
        }
    }

    @Test
    fun terminalQrHasAQuietZoneAndSquareShape() {
        val text = QrText.terminal("batchwise://pair?v=1&url=https%3A%2F%2Fnas&code=bwp_abc&name=Home")
        val lines = text.trimEnd('\n').split('\n')
        assertTrue(lines.all { it.length == lines[0].length })
        assertTrue(lines.first().isBlank() && lines.last().isBlank() || lines.first().all { it == ' ' || it == '▄' })
        assertTrue(lines[0].length in 25..60, "width ${lines[0].length}")
    }
}
