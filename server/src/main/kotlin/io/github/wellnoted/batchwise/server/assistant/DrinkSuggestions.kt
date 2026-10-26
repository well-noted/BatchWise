package io.github.wellnoted.batchwise.server.assistant

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Drinks
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.server.BatchWiseService
import io.github.wellnoted.batchwise.server.SubmitResult
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** `POST /api/recipes/{id}/pairings/suggest`: drinks for one recipe, without a chat. */
@Serializable
data class PairingSuggestRequest(
    /** "claude-code" or "codex". */
    val agent: String = "claude-code",
    val model: String? = null,
    /** Who's eating, by person id. Their alcohol rules apply. Empty means every household member. */
    val people: List<String> = emptyList(),
    /** The phone's alcohol switch. Off, the default, suggests only drinks without alcohol. */
    val alcohol: Boolean = false,
    /** Add to the drinks already saved instead of replacing them. */
    val add: Boolean = false,
    /** What the person asked for, if anything, e.g. "a red wine" or "something with ginger". */
    val ask: String? = null,
)

@Serializable
data class PairingSuggestResponse(
    val recipeId: String,
    /** The recipe's drinks as saved now. */
    val pairings: List<DrinkPairing>,
    /** Null when the suggestion matched what was already saved. */
    val result: SubmitResult? = null,
    /** Suggestions left out because they had alcohol and alcohol isn't allowed here. */
    val withheld: Int = 0,
)

/**
 * Asks an agent once for drinks that go with a recipe and saves them on it,
 * where they stay until someone asks again. The agent gets everything it
 * needs in one message and answers with a short list; the server, not the
 * agent, decides what's saved: alcohol is left out unless the phone allows
 * it and nobody eating avoids it, and anything whose name or drink recipe
 * says alcohol is counted as alcohol whatever the agent labelled it.
 */
class DrinkSuggestions(private val assistant: AssistantService, private val service: BatchWiseService) {
    suspend fun suggest(principal: Principal, recipeId: String, req: PairingSuggestRequest): PairingSuggestResponse {
        val recipe = service.recipe(recipeId)
        val household = service.snapshot.data.household
        val eating = if (req.people.isEmpty()) household.people.filter { it.kind == PersonKind.MEMBER }
        else req.people.distinct().map { id -> household.person(id) ?: throw IllegalArgumentException("there's no person $id") }
        val alcohol = req.alcohol && eating.none { it.avoidsAlcohol }
        val ask = req.ask?.trim()?.take(MAX_ASK)?.ifEmpty { null }

        val catalog = service.catalog()
        val drinks = service.snapshot.library.recipes
            .filter { it.id != recipe.id && MealCategory.of(it.tags, it.title) == MealCategory.DRINK }
            .map { it to Drinks.isAlcoholic(it, catalog) }
            .filter { (_, hasAlcohol) -> alcohol || !hasAlcohol }
            .take(MAX_DRINK_RECIPES)
        val answer = assistant.ask(req.agent, req.model, message(recipe, eating, req.alcohol, alcohol, drinks, if (req.add) recipe.pairings else emptyList(), ask), PROMPT)

        val byId = drinks.associate { (r, hasAlcohol) -> r.id to hasAlcohol }
        val all = parse(answer).map { d ->
            val linked = d.recipeId?.takeIf { it in byId }
            d.copy(recipeId = linked, alcoholic = d.alcoholic || Drinks.looksAlcoholic(d.name) || byId[linked] == true)
        }
        val kept = if (alcohol) all else all.filterNot { it.alcoholic }
        if (kept.none { !it.alcoholic }) throw AssistantException("the suggestion had no drink without alcohol; try again")

        val result = service.setPairings(principal, recipe.id, kept, req.add)
        return PairingSuggestResponse(recipe.id, service.recipe(recipe.id).pairings, result, all.size - kept.size)
    }

    private fun message(
        recipe: Recipe,
        eating: List<Person>,
        phoneAllows: Boolean,
        alcohol: Boolean,
        drinks: List<Pair<Recipe, Boolean>>,
        saved: List<DrinkPairing>,
        ask: String?,
    ): String = buildString {
        appendLine("Recipe: ${recipe.title}")
        if (recipe.ingredients.isNotEmpty()) appendLine("Ingredients: " + recipe.ingredients.take(30).joinToString { it.name })
        recipe.intro?.takeIf { it.isNotBlank() }?.let { appendLine("About it: " + it.trim().take(400)) }
        appendLine(
            when {
                alcohol -> "Alcohol: allowed."
                !phoneAllows -> "Alcohol: not allowed. Suggest only drinks without alcohol."
                else -> "Alcohol: not allowed, because someone eating avoids it. Suggest only drinks without alcohol."
            },
        )
        if (eating.any { it.child }) appendLine("A child is eating.")
        if (drinks.isNotEmpty()) {
            appendLine("The household's drink recipes (id: title):")
            drinks.forEach { (r, hasAlcohol) -> appendLine("- ${r.id}: ${r.title}" + if (hasAlcohol) " (has alcohol)" else "") }
        }
        if (saved.isNotEmpty()) appendLine("Already saved, so suggest different ones: " + saved.joinToString { it.name })
        if (ask != null) appendLine("They asked for: $ask")
    }.trim()

    companion object {
        const val MAX_ASK = 300
        const val MAX_DRINK_RECIPES = 50
        const val MAX_PAIRINGS = 6

        val PROMPT = """
            You suggest drinks to go with one BatchWise recipe. Everything you need is in the message: don't use any tools and don't change anything.
            Answer with JSON only, nothing else: {"pairings":[{"name":"…","note":"…","alcoholic":false,"recipe_id":null}]}
            - Two to four drinks. name is short, like "Pinot Noir" or "Sparkling water with lime". note is one short line on why it goes with the dish.
            - alcoholic is true for anything with alcohol in it: wine, beer, cider, spirits, cocktails.
            - Always include at least one drink without alcohol. When alcohol isn't allowed, suggest only drinks without alcohol.
            - recipe_id is the id of one of the household's drink recipes from the message when that drink is one of them, otherwise null.
        """.trimIndent()

        private val json = Json { ignoreUnknownKeys = true }

        /** The drinks in an agent's answer: the JSON object in it, even with text or a code fence around it. */
        fun parse(answer: String): List<DrinkPairing> {
            val start = answer.indexOf('{')
            val end = answer.lastIndexOf('}')
            val unreadable = AssistantException("the assistant didn't answer with drinks; try again")
            if (start < 0 || end < start) throw unreadable
            val root = runCatching { json.parseToJsonElement(answer.substring(start, end + 1)).jsonObject }.getOrElse { throw unreadable }
            val list = root["pairings"] as? JsonArray ?: throw unreadable
            fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
            return list.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val name = o.text("name")?.take(80) ?: return@mapNotNull null
                DrinkPairing(name, o.text("note")?.take(200), (o["alcoholic"] as? JsonPrimitive)?.booleanOrNull ?: false, o.text("recipe_id") ?: o.text("recipeId"))
            }.let(Drinks::distinct).take(MAX_PAIRINGS).also { if (it.isEmpty()) throw unreadable }
        }
    }
}
