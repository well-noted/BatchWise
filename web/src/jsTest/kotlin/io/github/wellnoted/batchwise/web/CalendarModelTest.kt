package io.github.wellnoted.batchwise.web

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalendarModelTest {
    private class Server : Transport {
        val calls = mutableListOf<Pair<String, String>>()
        var feeds = "[]"
        override suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult {
            calls += method to path
            return when ("$method $path") {
                "GET /api/calendar/feeds" -> HttpResult(200, feeds)
                "POST /api/calendar/feeds" -> {
                    assertEquals("1", headers[BatchWiseApi.CSRF_HEADER])
                    feeds = """[{"id":"f1","name":"Thomas's meals","personId":"thomas","createdAt":"2026-11-01T12:00:00Z","createdBy":"Laptop"}]"""
                    HttpResult(200, """{"id":"f1","name":"Thomas's meals","personId":"thomas","createdAt":"2026-11-01T12:00:00Z","createdBy":"Laptop","url":"https://surface-studio.tailfdd689.ts.net:8443/calendar/bwf_abc.ics"}""")
                }
                "DELETE /api/calendar/feeds/f1" -> { feeds = "[]"; HttpResult(200, """{"revoked":"f1"}""") }
                else -> HttpResult(404, """{"error":"no route"}""")
            }
        }
    }

    @Test
    fun downloadLinksCoverWholeWeeks() {
        assertEquals("/api/calendar.ics?from=2026-10-26&to=2026-11-01", CalendarModel.downloadUrl("2026-10-26", 1, null))
        assertEquals("/api/calendar.ics?from=2026-10-26&to=2026-11-22&person=thomas", CalendarModel.downloadUrl("2026-10-26", 4, "thomas"))
    }

    @Test
    fun aNewFeedShowsItsLinkOnceAndCanBeRevoked() = runTest {
        val server = Server()
        val model = CalendarModel(BatchWiseApi(server))
        model.load()
        assertTrue(model.feeds.isEmpty())

        model.create("  Thomas's meals ", "thomas")
        assertEquals("https://surface-studio.tailfdd689.ts.net:8443/calendar/bwf_abc.ics", model.created?.url)
        assertNull(model.feeds.single().url, "the list never carries the link")

        model.dismissCreated()
        assertNull(model.created)
        model.revoke("f1")
        assertTrue(model.feeds.isEmpty())
        assertNull(model.error)
    }

    @Test
    fun anEmptyNameBecomesMealPlan() = runTest {
        val server = Server()
        var sent: String? = null
        val api = BatchWiseApi { method, path, body, headers ->
            if (method == "POST") sent = body
            server.send(method, path, body, headers)
        }
        CalendarModel(api).create("   ", null)
        assertTrue(""""name":"Meal plan"""" in sent!!, sent)
    }
}
