package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.store.ImageStore
import io.github.wellnoted.batchwise.server.web.FetchRefusedException
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Product images from a (fake) retailer become food pictures, once, and never replace a picture a person set. */
class ProductPicturesTest {
    private val agent = Tokens.generate()
    private val admin = Principal.admin("phone", "phone")
    private val json = Json { ignoreUnknownKeys = true }

    private fun picture(seed: Int): ByteArray {
        val img = BufferedImage(24, 24, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(seed * 40 % 256, 90, 200)
        g.fillRect(0, 0, 24, 24)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
    }

    private class FakeFetcher(val files: Map<String, ByteArray>) : PageFetcher() {
        val asked = mutableListOf<String>()
        override suspend fun fetchImage(url: String, limit: Int): ByteArray {
            asked += url
            return files[url] ?: throw FetchRefusedException("HTTP 404")
        }
    }

    private val rice = picture(1)
    private val beans = picture(2)
    private val mine = picture(3)
    private val mineSha get() = ImageStore.sha256(mine)

    private fun setup(): Pair<Path, BatchWiseService> {
        val dir = Files.createTempDirectory("bw-product-pics")
        val store = FileStore(dir)
        runBlocking {
            store.updateTokens { listOf(TokenRecord("agent", "claude", Tokens.hash(agent), Tokens.parseScopes(listOf("all=direct")), createdAt = "t")) }
        }
        val service = BatchWiseService(store)
        runBlocking {
            service.submit(
                admin, "Stock",
                listOf(
                    Change.UpsertInventoryItem(InventoryItem("rice1", "Rice", foodId = "rice")),
                    Change.UpsertInventoryItem(InventoryItem("rice2", "Rice", foodId = "rice")),
                    Change.UpsertInventoryItem(InventoryItem("beans1", "Black beans", foodId = "beans")),
                    Change.UpsertInventoryItem(InventoryItem("oats1", "Oats", foodId = "oats")),
                    Change.UpsertInventoryItem(InventoryItem("loose", "Mystery jar")),
                ),
            )
        }
        return dir to service
    }

    private fun config(dir: Path) = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString()))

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

    private val riceArgs = """{"food_id":"rice","product":"100000001","name":"Rice","package_amount":5,"package_unit":"LB","image_url":"https://img.example/rice.jpg"}"""

    @Test
    fun mappingAProductWithAnImageGivesTheFoodItsPictureAndKeepsTheReference() {
        val (dir, service) = setup()
        val fetcher = FakeFetcher(mapOf("https://img.example/rice.jpg" to rice))
        testApplication {
            application { batchWiseModule(service, config(dir), fetcher, assistant = null) }
            val (err, text) = client.tool("map_product", riceArgs)
            assertTrue(!err, text)
            assertEquals(mapOf("food:rice" to ImageStore.sha256(rice)), service.snapshot.data.inventoryImages)
            assertEquals("https://img.example/rice.jpg", service.snapshot.data.household.products.single().imageUrl)
            assertTrue("attached" in text, text)
        }
    }

    @Test
    fun aPictureAPersonSetIsNeverReplaced() {
        val (dir, service) = setup()
        runBlocking { service.submit(admin, "mine", listOf(Change.SetInventoryImage(foodId = "rice", sha256 = mineSha))) }
        val fetcher = FakeFetcher(mapOf("https://img.example/rice.jpg" to rice))
        testApplication {
            application { batchWiseModule(service, config(dir), fetcher, assistant = null) }
            val (err, text) = client.tool("map_product", riceArgs)
            assertTrue(!err, text)
            assertEquals(mapOf("food:rice" to mineSha), service.snapshot.data.inventoryImages)
            assertTrue(fetcher.asked.isEmpty(), "nothing was downloaded for a food that already has a picture")
            assertTrue("kept" in text, text)
        }
    }

    @Test
    fun aFailedImageDoesNotStopTheMapping() {
        val (dir, service) = setup()
        testApplication {
            application { batchWiseModule(service, config(dir), FakeFetcher(emptyMap()), assistant = null) }
            val (err, text) = client.tool("map_product", riceArgs)
            assertTrue(!err, text)
            assertEquals(1, service.snapshot.data.household.products.size)
            assertTrue(service.snapshot.data.inventoryImages.isEmpty())
            assertTrue("failed" in text, text)
        }
    }

    @Test
    fun fillInventoryPhotosDryRunsFirstThenAttachesAndSaysWhatItSkipped() {
        val (dir, service) = setup()
        runBlocking {
            service.submit(
                admin, "Mapped",
                listOf(
                    Change.UpsertProduct(Product("rice", "walmart", "Rice", Quantity(5.0, MeasureUnit.LB), sku = "1", imageUrl = "https://img.example/rice.jpg")),
                    Change.UpsertProduct(Product("beans", "walmart", "Beans", Quantity(1.0, MeasureUnit.LB), sku = "2", imageUrl = "https://img.example/beans.jpg")),
                    Change.UpsertProduct(Product("oats", "walmart", "Oats", Quantity(1.0, MeasureUnit.LB), sku = "3")),
                    Change.SetInventoryImage(itemId = "beans1", sha256 = mineSha),
                ),
            )
        }
        val fetcher = FakeFetcher(mapOf("https://img.example/rice.jpg" to rice, "https://img.example/beans.jpg" to beans))
        testApplication {
            application { batchWiseModule(service, config(dir), fetcher, assistant = null) }
            val (e1, dry) = client.tool("fill_inventory_photos", "{}")
            assertTrue(!e1, dry)
            val d = json.parseToJsonElement(dry).jsonObject
            assertEquals("true", d["dry_run"]!!.jsonPrimitive.content)
            assertEquals(1, d["pictures"]!!.jsonArray.size, "only rice: beans1 has its own picture, oats has no product image")
            assertEquals("would_attach", d["pictures"]!!.jsonArray[0].jsonObject["status"]!!.jsonPrimitive.content)
            assertEquals(setOf("oats1", "loose"), d["skipped"]!!.jsonArray.map { it.jsonObject["itemId"]!!.jsonPrimitive.content }.toSet())
            assertTrue(fetcher.asked.isEmpty(), "a dry run downloads nothing")
            assertEquals(mapOf("item:beans1" to mineSha), service.snapshot.data.inventoryImages)

            val (e2, applied) = client.tool("fill_inventory_photos", """{"dry_run":false}""")
            assertTrue(!e2, applied)
            assertEquals(mapOf("item:beans1" to mineSha, "food:rice" to ImageStore.sha256(rice)), service.snapshot.data.inventoryImages)
            assertEquals(listOf("https://img.example/rice.jpg"), fetcher.asked)

            val (_, again) = client.tool("fill_inventory_photos", """{"dry_run":false}""")
            assertTrue("nothing_to_apply" in again, again)
        }
    }
}
