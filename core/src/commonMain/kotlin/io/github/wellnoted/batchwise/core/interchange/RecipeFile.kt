package io.github.wellnoted.batchwise.core.interchange

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.state.Change
import kotlin.io.encoding.Base64
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * A recipe file: recipes moved from one household to another, by a person
 * (shared from the phone as `*.batchwise.json`) or an agent (export_recipes,
 * import_recipes). See docs/recipe-file-format.md.
 *
 * [recipes] are in the BatchWise recipe JSON that save_recipe takes. [foods]
 * are the household's own foods those recipes use (ones a person added or
 * scanned), so a household that doesn't have them can make them. Foods from
 * the built-in food database are left out: every BatchWise has those.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class RecipeFile(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val generator: String? = null,
    /** When the file was written, ISO 8601. */
    val exportedAt: String? = null,
    val recipes: List<Recipe> = emptyList(),
    val foods: List<Food> = emptyList(),
    /** Left out of the JSON when there are none. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val photos: List<RecipePhoto> = emptyList(),
) {
    companion object {
        const val FORMAT = "batchwise-recipes"
        const val VERSION = 1
        const val EXTENSION = ".batchwise.json"
        const val MEDIA_TYPE = "application/json"
    }
}

/** A recipe's photo, embedded: [data] is the image's bytes in base64. */
@Serializable
data class RecipePhoto(val recipeId: String, val mediaType: String = "image/jpeg", val data: String) {
    fun bytes(): ByteArray = Base64.decode(data)

    companion object {
        fun of(recipeId: String, bytes: ByteArray, mediaType: String = "image/jpeg") = RecipePhoto(recipeId, mediaType, Base64.encode(bytes))
    }
}

object RecipeFiles {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
        classDiscriminator = "kind"
    }

    /**
     * A file holding [recipes] and the drink recipes they're paired with
     * (found with [recipe]), so pairings come along. [householdFood] returns
     * a food only when it's the household's own (not in the built-in food
     * database); those go in the file. [photos] are by recipe id.
     */
    fun export(
        recipes: List<Recipe>,
        recipe: (String) -> Recipe? = { null },
        householdFood: (String) -> Food? = { null },
        photos: Map<String, Pair<ByteArray, String>> = emptyMap(),
        generator: String? = null,
        exportedAt: String? = null,
    ): RecipeFile {
        val out = LinkedHashMap<String, Recipe>()
        val queue = ArrayDeque(recipes)
        while (queue.isNotEmpty()) {
            val r = queue.removeFirst()
            if (r.id in out) continue
            out[r.id] = r
            r.pairings.mapNotNull { p -> p.recipeId?.takeIf { it !in out }?.let(recipe) }.forEach(queue::addLast)
        }
        val foods = out.values.flatMap { r -> r.ingredients.mapNotNull { it.foodId } }.distinct().mapNotNull(householdFood)
        return RecipeFile(
            generator = generator, exportedAt = exportedAt, recipes = out.values.toList(), foods = foods,
            photos = out.keys.mapNotNull { id -> photos[id]?.let { (bytes, type) -> RecipePhoto.of(id, bytes, type) } },
        )
    }

    fun encode(file: RecipeFile): String =
        json.encodeToString(RecipeFile.serializer(), file.copy(format = RecipeFile.FORMAT, version = RecipeFile.VERSION))

    /**
     * Reads a recipe file. Also takes a BatchWise library document (its
     * recipes and foods), a single recipe object as save_recipe takes it,
     * or a list of those.
     */
    fun decode(text: String): RecipeFile {
        val root = runCatching { json.parseToJsonElement(text) }.getOrElse { throw UnsupportedDocumentException("not a JSON file") }
        if (root is JsonArray) return RecipeFile(recipes = root.map { recipeFrom(it as? JsonObject ?: throw UnsupportedDocumentException("not a list of recipes")) })
        if (root !is JsonObject) throw UnsupportedDocumentException("not a recipe file")
        val format = root["format"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
        return when {
            format == RecipeFile.FORMAT -> {
                val version = root["version"]?.jsonPrimitive?.intOrNull ?: throw UnsupportedDocumentException("missing version")
                if (version > RecipeFile.VERSION) {
                    throw UnsupportedDocumentException("this recipe file is from a newer BatchWise (version $version); update the app to open it")
                }
                runCatching { json.decodeFromJsonElement(RecipeFile.serializer(), root) }
                    .getOrElse { throw UnsupportedDocumentException("the recipe file is damaged: ${it.message}") }
            }
            format == BatchWiseDocument.FORMAT -> BatchWiseJson.decode(text).let { RecipeFile(recipes = it.recipes, foods = it.foods) }
            format == null && "ingredients" in root && "title" in root -> RecipeFile(recipes = listOf(recipeFrom(root)))
            else -> throw UnsupportedDocumentException("not a BatchWise recipe file")
        }
    }

    private fun recipeFrom(o: JsonObject): Recipe =
        runCatching { json.decodeFromJsonElement(Recipe.serializer(), o) }.getOrElse { throw UnsupportedDocumentException("not a BatchWise recipe: ${it.message}") }

    /** "lentil-soup.batchwise.json", or "3-recipes.batchwise.json" for several. Safe as a file name. */
    fun fileName(file: RecipeFile): String {
        val single = file.recipes.filter { r -> file.recipes.none { o -> o.pairings.any { it.recipeId == r.id } } }
        val stem = if (single.size == 1) slug(single.single().title).ifEmpty { "recipe" } else "${file.recipes.size}-recipes"
        return stem + RecipeFile.EXTENSION
    }

    private fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60).trim('-')
}

