package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StorageLocation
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

/** What the browser's Inbox, Proposals and History rely on from the server. */
class WebInboxTest {
    private val device = "bw_inbox_device"
    private val agent = Principal("agent", "Claude", Tokens.parseScopes(listOf("all=propose")), admin = false)

    private fun setup(): Triple<java.nio.file.Path, FileStore, BatchWiseService> {
        val dir = Files.createTempDirectory("bw-web-inbox")
        val store = FileStore(dir)
        val service = BatchWiseService(store)
        runBlocking {
            service.submit(Principal.admin("setup", "setup"), "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertInventoryItem(InventoryItem("jar", "Mystery jar", location = StorageLocation.FRIDGE)),
            ))
            store.updateTokens { it + TokenRecord("dev", "Laptop", Tokens.hash(device), Tokens.parseScopes(listOf("all=direct")), admin = true, createdAt = "t", browser = true) }
        }
        return Triple(dir, store, service)
    }

    private fun notices(body: String) = Json.parseToJsonElement(body).jsonArray.map { it.jsonObject }

    @Test
    fun theInboxListsWaitingProposalsAndThingsToName() {
        val (dir, store, service) = setup()
        val proposed = runBlocking { service.submit(agent, "Add Ada", listOf(Change.UpsertPerson(Person("ada", "Ada", kcalOverride = 1800.0)))) }
        assertEquals("proposed", proposed.status)
        testApplication {
            application { batchWiseModule(service, Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString())), PageFetcher()) }
            val inbox = notices(client.get("/api/inbox") { bearerAuth(device) }.bodyAsText())
            val proposal = inbox.single { it["kind"]!!.jsonPrimitive.content == "proposal" }
            assertEquals(proposed.proposalId, proposal["proposalId"]!!.jsonPrimitive.content)
            assertTrue(proposal["body"]!!.jsonPrimitive.content.endsWith("from Claude"))
            val name = inbox.single { it["kind"]!!.jsonPrimitive.content == "name" }
            assertEquals("jar", name["itemId"]!!.jsonPrimitive.content)

            // Approving it at the desk applies it, and the notice is gone.
            val ok = client.post("/api/proposals/${proposed.proposalId}/approve") { bearerAuth(device) }
            assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
            assertTrue(store.snapshot.data.household.person("ada") != null)
            assertTrue(notices(client.get("/api/inbox") { bearerAuth(device) }.bodyAsText()).none { it["kind"]!!.jsonPrimitive.content == "proposal" })

            // Assistants don't get the household's inbox.
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/inbox").status)
        }
    }

    @Test
    fun approvingAfterAnEditIsAConflictUnlessForcedAndUndoIsTheBrowsers() {
        val (dir, store, service) = setup()
        val proposed = runBlocking { service.submit(agent, "Rename the jar", listOf(Change.UpsertInventoryItem(InventoryItem("jar", "Kimchi", location = StorageLocation.FRIDGE)))) }
        testApplication {
            application { batchWiseModule(service, Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString())), PageFetcher()) }
            // Someone changes the jar after it was proposed.
            client.post("/api/inventory/jar/level") { bearerAuth(device); setBody("""{"level":"low"}""") }
            val refused = client.post("/api/proposals/${proposed.proposalId}/approve") { bearerAuth(device) }
            assertEquals(HttpStatusCode.Conflict, refused.status)
            assertTrue("changed since it was proposed" in refused.bodyAsText(), refused.bodyAsText())
            val forced = client.post("/api/proposals/${proposed.proposalId}/approve?force=true") { bearerAuth(device) }
            assertEquals(HttpStatusCode.OK, forced.status, forced.bodyAsText())

            // History shows it as the assistant's; undoing it from the browser is audited as the browser's.
            val history = Json.parseToJsonElement(client.get("/api/audit?limit=10") { bearerAuth(device) }.bodyAsText()).jsonArray.map { it.jsonObject }
            val approved = history.first { it["proposalId"]?.jsonPrimitive?.content == proposed.proposalId }
            assertEquals("true", approved["byAssistant"]!!.jsonPrimitive.content)
            val undo = client.post("/api/audit/${approved["id"]!!.jsonPrimitive.content}/undo") { bearerAuth(device) }
            assertEquals(HttpStatusCode.OK, undo.status, undo.bodyAsText())
            assertEquals("Mystery jar", store.snapshot.data.inventory.single { it.id == "jar" }.name)
            assertEquals("web-dev", store.auditIndex.last().deviceId)
        }
    }
}
