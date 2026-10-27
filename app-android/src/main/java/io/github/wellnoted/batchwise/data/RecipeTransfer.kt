package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.interchange.ExistingRecipe
import io.github.wellnoted.batchwise.core.interchange.OnConflict
import io.github.wellnoted.batchwise.core.interchange.RecipeConflict
import io.github.wellnoted.batchwise.core.interchange.RecipeFile
import io.github.wellnoted.batchwise.core.interchange.RecipeFiles
import io.github.wellnoted.batchwise.core.interchange.RecipeImport
import io.github.wellnoted.batchwise.core.state.Change
import java.io.File
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

/**
 * Sharing recipes as a file (`*.batchwise.json`, docs/recipe-file-format.md)
 * and bringing one in.
 */
object RecipeTransfer {
    /** Photos make a file big: past this many recipes they're off unless asked for. */
    const val PHOTOS_BY_DEFAULT_UP_TO = 20

    /**
     * A file with recipes [ids], the drink recipes they're paired with and
     * the household's own foods they use. [photo] reads a recipe's photo
     * file, shrunk for sharing; null leaves photos out.
     */
    fun export(
        store: Store,
        ids: List<String>,
        photo: ((File) -> Pair<ByteArray, String>?)? = null,
        exportedAt: String = OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString(),
    ): RecipeFile {
        val base = RecipeFiles.export(
            ids.mapNotNull(store::recipe), recipe = store::recipe, householdFood = store::food,
            generator = "BatchWise for Android", exportedAt = exportedAt,
        )
        if (photo == null) return base
        val photos = base.recipes.mapNotNull { r ->
            val f = store.imagePath(r.id)?.let(::File)?.takeIf { it.isFile } ?: return@mapNotNull null
            photo(f)?.let { r.id to it }
        }.toMap()
        return if (photos.isEmpty()) base else RecipeFiles.export(
            base.recipes, householdFood = store::food, photos = photos, generator = base.generator, exportedAt = exportedAt,
        )
    }

    /** Writes [file] into [dir] (made if needed) under its own name, replacing an earlier one. */
    fun write(dir: File, file: RecipeFile): File {
        dir.mkdirs()
        return File(dir, RecipeFiles.fileName(file)).apply { writeText(RecipeFiles.encode(file)) }
    }

    /** What a file holds and which of its recipes are already here, before anything changes. */
    data class Preview(val file: RecipeFile, val summary: String, val conflicts: List<RecipeConflict>)

    fun preview(store: Store, text: String): Preview = preview(store, RecipeFiles.decode(text))

    fun preview(store: Store, file: RecipeFile): Preview {
        require(file.recipes.isNotEmpty()) { "There are no recipes in this file." }
        return Preview(file, RecipeImport.describe(file), RecipeImport.conflicts(file, existing(store)))
    }

    private fun existing(store: Store) = store.summaries().map { ExistingRecipe(it.id, it.title) }

    data class Result(
        /** The change log id, for Undo. */
        val localId: Long?,
        val added: Int,
        val replaced: Int,
        val foodsCreated: Int,
        val photos: Int,
        /** Ingredient names left for match review. */
        val toReview: Int,
        /** Incoming id → the id each recipe was saved under. */
        val ids: Map<String, String>,
    ) {
        fun message(): String = buildList {
            add(if (added + replaced == 1) "Imported 1 recipe" else "Imported ${added + replaced} recipes")
            if (replaced > 0) add("$replaced replaced")
            if (foodsCreated > 0) add(if (foodsCreated == 1) "1 new food" else "$foodsCreated new foods")
            if (toReview > 0) add(if (toReview == 1) "1 ingredient to check" else "$toReview ingredients to check")
        }.joinToString(", ")
    }

    /**
     * Brings [preview]'s recipes in as one logged change, so one Undo takes
     * them all back. A recipe already here is kept beside it or replaced, by
     * [onConflict]. Lines whose food isn't on this phone are matched the way
     * imports are, and names that can't be decided go to match review.
     * Photos are written to [imagesDir]; they stay when the import is undone,
     * like any recipe photo on the phone.
     */
    fun import(
        store: Store,
        catalog: FoodCatalog,
        matching: Matching,
        preview: Preview,
        imagesDir: File,
        onConflict: OnConflict,
    ): Result {
        val file = preview.file
        val plan = RecipeImport.plan(file, existing(store), store.userFoods(), hasFood = { catalog.food(it) != null }, onConflict = { onConflict })
        val (matched, review) = matching.matchNew(plan.recipes)
        val byId = matched.associateBy { it.id }
        val changes = plan.changes.map { c -> if (c is Change.UpsertRecipe) Change.UpsertRecipe(byId.getValue(c.recipe.id)) else c }
        val summary = "Import " + RecipeImport.describe(file, limit = 2).replaceFirstChar { it.lowercase() }
        val localId = store.commit(summary, changes)
        matching.addToReview(review)

        var photos = 0
        plan.photos.forEach { (id, photo) ->
            val bytes = runCatching { photo.bytes() }.getOrNull() ?: return@forEach
            val ext = if (photo.mediaType == "image/png") "png" else if (photo.mediaType == "image/webp") "webp" else "jpg"
            imagesDir.mkdirs()
            val out = File(imagesDir, "shared-${id.filter { it.isLetterOrDigit() || it == '-' }}-${System.currentTimeMillis()}.$ext")
            if (runCatching { out.writeBytes(bytes) }.isSuccess) {
                store.setImagePath(id, out.path)
                photos++
            }
        }
        return Result(localId, plan.added, plan.replaced, plan.foodsCreated, photos, review.size, plan.ids)
    }
}
