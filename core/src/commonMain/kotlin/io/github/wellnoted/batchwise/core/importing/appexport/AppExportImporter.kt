package io.github.wellnoted.batchwise.core.importing.appexport

import io.github.wellnoted.batchwise.core.importing.JsonObjectScanner
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.RecipeSource
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.steps.StepAnnotator
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

// ---- Wire format of the other meal-prep app's export (see docs/APP_EXPORT_NOTES.md) ----

@Serializable
internal data class ExportNutrition(
    val calories: Double? = null,
    @SerialName("protein_g") val protein: Double? = null,
    @SerialName("fat_g") val fat: Double? = null,
    @SerialName("net_carbs_g") val netCarbs: Double? = null,
    @SerialName("total_carbs_g") val totalCarbs: Double? = null,
    @SerialName("fiber_g") val fiber: Double? = null,
    @SerialName("sodium_mg") val sodium: Double? = null,
    @SerialName("sugar_g") val sugar: Double? = null,
) {
    fun toNutrients() = Nutrients(
        kcal = calories ?: 0.0, proteinG = protein ?: 0.0, fatG = fat ?: 0.0,
        carbsTotalG = totalCarbs ?: ((netCarbs ?: 0.0) + (fiber ?: 0.0)),
        fiberG = fiber ?: 0.0, sugarG = sugar ?: 0.0, sodiumMg = sodium ?: 0.0,
    )
}

@Serializable
internal data class ExportRatio(
    @SerialName("protein_pct") val protein: Double,
    @SerialName("carbs_pct") val carbs: Double,
    @SerialName("fat_pct") val fat: Double,
)

@Serializable
internal data class ExportVariant(
    @SerialName("variant_name") val name: String? = null,
    @SerialName("target_ratio") val ratio: ExportRatio? = null,
)

@Serializable
internal data class ExportIngredient(
    val ingredient: String,
    val quantity: Double? = null,
    val unit: String? = null,
    val prep: String? = null,
)

@Serializable
internal data class ExportRecipe(
    val id: Long,
    val title: String,
    val intro: String? = null,
    @SerialName("prep_time_minutes") val prepMinutes: Int? = null,
    val servings: Double? = null,
    @SerialName("is_freezable") val freezable: Boolean = false,
    @SerialName("is_meal_preppable") val mealPreppable: Boolean = true,
    val image: String? = null,
    @SerialName("nutrition_batch") val batch: ExportNutrition? = null,
    @SerialName("macro_variants") val variants: List<ExportVariant> = emptyList(),
    val ingredients: List<ExportIngredient> = emptyList(),
    val steps: List<String> = emptyList(),
)

// ---- Import ----

data class AppExportOptions(
    /**
     * The kcal one serving should provide, used to infer a yield. The other app scales
     * batches to the user's calories, but the export reports servings as 1.
     * The caller should pass the household's combined kcal for a main meal
     * (see [io.github.wellnoted.batchwise.core.household.Household.memberOccasionKcal]).
     * The yield only affects the "as written" view, since planning re-portions
     * per person anyway.
     */
    val servingKcal: Double = 660.0,
    val annotateSteps: Boolean = true,
    /** Flag records whose declared kcal is off from net-carb Atwater by more than this. */
    val atwaterTolerance: Double = 0.05,
)

data class AppExportReport(
    val recipes: Int,
    val failed: List<String>,
    val truncated: Boolean,
    /** Distinct macro splits seen in variant names, usable as profile presets. */
    val macroPresets: List<MacroProfile>,
    /** Records skipped because they have no ingredients (the export contains a placeholder record like that). */
    val skippedEmpty: Int = 0,
    /** Recipe ids whose declared kcal disagrees with their own macros. Their nutrition deserves a second look. */
    val atwaterOutliers: List<String> = emptyList(),
)

