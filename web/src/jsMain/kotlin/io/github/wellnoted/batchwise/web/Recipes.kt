package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.recipe.Recipe
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// ---- What the server sends ----

/** A food a recipe line can be linked to (search_foods, list_pending_matches). */
@Serializable
data class FoodChoice(val foodId: String, val name: String, val kcalPer100g: Double? = null, val proteinPer100g: Double? = null, val category: String? = null)

/** An ingredient name the matcher couldn't decide on, with its best candidates. */
@Serializable
data class PendingName(val kind: String = "recipe", val name: String, val recipeLines: Int = 0, val inventoryItems: Int = 0, val candidates: List<FoodChoice> = emptyList())

@Serializable
data class PendingNames(val total: Int, val names: List<PendingName>)

@Serializable
data class ReviewItem(val name: String, val occurrences: Int, val candidates: List<FoodChoice> = emptyList())

@Serializable
data class MatchReport(val recipesChecked: Int, val recipesChanged: Int, val linesMatched: Int, val needsReview: List<ReviewItem> = emptyList(), val unitProblems: List<String> = emptyList(), val status: String)

/** A recipe as `get_recipe` gives it: the recipe itself, how it's prepped, its photo and each person's portion. */
data class RecipeDetail(val recipe: Recipe, val prep: String, val prepGuess: String?, val image: String?, val portions: List<PortionView>, val problems: String?)

/** The categories recipes are filed under, as the phone names them. */
enum class Category(val key: String, val label: String) { BREAKFAST("breakfast", "Breakfast"), MAIN("main", "Lunch/Dinner"), SNACK("snack", "Snack"), DRINK("drink", "Drinks") }

private fun JsonObjectBuilderStrings(values: List<String>) = JsonArray(values.map { JsonPrimitive(it) })

/** Runs a tool and maps refusals to [onError]; rethrows a lost session so the app can sign out. */
private suspend fun <T> guarded(onError: (String?) -> Unit, block: suspend () -> T): T? = try {
    block().also { onError(null) }
} catch (e: ApiException) {
    if (e.status == 401) throw e
    onError(e.message)
    null
} catch (e: CancellationException) {
    throw e
}

// ---- The list ----

/** Browsing and searching the library, a page at a time (there are thousands of dishes). */
class RecipeListModel(private val api: BatchWiseApi) {
    var query by mutableStateOf("")
    var category: Category? by mutableStateOf(null)
    var results: List<DishSummary> by mutableStateOf(emptyList())
        private set
    var hasMore by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var error: String? by mutableStateOf(null)
        private set

    private var loaded = 0

    suspend fun search() {
        loaded = 0
        results = emptyList()
        loadMore()
    }

    suspend fun loadMore() {
        loading = true
        val page = guarded({ error = it }) {
            val r = api.tool("search_recipes", buildJsonObject {
                query.trim().takeIf { it.isNotEmpty() }?.let { put("query", it) }
                category?.let { put("category", it.key) }
                put("limit", PAGE); put("offset", loaded)
            })
            WebJson.decodeFromJsonElement(ListSerializer(DishSummary.serializer()), r)
        }
        loading = false
        if (page != null) {
            results = results + page
            loaded += page.size
            hasMore = page.size == PAGE
        }
    }

    companion object {
        const val PAGE = 50
    }
}

// ---- One recipe ----

class RecipeDetailModel(private val api: BatchWiseApi) {
    var detail: RecipeDetail? by mutableStateOf(null)
        private set
    var error: String? by mutableStateOf(null)
    var busy by mutableStateOf(false)
        private set
    /** Something done, to say so briefly ("Saved", "Added to Tuesday's dinner"). */
    var note: String? by mutableStateOf(null)

    private var current: Triple<String, List<String>, Pair<String, String>>? = null

    /** Loads [id] with each of [people]'s portions at [occasion] on [date]. */
    suspend fun load(id: String, people: List<String>, date: String, occasion: String) {
        current = Triple(id, people, date to occasion)
        val r = guarded({ error = it }) {
            api.tool("get_recipe", buildJsonObject {
                put("id", id); put("people", JsonObjectBuilderStrings(people)); put("date", date); put("occasion", occasion)
            })
        } ?: return
        detail = parse(r)
    }

    private suspend fun reload() {
        current?.let { (id, people, at) -> load(id, people, at.first, at.second) }
    }

    private fun parse(r: JsonElement): RecipeDetail {
        val o = r.jsonObject
        return RecipeDetail(
            WebJson.decodeFromJsonElement(Recipe.serializer(), o["recipe"]!!),
            o["prep"]?.jsonPrimitive?.content ?: "bulk",
            o["prepGuess"]?.jsonPrimitive?.content,
            o["image"]?.jsonPrimitive?.content,
            o["portions"]?.let { WebJson.decodeFromJsonElement(ListSerializer(PortionView.serializer()), it) }.orEmpty(),
            o["problems"]?.jsonPrimitive?.content,
        )
    }

