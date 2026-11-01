package io.github.wellnoted.batchwise.core.importing.web

import io.github.wellnoted.batchwise.core.importing.Html
import io.github.wellnoted.batchwise.core.importing.IngredientLineParser
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeSource
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.steps.StepAnnotator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

sealed interface WebImportResult {
    data class Found(val recipes: List<Recipe>) : WebImportResult

    /**
     * The page has no schema.org Recipe data. The caller can fall back to an
     * LLM parse, if one is configured, or to manual entry.
     */
    data object NoStructuredData : WebImportResult
}

/**
 * Extracts schema.org/Recipe JSON-LD from a fetched HTML page. Most recipe
 * sites publish it for search engines. The caller does the HTTP fetch.
 */
object SchemaOrgRecipeParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val LD_JSON = Regex(
        """<script\b[^>]*type\s*=\s*["']?application/ld\+json["']?[^>]*>([\s\S]*?)</script>""",
        // [\s\S] rather than DOT_MATCHES_ALL, which common Kotlin doesn't have.
        RegexOption.IGNORE_CASE,
    )
    private val ISO_DURATION = Regex("""^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?$""", RegexOption.IGNORE_CASE)
    private val NUMBER = Regex("""\d[\d,]*(?:\.\d+)?""")

    fun parse(html: String, url: String? = null): WebImportResult {
        val nodes = LD_JSON.findAll(html).flatMap { m ->
            val text = m.groupValues[1].trim().removePrefix("<!--").removeSuffix("-->").trim()
            runCatching { json.parseToJsonElement(text) }.getOrNull()?.let(::recipeNodes).orEmpty()
        }.toList()
        if (nodes.isEmpty()) return WebImportResult.NoStructuredData
        return WebImportResult.Found(nodes.mapIndexed { i, n -> toRecipe(n, url, i) })
    }

    /** Finds Recipe objects at the top level, in arrays, in `@graph`, or nested under `mainEntity`. */
    internal fun recipeNodes(e: JsonElement): List<JsonObject> = when (e) {
        is JsonArray -> e.flatMap(::recipeNodes)
        is JsonObject -> when {
            isType(e, "Recipe") -> listOf(e)
            else -> listOfNotNull(e["@graph"], e["mainEntity"], e["mainEntityOfPage"]).flatMap(::recipeNodes)
        }
        else -> emptyList()
    }

    private fun isType(o: JsonObject, type: String): Boolean = when (val t = o["@type"]) {
        is JsonPrimitive -> t.contentOrNull.equals(type, ignoreCase = true) || t.contentOrNull?.endsWith("/$type") == true
        is JsonArray -> t.any { it is JsonPrimitive && it.contentOrNull.equals(type, ignoreCase = true) }
        else -> false
    }

    private fun toRecipe(o: JsonObject, url: String?, index: Int): Recipe {
        val ingredients = strings(o["recipeIngredient"] ?: o["ingredients"]).map(IngredientLineParser::parse)
        val yieldGuess = servings(o["recipeYield"])
        val prep = minutes(o["totalTime"]) ?: listOfNotNull(minutes(o["prepTime"]), minutes(o["cookTime"])).takeIf { it.isNotEmpty() }?.sum()
        return Recipe(
            id = "web-" + stableId(url ?: text(o["name"]).orEmpty()) + if (index > 0) "-$index" else "",
            title = text(o["name"]) ?: "Untitled recipe",
            servings = yieldGuess ?: 1.0,
            servingsInferred = yieldGuess == null,
            intro = text(o["description"]),
            prepMinutes = prep,
            ingredients = ingredients,
            steps = instructions(o["recipeInstructions"]).map { Step(it, StepAnnotator.annotate(it)) },
            tags = (strings(o["recipeCategory"]) + strings(o["recipeCuisine"]) + keywords(o["keywords"]))
                .map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet(),
            source = RecipeSource(kind = "url", url = url),
            imageRef = image(o["image"]),
            declaredNutritionPerServing = (o["nutrition"] as? JsonObject)?.let(::nutrition),
        )
    }

    private fun text(e: JsonElement?): String? = when (e) {
        is JsonPrimitive -> e.contentOrNull?.let(Html::text)?.ifEmpty { null }
        is JsonArray -> e.firstNotNullOfOrNull(::text)
        is JsonObject -> text(e["text"] ?: e["name"] ?: e["@value"])
        else -> null
    }

    private fun strings(e: JsonElement?): List<String> = when (e) {
        null -> emptyList()
        is JsonArray -> e.mapNotNull(::text)
        else -> listOfNotNull(text(e))
    }

    private fun keywords(e: JsonElement?): List<String> = strings(e).flatMap { it.split(',') }

    /** Handles a plain string, a list of strings, HowToStep objects, and nested HowToSections. */
    private fun instructions(e: JsonElement?): List<String> = when (e) {
        null -> emptyList()
        is JsonPrimitive -> e.contentOrNull.orEmpty()
            .split(Regex("""\r?\n+|<br\s*/?>|</p>""", RegexOption.IGNORE_CASE))
            .map(Html::text).filter { it.isNotEmpty() }
        is JsonArray -> e.flatMap(::instructions)
        is JsonObject -> when {
            isType(e, "HowToSection") || e["itemListElement"] != null -> instructions(e["itemListElement"])
            else -> listOfNotNull(text(e["text"] ?: e["name"]))
        }
    }

    private fun servings(e: JsonElement?): Double? = when (e) {
        is JsonArray -> e.firstNotNullOfOrNull(::servings)
        is JsonPrimitive -> e.doubleOrNull ?: e.contentOrNull?.let { NUMBER.find(it)?.value?.replace(",", "")?.toDoubleOrNull() }
        else -> null
    }?.takeIf { it > 0 }

    private fun image(e: JsonElement?): String? = when (e) {
        is JsonPrimitive -> e.contentOrNull
        is JsonArray -> e.firstNotNullOfOrNull(::image)
        is JsonObject -> image(e["url"] ?: e["contentUrl"])
        else -> null
    }

    internal fun minutes(e: JsonElement?): Int? {
        val s = (e as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
        val m = ISO_DURATION.matchEntire(s) ?: return null
        val (d, h, min, sec) = m.destructured
        val total = (d.toIntOrNull() ?: 0) * 1440 + (h.toIntOrNull() ?: 0) * 60 + (min.toIntOrNull() ?: 0) + ((sec.toIntOrNull() ?: 0) + 30) / 60
        return total.takeIf { it > 0 }
    }

    private fun nutrition(o: JsonObject): Nutrients? {
        fun num(key: String) = text(o[key])?.let { NUMBER.find(it)?.value?.replace(",", "")?.toDoubleOrNull() }
        val kcal = num("calories") ?: return null
        return Nutrients(
            kcal = kcal,
            proteinG = num("proteinContent") ?: 0.0,
            fatG = num("fatContent") ?: 0.0,
            carbsTotalG = num("carbohydrateContent") ?: 0.0,
            fiberG = num("fiberContent") ?: 0.0,
            sugarG = num("sugarContent") ?: 0.0,
            sodiumMg = num("sodiumContent") ?: 0.0,
            satFatG = num("saturatedFatContent") ?: 0.0,
        )
    }

    /** A short, stable, non-cryptographic hash (FNV-1a), so re-importing a URL updates the same recipe. */
    private fun stableId(s: String): String {
        var h = 0xcbf29ce484222325uL
        for (b in s.encodeToByteArray()) {
            h = h xor b.toUByte().toULong()
            h *= 0x100000001b3uL
        }
        return h.toString(36)
    }
}