/** Imports another meal-prep app's recipe export. Pure: the caller does the I/O and passes text chunks. */
class AppExportImporter(private val options: AppExportOptions = AppExportOptions()) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val scanner = JsonObjectScanner()
    private val failed = mutableListOf<String>()
    private val presets = linkedMapOf<String, MacroProfile>()
    private var count = 0
    private var skippedEmpty = 0
    private val outliers = mutableListOf<String>()

    /** Feed a chunk of `recipes.json`. Returns the recipes completed by this chunk. */
    fun feed(chunk: CharSequence): List<Recipe> = scanner.feed(chunk).mapNotNull { text ->
        runCatching { json.decodeFromString(ExportRecipe.serializer(), text) }
            .map { m -> if (m.ingredients.isEmpty()) null.also { skippedEmpty++ } else convert(m) }
            .onFailure { failed += (it.message ?: it::class.simpleName ?: "error").take(200) }
            .getOrNull()
            ?.also { count++ }
    }

    fun finish(): AppExportReport =
        AppExportReport(count, failed.toList(), scanner.finish().truncated, presets.values.toList(), skippedEmpty, outliers.toList())

    internal fun convert(m: ExportRecipe): Recipe {
        m.variants.forEach { v ->
            val r = v.ratio ?: return@forEach
            val code = MacroProfile.codeOf(r.protein, r.carbs, r.fat)
            MacroProfile.parseCode(code)?.let { presets.getOrPut(code) { it } }
        }
        val batch = m.batch?.toNutrients()
        val declaredServings = m.servings?.takeIf { it > 0 } ?: 1.0
        val inferred = batch?.kcal?.takeIf { it > 0 && declaredServings == 1.0 }?.let {
            // Half-serving resolution, so a 1,275 kcal batch at 1,020 kcal per household meal reads as 1.5, not 1.
            ((it / options.servingKcal) * 2).roundToInt().coerceAtLeast(1) / 2.0
        }
        if (batch != null && batch.kcal > 0 && kotlin.math.abs(batch.atwaterNetKcal / batch.kcal - 1) > options.atwaterTolerance) {
            outliers += "$ID_PREFIX${m.id}"
        }
        val servings = inferred ?: declaredServings

        return Recipe(
            id = "$ID_PREFIX${m.id}",
            title = m.title.trim(),
            servings = servings,
            servingsInferred = inferred != null,
            intro = m.intro?.trim()?.ifEmpty { null },
            prepMinutes = m.prepMinutes,
            ingredients = m.ingredients.map { i ->
                // A bare number with no unit is a count, e.g. "2" eggs.
                val unit = MeasureUnit.parse(i.unit) ?: if (i.unit.isNullOrBlank() && i.quantity != null) MeasureUnit.ITEM else null
                RecipeIngredient(
                    name = i.ingredient.trim(),
                    quantity = if (unit != null) i.quantity else null,
                    unit = unit,
                    prep = listOfNotNull(
                        i.prep?.trim()?.ifEmpty { null },
                        // Keep an unknown unit visible rather than dropping it silently.
                        if (unit == null && !i.unit.isNullOrBlank()) "${i.quantity ?: ""} ${i.unit}".trim() else null,
                    ).joinToString(", ").ifEmpty { null },
                )
            },
            steps = m.steps.map { Step(it.trim(), if (options.annotateSteps) StepAnnotator.annotate(it) else null) },
            storage = Storage(freezable = m.freezable),
            source = RecipeSource(kind = SOURCE_KIND, externalId = m.id.toString()),
            imageRef = m.image?.let(::normalizeImagePath),
            declaredNutritionPerServing = batch?.let { it / servings },
            tags = if (m.mealPreppable) setOf("meal-prep") else emptySet(),
        )
    }

    companion object {
        /** The id prefix and source kind of recipes from this importer. */
        const val ID_PREFIX = "imp-"
        const val SOURCE_KIND = "app-export"

        private val NUMBERED = Regex("""^[a-z]+-(\d+)$""")

        /**
         * Copies of these recipes that an earlier version saved under another id
         * prefix and source kind, by the export's own id. [ids] are the recipes
         * already here and [recipe] loads one. Re-importing updates them in place,
         * so the plans, photos and sync that point at their ids keep working.
         */
        fun earlierCopies(ids: Iterable<String>, recipe: (String) -> Recipe?): Map<String, Recipe> =
            ids.mapNotNull { id ->
                val external = NUMBERED.matchEntire(id)?.groupValues?.get(1) ?: return@mapNotNull null
                if (id.startsWith(ID_PREFIX)) return@mapNotNull null
                recipe(id)?.takeIf { it.source.externalId == external && it.source.url == null }?.let { external to it }
            }.toMap()

        /** [r] under its earlier copy's id and source, when [earlier] has one. */
        fun underEarlierId(r: Recipe, earlier: Map<String, Recipe>): Recipe =
            earlier[r.source.externalId]?.let { r.copy(id = it.id, source = it.source) } ?: r

        /** `images\recipe_1.jpg` → `images/recipe_1.jpg`. */
        fun normalizeImagePath(p: String) = p.trim().replace('\\', '/').removePrefix("./")
    }
}
