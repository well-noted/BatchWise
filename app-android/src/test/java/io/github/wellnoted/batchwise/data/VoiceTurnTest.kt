package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentSession
import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.agent.ChatItem
import io.github.wellnoted.batchwise.agent.ChatProvider
import io.github.wellnoted.batchwise.agent.ModelInfo
import io.github.wellnoted.batchwise.agent.OnScreen
import io.github.wellnoted.batchwise.agent.OnScreenNotes
import io.github.wellnoted.batchwise.agent.Part
import io.github.wellnoted.batchwise.agent.ProviderKind
import io.github.wellnoted.batchwise.agent.Reply
import io.github.wellnoted.batchwise.agent.Role
import io.github.wellnoted.batchwise.agent.Stop
import io.github.wellnoted.batchwise.agent.ToolSpec
import io.github.wellnoted.batchwise.agent.Turn
import io.github.wellnoted.batchwise.ui.PrepSwaps
import io.github.wellnoted.batchwise.ui.SpeechInput
import io.github.wellnoted.batchwise.ui.speechProblem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A model that follows a script and records what it was shown, system prompt included. */
private class Scripted(private val script: List<List<Part>>) : ChatProvider {
    override val kind = ProviderKind.CLAUDE
    val seen = mutableListOf<List<Turn>>()
    var system = ""
    override fun send(model: String, system: String, history: List<Turn>, tools: List<ToolSpec>): Reply {
        this.system = system
        seen += history.toList()
        val parts = script[seen.size - 1]
        return Reply(Turn(Role.ASSISTANT, parts), if (parts.any { it is Part.ToolCall }) Stop.TOOL_USE else Stop.END)
    }
    override fun models() = listOf(ModelInfo("test", "Test"))
}

private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

class VoiceTurnTest {
    private val stirFry = OnScreen.Recipe("chicken-rice", "Chicken and rice", date = "2026-10-27", occasionId = "dinner", entryId = "e1")

    @Test
    fun theRecipePreambleNamesWhatsOnScreenAndHowToSwap() {
        val p = OnScreenNotes.preamble(stirFry)
        assertTrue("Recipe: Chicken and rice (id chicken-rice)" in p, p)
        assertTrue("\"This recipe\" means this one" in p)
        assertTrue("Opened from dinner on 2026-10-27 (planned meal e1)" in p)
        assertTrue("variant_of" in p && "search_foods" in p, "the substitution guidance rides along for the computer's agents")
        assertFalse("prep session" in p.lowercase(), "no prep-session advice on a recipe")
        assertTrue(p.endsWith("[What they said:]"))
        // Opened from the library: no meal line.
        assertFalse("Opened from" in OnScreenNotes.preamble(OnScreen.Recipe("x", "X")))
        assertEquals("use quinoa", OnScreenNotes.withPreamble(null, "use quinoa"))
    }

    @Test
    fun thePrepPreambleListsTheSessionsMealsAndTheCardSpokenOn() {
        val on = OnScreen.PrepSession(
            "2026-10-26", "2026-10-30",
            listOf(
                OnScreen.SessionRecipe("chicken-rice", "Chicken and rice", listOf(OnScreen.SessionMeal("e1", "2026-10-27", "dinner", listOf("thomas", "ande")))),
                OnScreen.SessionRecipe("bean-chili", "Bean chili", emptyList()),
            ),
            focusId = "chicken-rice",
        )
        val p = OnScreenNotes.preamble(on)
        assertTrue("cooking the meals planned 2026-10-26 to 2026-10-30" in p, p)
        assertTrue("Chicken and rice (id chicken-rice): dinner 2026-10-27 for thomas, ande (entry e1)" in p, p)
        assertTrue("Bean chili (id bean-chili)" in p)
        assertTrue("pressed the mic on Chicken and rice" in p)
        assertTrue("set_meal" in p && "this cook" in p, "out of something in a session means this cook")
        assertEquals("Prep session · Chicken and rice", on.label)
        assertEquals("Prep session", on.copy(focusId = null).label)
    }

