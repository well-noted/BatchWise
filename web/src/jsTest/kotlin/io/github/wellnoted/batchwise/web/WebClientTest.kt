package io.github.wellnoted.batchwise.web

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A server stand-in: answers by "METHOD path" and records every request. */
private class FakeServer : Transport {
    class Call(val method: String, val path: String, val body: String?, val headers: Map<String, String>)

    val calls = mutableListOf<Call>()
    private val answers = mutableMapOf<String, ArrayDeque<HttpResult>>()

    fun on(route: String, status: Int, body: String) {
        answers.getOrPut(route) { ArrayDeque() }.addLast(HttpResult(status, body))
    }

    override suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult {
        calls += Call(method, path, body, headers)
        val queue = answers["$method $path"] ?: return HttpResult(404, """{"error":"no route $method $path"}""")
        return if (queue.size > 1) queue.removeFirst() else queue.first()
    }
}

private const val ME = """{"deviceId":"d1","deviceName":"Firefox on Windows","personId":"thomas","personName":"Thomas","serverName":"Home","today":"2026-11-01","lastSeq":42}"""

class WebClientTest {
    @Test
    fun writesCarryTheCsrfHeaderAndReadsDoNot() = runTest {
        val server = FakeServer()
        server.on("GET /api/web/me", 200, ME)
        server.on("POST /api/web/session", 200, ME)
        val api = BatchWiseApi(server)

        assertEquals("Thomas", api.me().personName)
        api.signInWithCode(" k7qd-9xmp ", "Firefox on Windows")

        val get = server.calls[0]
        assertNull(get.headers[BatchWiseApi.CSRF_HEADER])
        val post = server.calls[1]
        assertEquals("1", post.headers[BatchWiseApi.CSRF_HEADER])
        assertEquals("application/json", post.headers["Content-Type"])
        assertTrue(""""code":"k7qd-9xmp"""" in post.body!!, post.body)
    }

    @Test
    fun serverErrorsBecomeApiExceptionsWithTheirMessage() = runTest {
        val server = FakeServer()
        server.on("POST /api/web/session", 400, """{"error":"that code is wrong, expired or already used"}""")
        val e = assertFailsWith<ApiException> { BatchWiseApi(server).signInWithCode("nope", "x") }
        assertEquals(400, e.status)
        assertEquals("that code is wrong, expired or already used", e.message)
    }

    @Test
    fun pathsAreEncoded() = runTest {
        val server = FakeServer()
        server.on("GET /api/recipes/a%2Fb%20c", 200, """{"id":"a/b c","title":"T","servings":1.0,"ingredients":[],"steps":[]}""")
        assertEquals("T", BatchWiseApi(server).recipe("a/b c").title)
    }

    @Test
    fun aBrowserWithoutASessionIsSignedOut() = runTest {
        val server = FakeServer()
        server.on("GET /api/web/me", 401, """{"error":"missing or invalid bearer token"}""")
        val session = SessionModel(BatchWiseApi(server), "Edge on Windows")
        session.load()
        assertEquals(Session.SignedOut(null), session.session)
    }

    @Test
    fun signingInWithACodeAndOut() = runTest {
        val server = FakeServer()
        server.on("POST /api/web/session", 200, ME)
        server.on("DELETE /api/web/session", 200, """{"status":"signed-out"}""")
        val session = SessionModel(BatchWiseApi(server), "Edge on Windows")

        assertEquals("Type the code first.", session.signInWithCode("  "))
        assertNull(session.signInWithCode("K7QD-9XMP"))
        assertEquals("Thomas", (session.session as Session.SignedIn).me.personName)
        assertTrue("Edge on Windows" in server.calls.last().body!!)

        session.signOut()
        assertIs<Session.SignedOut>(session.session)
        assertEquals("DELETE", server.calls.last().method)
    }

    @Test
    fun theQrSignInWaitsForThePhone() = runTest {
        val server = FakeServer()
        server.on("POST /api/web/login", 200, """{"id":"L1","code":"K7QD-9XMP","uri":"batchwise://browser?v=1","qrSvg":"<svg/>","expiresAt":"2026-11-01T12:05:00Z"}""")
        server.on("GET /api/web/login/L1", 200, """{"status":"waiting"}""")
        server.on("GET /api/web/login/L1", 200, """{"status":"waiting"}""")
        server.on("GET /api/web/login/L1", 200, """{"status":"signed-in"}""")
        server.on("GET /api/web/me", 200, ME)
        val session = SessionModel(BatchWiseApi(server), "Edge on Windows")

        session.startQr()
        assertEquals("K7QD-9XMP", session.qr?.code)
        val waiting = launch { session.waitForPhone(pollMillis = 2_000) }
        runCurrent()
        assertEquals(1, server.calls.count { it.path == "/api/web/login/L1" })
        advanceTimeBy(4_001)
        waiting.join()
        assertEquals(3, server.calls.count { it.path == "/api/web/login/L1" })
        assertIs<Session.SignedIn>(session.session)
        assertNull(session.qr)
    }

    @Test
    fun anExpiredQrIsReplaced() = runTest {
        val server = FakeServer()
        server.on("POST /api/web/login", 200, """{"id":"L1","code":"AAAA-AAAA","uri":"u","qrSvg":"<svg/>","expiresAt":"t"}""")
        server.on("POST /api/web/login", 200, """{"id":"L2","code":"BBBB-BBBB","uri":"u","qrSvg":"<svg/>","expiresAt":"t"}""")
        server.on("GET /api/web/login/L1", 404, """{"error":"sign-in not found"}""")
        val session = SessionModel(BatchWiseApi(server), "x")
        session.startQr()
        session.waitForPhone()
        assertEquals("L2", session.qr?.id)
        assertEquals("That code expired. Here's a new one.", session.qrMessage)
    }

    @Test
    fun liveUpdatesReportOnlyRealChanges() = runTest {
        val server = FakeServer()
        server.on("GET /api/sync/head?after=42", 200, """{"lastSeq":42,"keys":[],"truncated":false,"pendingProposals":0}""")
        server.on("GET /api/sync/head?after=42", 200, """{"lastSeq":44,"keys":["plan:p1"],"truncated":false,"pendingProposals":1}""")
        server.on("GET /api/sync/head?after=44", 200, """{"lastSeq":44,"keys":[],"truncated":false,"pendingProposals":1}""")
        val seen = mutableListOf<SyncHead>()
        val live = LiveUpdates(BatchWiseApi(server), 42, pending = 0)
        val job = launch { live.run(intervalMillis = 5_000) { seen += it } }
        advanceTimeBy(15_001)
        job.cancel()
        assertEquals(listOf(listOf("plan:p1")), seen.map { it.keys })
        assertEquals(44, live.lastSeq)
    }

    @Test
    fun liveUpdatesSkipHiddenTabs() = runTest {
        val server = FakeServer()
        server.on("GET /api/sync/head?after=1", 200, """{"lastSeq":2,"keys":["x"],"truncated":false,"pendingProposals":0}""")
        val job = launch { LiveUpdates(BatchWiseApi(server), 1, 0).run(visible = { false }) { } }
        advanceTimeBy(20_000)
        job.cancel()
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun deviceNamesReadLikeTheDevicesList() {
        assertEquals("Edge on Windows", deviceName("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Safari/537.36 Edg/140.0"))
        assertEquals("Firefox on Mac", deviceName("Mozilla/5.0 (Macintosh; Intel Mac OS X 14.5; rv:140.0) Gecko/20100101 Firefox/140.0"))
        assertEquals("Chrome on Linux", deviceName("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Safari/537.36"))
        assertEquals("Browser", deviceName("curl/8"))
    }
}

class CancellationTest {
    /** A server that never answers, like a request still in flight when its screen goes away. */
    private class Hanging : Transport {
        override suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult =
            kotlinx.coroutines.awaitCancellation()
    }

    @Test
    fun aCancelledLoadIsNotAnError() = runTest {
        val session = SessionModel(BatchWiseApi(Hanging()), "x")
        val job = launch { session.load() }
        runCurrent()
        job.cancel()
        job.join()
        assertEquals(Session.Loading, session.session, "leaving the screen mid-request must not show 'Can't reach the server'")
    }
}
