package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * A server on a fixed clock with an agent token (`bw_agent`, [scopes]) and
 * the admin token (`bw_admin`), for calling MCP tools and REST endpoints.
 */
class ToolHarness(now: String, scopes: List<String> = listOf("all=direct")) {
    class Reply(val text: String, val isError: Boolean) {
        val json: JsonElement get() = Json.parseToJsonElement(text)
        val obj: JsonObject get() = json.jsonObject
    }

    val dir = Files.createTempDirectory("bw-tools")
    val clock: Clock = Clock.fixed(Instant.parse("${now}Z"), ZoneOffset.UTC)
    val service: BatchWiseService

    init {
        val store = FileStore(dir)
        runBlocking { store.updateTokens { listOf(TokenRecord("agent", "claude", Tokens.hash("bw_agent"), Tokens.parseScopes(scopes), createdAt = "t")) } }
        service = BatchWiseService(store, clock = clock)
    }

    fun run(
        block: suspend (
            call: suspend (tool: String, args: String) -> Reply,
            get: suspend (path: String) -> String,
            post: suspend (path: String, body: String) -> String,
        ) -> Unit,
    ) {
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_admin"))
        testApplication {
            application { batchWiseModule(service, config, PageFetcher(), assistant = null) }
            block({ tool, args ->
                val body = client.post("/mcp") {
                    bearerAuth("bw_agent")
                    contentType(ContentType.Application.Json)
                    header("Accept", "application/json, text/event-stream")
                    header("Host", "localhost")
                    setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$tool","arguments":$args}}""")
                }.bodyAsText().let { Json.parseToJsonElement(it).jsonObject }
                val res = body["result"]?.jsonObject
                if (res == null) Reply(body["error"].toString(), true)
                else Reply(res["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content, res["isError"]?.jsonPrimitive?.content == "true")
            }, { path -> client.get(path) { bearerAuth("bw_admin") }.bodyAsText() }, { path, body ->
                client.post(path) { bearerAuth("bw_admin"); contentType(ContentType.Application.Json); setBody(body) }.bodyAsText()
            })
        }
    }
}
