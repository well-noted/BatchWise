package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.store.ImageStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class InventoryPhotosTest {
    private val agent = Tokens.generate()
    private val device = Tokens.generate()
    private val principal = Principal.admin("phone", "phone")
    private val json = Json { ignoreUnknownKeys = true }

    private fun picture(seed: Int = 1): ByteArray {
        val img = BufferedImage(24, 24, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(seed * 40 % 256, 120, 200)
        g.fillRect(0, 0, 24, 24)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
    }

    private fun setup(): Pair<Path, BatchWiseService> {
        val dir = Files.createTempDirectory("bw-inv-photos")
        val store = FileStore(dir)
        runBlocking {
            store.updateTokens {
                listOf(
                    TokenRecord("phone", "phone", Tokens.hash(device), Tokens.parseScopes(listOf("all=direct")), admin = true, createdAt = "t"),
                    TokenRecord("agent", "claude", Tokens.hash(agent), Tokens.parseScopes(listOf("all=direct")), createdAt = "t"),
                )
            }
        }
        val service = BatchWiseService(store)
        runBlocking {
            service.submit(
                principal, "Stock",
                listOf(Change.UpsertInventoryItem(InventoryItem("rice1", "Rice", foodId = "rice")), Change.UpsertInventoryItem(InventoryItem("rice2", "Rice", foodId = "rice")), Change.UpsertInventoryItem(InventoryItem("beans", "Beans"))),
            )
        }
        return dir to service
    }

    private fun config(dir: Path, max: Int = Config.DEFAULT_MAX_IMAGE_BYTES) = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString())).copy(maxImageBytes = max)

    private suspend fun HttpClient.tool(name: String, args: String): Pair<Boolean, String> {
        val body = post("/mcp") {
            bearerAuth(agent)
            contentType(ContentType.Application.Json)
            header("Accept", "application/json, text/event-stream")
            header("Host", "localhost")
            setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$name","arguments":$args}}""")
        }.bodyAsText().let { json.parseToJsonElement(it).jsonObject }
        val res = body["result"]!!.jsonObject
        return (res["isError"]?.jsonPrimitive?.content == "true") to res["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content
    }

    private suspend fun HttpClient.inventory(): Map<String, JsonObject> =
        json.parseToJsonElement(tool("get_inventory", "{}").second).jsonArray.map { it.jsonObject }.associateBy { it["id"]!!.jsonPrimitive.content }

    private fun <T> withWebsite(picture: ByteArray, block: (base: String) -> T): T {
        val web = io.ktor.server.engine.embeddedServer(io.ktor.server.cio.CIO, port = 0) {
            routing { get("/p.jpg") { call.respondBytes(picture, ContentType.Image.JPEG) } }
        }.start(wait = false)
        try {
            return block("http://127.0.0.1:${runBlocking { web.engine.resolvedConnectors().first().port }}")
        } finally {
            web.stop(0, 0)
        }
    }

    @Test
    fun anItemGetsAPhotoFromAUrlAndGetInventorySaysSo() {
        val jpg = picture(3)
        val sha = ImageStore.sha256(jpg)
        val (dir, service) = setup()
        withWebsite(jpg) { base ->
            testApplication {
                application { batchWiseModule(service, config(dir), PageFetcher(allowPrivate = true), assistant = null) }
                val before = client.inventory()
                assertEquals(false, before["rice1"]!!["hasPhoto"]!!.jsonPrimitive.boolean)
                val (error, text) = client.tool("set_inventory_photo", """{"item_id":"rice1","url":"$base/p.jpg"}""")
                assertTrue(!error, text)
                assertEquals(mapOf("item:rice1" to sha), service.snapshot.data.inventoryImages)
                val after = client.inventory()
                val rice1 = after["rice1"]!!
                assertEquals(true, rice1["hasPhoto"]!!.jsonPrimitive.boolean)
                assertEquals(sha, rice1["photoSha256"]!!.jsonPrimitive.content)
                assertEquals("/api/images/$sha", rice1["photoUrl"]!!.jsonPrimitive.content)
                assertEquals("item", rice1["photoScope"]!!.jsonPrimitive.content)
                assertEquals(false, after["rice2"]!!["hasPhoto"]!!.jsonPrimitive.boolean, "only that container")
                // The photo bytes come from the same image route phones already use, and sync lists the pointer.
                assertEquals(jpg.size, client.get("/api/images/$sha") { bearerAuth(device) }.bodyAsBytes().size)
                assertEquals(mapOf("item:rice1" to sha), service.syncPhotos(principal).inventoryImages)

                val (clearError, clearText) = client.tool("set_inventory_photo", """{"item_id":"rice1","clear":true}""")
                assertTrue(!clearError, clearText)
                assertTrue(service.snapshot.data.inventoryImages.isEmpty())
                assertEquals(false, client.inventory()["rice1"]!!["hasPhoto"]!!.jsonPrimitive.boolean)
            }
        }
    }

    @Test
    fun aFoodPhotoCoversEveryContainerAndAnItemsOwnWins() {
        val food = picture(1)
        val own = picture(2)
        val (dir, service) = setup()
        testApplication {
            application { batchWiseModule(service, config(dir), PageFetcher(), assistant = null) }
            val b64 = { b: ByteArray -> Base64.getEncoder().encodeToString(b) }
            assertTrue(!client.tool("set_inventory_photo", """{"food_id":"rice","image_base64":"${b64(food)}"}""").first)
            val shared = client.inventory()
            assertEquals("food", shared["rice1"]!!["photoScope"]!!.jsonPrimitive.content)
            assertEquals("food", shared["rice2"]!!["photoScope"]!!.jsonPrimitive.content)
            assertEquals(false, shared["beans"]!!["hasPhoto"]!!.jsonPrimitive.boolean)
            // A data: URL prefix is accepted.
            assertTrue(!client.tool("set_inventory_photo", """{"item_id":"rice2","image_base64":"data:image/jpeg;base64,${b64(own)}"}""").first)
            val mixed = client.inventory()
            assertEquals(ImageStore.sha256(food), mixed["rice1"]!!["photoSha256"]!!.jsonPrimitive.content)
            assertEquals(ImageStore.sha256(own), mixed["rice2"]!!["photoSha256"]!!.jsonPrimitive.content)
            assertEquals("item", mixed["rice2"]!!["photoScope"]!!.jsonPrimitive.content)
            // Clearing the item's own picture falls back to its food's.
            assertTrue(!client.tool("set_inventory_photo", """{"item_id":"rice2","clear":true}""").first)
            assertEquals(ImageStore.sha256(food), client.inventory()["rice2"]!!["photoSha256"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun badRequestsChangeNothing() {
        val jpg = picture()
        val (dir, service) = setup()
        testApplication {
            application { batchWiseModule(service, config(dir, max = 500), PageFetcher(), assistant = null) }
            val b64 = Base64.getEncoder().encodeToString(jpg)
            assertTrue(client.tool("set_inventory_photo", """{"url":"http://x/y.jpg"}""").first, "no target")
            assertTrue(client.tool("set_inventory_photo", """{"item_id":"rice1","food_id":"rice","image_base64":"$b64"}""").first, "two targets")
            assertTrue(client.tool("set_inventory_photo", """{"item_id":"nope","image_base64":"$b64"}""").first, "no such item")
            assertTrue(client.tool("set_inventory_photo", """{"item_id":"rice1"}""").first, "no image")
            assertTrue(client.tool("set_inventory_photo", """{"item_id":"rice1","url":"http://x/y.jpg","image_base64":"$b64"}""").first, "two images")
            assertTrue(client.tool("set_inventory_photo", """{"item_id":"rice1","image_base64":"%%%"}""").first, "not base64")
            assertTrue(client.tool("set_inventory_photo", """{"item_id":"rice1","image_base64":"${Base64.getEncoder().encodeToString("<html>hi</html>".toByteArray())}"}""").first, "not an image")
            val big = ByteArray(2_000) { 0xFF.toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() }
            assertTrue(client.tool("set_inventory_photo", """{"item_id":"rice1","image_base64":"${Base64.getEncoder().encodeToString(big)}"}""").first, "over the size limit")
            assertTrue(service.snapshot.data.inventoryImages.isEmpty())
            Files.list(dir.resolve("images")).use { assertEquals(0L, it.count()) }
        }
    }
}