/** What to do with a recipe in the file that the household already has (same id or same title). */
enum class OnConflict { KEEP_BOTH, REPLACE }

/** A recipe being imported that matches [existingId] in the household, by id or by title. */
data class RecipeConflict(val incomingId: String, val title: String, val existingId: String, val existingTitle: String, val sameId: Boolean)

/** A household's recipe, as much of it as import needs. */
data class ExistingRecipe(val id: String, val title: String)

/**
 * What importing a file will do: [changes] to apply as one change (so one
 * undo takes it all back), and [photos] to store by the id each recipe was
 * saved under.
 */
data class RecipeImportPlan(
    val changes: List<Change>,
    /** Incoming recipe id → the id it's saved under. */
    val ids: Map<String, String>,
    val photos: Map<String, RecipePhoto>,
    val added: Int,
    val replaced: Int,
    /** Foods from the file that were created here. */
    val foodsCreated: Int,
    /** Foods from the file matched to one of the household's own by name. */
    val foodsMatched: Int,
    /** Ingredient lines whose food isn't here and wasn't in the file: they go to match review. */
    val unmatchedLines: Int,
) {
    val recipes: List<Recipe> get() = changes.filterIsInstance<Change.UpsertRecipe>().map { it.recipe }
}

object RecipeImport {
    private fun titleKey(s: String) = IngredientMatcher.normalizeName(s)

    /** The recipes in [file] that the household already has, by id first, else by title. */
    fun conflicts(file: RecipeFile, existing: List<ExistingRecipe>): List<RecipeConflict> {
        val byId = existing.associateBy { it.id }
        val byTitle = existing.groupBy { titleKey(it.title) }
        return file.recipes.mapNotNull { r ->
            byId[r.id]?.let { RecipeConflict(r.id, r.title, it.id, it.title, sameId = true) }
                ?: byTitle[titleKey(r.title)]?.first()?.let { RecipeConflict(r.id, r.title, it.id, it.title, sameId = false) }
        }
    }

