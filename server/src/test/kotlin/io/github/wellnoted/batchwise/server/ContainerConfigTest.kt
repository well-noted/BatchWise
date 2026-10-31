package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContainerConfigTest {
    @Test
    fun defaultsAreTheDocumentedOnes() {
        val c = Config.fromEnv(emptyMap())
        assertEquals(Paths.get("data"), c.dataDir)
        assertEquals("0.0.0.0", c.host)
        assertEquals(8484, c.port)
        assertEquals(Paths.get("data").resolve("foods.sqlite"), c.foodsDb)
        assertNull(c.adminToken)
        assertNull(c.walmart)
        assertNull(c.publicUrl)
    }

    @Test
    fun everythingComesFromTheEnvironment() {
        val c = Config.fromEnv(mapOf(
            "BATCHWISE_DATA_DIR" to "/data", "BATCHWISE_HOST" to "127.0.0.1", "BATCHWISE_PORT" to " 9000 ",
            "BATCHWISE_ADMIN_TOKEN" to "bw_boot", "BATCHWISE_PUBLIC_URL" to "http://nas.local:9000/",
            "BATCHWISE_ALLOWED_HOSTS" to "nas.local, nas.ts.net",
            "BATCHWISE_WALMART_CONSUMER_ID" to "id", "BATCHWISE_WALMART_KEY_VERSION" to "2", "BATCHWISE_WALMART_PRIVATE_KEY" to "/data/k.pem",
        ))
        assertEquals(Paths.get("/data"), c.dataDir)
        assertEquals(Paths.get("/data").resolve("foods.sqlite"), c.foodsDb, "the food database defaults to inside the data dir")
        assertEquals("127.0.0.1", c.host)
        assertEquals(9000, c.port)
        assertEquals("bw_boot", c.adminToken)
        assertEquals("http://nas.local:9000", c.publicUrl)
        assertTrue(c.allowedHosts.containsAll(listOf("localhost", "nas.local", "nas.ts.net")))
        assertEquals(Paths.get("/data/k.pem"), c.walmart?.privateKey)
        assertEquals(Paths.get("/elsewhere/f.sqlite"), Config.fromEnv(mapOf("BATCHWISE_FOODS_DB" to "/elsewhere/f.sqlite")).foodsDb)
    }

    @Test
    fun badPortsFailWithAClearMessage() {
        assertEquals(8484, Config.parsePort("  "))
        for (bad in listOf("abc", "0", "70000", "-1")) {
            val e = assertFailsWith<IllegalArgumentException>(bad) { Config.parsePort(bad) }
            assertTrue(e.message!!.contains("BATCHWISE_PORT") && e.message!!.contains(bad), e.message)
        }
    }

    @Test
    fun healthNeedsNoTokenAndReportsTheVersion() = testApplication {
        val dir = Files.createTempDirectory("bw-health")
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString()))
        application { batchWiseModule(BatchWiseService(FileStore(dir)), config, PageFetcher()) }
        val r = client.get("/health")
        assertEquals(HttpStatusCode.OK, r.status)
        val body = Json.parseToJsonElement(r.bodyAsText()).jsonObject
        assertEquals("ok", body["status"]!!.jsonPrimitive.content)
        assertTrue(body["version"]!!.jsonPrimitive.content.isNotBlank())
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/recipes").status, "other routes still need a token")
    }
}
