package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentSession
import io.github.wellnoted.batchwise.agent.ChatItem
import io.github.wellnoted.batchwise.agent.ChatProvider
import io.github.wellnoted.batchwise.agent.ModelInfo
import io.github.wellnoted.batchwise.agent.Part
import io.github.wellnoted.batchwise.agent.ProviderKind
import io.github.wellnoted.batchwise.agent.Reply
import io.github.wellnoted.batchwise.agent.Role
import io.github.wellnoted.batchwise.agent.Stop
import io.github.wellnoted.batchwise.agent.ToolSpec
import io.github.wellnoted.batchwise.agent.Turn
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A model that follows a script: each send returns the next reply and records what it was shown. */
private class ScriptedProvider(private val script: List<List<Part>>) : ChatProvider {
    override val kind = ProviderKind.CLAUDE
    val seen = mutableListOf<List<Turn>>()
    var toolNames: List<String> = emptyList()
    override fun send(model: String, system: String, history: List<Turn>, tools: List<ToolSpec>): Reply {
        seen += history.toList()
        toolNames = tools.map { it.name }
        val parts = script[seen.size - 1]
        return Reply(Turn(Role.ASSISTANT, parts), if (parts.any { it is Part.ToolCall }) Stop.TOOL_USE else Stop.END)
    }
    override fun models() = listOf(ModelInfo("test", "Test"))
}

private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

class AgentTest {
    @Test
    fun aPhotoBecomesARecipeAndALoggedMeal() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0))))
        val today = java.time.LocalDate.now().toString()
        val provider = ScriptedProvider(
            listOf(
                listOf(
                    Part.Text("That looks like chicken and rice."),
                    Part.ToolCall("t1", "search_foods", obj("""{"query":"chicken breast raw"}""")),
                    Part.ToolCall("t2", "search_recipes", obj("""{"query":"chicken rice"}""")),
                ),
                listOf(
                    Part.ToolCall(
                        "t3", "save_recipe",
                        obj(
                            """{"recipe":{"id":"photo-$today-chicken-rice","title":"Chicken and rice","servings":1,"tags":["from-photo"],
                            "ingredients":[{"name":"Chicken breast","foodId":"usda:1","quantity":150,"unit":"G","role":"PROTEIN"},
                                           {"name":"White rice, cooked","foodId":"usda:2","quantity":200,"unit":"G","role":"CARB"}],
                            "steps":[{"text":"Cook and plate."}]}}""",
                        ),
                    ),
                    Part.ToolCall(
                        "t4", "set_meal",
                        obj("""{"date":"$today","occasion":"lunch","people":["thomas"],"external_name":"Chicken and rice (from photo)","kcal":440,"protein_g":39,"carbs_g":57,"fat_g":5,"note":"recipe photo-$today-chicken-rice"}"""),
                    ),
                ),
                listOf(Part.Text("Logged lunch: about 440 kcal (P 39 g, C 57 g, F 5 g), and saved the recipe.")),
            ),
        )
        val session = AgentSession(store, catalog, Matching(store, catalog)) { _, _ -> Result.success(provider) }
        session.send("Log this as my lunch", listOf(Part.Image("aGVsbG8=")), listOf("thumb.jpg"))

        // The model saw the photo, then its own tool calls and every result in one user turn.
        assertTrue(provider.seen[0].single().parts.first() is Part.Image)
        val afterTools = provider.seen[1].last()
        assertEquals(Role.USER, afterTools.role)
        assertEquals(listOf("t1", "t2"), afterTools.parts.filterIsInstance<Part.ToolResult>().map { it.callId })
        assertTrue("Chicken" in afterTools.parts.filterIsInstance<Part.ToolResult>().first().content)
        assertTrue("set_meal" in provider.toolNames && "save_recipe" in provider.toolNames)

        // The data changed, as undoable edits.
        val recipe = store.recipe("photo-$today-chicken-rice")!!
        assertEquals(setOf("from-photo"), recipe.tags)
        val meal = store.planEntries(today, today).single()
        assertEquals("Chicken and rice (from photo)", (meal.source as MealSource.External).name)
        val actions = session.items.value.filterIsInstance<ChatItem.Action>()
        assertEquals(4, actions.size)
        val logged = actions.first { it.summary.startsWith("Set lunch") }
        store.undo(logged.undoId!!)
        assertTrue(store.planEntries(today, today).isEmpty())
        assertEquals("Logged lunch: about 440 kcal (P 39 g, C 57 g, F 5 g), and saved the recipe.", (session.items.value.last() as ChatItem.Assistant).text)
    }

    @Test
    fun badToolInputComesBackAsAnErrorTheModelCanFix() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val provider = ScriptedProvider(
            listOf(
                listOf(Part.ToolCall("t1", "save_recipe", obj("""{"recipe":{"id":"x","title":"X","servings":1,"ingredients":[{"name":"Mystery","foodId":"usda:999999"}]}}"""))),
                listOf(Part.Text("That food id doesn't exist; I'll search first.")),
            ),
        )
        val session = AgentSession(store, catalog, Matching(store, catalog)) { _, _ -> Result.success(provider) }
        session.send("Save it", emptyList(), emptyList())
        val result = provider.seen[1].last().parts.single() as Part.ToolResult
        assertTrue(result.isError)
        assertTrue("unknown foodId" in result.content, result.content)
        assertEquals(null, store.recipe("x"))
    }

    @Test
    fun thePhotoSentBecomesTheSavedRecipesPicture() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val dir = java.nio.file.Files.createTempDirectory("bw-chat").toFile()
        val thumb = java.io.File(dir, "thumb.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val images = java.io.File(dir, "images")
        val provider = ScriptedProvider(
            listOf(
                listOf(Part.ToolCall("t1", "save_recipe", obj("""{"recipe":{"id":"egg-toast","title":"Egg toast","servings":1,"ingredients":[],"steps":[{"text":"Toast the bread."}]}}"""))),
                listOf(Part.Text("Saved.")),
            ),
        )
        val session = AgentSession(store, catalog, Matching(store, catalog), imagesDir = images) { _, _ -> Result.success(provider) }
        session.send("Save this as a breakfast recipe", listOf(Part.Image("aGVsbG8=")), listOf(thumb.path))

        val path = store.imagePath("egg-toast")!!
        assertTrue(java.io.File(path).readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        assertTrue(session.items.value.any { it is ChatItem.Action && it.summary == "Used your photo for Egg toast" })

        // A recipe that already has a picture keeps it; the server's summaries name the saved id.
        assertTrue(io.github.wellnoted.batchwise.data.ChatPhotos.attach(store, images, listOf("egg-toast"), thumb).isEmpty())
        assertEquals("fried-egg-toast", ChatPhotos.savedIdFromSummary("Save recipe 'Fried Egg Toast' (fried-egg-toast)"))
    }
}
