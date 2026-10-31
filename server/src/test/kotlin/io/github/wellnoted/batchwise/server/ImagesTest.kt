package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.SyncBatch
import io.github.wellnoted.batchwise.core.state.SyncPush
import io.github.wellnoted.batchwise.core.units.MeasureUnit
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
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImagesTest {
    private val device = Tokens.generate()
    private val agent = Tokens.generate()
    private val reader = Tokens.generate()
    private val principal = Principal.admin("phone", "phone")

    private val soup = Recipe("soup", "Soup", 4.0, listOf(RecipeIngredient("Lentils", quantity = 400.0, unit = MeasureUnit.G)))

    // Photos are drawn here, not taken from anywhere.
    private fun picture(format: String, size: Int = 24, seed: Int = 1): ByteArray {
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(seed * 40 % 256, 120, 200 - seed * 10 % 200)
        g.fillRect(0, 0, size, size)
        g.color = Color.WHITE
        g.fillOval(size / 4, size / 4, size / 2, size / 2)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(img, format, it) }.toByteArray()
    }

    /** Seeded noise, which doesn't compress, so the size is predictable. */
    private fun noise(size: Int): ByteArray {
        val rnd = java.util.Random(7)
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until size) for (y in 0 until size) img.setRGB(x, y, rnd.nextInt(0xFFFFFF))
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    /** The JDK can't encode WebP; the server only checks the RIFF/WEBP signature. */
    private fun webp(): ByteArray {
        val chunk = "VP8L".toByteArray() + byteArrayOf(5, 0, 0, 0) + ByteArray(5) { it.toByte() } + byteArrayOf(0)
        val body = "WEBP".toByteArray() + chunk
        return "RIFF".toByteArray() + byteArrayOf(body.size.toByte(), 0, 0, 0) + body
    }

    private fun setup(maxImageBytes: Int = Config.DEFAULT_MAX_IMAGE_BYTES): Pair<Path, BatchWiseService> {
        val dir = Files.createTempDirectory("bw-images")
        val store = FileStore(dir)
        runBlocking {
            store.updateTokens {
                listOf(
                    TokenRecord("phone", "phone", Tokens.hash(device), Tokens.parseScopes(listOf("all=direct")), admin = true, createdAt = "t"),
                    TokenRecord("agent", "claude", Tokens.hash(agent), Tokens.parseScopes(listOf("all=direct")), createdAt = "t"),
                    TokenRecord("reader", "reader", Tokens.hash(reader), Tokens.parseScopes(listOf("all=read")), createdAt = "t"),
                )
            }
        }
        return dir to BatchWiseService(store)
    }

    private fun config(dir: Path, max: Int) = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString())).copy(maxImageBytes = max)

    private fun app(max: Int = Config.DEFAULT_MAX_IMAGE_BYTES, block: suspend HttpClient.(dir: Path, service: BatchWiseService) -> Unit) {
        val (dir, service) = setup(max)
        testApplication {
            application { batchWiseModule(service, config(dir, max), PageFetcher(), assistant = null) }
            client.block(dir, service)
        }
    }

    private suspend fun HttpClient.upload(sha: String, bytes: ByteArray, type: String = "image/jpeg", token: String? = device): HttpResponse =
        put("/api/images/$sha") {
            token?.let { bearerAuth(it) }
            contentType(ContentType.parse(type))
            setBody(bytes)
        }

    private val json = Json

    @Test
    fun uploadThenDownloadRoundTrips() = app { dir, _ ->
        val jpg = picture("jpg")
        val sha = ImageStore.sha256(jpg)

        val first = upload(sha, jpg)
        assertEquals(HttpStatusCode.Created, first.status)
        val body = json.parseToJsonElement(first.bodyAsText()).jsonObject
        assertEquals(sha, body["sha256"]!!.jsonPrimitive.content)
        assertEquals(jpg.size, body["size"]!!.jsonPrimitive.content.toInt())
        assertEquals("true", body["created"]!!.jsonPrimitive.content)
        assertContentEquals(jpg, Files.readAllBytes(dir.resolve("images").resolve(sha)), "stored under <data dir>/images/<sha256>")

        // Uploading it again is harmless and says nothing new was stored.
        val again = upload(sha, jpg)
        assertEquals(HttpStatusCode.OK, again.status)
        assertEquals("false", json.parseToJsonElement(again.bodyAsText()).jsonObject["created"]!!.jsonPrimitive.content)

        val got = get("/api/images/$sha") { bearerAuth(device) }
        assertEquals(HttpStatusCode.OK, got.status)
        assertContentEquals(jpg, got.bodyAsBytes())
        assertEquals("image/jpeg", got.headers[HttpHeaders.ContentType])
        val cache = got.headers[HttpHeaders.CacheControl]!!
        assertTrue("max-age=31536000" in cache && "immutable" in cache, cache)
        assertEquals("\"$sha\"", got.headers[HttpHeaders.ETag])
        assertEquals("nosniff", got.headers["X-Content-Type-Options"])

        val revalidated = get("/api/images/$sha") { bearerAuth(device); header(HttpHeaders.IfNoneMatch, "\"$sha\"") }
        assertEquals(HttpStatusCode.NotModified, revalidated.status)

        val head = head("/api/images/$sha") { bearerAuth(device) }
        assertEquals(HttpStatusCode.OK, head.status)
        assertEquals(jpg.size.toString(), head.headers[HttpHeaders.ContentLength])
        assertEquals("image/jpeg", head.headers[HttpHeaders.ContentType])
        assertEquals(0, head.bodyAsBytes().size)
        assertTrue("immutable" in head.headers[HttpHeaders.CacheControl]!!)

        val none = ImageStore.sha256("never uploaded".toByteArray())
        assertEquals(HttpStatusCode.NotFound, head("/api/images/$none") { bearerAuth(device) }.status)
        assertEquals(HttpStatusCode.NotFound, get("/api/images/$none") { bearerAuth(device) }.status)
    }

    @Test
    fun pngAndWebpAreServedWithTheirOwnTypes() = app { _, _ ->
        for ((bytes, type) in listOf(picture("png", seed = 2) to "image/png", webp() to "image/webp")) {
            val sha = ImageStore.sha256(bytes)
            assertEquals(HttpStatusCode.Created, upload(sha, bytes, type).status, type)
            val got = get("/api/images/$sha") { bearerAuth(device) }
            assertEquals(type, got.headers[HttpHeaders.ContentType])
            assertContentEquals(bytes, got.bodyAsBytes())
            assertEquals(type, head("/api/images/$sha") { bearerAuth(device) }.headers[HttpHeaders.ContentType])
        }
    }

    @Test
    fun aHashMismatchIsRefusedAndNothingIsKept() = app { dir, _ ->
        val jpg = picture("jpg")
        val other = ImageStore.sha256(picture("jpg", seed = 5))
        val wrong = upload(other, jpg)
        assertEquals(HttpStatusCode.UnprocessableEntity, wrong.status)
        assertTrue("hash" in wrong.bodyAsText())
        assertEquals(HttpStatusCode.NotFound, head("/api/images/$other") { bearerAuth(device) }.status)
        assertEquals(HttpStatusCode.NotFound, head("/api/images/${ImageStore.sha256(jpg)}") { bearerAuth(device) }.status)
        Files.list(dir.resolve("images")).use { assertEquals(0L, it.count(), "no file, not even a temporary one") }
    }

    @Test
    fun onlyRealImagesWithAnAcceptedTypeAreKept() = app { dir, _ ->
        val jpg = picture("jpg")
        val png = picture("png")
        val sha = ImageStore.sha256(jpg)
        assertEquals(HttpStatusCode.UnsupportedMediaType, upload(sha, jpg, "image/gif").status)
        assertEquals(HttpStatusCode.UnsupportedMediaType, upload(sha, jpg, "text/plain").status)
        // The header says JPEG but the bytes are a PNG.
        assertEquals(HttpStatusCode.UnsupportedMediaType, upload(ImageStore.sha256(png), png, "image/jpeg").status)
        // Right hash, but not an image at all.
        val text = "<html><script>alert(1)</script></html>".toByteArray()
        assertEquals(HttpStatusCode.UnsupportedMediaType, upload(ImageStore.sha256(text), text, "image/jpeg").status)
        assertEquals(HttpStatusCode.BadRequest, upload(sha, ByteArray(0)).status)
        // Addresses must be lowercase SHA-256 hex.
        assertEquals(HttpStatusCode.BadRequest, upload(sha.uppercase(), jpg).status)
        assertEquals(HttpStatusCode.BadRequest, upload("abc123", jpg).status)
        assertEquals(HttpStatusCode.BadRequest, upload("..%2F..%2Ftokens.json", jpg).status)
        assertEquals(HttpStatusCode.NotFound, get("/api/images/..%2Ftokens.json") { bearerAuth(device) }.status)
        Files.list(dir.resolve("images")).use { assertEquals(0L, it.count()) }
    }

    @Test
    fun oversizedPhotosAreRefused() = app(max = 2_000) { dir, _ ->
        val big = noise(60)
        assertTrue(big.size > 2_000, "fixture must exceed the cap")
        val refused = upload(ImageStore.sha256(big), big, "image/png")
        assertEquals(HttpStatusCode.PayloadTooLarge, refused.status)
        assertTrue("KB" in refused.bodyAsText())
        Files.list(dir.resolve("images")).use { assertEquals(0L, it.count()) }

        // Exactly at the cap is fine.
        val edge = picture("png", size = 40, seed = 4)
        assertTrue(edge.size <= 2_000)
        val padded = edge + ByteArray(2_000 - edge.size) // a PNG reader ignores trailing bytes
        assertEquals(2_000, padded.size)
        assertEquals(HttpStatusCode.Created, upload(ImageStore.sha256(padded), padded, "image/png").status)
    }

    @Test
    fun onlyDeviceTokensMayUseImages() = app { _, _ ->
        val jpg = picture("jpg")
        val sha = ImageStore.sha256(jpg)
        assertEquals(HttpStatusCode.Created, upload(sha, jpg).status)

        for ((who, token) in listOf("no token" to null, "bad token" to "bw_nope")) {
            assertEquals(HttpStatusCode.Unauthorized, upload(sha, jpg, token = token).status, who)
            assertEquals(HttpStatusCode.Unauthorized, get("/api/images/$sha") { token?.let { bearerAuth(it) } }.status, who)
            assertEquals(HttpStatusCode.Unauthorized, head("/api/images/$sha") { token?.let { bearerAuth(it) } }.status, who)
            assertEquals(HttpStatusCode.Unauthorized, get("/api/images/missing") { token?.let { bearerAuth(it) } }.status, who)
        }
        // An agent token, even with write access to everything, and a read-only token are not devices.
        for ((who, token) in listOf("agent" to agent, "reader" to reader)) {
            assertEquals(HttpStatusCode.Forbidden, upload(sha, jpg, token = token).status, who)
            assertEquals(HttpStatusCode.Forbidden, get("/api/images/$sha") { bearerAuth(token) }.status, who)
            assertEquals(HttpStatusCode.Forbidden, head("/api/images/$sha") { bearerAuth(token) }.status, who)
            assertEquals(HttpStatusCode.Forbidden, get("/api/images/missing?have=$sha") { bearerAuth(token) }.status, who)
        }
    }

    @Test
    fun missingSaysWhichHashesTheServerLacks() = app { _, _ ->
        val a = picture("jpg", seed = 1)
        val b = picture("jpg", seed = 2)
        val shaA = ImageStore.sha256(a)
        val shaB = ImageStore.sha256(b)
        upload(shaA, a)

        fun missing(r: HttpResponse, body: String) = json.parseToJsonElement(body).jsonObject["missing"]!!.jsonArray.map { it.jsonPrimitive.content }
        val viaGet = get("/api/images/missing?have=$shaA,$shaB,$shaB") { bearerAuth(device) }
        assertEquals(listOf(shaB), missing(viaGet, viaGet.bodyAsText()))

        val viaPost = post("/api/images/missing") {
            bearerAuth(device); contentType(ContentType.Application.Json)
            setBody("""{"have":["$shaB","$shaA"]}""")
        }
        assertEquals(listOf(shaB), missing(viaPost, viaPost.bodyAsText()))

        val none = get("/api/images/missing") { bearerAuth(device) }
        assertEquals(emptyList(), missing(none, none.bodyAsText()))
        assertEquals(HttpStatusCode.BadRequest, get("/api/images/missing?have=nope") { bearerAuth(device) }.status)
        val tooMany = (1..201).joinToString(",") { ImageStore.sha256("$it".toByteArray()) }
        assertEquals(HttpStatusCode.BadRequest, get("/api/images/missing?have=$tooMany") { bearerAuth(device) }.status)
    }

    @Test
    fun theSnapshotAndSyncFeedCarryThePhotoPointer() = app { dir, service ->
        val jpg = picture("jpg")
        val sha = ImageStore.sha256(jpg)
        service.submit(principal, "Add soup", listOf(Change.UpsertRecipe(soup)))
        service.submit(principal, "Photo", listOf(Change.SetRecipeImage("soup", sha)))

        val snap = json.parseToJsonElement(get("/api/sync/snapshot") { bearerAuth(device) }.bodyAsText()).jsonObject
        assertEquals(sha, snap["data"]!!.jsonObject["recipeImages"]!!.jsonObject["soup"]!!.jsonPrimitive.content)
        assertEquals(2, snap["seq"]!!.jsonPrimitive.content.toInt())
        assertEquals(null, snap["library"]!!.jsonObject["recipes"]!!.jsonArray.single().jsonObject["imageRef"], "the recipe itself is untouched")

        val feed = json.parseToJsonElement(get("/api/sync/changes?after=1") { bearerAuth(device) }.bodyAsText()).jsonObject
        val change = feed["events"]!!.jsonArray.single().jsonObject["changes"]!!.jsonArray.single().jsonObject
        assertEquals("set_recipe_image", change["kind"]!!.jsonPrimitive.content)
        assertEquals(sha, change["sha256"]!!.jsonPrimitive.content)

        // It survives a restart, as the rest of the household does.
        val reopened = BatchWiseService(FileStore(dir))
        assertEquals(mapOf("soup" to sha), reopened.snapshot.data.recipeImages)
    }

    @Test
    fun thePhotosEndpointAnswersWithJustThePointers() = app { _, service ->
        val sha = ImageStore.sha256(picture("jpg"))
        service.submit(principal, "Add soup", listOf(Change.UpsertRecipe(soup)))
        service.submit(principal, "Photo", listOf(Change.SetRecipeImage("soup", sha)))

        val body = json.parseToJsonElement(get("/api/sync/photos") { bearerAuth(device) }.bodyAsText()).jsonObject
        assertEquals(setOf("seq", "recipeImages", "inventoryImages"), body.keys)
        assertEquals(sha, body["recipeImages"]!!.jsonObject["soup"]!!.jsonPrimitive.content)
        assertEquals(2, body["seq"]!!.jsonPrimitive.content.toInt())
        assertEquals(HttpStatusCode.Unauthorized, get("/api/sync/photos").status)
    }

    @Test
    fun theChangeAppliesAndUndoesThroughTheService() = runBlocking<Unit> {
        val (_, service) = setup()
        val shaA = ImageStore.sha256(picture("jpg", seed = 1))
        val shaB = ImageStore.sha256(picture("jpg", seed = 2))
        service.submit(principal, "Add soup", listOf(Change.UpsertRecipe(soup)))
        val first = service.submit(principal, "Photo", listOf(Change.SetRecipeImage("soup", shaA)))
        val second = service.submit(principal, "New photo", listOf(Change.SetRecipeImage("soup", shaB)))
        assertEquals(mapOf("soup" to shaB), service.snapshot.data.recipeImages)

        service.undo(principal, second.auditId!!)
        assertEquals(mapOf("soup" to shaA), service.snapshot.data.recipeImages)
        service.undo(principal, first.auditId!!)
        assertTrue(service.snapshot.data.recipeImages.isEmpty())

        // A recipe edit and a photo change are different records, so they don't hold each other up.
        val photo = service.submit(principal, "Photo", listOf(Change.SetRecipeImage("soup", shaA)))
        service.submit(principal, "Rename", listOf(Change.UpsertRecipe(soup.copy(title = "Better soup"))))
        service.undo(principal, photo.auditId!!)
        assertNull(service.snapshot.data.recipeImages["soup"])
        assertEquals("Better soup", service.recipe("soup").title)
    }

    @Test
    fun devicesPushPhotoPointersAndTheyConflictPerRecipe() = runBlocking<Unit> {
        val (_, service) = setup()
        val shaA = ImageStore.sha256(picture("jpg", seed = 1))
        val shaB = ImageStore.sha256(picture("jpg", seed = 2))
        service.submit(principal, "Add soup", listOf(Change.UpsertRecipe(soup)))

        val ande = service.syncPush(principal, SyncPush("ande-phone", 1, listOf(SyncBatch("Photo", "2026-10-20T10:00:00Z", listOf(Change.SetRecipeImage("soup", shaA))))))
        assertEquals(listOf(2L), ande.applied)
        // Thomas edited the title offline at the same base: a different record, no conflict.
        val rename = service.syncPush(principal, SyncPush("thomas-phone", 1, listOf(SyncBatch("Rename", "2026-10-20T09:00:00Z", listOf(Change.UpsertRecipe(soup.copy(title = "Better soup")))))))
        assertTrue(rename.conflicts.isEmpty())
        // An older photo from another phone loses to Ande's, the newer one.
        val older = service.syncPush(principal, SyncPush("thomas-phone", 1, listOf(SyncBatch("Photo", "2026-10-20T09:30:00Z", listOf(Change.SetRecipeImage("soup", shaB))))))
        assertTrue(older.applied.isEmpty())
        assertEquals("server", older.conflicts.single().winner)
        assertEquals(listOf("recipe-image:soup"), older.conflicts.single().keys)
        assertEquals(shaA, service.snapshot.data.recipeImages["soup"])
    }

    @Test
    fun theStoreAloneEnforcesTheCapForBodiesThatSkippedTheLengthHeader() {
        val store = ImageStore(Files.createTempDirectory("bw-cap").resolve("images"), maxBytes = 2_000)
        val big = noise(60)
        val e = kotlin.test.assertFailsWith<io.github.wellnoted.batchwise.server.store.ImageRejected> {
            store.put(ImageStore.sha256(big), ImageStore.Kind.PNG, big)
        }
        assertEquals(413, e.status)
        assertTrue(store.missing(listOf(ImageStore.sha256(big))).isNotEmpty())
    }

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

    /** A throwaway web server standing in for the internet: /p.jpg is a picture, /page is HTML, /bounce redirects to /p.jpg. */
    private fun <T> withWebsite(picture: ByteArray, block: (base: String) -> T): T {
        val web = io.ktor.server.engine.embeddedServer(io.ktor.server.cio.CIO, port = 0) {
            routing {
                get("/p.jpg") { call.respondBytes(picture, ContentType.Image.JPEG) }
                get("/page") { call.respondText("<html>not a picture</html>", ContentType.Text.Html) }
                get("/bounce") { call.respondRedirect("/p.jpg") }
            }
        }.start(wait = false)
        try {
            val port = runBlocking { web.engine.resolvedConnectors().first().port }
            return block("http://127.0.0.1:$port")
        } finally {
            web.stop(0, 0)
        }
    }

    @Test
    fun anAgentCanSetARecipePhotoFromAUrlAndItIsProposedLikeAnyOtherWrite() {
        val jpg = picture("jpg", seed = 9)
        val sha = ImageStore.sha256(jpg)
        val (dir, service) = setup()
        runBlocking { service.submit(principal, "Add soup", listOf(Change.UpsertRecipe(soup))) }
        withWebsite(jpg) { base ->
            testApplication {
                application { batchWiseModule(service, config(dir, Config.DEFAULT_MAX_IMAGE_BYTES), PageFetcher(allowPrivate = true), assistant = null) }
                // This agent token has direct access, so the pointer applies at once, through a redirect.
                val (error, text) = client.tool("set_recipe_photo", """{"recipe_id":"soup","url":"$base/bounce"}""")
                assertTrue(!error, text)
                assertEquals(sha, service.snapshot.data.recipeImages["soup"])
                assertContentEquals(jpg, Files.readAllBytes(dir.resolve("images").resolve(sha)))
                // The device can now download what the agent set.
                assertContentEquals(jpg, client.get("/api/images/$sha") { bearerAuth(device) }.bodyAsBytes())

                assertTrue(client.tool("set_recipe_photo", """{"recipe_id":"soup","url":"$base/page"}""").first, "an HTML page isn't a photo")
                assertTrue(client.tool("set_recipe_photo", """{"recipe_id":"nope","url":"$base/p.jpg"}""").first, "no such recipe")
            }
        }
    }

    @Test
    fun theSamePrivateAddressRulesAsUrlImportApplyToPhotos() {
        val jpg = picture("jpg", seed = 9)
        val (dir, service) = setup()
        runBlocking { service.submit(principal, "Add soup", listOf(Change.UpsertRecipe(soup))) }
        withWebsite(jpg) { base ->
            testApplication {
                application { batchWiseModule(service, config(dir, Config.DEFAULT_MAX_IMAGE_BYTES), PageFetcher(), assistant = null) }
                val (error, text) = client.tool("set_recipe_photo", """{"recipe_id":"soup","url":"$base/p.jpg"}""")
                assertTrue(error && "private address" in text, text)
                assertTrue(client.tool("set_recipe_photo", """{"recipe_id":"soup","url":"http://169.254.169.254/latest/meta-data"}""").first)
                assertTrue(client.tool("set_recipe_photo", """{"recipe_id":"soup","url":"file:///etc/passwd"}""").first)
                assertTrue(service.snapshot.data.recipeImages.isEmpty())
                Files.list(dir.resolve("images")).use { assertEquals(0L, it.count()) }
            }
        }
    }

    @Test
    fun anAgentWithOnlyProposeAccessGetsAProposalButTheBytesAreKept() {
        val jpg = picture("jpg", seed = 9)
        val (dir, service) = setup()
        runBlocking {
            service.submit(principal, "Add soup", listOf(Change.UpsertRecipe(soup)))
            service.store.updateTokens { list ->
                list.map { if (it.id == "agent") it.copy(scopes = Tokens.parseScopes(listOf("all=propose"))) else it }
            }
        }
        withWebsite(jpg) { base ->
            testApplication {
                application { batchWiseModule(service, config(dir, Config.DEFAULT_MAX_IMAGE_BYTES), PageFetcher(allowPrivate = true), assistant = null) }
                val (error, text) = client.tool("set_recipe_photo", """{"recipe_id":"soup","url":"$base/p.jpg"}""")
                assertTrue(!error && "proposed" in text, text)
                assertTrue(service.snapshot.data.recipeImages.isEmpty(), "nothing changes until a person approves")
                val proposal = service.store.proposals.single()
                assertEquals(listOf(Change.SetRecipeImage("soup", ImageStore.sha256(jpg))), proposal.changes)
                runBlocking { service.decide(principal, proposal.id, approve = true) }
                assertEquals(ImageStore.sha256(jpg), service.snapshot.data.recipeImages["soup"])
            }
        }
    }
}
