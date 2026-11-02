package io.github.wellnoted.batchwise.web

import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.Schedule
import io.github.wellnoted.batchwise.core.people.Avatars
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsModelTest {
    private class Server : Transport {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val answers = mutableMapOf<String, MutableList<HttpResult>>()
        fun on(route: String, status: Int, body: String) { answers.getOrPut(route) { mutableListOf() } += HttpResult(status, body) }
        override suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult {
            calls += Triple(method, path, body)
            val list = answers.entries.filter { "$method $path".startsWith(it.key) }.maxByOrNull { it.key.length }?.value
                ?: return HttpResult(404, """{"error":"no route $method $path"}""")
            return if (list.size > 1) list.removeAt(0) else list.single()
        }

        /** The changes sent with the last `POST /api/changes`. */
        fun lastChanges(): Pair<String, List<Change>> {
            val body = Json.parseToJsonElement(calls.last { it.second == "/api/changes" }.third!!).jsonObject
            return body["summary"]!!.jsonPrimitive.content to WebJson.decodeFromJsonElement(ListSerializer(Change.serializer()), body["changes"]!!)
        }
    }

    private val household = Household(
        people = listOf(Person("thomas", "Thomas", kcalOverride = 2200.0)),
        routing = io.github.wellnoted.batchwise.core.shopping.RoutingRules("walmart", mapOf("gochujang" to "hmart")),
        schedules = mapOf("thomas" to Schedule()),
    )

    private fun server() = Server().apply {
        on("GET /api/household", 200, WebJson.encodeToString(Household.serializer(), household))
        on("POST /api/changes", 200, """{"status":"applied","changes":[]}""")
    }

    @Test
    fun aPersonSavesAsTheSameChangesThePhoneMakes() = runTest {
        val s = server()
        val model = SettingsModel(BatchWiseApi(s))
        model.load()
        val draft = PersonDraft(null, name = " Ada Lovelace ", kcal = "1900", templateId = "standard")
            .toggle(DietRule.PRESETS.first { it.id == "allergen_peanut" }, Severity.ALLERGY)
        assertTrue(draft.valid)
        assertTrue(model.savePerson(draft))
        val (summary, changes) = s.lastChanges()
        assertEquals("Add Ada Lovelace", summary)
        val person = assertIs<Change.UpsertPerson>(changes.single()).person
        assertEquals("ada-lovelace", person.id)
        assertEquals(1900.0, person.kcalOverride)
        assertEquals(listOf("allergen_peanut"), person.restrictions.map { it.rule.id })

        // Editing to another plan type also sets their schedule; an unchanged person sends nothing.
        val thomas = PersonDraft.of(household.person("thomas")!!, household)
        assertTrue(model.savePerson(thomas))
        assertEquals(1, s.calls.count { it.second == "/api/changes" }, "nothing changed, nothing sent")
        model.savePerson(thomas.copy(templateId = "two-meals"))
        assertIs<Change.SetSchedule>(s.lastChanges().second.single())
        assertFalse(PersonDraft(null, name = "x", kcal = "").valid)
    }

    @Test
    fun aPickedAvatarSavesOnThePerson() = runTest {
        val s = server()
        val model = SettingsModel(BatchWiseApi(s))
        model.load()
        // Someone new gets the first emoji nobody has, saved so every device shows it.
        val ada = PersonDraft(null, name = "Ada", kcal = "1900")
        val firstFree = Avatars.CHOICES.first { e -> household.people.none { Avatars.of(household, it.id) == e } }
        assertEquals(firstFree, ada.shownAvatar(household))
        model.savePerson(ada)
        assertEquals(firstFree, assertIs<Change.UpsertPerson>(s.lastChanges().second.single()).person.avatar)

        // An existing person shows their default until they pick, and only a pick is sent.
        val thomas = PersonDraft.of(household.person("thomas")!!, household)
        assertNull(thomas.avatar)
        assertEquals(Avatars.default(household, "thomas"), thomas.shownAvatar(household))
        model.savePerson(thomas.copy(avatar = "🦖"))
        val saved = assertIs<Change.UpsertPerson>(s.lastChanges().second.single()).person
        assertEquals("🦖", saved.avatar)
        assertEquals(household.person("thomas")!!.copy(avatar = "🦖"), saved)
        assertEquals("🦖", PersonDraft.of(saved, household).shownAvatar(household))
    }

    @Test
    fun householdSettingsStoresAndCategories() = runTest {
        val s = server().apply { on("POST /api/tools/set_time_zone", 200, """{"result":{"timeZone":"America/Phoenix"}}""") }
        val model = SettingsModel(BatchWiseApi(s))
        model.load()
        model.setAutoApprove(true)
        assertEquals(Change.SetAutoApprove(true), s.lastChanges().second.single())
        model.setDislikes("Mushroom, olives\n mushroom ")
        assertEquals(Change.SetDislikes(listOf("mushroom", "olives")), s.lastChanges().second.single())
        model.setTimeZone(" America/Phoenix ")
        assertEquals("""{"zone":"America/Phoenix"}""", s.calls.last { it.second == "/api/tools/set_time_zone" }.third)

        model.addStore("Walmart")
        val store = assertIs<Change.UpsertStore>(s.lastChanges().second.single()).store
        assertEquals("walmart-2", store.id, "the default household already has walmart")

        // Foods routed to a store that isn't in the list: it's offered back under the same id.
        assertEquals(listOf("hmart"), model.missingStores)
        model.restoreStore("hmart", " H Mart ")
        assertEquals(io.github.wellnoted.batchwise.core.shopping.Store("hmart", "H Mart"), assertIs<Change.UpsertStore>(s.lastChanges().second.single()).store)

        model.addCategory("Baking", "")
        val cat = assertIs<Change.UpsertStoreCategory>(s.lastChanges().second.single()).category
        assertEquals("cat-baking", cat.id)
        assertEquals("🛒", cat.emoji)

        val first = model.categories.first()
        assertTrue(model.moveCategory(first, 1))
        val order = assertIs<Change.SetStoreCategories>(s.lastChanges().second.single()).categories
        assertEquals(first.id, order[1].id)
        assertFalse(model.moveCategory(first, -1), "the first can't go up")
    }

    @Test
    fun devicesAndPairingAPhone() = runTest {
        val s = server().apply {
            on("GET /api/devices", 200, """[{"id":"t1","name":"Pixel","admin":true,"createdAt":"2026-10-01T00:00:00Z","scopes":{}},{"id":"t2","name":"Edge on Windows","admin":true,"createdAt":"2026-11-01T00:00:00Z","scopes":{},"browser":true}]""")
            on("POST /api/pairing", 200, """{"code":"c","uri":"batchwise://pair?x","serverUrl":"https://nas.ts.net:8443","expiresAt":"2026-11-01T01:00:00Z","qrSvg":"<svg/>","personId":"thomas"}""")
            on("PATCH /api/devices/t1", 200, "{}")
            on("DELETE /api/devices/t1", 200, """{"revoked":"t1"}""")
        }
        val model = SettingsModel(BatchWiseApi(s))
        model.loadDevices()
        assertTrue(model.devices!!.single { it.id == "t2" }.browser)
        model.pairPhone("thomas")
        assertEquals("/api/pairing?person=thomas", s.calls.last { it.first == "POST" }.second)
        assertEquals("<svg/>", model.pairing?.qrSvg)
        model.renameDevice(model.devices!!.first(), " Kitchen phone ")
        assertEquals("""{"name":"Kitchen phone"}""", s.calls.last { it.first == "PATCH" }.third)
        model.revokeDevice(model.devices!!.first())
        assertTrue(s.calls.any { it.first == "DELETE" && it.second == "/api/devices/t1" })
    }

    @Test
    fun mappingAFoodToAProduct() = runTest {
        val s = Server().apply {
            on("GET /api/foods/unmapped", 200, """[{"foodId":"rice","name":"Rice","storeId":"walmart","recipes":12,"plannedRecipes":2}]""")
            on("GET /api/products/search", 200, """[{"sku":"123","name":"Great Value Long Grain Rice, 5 lb","priceCents":448,"packageAmount":5.0,"packageUnit":"LB"}]""")
            on("POST /api/tools/map_product", 200, """{"result":{"status":"applied","changes":[]}}""")
        }
        val model = ProductsModel(BatchWiseApi(s))
        model.load()
        model.pick(model.unmapped!!.single())
        assertEquals("/api/products/search?q=Rice&store=walmart&limit=12", s.calls.last().second)
        assertTrue(model.map(model.results!!.single()))
        val sent = Json.parseToJsonElement(s.calls.last { it.second == "/api/tools/map_product" }.third!!).jsonObject
        assertEquals("rice", sent["food_id"]!!.jsonPrimitive.content)
        assertEquals("123", sent["product"]!!.jsonPrimitive.content)
        assertEquals("LB", sent["package_unit"]!!.jsonPrimitive.content)
        assertNull(model.food)
        assertEquals("$4.48", money(448))
    }

    @Test
    fun theAssistantRunsATurnAndChecksBackUntilItsDone() = runTest {
        val s = Server().apply {
            on("GET /api/assistant", 200, """{"agents":[{"id":"claude-code","name":"Claude Code"},{"id":"codex","name":"Codex"}]}""")
            on("POST /api/assistant/turns", 200, """{"turnId":"t1","status":"running"}""")
            on("GET /api/assistant/turns/t1", 200, """{"turnId":"t1","status":"running"}""")
            on("GET /api/assistant/turns/t1", 200, """{"turnId":"t1","status":"done","result":{"sessionId":"s1","text":"Planned 3 dinners.","actions":[{"summary":"Plan Chili","tool":"set_meal","isError":false}],"agent":"claude-code"}}""")
        }
        val model = AssistantModel(BatchWiseApi(s), today = { "2026-11-01" }, zone = { "America/Phoenix" }, pollMillis = 1)
        model.load()
        assertEquals("claude-code", model.agent)
        assertTrue(model.send("Plan dinners"))
        assertEquals(listOf(true, false), model.lines.map { it.fromYou })
        assertEquals("Claude Code", model.lines.last().agent)
        assertEquals("Plan Chili", model.lines.last().actions.single().summary)
        val first = Json.parseToJsonElement(s.calls.first { it.second == "/api/assistant/turns" }.third!!).jsonObject
        assertEquals("2026-11-01", first["today"]!!.jsonPrimitive.content)

        // Switching agents starts a new session that's sent the chat so far.
        model.agent = "codex"
        model.send("And lunches")
        val second = Json.parseToJsonElement(s.calls.last { it.second == "/api/assistant/turns" }.third!!).jsonObject
        assertNull(second["sessionId"])
        assertEquals(2, second["history"]!!.jsonArray.size)
    }

    @Test
    fun waterAndDrinksForADay() = runTest {
        val s = Server().apply {
            on("POST /api/tools/get_water", 200, """{"result":{"personId":"thomas","date":"2026-11-01","on":true,"totalMl":500,"goalMl":2500,"metric":"0.5 of 2.5 L","imperial":"17 of 85 fl oz","addsMl":[250,250],"glassMl":250,"bottleMl":750}}""")
            on("POST /api/tools/get_drinks", 200, """{"result":{"drinks":[{"id":"d1","date":"2026-11-01","name":"Beer","alcoholic":true,"kcalPerDrink":150,"people":["thomas"],"counts":{"thomas":1}}],"totals":[]}}""")
            on("POST /api/tools/", 200, """{"result":{"status":"applied","changes":[]}}""")
        }
        val model = WaterModel(BatchWiseApi(s))
        model.load("2026-11-01", listOf("thomas"))
        assertEquals(500, model.water["thomas"]!!.totalMl)
        model.addWater("thomas", "bottle")
        assertEquals("""{"person":"thomas","date":"2026-11-01","container":"bottle"}""", s.calls.last { it.second == "/api/tools/log_water" }.third)
        model.setCount(model.drinks!!.drinks.single(), "thomas", -1.0)
        assertEquals("""{"drink_id":"d1","person":"thomas","count":0.0}""".replace("0.0", "0"), s.calls.last { it.second == "/api/tools/set_drink_count" }.third)
    }
}
