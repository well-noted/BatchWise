package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.server.foods.LookupFailedException
import io.github.wellnoted.batchwise.server.foods.OpenFoodFactsLookup
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Open Food Facts lookups against a local stand-in. The product is invented. */
class ProductLookupTest {
    private var stub: EmbeddedServer<*, *>? = null
    private val requests = mutableListOf<Pair<String, String?>>()

    private fun startStub(): String {
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            routing {
                get("/product/{code}") {
                    val code = call.parameters["code"]!!
                    synchronized(requests) { requests += code to call.request.header("User-Agent") }
                    when (code) {
                        "0012345678905" -> call.respondText(
                            """{"code":"0012345678905","status":1,"product":{"product_name":"Oat crackers","brands":"Testbrand","quantity":"200 g"}}""",
                            ContentType.Application.Json,
                        )
                        "11111111" -> call.respondText("busy", status = HttpStatusCode.ServiceUnavailable)
                        else -> call.respondText("""{"code":"$code","status":0}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                    }
                }
            }
        }.start(wait = false)
        stub = server
        val port = runBlocking { server.engine.resolvedConnectors().single().port }
        return "http://127.0.0.1:$port"
    }

    @AfterTest
    fun stop() {
        stub?.stop(100, 500)
    }

    @Test
    fun looksUpOnceAndNamesItself() = runBlocking<Unit> {
        val base = startStub()
        val lookup = OpenFoodFactsLookup(urlFor = { "$base/product/$it" })
        val product = lookup.lookup("0012345678905")!!
        assertEquals("Testbrand Oat crackers", product.displayName)
        assertEquals(200.0, product.unitSize!!.amount)
        // Asked once: the second answer comes from memory.
        lookup.lookup("0012345678905")
        assertEquals(1, requests.count { it.first == "0012345678905" })
        assertTrue(requests.first().second!!.startsWith("BatchWise/"))
        // Unknown products are null (and remembered); a server error says to try again.
        assertNull(lookup.lookup("22222222"))
        assertFailsWith<LookupFailedException> { lookup.lookup("11111111") }
        assertFailsWith<IllegalArgumentException> { lookup.lookup("12ab") }
        lookup.close()
    }
}