    @Test
    fun aSpokenSwapSavesAVersionWithTheScreenAsContext() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val made = AgentTools(store, catalog, Matching(store, catalog)).execute(
            "save_recipe",
            obj(
                """{"recipe":{"id":"chicken-rice","title":"Chicken and rice","servings":2,
                "ingredients":[{"name":"Chicken breast","foodId":"usda:1","quantity":300,"unit":"G","role":"PROTEIN"},
                               {"name":"White rice, cooked","foodId":"usda:2","quantity":400,"unit":"G","role":"CARB"}],
                "steps":[{"text":"Cook the rice."},{"text":"Sear the chicken."}]}}""",
            ),
        )
        assertFalse(made.isError, made.result.toString())
        val provider = Scripted(
            listOf(
                listOf(
                    Part.ToolCall("t1", "get_recipe", obj("""{"recipe_id":"chicken-rice"}""")),
                    Part.ToolCall("t2", "search_foods", obj("""{"query":"black beans"}""")),
                ),
                listOf(
                    Part.ToolCall(
                        "t3", "save_recipe",
                        obj(
                            """{"recipe":{"id":"chicken-rice-black-bean","title":"Chicken and black beans","servings":2,
                            "ingredients":[{"name":"Chicken breast","foodId":"usda:1","quantity":300,"unit":"G","role":"PROTEIN"},
                                           {"name":"Black beans","foodId":"usda:8","quantity":400,"unit":"G","role":"CARB"}],
                            "steps":[{"text":"Warm the beans."},{"text":"Sear the chicken."}]},
                            "variant_of":"chicken-rice","variant_label":"Black bean"}""",
                        ),
                    ),
                ),
                listOf(Part.Text("Saved 'Black bean' as a version of Chicken and rice.")),
            ),
        )
        val session = AgentSession(store, catalog, Matching(store, catalog)) { _, _ -> Result.success(provider) }
        session.settings.setModel(ProviderKind.CLAUDE, "test")
        session.clear()
        val saved = session.send("I'm out of rice, use black beans", emptyList(), emptyList(), stirFry)

        // The model got the screen as a note ahead of the words, and the swap guidance in its instructions.
        val first = (provider.seen[0].single().parts.single() as Part.Text).text
        assertTrue(first.startsWith("[The person spoke this"), first)
        assertTrue(first.endsWith("[What they said:]\nI'm out of rice, use black beans"), first)
        assertTrue("Make a version, not an edit" in provider.system)

        // A version of the dish, returned so the screen can switch to it; the original is untouched.
        assertEquals(listOf("chicken-rice-black-bean"), saved)
        val v = store.recipe("chicken-rice-black-bean")!!
        assertEquals("chicken-rice", v.parentId)
        assertEquals(setOf("chicken-rice", "chicken-rice-black-bean"), store.recipeIndex().groupOf(v.id)!!.members.map { it.id }.toSet())
        assertEquals("White rice, cooked", store.recipe("chicken-rice")!!.ingredients[1].name)

        // The chat shows what was said and where, not the note.
        val said = session.items.value.first() as ChatItem.User
        assertEquals("I'm out of rice, use black beans", said.text)
        assertEquals("Chicken and rice", said.about)

        // The save can be undone from the sheet.
        val action = session.items.value.filterIsInstance<ChatItem.Action>().single { it.undoId != null }
        store.undo(action.undoId!!)
        assertNull(store.recipe("chicken-rice-black-bean"))
    }

    @Test
    fun versionsSavedDuringAPrepSessionJoinIt() {
        val dish = mapOf("chicken-rice-quinoa" to listOf("chicken-rice", "chicken-rice-quinoa"), "new-soup" to listOf("new-soup"))
        assertEquals(
            listOf("chicken-rice-quinoa"),
            PrepSwaps.joining(listOf("chicken-rice-quinoa", "new-soup", "chicken-rice"), listOf("chicken-rice", "bean-chili")) { dish[it].orEmpty() },
        )
    }

    @Test
    fun speechErrorsAreSaidPlainly() {
        assertEquals(SpeechInput.NOTHING_HEARD, speechProblem(android.speech.SpeechRecognizer.ERROR_NO_MATCH))
        assertEquals(SpeechInput.NOTHING_HEARD, speechProblem(android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertEquals(SpeechInput.NO_PERMISSION, speechProblem(android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertTrue("connection" in speechProblem(android.speech.SpeechRecognizer.ERROR_NETWORK))
        assertTrue("error 99" in speechProblem(99))
    }
}
