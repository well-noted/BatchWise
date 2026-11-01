package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.HttpClient
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The browser's Kitchen screen, signed in by cookie, making the same calls the web app makes. */
class WebKitchenTest {
    private fun png(): ByteArray = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

    private fun withBrowser(block: suspend HttpClient.(FileStore, String) -> Unit) {
        val dir = Files.createTempDirectory("bw-web-kitchen")
        val store = FileStore(dir)
        val service = BatchWiseService(store)
        runBlocking {
            service.submit(Principal.admin("setup", "setup"), "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertInventoryItem(InventoryItem("beans", "Black beans", quantity = Quantity(3.0, MeasureUnit.ITEM), location = StorageLocation.PANTRY)),
                Change.UpsertInventoryItem(InventoryItem("milk", "Milk", quantity = Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE)),
            ))
        }
        testApplication {
            application { batchWiseModule(service, Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString())), PageFetcher()) }
            val c = createClient { defaultRequest { header(HttpHeaders.Host, "localhost"); header("X-BatchWise-Csrf", "1") } }
            val (code, _) = BrowserSignIn(FileStore(dir)).createCode("cli")
            val r = c.post("/api/web/session") { setBody("""{"code":"$code","deviceName":"Laptop"}""") }
            val cookie = "bw_session=" + r.headers.getAll(HttpHeaders.SetCookie)!!.first { it.startsWith("bw_session=") }.substringAfter('=').substringBefore(';')
            val signedIn = createClient { defaultRequest { header(HttpHeaders.Host, "localhost"); header("X-BatchWise-Csrf", "1"); header(HttpHeaders.Cookie, cookie) } }
            signedIn.block(store, cookie)
        }
    }

    private fun FileStore.item(id: String) = snapshot.data.inventory.single { it.id == id }

    @Test
    fun countsLevelsUseByAndMoves() = withBrowser { store, _ ->
        val view = Json.parseToJsonElement(get("/api/inventory/view").bodyAsText()).jsonArray.map { it.jsonObject }
        assertEquals(setOf("beans", "milk"), view.map { it["id"]!!.jsonPrimitive.content }.toSet())
        assertTrue(view.all { it["areaId"] != null && it["freshness"] != null }, "every item comes with its area and freshness")

        assertEquals(HttpStatusCode.OK, post("/api/inventory/beans/adjust") { setBody("""{"by":-1.0}""") }.status)
        assertEquals(2.0, store.item("beans").quantity!!.amount)
        assertEquals(HttpStatusCode.OK, post("/api/inventory/milk/level") { setBody("""{"level":"opened"}""") }.status)
        assertEquals(StockLevel.OPENED, store.item("milk").level)
        assertEquals(HttpStatusCode.OK, post("/api/inventory/milk/expiry") { setBody("""{"expires":"2026-12-24"}""") }.status)
        assertEquals("2026-12-24", store.item("milk").expires)

        val freezer = Json.parseToJsonElement(get("/api/areas").bodyAsText()).jsonArray.map { it.jsonObject }.first { it["type"]!!.jsonPrimitive.content == "freezer" }
        val moved = post("/api/inventory/milk/move") { setBody("""{"area":"${freezer["id"]!!.jsonPrimitive.content}"}""") }
        assertEquals(HttpStatusCode.OK, moved.status, moved.bodyAsText())
        assertEquals(StorageLocation.FREEZER, store.item("milk").location)
    }

    @Test
    fun aShopIsPutAwayInOneChange() = withBrowser { store, _ ->
        val before = store.lastSeq
        val r = post("/api/inventory/purchases") {
            setBody("""{"items":[{"name":"Black beans","quantity":{"amount":2.0,"unit":"ITEM"}},{"name":"Spinach","quantity":{"amount":1.0,"unit":"ITEM"}}]}""")
        }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertEquals(before + 1, store.lastSeq, "one change for the whole trip")
        assertTrue(store.snapshot.data.inventory.any { it.name.equals("Spinach", ignoreCase = true) })
    }

    @Test
    fun anItemsOwnPhoto() = withBrowser { store, _ ->
        val r = post("/api/inventory/beans/photo") { header(HttpHeaders.ContentType, "image/png"); setBody(png()) }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertTrue(store.snapshot.data.inventoryImages.containsKey("item:beans"))
        val beans = Json.parseToJsonElement(get("/api/inventory/view").bodyAsText()).jsonArray.map { it.jsonObject }.single { it["id"]!!.jsonPrimitive.content == "beans" }
        assertTrue(beans["photoUrl"]!!.jsonPrimitive.content.startsWith("/api/images/"))
        assertEquals(HttpStatusCode.NotFound, post("/api/inventory/nope/photo") { header(HttpHeaders.ContentType, "image/png"); setBody(png()) }.status)
        assertEquals(HttpStatusCode.OK, delete("/api/inventory/beans/photo").status)
        assertNull(store.snapshot.data.inventoryImages["item:beans"])
    }
}
