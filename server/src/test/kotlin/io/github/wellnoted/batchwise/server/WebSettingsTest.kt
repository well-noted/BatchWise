package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the browser's Settings rely on from the server. */
class WebSettingsTest {
    private val browser = "bw_settings_browser"
    private val agent = "bw_settings_agent"

    @Test
    fun aBrowserSubmitsWholeChangesAsOneUndoableSetAndAgentsCant() {
        val dir = Files.createTempDirectory("bw-web-settings")
        val store = FileStore(dir)
        val service = BatchWiseService(store)
        runBlocking {
            service.submit(Principal.admin("setup", "setup"), "seed", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0))))
            store.updateTokens {
                it + TokenRecord("web1", "Edge on Windows", Tokens.hash(browser), Tokens.parseScopes(listOf("all=direct")), admin = true, createdAt = "t", browser = true) +
                    TokenRecord("ag", "Claude", Tokens.hash(agent), Tokens.parseScopes(listOf("all=direct")), createdAt = "t")
            }
        }
        testApplication {
            application { batchWiseModule(service, Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString())), PageFetcher()) }
            val body = """{"summary":"Add Ada","changes":[
                {"kind":"upsert_person","person":{"id":"ada","name":"Ada","kcalOverride":1800.0}},
                {"kind":"set_auto_approve","on":true}]}"""
            val ok = client.post("/api/changes") { bearerAuth(browser); setBody(body) }
            assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
            val h = store.snapshot.data.household
            assertTrue(h.person("ada") != null && h.autoApprove)
            val event = store.auditIndex.last()
            assertEquals("Add Ada", event.summary)
            assertEquals("web-web1", event.deviceId, "recorded as the browser's")

            assertEquals(HttpStatusCode.Forbidden, client.post("/api/changes") { bearerAuth(agent); setBody(body) }.status)
            assertEquals(HttpStatusCode.BadRequest, client.post("/api/changes") { bearerAuth(browser); setBody("""{"summary":"x","changes":[]}""") }.status)

            // The device list tells browsers from phones and assistants.
            val devices = Json.parseToJsonElement(client.get("/api/devices") { bearerAuth(browser) }.bodyAsText()).jsonArray.map { it.jsonObject }
            assertEquals("true", devices.single { it["id"]!!.jsonPrimitive.content == "web1" }["browser"]!!.jsonPrimitive.content)
            assertEquals("false", devices.single { it["id"]!!.jsonPrimitive.content == "ag" }["browser"]!!.jsonPrimitive.content)
        }
    }
}
