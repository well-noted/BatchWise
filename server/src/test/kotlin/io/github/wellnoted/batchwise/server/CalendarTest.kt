package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.bearerAuth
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
import java.nio.file.Files
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CalendarTest {
    private val phone = "bw_phone_token"
    private val agent = "bw_agent_token"

    @Test
    fun occasionsGetUsualTimesAndSnacksFallBetween() {
        val t = PlanCalendar.times(listOf(
            OccasionView("breakfast", "Breakfast"), OccasionView("lunch", "Lunch"), OccasionView("snack", "Snack"),
            OccasionView("dinner", "Dinner"), OccasionView("snack2", "Evening snack"),
        ))
        assertEquals(LocalTime.of(8, 0), t["breakfast"])
        assertEquals(LocalTime.of(12, 30), t["lunch"])
        assertEquals(LocalTime.of(18, 30), t["dinner"])
        assertTrue(t["snack"]!! > LocalTime.of(13, 0) && t["snack"]!! < LocalTime.of(18, 30), "an afternoon snack: ${t["snack"]}")
        assertTrue(t["snack2"]!! > LocalTime.of(19, 0), "after dinner: ${t["snack2"]}")
    }

    @Test
    fun textIsEscapedAndLongLinesFolded() {
        assertEquals("a\\, b\\; c\\nd\\\\e", PlanCalendar.text("a, b; c\nd\\e"))
        val long = "SUMMARY:" + "Lentil & Sweet Potato Stew 🍲 ".repeat(6)
        val folded = PlanCalendar.fold(long)
        folded.split("\r\n").forEach { assertTrue(it.toByteArray(Charsets.UTF_8).size <= 75, "'$it' is over 75 octets") }
        assertEquals(long, folded.replace("\r\n ", ""), "unfolding gives the line back, emoji intact")
    }

    private fun withServer(block: suspend io.ktor.server.testing.ApplicationTestBuilder.(String) -> Unit) {
        val dir = Files.createTempDirectory("bw-cal")
        val store = FileStore(dir)
        val service = BatchWiseService(store)
        val today = service.today()
        runBlocking {
            service.submit(Principal.admin("setup", "setup"), "seed", listOf(
                Change.UpsertFood(Food("chicken", "Chicken breast", Nutrients(kcal = 120.0, proteinG = 22.5, fatG = 2.6))),
                Change.UpsertFood(Food("rice", "Rice, cooked", Nutrients(kcal = 130.0, proteinG = 2.7, fatG = 0.3, carbsTotalG = 28.2))),
                Change.UpsertRecipe(Recipe("bowl", "Chicken, Rice; Bowl", 4.0, listOf(
                    RecipeIngredient("Chicken breast", "chicken", 600.0, MeasureUnit.G, role = Role.PROTEIN),
                    RecipeIngredient("Rice", "rice", 800.0, MeasureUnit.G, role = Role.CARB),
                ))),
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1800.0)),
                Change.UpsertPlanEntry(PlanEntry("d1", today, "dinner", MealSource.FromRecipe("bowl"), listOf(Attendee("thomas"), Attendee("ande")))),
                Change.UpsertPlanEntry(PlanEntry("l1", today, "lunch", MealSource.External("Burrito place"), listOf(Attendee("ande")))),
            ))
            store.updateTokens {
                it + TokenRecord("ph", "phone", Tokens.hash(phone), Tokens.parseScopes(listOf("all=direct")), admin = true, createdAt = "t") +
                    TokenRecord("ag", "claude", Tokens.hash(agent), Tokens.DEFAULT_AGENT_SCOPES, createdAt = "t")
            }
        }
        testApplication {
            application { batchWiseModule(service, Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString())), PageFetcher()) }
            block(today)
        }
    }

    @Test
    fun aRangeDownloadsAsAnIcsFile() = withServer { today ->
        val r = client.get("/api/calendar.ics?from=$today") { bearerAuth(phone) }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertTrue(r.headers[HttpHeaders.ContentType]!!.startsWith("text/calendar"))
        assertTrue(r.headers[HttpHeaders.ContentDisposition]!!.contains("batchwise-$today.ics"))
        val ics = r.bodyAsText()
        assertTrue(ics.startsWith("BEGIN:VCALENDAR\r\n") && ics.trimEnd().endsWith("END:VCALENDAR"))
        assertEquals(2, Regex("BEGIN:VEVENT").findAll(ics).count())
        val unfolded = ics.replace("\r\n ", "")
        assertTrue("SUMMARY:Dinner: Chicken\\, Rice\\; Bowl" in unfolded, unfolded)
        assertTrue("SUMMARY:Lunch: Burrito place" in unfolded)
        assertTrue(Regex("UID:d1@batchwise").containsMatchIn(unfolded))
        assertTrue(Regex("DESCRIPTION:Thomas · \\d+ kcal\\\\nAnde · \\d+ kcal").containsMatchIn(unfolded), unfolded)

        // One person's calendar: only their meals, with their portion's lines.
        val mine = client.get("/api/calendar.ics?from=$today&person=thomas") { bearerAuth(phone) }.bodyAsText().replace("\r\n ", "")
        assertEquals(1, Regex("BEGIN:VEVENT").findAll(mine).count())
        assertTrue("Chicken breast" in mine, "Thomas's feed lists his portion")

        assertEquals(HttpStatusCode.Forbidden, client.get("/api/calendar.ics") { bearerAuth(agent) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/calendar.ics").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/calendar.ics?from=2026-01-01&to=2026-12-31") { bearerAuth(phone) }.status)
    }

    @Test
    fun aFeedIsASecretLinkThatCanBeRevoked() = withServer { _ ->
        val c = createClient { defaultRequest { header(HttpHeaders.Host, "surface-studio.tailfdd689.ts.net:8443") } }
        val made = Json.parseToJsonElement(c.post("/api/calendar/feeds") { bearerAuth(phone); setBody("""{"name":"Thomas's meals","personId":"thomas"}""") }.bodyAsText()).jsonObject
        val url = made["url"]!!.jsonPrimitive.content
        assertTrue(url.startsWith("http://surface-studio.tailfdd689.ts.net:8443/calendar/bwf_"), url)
        val path = url.substringAfter("8443")

        // A calendar app has no token; the link is enough.
        val feed = c.get(path)
        assertEquals(HttpStatusCode.OK, feed.status)
        val ics = feed.bodyAsText().replace("\r\n ", "")
        assertTrue("X-WR-CALNAME:BatchWise: Thomas's meals" in ics, ics)
        assertEquals(1, Regex("BEGIN:VEVENT").findAll(ics).count(), "only Thomas's meals")

        // Listing never shows the secret.
        val listed = c.get("/api/calendar/feeds") { bearerAuth(phone) }.bodyAsText()
        assertFalse(path.substringAfter("/calendar/").removeSuffix(".ics") in listed)
        assertEquals("Thomas's meals", Json.parseToJsonElement(listed).jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content)

        assertEquals(HttpStatusCode.NotFound, c.get("/calendar/bwf_${"x".repeat(43)}.ics").status)
        assertEquals(HttpStatusCode.NotFound, c.get("/calendar/../tokens.json").status)
        assertEquals(HttpStatusCode.Forbidden, c.post("/api/calendar/feeds") { bearerAuth(agent); setBody("{}") }.status)

        val id = made["id"]!!.jsonPrimitive.content
        assertEquals(HttpStatusCode.OK, c.delete("/api/calendar/feeds/$id") { bearerAuth(phone) }.status)
        assertEquals(HttpStatusCode.NotFound, c.get(path).status, "a revoked link stops working")
    }
}
