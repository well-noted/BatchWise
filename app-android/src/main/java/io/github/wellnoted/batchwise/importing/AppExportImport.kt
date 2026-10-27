package io.github.wellnoted.batchwise.importing

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.importing.appexport.DietVariantGrouper
import io.github.wellnoted.batchwise.core.importing.appexport.AppExportOptions
import io.github.wellnoted.batchwise.core.importing.appexport.AppExportImporter
import io.github.wellnoted.batchwise.core.importing.appexport.VariantKind
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.data.Matching
import io.github.wellnoted.batchwise.data.Store
import kotlinx.serialization.Serializable
import java.io.Reader
import java.nio.CharBuffer
import java.time.LocalDate

@Serializable
data class ImportSummary(
    val recipes: Int,
    /** Recipes whose stored copy changed (new or updated). A re-import of the same export changes none. */
    val changed: Int,
    val skippedEmpty: Int,
    val atwaterOutliers: Int,
    val truncated: Boolean,
    val failed: List<String>,
    val photosCopied: Int = 0,
    val photosExisting: Int = 0,
    val photosMissing: Int = 0,
    val photosFailed: Int = 0,
    val sizeVariants: Int = 0,
    val servingKcal: Double,
    val recipesMillis: Long,
    val photosMillis: Long = 0,
)

/** One photo still to copy: the recipe and its export-relative path (`images/recipe_1.jpg`). */
data class PhotoJob(val recipeId: String, val imageRef: String)

/**
 * Streams another app's export `recipes.json` into the store. Pure: the caller
 * opens the file and copies photos.
 *
 * Re-importing is idempotent. Each recipe keeps the food matches its stored
 * copy already has, and unchanged recipes aren't written or logged at all.
 */
class AppExportImport(private val store: Store) {

    /** One serving: the household members' combined dinner, ≈ 1,020 kcal for Thomas + Ande. */
    fun servingKcal(household: Household?): Double =
        household?.memberOccasionKcal(LocalDate.now().toString()) ?: 660.0

    fun run(reader: Reader, household: Household?, progress: (recipes: Int) -> Unit = {}): Pair<ImportSummary, List<PhotoJob>> {
        val started = System.currentTimeMillis()
        val serving = servingKcal(household)
        val importer = AppExportImporter(AppExportOptions(servingKcal = serving))
        val pending = mutableListOf<Change>()
        val photos = mutableListOf<PhotoJob>()
        val outline = mutableListOf<Recipe>()
        var count = 0
        var changed = 0
        val earlier = AppExportImporter.earlierCopies(store.summaries().map { it.id }, store::recipe)

        fun take(fresh: Recipe) {
            val r = AppExportImporter.underEarlierId(fresh, earlier)
            count++
            val old = store.recipe(r.id)
            val merged = old?.let { keepMatches(it, r) } ?: r
            if (merged != old) {
                changed++
                pending += Change.UpsertRecipe(merged)
                if (pending.size >= Matching.BATCH) flush(pending)
            }
            r.imageRef?.let { photos += PhotoJob(r.id, it) }
            // Titles and ingredient names are all the variant grouper needs.
            outline += Recipe(r.id, r.title, 1.0, r.ingredients.map { RecipeIngredient(it.name) }, source = r.source)
            if (count % 25 == 0) progress(count)
        }

        reader.use { input ->
            val buf = CharArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                importer.feed(CharBuffer.wrap(buf, 0, n)).forEach(::take)
            }
        }
        flush(pending)
        progress(count)
        val report = importer.finish()

        // Size variants repeat a canonical recipe with other quantities. Our scaling makes them redundant, so browse hides them.
        val variants = DietVariantGrouper.group(outline).flatMap { g -> g.variantsOf(VariantKind.SIZE).map { it.id to g.canonical.id } }.toMap()
        store.setVariants(variants)

        return ImportSummary(
            recipes = report.recipes, changed = changed, skippedEmpty = report.skippedEmpty,
            atwaterOutliers = report.atwaterOutliers.size, truncated = report.truncated, failed = report.failed,
            sizeVariants = variants.size, servingKcal = serving, recipesMillis = System.currentTimeMillis() - started,
        ) to photos
    }

    private fun flush(pending: MutableList<Change>) {
        if (pending.isEmpty()) return
        store.commit("Import recipes from another app", pending.toList())
        pending.clear()
    }

    companion object {
        /** Carries food matches and roles over from the stored copy, line by line, where the line is unchanged. */
        fun keepMatches(old: Recipe, new: Recipe): Recipe = new.copy(
            ingredients = new.ingredients.mapIndexed { i, ing ->
                val prev = old.ingredients.getOrNull(i)
                if (ing.foodId == null && prev?.foodId != null && prev.name == ing.name) ing.copy(foodId = prev.foodId, role = prev.role) else ing
            },
        )
    }
}
