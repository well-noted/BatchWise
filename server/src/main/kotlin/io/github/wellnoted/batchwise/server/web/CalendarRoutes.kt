package io.github.wellnoted.batchwise.server.web

import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.server.BatchWiseService
import io.github.wellnoted.batchwise.server.CalendarFeed
import io.github.wellnoted.batchwise.server.Config
import io.github.wellnoted.batchwise.server.ForbiddenException
import io.github.wellnoted.batchwise.server.NotFoundException
import io.github.wellnoted.batchwise.server.auth.OAuthRules
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.planCalendar
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.Instant
import java.util.UUID

@Serializable
data class NewCalendarFeed(val name: String = "Meal plan", val personId: String? = null)

/** A feed as listed: never its secret. [url] is only set once, in the answer that made it. */
@Serializable
data class CalendarFeedView(val id: String, val name: String, val personId: String?, val createdAt: String, val createdBy: String, val url: String? = null)

/**
 * The meal plan for calendar apps. A household device can download a range as an
 * `.ics` file, or make a feed: a secret link (`/calendar/<secret>.ics`) that Outlook or
 * Apple Calendar polls. A calendar app can't sign in, so the link is the credential;
 * revoke it to cut it off. Like the web app it's for the tailnet and LAN: Funnel never
 * publishes `/calendar`.
 */
object CalendarRoutes {
    /** What a feed covers: two weeks back (for what was eaten) to six weeks ahead. */
    private const val FEED_BACK_DAYS = 14
    private const val FEED_AHEAD_DAYS = 42
    private const val MAX_DOWNLOAD_DAYS = 92
    private const val MAX_FEEDS = 50
    private val secretPath = Regex("^bwf_[A-Za-z0-9_-]{20,80}\\.ics$")

    fun install(app: Application, service: BatchWiseService, config: Config) {
        app.routing {
            get("/api/calendar.ics") {
                requireDevice(call.principal)
                val q = call.request.queryParameters
                val from = q["from"] ?: service.today()
                val to = q["to"] ?: IsoDates.plusDays(from, 6)
                require(IsoDates.daysBetween(from, to) in 0 until MAX_DOWNLOAD_DAYS) { "a download covers 1 to $MAX_DOWNLOAD_DAYS days" }
                val person = q["person"]?.takeIf { it.isNotBlank() }
                val who = person?.let { service.snapshot.data.household.person(it)?.name }
                val ics = service.planCalendar(from, to, person, "${config.serverName} meals" + (who?.let { ": $it" } ?: ""))
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, "batchwise-$from${person?.let { "-$it" } ?: ""}.ics").toString(),
                )
                call.respondIcs(ics)
            }

            get("/api/calendar/feeds") {
                requireDevice(call.principal)
                call.respondJson(HttpStatusCode.OK, service.store.calendarFeeds.map { it.view() }, ListSerializer(CalendarFeedView.serializer()))
            }

            post("/api/calendar/feeds") {
                val p = call.principal
                requireDevice(p)
                val req = call.receiveJsonOrEmpty(NewCalendarFeed.serializer())
                req.personId?.let { service.snapshot.data.household.person(it) ?: throw IllegalArgumentException("no household member '$it'") }
                val secret = OAuthRules.secret("bwf_")
                val feed = CalendarFeed(
                    UUID.randomUUID().toString().take(8), req.name.filter { !it.isISOControl() }.trim().take(60).ifEmpty { "Meal plan" },
                    Tokens.hash(secret), req.personId, Instant.now().toString(), p.name,
                )
                service.store.updateCalendarFeeds { feeds ->
                    require(feeds.size < MAX_FEEDS) { "at most $MAX_FEEDS calendar feeds; revoke some first" }
                    (feeds + feed) to Unit
                }
                call.respondJson(HttpStatusCode.OK, feed.view().copy(url = "${call.baseUrl(config)}/calendar/$secret.ics"))
            }

            delete("/api/calendar/feeds/{id}") {
                requireDevice(call.principal)
                val id = call.parameters["id"]!!
                val removed = service.store.updateCalendarFeeds { feeds -> feeds.filterNot { it.id == id } to feeds.any { it.id == id } }
                if (!removed) throw NotFoundException("calendar feed")
                call.respondText("""{"revoked":"$id"}""", ContentType.Application.Json)
            }

            // The subscribed link. Public: the secret in the path is the credential, as calendar apps can't sign in.
            get("/calendar/{file}") {
                val file = call.parameters["file"]!!
                val secret = file.takeIf { secretPath.matches(it) }?.removeSuffix(".ics")
                val feed = secret?.let { s -> service.store.calendarFeeds.firstOrNull { Tokens.matches(s, it.hash) } }
                    ?: return@get call.respondText("no such calendar", status = HttpStatusCode.NotFound)
                val today = service.today()
                val who = feed.personId?.let { service.snapshot.data.household.person(it)?.name }
                val ics = service.planCalendar(
                    IsoDates.plusDays(today, -FEED_BACK_DAYS), IsoDates.plusDays(today, FEED_AHEAD_DAYS),
                    feed.personId?.takeIf { who != null }, "${config.serverName}: ${feed.name}",
                )
                call.response.header(HttpHeaders.CacheControl, "private, max-age=900")
                call.respondIcs(ics)
            }
        }
    }

    private fun CalendarFeed.view() = CalendarFeedView(id, name, personId, createdAt, createdBy)

    private suspend fun ApplicationCall.respondIcs(ics: String) {
        response.header("X-Content-Type-Options", "nosniff")
        respondText(ics, ContentType("text", "calendar").withCharset(Charsets.UTF_8))
    }

    private fun requireDevice(p: Principal) {
        if (!p.admin) throw ForbiddenException("calendar export is for household devices")
    }

    /** The address this request came to, so the feed link works from the same place the browser does. */
    private fun ApplicationCall.baseUrl(config: Config): String {
        val host = request.header(HttpHeaders.Host)?.trim()?.takeIf { it.isNotEmpty() } ?: return config.publicUrl ?: "http://localhost:${config.port}"
        return (if (WebRoutes.isHttps(this, config)) "https" else "http") + "://" + host
    }
}