    private suspend fun act(tool: String, args: JsonObject, done: String): JsonElement? {
        busy = true
        val r = guarded({ error = it }) { api.tool(tool, args) }
        busy = false
        if (r != null) {
            note = done
            reload()
        }
        return r
    }

    /** Saves [recipe] whole: everything the edit form didn't touch (food links, roles, storage, source) comes back unchanged. */
    suspend fun save(recipe: Recipe) = act("save_recipe", buildJsonObject { put("recipe", WebJson.encodeToJsonElement(Recipe.serializer(), recipe)) }, "Saved")

    suspend fun categorize(category: Category?) = act(
        "categorize_recipes",
        buildJsonObject { put("recipe_ids", JsonObjectBuilderStrings(listOf(detail!!.recipe.id))); put("category", category?.key ?: "none") },
        "Filed under ${category?.label ?: "no category"}",
    )

    suspend fun setPrep(prep: String) = act("set_recipe_prep", buildJsonObject { put("recipe_id", detail!!.recipe.id); put("prep", prep) }, "Prep set to ${prepLabel(prep)}")

    /** A copy to change without touching the original. Returns the new recipe's id. */
    suspend fun fork(title: String): String? =
        act("fork_recipe", buildJsonObject { put("id", detail!!.recipe.id); put("title", title) }, "Copied as $title")?.jsonObject?.get("recipeId")?.jsonPrimitive?.content

    suspend fun plan(date: String, occasion: String, people: List<String>) = act(
        "set_meal",
        buildJsonObject { put("date", date); put("occasion", occasion); put("people", JsonObjectBuilderStrings(people)); put("recipe_id", detail!!.recipe.id) },
        "Added to ${Week.label(date)}",
    )

    /** Links what it can of this recipe's ingredients to foods, and returns what's left to decide. */
    suspend fun matchIngredients(): MatchReport? =
        act("match_ingredients", buildJsonObject { put("recipe_id", detail!!.recipe.id) }, "Matched what it could")
            ?.let { WebJson.decodeFromJsonElement(MatchReport.serializer(), it) }

    suspend fun searchFoods(query: String): List<FoodChoice> =
        guarded({ error = it }) {
            val r = api.tool("search_foods", buildJsonObject { put("query", query); put("limit", 15) })
            // Either a list of foods, or {foods: [...]} with notes.
            val list = (r as? JsonArray) ?: r.jsonObject["foods"]?.jsonArray ?: r.jsonObject["results"]?.jsonArray ?: JsonArray(emptyList())
            WebJson.decodeFromJsonElement(ListSerializer(FoodChoice.serializer()), list)
        }.orEmpty()

    /** Links every line named [name] (in all recipes) to [foodId], as the phone's "fix match" does. */
    suspend fun confirmMatch(name: String, foodId: String) =
        act("confirm_ingredient_match", buildJsonObject { put("name", name); put("food_id", foodId) }, "Matched $name")

    suspend fun uploadPhoto(upload: suspend () -> Unit) {
        busy = true
        guarded({ error = it }) { upload() }?.let { note = "Photo saved"; reload() }
        busy = false
    }

    suspend fun removePhoto() {
        busy = true
        guarded({ error = it }) { api.removeRecipePhoto(detail!!.recipe.id) }?.let { note = "Photo removed"; reload() }
        busy = false
    }

    fun clear() {
        detail = null
        error = null
        note = null
    }
}

fun prepLabel(prep: String) = when (prep) {
    "fresh" -> "made fresh"
    "ready_to_eat" -> "ready to eat"
    else -> "batch cooked"
}

// ---- Review: names the matcher couldn't decide ----

class ReviewModel(private val api: BatchWiseApi) {
    var pending: PendingNames? by mutableStateOf(null)
        private set
    var error: String? by mutableStateOf(null)
        private set

    suspend fun load() {
        pending = guarded({ error = it }) {
            WebJson.decodeFromJsonElement(PendingNames.serializer(), api.tool("list_pending_matches", buildJsonObject { put("limit", 50) }))
        } ?: pending
    }

    suspend fun confirm(name: String, foodId: String) {
        guarded({ error = it }) { api.tool("confirm_ingredient_match", buildJsonObject { put("name", name); put("food_id", foodId) }) } ?: return
        load()
    }
}

// ---- Import ----

/** Imports the recipe on a web page, then matches its ingredients. Returns the new recipes' ids. */
suspend fun importFromUrl(api: BatchWiseApi, url: String): List<String> {
    val r = api.tool("import_recipe_url", buildJsonObject { put("url", url.trim()) }).jsonObject
    val ids = r["recipeIds"]?.jsonPrimitive?.content.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
    ids.forEach { id ->
        try {
            api.tool("match_ingredients", buildJsonObject { put("recipe_id", id) })
        } catch (e: ApiException) {
            if (e.status == 401) throw e // matching can wait for the review screen; a lost session can't
        }
    }
    return ids
}
