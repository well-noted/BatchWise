package io.github.wellnoted.batchwise.server.assistant

import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.matching.RecipeMatching
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Drinks
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.RecipeSource
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.BatchWiseService
import io.github.wellnoted.batchwise.server.SubmitResult
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import java.util.UUID

/** `POST /api/recipes/{id}/pairings/suggest`: drinks with alcohol for one recipe, without a chat. */
@Serializable
data class PairingSuggestRequest(
    /** "claude-code" or "codex". */
    val agent: String = "claude-code",
    val model: String? = null,
    /** Who's eating, by person id. Empty means every household member. At least one must be able to have alcohol. */
    val people: List<String> = emptyList(),
    /** The phone's alcohol switch. Pairings are drinks with alcohol, so with it off nothing is suggested. */
    val alcohol: Boolean = false,
    /** Add to the drinks already saved instead of replacing them. */
    val add: Boolean = false,
    /** What the person asked for, if anything, e.g. "a red wine" or "something with gin". */
    val ask: String? = null,
)

@Serializable
data class PairingSuggestResponse(
    val recipeId: String,
    /** The recipe's drinks as saved now. */
    val pairings: List<DrinkPairing>,
    /** Null when the suggestion matched what was already saved. */
    val result: SubmitResult? = null,
    /** Suggestions left out because they had no alcohol in them: pairings are for drinks with alcohol. */
    val withheld: Int = 0,
    /** Drink recipes made for mixed drinks the household didn't have, saved in the drink category. */
    val newRecipes: List<String> = emptyList(),
)

/**
 * Asks an agent once for drinks with alcohol that go with a recipe (wine,
 * beer, cider, spirits, cocktails; not tea, coffee or soft drinks) and
 * saves them on it, where they stay until someone asks again.
 *
 * Each drink comes with its calories and its alcohol (serving size and abv).
 * A mixed drink is tied to a drink recipe: one the household has, when the
 * agent finds it close enough, or one the agent writes, which is saved in the
 * drink category with its ingredients linked to foods, so it counts its own
 * nutrition and draws on the inventory.
 *
 * The server, not the agent, decides what's saved: nothing at all unless the
 * phone allows alcohol and someone eating can have it, and only drinks that
 * really have alcohol in them (by label, abv, name or recipe).
 */
class DrinkSuggestions(private val assistant: AssistantService, private val service: BatchWiseService) {
    suspend fun suggest(principal: Principal, recipeId: String, req: PairingSuggestRequest): PairingSuggestResponse {
        val recipe = service.recipe(recipeId)
        val household = service.snapshot.data.household
        val eating = if (req.people.isEmpty()) io.github.wellnoted.batchwise.core.household.Trips.homeMembers(household)
        else req.people.distinct().map { id -> household.person(id) ?: throw IllegalArgumentException("there's no person $id") }
        require(req.alcohol) { "Drink pairings are drinks with alcohol, and alcohol is switched off on this phone" }
        val drinking = eating.filterNot { it.avoidsAlcohol }
        require(drinking.isNotEmpty()) { "Drink pairings are drinks with alcohol, and nobody eating has alcohol" }
        val ask = req.ask?.trim()?.take(MAX_ASK)?.ifEmpty { null }

        val catalog = service.catalog()
        val drinkRecipes = service.snapshot.library.recipes
            .filter { it.id != recipe.id && MealCategory.of(it.tags, it.title) == MealCategory.DRINK && Drinks.isAlcoholic(it, catalog) }
            .take(MAX_DRINK_RECIPES)
        val saved = if (req.add) recipe.pairings else emptyList()
        val answer = assistant.ask(req.agent, req.model, message(recipe, drinking, drinkRecipes, saved, ask), PROMPT)

        val byId = drinkRecipes.associateBy { it.id }
        val byTitle = drinkRecipes.associateBy { key(it.title) }
        val matcher = service.matcher()
        val made = mutableListOf<Recipe>()
        val all = parse(answer).map { s ->
            // A drink recipe the household has: the one named, or one with the same title as the recipe written.
            val existing = s.pairing.recipeId?.let(byId::get) ?: s.recipe?.let { byTitle[key(it.title)] } ?: byTitle[key(s.pairing.name)]
            val linked = existing ?: s.recipe?.let { RecipeMatching.apply(it, matcher, catalog).recipe }
            s.pairing.copy(recipeId = linked?.id) to linked?.takeIf { existing == null }
        }
        val kept = all.filter { (d, new) -> Drinks.hasAlcohol(d, new ?: d.recipeId?.let(byId::get), catalog) }
        if (kept.isEmpty()) throw AssistantException("the suggestion had no drinks with alcohol; try again")
        made += kept.mapNotNull { it.second }

        val result = service.setPairings(principal, recipe.id, kept.map { it.first }, req.add, made)
        return PairingSuggestResponse(recipe.id, service.recipe(recipe.id).pairings, result, all.size - kept.size, made.map { it.id })
    }