    /**
     * Works out the changes that bring [file] into a household with
     * [existing] recipes and [householdFoods] (its own foods). [hasFood]
     * says whether a food id resolves there, built-in foods included.
     *
     * - A conflict ([conflicts]) is kept beside the household's copy under a
     *   new id, or replaces it, keeping the household's id so plans that use
     *   it still do.
     * - A food the household doesn't have is taken from the file: matched to
     *   one of the household's own foods with the same name, else created.
     * - A line whose food is neither here nor in the file loses its food, so
     *   it goes through ingredient matching like any imported recipe.
     * - Pairings and forks that point at recipes in the file follow their new
     *   ids; a pairing whose drink recipe is nowhere keeps its name and
     *   numbers without the link.
     */
    fun plan(
        file: RecipeFile,
        existing: List<ExistingRecipe>,
        householdFoods: List<Food>,
        hasFood: (String) -> Boolean,
        onConflict: (RecipeConflict) -> OnConflict = { OnConflict.KEEP_BOTH },
    ): RecipeImportPlan {
        val conflicts = conflicts(file, existing).associateBy { it.incomingId }
        val taken = (existing.map { it.id } + file.recipes.map { it.id }).toMutableSet()
        val ids = LinkedHashMap<String, String>()
        var replaced = 0
        file.recipes.forEach { r ->
            val c = conflicts[r.id]
            ids[r.id] = when {
                c == null -> r.id
                onConflict(c) == OnConflict.REPLACE -> { replaced++; c.existingId }
                c.sameId -> freshId(r.id, taken)
                else -> r.id
            }
            taken += ids.getValue(r.id)
        }

        val fileFoods = file.foods.associateBy { it.id }
        val ownByName = householdFoods.associateBy { titleKey(it.name) }
        val foodIds = HashMap<String, String?>()
        val created = LinkedHashMap<String, Food>()
        var matched = 0
        fun foodFor(id: String): String? = foodIds.getOrPut(id) {
            when {
                hasFood(id) -> id
                else -> fileFoods[id]?.let { f ->
                    ownByName[titleKey(f.name)]?.let { matched++; it.id } ?: f.id.also { created[it] = f }
                }
            }
        }

        val existingIds = existing.map { it.id }.toSet()
        var unmatched = 0
        val recipes = file.recipes.map { r ->
            r.copy(
                id = ids.getValue(r.id),
                parentId = r.parentId?.let { ids[it] ?: it },
                ingredients = r.ingredients.map { ing ->
                    val id = ing.foodId ?: return@map ing
                    val here = foodFor(id)
                    if (here == null) unmatched++
                    if (here == id) ing else ing.copy(foodId = here)
                },
                pairings = r.pairings.map { p ->
                    val to = p.recipeId ?: return@map p
                    when {
                        to in ids -> p.copy(recipeId = ids.getValue(to))
                        to in existingIds -> p
                        else -> p.copy(recipeId = null)
                    }
                },
            )
        }
        val photos = file.photos.filter { it.recipeId in ids }.associate { ids.getValue(it.recipeId) to it }
        return RecipeImportPlan(
            changes = created.values.map { Change.UpsertFood(it) } + recipes.map { Change.UpsertRecipe(it) },
            ids = ids, photos = photos,
            added = file.recipes.size - replaced, replaced = replaced,
            foodsCreated = created.size, foodsMatched = matched, unmatchedLines = unmatched,
        )
    }

    private fun freshId(id: String, taken: Set<String>): String {
        var n = 2
        while ("$id-$n" in taken) n++
        return "$id-$n"
    }

    /** "3 recipes: Lentil soup, Chili and Overnight oats", for a preview. */
    fun describe(file: RecipeFile, limit: Int = 3): String {
        val titles = file.recipes.map { it.title }
        val n = titles.size
        val head = if (n == 1) "1 recipe" else "$n recipes"
        if (n == 0) return "No recipes"
        val shown = titles.take(limit)
        val list = when {
            n > limit -> shown.joinToString(", ") + " and ${n - limit} more"
            n == 1 -> shown.single()
            else -> shown.dropLast(1).joinToString(", ") + " and " + shown.last()
        }
        return "$head: $list"
    }
}