    private fun message(recipe: Recipe, drinking: List<Person>, drinkRecipes: List<Recipe>, saved: List<DrinkPairing>, ask: String?): String = buildString {
        appendLine("Recipe: ${recipe.title}")
        if (recipe.ingredients.isNotEmpty()) appendLine("Ingredients: " + recipe.ingredients.take(30).joinToString { it.name })
        recipe.intro?.takeIf { it.isNotBlank() }?.let { appendLine("About it: " + it.trim().take(400)) }
        appendLine("Drinks for ${drinking.size} adult${if (drinking.size == 1) "" else "s"}.")
        if (drinkRecipes.isNotEmpty()) {
            appendLine("The household's drink recipes (id: title):")
            drinkRecipes.forEach { appendLine("- ${it.id}: ${it.title}") }
        } else appendLine("The household has no drink recipes yet.")
        if (saved.isNotEmpty()) appendLine("Already saved, so suggest different ones: " + saved.joinToString { it.name })
        if (ask != null) appendLine("They asked for: $ask")
    }.trim()

    /** One drink from the answer, with the recipe written for it when it's a mixed drink the household lacks. */
    class Suggested(val pairing: DrinkPairing, val recipe: Recipe? = null)

    companion object {
        const val MAX_ASK = 300
        const val MAX_DRINK_RECIPES = 50
        const val MAX_PAIRINGS = 6
        const val MAX_INGREDIENTS = 20

        val PROMPT = """
            You suggest drinks with alcohol to go with one BatchWise recipe: wine, beer, cider, spirits or cocktails. Never tea, coffee, juice or soft drinks.
            Everything you need is in the message: don't use any tools and don't change anything.
            Answer with JSON only, nothing else:
            {"pairings":[{"name":"Pinot Noir","note":"…","serving_ml":150,"abv":13,"kcal":125,"recipe_id":null,"recipe":null}]}
            - Two to four drinks. name is short, like "Pinot Noir" or "Bloody Mary". note is one short line on why it goes with the dish.
            - serving_ml is one drink as poured, abv its alcohol by volume in percent, kcal the calories in one drink. Give your best estimate of each.
            - Wine, beer, cider and spirits served neat have no recipe: recipe_id and recipe are null.
            - A mixed drink: when one of the household's drink recipes in the message is the same drink or close to it, give its id as recipe_id.
              Otherwise give a recipe for one drink as recipe: {"title":"…","servings":1,"ingredients":[{"name":"vodka","quantity":45,"unit":"ML"}],"steps":["Shake with ice","Strain into a glass"]}.
              Units are ML, FL_OZ, G, TSP, TBSP, CUP, ITEM, SLICE or PINCH. Name ingredients plainly ("vodka", "tomato juice", "bacon"). Steps say what to do, never how much.
        """.trimIndent()

        private val json = Json { ignoreUnknownKeys = true }

        private fun key(title: String) = IngredientMatcher.normalizeName(title)

        /** The drinks in an agent's answer: the JSON object in it, even with text or a code fence around it. */
        fun parse(answer: String): List<Suggested> {
            val start = answer.indexOf('{')
            val end = answer.lastIndexOf('}')
            val unreadable = AssistantException("the assistant didn't answer with drinks; try again")
            if (start < 0 || end < start) throw unreadable
            val root = runCatching { json.parseToJsonElement(answer.substring(start, end + 1)).jsonObject }.getOrElse { throw unreadable }
            val list = root["pairings"] as? JsonArray ?: throw unreadable
            val seen = mutableSetOf<String>()
            return list.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val name = o.text("name")?.take(80) ?: return@mapNotNull null
                if (!seen.add(name.lowercase())) return@mapNotNull null
                val pairing = DrinkPairing(
                    name, o.text("note")?.take(200), alcoholic = false, recipeId = o.text("recipe_id") ?: o.text("recipeId"),
                    // An estimate out of range is dropped rather than refusing the drink.
                    servingMl = o.number("serving_ml")?.takeIf { it > 0 && it <= 2000 },
                    abv = o.number("abv")?.takeIf { it >= 0 && it <= 100 },
                    kcal = o.number("kcal")?.takeIf { it >= 0 && it <= 3000 },
                )
                Suggested(pairing, (o["recipe"] as? JsonObject)?.let { drinkRecipe(it, name) })
            }.take(MAX_PAIRINGS).also { if (it.isEmpty()) throw unreadable }
        }

        /** A drink recipe from the agent's answer, in the drink category, or null when it has no usable ingredients. */
        private fun drinkRecipe(o: JsonObject, name: String): Recipe? {
            val title = o.text("title")?.take(80) ?: name
            val ingredients = (o["ingredients"] as? JsonArray).orEmpty().mapNotNull { el ->
                val i = el as? JsonObject ?: return@mapNotNull null
                val n = i.text("name")?.take(80) ?: return@mapNotNull null
                val unit = MeasureUnit.parse(i.text("unit"))
                val quantity = i.number("quantity")?.takeIf { it > 0 && it <= 5000 }
                RecipeIngredient(n, quantity = quantity?.takeIf { unit != null }, unit = unit?.takeIf { quantity != null })
            }.take(MAX_INGREDIENTS)
            if (ingredients.isEmpty()) return null
            val steps = (o["steps"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }?.take(300) }.take(12)
            val slug = key(title).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40)
            return Recipe(
                id = "drink-$slug-" + UUID.randomUUID().toString().take(6), title = title,
                servings = o.number("servings")?.takeIf { it > 0 && it <= 50 } ?: 1.0,
                ingredients = ingredients, steps = steps.map { Step(it) },
                tags = setOf(MealCategory.DRINK.tag), source = RecipeSource("agent"), prep = PrepStyle.FRESH,
            )
        }

        private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
        private fun JsonObject.number(k: String) = (this[k] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
    }
}
